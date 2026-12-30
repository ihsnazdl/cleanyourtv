package com.gathin.tvhome;

import android.app.Activity;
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
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.chrono.HijrahDate;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen Apple TV Liquid Glass Dual Calendar Hub (Masehi + Hijriah).
 * Features:
 * - Side-by-side Masehi & Hijriah (Umm al-Qura) dates + Indonesian Javanese Pasaran (Weton)
 * - Indonesian National Holidays (built-in + live keyless Nager.Date enrichment, zero disk cache)
 * - Islamic Observances & Major Days (Ramadan, Idul Fitri, Idul Adha, Isra Mikraj, Maulid, Asyura, Nisfu Syaban, Ayyamul Bidh)
 * - Selected International Observances
 * - Full 4-way TV D-pad navigation & adaptive auto-dimming GlassScrollBar
 */
public final class CalendarHubActivity extends Activity {

    private static final String[] MONTHS_ID = {
            "", "Januari", "Februari", "Maret", "April", "Mei", "Juni",
            "Juli", "Agustus", "September", "Oktober", "November", "Desember"
    };
    private static final String[] DAYS_FULL_ID = {
            "", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu", "Minggu"
    };
    private static final String[] DAYS_SHORT_ID = {
            "Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab"
    };
    private static final String[] HIJRI_MONTHS_ID = {
            "", "Muharram", "Safar", "Rabiul Awal", "Rabiul Akhir",
            "Jumadil Awal", "Jumadil Akhir", "Rajab", "Syaban",
            "Ramadan", "Syawal", "Zulkaidah", "Zulhijah"
    };
    private static final String[] HIJRI_SHORT_ID = {
            "", "Muh", "Saf", "R.Aw", "R.Ak", "J.Aw", "J.Ak",
            "Raj", "Sya", "Ram", "Syw", "Zulq", "Zulh"
    };
    private static final String[] PASARAN = {"Legi", "Pahing", "Pon", "Wage", "Kliwon"};

    private static final int TYPE_NATIONAL = 0; // Red #F87171
    private static final int TYPE_CUTI = 1;     // Amber #FBBF24 (Cuti Bersama SKB 3 Menteri ID)
    private static final int TYPE_ISLAM = 2;    // Green #4ADE80
    private static final int TYPE_GLOBAL = 3;   // Sky #38BDF8

    private static final class OnlineDay {
        final String name;
        final boolean isCuti;
        OnlineDay(String name, boolean isCuti) { this.name = name; this.isCuti = isCuti; }
    }

    private static final class CalEvent {
        final LocalDate date;
        final String title;
        final String subtitle;
        final int type;

        CalEvent(LocalDate date, String title, String subtitle, int type) {
            this.date = date;
            this.title = title;
            this.subtitle = subtitle;
            this.type = type;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-calendar");
        t.setDaemon(true);
        return t;
    });
    // In-memory only (zero disk cache) year -> (LocalDate -> list of online Indonesian holidays / Cuti Bersama)
    private static final Map<Integer, Map<LocalDate, List<OnlineDay>>> onlineHolidaysByYear = new ConcurrentHashMap<>();

    private float density;
    private YearMonth shownMonth;
    private LocalDate today;
    private LocalDate selectedDate;

    private TextView monthTitleTv;
    private TextView hijriRangeBadge;
    private TextView syncStatusTv;
    private TextView btnPrev;
    private TextView btnToday;
    private TextView btnNext;
    private TextView btnBack;
    private View lastTopBtn;

    private LinearLayout gridHost;
    private TextView detailDayTitle;
    private TextView detailHijriTv;
    private TextView detailWetonTv;
    private LinearLayout detailTagsBox;
    private TextView agendaHeaderTv;
    private ScrollView agendaScroll;
    private LinearLayout agendaList;

    private final Map<LocalDate, View> cellByDate = new HashMap<>();
    private final List<View> agendaRows = new ArrayList<>();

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
        today = LocalDate.now();
        selectedDate = today;
        shownMonth = YearMonth.from(today);
        buildUi();
        renderMonth(today);
        fetchOnlineHolidaysIfNeeded(shownMonth.getYear());
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
    }

    @Override
    protected void onPause() {
        TvWebRemoteServer.clearActiveActivity(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        net.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
            stepMonth(1);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            stepMonth(-1);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(dp(42), dp(18), dp(42), dp(16));
        root.setBackground(GlassTheme.hubRootDrawable(this,
                new int[]{0xFF0A1628, 0xFF070C17, 0xFF0A1D24},
                new int[]{0xFF28476E, 0xFF1F3858, 0xFF234D59}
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
        tlp.bottomMargin = dp(10);
        top.setLayoutParams(tlp);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView eyebrow = tv(L(
                "PUSAT KALENDER · MASEHI, HIJRIAH, LIBUR INDONESIA & HARI ISLAM",
                "CALENDAR HUB · GREGORIAN, HIJRI, HOLIDAYS & ISLAMIC DAYS"), 10f, 700, 0xFF7DD3FC);
        eyebrow.setLetterSpacing(0.14f);
        titleWrap.addView(eyebrow);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(0, dp(2), 0, 0);

        monthTitleTv = tv("", 22f, 700, Color.WHITE);
        titleRow.addView(monthTitleTv);

        hijriRangeBadge = tv("", 11f, 600, 0xFF86EFAC);
        hijriRangeBadge.setPadding(dp(10), dp(3), dp(10), dp(3));
        GradientDrawable hbg = new GradientDrawable();
        hbg.setCornerRadius(dp(99));
        hbg.setColor(0x244ADE80);
        hbg.setStroke(dp(1), 0x554ADE80);
        hijriRangeBadge.setBackground(hbg);
        LinearLayout.LayoutParams hblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hblp.leftMargin = dp(12);
        titleRow.addView(hijriRangeBadge, hblp);
        titleWrap.addView(titleRow);
        top.addView(titleWrap);

        syncStatusTv = tv("", 10.5f, 500, 0xA8FFFFFF);
        syncStatusTv.setPadding(0, 0, dp(10), 0);
        top.addView(syncStatusTv);

        btnPrev = makePill(L("‹ Bulan", "‹ Month"), () -> stepMonth(-1, false));
        btnPrev.setId(View.generateViewId());
        addMarginBtn(top, btnPrev, 8);

        btnToday = makePill(L("Hari Ini", "Today"), () -> {
            shownMonth = YearMonth.from(today);
            renderMonth(today, false);
            fetchOnlineHolidaysIfNeeded(shownMonth.getYear());
        });
        btnToday.setId(View.generateViewId());
        addMarginBtn(top, btnToday, 8);

        btnNext = makePill(L("Bulan ›", "Month ›"), () -> stepMonth(1, false));
        btnNext.setId(View.generateViewId());
        addMarginBtn(top, btnNext, 8);

        btnBack = makePill(L("← Kembali", "← Back"), this::finish);
        btnBack.setId(View.generateViewId());
        top.addView(btnBack);
        root.addView(top);

        // Deterministic top-bar focus memory & edge clamping so UP/DOWN never jumps to a random button/day
        final View[] topBtns = {btnPrev, btnToday, btnNext, btnBack};
        for (int ti = 0; ti < topBtns.length; ti++) {
            final int tIdx = ti;
            topBtns[ti].setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_UP) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (tIdx > 0) topBtns[tIdx - 1].requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (tIdx + 1 < topBtns.length) topBtns[tIdx + 1].requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    lastTopBtn = v;
                    View dayCell = cellByDate.get(selectedDate);
                    if (dayCell != null) dayCell.requestFocus();
                    return true;
                }
                return false;
            });
        }

        // 2. Main 2-Pane Liquid Glass Content
        LinearLayout panes = new LinearLayout(this);
        panes.setOrientation(LinearLayout.HORIZONTAL);
        panes.setClipChildren(false);
        panes.setClipToPadding(false);

        // Left Pane: 7-Column Dual Calendar Grid
        LiquidGlassWidgetLayout leftCard = new LiquidGlassWidgetLayout(this);
        leftCard.setLiquidAccent(0x1E38BDF8, 0x0E4ADE80, 0.24f);
        leftCard.setOrientation(LinearLayout.VERTICAL);
        leftCard.setClipChildren(false);
        leftCard.setClipToPadding(false);
        leftCard.setPadding(dp(16), dp(12), dp(16), dp(12));

        // Weekday headers
        LinearLayout weekHdr = new LinearLayout(this);
        weekHdr.setOrientation(LinearLayout.HORIZONTAL);
        weekHdr.setPadding(dp(4), 0, dp(4), dp(6));
        for (int i = 0; i < 7; i++) {
            int col = i == 0 ? 0xFFFCA5A5 : (i == 5 ? 0xFF86EFAC : (i == 6 ? 0xFF93C5FD : 0xCCFFFFFF));
            String dayShort;
            if (LauncherLocale.isIndonesian(this)) {
                dayShort = DAYS_SHORT_ID[i];
            } else {
                java.time.DayOfWeek dow = java.time.DayOfWeek.of(i == 0 ? 7 : i);
                dayShort = dow.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault());
            }
            TextView w = tv(dayShort.toUpperCase(Locale.getDefault()), 10.5f, 700, col);
            w.setGravity(Gravity.CENTER);
            w.setLetterSpacing(0.10f);
            weekHdr.addView(w, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        leftCard.addView(weekHdr);

        gridHost = new LinearLayout(this);
        gridHost.setOrientation(LinearLayout.VERTICAL);
        gridHost.setClipChildren(false);
        gridHost.setClipToPadding(false);
        gridHost.setPadding(dp(4), dp(2), dp(4), dp(2));
        leftCard.addView(gridHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Legend Strip
        LinearLayout legend = new LinearLayout(this);
        legend.setOrientation(LinearLayout.HORIZONTAL);
        legend.setGravity(Gravity.CENTER_VERTICAL);
        legend.setPadding(dp(6), dp(6), dp(6), 0);
        addLegendDot(legend, 0xFFF87171, "Libur Nasional");
        addLegendDot(legend, 0xFFFBBF24, "Cuti Bersama");
        addLegendDot(legend, 0xFF4ADE80, "Hari Islam");
        addLegendDot(legend, 0xFF38BDF8, "Internasional");
        leftCard.addView(legend);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.48f);
        leftLp.rightMargin = dp(16);
        panes.addView(leftCard, leftLp);

        // Right Pane: Selected Date Detail + Monthly Holidays & Islamic Events List
        LiquidGlassWidgetLayout rightCard = new LiquidGlassWidgetLayout(this);
        rightCard.setLiquidAccent(0x1C4ADE80, 0x0E38BDF8, 0.78f);
        rightCard.setOrientation(LinearLayout.VERTICAL);
        rightCard.setClipChildren(false);
        rightCard.setClipToPadding(false);
        rightCard.setPadding(dp(18), dp(14), dp(18), dp(12));

        // Selected Date Hero Card
        LinearLayout detailBox = new LinearLayout(this);
        detailBox.setOrientation(LinearLayout.VERTICAL);
        detailBox.setPadding(dp(14), dp(11), dp(14), dp(11));
        GradientDrawable dbg = new GradientDrawable();
        dbg.setCornerRadius(dp(14));
        dbg.setColor(0x1CFFFFFF);
        dbg.setStroke(dp(1), 0x33FFFFFF);
        detailBox.setBackground(dbg);

        detailDayTitle = tv("", 15.5f, 700, Color.WHITE);
        detailBox.addView(detailDayTitle);

        detailHijriTv = tv("", 13f, 600, 0xFF86EFAC);
        detailHijriTv.setPadding(0, dp(3), 0, 0);
        detailBox.addView(detailHijriTv);

        detailWetonTv = tv("", 10.5f, 500, 0xB8FFFFFF);
        detailWetonTv.setPadding(0, dp(2), 0, 0);
        detailBox.addView(detailWetonTv);

        detailTagsBox = new LinearLayout(this);
        detailTagsBox.setOrientation(LinearLayout.VERTICAL);
        detailTagsBox.setPadding(0, dp(6), 0, 0);
        detailBox.addView(detailTagsBox);

        LinearLayout.LayoutParams dblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dblp.bottomMargin = dp(10);
        rightCard.addView(detailBox, dblp);

        agendaHeaderTv = tv(L("HARI LIBUR & PERINGATAN BULAN INI", "HOLIDAYS & OBSERVANCES THIS MONTH"), 10f, 700, 0xFF7DD3FC);
        agendaHeaderTv.setLetterSpacing(0.12f);
        agendaHeaderTv.setPadding(dp(4), 0, 0, dp(6));
        rightCard.addView(agendaHeaderTv);

        FrameLayout agendaWrap = new FrameLayout(this);
        agendaWrap.setClipChildren(false);
        agendaWrap.setClipToPadding(false);
        agendaScroll = new ScrollView(this);
        agendaScroll.setVerticalScrollBarEnabled(false);
        agendaScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        agendaScroll.setClipChildren(true);
        agendaScroll.setClipToPadding(true);
        agendaScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        agendaScroll.setClipToOutline(true);
        agendaList = new LinearLayout(this);
        agendaList.setOrientation(LinearLayout.VERTICAL);
        agendaList.setClipChildren(false);
        agendaList.setClipToPadding(false);
        agendaList.setPadding(dp(4), dp(4), dp(12), dp(8));
        agendaScroll.addView(agendaList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        agendaWrap.addView(agendaScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(agendaWrap, agendaScroll, 0, false);

        rightCard.addView(agendaWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        panes.addView(rightCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(panes, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        GlassTheme.enhanceLightReadability(root);
    }

    private void stepMonth(int delta) {
        stepMonth(delta, true);
    }

    private void stepMonth(int delta, boolean focusCell) {
        shownMonth = shownMonth.plusMonths(delta);
        LocalDate focusTarget = shownMonth.equals(YearMonth.from(today)) ? today : shownMonth.atDay(1);
        renderMonth(focusTarget, focusCell);
        fetchOnlineHolidaysIfNeeded(shownMonth.getYear());
    }

    private void renderMonth(LocalDate focusDate) {
        renderMonth(focusDate, true);
    }

    private void renderMonth(LocalDate focusDate, boolean focusCell) {
        selectedDate = focusDate;
        String monthTitle = LauncherLocale.isIndonesian(this)
                ? MONTHS_ID[shownMonth.getMonthValue()]
                : shownMonth.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.getDefault());
        monthTitleTv.setText(monthTitle + " " + shownMonth.getYear());

        LocalDate first = shownMonth.atDay(1);
        LocalDate last = shownMonth.atEndOfMonth();
        HijrahDate hFirst = HijrahDate.from(first);
        HijrahDate hLast = HijrahDate.from(last);
        int hm1 = hFirst.get(ChronoField.MONTH_OF_YEAR);
        int hy1 = hFirst.get(ChronoField.YEAR);
        int hm2 = hLast.get(ChronoField.MONTH_OF_YEAR);
        int hy2 = hLast.get(ChronoField.YEAR);
        if (hm1 == hm2 && hy1 == hy2) {
            hijriRangeBadge.setText(HIJRI_MONTHS_ID[hm1] + " " + hy1 + " H");
        } else if (hy1 == hy2) {
            hijriRangeBadge.setText(HIJRI_MONTHS_ID[hm1] + " – " + HIJRI_MONTHS_ID[hm2] + " " + hy1 + " H");
        } else {
            hijriRangeBadge.setText(HIJRI_MONTHS_ID[hm1] + " " + hy1 + " – " + HIJRI_MONTHS_ID[hm2] + " " + hy2 + " H");
        }

        // Collect all events for every day in shownMonth
        Map<LocalDate, List<CalEvent>> monthEvents = buildMonthEvents(shownMonth);

        // Build 6x7 grid
        gridHost.removeAllViews();
        cellByDate.clear();

        // Sunday = 0 .. Saturday = 6
        int startCol = first.getDayOfWeek().getValue() % 7;
        int daysInMonth = shownMonth.lengthOfMonth();
        int totalRows = (startCol + daysInMonth) > 35 ? 6 : 5;

        View[][] gridViews = new View[totalRows][7];
        int dayCursor = 1;
        for (int r = 0; r < totalRows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (r + 1 < totalRows) rlp.bottomMargin = dp(5);

            for (int c = 0; c < 7; c++) {
                int idx = r * 7 + c;
                if (idx < startCol || dayCursor > daysInMonth) {
                    View empty = new View(this);
                    LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    if (c < 6) elp.rightMargin = dp(5);
                    row.addView(empty, elp);
                    continue;
                }
                final LocalDate date = shownMonth.atDay(dayCursor++);
                final List<CalEvent> evs = monthEvents.get(date);
                View cell = makeDateCell(date, c == 0, evs);
                cell.setId(View.generateViewId());
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c < 6) clp.rightMargin = dp(5);
                row.addView(cell, clp);
                gridViews[r][c] = cell;
                cellByDate.put(date, cell);
            }
            gridHost.addView(row, rlp);
        }

        // Wire agenda list first so rightmost grid cells can navigate cleanly into agendaList
        renderAgendaList(monthEvents);

        // Wire clean 4-way D-pad graph across grid
        View firstAgenda = agendaRows.isEmpty() ? null : agendaRows.get(0);
        for (int r = 0; r < totalRows; r++) {
            for (int c = 0; c < 7; c++) {
                View cur = gridViews[r][c];
                if (cur == null) continue;
                final int rowIdx = r;
                final int colIdx = c;
                final LocalDate cellDate = (LocalDate) cur.getTag();
                cur.setOnKeyListener((v, kc, ev) -> {
                    if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                        for (int rr = rowIdx - 1; rr >= 0; rr--) {
                            if (gridViews[rr][colIdx] != null) {
                                gridViews[rr][colIdx].requestFocus();
                                return true;
                            }
                        }
                        if (lastTopBtn != null && lastTopBtn.isAttachedToWindow()) {
                            lastTopBtn.requestFocus();
                        } else if (colIdx <= 2) {
                            btnPrev.requestFocus();
                        } else if (colIdx <= 4) {
                            btnToday.requestFocus();
                        } else {
                            btnNext.requestFocus();
                        }
                        return true;
                    }
                    if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                        for (int rr = rowIdx + 1; rr < totalRows; rr++) {
                            if (gridViews[rr][colIdx] != null) {
                                gridViews[rr][colIdx].requestFocus();
                                return true;
                            }
                        }
                        return true;
                    }
                    if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                        LocalDate prevDay = cellDate.minusDays(1);
                        View pv = cellByDate.get(prevDay);
                        if (pv != null) {
                            pv.requestFocus();
                        } else {
                            stepMonth(-1);
                        }
                        return true;
                    }
                    if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (colIdx == 6 && firstAgenda != null) {
                            firstAgenda.requestFocus();
                            return true;
                        }
                        LocalDate nextDay = cellDate.plusDays(1);
                        View nv = cellByDate.get(nextDay);
                        if (nv != null) {
                            nv.requestFocus();
                        } else if (firstAgenda != null) {
                            firstAgenda.requestFocus();
                        } else {
                            stepMonth(1);
                        }
                        return true;
                    }
                    return false;
                });
            }
        }

        // Header button DOWN -> land cleanly on selected/first cell
        View landing = cellByDate.containsKey(focusDate) ? cellByDate.get(focusDate) : cellByDate.get(first);
        if (landing != null) {
            int landId = landing.getId();
            btnPrev.setNextFocusDownId(landId);
            btnToday.setNextFocusDownId(landId);
            btnNext.setNextFocusDownId(landId);
            btnBack.setNextFocusDownId(firstAgenda != null ? firstAgenda.getId() : landId);
            updateDetailPanel(focusDate, monthEvents.get(focusDate));
            if (focusCell) {
                final View target = landing;
                target.post(target::requestFocus);
            }
        }
    }

    private View makeDateCell(LocalDate date, boolean isSunday, List<CalEvent> evs) {
        boolean isToday = date.equals(today);
        boolean hasNat = false, hasCuti = false, hasIslam = false, hasGlobal = false;
        if (evs != null) {
            for (CalEvent e : evs) {
                if (e.type == TYPE_NATIONAL) hasNat = true;
                else if (e.type == TYPE_CUTI) hasCuti = true;
                else if (e.type == TYPE_ISLAM) hasIslam = true;
                else if (e.type == TYPE_GLOBAL) hasGlobal = true;
            }
        }

        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(4), dp(4), dp(4), dp(4));
        cell.setFocusable(true);
        cell.setClickable(true);
        cell.setTag(date);

        int dayNumColor = (isSunday || hasNat) ? 0xFFFCA5A5
                : (hasCuti ? 0xFFFDE047
                : (date.getDayOfWeek() == DayOfWeek.FRIDAY ? 0xFF86EFAC : Color.WHITE));
        TextView mDay = tv(String.valueOf(date.getDayOfMonth()), 15.5f, 700, dayNumColor);
        mDay.setIncludeFontPadding(false);
        cell.addView(mDay);

        HijrahDate hd = HijrahDate.from(date);
        int hDay = hd.get(ChronoField.DAY_OF_MONTH);
        int hMon = hd.get(ChronoField.MONTH_OF_YEAR);
        String hLbl = hDay == 1 ? ("1 " + HIJRI_SHORT_ID[hMon]) : String.valueOf(hDay);
        TextView hTv = tv(hLbl, 9.5f, 600, hasIslam ? 0xFF4ADE80 : 0x99FFFFFF);
        hTv.setIncludeFontPadding(false);
        hTv.setPadding(0, dp(2), 0, 0);
        cell.addView(hTv);

        // Indicator dots row
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(6));
        dlp.topMargin = dp(3);
        if (hasNat) addMiniDot(dots, 0xFFF87171);
        if (hasCuti) addMiniDot(dots, 0xFFFBBF24);
        if (hasIslam) addMiniDot(dots, 0xFF4ADE80);
        if (hasGlobal) addMiniDot(dots, 0xFF38BDF8);
        cell.addView(dots, dlp);

        final boolean fNat = hasNat;
        final boolean fCuti = hasCuti;
        final boolean fIslam = hasIslam;
        final int idleDayCol = dayNumColor;
        Runnable styleIdle = () -> {
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            if (isToday) {
                bg.setColor(0x3638BDF8);
                bg.setStroke(dp(1.5f), 0xFF7DD3FC);
            } else if (fNat) {
                bg.setColor(0x1EF87171);
                bg.setStroke(dp(1), 0x44F87171);
            } else if (fCuti) {
                bg.setColor(0x1EFBBF24);
                bg.setStroke(dp(1), 0x48FBBF24);
            } else if (fIslam) {
                bg.setColor(0x1A4ADE80);
                bg.setStroke(dp(1), 0x3A4ADE80);
            } else {
                bg.setColor(0x14FFFFFF);
                bg.setStroke(dp(1), 0x1EFFFFFF);
            }
            cell.setBackground(bg);
            mDay.setTextColor(idleDayCol);
            hTv.setTextColor(fIslam ? 0xFF4ADE80 : 0x99FFFFFF);
        };
        styleIdle.run();

        cell.setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                selectedDate = date;
                GradientDrawable fbg = new GradientDrawable();
                fbg.setCornerRadius(dp(12));
                fbg.setColor(0xF5FFFFFF);
                fbg.setStroke(dp(1.5f), 0xFFFFFFFF);
                cell.setBackground(fbg);
                mDay.setTextColor(0xFF0A0D14);
                hTv.setTextColor(0xFF047857);
                v.setTranslationZ(dp(6));
                v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(110).start();
                updateDetailPanel(date, evs);
            } else {
                styleIdle.run();
                v.setTranslationZ(0f);
                v.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
            }
        });
        cell.setOnClickListener(v -> updateDetailPanel(date, evs));
        return cell;
    }

    private void updateDetailPanel(LocalDate date, List<CalEvent> evs) {
        String dow = DAYS_FULL_ID[date.getDayOfWeek().getValue()];
        detailDayTitle.setText(dow + ", " + date.getDayOfMonth() + " "
                + MONTHS_ID[date.getMonthValue()] + " " + date.getYear());

        HijrahDate hd = HijrahDate.from(date);
        int hDay = hd.get(ChronoField.DAY_OF_MONTH);
        int hMon = hd.get(ChronoField.MONTH_OF_YEAR);
        int hYear = hd.get(ChronoField.YEAR);
        detailHijriTv.setText(hDay + " " + HIJRI_MONTHS_ID[hMon] + " " + hYear + " H");

        String weton = dow + " " + pasaranOf(date);
        long diff = ChronoUnit.DAYS.between(today, date);
        String rel = diff == 0 ? "Hari ini"
                : (diff == 1 ? "Besok" : (diff == -1 ? "Kemarin"
                : (diff > 0 ? (diff + " hari lagi") : (Math.abs(diff) + " hari lalu"))));
        detailWetonTv.setText("Pasaran Jawa: " + weton + "  ·  " + rel);

        detailTagsBox.removeAllViews();
        if (evs == null || evs.isEmpty()) {
            boolean sun = date.getDayOfWeek() == DayOfWeek.SUNDAY;
            TextView none = tv(sun ? "Hari Minggu · Akhir Pekan"
                    : "Tidak ada hari libur / peringatan khusus", 11f, 500, sun ? 0xFFFCA5A5 : 0x99FFFFFF);
            detailTagsBox.addView(none);
            return;
        }
        for (CalEvent e : evs) {
            int col = eventColor(e.type);
            TextView tag = tv("● " + e.title + (e.subtitle.isEmpty() ? "" : " · " + e.subtitle),
                    11f, 600, col);
            tag.setPadding(0, dp(2), 0, dp(2));
            detailTagsBox.addView(tag);
        }
    }

    private void renderAgendaList(Map<LocalDate, List<CalEvent>> monthEvents) {
        agendaList.removeAllViews();
        agendaRows.clear();

        List<CalEvent> flat = new ArrayList<>();
        for (List<CalEvent> l : monthEvents.values()) flat.addAll(l);
        Collections.sort(flat, Comparator.comparing((CalEvent e) -> e.date).thenComparingInt(e -> e.type));

        agendaHeaderTv.setText(L("AGENDA & HARI PENTING (", "HOLIDAYS & EVENTS (") + flat.size() + ")");

        if (flat.isEmpty()) {
            TextView emp = tv("Tidak ada hari libur atau peringatan khusus di bulan ini.", 12f, 400, 0x99FFFFFF);
            emp.setPadding(dp(8), dp(14), dp(8), dp(14));
            agendaList.addView(emp);
            return;
        }

        for (int i = 0; i < flat.size(); i++) {
            final int idx = i;
            final CalEvent e = flat.get(i);
            final int accent = eventColor(e.type);

            LinearLayout row = new LinearLayout(this);
            row.setId(View.generateViewId());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(8), dp(10), dp(8));
            row.setFocusable(true);
            row.setClickable(true);

            GradientDrawable idle = new GradientDrawable();
            idle.setCornerRadius(dp(12));
            idle.setColor(0x1AFFFFFF);
            idle.setStroke(dp(1), (accent & 0x00FFFFFF) | 0x44000000);
            GradientDrawable foc = new GradientDrawable();
            foc.setCornerRadius(dp(12));
            foc.setColor(0xF5FFFFFF);
            foc.setStroke(dp(1), 0xFFFFFFFF);
            row.setBackground(idle);

            TextView dateBadge = tv(String.format(Locale.US, "%02d", e.date.getDayOfMonth()), 13.5f, 700, accent);
            dateBadge.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.rightMargin = dp(8);
            row.addView(dateBadge, dLp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView title = tv(e.title, 12f, 600, Color.WHITE);
            title.setSingleLine(true);
            Marquee.apply(title);
            col.addView(title);

            HijrahDate hd = HijrahDate.from(e.date);
            String subTxt = e.subtitle + "  ·  "
                    + hd.get(ChronoField.DAY_OF_MONTH) + " " + HIJRI_SHORT_ID[hd.get(ChronoField.MONTH_OF_YEAR)];
            TextView sub = tv(subTxt, 10f, 500, 0xA8FFFFFF);
            sub.setSingleLine(true);
            Marquee.apply(sub);
            col.addView(sub);
            row.addView(col);

            row.setOnFocusChangeListener((v, f) -> {
                row.setBackground(f ? foc : idle);
                dateBadge.setTextColor(f ? 0xFF0A0D14 : accent);
                title.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
                sub.setTextColor(f ? 0xB30A0D14 : 0xA8FFFFFF);
                v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
                if (f) {
                    updateDetailPanel(e.date, monthEvents.get(e.date));
                }
            });
            row.setOnClickListener(v -> {
                View targetCell = cellByDate.get(e.date);
                if (targetCell != null) targetCell.requestFocus();
            });
            row.setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    View targetCell = cellByDate.get(e.date);
                    if (targetCell == null) targetCell = cellByDate.get(selectedDate);
                    if (targetCell != null) targetCell.requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                    if (idx > 0) agendaRows.get(idx - 1).requestFocus();
                    else btnBack.requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (idx + 1 < agendaRows.size()) agendaRows.get(idx + 1).requestFocus();
                    return true;
                }
                return false;
            });

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            agendaList.addView(row, rlp);
            agendaRows.add(row);
        }
    }

    private Map<LocalDate, List<CalEvent>> buildMonthEvents(YearMonth ym) {
        Map<LocalDate, List<CalEvent>> map = new LinkedHashMap<>();
        int year = ym.getYear();
        Map<LocalDate, List<OnlineDay>> online = onlineHolidaysByYear.get(year);

        for (int d = 1; d <= ym.lengthOfMonth(); d++) {
            LocalDate date = ym.atDay(d);
            List<CalEvent> list = new ArrayList<>();

            // 0. Official Indonesian SKB 3 Menteri Cuti Bersama (exact official dates for 2025 & 2026)
            String officialCuti = officialSkbCutiBersama(date);
            if (officialCuti != null) {
                addUnique(list, new CalEvent(date, officialCuti, "Cuti Bersama SKB 3 Menteri", TYPE_CUTI));
            }

            // 1. Live online Indonesian public holidays & Cuti Bersama (dayoffapi / Nager.Date)
            if (online != null) {
                List<OnlineDay> days = online.get(date);
                if (days != null) {
                    for (OnlineDay od : days) {
                        if (od.isCuti) {
                            String title = od.name.toLowerCase(Locale.ROOT).contains("cuti bersama")
                                    ? od.name : ("Cuti Bersama " + od.name);
                            addUnique(list, new CalEvent(date, title, "Cuti Bersama SKB 3 Menteri", TYPE_CUTI));
                        } else if (officialCuti == null) {
                            addUnique(list, new CalEvent(date, od.name, "Libur Nasional ID", TYPE_NATIONAL));
                        }
                    }
                }
            }

            // 2. Built-in fixed Indonesian National Holidays & Commemorations
            int m = date.getMonthValue();
            if (m == 1 && d == 1) addUnique(list, new CalEvent(date, "Tahun Baru Masehi", "Libur Nasional ID", TYPE_NATIONAL));
            if (m == 5 && d == 1) addUnique(list, new CalEvent(date, "Hari Buruh Internasional", "Libur Nasional ID", TYPE_NATIONAL));
            if (m == 6 && d == 1) addUnique(list, new CalEvent(date, "Hari Lahir Pancasila", "Libur Nasional ID", TYPE_NATIONAL));
            if (m == 8 && d == 17) addUnique(list, new CalEvent(date, "Hari Kemerdekaan RI", "Libur Nasional ID", TYPE_NATIONAL));
            if (m == 12 && d == 25) addUnique(list, new CalEvent(date, "Hari Raya Natal", "Libur Nasional ID", TYPE_NATIONAL));

            // Indonesian national days (non-holiday)
            if (m == 4 && d == 21) addUnique(list, new CalEvent(date, "Hari Kartini", "Peringatan Nasional", TYPE_GLOBAL));
            if (m == 5 && d == 2) addUnique(list, new CalEvent(date, "Hari Pendidikan Nasional", "Peringatan Nasional", TYPE_GLOBAL));
            if (m == 5 && d == 20) addUnique(list, new CalEvent(date, "Hari Kebangkitan Nasional", "Peringatan Nasional", TYPE_GLOBAL));
            if (m == 10 && d == 28) addUnique(list, new CalEvent(date, "Hari Sumpah Pemuda", "Peringatan Nasional", TYPE_GLOBAL));
            if (m == 11 && d == 10) addUnique(list, new CalEvent(date, "Hari Pahlawan", "Peringatan Nasional", TYPE_GLOBAL));
            if (m == 11 && d == 25) addUnique(list, new CalEvent(date, "Hari Guru Nasional", "Peringatan Nasional", TYPE_GLOBAL));
            if (m == 12 && d == 22) addUnique(list, new CalEvent(date, "Hari Ibu Indonesia", "Peringatan Nasional", TYPE_GLOBAL));

            // 3. Algorithmic Islamic Calendar Major Days & Observances (works for any year via HijrahDate!)
            HijrahDate hd = HijrahDate.from(date);
            int hm = hd.get(ChronoField.MONTH_OF_YEAR);
            int hday = hd.get(ChronoField.DAY_OF_MONTH);
            if (hm == 1 && hday == 1) addUnique(list, new CalEvent(date, "Tahun Baru Islam 1 Muharram", "Hari Besar Islam", TYPE_ISLAM));
            if (hm == 1 && hday == 9) addUnique(list, new CalEvent(date, "Puasa Tasu'a (9 Muharram)", "Sunnah Islam", TYPE_ISLAM));
            if (hm == 1 && hday == 10) addUnique(list, new CalEvent(date, "Hari Asyura (10 Muharram)", "Peringatan Islam", TYPE_ISLAM));
            if (hm == 3 && hday == 12) addUnique(list, new CalEvent(date, "Maulid Nabi Muhammad SAW", "Hari Besar Islam", TYPE_ISLAM));
            if (hm == 7 && hday == 27) addUnique(list, new CalEvent(date, "Isra Mikraj Nabi Muhammad SAW", "Hari Besar Islam", TYPE_ISLAM));
            if (hm == 8 && hday == 15) addUnique(list, new CalEvent(date, "Nisfu Syaban", "Peringatan Islam", TYPE_ISLAM));
            if (hm == 9 && hday == 1) addUnique(list, new CalEvent(date, "Awal Ramadan (1 Ramadan)", "Bulan Suci Ramadan", TYPE_ISLAM));
            if (hm == 9 && hday == 17) addUnique(list, new CalEvent(date, "Nuzulul Qur'an (17 Ramadan)", "Peringatan Islam", TYPE_ISLAM));
            if (hm == 9 && hday == 21) addUnique(list, new CalEvent(date, "Awal 10 Malam Terakhir Ramadan", "Lailatul Qadar", TYPE_ISLAM));
            if (hm == 10 && hday == 1) addUnique(list, new CalEvent(date, "Hari Raya Idul Fitri 1 Syawal", "Hari Besar Islam", TYPE_ISLAM));
            if (hm == 10 && hday == 2) addUnique(list, new CalEvent(date, "Hari Raya Idul Fitri (Hari Ke-2)", "Hari Besar Islam", TYPE_ISLAM));
            if (hm == 12 && hday == 8) addUnique(list, new CalEvent(date, "Hari Tarwiyah (8 Zulhijah)", "Sunnah Islam", TYPE_ISLAM));
            if (hm == 12 && hday == 9) addUnique(list, new CalEvent(date, "Hari Arafah / Puasa Arafah", "Sunnah Islam", TYPE_ISLAM));
            if (hm == 12 && hday == 10) addUnique(list, new CalEvent(date, "Hari Raya Idul Adha 10 Zulhijah", "Hari Besar Islam", TYPE_ISLAM));
            if (hm == 12 && (hday >= 11 && hday <= 13)) addUnique(list, new CalEvent(date, "Hari Tasyrik (" + hday + " Zulhijah)", "Hari Besar Islam", TYPE_ISLAM));
            if (hday == 13 && hm != 12) addUnique(list, new CalEvent(date, "Puasa Ayyamul Bidh (13–15 " + HIJRI_SHORT_ID[hm] + ")", "Sunnah Bulanan", TYPE_ISLAM));

            // 4. Selected International Observances
            if (m == 3 && d == 8) addUnique(list, new CalEvent(date, "Hari Perempuan Internasional", "Internasional", TYPE_GLOBAL));
            if (m == 4 && d == 22) addUnique(list, new CalEvent(date, "Hari Bumi Sedunia (Earth Day)", "Internasional", TYPE_GLOBAL));
            if (m == 6 && d == 5) addUnique(list, new CalEvent(date, "Hari Lingkungan Hidup Sedunia", "Internasional", TYPE_GLOBAL));
            if (m == 9 && d == 21) addUnique(list, new CalEvent(date, "Hari Perdamaian Internasional", "Internasional", TYPE_GLOBAL));
            if (m == 10 && d == 24) addUnique(list, new CalEvent(date, "Hari Perserikatan Bangsa-Bangsa", "Internasional", TYPE_GLOBAL));
            if (m == 11 && d == 20) addUnique(list, new CalEvent(date, "Hari Anak Sedunia", "Internasional", TYPE_GLOBAL));
            if (m == 12 && d == 10) addUnique(list, new CalEvent(date, "Hari Hak Asasi Manusia Sedunia", "Internasional", TYPE_GLOBAL));

            if (!list.isEmpty()) map.put(date, list);
        }
        return map;
    }

    private static void addUnique(List<CalEvent> list, CalEvent cand) {
        String low = cand.title.toLowerCase(Locale.ROOT);
        for (CalEvent existing : list) {
            String ex = existing.title.toLowerCase(Locale.ROOT);
            if (ex.equals(low) || ex.contains(low) || low.contains(ex)) return;
            // Avoid duplicating identical holiday between Nager.Date and built-in Islamic/National names
            if (ex.contains("idul fitri") && low.contains("idul fitri")) return;
            if (ex.contains("idul adha") && low.contains("idul adha")) return;
            if (ex.contains("isra") && low.contains("isra")) return;
            if (ex.contains("maulid") && low.contains("maulid")) return;
            if (ex.contains("tahun baru islam") && low.contains("tahun baru islam")) return;
            if (ex.contains("tahun baru masehi") && low.contains("tahun baru")) return;
            if (ex.contains("natal") && low.contains("natal")) return;
            if (ex.contains("kemerdekaan") && low.contains("kemerdekaan")) return;
            if (ex.contains("pancasila") && low.contains("pancasila")) return;
            if (ex.contains("buruh") && low.contains("buruh")) return;
        }
        list.add(cand);
    }

    private static String officialSkbCutiBersama(LocalDate date) {
        int y = date.getYear(), m = date.getMonthValue(), d = date.getDayOfMonth();
        // SKB 3 Menteri RI Tahun 2025
        if (y == 2025) {
            if (m == 1 && d == 28) return "Cuti Bersama Tahun Baru Imlek 2576";
            if (m == 3 && d == 28) return "Cuti Bersama Hari Suci Nyepi 1947";
            if (m == 4 && (d == 2 || d == 3 || d == 4 || d == 7)) return "Cuti Bersama Idul Fitri 1446 H";
            if (m == 5 && d == 13) return "Cuti Bersama Hari Raya Waisak 2569";
            if (m == 5 && d == 30) return "Cuti Bersama Kenaikan Yesus Kristus";
            if (m == 6 && d == 9) return "Cuti Bersama Idul Adha 1446 H";
            if (m == 12 && d == 26) return "Cuti Bersama Hari Raya Natal";
        }
        // SKB 3 Menteri RI Tahun 2026
        if (y == 2026) {
            if (m == 2 && d == 16) return "Cuti Bersama Tahun Baru Imlek 2577";
            if (m == 3 && d == 18) return "Cuti Bersama Hari Suci Nyepi 1948";
            if (m == 3 && (d == 20 || d == 23 || d == 24)) return "Cuti Bersama Idul Fitri 1447 H";
            if (m == 5 && d == 15) return "Cuti Bersama Kenaikan Yesus Kristus";
            if (m == 5 && d == 28) return "Cuti Bersama Idul Adha 1447 H";
            if (m == 12 && d == 24) return "Cuti Bersama Kelahiran Yesus Kristus (Natal)";
        }
        return null;
    }

    private void fetchOnlineHolidaysIfNeeded(int year) {
        if (onlineHolidaysByYear.containsKey(year)) {
            syncStatusTv.setText("SKB Libur & Cuti " + year + " sinkron");
            return;
        }
        syncStatusTv.setText("Memuat libur & cuti ID " + year + "...");
        net.execute(() -> {
            Map<LocalDate, List<OnlineDay>> parsed = new HashMap<>();
            // 1. Primary Indonesian SKB API (includes Libur Nasional + Cuti Bersama)
            fetchDayOffApi(year, parsed);
            // 2. Fallback / supplement: Nager.Date public holidays ID
            if (parsed.isEmpty()) {
                fetchNagerApi(year, parsed);
            }
            if (!parsed.isEmpty()) {
                onlineHolidaysByYear.put(year, parsed);
            }
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!parsed.isEmpty()) {
                    syncStatusTv.setText("SKB Libur & Cuti " + year + " sinkron");
                    if (shownMonth.getYear() == year) {
                        LocalDate keep = selectedDate != null && YearMonth.from(selectedDate).equals(shownMonth)
                                ? selectedDate : shownMonth.atDay(1);
                        View curF = getCurrentFocus();
                        boolean onTopBar = (curF == btnPrev || curF == btnToday || curF == btnNext || curF == btnBack);
                        renderMonth(keep, !onTopBar);
                    }
                } else {
                    syncStatusTv.setText("Mode kalender lokal");
                }
            });
        });
    }

    private static void fetchDayOffApi(int year, Map<LocalDate, List<OnlineDay>> out) {
        HttpURLConnection c = null;
        try {
            URL url = new URL("https://dayoffapi.vercel.app/api?year=" + year);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(5500);
            c.setReadTimeout(5500);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "CleanYourTV-Calendar/1.1");
            if (c.getResponseCode() != 200) return;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String ds = o.optString("tanggal", "").trim();
                String name = o.optString("keterangan", "").trim();
                boolean isCuti = o.optBoolean("is_cuti", false)
                        || name.toLowerCase(Locale.ROOT).contains("cuti bersama");
                LocalDate dt = parseFlexibleDate(ds);
                if (dt != null && !name.isEmpty()) {
                    out.computeIfAbsent(dt, k -> new ArrayList<>()).add(new OnlineDay(name, isCuti));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void fetchNagerApi(int year, Map<LocalDate, List<OnlineDay>> out) {
        HttpURLConnection c = null;
        try {
            URL url = new URL("https://date.nager.at/api/v3/PublicHolidays/" + year + "/ID");
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(5500);
            c.setReadTimeout(5500);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "CleanYourTV-Calendar/1.1");
            if (c.getResponseCode() != 200) return;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String ds = o.optString("date", "");
                String name = o.optString("localName", "").trim();
                if (name.isEmpty()) name = o.optString("name", "").trim();
                LocalDate dt = parseFlexibleDate(ds);
                if (dt != null && !name.isEmpty()) {
                    out.computeIfAbsent(dt, k -> new ArrayList<>()).add(new OnlineDay(name, false));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static LocalDate parseFlexibleDate(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            String[] p = s.split("-");
            if (p.length >= 3) {
                int y = Integer.parseInt(p[0].trim());
                int m = Integer.parseInt(p[1].trim());
                int d = Integer.parseInt(p[2].trim().substring(0, Math.min(2, p[2].trim().length())));
                return LocalDate.of(y, m, d);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String pasaranOf(LocalDate date) {
        // Reference: 1970-01-01 was Kamis Wage (index 3 in Legi=0, Pahing=1, Pon=2, Wage=3, Kliwon=4)
        long days = ChronoUnit.DAYS.between(LocalDate.of(1970, 1, 1), date);
        int idx = (int) Math.floorMod(days + 3L, 5L);
        return PASARAN[idx];
    }

    private static int eventColor(int type) {
        if (type == TYPE_NATIONAL) return 0xFFF87171;
        if (type == TYPE_CUTI) return 0xFFFBBF24;
        if (type == TYPE_ISLAM) return 0xFF4ADE80;
        return 0xFF38BDF8;
    }

    private void addMiniDot(LinearLayout host, int color) {
        View dot = new View(this);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        dot.setBackground(gd);
        int sz = dp(5);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
        lp.leftMargin = dp(2);
        lp.rightMargin = dp(2);
        host.addView(dot, lp);
    }

    private void addLegendDot(LinearLayout row, int color, String labelTxt) {
        View dot = new View(this);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        dot.setBackground(gd);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.rightMargin = dp(5);
        row.addView(dot, dlp);
        TextView t = tv(labelTxt, 10f, 500, 0xCCFFFFFF);
        t.setPadding(0, 0, dp(14), 0);
        row.addView(t);
    }

    private void addMarginBtn(LinearLayout parent, View child, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(rightDp);
        parent.addView(child, lp);
    }

    private TextView makePill(String text, Runnable onClick) {
        TextView btn = tv(text, 12f, 600, Color.WHITE);
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        btn.setFocusable(true);
        btn.setClickable(true);
        stylePill(btn, false);
        btn.setOnFocusChangeListener((v, f) -> {
            stylePill(btn, f);
            float s = f ? 1.04f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(110).start();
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
    public void finish() {
        super.finish();
        MotionFX.finishHub(this);
    }
}
