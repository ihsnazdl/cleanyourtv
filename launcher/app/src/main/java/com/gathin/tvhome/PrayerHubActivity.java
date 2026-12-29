package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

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
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Full-screen Apple TV Liquid Glass Prayer Times screen powered 100% by official Kemenag RI
 * schedules (same exact source as the Home widget & floating Adzan popup), with live countdown,
 * all 7 daily times (Imsak -> Isya), upcoming 5-day Kemenag table, location switcher & popup test.
 */
public final class PrayerHubActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private float density;
    private PrayerHome prayerHome;

    private TextView eyebrowLabel;
    private TextView cityLabel;
    private TextView clockTv;
    private TextView dateTv;
    private TextView nextTitleTv;
    private TextView nextTimeTv;
    private TextView nextCountTv;
    private View progressFill;
    private FrameLayout progressTrack;
    private LinearLayout cardsRow;
    private LinearLayout tableBox;
    private TextView statusLabel;
    private TextView btnSlideDuration;
    private FrameLayout rootFrame;
    private LinearLayout mainContent;
    private FrameLayout slideOverlay;

    private final Runnable secondTick = new Runnable() {
        @Override
        public void run() {
            updateClockAndCountdown();
            main.postDelayed(this, 1000L);
        }
    };

    private static final class DayRow {
        String dateLabel;
        String imsak, subuh, dzuhur, ashar, maghrib, isya;
        boolean today;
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
        prayerHome = new PrayerHome(this, main, this::renderToday);
        prayerHome.start();
        loadFiveDayKemenag();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
        main.removeCallbacks(secondTick);
        main.post(secondTick);
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(secondTick);
        TvWebRemoteServer.clearActiveActivity(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (prayerHome != null) prayerHome.shutdown();
        super.onDestroy();
    }

    private void buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setClipChildren(false);
        rootFrame.setClipToPadding(false);
        LinearLayout root = new LinearLayout(this);
        mainContent = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(dp(44), dp(22), dp(44), dp(20));
        root.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF06211B, 0xFF071620, 0xFF0B111E}
        ));

        // 1. Header Bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);
        top.setClipToPadding(false);
        top.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(12);
        top.setLayoutParams(tlp);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        DeviceLocation.Info loc = DeviceLocation.get(this);
        eyebrowLabel = tv(L("JADWAL SHOLAT · RESMI KEMENAG RI · ", "PRAYER TIMES · OFFICIAL KEMENAG · ")
                + loc.modeLabel().toUpperCase(Locale.ROOT),
                10.5f, 600, 0xFF86EFAC);
        eyebrowLabel.setLetterSpacing(0.15f);
        titleWrap.addView(eyebrowLabel);

        cityLabel = tv(loc.displayPlace(), 21f, 600, Color.WHITE);
        cityLabel.setPadding(0, dp(2), 0, 0);
        titleWrap.addView(cityLabel);
        top.addView(titleWrap);

        statusLabel = tv("", 11f, 500, 0xCCFFFFFF);
        statusLabel.setPadding(0, 0, dp(10), 0);
        statusLabel.setVisibility(View.GONE);
        top.addView(statusLabel);

        TextView btnLoc = makePill(L("Lokasi", "Location"), () -> LocationSettingsDialog.show(this, () -> {
            if (prayerHome != null) prayerHome.read();
            loadFiveDayKemenag();
        }));
        addBtnWithMargin(top, btnLoc, 8);

        btnSlideDuration = makePill(PrayerHome.slideSummaryLabel(this), () ->
                PopupDurations.showDialog(this, () ->
                        btnSlideDuration.setText(PrayerHome.slideSummaryLabel(this))));
        addBtnWithMargin(top, btnSlideDuration, 8);

        TextView btnPopup = makePill(L("Tes Popup", "Test Popup"), this::previewPopupNow);
        addBtnWithMargin(top, btnPopup, 8);

        TextView btnExt = makePill(L("App Lain", "Other App"), this::openExternalPrayerApp);
        addBtnWithMargin(top, btnExt, 8);

        TextView btnBack = makePill(L("← Kembali", "← Back"), this::finish);
        top.addView(btnBack);
        root.addView(top);

        // Lock 4-way D-pad edges across top pills so focus never escapes or jumps randomly
        final View[] pTop = {btnLoc, btnSlideDuration, btnPopup, btnExt, btnBack};
        for (int pi = 0; pi < pTop.length; pi++) {
            final int pIdx = pi;
            pTop[pi].setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (pIdx > 0) pTop[pIdx - 1].requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (pIdx + 1 < pTop.length) pTop[pIdx + 1].requestFocus();
                    return true;
                }
                return false;
            });
        }

        // 2. Hero Live Countdown Liquid Glass Card
        LiquidGlassWidgetLayout hero = new LiquidGlassWidgetLayout(this);
        hero.setLiquidAccent(0x264ADE80, 0x10FDE68A, 0.25f);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(24), dp(14), dp(24), dp(14));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(12);
        hero.setLayoutParams(hlp);

        LinearLayout heroLeft = new LinearLayout(this);
        heroLeft.setOrientation(LinearLayout.VERTICAL);
        heroLeft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clockTv = tv("--:--:--", 40f, 300, Color.WHITE);
        clockTv.setIncludeFontPadding(false);
        clockTv.setFontFeatureSettings("tnum");
        heroLeft.addView(clockTv);

        dateTv = tv("Memuat tanggal...", 12.5f, 500, 0xCCFFFFFF);
        dateTv.setPadding(0, dp(3), 0, 0);
        heroLeft.addView(dateTv);
        hero.addView(heroLeft);

        LinearLayout heroRight = new LinearLayout(this);
        heroRight.setOrientation(LinearLayout.VERTICAL);
        heroRight.setGravity(Gravity.END);

        nextTitleTv = tv(L("SHOLAT BERIKUTNYA", "NEXT PRAYER"), 10.5f, 600, 0xFF86EFAC);
        nextTitleTv.setLetterSpacing(0.14f);
        heroRight.addView(nextTitleTv);

        nextTimeTv = tv("-- --:--", 28f, 600, Color.WHITE);
        nextTimeTv.setIncludeFontPadding(false);
        nextTimeTv.setPadding(0, dp(2), 0, 0);
        heroRight.addView(nextTimeTv);

        nextCountTv = tv("Menghitung mundur...", 12.5f, 600, 0xFF4ADE80);
        nextCountTv.setPadding(0, dp(2), 0, dp(6));
        heroRight.addView(nextCountTv);

        progressTrack = new FrameLayout(this);
        GradientDrawable trBg = new GradientDrawable();
        trBg.setCornerRadius(dp(3));
        trBg.setColor(0x33FFFFFF);
        progressTrack.setBackground(trBg);
        progressFill = new View(this);
        GradientDrawable flBg = new GradientDrawable();
        flBg.setCornerRadius(dp(3));
        flBg.setColor(0xFF4ADE80);
        progressFill.setBackground(flBg);
        progressTrack.addView(progressFill, new FrameLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.MATCH_PARENT));
        heroRight.addView(progressTrack, new LinearLayout.LayoutParams(dp(260), dp(5)));

        hero.addView(heroRight);
        root.addView(hero);

        // 3. Today's 7 Prayer Times Cards (Imsak -> Isya)
        TextView sec1 = tv(L("JADWAL HARI INI (KEMENAG RI)", "TODAY'S SCHEDULE (KEMENAG RI)"), 10.5f, 600, 0xCCFFFFFF);
        sec1.setLetterSpacing(0.14f);
        sec1.setPadding(dp(4), 0, 0, dp(8));
        root.addView(sec1);

        cardsRow = new LinearLayout(this);
        cardsRow.setOrientation(LinearLayout.HORIZONTAL);
        cardsRow.setClipChildren(false);
        cardsRow.setClipToPadding(false);
        cardsRow.setPadding(dp(4), dp(7), dp(4), dp(7));
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(110));
        crlp.bottomMargin = dp(8);
        cardsRow.setLayoutParams(crlp);
        root.addView(cardsRow);

        // 4. 5-Day Official Kemenag Schedule Table
        TextView sec2 = tv(L("JADWAL 5 HARI KE DEPAN (BIMAS ISLAM KEMENAG)", "NEXT 5 DAYS SCHEDULE"), 10.5f, 600, 0xCCFFFFFF);
        sec2.setLetterSpacing(0.14f);
        sec2.setPadding(dp(4), 0, 0, dp(8));
        root.addView(sec2);

        LiquidGlassWidgetLayout tableCard = new LiquidGlassWidgetLayout(this);
        tableCard.setLiquidAccent(0x1638BDF8, 0x0A4ADE80, 0.72f);
        tableCard.setOrientation(LinearLayout.VERTICAL);
        tableCard.setPadding(dp(18), dp(10), dp(18), dp(10));
        tableBox = new LinearLayout(this);
        tableBox.setOrientation(LinearLayout.VERTICAL);
        tableCard.addView(tableBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(tableCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        rootFrame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        slideOverlay = new FrameLayout(this);
        slideOverlay.setVisibility(View.GONE);
        rootFrame.addView(slideOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(rootFrame);
        btnPopup.post(btnBack::requestFocus);
    }

    private void showSlideDurationOverlay() {
        if (slideOverlay == null) return;
        final int[] schedChoices = {0, 5, 8, 10, 15, 20, 30, 45, 60};
        final int[] ayahChoices = {5, 8, 10, 15, 20, 30, 45, 60};
        final int[] curSched = {PrayerHome.getSlideScheduleSec(this)};
        final int[] curAyah = {PrayerHome.getSlideAyahSec(this)};

        if (mainContent != null) {
            mainContent.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }

        slideOverlay.removeAllViews();
        slideOverlay.setBackgroundColor(0xDE040810);
        slideOverlay.setClipChildren(false);
        slideOverlay.setClipToPadding(false);
        slideOverlay.setClickable(true);

        LinearLayout modal = new LinearLayout(this);
        modal.setOrientation(LinearLayout.VERTICAL);
        modal.setClipChildren(false);
        modal.setClipToPadding(false);
        modal.setPadding(dp(28), dp(24), dp(28), dp(24));
        GradientDrawable modalBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xF6102322, 0xF60C1626}
        );
        modalBg.setCornerRadius(dp(22));
        modalBg.setStroke(dp(1), 0x48FFFFFF);
        modal.setBackground(modalBg);

        TextView kicker = tv("SETELAN WIDGET JADWAL SHOLAT", 10.5f, 600, 0xFF86EFAC);
        kicker.setLetterSpacing(0.14f);
        modal.addView(kicker);

        TextView title = tv("Durasi Pergantian Slide Widget", 20f, 700, Color.WHITE);
        title.setPadding(0, dp(3), 0, dp(4));
        modal.addView(title);

        TextView desc = tv("Atur berapa lama masing-masing slide tampil otomatis di beranda TV. Pilih 'Manual' jika hanya ingin ganti lewat Tahan OK / CH±.",
                12f, 400, 0xCCFFFFFF);
        desc.setPadding(0, 0, 0, dp(16));
        modal.addView(desc);

        // Row 1: Slide 1 (Jadwal Sholat)
        final TextView schedValTv = tv("", 15f, 700, 0xFF4ADE80);
        schedValTv.setGravity(Gravity.CENTER);
        schedValTv.setMinWidth(dp(140));
        Runnable refreshSched = () -> schedValTv.setText(curSched[0] <= 0 ? "Manual (Off)" : curSched[0] + " detik");
        refreshSched.run();

        TextView[] row1Btns = new TextView[2];
        LinearLayout row1 = buildDurationRow(
                "Slide 1 · Jadwal Sholat",
                "Waktu tampil jadwal sholat & hitung mundur",
                schedValTv,
                () -> { curSched[0] = stepChoice(schedChoices, curSched[0], -1); refreshSched.run(); },
                () -> { curSched[0] = stepChoice(schedChoices, curSched[0], 1); refreshSched.run(); },
                row1Btns
        );
        modal.addView(row1);

        // Row 2: Slide 2 (Potongan Ayat Pilihan)
        final TextView ayahValTv = tv("", 15f, 700, 0xFF7DD3FC);
        ayahValTv.setGravity(Gravity.CENTER);
        ayahValTv.setMinWidth(dp(140));
        Runnable refreshAyah = () -> ayahValTv.setText(curAyah[0] + " detik");
        refreshAyah.run();

        TextView[] row2Btns = new TextView[2];
        LinearLayout row2 = buildDurationRow(
                "Slide 2 · Potongan Ayat Pilihan",
                "Waktu tampil ayat Al-Qur'an & terjemahan Kemenag",
                ayahValTv,
                () -> { curAyah[0] = stepChoice(ayahChoices, curAyah[0], -1); refreshAyah.run(); },
                () -> { curAyah[0] = stepChoice(ayahChoices, curAyah[0], 1); refreshAyah.run(); },
                row2Btns
        );
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(10);
        modal.addView(row2, r2lp);

        // Footer Actions
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(20);
        actions.setLayoutParams(alp);

        TextView btnReset = makePill("Default (15d/10d)", () -> {
            curSched[0] = PrayerHome.DEFAULT_SLIDE_SCHEDULE_SEC;
            curAyah[0] = PrayerHome.DEFAULT_SLIDE_AYAH_SEC;
            refreshSched.run();
            refreshAyah.run();
        });
        btnReset.setId(View.generateViewId());
        addBtnWithMargin(actions, btnReset, 10);

        TextView btnCancel = makePill("Batal", this::closeSlideDurationOverlay);
        btnCancel.setId(View.generateViewId());
        addBtnWithMargin(actions, btnCancel, 10);

        TextView btnSave = makePill("Simpan & Terapkan", () -> {
            PrayerHome.setSlideDurations(this, curSched[0], curAyah[0]);
            if (btnSlideDuration != null) btnSlideDuration.setText(PrayerHome.slideSummaryLabel(this));
            Toast.makeText(this, "Durasi slide widget disimpan (" + PrayerHome.slideSummaryLabel(this) + ")",
                    Toast.LENGTH_SHORT).show();
            closeSlideDurationOverlay();
        });
        btnSave.setId(View.generateViewId());
        actions.addView(btnSave);
        modal.addView(actions);

        // Explicit 4-way D-pad focus graph inside modal so focus never leaks or jumps!
        TextView m1 = row1Btns[0], p1 = row1Btns[1];
        TextView m2 = row2Btns[0], p2 = row2Btns[1];
        m1.setNextFocusUpId(m1.getId());
        m1.setNextFocusDownId(m2.getId());
        m1.setNextFocusLeftId(m1.getId());
        m1.setNextFocusRightId(p1.getId());

        p1.setNextFocusUpId(p1.getId());
        p1.setNextFocusDownId(p2.getId());
        p1.setNextFocusLeftId(m1.getId());
        p1.setNextFocusRightId(p1.getId());

        m2.setNextFocusUpId(m1.getId());
        m2.setNextFocusDownId(btnReset.getId());
        m2.setNextFocusLeftId(m2.getId());
        m2.setNextFocusRightId(p2.getId());

        p2.setNextFocusUpId(p1.getId());
        p2.setNextFocusDownId(btnSave.getId());
        p2.setNextFocusLeftId(m2.getId());
        p2.setNextFocusRightId(p2.getId());

        btnReset.setNextFocusUpId(m2.getId());
        btnReset.setNextFocusDownId(btnReset.getId());
        btnReset.setNextFocusLeftId(btnReset.getId());
        btnReset.setNextFocusRightId(btnCancel.getId());

        btnCancel.setNextFocusUpId(m2.getId());
        btnCancel.setNextFocusDownId(btnCancel.getId());
        btnCancel.setNextFocusLeftId(btnReset.getId());
        btnCancel.setNextFocusRightId(btnSave.getId());

        btnSave.setNextFocusUpId(p2.getId());
        btnSave.setNextFocusDownId(btnSave.getId());
        btnSave.setNextFocusLeftId(btnCancel.getId());
        btnSave.setNextFocusRightId(btnSave.getId());

        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.gravity = Gravity.CENTER;
        slideOverlay.addView(modal, mlp);
        slideOverlay.setVisibility(View.VISIBLE);
        p1.post(p1::requestFocus);
    }

    private LinearLayout buildDurationRow(String label, String sub, TextView valTv,
                                          Runnable onDec, Runnable onInc, TextView[] outBtns) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(0x1AFFFFFF);
        bg.setStroke(dp(1), 0x26FFFFFF);
        row.setBackground(bg);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        left.addView(tv(label, 14f, 600, Color.WHITE));
        left.addView(tv(sub, 11f, 400, 0x99FFFFFF));
        row.addView(left);

        TextView minus = makePill("−", onDec);
        minus.setId(View.generateViewId());
        row.addView(minus);
        row.addView(valTv);
        TextView plus = makePill("+", onInc);
        plus.setId(View.generateViewId());
        row.addView(plus);
        if (outBtns != null && outBtns.length >= 2) {
            outBtns[0] = minus;
            outBtns[1] = plus;
        }
        return row;
    }

    private static int stepChoice(int[] choices, int current, int delta) {
        int bestIdx = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < choices.length; i++) {
            int d = Math.abs(choices[i] - current);
            if (d < bestDist) {
                bestDist = d;
                bestIdx = i;
            }
        }
        int next = ((bestIdx + delta) % choices.length + choices.length) % choices.length;
        return choices[next];
    }

    private void closeSlideDurationOverlay() {
        if (slideOverlay != null) {
            slideOverlay.setVisibility(View.GONE);
            slideOverlay.removeAllViews();
        }
        if (mainContent != null) {
            mainContent.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        }
        if (btnSlideDuration != null) btnSlideDuration.requestFocus();
    }

    private void addBtnWithMargin(LinearLayout row, View btn, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(rightDp);
        row.addView(btn, lp);
    }

    private void renderToday() {
        PrayerHome.Data d = prayerHome != null ? prayerHome.data() : null;
        DeviceLocation.Info loc = DeviceLocation.get(this);
        eyebrowLabel.setText(L("JADWAL SHOLAT · RESMI KEMENAG RI · ", "PRAYER TIMES · OFFICIAL KEMENAG · ")
                + loc.modeLabel().toUpperCase(Locale.ROOT));
        cityLabel.setText(d != null && !d.place.isEmpty() ? d.place : loc.displayPlace());
        if (d == null) return;

        statusLabel.setText("Sumber: Kemenag RI · Akurat");
        int nextIdx = findNextIdx(d);

        String[] names = {"Imsak", "Subuh", "Syuruq", "Dzuhur", "Ashar", "Maghrib", "Isya"};
        String[] times = {
                PrayerHome.imsakTime(d),
                d.times[0], d.times[1], d.times[2], d.times[3], d.times[4], d.times[5]
        };
        int[] cardMapIdx = {-1, 0, 1, 2, 3, 4, 5}; // maps to d.times index

        cardsRow.removeAllViews();
        for (int i = 0; i < names.length; i++) {
            boolean isNext = (cardMapIdx[i] == nextIdx);
            LiquidGlassWidgetLayout card = new LiquidGlassWidgetLayout(this);
            card.setLiquidAccent(isNext ? 0x3A4ADE80 : 0x16FFFFFF, isNext ? 0x18FDE68A : 0x06FFFFFF, 0.4f);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPadding(dp(8), dp(10), dp(8), dp(10));
            card.setFocusable(true);
            card.setClickable(true);
            card.setOnFocusChangeListener((v, f) -> {
                v.setTranslationZ(f ? dp(6) : 0f);
                v.invalidate();
                float s = f ? 1.045f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(120).start();
            });

            TextView tName = tv(names[i].toUpperCase(Locale.ROOT), 10.5f, 600,
                    isNext ? 0xFF86EFAC : 0xCCFFFFFF);
            tName.setLetterSpacing(0.12f);
            card.addView(tName);

            TextView tTime = tv(times[i], 22f, isNext ? 700 : 500, Color.WHITE);
            tTime.setFontFeatureSettings("tnum");
            tTime.setPadding(0, dp(4), 0, 0);
            card.addView(tTime);

            if (isNext) {
                TextView badge = tv("BERIKUTNYA", 9f, 700, 0xFF4ADE80);
                badge.setLetterSpacing(0.10f);
                badge.setPadding(0, dp(2), 0, 0);
                card.addView(badge);
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i + 1 < names.length) lp.rightMargin = dp(8);
            cardsRow.addView(card, lp);
        }
        updateClockAndCountdown();
    }

    private void updateClockAndCountdown() {
        Calendar now = Calendar.getInstance();
        clockTv.setText(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(now.getTime()));
        PrayerHome.Data d = prayerHome != null ? prayerHome.data() : null;
        String greg = new SimpleDateFormat("EEEE, d MMMM yyyy", new Locale("id", "ID")).format(now.getTime());
        if (d != null && d.hijri != null && !d.hijri.isEmpty()) {
            dateTv.setText(greg + "  ·  " + d.hijri);
        } else {
            dateTv.setText(greg);
        }
        if (d == null) return;

        int nowSec = now.get(Calendar.HOUR_OF_DAY) * 3600
                + now.get(Calendar.MINUTE) * 60 + now.get(Calendar.SECOND);
        int nextIdx = findNextIdx(d);
        String[] labels = {"Subuh", "Syuruq", "Dzuhur", "Ashar", "Maghrib", "Isya"};
        int targetSec = d.minutes[nextIdx] * 60;
        int prevIdx = nextIdx == 0 ? 5 : (nextIdx == 2 ? 0 : nextIdx - 1);
        int prevSec = d.minutes[prevIdx] * 60;
        int diffSec = targetSec - nowSec;
        if (diffSec <= 0) diffSec += 24 * 3600;
        int spanSec = targetSec - prevSec;
        if (spanSec <= 0) spanSec += 24 * 3600;
        float frac = Math.max(0.05f, Math.min(1f, 1f - (diffSec / (float) Math.max(1, spanSec))));

        int h = diffSec / 3600;
        int m = (diffSec % 3600) / 60;
        int s = diffSec % 60;
        nextTitleTv.setText("MENUNGGU WAKTU SHOLAT · KEMENAG RI");
        nextTimeTv.setText(labels[nextIdx] + "  " + d.times[nextIdx] + " WIB");
        nextCountTv.setText(h > 0
                ? String.format(Locale.ROOT, "dalam %dj %02dm %02dd", h, m, s)
                : String.format(Locale.ROOT, "dalam %dm %02dd", m, s));

        int tw = progressTrack.getWidth();
        if (tw > 0) {
            int fw = Math.max(dp(10), Math.round(tw * frac));
            if (progressFill.getLayoutParams().width != fw) {
                progressFill.getLayoutParams().width = fw;
                progressFill.requestLayout();
            }
        }
    }

    private static int findNextIdx(PrayerHome.Data d) {
        Calendar now = Calendar.getInstance();
        int nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        int[] five = {0, 2, 3, 4, 5};
        for (int idx : five) {
            if (d.minutes[idx] > nowMin) return idx;
        }
        return 0;
    }

    private void loadFiveDayKemenag() {
        DeviceLocation.Info loc = DeviceLocation.get(this);
        new Thread(() -> {
            List<DayRow> rows = fetchKemenag5Days(loc.city, loc.lat, loc.lon);
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                renderTable(rows);
            });
        }, "tvhome-prayer-5d").start();
    }

    private void renderTable(List<DayRow> rows) {
        tableBox.removeAllViews();
        tableBox.addView(makeTableRow("TANGGAL", "IMSAK", "SUBUH", "DZUHUR", "ASHAR", "MAGHRIB", "ISYA", true, false));
        View div = new View(this);
        div.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.topMargin = dp(4);
        dlp.bottomMargin = dp(4);
        tableBox.addView(div, dlp);

        if (rows == null || rows.isEmpty()) {
            TextView empty = tv("Jadwal 5 hari Kemenag belum tersedia offline · Cek koneksi Wi-Fi", 12f, 400, 0xAAFFFFFF);
            empty.setPadding(dp(4), dp(12), dp(4), dp(8));
            tableBox.addView(empty);
            return;
        }
        for (DayRow r : rows) {
            tableBox.addView(makeTableRow(r.dateLabel, r.imsak, r.subuh, r.dzuhur, r.ashar, r.maghrib, r.isya, false, r.today));
        }
    }

    private LinearLayout makeTableRow(String c0, String c1, String c2, String c3,
                                      String c4, String c5, String c6, boolean header, boolean today) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(header ? 4 : 6), dp(8), dp(header ? 4 : 6));
        if (today) {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(0x284ADE80);
            row.setBackground(bg);
        }
        String[] cols = {c0, c1, c2, c3, c4, c5, c6};
        float[] weights = {2.1f, 1f, 1f, 1f, 1f, 1f, 1f};
        for (int i = 0; i < cols.length; i++) {
            int col = header ? 0xAAFFFFFF : (today ? (i == 0 ? 0xFF86EFAC : Color.WHITE) : 0xE6FFFFFF);
            TextView cell = tv(cols[i], header ? 10.5f : 13f, header || today ? 600 : 400, col);
            cell.setGravity(i == 0 ? Gravity.START : Gravity.CENTER);
            cell.setFontFeatureSettings("tnum");
            cell.setSingleLine(true);
            row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weights[i]));
        }
        return row;
    }

    private static List<DayRow> fetchKemenag5Days(String city, double lat, double lon) {
        List<DayRow> out = new ArrayList<>();
        try {
            String cleanCity = (city == null ? "Pematangsiantar" : city)
                    .replace("Kota ", "").replace("Kabupaten ", "").replace("Kab. ", "").trim();
            String searchRaw = httpGet("https://api.myquran.com/v2/sholat/kota/cari/" + URLEncoder.encode(cleanCity, "UTF-8"));
            String cityId = "";
            if (searchRaw != null) {
                JSONArray arr = new JSONObject(searchRaw).optJSONArray("data");
                if (arr != null && arr.length() > 0) cityId = arr.getJSONObject(0).optString("id", "");
            }
            Calendar cal = Calendar.getInstance();
            SimpleDateFormat dayFmt = new SimpleDateFormat("EEE, dd MMM", new Locale("id", "ID"));
            if (!cityId.isEmpty()) {
                for (int offset = 0; offset < 5; offset++) {
                    Calendar c = (Calendar) cal.clone();
                    c.add(Calendar.DAY_OF_MONTH, offset);
                    String url = String.format(Locale.US, "https://api.myquran.com/v2/sholat/jadwal/%s/%04d/%02d/%02d",
                            cityId, c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
                    String raw = httpGet(url);
                    if (raw == null) continue;
                    JSONObject data = new JSONObject(raw).optJSONObject("data");
                    JSONObject j = data != null ? data.optJSONObject("jadwal") : null;
                    if (j == null) continue;
                    DayRow r = new DayRow();
                    r.today = (offset == 0);
                    r.dateLabel = (offset == 0 ? "Hari Ini · " : "") + dayFmt.format(c.getTime());
                    r.imsak = j.optString("imsak", "--:--");
                    r.subuh = j.optString("subuh", "--:--");
                    r.dzuhur = j.optString("dzuhur", "--:--");
                    r.ashar = j.optString("ashar", "--:--");
                    r.maghrib = j.optString("maghrib", "--:--");
                    r.isya = j.optString("isya", "--:--");
                    out.add(r);
                }
            }
            if (!out.isEmpty()) return out;

            // Fallback: AlAdhan official Kemenag RI method=20 calendar
            String url = String.format(Locale.US,
                    "https://api.aladhan.com/v1/calendar/%04d/%02d?latitude=%.5f&longitude=%.5f&method=20",
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, lat, lon);
            String raw = httpGet(url);
            if (raw != null) {
                JSONArray arr = new JSONObject(raw).optJSONArray("data");
                int todayDay = cal.get(Calendar.DAY_OF_MONTH);
                if (arr != null) {
                    for (int offset = 0; offset < 5; offset++) {
                        int idx = todayDay - 1 + offset;
                        if (idx < 0 || idx >= arr.length()) break;
                        JSONObject item = arr.optJSONObject(idx);
                        JSONObject t = item != null ? item.optJSONObject("timings") : null;
                        if (t == null) continue;
                        Calendar c = (Calendar) cal.clone();
                        c.add(Calendar.DAY_OF_MONTH, offset);
                        DayRow r = new DayRow();
                        r.today = (offset == 0);
                        r.dateLabel = (offset == 0 ? "Hari Ini · " : "") + dayFmt.format(c.getTime());
                        r.imsak = hm(t.optString("Imsak", "--:--"));
                        r.subuh = hm(t.optString("Fajr", "--:--"));
                        r.dzuhur = hm(t.optString("Dhuhr", "--:--"));
                        r.ashar = hm(t.optString("Asr", "--:--"));
                        r.maghrib = hm(t.optString("Maghrib", "--:--"));
                        r.isya = hm(t.optString("Isha", "--:--"));
                        out.add(r);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String hm(String s) {
        if (s == null) return "--:--";
        int sp = s.indexOf(' ');
        return sp > 0 ? s.substring(0, sp) : s;
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.1");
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

    private void previewPopupNow() {
        PrayerHome.Data d = prayerHome != null ? prayerHome.data() : null;
        if (d == null) {
            Toast.makeText(this, "Jadwal sholat belum termuat", Toast.LENGTH_SHORT).show();
            return;
        }
        int idx = findNextIdx(d);
        String[] keys = {"Fajr", "Sunrise", "Dhuhr", "Asr", "Maghrib", "Isha"};
        String[] labels = {"Subuh", "Syuruq", "Dzuhur", "Ashar", "Maghrib", "Isya"};
        try {
            Intent i = new Intent();
            i.setClassName("com.majnioui.tv.prayer", "com.majnioui.tv.prayer.MainActivity");
            i.putExtra("preview_popup", true);
            i.putExtra("prayer_name", keys[idx]);
            i.putExtra("prayer_time", d.times[idx]);
            i.putExtra("place", d.place);
            i.putExtra("duration_seconds", PopupDurations.prayerSec(this));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            LiveScoreService.showCustomBanner(this, "Waktu Sholat · Kemenag RI",
                    labels[idx] + " " + d.times[idx] + " WIB · " + d.place, 12);
        }
    }

    private void openExternalPrayerApp() {
        try {
            Intent i = getPackageManager().getLeanbackLaunchIntentForPackage("com.majnioui.tv.prayer");
            if (i == null) i = getPackageManager().getLaunchIntentForPackage("com.majnioui.tv.prayer");
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } else {
                Toast.makeText(this, "Aplikasi Prayer Times eksternal tidak terpasang", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {}
    }

    private TextView makePill(String text, Runnable onClick) {
        TextView btn = tv(text, 12.5f, 600, Color.WHITE);
        btn.setPadding(dp(15), dp(8), dp(15), dp(8));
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
            bg.setColor(0x28FFFFFF);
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
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            v.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {
            v.setTypeface(Typeface.DEFAULT, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
        return v;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (slideOverlay != null && slideOverlay.getVisibility() == View.VISIBLE) {
                closeSlideDurationOverlay();
                return true;
            }
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
