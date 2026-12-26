package com.gathin.tvhome;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

/**
 * Apple tvOS-style dark frosted / liquid glass Control Center drawer anchored on the right edge
 * of the Home screen. Includes Wi-Fi/VPN, Bluetooth, Storage, 1-Click RAM Boost, Live Score
 * toggle/test, Phone Web Remote URL, Prayer Times, Sleep Timer, Screensaver, TV Settings, and Launcher Menu.
 */
final class ControlCenter {
    interface Actions {
        String wifiStatus();
        boolean vpnActive();
        String storageStatus();
        String ramStatus();
        String weatherStatus();
        String nextPrayerStatus();
        boolean liveScoreEnabled();
        boolean ambientMusicEnabled();
        boolean weeklyCleanEnabled();
        String webRemoteUrl();
        void openWeatherForecast();
        void openBmkgLatest();
        void openWifi();
        void openWifiLong();
        void openBluetooth();
        void openStorage();
        void boostRam();
        void toggleWeeklyClean();
        void openSportsHub();
        void testLiveScore();
        void showWebRemoteInfo();
        void openTvGuide();
        void openShowReminders();
        void openPrayerApp();
        void previewPrayerPopup();
        void openSleepTimer();
        void startScreensaver();
        void toggleAmbientMusic();
        void openPopupDurations();
        String channelSourcesSummary();
        void openChannelSources();
        void openTvSettings();
        void openLauncherMenu();
        void onClosed();
    }

    private final Context ctx;
    private final FrameLayout host;
    private final Actions actions;
    private final float density;

    private FrameLayout scrim;
    private LiquidGlassDrawer drawer;
    private TextView weatherLine;
    private TextView vpnBadge;
    private TextView wifiSub;
    private TextView storageSub;
    private TextView ramSub;
    private TextView liveScoreSub;
    private TextView remoteSub;
    private TextView prayerSub;
    private TextView reminderSub;
    private TextView popupDurSub;
    private TextView channelSourcesSub;
    private View firstTile;
    private boolean open;
    private final java.util.Map<View, Integer> savedDescFocus = new java.util.IdentityHashMap<>();
    private final java.util.Map<View, Boolean> savedFocusable = new java.util.IdentityHashMap<>();

    ControlCenter(Context ctx, FrameLayout host, Actions actions) {
        this.ctx = ctx;
        this.host = host;
        this.actions = actions;
        this.density = ctx.getResources().getDisplayMetrics().density;
    }

    boolean isOpen() {
        return open;
    }

    void bringToFront() {
        if (scrim != null) scrim.bringToFront();
    }

    void open() {
        if (open) return;
        if (scrim == null) buildView();
        refreshDynamicInfo();
        blockBackgroundFocus(true);
        open = true;
        scrim.setVisibility(View.VISIBLE);
        scrim.bringToFront();

        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(200).start();

        drawer.setTranslationX(dp(380));
        drawer.setAlpha(0.3f);
        drawer.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(260)
                .setInterpolator(new DecelerateInterpolator(2.2f))
                .start();

        if (firstTile != null) {
            firstTile.post(firstTile::requestFocus);
        }
    }

    void close() {
        if (!open || scrim == null) return;
        open = false;
        blockBackgroundFocus(false);
        scrim.animate().alpha(0f).setDuration(180).start();
        drawer.animate()
                .translationX(dp(380))
                .alpha(0f)
                .setDuration(200)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .withEndAction(() -> {
                    if (!open && scrim != null) {
                        scrim.setVisibility(View.GONE);
                        actions.onClosed();
                    }
                })
                .start();
    }

    private void blockBackgroundFocus(boolean block) {
        if (host == null) return;
        if (block) {
            savedDescFocus.clear();
            savedFocusable.clear();
            for (int i = 0; i < host.getChildCount(); i++) {
                View child = host.getChildAt(i);
                if (child == scrim) continue;
                savedFocusable.put(child, child.isFocusable());
                child.setFocusable(false);
                if (child instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) child;
                    savedDescFocus.put(vg, vg.getDescendantFocusability());
                    vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                }
            }
        } else {
            for (java.util.Map.Entry<View, Integer> e : savedDescFocus.entrySet()) {
                if (e.getKey() instanceof ViewGroup) {
                    ((ViewGroup) e.getKey()).setDescendantFocusability(e.getValue());
                }
            }
            for (java.util.Map.Entry<View, Boolean> e : savedFocusable.entrySet()) {
                e.getKey().setFocusable(e.getValue());
            }
            savedDescFocus.clear();
            savedFocusable.clear();
        }
    }

    void refreshDynamicInfo() {
        if (weatherLine != null) {
            String w = actions.weatherStatus();
            weatherLine.setText((w == null || w.isEmpty() ? "Pematangsiantar" : w) + "  ›  5 Hari");
        }
        if (vpnBadge != null) {
            vpnBadge.setVisibility(actions.vpnActive() ? View.VISIBLE : View.GONE);
        }
        if (wifiSub != null) {
            String ws = actions.wifiStatus();
            wifiSub.setText((ws == null || ws.isEmpty() ? "Wi-Fi" : ws) + " · Tahan: Speed");
        }
        if (storageSub != null) {
            String ss = actions.storageStatus();
            storageSub.setText(ss == null || ss.isEmpty() ? "Ruang perangkat" : ss);
        }
        if (ramSub != null) {
            String rs = actions.ramStatus();
            String auto = actions.weeklyCleanEnabled() ? " · Auto/Mgg" : "";
            ramSub.setText((rs == null || rs.isEmpty() ? "1-Klik bersihkan" : rs) + auto);
        }
        if (liveScoreSub != null) {
            liveScoreSub.setText("Klasemen · Tahan: Tes Skor");
        }
        if (remoteSub != null) {
            String u = actions.webRemoteUrl();
            remoteSub.setText(u == null || u.isEmpty() ? "QR & Remote :8765" : "QR · " + u.replace("http://", ""));
        }
        if (prayerSub != null) {
            String ps = actions.nextPrayerStatus();
            prayerSub.setText(ps == null || ps.isEmpty() ? "Tahan OK: Tes Popup" : ps);
        }
        if (reminderSub != null) {
            int n = ShowReminders.loadAll(ctx).size();
            String autoTag = PopupDurations.autoSwitchChannel(ctx) ? " · Auto-TV" : "";
            reminderSub.setText(n > 0 ? (n + " aktif" + autoTag) : ("Atur jadwal" + autoTag));
        }
        if (popupDurSub != null) {
            popupDurSub.setText(PopupDurations.summary(ctx));
        }
        if (channelSourcesSub != null) {
            String cs = actions.channelSourcesSummary();
            channelSourcesSub.setText(cs == null || cs.isEmpty() ? "Atur" : cs + "  ›");
        }
    }

    private void buildView() {
        scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xA804060A);
        scrim.setElevation(dp(40));
        scrim.setTranslationZ(dp(40));
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> close());
        scrim.setVisibility(View.GONE);

        drawer = new LiquidGlassDrawer(ctx, dp(24));
        drawer.setElevation(dp(18));
        drawer.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(24));
            }
        });
        drawer.setClipToOutline(true);
        drawer.setClickable(true);

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.setPadding(dp(16), dp(8), dp(16), dp(6));

        // 1. Header
        LinearLayout headerTop = new LinearLayout(ctx);
        headerTop.setOrientation(LinearLayout.HORIZONTAL);
        headerTop.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView eyebrow = label("CONTROL CENTER", 9f, 500, 0x99FFFFFF);
        eyebrow.setLetterSpacing(0.16f);
        titleCol.addView(eyebrow);

        TextClock clk = new TextClock(ctx);
        clk.setFormat12Hour("h:mm");
        clk.setFormat24Hour("HH:mm");
        clk.setTextColor(Color.WHITE);
        clk.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        clk.setIncludeFontPadding(false);
        clk.setTypeface(font(600));
        titleCol.addView(clk);
        headerTop.addView(titleCol);

        vpnBadge = label("VPN AKTIF", 9.5f, 600, 0xFF042616);
        vpnBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable vpnBg = new GradientDrawable();
        vpnBg.setColor(0xFF4ADE80);
        vpnBg.setCornerRadius(dp(99));
        vpnBadge.setBackground(vpnBg);
        vpnBadge.setVisibility(View.GONE);
        headerTop.addView(vpnBadge);
        content.addView(headerTop);

        weatherLine = label("Pematangsiantar  ›  5 Hari", 11f, 500, 0xD9FFFFFF);
        weatherLine.setSingleLine(true);
        weatherLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        weatherLine.setFocusable(true);
        weatherLine.setClickable(true);
        weatherLine.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(3);
        wlp.bottomMargin = dp(5);
        weatherLine.setLayoutParams(wlp);
        styleWeatherPill(false);
        weatherLine.setOnFocusChangeListener((v, focused) -> {
            styleWeatherPill(focused);
            v.animate().scaleX(focused ? 1.02f : 1f).scaleY(focused ? 1.02f : 1f).setDuration(120).start();
        });
        weatherLine.setOnClickListener(v -> { close(); actions.openWeatherForecast(); });
        weatherLine.setOnLongClickListener(v -> { close(); actions.openBmkgLatest(); return true; });
        weatherLine.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                close();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        content.addView(weatherLine);

        // 2. Grid Row 1: Wi-Fi + Bluetooth
        View wifiTile = makeTile(R.drawable.ic_wifi, "Wi-Fi", "Jaringan", 0xFF38BDF8,
                true, () -> { close(); actions.openWifi(); }, () -> { close(); actions.openWifiLong(); });
        wifiSub = wifiTile.findViewWithTag("sub");
        View btTile = makeTile(R.drawable.ic_bluetooth, "Bluetooth", "Aksesoris & Remote", 0xFF60A5FA,
                false, () -> { close(); actions.openBluetooth(); }, null);
        content.addView(makeRow(wifiTile, btTile));
        firstTile = wifiTile;

        // 3. Grid Row 2: Penyimpanan + Boost RAM (Hold: toggle weekly auto-clean)
        View storageTile = makeTile(R.drawable.ic_storage, "Penyimpanan", "Ruang TV", 0xFFA78BFA,
                true, () -> { close(); actions.openStorage(); }, () -> { actions.toggleWeeklyClean(); refreshDynamicInfo(); });
        storageSub = storageTile.findViewWithTag("sub");
        View boostTile = makeTile(R.drawable.ic_bolt, "Boost RAM", "1-Klik bersihkan", 0xFF34D399,
                false, () -> { actions.boostRam(); refreshDynamicInfo(); },
                () -> { actions.toggleWeeklyClean(); refreshDynamicInfo(); });
        ramSub = boostTile.findViewWithTag("sub");
        content.addView(makeRow(storageTile, boostTile));

        // 4. Grid Row 3: Klasemen & Skor Bola + Remote Web & QR Wi-Fi
        View liveScoreTile = makeTile(R.drawable.ic_trophy, "Klasemen Bola", "Klasemen · Tahan: Tes Skor", 0xFFFBBF24,
                true, () -> { close(); actions.openSportsHub(); },
                () -> { close(); actions.testLiveScore(); });
        liveScoreSub = liveScoreTile.findViewWithTag("sub");
        View remoteTile = makeTile(R.drawable.ic_remote, "Remote & QR", "QR Remote Web", 0xFF38BDF8,
                false, () -> { close(); actions.showWebRemoteInfo(); }, null);
        remoteSub = remoteTile.findViewWithTag("sub");
        content.addView(makeRow(liveScoreTile, remoteTile));

        // 5. Grid Row 4: Jadwal TV Harian (EPG) + Jadwal Sholat
        View tvGuideTile = makeTile(R.drawable.ic_bell, "Jadwal TV", "EPG Harian WIB", 0xFFFB923C,
                true, () -> { close(); actions.openTvGuide(); }, null);
        View prayerTile = makeTile(R.drawable.ic_moon, "Jadwal Sholat", "Tahan OK: Tes Popup", 0xFF4ADE80,
                false, () -> { close(); actions.openPrayerApp(); }, () -> { close(); actions.previewPrayerPopup(); });
        prayerSub = prayerTile.findViewWithTag("sub");
        content.addView(makeRow(tvGuideTile, prayerTile));

        // 5b. Grid Row 5: Pengingat TV (moved from top bar) + Durasi Semua Popup
        View reminderTile = makeTile(R.drawable.ic_bell, "Pengingat TV", "Atur jadwal", 0xFFC084FC,
                true, () -> { close(); actions.openShowReminders(); }, null);
        reminderSub = reminderTile.findViewWithTag("sub");
        View popupDurTile = makeTile(R.drawable.ic_timer, "Durasi Popup", PopupDurations.summary(ctx), 0xFF38BDF8,
                false, () -> { close(); actions.openPopupDurations(); }, null);
        popupDurSub = popupDurTile.findViewWithTag("sub");
        content.addView(makeRow(reminderTile, popupDurTile));

        // 5c. Compact full-width toggle row: Channel Beranda (Enable/Disable channel apps)
        LinearLayout chRow = new LinearLayout(ctx);
        chRow.setOrientation(LinearLayout.HORIZONTAL);
        chRow.setGravity(Gravity.CENTER_VERTICAL);
        chRow.setPadding(dp(12), 0, dp(12), 0);
        chRow.setFocusable(true);
        chRow.setClickable(true);
        chRow.setId(View.generateViewId());
        GradientDrawable chIdle = new GradientDrawable();
        chIdle.setCornerRadius(dp(12));
        chIdle.setColor(0x1EFFFFFF);
        chIdle.setStroke(dp(1), 0x36FFFFFF);
        GradientDrawable chFocus = new GradientDrawable();
        chFocus.setCornerRadius(dp(12));
        chFocus.setColor(0xEBFFFFFF);
        chRow.setBackground(chIdle);
        ImageView chIcon = new ImageView(ctx);
        chIcon.setImageResource(R.drawable.ic_recent_apps);
        chIcon.setColorFilter(0xFF7DD3FC);
        LinearLayout.LayoutParams chilp = new LinearLayout.LayoutParams(dp(15), dp(15));
        chilp.rightMargin = dp(8);
        chRow.addView(chIcon, chilp);
        TextView chTitle = label("Channel Beranda", 11.5f, 600, Color.WHITE);
        chTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chRow.addView(chTitle);
        channelSourcesSub = label("Atur", 10f, 600, 0xCC7DD3FC);
        channelSourcesSub.setSingleLine(true);
        chRow.addView(channelSourcesSub);
        chRow.setOnFocusChangeListener((v, f) -> {
            chRow.setBackground(f ? chFocus : chIdle);
            chTitle.setTextColor(f ? 0xFF0A0F1A : Color.WHITE);
            channelSourcesSub.setTextColor(f ? 0xFF0369A1 : 0xCC7DD3FC);
            chIcon.setColorFilter(f ? 0xFF0284C7 : 0xFF7DD3FC);
            v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
        });
        chRow.setOnClickListener(v -> { close(); actions.openChannelSources(); });
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
        chLp.topMargin = dp(1);
        chLp.bottomMargin = dp(3);
        content.addView(chRow, chLp);

        View spacer = new View(ctx);
        content.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        // 6. Bottom 4-Pill Strip: Sleep | Layar (hold: Ambient Musik) | Setelan | Menu
        View sleepPill = makePill(R.drawable.ic_moon, "Sleep", true, false,
                () -> { close(); actions.openSleepTimer(); });
        View dreamPill = makePill(R.drawable.ic_screensaver, "Layar", false, false,
                () -> { close(); actions.startScreensaver(); });
        dreamPill.setOnLongClickListener(v -> { actions.toggleAmbientMusic(); return true; });
        View tvSettings = makePill(R.drawable.ic_settings, "Setelan", false, false,
                () -> { close(); actions.openTvSettings(); });
        View launcherMenu = makePill(R.drawable.ic_control_center, "Menu", false, true,
                () -> { close(); actions.openLauncherMenu(); });
        content.addView(makeRow4(sleepPill, dreamPill, tvSettings, launcherMenu));

        // Explicit D-pad focus graph across 5x2 tiles + 4 bottom pills
        View[][] grid = {
                {wifiTile, btTile},
                {storageTile, boostTile},
                {liveScoreTile, remoteTile},
                {tvGuideTile, prayerTile},
                {reminderTile, popupDurTile}
        };
        weatherLine.setId(View.generateViewId());
        for (View[] r : grid) for (View cell : r) cell.setId(View.generateViewId());
        sleepPill.setId(View.generateViewId());
        dreamPill.setId(View.generateViewId());
        tvSettings.setId(View.generateViewId());
        launcherMenu.setId(View.generateViewId());

        weatherLine.setNextFocusDownId(wifiTile.getId());
        weatherLine.setNextFocusUpId(weatherLine.getId());
        weatherLine.setNextFocusLeftId(weatherLine.getId());
        weatherLine.setNextFocusRightId(weatherLine.getId());

        for (int r = 0; r < grid.length; r++) {
            for (int c = 0; c < 2; c++) {
                View cell = grid[r][c];
                cell.setNextFocusUpId(r > 0 ? grid[r - 1][c].getId() : weatherLine.getId());
                if (r + 1 < grid.length) {
                    cell.setNextFocusDownId(grid[r + 1][c].getId());
                } else {
                    cell.setNextFocusDownId(chRow.getId());
                }
                cell.setNextFocusLeftId(c == 1 ? grid[r][0].getId() : cell.getId());
                cell.setNextFocusRightId(c == 0 ? grid[r][1].getId() : cell.getId());
            }
        }

        chRow.setNextFocusUpId(reminderTile.getId());
        chRow.setNextFocusDownId(sleepPill.getId());
        chRow.setNextFocusLeftId(chRow.getId());
        chRow.setNextFocusRightId(chRow.getId());

        sleepPill.setNextFocusUpId(chRow.getId());
        sleepPill.setNextFocusDownId(sleepPill.getId());
        sleepPill.setNextFocusLeftId(sleepPill.getId());
        sleepPill.setNextFocusRightId(dreamPill.getId());

        dreamPill.setNextFocusUpId(chRow.getId());
        dreamPill.setNextFocusDownId(dreamPill.getId());
        dreamPill.setNextFocusLeftId(sleepPill.getId());
        dreamPill.setNextFocusRightId(tvSettings.getId());

        tvSettings.setNextFocusUpId(chRow.getId());
        tvSettings.setNextFocusDownId(tvSettings.getId());
        tvSettings.setNextFocusLeftId(dreamPill.getId());
        tvSettings.setNextFocusRightId(launcherMenu.getId());

        launcherMenu.setNextFocusUpId(chRow.getId());
        launcherMenu.setNextFocusDownId(launcherMenu.getId());
        launcherMenu.setNextFocusLeftId(tvSettings.getId());
        launcherMenu.setNextFocusRightId(launcherMenu.getId());

        TextView hint = label("Tahan OK: Cuaca (BMKG) · Wi-Fi (Speed) · Boost (Auto) · Layar (Ambient)", 8.3f, 400, 0x85FFFFFF);
        hint.setSingleLine(true);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(3), 0, 0);
        content.addView(hint);

        drawer.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(358), ViewGroup.LayoutParams.MATCH_PARENT);
        dlp.gravity = Gravity.END;
        dlp.setMargins(0, dp(14), dp(24), dp(14));
        scrim.addView(drawer, dlp);

        host.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private LinearLayout makeRow(View left, View right) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(3.5f);
        row.setLayoutParams(rlp);

        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        llp.rightMargin = dp(4);
        row.addView(left, llp);

        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp2.leftMargin = dp(4);
        row.addView(right, rlp2);
        return row;
    }

    private LinearLayout makeRow4(View a, View b, View c, View d) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(4);
        row.setLayoutParams(rlp);
        View[] views = {a, b, c, d};
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(2.5f);
            if (i < views.length - 1) lp.rightMargin = dp(2.5f);
            row.addView(views[i], lp);
        }
        return row;
    }

    private LinearLayout makeRow3(View a, View b, View c) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(4);
        row.setLayoutParams(rlp);

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = dp(3);
        row.addView(a, lp1);

        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = dp(3);
        lp2.rightMargin = dp(3);
        row.addView(b, lp2);

        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp3.leftMargin = dp(3);
        row.addView(c, lp3);
        return row;
    }

    private View makeTile(int iconRes, String title, String subtitle, int accentColor,
                          boolean isLeftCol, Runnable onClick, Runnable onLongClick) {
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(11), dp(4.5f), dp(11), dp(4.5f));
        tile.setFocusable(true);
        tile.setClickable(true);

        FrameLayout iconWrap = new FrameLayout(ctx);
        int ibox = dp(20);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ibox, ibox);
        ilp.bottomMargin = dp(2);
        iconWrap.setLayoutParams(ilp);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setShape(GradientDrawable.OVAL);
        ibg.setColor((accentColor & 0x00FFFFFF) | 0x33000000);
        iconWrap.setBackground(ibg);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setImageTintList(ColorStateList.valueOf(accentColor));
        iconWrap.addView(iv, new FrameLayout.LayoutParams(dp(13), dp(13), Gravity.CENTER));
        tile.addView(iconWrap);

        TextView tvTitle = label(title, 12.5f, 600, Color.WHITE);
        tvTitle.setSingleLine(true);
        tile.addView(tvTitle);

        TextView tvSub = label(subtitle, 9.8f, 400, 0xA8FFFFFF);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvSub.setTag("sub");
        tvSub.setPadding(0, dp(1), 0, 0);
        tile.addView(tvSub);

        applyTileStyle(tile, tvTitle, tvSub, iv, iconWrap, accentColor, false);

        tile.setOnFocusChangeListener((v, focused) -> {
            applyTileStyle(tile, tvTitle, tvSub, iv, iconWrap, accentColor, focused);
            v.animate().scaleX(focused ? 1.025f : 1f).scaleY(focused ? 1.025f : 1f).setDuration(130).start();
        });
        tile.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        if (onLongClick != null) {
            tile.setOnLongClickListener(v -> {
                onLongClick.run();
                return true;
            });
        }
        tile.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_BACK || (isLeftCol && keyCode == KeyEvent.KEYCODE_DPAD_LEFT)) {
                close();
                return true;
            }
            if (!isLeftCol && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            return false;
        });
        return tile;
    }

    private View makePill(int iconRes, String title, boolean isLeftEdge, boolean isRightEdge, Runnable onClick) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(7), dp(7), dp(7), dp(7));
        pill.setFocusable(true);
        pill.setClickable(true);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(14), dp(14));
        ilp.rightMargin = dp(5);
        pill.addView(iv, ilp);

        TextView tv = label(title, 11.5f, 600, Color.WHITE);
        tv.setSingleLine(true);
        pill.addView(tv);

        applyPillStyle(pill, tv, iv, false);
        pill.setOnFocusChangeListener((v, focused) -> {
            applyPillStyle(pill, tv, iv, focused);
            v.animate().scaleX(focused ? 1.025f : 1f).scaleY(focused ? 1.025f : 1f).setDuration(130).start();
        });
        pill.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        pill.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_BACK || (isLeftEdge && keyCode == KeyEvent.KEYCODE_DPAD_LEFT)) {
                close();
                return true;
            }
            if (isRightEdge && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            return false;
        });
        return pill;
    }

    private void applyTileStyle(LinearLayout tile, TextView title, TextView sub,
                                ImageView iv, FrameLayout iconWrap, int accent, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (focused) {
            bg.setColor(0xF2FFFFFF);
            bg.setStroke(dp(1), 0xFFFFFFFF);
            title.setTextColor(0xFF0A0D14);
            sub.setTextColor(0xB30A0D14);
            GradientDrawable ibg = new GradientDrawable();
            ibg.setShape(GradientDrawable.OVAL);
            ibg.setColor((accent & 0x00FFFFFF) | 0x26000000);
            iconWrap.setBackground(ibg);
            iv.setImageTintList(ColorStateList.valueOf(0xFF0F172A));
        } else {
            bg.setColor(0x1CFFFFFF);
            bg.setStroke(dp(1), 0x24FFFFFF);
            title.setTextColor(Color.WHITE);
            sub.setTextColor(0xA6FFFFFF);
            GradientDrawable ibg = new GradientDrawable();
            ibg.setShape(GradientDrawable.OVAL);
            ibg.setColor((accent & 0x00FFFFFF) | 0x33000000);
            iconWrap.setBackground(ibg);
            iv.setImageTintList(ColorStateList.valueOf(accent));
        }
        tile.setBackground(bg);
    }

    private void styleWeatherPill(boolean focused) {
        if (weatherLine == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        if (focused) {
            bg.setColor(0xF2FFFFFF);
            weatherLine.setTextColor(0xFF0A0D14);
        } else {
            bg.setColor(0x18FFFFFF);
            bg.setStroke(dp(1), 0x26FFFFFF);
            weatherLine.setTextColor(0xD9FFFFFF);
        }
        weatherLine.setBackground(bg);
    }

    private void applyPillStyle(LinearLayout pill, TextView tv, ImageView iv, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF2FFFFFF);
            tv.setTextColor(0xFF0A0D14);
            iv.setImageTintList(ColorStateList.valueOf(0xFF0A0D14));
        } else {
            bg.setColor(0x1EFFFFFF);
            bg.setStroke(dp(1), 0x2BFFFFFF);
            tv.setTextColor(Color.WHITE);
            iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        }
        pill.setBackground(bg);
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(font(weight));
        return tv;
    }

    private Typeface font(int weight) {
        try {
            Typeface base = ctx.getResources().getFont(R.font.google_sans_flex);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            return Typeface.DEFAULT;
        }
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    static final class LiquidGlassDrawer extends FrameLayout {
        private final float radius;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF rimRect = new RectF();
        private final float strokeW;

        LiquidGlassDrawer(Context ctx, float radius) {
            super(ctx);
            this.radius = radius;
            this.strokeW = Math.max(1.5f, ctx.getResources().getDisplayMetrics().density * 1.15f);
            setWillNotDraw(false);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(strokeW);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) return;
            rect.set(0, 0, w, h);
            float half = strokeW * 0.5f;
            rimRect.set(half, half, w - half, h - half);
            fill.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0xED0B101A, 0xF4070A11, 0xF805070C},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            sheen.setShader(new LinearGradient(0, 0, 0, h * 0.34f,
                    new int[]{0x22FFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            glow.setShader(new RadialGradient(w * 0.2f, h * 0.12f, w * 0.9f,
                    new int[]{0x1F38BDF8, 0x084ADE80, 0x00000000},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            rim.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0x5CFFFFFF, 0x26FFFFFF, 0x1AFFFFFF, 0x38FFFFFF},
                    new float[]{0f, 0.25f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRoundRect(rect, radius, radius, fill);
            canvas.drawRoundRect(rect, radius, radius, glow);
            canvas.drawRoundRect(rect, radius, radius, sheen);
            canvas.drawRoundRect(rimRect, radius, radius, rim);
            super.onDraw(canvas);
        }
    }
}
