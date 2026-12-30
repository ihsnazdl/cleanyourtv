package com.gathin.tvhome;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Central manual duration settings for ALL floating popups AND rotating Home widgets in CleanYourTV:
 * - Floating popups: Umum, Live Score, Pengingat TV, Gempa BMKG, Waktu Sholat
 * - Widget slide rotations: MovieHub (Katalog Film) & Monitor TV
 *   (Game Day slide duration stays synced directly with the Game Day app; Prayer Times in PrayerHubActivity)
 * - Pre-show reminder lead time (0..120 min) & global Auto-Switch Channel toggle
 */
final class PopupDurations {
    private static final String PREFS = "tvhome_popup_durations_v1";
    private static final String K_GENERAL = "general_sec";
    private static final String K_LIVESCORE = "livescore_sec";
    private static final String K_REMINDER = "reminder_sec";
    private static final String K_BMKG = "bmkg_sec";
    private static final String K_PRAYER = "prayer_sec";
    private static final String K_PRE_REMINDER_MIN = "pre_reminder_min";
    private static final String K_AUTO_SWITCH = "auto_switch_channel";
    private static final String K_SLIDE_SPORTS = "slide_sports_sec";
    private static final String K_SLIDE_MOVIE = "slide_movie_sec";
    private static final String K_SLIDE_MONITOR = "slide_monitor_sec";

    static final int DEF_GENERAL = 10;
    static final int DEF_LIVESCORE = 15;
    static final int DEF_REMINDER = 30;
    static final int DEF_BMKG = 20;
    static final int DEF_PRAYER = 15;
    static final int DEF_PRE_REMINDER_MIN = 5;
    static final boolean DEF_AUTO_SWITCH = true;
    static final int DEF_SLIDE_SPORTS = 8;
    static final int DEF_SLIDE_MOVIE = 8;
    static final int DEF_SLIDE_MONITOR = 9;

    private static final int[] CHOICES = {5, 8, 10, 15, 20, 30, 45, 60};
    private static final int[] SLIDE_CHOICES = {0, 5, 8, 10, 12, 15, 20, 30, 45, 60};
    private static final int[] PRE_MIN_CHOICES = {0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60};
    private static final int[] AMBIENT_CHOICES = {0, 15, 30, 45, 60, 90, 120, 180, 300, 600};

    private PopupDurations() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int generalSec(Context ctx) { return clamp(prefs(ctx).getInt(K_GENERAL, DEF_GENERAL)); }
    static int liveScoreSec(Context ctx) { return clamp(prefs(ctx).getInt(K_LIVESCORE, DEF_LIVESCORE)); }
    static int reminderSec(Context ctx) { return clamp(prefs(ctx).getInt(K_REMINDER, DEF_REMINDER)); }
    static int bmkgSec(Context ctx) { return clamp(prefs(ctx).getInt(K_BMKG, DEF_BMKG)); }
    static int prayerSec(Context ctx) { return clamp(prefs(ctx).getInt(K_PRAYER, DEF_PRAYER)); }

    /** Slide rotation seconds for Game Day widget (0 = Manual only). */
    static int slideSportsSec(Context ctx) { return clampSlide(prefs(ctx).getInt(K_SLIDE_SPORTS, DEF_SLIDE_SPORTS)); }
    /** Slide rotation seconds for MovieHub widget (0 = Manual only). */
    static int slideMovieSec(Context ctx) { return clampSlide(prefs(ctx).getInt(K_SLIDE_MOVIE, DEF_SLIDE_MOVIE)); }
    static void setSlideMovieSec(Context ctx, int sec) {
        prefs(ctx).edit().putInt(K_SLIDE_MOVIE, clampSlide(sec)).apply();
    }
    /** Slide rotation seconds for Monitor TV widget (0 = Manual only). */
    static int slideMonitorSec(Context ctx) { return clampSlide(prefs(ctx).getInt(K_SLIDE_MONITOR, DEF_SLIDE_MONITOR)); }
    static void setSlideMonitorSec(Context ctx, int sec) {
        prefs(ctx).edit().putInt(K_SLIDE_MONITOR, clampSlide(sec)).apply();
    }

    /** Minutes before showtime for the 1st "Menjelang Tayang" reminder popup (0 = off / only at start). */
    static int preReminderMin(Context ctx) {
        int v = prefs(ctx).getInt(K_PRE_REMINDER_MIN, DEF_PRE_REMINDER_MIN);
        return Math.max(0, Math.min(120, v));
    }

    static void setPreReminderMin(Context ctx, int minutes) {
        int clamped = Math.max(0, Math.min(120, minutes));
        prefs(ctx).edit().putInt(K_PRE_REMINDER_MIN, clamped).apply();
        try { ShowReminders.rescheduleAll(ctx.getApplicationContext()); } catch (Throwable ignored) {}
    }

    static boolean autoSwitchChannel(Context ctx) {
        return prefs(ctx).getBoolean(K_AUTO_SWITCH, DEF_AUTO_SWITCH);
    }

    static void setAutoSwitchChannel(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(K_AUTO_SWITCH, enabled).apply();
    }

    static int resolveBannerSec(Context ctx, String title) {
        String low = title == null ? "" : title.toLowerCase(Locale.ROOT);
        if (low.contains("gempa") || low.contains("bmkg")) return bmkgSec(ctx);
        if (low.contains("sholat") || low.contains("adzan") || low.contains("imsak")) return prayerSec(ctx);
        if (low.contains("skor") || low.contains("live score") || low.contains("gol")) return liveScoreSec(ctx);
        if (low.contains("pengingat")) return reminderSec(ctx);
        return generalSec(ctx);
    }

    static void saveAll(Context ctx, int general, int liveScore, int reminder, int bmkg, int prayer,
                        int preRemMin, boolean autoSwitch, int slideSports, int slideMovie, int slideMonitor) {
        int clampedPrayer = clamp(prayer);
        int clampedPre = Math.max(0, Math.min(120, preRemMin));
        boolean prevAuto = autoSwitchChannel(ctx);
        prefs(ctx).edit()
                .putInt(K_GENERAL, clamp(general))
                .putInt(K_LIVESCORE, clamp(liveScore))
                .putInt(K_REMINDER, clamp(reminder))
                .putInt(K_BMKG, clamp(bmkg))
                .putInt(K_PRAYER, clampedPrayer)
                .putInt(K_PRE_REMINDER_MIN, clampedPre)
                .putBoolean(K_AUTO_SWITCH, autoSwitch)
                .putInt(K_SLIDE_SPORTS, clampSlide(slideSports))
                .putInt(K_SLIDE_MOVIE, clampSlide(slideMovie))
                .putInt(K_SLIDE_MONITOR, clampSlide(slideMonitor))
                .apply();
        try {
            android.content.Intent sync = new android.content.Intent("com.majnioui.tv.prayer.ACTION_SET_DURATION");
            sync.setPackage("com.majnioui.tv.prayer");
            sync.putExtra("duration_seconds", clampedPrayer);
            ctx.getApplicationContext().sendBroadcast(sync);
        } catch (Throwable ignored) {}
        try {
            if (prevAuto != autoSwitch) {
                ShowReminders.setAutoSwitchAll(ctx.getApplicationContext(), autoSwitch);
            } else {
                ShowReminders.rescheduleAll(ctx.getApplicationContext());
            }
        } catch (Throwable ignored) {}
    }

    static String summary(Context ctx) {
        int g = generalSec(ctx), pre = preReminderMin(ctx), sm = slideMovieSec(ctx);
        String secUnit = LauncherLocale.pick(ctx, "d", "s");
        String preTag = pre > 0 ? (" · -" + pre + "m") : "";
        String slTag = sm > 0 ? (" · Slide " + sm + secUnit) : " · Slide Manual";
        return "Popup " + g + secUnit + slTag + preTag;
    }

    private static int clamp(int sec) { return Math.max(3, Math.min(120, sec)); }
    private static int clampSlide(int sec) { return sec <= 0 ? 0 : Math.max(3, Math.min(120, sec)); }

    private static String fmtSlide(Context ctx, int sec) {
        return sec <= 0 ? "Manual" : sec + LauncherLocale.pick(ctx, " detik", " sec");
    }

    static Dialog showDialog(Activity host, Runnable onSaved) {
        return showDialog(host, onSaved, null);
    }

    static Dialog showDialog(Activity host, Runnable onSaved, Runnable onDismiss) {
        if (host == null || host.isFinishing()) return null;
        final float d = host.getResources().getDisplayMetrics().density;
        final Dialog dlg = new Dialog(host, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(GlassTheme.modalBackdropColor(host)));
            dlg.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }

        // 0..4 = popup durations, 5..7 = widget slide durations (MovieHub, Monitor TV, Prayer 4-slide), 8 = pre-reminder min, 9 = ambient music idle sec
        final int[] vals = {
                generalSec(host),
                liveScoreSec(host),
                reminderSec(host),
                bmkgSec(host),
                prayerSec(host),
                slideMovieSec(host),
                slideMonitorSec(host),
                PrayerHome.getSlideScheduleSec(host),
                preReminderMin(host),
                StorageMonitor.getAmbientMusicSec(host)
        };
        final boolean[] autoSwitchVal = {autoSwitchChannel(host)};
        final String[] titles = {
                LauncherLocale.pick(host, "Popup Umum (Boost RAM, File, Browser, Pesan)", "General Popups (RAM Boost, Files, Browser, Alerts)"),
                LauncherLocale.pick(host, "Popup Live Score Bola", "Live Match Score Popups"),
                LauncherLocale.pick(host, "Popup Pengingat Tayangan TV", "TV Show Reminder Popups"),
                LauncherLocale.pick(host, "Popup Peringatan Gempa BMKG", "BMKG Earthquake Alert Popups"),
                LauncherLocale.pick(host, "Popup Waktu Sholat (Adzan & Tes)", "Prayer Time Popups (Adhan & Test)"),
                LauncherLocale.pick(host, "Slide Widget MovieHub (Katalog Film)", "MovieHub Widget Slide Duration"),
                LauncherLocale.pick(host, "Slide Widget Monitor TV (Waktu Layar/Storage/Kuota)", "TV Monitor Widget Slide Duration"),
                LauncherLocale.pick(host, "Slide Widget Jadwal Sholat (Sholat/Ayat/Asmaul Husna/Kutipan)", "Prayer Widget Slide Duration (All 4 Slides)"),
                LauncherLocale.pick(host, "Pengingat Menjelang Tayang (Default H-menit)", "Pre-Show Reminder Alert (Minutes Before)"),
                LauncherLocale.pick(host, "Ambient Musik Now Playing Hub (Idle)", "Ambient Music Now Playing Hub (Idle)")
        };
        final int[] accentCols = {
                0xFF7DD3FC, 0xFFFBBF24, 0xFFC084FC, 0xFFFB923C, 0xFF4ADE80,
                0xFFF472B6, 0xFF38BDF8, 0xFF4ADE80, 0xFFFDE047, 0xFF34D399
        };

        FrameLayout outer = new FrameLayout(host);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);

        LinearLayout modal = new LinearLayout(host);
        modal.setOrientation(LinearLayout.VERTICAL);
        modal.setClipChildren(false);
        modal.setClipToPadding(false);
        modal.setPadding(dp(d, 26), dp(d, 16), dp(d, 26), dp(d, 16));
        modal.setBackground(GlassTheme.modalPanelDrawable(host, dp(d, 22)));
        modal.post(() -> GlassTheme.enhanceLightReadability(modal));

        TextView kicker = tv(host, LauncherLocale.pick(host,
                "PUSAT KONTROL · DURASI POPUP & SLIDE WIDGET",
                "CONTROL CENTER · POPUP & WIDGET SLIDE DURATIONS"), 10f, 600, 0xFF7DD3FC);
        kicker.setLetterSpacing(0.14f);
        modal.addView(kicker);

        TextView hdr = tv(host, LauncherLocale.pick(host,
                "Atur Durasi Popup, Slide Widget & Pengingat",
                "Popup, Widget Slide & Reminder Settings"), 18.5f, 700, Color.WHITE);
        hdr.setPadding(0, dp(d, 2), 0, dp(d, 6));
        modal.addView(hdr);

        // Quick preset bar for popups
        LinearLayout quickBar = new LinearLayout(host);
        quickBar.setOrientation(LinearLayout.HORIZONTAL);
        quickBar.setGravity(Gravity.CENTER_VERTICAL);
        quickBar.setClipChildren(false);
        quickBar.setClipToPadding(false);
        quickBar.setPadding(dp(d, 2), dp(d, 3), dp(d, 2), dp(d, 8));

        TextView qLbl = tv(host, LauncherLocale.pick(host, "Popup Cepat:", "Quick Preset:"), 11.5f, 600, 0xB8FFFFFF);
        qLbl.setPadding(0, 0, dp(d, 10), 0);
        quickBar.addView(qLbl);

        final TextView[] valViews = new TextView[10];
        final TextView[] autoBtnHolder = new TextView[1];
        Runnable refreshAll = () -> {
            String sUnit = LauncherLocale.pick(host, " detik", " sec");
            String mUnit = LauncherLocale.pick(host, " menit", " min");
            String offExact = LauncherLocale.pick(host, "Off (Tepat)", "Off (Exact)");
            for (int i = 0; i < 5; i++) {
                if (valViews[i] != null) valViews[i].setText(vals[i] + sUnit);
            }
            for (int i = 5; i < 8; i++) {
                if (valViews[i] != null) valViews[i].setText(fmtSlide(host, vals[i]));
            }
            if (valViews[8] != null) {
                valViews[8].setText(vals[8] <= 0 ? offExact : vals[8] + mUnit);
            }
            if (valViews[9] != null) {
                valViews[9].setText(StorageMonitor.formatAmbientSec(host, vals[9]));
            }
            if (autoBtnHolder[0] != null) {
                autoBtnHolder[0].setText(autoSwitchVal[0]
                        ? LauncherLocale.pick(host, "AKTIF (ON)", "ON")
                        : LauncherLocale.pick(host, "MATI (OFF)", "OFF"));
                if (!autoBtnHolder[0].isFocused()) {
                    styleAutoPill(d, autoBtnHolder[0], autoSwitchVal[0], false);
                }
            }
        };

        int[] quickPresets = {10, 15, 20, 30, 45};
        final TextView[] quickBtns = new TextView[quickPresets.length];
        String qUnit = LauncherLocale.pick(host, "d", "s");
        for (int i = 0; i < quickPresets.length; i++) {
            final int sec = quickPresets[i];
            TextView qb = makePill(host, d, sec + qUnit, () -> {
                for (int k = 0; k < 5; k++) vals[k] = sec;
                refreshAll.run();
            });
            qb.setId(View.generateViewId());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(d, 7);
            quickBar.addView(qb, lp);
            quickBtns[i] = qb;
        }
        modal.addView(quickBar);

        // Scrollable rows container so all 10 settings fit comfortably on 1080p TV without clipping
        FrameLayout scrollWrap = new FrameLayout(host);
        ScrollView sv = new ScrollView(host);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFocusable(false);
        sv.setClipChildren(true);
        sv.setClipToPadding(true);
        sv.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);
        LinearLayout rowsBox = new LinearLayout(host);
        rowsBox.setOrientation(LinearLayout.VERTICAL);
        rowsBox.setClipChildren(false);
        rowsBox.setClipToPadding(false);
        rowsBox.setPadding(dp(d, 4), dp(d, 4), dp(d, 14), dp(d, 6));
        sv.addView(rowsBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scrollWrap.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 326)));
        GlassScrollBar.attach(scrollWrap, sv, 0, false);
        modal.addView(scrollWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 326)));

        final TextView[] minusBtns = new TextView[10];
        final TextView[] plusBtns = new TextView[10];

        for (int i = 0; i < 10; i++) {
            if (i == 5) {
                TextView secHdr = tv(host, LauncherLocale.pick(host,
                        "DURASI SLIDE WIDGET (GAME DAY DI APP GAME DAY)",
                        "WIDGET SLIDE DURATIONS (GAME DAY IN GAME DAY APP)"), 9.2f, 700, 0xFF7DD3FC);
                secHdr.setLetterSpacing(0.09f);
                secHdr.setPadding(dp(d, 4), dp(d, 8), 0, dp(d, 5));
                rowsBox.addView(secHdr);
            } else if (i == 8) {
                TextView secHdr = tv(host, LauncherLocale.pick(host, "PENGINGAT TV & AMBIENT MUSIK", "TV REMINDERS & AMBIENT MUSIC"), 9.5f, 700, 0xFFFDE047);
                secHdr.setLetterSpacing(0.11f);
                secHdr.setPadding(dp(d, 4), dp(d, 8), 0, dp(d, 5));
                rowsBox.addView(secHdr);
            }
            final int idx = i;
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            row.setPadding(dp(d, 14), dp(d, 5), dp(d, 14), dp(d, 5));
            GradientDrawable rbg = new GradientDrawable();
            rbg.setCornerRadius(dp(d, 12));
            if (i >= 5 && i < 8) {
                rbg.setColor(0x1E818CF8);
                rbg.setStroke(dp(d, 1), 0x40A5B4FC);
            } else if (i == 8) {
                rbg.setColor(0x2238BDF8);
                rbg.setStroke(dp(d, 1), 0x487DD3FC);
            } else if (i == 9) {
                rbg.setColor(0x2010B981);
                rbg.setStroke(dp(d, 1), 0x4834D399);
            } else {
                rbg.setColor(0x18FFFFFF);
                rbg.setStroke(dp(d, 1), 0x24FFFFFF);
            }
            row.setBackground(rbg);

            TextView t = tv(host, titles[i], 12.2f, 600, Color.WHITE);
            t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(t);

            final int[] choiceArr = (i < 5) ? CHOICES : (i < 8 ? SLIDE_CHOICES : (i == 8 ? PRE_MIN_CHOICES : AMBIENT_CHOICES));
            TextView minus = makePill(host, d, "−", () -> {
                vals[idx] = stepChoice(choiceArr, vals[idx], -1);
                refreshAll.run();
            });
            minus.setId(View.generateViewId());
            row.addView(minus);

            String initTxt = (i < 5) ? (vals[i] + LauncherLocale.pick(host, " detik", " sec"))
                    : (i < 8 ? fmtSlide(host, vals[i])
                    : (i == 8
                            ? (vals[8] <= 0 ? LauncherLocale.pick(host, "Off (Tepat)", "Off (Exact)")
                                    : vals[i] + LauncherLocale.pick(host, " menit", " min"))
                            : StorageMonitor.formatAmbientSec(host, vals[9])));
            TextView vTv = tv(host, initTxt, 12.8f, 700, accentCols[i]);
            vTv.setGravity(Gravity.CENTER);
            vTv.setMinWidth(dp(d, 96));
            row.addView(vTv);
            valViews[i] = vTv;

            TextView plus = makePill(host, d, "+", () -> {
                vals[idx] = stepChoice(choiceArr, vals[idx], 1);
                refreshAll.run();
            });
            plus.setId(View.generateViewId());
            row.addView(plus);

            minusBtns[i] = minus;
            plusBtns[i] = plus;

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(d, 5);
            rowsBox.addView(row, rlp);
        }

        // Row 10: Auto-Pindah Channel saat Tayangan Dimulai
        LinearLayout autoRow = new LinearLayout(host);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setClipChildren(false);
        autoRow.setClipToPadding(false);
        autoRow.setPadding(dp(d, 14), dp(d, 6), dp(d, 14), dp(d, 6));
        GradientDrawable arbg = new GradientDrawable();
        arbg.setCornerRadius(dp(d, 12));
        arbg.setColor(0x2034D399);
        arbg.setStroke(dp(d, 1), 0x484ADE80);
        autoRow.setBackground(arbg);

        LinearLayout autoLeft = new LinearLayout(host);
        autoLeft.setOrientation(LinearLayout.VERTICAL);
        autoLeft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoLeft.addView(tv(host, LauncherLocale.pick(host,
                "Auto-Pindah Channel saat Tayang", "Auto-Switch Channel on Air"), 12.2f, 600, Color.WHITE));
        autoLeft.addView(tv(host, LauncherLocale.pick(host,
                "Otomatis buka channel/app saat waktu tayang tiba (bisa diatur per jadwal)",
                "Automatically launch channel/app when the show starts (can be set per reminder)"), 10f, 400, 0xB8FFFFFF));
        autoRow.addView(autoLeft);

        TextView autoToggleBtn = tv(host, autoSwitchVal[0]
                ? LauncherLocale.pick(host, "AKTIF (ON)", "ON")
                : LauncherLocale.pick(host, "MATI (OFF)", "OFF"), 12f, 700, Color.WHITE);
        autoToggleBtn.setId(View.generateViewId());
        autoToggleBtn.setPadding(dp(d, 16), dp(d, 6), dp(d, 16), dp(d, 6));
        autoToggleBtn.setFocusable(true);
        autoToggleBtn.setClickable(true);
        styleAutoPill(d, autoToggleBtn, autoSwitchVal[0], false);
        autoToggleBtn.setOnFocusChangeListener((v, f) -> {
            styleAutoPill(d, autoToggleBtn, autoSwitchVal[0], f);
            float s = f ? 1.05f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(110).start();
        });
        autoToggleBtn.setOnClickListener(v -> {
            autoSwitchVal[0] = !autoSwitchVal[0];
            autoToggleBtn.setText(autoSwitchVal[0]
                    ? LauncherLocale.pick(host, "AKTIF (ON)", "ON")
                    : LauncherLocale.pick(host, "MATI (OFF)", "OFF"));
            styleAutoPill(d, autoToggleBtn, autoSwitchVal[0], autoToggleBtn.isFocused());
        });
        autoBtnHolder[0] = autoToggleBtn;
        autoRow.addView(autoToggleBtn);
        rowsBox.addView(autoRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Footer buttons
        LinearLayout foot = new LinearLayout(host);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setClipChildren(false);
        foot.setClipToPadding(false);
        foot.setPadding(dp(d, 4), dp(d, 6), dp(d, 4), dp(d, 2));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(d, 6);
        foot.setLayoutParams(flp);

        TextView btnReset = makePill(host, d, "Default", () -> {
            vals[0] = DEF_GENERAL;
            vals[1] = DEF_LIVESCORE;
            vals[2] = DEF_REMINDER;
            vals[3] = DEF_BMKG;
            vals[4] = DEF_PRAYER;
            vals[5] = DEF_SLIDE_MOVIE;
            vals[6] = DEF_SLIDE_MONITOR;
            vals[7] = PrayerHome.DEFAULT_SLIDE_SCHEDULE_SEC;
            vals[8] = DEF_PRE_REMINDER_MIN;
            vals[9] = StorageMonitor.DEFAULT_AMBIENT_MUSIC_SEC;
            autoSwitchVal[0] = DEF_AUTO_SWITCH;
            refreshAll.run();
        });
        btnReset.setId(View.generateViewId());
        LinearLayout.LayoutParams brlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brlp.rightMargin = dp(d, 9);
        foot.addView(btnReset, brlp);

        TextView btnCancel = makePill(host, d, LauncherLocale.pick(host, "Batal", "Cancel"), dlg::dismiss);
        btnCancel.setId(View.generateViewId());
        LinearLayout.LayoutParams bclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bclp.rightMargin = dp(d, 9);
        foot.addView(btnCancel, bclp);

        TextView btnSave = makePill(host, d, LauncherLocale.pick(host, "Simpan & Terapkan", "Save & Apply"), () -> {
            saveAll(host, vals[0], vals[1], vals[2], vals[3], vals[4], vals[8], autoSwitchVal[0],
                    DEF_SLIDE_SPORTS, vals[5], vals[6]);
            PrayerHome.setSlideDurations(host, vals[7], vals[7]);
            StorageMonitor.setAmbientMusicSec(host, vals[9]);
            Toast.makeText(host, LauncherLocale.pick(host, "Pengaturan disimpan (", "Settings saved (") + summary(host) + ")", Toast.LENGTH_SHORT).show();
            dlg.dismiss();
            if (onSaved != null) onSaved.run();
        });
        btnSave.setId(View.generateViewId());
        foot.addView(btnSave);
        modal.addView(foot);

        // Explicit 4-way D-pad focus graph across all 9 stepped rows + autoToggle + footer
        for (int i = 0; i < quickBtns.length; i++) {
            quickBtns[i].setNextFocusUpId(quickBtns[i].getId());
            quickBtns[i].setNextFocusDownId(minusBtns[0].getId());
            quickBtns[i].setNextFocusLeftId(i > 0 ? quickBtns[i - 1].getId() : quickBtns[i].getId());
            quickBtns[i].setNextFocusRightId(i + 1 < quickBtns.length ? quickBtns[i + 1].getId() : quickBtns[i].getId());
        }
        for (int i = 0; i < 10; i++) {
            int upLeft = i > 0 ? minusBtns[i - 1].getId() : quickBtns[0].getId();
            int upRight = i > 0 ? plusBtns[i - 1].getId() : quickBtns[quickBtns.length - 1].getId();
            int dnLeft = i + 1 < 10 ? minusBtns[i + 1].getId() : autoToggleBtn.getId();
            int dnRight = i + 1 < 10 ? plusBtns[i + 1].getId() : autoToggleBtn.getId();
            minusBtns[i].setNextFocusUpId(upLeft);
            minusBtns[i].setNextFocusDownId(dnLeft);
            minusBtns[i].setNextFocusLeftId(minusBtns[i].getId());
            minusBtns[i].setNextFocusRightId(plusBtns[i].getId());
            plusBtns[i].setNextFocusUpId(upRight);
            plusBtns[i].setNextFocusDownId(dnRight);
            plusBtns[i].setNextFocusLeftId(minusBtns[i].getId());
            plusBtns[i].setNextFocusRightId(plusBtns[i].getId());
        }
        autoToggleBtn.setNextFocusUpId(plusBtns[9].getId());
        autoToggleBtn.setNextFocusDownId(btnSave.getId());
        autoToggleBtn.setNextFocusLeftId(autoToggleBtn.getId());
        autoToggleBtn.setNextFocusRightId(autoToggleBtn.getId());

        btnReset.setNextFocusUpId(autoToggleBtn.getId());
        btnReset.setNextFocusDownId(btnReset.getId());
        btnReset.setNextFocusLeftId(btnReset.getId());
        btnReset.setNextFocusRightId(btnCancel.getId());

        btnCancel.setNextFocusUpId(autoToggleBtn.getId());
        btnCancel.setNextFocusDownId(btnCancel.getId());
        btnCancel.setNextFocusLeftId(btnReset.getId());
        btnCancel.setNextFocusRightId(btnSave.getId());

        btnSave.setNextFocusUpId(autoToggleBtn.getId());
        btnSave.setNextFocusDownId(btnSave.getId());
        btnSave.setNextFocusLeftId(btnCancel.getId());
        btnSave.setNextFocusRightId(btnSave.getId());

        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(dp(d, 700), ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.gravity = Gravity.CENTER;
        outer.addView(modal, mlp);

        dlg.setContentView(outer);
        dlg.setOnKeyListener((di, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                dlg.dismiss();
                return true;
            }
            return false;
        });
        if (onDismiss != null) {
            dlg.setOnDismissListener(di -> onDismiss.run());
        }
        dlg.show();
        plusBtns[0].post(plusBtns[0]::requestFocus);
        return dlg;
    }

    private static int stepChoice(int[] choices, int current, int delta) {
        int bestIdx = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < choices.length; i++) {
            int dist = Math.abs(choices[i] - current);
            if (dist < bestDist) {
                bestDist = dist;
                bestIdx = i;
            }
        }
        int next = ((bestIdx + delta) % choices.length + choices.length) % choices.length;
        return choices[next];
    }

    private static TextView makePill(Context ctx, float d, String text, Runnable onClick) {
        TextView btn = tv(ctx, text, 12.2f, 600, Color.WHITE);
        btn.setPadding(dp(d, 14), dp(d, 6), dp(d, 14), dp(d, 6));
        btn.setFocusable(true);
        btn.setClickable(true);
        stylePill(d, btn, false);
        btn.setOnFocusChangeListener((v, f) -> {
            stylePill(d, btn, f);
            float s = f ? 1.05f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(110).start();
        });
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private static void stylePill(float d, TextView btn, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(d, 99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            btn.setTextColor(0xFF0A0D14);
        } else {
            bg.setColor(0x28FFFFFF);
            bg.setStroke(dp(d, 1), 0x45FFFFFF);
            btn.setTextColor(Color.WHITE);
        }
        btn.setBackground(bg);
    }

    private static void styleAutoPill(float d, TextView btn, boolean active, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(d, 99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            btn.setTextColor(active ? 0xFF065F46 : 0xFF0A0D14);
        } else if (active) {
            bg.setColor(0x3834D399);
            bg.setStroke(dp(d, 1), 0x804ADE80);
            btn.setTextColor(0xFF86EFAC);
        } else {
            bg.setColor(0x24FFFFFF);
            bg.setStroke(dp(d, 1), 0x40FFFFFF);
            btn.setTextColor(0xB8FFFFFF);
        }
        btn.setBackground(bg);
    }

    private static TextView tv(Context ctx, String text, float sp, int weight, int color) {
        TextView v = new TextView(ctx);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        try {
            Typeface base = ctx.getResources().getFont(R.font.google_sans_flex);
            v.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {
            v.setTypeface(Typeface.DEFAULT, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
        return v;
    }

    private static int dp(float d, float v) {
        return Math.round(v * d);
    }
}
