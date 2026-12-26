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
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Central manual duration settings for ALL floating popups in CleanYourTV:
 * - Popup Umum (Boost RAM, Transfer File, Browser, Pesan HP)
 * - Popup Live Score (Gol / Kick-off / Tes Skor)
 * - Popup Pengingat Tayangan TV
 * - Popup Peringatan Gempa BMKG
 * - Popup Waktu Sholat (Launcher banner)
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

    static final int DEF_GENERAL = 10;
    static final int DEF_LIVESCORE = 15;
    static final int DEF_REMINDER = 30;
    static final int DEF_BMKG = 20;
    static final int DEF_PRAYER = 15;
    static final int DEF_PRE_REMINDER_MIN = 5;
    static final boolean DEF_AUTO_SWITCH = true;

    private static final int[] CHOICES = {5, 8, 10, 15, 20, 30, 45, 60};
    private static final int[] PRE_MIN_CHOICES = {0, 2, 3, 5, 10, 15, 30};

    private PopupDurations() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int generalSec(Context ctx) {
        return clamp(prefs(ctx).getInt(K_GENERAL, DEF_GENERAL));
    }

    static int liveScoreSec(Context ctx) {
        return clamp(prefs(ctx).getInt(K_LIVESCORE, DEF_LIVESCORE));
    }

    static int reminderSec(Context ctx) {
        return clamp(prefs(ctx).getInt(K_REMINDER, DEF_REMINDER));
    }

    static int bmkgSec(Context ctx) {
        return clamp(prefs(ctx).getInt(K_BMKG, DEF_BMKG));
    }

    static int prayerSec(Context ctx) {
        return clamp(prefs(ctx).getInt(K_PRAYER, DEF_PRAYER));
    }

    /** Minutes before showtime for the 1st "Menjelang Tayang" reminder popup (0 = off / only at start). */
    static int preReminderMin(Context ctx) {
        int v = prefs(ctx).getInt(K_PRE_REMINDER_MIN, DEF_PRE_REMINDER_MIN);
        return Math.max(0, Math.min(60, v));
    }

    /** Global default for auto-switching to the target channel/app when a TV show reminder starts. */
    static boolean autoSwitchChannel(Context ctx) {
        return prefs(ctx).getBoolean(K_AUTO_SWITCH, DEF_AUTO_SWITCH);
    }

    static void setAutoSwitchChannel(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(K_AUTO_SWITCH, enabled).apply();
    }

    /** Resolves duration for LiveScoreService.showCustomBanner based on popup category. */
    static int resolveBannerSec(Context ctx, String title) {
        String low = title == null ? "" : title.toLowerCase(Locale.ROOT);
        if (low.contains("gempa") || low.contains("bmkg")) return bmkgSec(ctx);
        if (low.contains("sholat") || low.contains("adzan") || low.contains("imsak")) return prayerSec(ctx);
        if (low.contains("skor") || low.contains("live score") || low.contains("gol")) return liveScoreSec(ctx);
        if (low.contains("pengingat")) return reminderSec(ctx);
        return generalSec(ctx);
    }

    static void saveAll(Context ctx, int general, int liveScore, int reminder, int bmkg, int prayer) {
        saveAll(ctx, general, liveScore, reminder, bmkg, prayer, preReminderMin(ctx), autoSwitchChannel(ctx));
    }

    static void saveAll(Context ctx, int general, int liveScore, int reminder, int bmkg, int prayer, int preRemMin) {
        saveAll(ctx, general, liveScore, reminder, bmkg, prayer, preRemMin, autoSwitchChannel(ctx));
    }

    static void saveAll(Context ctx, int general, int liveScore, int reminder, int bmkg, int prayer,
                        int preRemMin, boolean autoSwitch) {
        int clampedPrayer = clamp(prayer);
        int clampedPre = Math.max(0, Math.min(60, preRemMin));
        boolean prevAuto = autoSwitchChannel(ctx);
        prefs(ctx).edit()
                .putInt(K_GENERAL, clamp(general))
                .putInt(K_LIVESCORE, clamp(liveScore))
                .putInt(K_REMINDER, clamp(reminder))
                .putInt(K_BMKG, clamp(bmkg))
                .putInt(K_PRAYER, clampedPrayer)
                .putInt(K_PRE_REMINDER_MIN, clampedPre)
                .putBoolean(K_AUTO_SWITCH, autoSwitch)
                .apply();
        // Immediately sync configured prayer popup duration to the Prayer Times add-on
        try {
            android.content.Intent sync = new android.content.Intent("com.majnioui.tv.prayer.ACTION_SET_DURATION");
            sync.setPackage("com.majnioui.tv.prayer");
            sync.putExtra("duration_seconds", clampedPrayer);
            ctx.getApplicationContext().sendBroadcast(sync);
        } catch (Throwable ignored) {}
        // Immediately re-sync all scheduled TV show reminders with the new pre-alert lead time & auto-switch!
        try {
            if (prevAuto != autoSwitch) {
                ShowReminders.setAutoSwitchAll(ctx.getApplicationContext(), autoSwitch);
            } else {
                ShowReminders.rescheduleAll(ctx.getApplicationContext());
            }
        } catch (Throwable ignored) {}
    }

    static String summary(Context ctx) {
        int g = generalSec(ctx), ls = liveScoreSec(ctx), rm = reminderSec(ctx),
                bm = bmkgSec(ctx), pr = prayerSec(ctx), pre = preReminderMin(ctx);
        String preTag = pre > 0 ? (" · H-" + pre + "m") : "";
        String autoTag = autoSwitchChannel(ctx) ? " · Auto-TV" : "";
        if (g == ls && ls == rm && rm == bm && bm == pr) {
            return "Semua " + g + "d" + preTag + autoTag;
        }
        return "Umum " + g + "d · Skor " + ls + "d" + preTag + autoTag;
    }

    private static int clamp(int sec) {
        return Math.max(3, Math.min(120, sec));
    }

    static void showDialog(Activity host, Runnable onSaved) {
        if (host == null || host.isFinishing()) return;
        final float d = host.getResources().getDisplayMetrics().density;
        final Dialog dlg = new Dialog(host, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(0xDE040810));
            dlg.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }

        final int[] vals = {
                generalSec(host),
                liveScoreSec(host),
                reminderSec(host),
                bmkgSec(host),
                prayerSec(host)
        };
        final int[] preMinVal = {preReminderMin(host)};
        final boolean[] autoSwitchVal = {autoSwitchChannel(host)};
        final String[] titles = {
                "Popup Umum (Boost RAM, File, Browser, Pesan)",
                "Popup Live Score Bola",
                "Popup Pengingat Tayangan TV",
                "Popup Peringatan Gempa BMKG",
                "Popup Waktu Sholat (Adzan & Tes)"
        };
        final int[] accentCols = {
                0xFF7DD3FC, 0xFFFBBF24, 0xFFC084FC, 0xFFFB923C, 0xFF4ADE80
        };

        FrameLayout outer = new FrameLayout(host);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);

        LinearLayout modal = new LinearLayout(host);
        modal.setOrientation(LinearLayout.VERTICAL);
        modal.setClipChildren(false);
        modal.setClipToPadding(false);
        modal.setPadding(dp(d, 26), dp(d, 14), dp(d, 26), dp(d, 14));
        GradientDrawable modalBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xF60F1D2C, 0xF60B111E}
        );
        modalBg.setCornerRadius(dp(d, 22));
        modalBg.setStroke(dp(d, 1), 0x48FFFFFF);
        modal.setBackground(modalBg);

        TextView kicker = tv(host, "CONTROL CENTER · DURASI & PENGINGAT POPUP", 10f, 600, 0xFF7DD3FC);
        kicker.setLetterSpacing(0.14f);
        modal.addView(kicker);

        TextView hdr = tv(host, "Atur Lama Tampil Semua Popup", 18.5f, 700, Color.WHITE);
        hdr.setPadding(0, dp(d, 2), 0, dp(d, 6));
        modal.addView(hdr);

        // Quick "Setel Semua Sama" preset bar
        LinearLayout quickBar = new LinearLayout(host);
        quickBar.setOrientation(LinearLayout.HORIZONTAL);
        quickBar.setGravity(Gravity.CENTER_VERTICAL);
        quickBar.setClipChildren(false);
        quickBar.setClipToPadding(false);
        quickBar.setPadding(0, dp(d, 2), 0, dp(d, 8));

        TextView qLbl = tv(host, "Setel Semua:", 11.5f, 600, 0xB8FFFFFF);
        qLbl.setPadding(0, 0, dp(d, 10), 0);
        quickBar.addView(qLbl);

        final TextView[] valViews = new TextView[5];
        final TextView[] preValHolder = new TextView[1];
        final TextView[] autoBtnHolder = new TextView[1];
        Runnable refreshAll = () -> {
            for (int i = 0; i < 5; i++) {
                if (valViews[i] != null) valViews[i].setText(vals[i] + " detik");
            }
            if (preValHolder[0] != null) {
                preValHolder[0].setText(preMinVal[0] <= 0 ? "Off (1x)" : preMinVal[0] + " menit");
            }
            if (autoBtnHolder[0] != null) {
                autoBtnHolder[0].setText(autoSwitchVal[0] ? "AKTIF (ON)" : "MATI (OFF)");
                if (!autoBtnHolder[0].isFocused()) {
                    styleAutoPill(d, autoBtnHolder[0], autoSwitchVal[0], false);
                }
            }
        };

        int[] quickPresets = {10, 15, 20, 30, 45};
        final TextView[] quickBtns = new TextView[quickPresets.length];
        for (int i = 0; i < quickPresets.length; i++) {
            final int sec = quickPresets[i];
            TextView qb = makePill(host, d, sec + "d", () -> {
                for (int k = 0; k < vals.length; k++) vals[k] = sec;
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

        // 5 category rows + 6th row for Pre-Show Reminder Lead Time ("Menjelang Tayang")
        final TextView[] minusBtns = new TextView[6];
        final TextView[] plusBtns = new TextView[6];
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            row.setPadding(dp(d, 14), dp(d, 4), dp(d, 14), dp(d, 4));
            GradientDrawable rbg = new GradientDrawable();
            rbg.setCornerRadius(dp(d, 12));
            rbg.setColor(0x18FFFFFF);
            rbg.setStroke(dp(d, 1), 0x24FFFFFF);
            row.setBackground(rbg);

            TextView t = tv(host, titles[i], 12.5f, 600, Color.WHITE);
            t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(t);

            TextView minus = makePill(host, d, "−", () -> {
                vals[idx] = stepChoice(CHOICES, vals[idx], -1);
                refreshAll.run();
            });
            minus.setId(View.generateViewId());
            row.addView(minus);

            TextView vTv = tv(host, vals[i] + " detik", 13f, 700, accentCols[i]);
            vTv.setGravity(Gravity.CENTER);
            vTv.setMinWidth(dp(d, 96));
            row.addView(vTv);
            valViews[i] = vTv;

            TextView plus = makePill(host, d, "+", () -> {
                vals[idx] = stepChoice(CHOICES, vals[idx], 1);
                refreshAll.run();
            });
            plus.setId(View.generateViewId());
            row.addView(plus);

            minusBtns[i] = minus;
            plusBtns[i] = plus;

            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(d, 4);
            modal.addView(row, rlp);
        }

        // Row 6: Pengingat Menjelang Tayangan (Popup 1 sebelum acara mulai, default 5 menit)
        LinearLayout preRow = new LinearLayout(host);
        preRow.setOrientation(LinearLayout.HORIZONTAL);
        preRow.setGravity(Gravity.CENTER_VERTICAL);
        preRow.setClipChildren(false);
        preRow.setClipToPadding(false);
        preRow.setPadding(dp(d, 14), dp(d, 4), dp(d, 14), dp(d, 4));
        GradientDrawable prbg = new GradientDrawable();
        prbg.setCornerRadius(dp(d, 12));
        prbg.setColor(0x2238BDF8);
        prbg.setStroke(dp(d, 1), 0x487DD3FC);
        preRow.setBackground(prbg);

        LinearLayout preLeft = new LinearLayout(host);
        preLeft.setOrientation(LinearLayout.VERTICAL);
        preLeft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        preLeft.addView(tv(host, "Pengingat Menjelang Tayang (Popup ke-1)", 12.5f, 600, Color.WHITE));
        preLeft.addView(tv(host, "Muncul 2x: menjelang tayang & tepat saat mulai", 10f, 400, 0xB8FFFFFF));
        preRow.addView(preLeft);

        TextView preMinus = makePill(host, d, "−", () -> {
            preMinVal[0] = stepChoice(PRE_MIN_CHOICES, preMinVal[0], -1);
            refreshAll.run();
        });
        preMinus.setId(View.generateViewId());
        preRow.addView(preMinus);

        TextView preTv = tv(host, preMinVal[0] <= 0 ? "Off (1x)" : preMinVal[0] + " menit", 13f, 700, 0xFFFDE047);
        preTv.setGravity(Gravity.CENTER);
        preTv.setMinWidth(dp(d, 96));
        preRow.addView(preTv);
        preValHolder[0] = preTv;

        TextView prePlus = makePill(host, d, "+", () -> {
            preMinVal[0] = stepChoice(PRE_MIN_CHOICES, preMinVal[0], 1);
            refreshAll.run();
        });
        prePlus.setId(View.generateViewId());
        preRow.addView(prePlus);

        minusBtns[5] = preMinus;
        plusBtns[5] = prePlus;
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prlp.bottomMargin = dp(d, 4);
        modal.addView(preRow, prlp);

        // Row 7: Auto-Pindah Channel saat Tayangan Dimulai
        LinearLayout autoRow = new LinearLayout(host);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setClipChildren(false);
        autoRow.setClipToPadding(false);
        autoRow.setPadding(dp(d, 14), dp(d, 4), dp(d, 14), dp(d, 4));
        GradientDrawable arbg = new GradientDrawable();
        arbg.setCornerRadius(dp(d, 12));
        arbg.setColor(0x2034D399);
        arbg.setStroke(dp(d, 1), 0x484ADE80);
        autoRow.setBackground(arbg);

        LinearLayout autoLeft = new LinearLayout(host);
        autoLeft.setOrientation(LinearLayout.VERTICAL);
        autoLeft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        autoLeft.addView(tv(host, "Auto-Pindah Channel saat Tayang", 12.5f, 600, Color.WHITE));
        autoLeft.addView(tv(host, "Otomatis buka channel/app saat waktu tayang tiba (bisa diatur per jadwal)", 10f, 400, 0xB8FFFFFF));
        autoRow.addView(autoLeft);

        TextView autoToggleBtn = tv(host, autoSwitchVal[0] ? "AKTIF (ON)" : "MATI (OFF)", 12f, 700, Color.WHITE);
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
            autoToggleBtn.setText(autoSwitchVal[0] ? "AKTIF (ON)" : "MATI (OFF)");
            styleAutoPill(d, autoToggleBtn, autoSwitchVal[0], autoToggleBtn.isFocused());
        });
        autoBtnHolder[0] = autoToggleBtn;
        autoRow.addView(autoToggleBtn);

        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.bottomMargin = dp(d, 4);
        modal.addView(autoRow, arlp);

        // Footer buttons
        LinearLayout foot = new LinearLayout(host);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setClipChildren(false);
        foot.setClipToPadding(false);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(d, 5);
        foot.setLayoutParams(flp);

        TextView btnReset = makePill(host, d, "Default", () -> {
            vals[0] = DEF_GENERAL;
            vals[1] = DEF_LIVESCORE;
            vals[2] = DEF_REMINDER;
            vals[3] = DEF_BMKG;
            vals[4] = DEF_PRAYER;
            preMinVal[0] = DEF_PRE_REMINDER_MIN;
            autoSwitchVal[0] = DEF_AUTO_SWITCH;
            refreshAll.run();
        });
        btnReset.setId(View.generateViewId());
        LinearLayout.LayoutParams brlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brlp.rightMargin = dp(d, 9);
        foot.addView(btnReset, brlp);

        TextView btnCancel = makePill(host, d, "Batal", dlg::dismiss);
        btnCancel.setId(View.generateViewId());
        LinearLayout.LayoutParams bclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bclp.rightMargin = dp(d, 9);
        foot.addView(btnCancel, bclp);

        TextView btnSave = makePill(host, d, "Simpan & Terapkan", () -> {
            saveAll(host, vals[0], vals[1], vals[2], vals[3], vals[4], preMinVal[0], autoSwitchVal[0]);
            Toast.makeText(host, "Durasi popup disimpan (" + summary(host) + ")", Toast.LENGTH_SHORT).show();
            dlg.dismiss();
            if (onSaved != null) onSaved.run();
        });
        btnSave.setId(View.generateViewId());
        foot.addView(btnSave);
        modal.addView(foot);

        // Explicit 4-way D-pad focus graph (zero leaks or jumps!)
        for (int i = 0; i < quickBtns.length; i++) {
            quickBtns[i].setNextFocusUpId(quickBtns[i].getId());
            quickBtns[i].setNextFocusDownId(minusBtns[0].getId());
            quickBtns[i].setNextFocusLeftId(i > 0 ? quickBtns[i - 1].getId() : quickBtns[i].getId());
            quickBtns[i].setNextFocusRightId(i + 1 < quickBtns.length ? quickBtns[i + 1].getId() : quickBtns[i].getId());
        }
        for (int i = 0; i < 6; i++) {
            int upLeft = i > 0 ? minusBtns[i - 1].getId() : quickBtns[0].getId();
            int upRight = i > 0 ? plusBtns[i - 1].getId() : quickBtns[quickBtns.length - 1].getId();
            int dnLeft = i + 1 < 6 ? minusBtns[i + 1].getId() : autoToggleBtn.getId();
            int dnRight = i + 1 < 6 ? plusBtns[i + 1].getId() : autoToggleBtn.getId();
            minusBtns[i].setNextFocusUpId(upLeft);
            minusBtns[i].setNextFocusDownId(dnLeft);
            minusBtns[i].setNextFocusLeftId(minusBtns[i].getId());
            minusBtns[i].setNextFocusRightId(plusBtns[i].getId());
            plusBtns[i].setNextFocusUpId(upRight);
            plusBtns[i].setNextFocusDownId(dnRight);
            plusBtns[i].setNextFocusLeftId(minusBtns[i].getId());
            plusBtns[i].setNextFocusRightId(plusBtns[i].getId());
        }
        autoToggleBtn.setNextFocusUpId(plusBtns[5].getId());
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

        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(dp(d, 680), ViewGroup.LayoutParams.WRAP_CONTENT);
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
        dlg.show();
        plusBtns[0].post(plusBtns[0]::requestFocus);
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
        TextView btn = tv(ctx, text, 12.5f, 600, Color.WHITE);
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
