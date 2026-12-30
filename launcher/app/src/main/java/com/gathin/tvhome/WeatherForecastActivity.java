package com.gathin.tvhome;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.view.animation.DecelerateInterpolator;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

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
import java.util.List;
import java.util.Locale;

/**
 * Full-screen Light Liquid Glass 5-Day & Hourly Weather Forecast for Pematangsiantar.
 * Powered by Open-Meteo public API (zero API key, ultra-lightweight).
 */
public final class WeatherForecastActivity extends Activity {
    private static String buildApiUrl(double lat, double lon) {
        return String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.5f&longitude=%.5f"
                        + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m,is_day"
                        + "&hourly=temperature_2m,precipitation_probability,weather_code"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunrise,sunset"
                        + "&timezone=auto&forecast_days=5",
                lat, lon);
    }

    private static final String[] DAYS_ID = {
            "", "Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu"
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private float density;

    private LinearLayout root;
    private TextView cityLabel;
    private TextView eyebrowLabel;
    private android.widget.ImageView heroIcon;
    private TextView heroTemp;
    private TextView heroCond;
    private TextView heroMeta;
    private TextView heroAqiBadge;
    private TextView heroAqiMeta;
    private TextView heroSun;
    private TextView statusLabel;
    private HorizontalScrollView hourlyScroll;
    private LinearLayout hourlyRow;
    private LinearLayout dailyRow;
    private TextView btnLocation;
    private TextView btnRefresh;
    private TextView btnBack;

    private static final class HourItem {
        String time;
        int temp;
        int rainPct;
        int code;
    }

    private static final class DayItem {
        String dayName;
        String dateShort;
        int code;
        int minT;
        int maxT;
        int rainPct;
    }

    private static final class ForecastData {
        String sourceName = "Open-Meteo";
        String curCondText = "";
        int curTemp;
        int feelsLike;
        int humidity;
        int windKmh;
        int curCode;
        boolean isDay;
        String sunrise = "";
        String sunset = "";
        KeylessWeatherClient.AqiData aqi;
        final List<HourItem> hours = new ArrayList<>();
        final List<DayItem> days = new ArrayList<>();
    }

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }

    private String L(String idText, String enText) {
        return LauncherLocale.pick(this, idText, enText);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        buildUi();
        loadForecast();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        TvWebRemoteServer.clearActiveActivity(this);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(dp(44), dp(16), dp(44), dp(14));
        applyBackdrop(0, true);

        // 1. Top Header Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setClipChildren(false);
        topBar.setClipToPadding(false);
        topBar.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(6);
        topBar.setLayoutParams(tlp);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams twlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        twlp.rightMargin = dp(14);
        titleWrap.setLayoutParams(twlp);

        DeviceLocation.Info loc = DeviceLocation.get(this);
        eyebrowLabel = tv(L("PRAKIRAAN CUACA · ", "WEATHER FORECAST · ") + loc.modeLabel().toUpperCase(Locale.ROOT), 10.5f, 600, 0xCCFFFFFF);
        eyebrowLabel.setLetterSpacing(0.10f);
        eyebrowLabel.setSingleLine(true);
        Marquee.apply(eyebrowLabel);
        titleWrap.addView(eyebrowLabel);

        cityLabel = tv(loc.displayPlace(), 21f, 600, Color.WHITE);
        cityLabel.setSingleLine(true);
        Marquee.apply(cityLabel);
        cityLabel.setPadding(0, dp(2), 0, 0);
        titleWrap.addView(cityLabel);
        topBar.addView(titleWrap);

        statusLabel = tv(L("Memuat cuaca...", "Loading weather..."), 11.5f, 500, 0xCCFFFFFF);
        statusLabel.setPadding(0, 0, dp(12), 0);
        topBar.addView(statusLabel);

        btnLocation = makeActionPill(L("Lokasi", "Location"), () -> LocationSettingsDialog.show(this, this::loadForecast));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.rightMargin = dp(8);
        topBar.addView(btnLocation, llp);

        TextView btnSource = makeActionPill(L("Sumber Cuaca", "Weather Source"), this::showWeatherSourceDialog);
        LinearLayout.LayoutParams akp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        akp.rightMargin = dp(8);
        topBar.addView(btnSource, akp);

        btnRefresh = makeActionPill(L("↻ Muat Ulang", "↻ Refresh"), () -> {
            AccuWeatherClient.clearCache(this);
            KeylessWeatherClient.clearCache(this);
            loadForecast();
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.rightMargin = dp(8);
        topBar.addView(btnRefresh, rlp);

        btnBack = makeActionPill(L("← Kembali", "← Back"), this::finish);
        topBar.addView(btnBack);
        root.addView(topBar);

        // Deterministic left/right/up edge clamping across WeatherHub top bar pills
        final View[] wTop = {btnLocation, btnSource, btnRefresh, btnBack};
        for (int wi = 0; wi < wTop.length; wi++) {
            final int wIdx = wi;
            wTop[wi].setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (wIdx > 0) wTop[wIdx - 1].requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (wIdx + 1 < wTop.length) wTop[wIdx + 1].requestFocus();
                    return true;
                }
                return false;
            });
        }

        // 2. Hero Current Weather (Light Liquid Glass)
        LiquidGlassWidgetLayout heroCard = new LiquidGlassWidgetLayout(this);
        heroCard.setLiquidAccent(0x2038BDF8, 0x10FDE68A, 0.22f);
        heroCard.setOrientation(LinearLayout.HORIZONTAL);
        heroCard.setGravity(Gravity.CENTER_VERTICAL);
        heroCard.setPadding(dp(22), dp(8), dp(22), dp(8));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(8);
        heroCard.setLayoutParams(hlp);

        heroIcon = new android.widget.ImageView(this);
        heroIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams hilp = new LinearLayout.LayoutParams(dp(44), dp(44));
        hilp.rightMargin = dp(16);
        heroIcon.setImageResource(R.drawable.ic_weather_cloud);
        heroIcon.setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        heroCard.addView(heroIcon, hilp);

        heroTemp = tv("--°", 44f, 300, Color.WHITE);
        heroTemp.setIncludeFontPadding(false);
        heroTemp.setPadding(0, 0, dp(22), 0);
        heroCard.addView(heroTemp);

        LinearLayout heroMid = new LinearLayout(this);
        heroMid.setOrientation(LinearLayout.VERTICAL);
        heroMid.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroCond = tv("Memuat prakiraan cuaca...", 20f, 600, Color.WHITE);
        heroMid.addView(heroCond);
        heroMeta = tv("Terasa --° · Kelembapan --% · Angin -- km/j", 12.5f, 400, 0xE6FFFFFF);
        heroMeta.setPadding(0, dp(3), 0, 0);
        heroMid.addView(heroMeta);
        heroCard.addView(heroMid);

        // AQI (Kualitas Udara) compact panel inside Hero card
        LinearLayout aqiCol = new LinearLayout(this);
        aqiCol.setOrientation(LinearLayout.VERTICAL);
        aqiCol.setGravity(Gravity.END);
        aqiCol.setPadding(dp(12), 0, dp(18), 0);
        heroAqiBadge = tv("AQI --", 13.5f, 700, 0xFF4ADE80);
        heroAqiBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable aqiBg = new GradientDrawable();
        aqiBg.setCornerRadius(dp(99));
        aqiBg.setColor(0x224ADE80);
        aqiBg.setStroke(dp(1), 0x664ADE80);
        heroAqiBadge.setBackground(aqiBg);
        aqiCol.addView(heroAqiBadge);
        heroAqiMeta = tv("Memuat AQI...", 10.5f, 500, 0xCCFFFFFF);
        heroAqiMeta.setPadding(0, dp(4), 0, 0);
        aqiCol.addView(heroAqiMeta);
        heroCard.addView(aqiCol);

        heroSun = tv("Terbit --:--\nTerbenam --:--", 12f, 500, 0xE6FFFFFF);
        heroSun.setGravity(Gravity.END);
        heroSun.setLineSpacing(dp(4), 1f);
        heroCard.addView(heroSun);
        root.addView(heroCard);

        // 3. Hourly Strip Header + Horizontal Scroll
        TextView hTitle = tv(L("PRAKIRAAN PER JAM (PELUANG HUJAN)", "HOURLY FORECAST (RAIN CHANCE)"), 10.5f, 600, 0xD9FFFFFF);
        hTitle.setLetterSpacing(0.14f);
        hTitle.setPadding(dp(4), 0, 0, dp(4));
        root.addView(hTitle);

        hourlyScroll = new HorizontalScrollView(this);
        hourlyScroll.setHorizontalScrollBarEnabled(false);
        hourlyScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hourlyScroll.setClipToPadding(true);
        hourlyScroll.setClipChildren(true);
        hourlyScroll.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        hourlyScroll.setClipToOutline(true);
        hourlyScroll.setHorizontalFadingEdgeEnabled(true);
        hourlyScroll.setFadingEdgeLength(dp(48));
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svlp.bottomMargin = dp(6);
        hourlyScroll.setLayoutParams(svlp);

        hourlyRow = new LinearLayout(this);
        hourlyRow.setOrientation(LinearLayout.HORIZONTAL);
        hourlyRow.setClipChildren(false);
        hourlyRow.setClipToPadding(false);
        hourlyRow.setPadding(dp(10), dp(8), dp(10), dp(8));
        hourlyScroll.addView(hourlyRow);
        root.addView(hourlyScroll);

        // 4. 5-Day Forecast Header + 5 Equal Light Liquid Glass Cards
        TextView dTitle = tv(L("PRAKIRAAN 5 HARI KE DEPAN", "5-DAY FORECAST"), 10.5f, 600, 0xD9FFFFFF);
        dTitle.setLetterSpacing(0.14f);
        dTitle.setPadding(dp(4), 0, 0, dp(4));
        root.addView(dTitle);

        dailyRow = new LinearLayout(this);
        dailyRow.setOrientation(LinearLayout.HORIZONTAL);
        dailyRow.setClipChildren(false);
        dailyRow.setClipToPadding(false);
        dailyRow.setPadding(dp(6), dp(6), dp(6), dp(8));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        dailyRow.setLayoutParams(dlp);
        root.addView(dailyRow);

        setContentView(root);
        GlassTheme.enhanceLightReadability(root);
        btnBack.post(() -> btnRefresh.requestFocus());
    }

    private void applyBackdrop(int code, boolean isDay) {
        boolean dark = GlassTheme.isDark(this);
        int[] colors;
        if (!isDay) {
            colors = dark ? new int[]{0xFF070E1E, 0xFF0B162C, 0xFF050912}
                          : new int[]{0xFF1E3558, 0xFF2A4A78, 0xFF182B48};
        } else if (code >= 51) {
            colors = dark ? new int[]{0xFF111C2E, 0xFF16253C, 0xFF0B121F}
                          : new int[]{0xFF2E496E, 0xFF3A5C88, 0xFF253C5C};
        } else if (code >= 2) {
            colors = dark ? new int[]{0xFF122338, 0xFF1A3350, 0xFF0D1829}
                          : new int[]{0xFF2E5480, 0xFF3F6FA2, 0xFF26456B};
        } else {
            colors = dark ? new int[]{0xFF0E294A, 0xFF153D68, 0xFF091B32}
                          : new int[]{0xFF2462A0, 0xFF3482C2, 0xFF1D4F82};
        }
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        root.setBackground(gd);
    }

    private void showWeatherSourceDialog() {
        String cur = KeylessWeatherClient.getSource(this);
        String[][] opts = {
                {KeylessWeatherClient.SRC_AUTO, "Otomatis (BMKG Resmi + MET Norway · Tanpa Key)"},
                {KeylessWeatherClient.SRC_BMKG, "BMKG Resmi Indonesia (Tanpa API Key)"},
                {KeylessWeatherClient.SRC_METNO, "MET Norway / Yr.no Global (Tanpa API Key)"},
                {KeylessWeatherClient.SRC_OPENMETEO, "Open-Meteo (Tanpa API Key)"},
                {KeylessWeatherClient.SRC_ACCUWEATHER, "AccuWeather (Opsional · Pakai API Key)"}
        };
        String[] labels = new String[opts.length];
        for (int i = 0; i < opts.length; i++) {
            labels[i] = (opts[i][0].equals(cur) ? "✓  " : "    ") + opts[i][1];
        }
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView t = (TextView) super.getView(position, convertView, parent);
                t.setTypeface(font(500));
                t.setTextColor(Color.WHITE);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                return t;
            }
        };
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Pilih Sumber Cuaca")
                .setAdapter(ad, (d, which) -> {
                    String pick = opts[which][0];
                    if (KeylessWeatherClient.SRC_ACCUWEATHER.equals(pick) && !AccuWeatherClient.hasApiKey(this)) {
                        KeylessWeatherClient.setSource(this, pick);
                        showAccuWeatherKeyDialog();
                        return;
                    }
                    KeylessWeatherClient.setSource(this, pick);
                    loadForecast();
                })
                .setNeutralButton("Atur Key AccuWeather", (d, w) -> showAccuWeatherKeyDialog())
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void showAccuWeatherKeyDialog() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setHint("Masukkan API Key gratis dari developer.accuweather.com");
        String cur = AccuWeatherClient.getApiKey(this);
        if (!cur.isEmpty()) input.setText(cur);
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("AccuWeather API Key (Privat Lokal)")
                .setMessage("AccuWeather mewajibkan API Key gratis (50 req/hari) dari developer.accuweather.com. Jika kosong atau error, otomatis fallback ke Open-Meteo.")
                .setView(input)
                .setPositiveButton("Simpan", (d, w) -> {
                    AccuWeatherClient.setApiKey(this, input.getText().toString());
                    loadForecast();
                })
                .setNeutralButton("Hapus Key", (d, w) -> {
                    AccuWeatherClient.setApiKey(this, "");
                    loadForecast();
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void loadForecast() {
        DeviceLocation.Info loc = DeviceLocation.get(this);
        if (eyebrowLabel != null) {
            eyebrowLabel.setText(L("PRAKIRAAN CUACA · ", "WEATHER FORECAST · ") + loc.modeLabel().toUpperCase(Locale.ROOT));
        }
        if (cityLabel != null) {
            cityLabel.setText(loc.displayPlace());
        }
        statusLabel.setText("Memperbarui...");
        new Thread(() -> {
            ForecastData data = null;
            String src = KeylessWeatherClient.getSource(this);
            if ((KeylessWeatherClient.SRC_ACCUWEATHER.equals(src) || KeylessWeatherClient.SRC_AUTO.equals(src))
                    && AccuWeatherClient.hasApiKey(this)) {
                data = fetchAccuWeather(loc.lat, loc.lon, loc.city);
            }
            if (data == null && (KeylessWeatherClient.SRC_BMKG.equals(src) || KeylessWeatherClient.SRC_AUTO.equals(src))) {
                KeylessWeatherClient.Snapshot bmkg = KeylessWeatherClient.fetchBmkg(loc.city);
                if (bmkg != null) {
                    data = fromKeylessSnapshot(bmkg);
                    // Enrich BMKG's 3-day window to 5 days using keyless MET Norway or Open-Meteo if needed
                    if (data.days.size() < 5) {
                        ForecastData extra = fetch(loc.lat, loc.lon);
                        if (extra != null) {
                            if (data.sunrise.isEmpty()) data.sunrise = extra.sunrise;
                            if (data.sunset.isEmpty()) data.sunset = extra.sunset;
                            for (int i = data.days.size(); i < extra.days.size(); i++) {
                                data.days.add(extra.days.get(i));
                            }
                        }
                    }
                }
            }
            if (data == null && (KeylessWeatherClient.SRC_METNO.equals(src) || KeylessWeatherClient.SRC_AUTO.equals(src))) {
                KeylessWeatherClient.Snapshot met = KeylessWeatherClient.fetchMetNorway(loc.lat, loc.lon, loc.city);
                if (met != null) {
                    data = fromKeylessSnapshot(met);
                    if (data.sunrise.isEmpty()) {
                        data.sunrise = "06:15";
                        data.sunset = "18:20";
                    }
                }
            }
            if (data == null) {
                data = fetch(loc.lat, loc.lon);
            }
            if (data != null) {
                data.aqi = KeylessWeatherClient.fetchAqiCached(this, loc.lat, loc.lon);
            }
            final ForecastData finalData = data;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (finalData == null) {
                    statusLabel.setText("Gagal memuat cuaca · Periksa Wi-Fi");
                    return;
                }
                bindData(finalData);
            });
        }, "tvhome-weather-5d").start();
    }

    private static ForecastData fromKeylessSnapshot(KeylessWeatherClient.Snapshot snap) {
        ForecastData out = new ForecastData();
        out.sourceName = snap.sourceName;
        out.curTemp = snap.tempC;
        out.feelsLike = snap.feelsLikeC;
        out.humidity = Math.max(0, snap.humidity);
        out.windKmh = Math.max(0, snap.windKmh);
        out.curCode = snap.wmoCode;
        out.curCondText = snap.condText;
        out.isDay = snap.isDay;
        for (KeylessWeatherClient.Slot sl : snap.hours) {
            HourItem h = new HourItem();
            h.time = sl.time;
            h.temp = sl.tempC;
            h.rainPct = sl.rainPct;
            h.code = sl.wmoCode;
            out.hours.add(h);
        }
        for (KeylessWeatherClient.Day dy : snap.days) {
            DayItem d = new DayItem();
            d.dayName = dy.dayName;
            d.dateShort = dy.dateShort;
            d.code = dy.wmoCode;
            d.minT = dy.minT;
            d.maxT = dy.maxT;
            d.rainPct = dy.rainPct;
            out.days.add(d);
        }
        return out;
    }

    private ForecastData fetchAccuWeather(double lat, double lon, String city) {
        try {
            AccuWeatherClient.Current cur = AccuWeatherClient.fetchCurrent(this, lat, lon, city);
            JSONObject dailyRoot = AccuWeatherClient.fetchDaily5Json(this, lat, lon);
            if (cur == null && dailyRoot == null) return null;
            ForecastData out = new ForecastData();
            out.sourceName = "AccuWeather";
            if (cur != null) {
                out.curTemp = cur.tempC;
                out.feelsLike = cur.feelsLikeC;
                out.humidity = Math.max(0, cur.humidity);
                out.windKmh = cur.windKmh;
                out.curCode = cur.wmoCode;
                out.curCondText = cur.textId;
                out.isDay = cur.isDay;
            }
            JSONArray hourly = AccuWeatherClient.fetchHourly12Json(this, lat, lon);
            if (hourly != null) {
                for (int i = 0; i < Math.min(10, hourly.length()); i++) {
                    JSONObject h = hourly.optJSONObject(i);
                    if (h == null) continue;
                    HourItem it = new HourItem();
                    String dt = h.optString("DateTime", "");
                    it.time = dt.length() >= 16 ? dt.substring(11, 16) : dt;
                    JSONObject tObj = h.optJSONObject("Temperature");
                    it.temp = tObj != null ? (int) Math.round(tObj.optDouble("Value", 0)) : 0;
                    it.rainPct = h.optInt("PrecipitationProbability", 0);
                    it.code = AccuWeatherClient.mapAccuIconToWmo(h.optInt("WeatherIcon", 7));
                    out.hours.add(it);
                }
            }
            if (dailyRoot != null) {
                JSONArray arr = dailyRoot.optJSONArray("DailyForecasts");
                SimpleDateFormat inFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
                SimpleDateFormat outFmt = new SimpleDateFormat("dd MMM", new Locale("id", "ID"));
                if (arr != null) {
                    for (int i = 0; i < Math.min(5, arr.length()); i++) {
                        JSONObject dObj = arr.optJSONObject(i);
                        if (dObj == null) continue;
                        if (i == 0) {
                            JSONObject sun = dObj.optJSONObject("Sun");
                            if (sun != null) {
                                String sr = sun.optString("Rise", "");
                                String ss = sun.optString("Set", "");
                                out.sunrise = sr.length() >= 16 ? sr.substring(11, 16) : "";
                                out.sunset = ss.length() >= 16 ? ss.substring(11, 16) : "";
                            }
                        }
                        DayItem item = new DayItem();
                        String ds = dObj.optString("Date", "");
                        String ymd = ds.length() >= 10 ? ds.substring(0, 10) : ds;
                        try {
                            Date parsed = inFmt.parse(ymd);
                            if (parsed != null) {
                                Calendar cal = Calendar.getInstance();
                                cal.setTime(parsed);
                                item.dayName = DAYS_ID[cal.get(Calendar.DAY_OF_WEEK)];
                                item.dateShort = outFmt.format(parsed);
                            }
                        } catch (Throwable ignored) {
                            item.dayName = ymd;
                            item.dateShort = "";
                        }
                        JSONObject temp = dObj.optJSONObject("Temperature");
                        JSONObject minObj = temp != null ? temp.optJSONObject("Minimum") : null;
                        JSONObject maxObj = temp != null ? temp.optJSONObject("Maximum") : null;
                        item.minT = minObj != null ? (int) Math.round(minObj.optDouble("Value", 0)) : 0;
                        item.maxT = maxObj != null ? (int) Math.round(maxObj.optDouble("Value", 0)) : 0;
                        JSONObject dayPart = dObj.optJSONObject("Day");
                        item.code = AccuWeatherClient.mapAccuIconToWmo(dayPart != null ? dayPart.optInt("Icon", 7) : 7);
                        item.rainPct = dayPart != null ? dayPart.optInt("PrecipitationProbability", 0) : 0;
                        out.days.add(item);
                    }
                }
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void bindData(ForecastData d) {
        DeviceLocation.Info loc = DeviceLocation.get(this);
        if (eyebrowLabel != null) {
            eyebrowLabel.setText(L("PRAKIRAAN CUACA · ", "WEATHER FORECAST · ") + d.sourceName.toUpperCase(Locale.ROOT)
                    + " · " + loc.modeLabel().toUpperCase(Locale.ROOT));
        }
        applyBackdrop(d.curCode, d.isDay);
        applyWeatherIcon(heroIcon, d.curCode);
        heroTemp.setText(d.curTemp + "°C");
        heroCond.setText(d.curCondText != null && !d.curCondText.isEmpty() ? d.curCondText : weatherLabelId(d.curCode));
        heroMeta.setText(L("Terasa ", "Feels like ") + d.feelsLike + "°C  ·  "
                + L("Kelembapan ", "Humidity ") + d.humidity + "%  ·  "
                + L("Angin ", "Wind ") + d.windKmh + L(" km/j", " km/h"));
        if (heroAqiBadge != null && heroAqiMeta != null) {
            if (d.aqi != null && d.aqi.usAqi >= 0) {
                int col = KeylessWeatherClient.aqiColor(d.aqi.usAqi);
                heroAqiBadge.setText("AQI " + d.aqi.usAqi + " · " + KeylessWeatherClient.aqiCategoryId(d.aqi.usAqi));
                heroAqiBadge.setTextColor(col);
                GradientDrawable ab = new GradientDrawable();
                ab.setCornerRadius(dp(99));
                ab.setColor((col & 0x00FFFFFF) | 0x22000000);
                ab.setStroke(dp(1), (col & 0x00FFFFFF) | 0x66000000);
                heroAqiBadge.setBackground(ab);
                heroAqiMeta.setText(String.format(Locale.US, "PM2.5 %.1f · PM10 %.1f µg/m³", d.aqi.pm25, d.aqi.pm10));
            } else {
                heroAqiBadge.setText("AQI --");
                heroAqiMeta.setText("Kualitas udara belum tersedia");
            }
        }
        heroSun.setText(L("Terbit  ", "Sunrise  ") + d.sunrise + " WIB\n" + L("Terbenam  ", "Sunset  ") + d.sunset + " WIB");
        String nowStr = new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date());
        statusLabel.setText("Diperbarui " + nowStr + " WIB");

        hourlyRow.removeAllViews();
        for (int i = 0; i < d.hours.size(); i++) {
            HourItem h = d.hours.get(i);
            LiquidGlassWidgetLayout card = new LiquidGlassWidgetLayout(this);
            card.setLiquidAccent(0x1638BDF8, 0x08FFFFFF, 0.5f);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setPadding(dp(11), dp(9), dp(11), dp(9));
            card.setFocusable(true);
            card.setClickable(true);
            card.setOnFocusChangeListener((v, f) -> {
                v.invalidate();
                v.setTranslationZ(f ? dp(6) : 0f);
                v.animate().cancel();
                float s = f ? 1.04f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(125L).setInterpolator(new DecelerateInterpolator(1.6f)).start();
                if (f && hourlyScroll != null) {
                    hourlyScroll.post(() -> {
                        int tx = Math.max(0, v.getLeft() - (hourlyScroll.getWidth() - v.getWidth()) / 2);
                        Object prevAnim = hourlyScroll.getTag();
                        if (prevAnim instanceof ObjectAnimator) ((ObjectAnimator) prevAnim).cancel();
                        ObjectAnimator oa = ObjectAnimator.ofInt(hourlyScroll, "scrollX", hourlyScroll.getScrollX(), tx);
                        oa.setDuration(150L);
                        oa.setInterpolator(new DecelerateInterpolator(1.6f));
                        hourlyScroll.setTag(oa);
                        oa.start();
                    });
                }
            });

            TextView tTime = tv(i == 0 ? "Sekarang" : h.time, 11f, 600, i == 0 ? 0xFF7DD3FC : 0xD9FFFFFF);
            card.addView(tTime);

            android.widget.ImageView tIcon = new android.widget.ImageView(this);
            tIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            applyWeatherIcon(tIcon, h.code);
            LinearLayout.LayoutParams tilp = new LinearLayout.LayoutParams(dp(24), dp(24));
            tilp.topMargin = dp(6);
            tilp.bottomMargin = dp(5);
            card.addView(tIcon, tilp);

            TextView tTemp = tv(h.temp + "°", 16f, 600, Color.WHITE);
            card.addView(tTemp);

            int rainCol = h.rainPct >= 60 ? 0xFF7DD3FC : (h.rainPct >= 30 ? 0xFFBAE6FD : 0xB3FFFFFF);
            TextView tRain = tv("Hujan " + h.rainPct + "%", 10f, 500, rainCol);
            tRain.setPadding(0, dp(2), 0, 0);
            card.addView(tRain);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(94), ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i + 1 < d.hours.size()) lp.rightMargin = dp(9);
            hourlyRow.addView(card, lp);
        }

        dailyRow.removeAllViews();
        for (int i = 0; i < d.days.size(); i++) {
            DayItem day = d.days.get(i);
            LiquidGlassWidgetLayout card = new LiquidGlassWidgetLayout(this);
            card.setLiquidAccent(i == 0 ? 0x224ADE80 : 0x1638BDF8, 0x0AFDE68A, 0.3f);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            card.setPadding(dp(14), dp(10), dp(14), dp(10));
            card.setFocusable(true);
            card.setClickable(true);
            card.setOnFocusChangeListener((v, f) -> {
                v.invalidate();
                v.setTranslationZ(f ? dp(6) : 0f);
                float s = f ? 1.035f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(120).start();
            });

            String dayHeader = (i == 0 ? "Hari Ini" : day.dayName)
                    + (day.dateShort.isEmpty() ? "" : " · " + day.dateShort);
            TextView tDay = tv(dayHeader, 12.5f, 600, i == 0 ? 0xFF86EFAC : Color.WHITE);
            tDay.setSingleLine(true);
            tDay.setGravity(Gravity.START);
            Marquee.apply(tDay);
            card.addView(tDay, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout midRow = new LinearLayout(this);
            midRow.setOrientation(LinearLayout.HORIZONTAL);
            midRow.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mrlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mrlp.topMargin = dp(8);
            mrlp.bottomMargin = dp(6);

            android.widget.ImageView tIc = new android.widget.ImageView(this);
            tIc.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            applyWeatherIcon(tIc, day.code);
            LinearLayout.LayoutParams diclp = new LinearLayout.LayoutParams(dp(26), dp(26));
            diclp.rightMargin = dp(9);
            midRow.addView(tIc, diclp);

            TextView tTemp = tv(day.maxT + "° / " + day.minT + "°", 17.5f, 600, Color.WHITE);
            tTemp.setGravity(Gravity.START);
            tTemp.setSingleLine(true);
            midRow.addView(tTemp);
            card.addView(midRow, mrlp);

            TextView tDesc = tv(weatherLabelId(day.code), 11.5f, 500, 0xE6FFFFFF);
            tDesc.setGravity(Gravity.START);
            tDesc.setSingleLine(true);
            Marquee.apply(tDesc);
            card.addView(tDesc, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView tRain = tv("Hujan " + day.rainPct + "%", 10.5f, 500,
                    day.rainPct >= 60 ? 0xFF7DD3FC : 0xCCFFFFFF);
            tRain.setGravity(Gravity.START);
            tRain.setSingleLine(true);
            tRain.setPadding(0, dp(3), 0, 0);
            card.addView(tRain, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i + 1 < d.days.size()) lp.rightMargin = dp(10);
            dailyRow.addView(card, lp);
        }
    }

    private static ForecastData fetch(double lat, double lon) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(buildApiUrl(lat, lon)).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "CleanYourTV-Weather/1.0");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            JSONObject root = new JSONObject(sb.toString());
            ForecastData out = new ForecastData();

            JSONObject cur = root.getJSONObject("current");
            out.curTemp = (int) Math.round(cur.optDouble("temperature_2m", 0));
            out.feelsLike = (int) Math.round(cur.optDouble("apparent_temperature", out.curTemp));
            out.humidity = cur.optInt("relative_humidity_2m", 0);
            out.windKmh = (int) Math.round(cur.optDouble("wind_speed_10m", 0));
            out.curCode = cur.optInt("weather_code", 0);
            out.isDay = cur.optInt("is_day", 1) == 1;
            String curTimeIso = cur.optString("time", "");

            JSONObject hourly = root.optJSONObject("hourly");
            if (hourly != null) {
                JSONArray hTimes = hourly.optJSONArray("time");
                JSONArray hTemps = hourly.optJSONArray("temperature_2m");
                JSONArray hRain = hourly.optJSONArray("precipitation_probability");
                JSONArray hCodes = hourly.optJSONArray("weather_code");
                int startIdx = 0;
                if (hTimes != null && curTimeIso.length() >= 13) {
                    String prefix = curTimeIso.substring(0, 13);
                    for (int i = 0; i < hTimes.length(); i++) {
                        if (hTimes.optString(i, "").startsWith(prefix)) {
                            startIdx = i;
                            break;
                        }
                    }
                }
                if (hTimes != null) {
                    for (int i = startIdx; i < Math.min(hTimes.length(), startIdx + 10); i++) {
                        HourItem item = new HourItem();
                        String ts = hTimes.optString(i, "");
                        item.time = ts.length() >= 16 ? ts.substring(11, 16) : ts;
                        item.temp = hTemps != null ? (int) Math.round(hTemps.optDouble(i, 0)) : 0;
                        item.rainPct = hRain != null ? hRain.optInt(i, 0) : 0;
                        item.code = hCodes != null ? hCodes.optInt(i, 0) : 0;
                        out.hours.add(item);
                    }
                }
            }

            JSONObject daily = root.optJSONObject("daily");
            if (daily != null) {
                JSONArray dTimes = daily.optJSONArray("time");
                JSONArray dCodes = daily.optJSONArray("weather_code");
                JSONArray dMax = daily.optJSONArray("temperature_2m_max");
                JSONArray dMin = daily.optJSONArray("temperature_2m_min");
                JSONArray dRain = daily.optJSONArray("precipitation_probability_max");
                JSONArray sr = daily.optJSONArray("sunrise");
                JSONArray ss = daily.optJSONArray("sunset");
                if (sr != null && sr.length() > 0) {
                    String s = sr.optString(0, "");
                    out.sunrise = s.length() >= 16 ? s.substring(11, 16) : s;
                }
                if (ss != null && ss.length() > 0) {
                    String s = ss.optString(0, "");
                    out.sunset = s.length() >= 16 ? s.substring(11, 16) : s;
                }
                SimpleDateFormat inFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
                SimpleDateFormat outFmt = new SimpleDateFormat("dd MMM", new Locale("id", "ID"));
                if (dTimes != null) {
                    for (int i = 0; i < Math.min(5, dTimes.length()); i++) {
                        DayItem item = new DayItem();
                        String ds = dTimes.optString(i, "");
                        try {
                            Date parsed = inFmt.parse(ds);
                            Calendar cal = Calendar.getInstance();
                            cal.setTime(parsed);
                            item.dayName = DAYS_ID[cal.get(Calendar.DAY_OF_WEEK)];
                            item.dateShort = outFmt.format(parsed);
                        } catch (Throwable ignored) {
                            item.dayName = ds;
                            item.dateShort = "";
                        }
                        item.code = dCodes != null ? dCodes.optInt(i, 0) : 0;
                        item.maxT = dMax != null ? (int) Math.round(dMax.optDouble(i, 0)) : 0;
                        item.minT = dMin != null ? (int) Math.round(dMin.optDouble(i, 0)) : 0;
                        item.rainPct = dRain != null ? dRain.optInt(i, 0) : 0;
                        out.days.add(item);
                    }
                }
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void applyWeatherIcon(android.widget.ImageView iv, int code) {
        if (code == 0 || code == 1) {
            iv.setImageResource(R.drawable.ic_weather_sun);
            iv.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFDE047));
        } else if (code >= 51) {
            iv.setImageResource(R.drawable.ic_weather_rain);
            iv.setImageTintList(android.content.res.ColorStateList.valueOf(code >= 95 ? 0xFFFBBF24 : 0xFF7DD3FC));
        } else {
            iv.setImageResource(R.drawable.ic_weather_cloud);
            iv.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFE2E8F0));
        }
    }

    private static String weatherLabelId(int code) {
        if (code == 0) return "Cerah";
        if (code == 1) return "Cerah Berawan";
        if (code == 2) return "Berawan Sebagian";
        if (code == 3) return "Mendung";
        if (code == 45 || code == 48) return "Berkabut";
        if (code >= 51 && code <= 55) return "Gerimis";
        if (code == 61 || code == 80) return "Hujan Ringan";
        if (code == 63 || code == 81) return "Hujan Sedang";
        if (code == 65 || code == 82) return "Hujan Lebat";
        if (code >= 95) return "Hujan Petir";
        return "Berawan";
    }

    private TextView makeActionPill(String text, Runnable onClick) {
        TextView btn = tv(text, 12.5f, 600, Color.WHITE);
        btn.setPadding(dp(16), dp(8), dp(16), dp(8));
        btn.setFocusable(true);
        btn.setClickable(true);
        stylePill(btn, false);
        btn.setOnFocusChangeListener((v, f) -> {
            stylePill(btn, f);
            float s = f ? 1.05f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(120).start();
        });
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void stylePill(TextView btn, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            btn.setTextColor(0xFF0A0D14);
        } else {
            bg.setColor(0x2BFFFFFF);
            bg.setStroke(dp(1), 0x45FFFFFF);
            btn.setTextColor(Color.WHITE);
        }
        btn.setBackground(bg);
    }

    private TextView tv(String text, float sp, int weight, int color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        v.setTypeface(font(weight));
        return v;
    }

    private Typeface font(int weight) {
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            return Typeface.DEFAULT;
        }
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void finish() {
        super.finish();
        MotionFX.finishHub(this);
    }
}
