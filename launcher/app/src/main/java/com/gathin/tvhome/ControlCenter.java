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
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.List;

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
        String liveScoreFilterSummary();
        void openLiveScoreFilter();
        void toggleGlassMode();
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
    private TextView liveScoreFilterSub;
    private TextView glassModeSub;
    private ImageView glassModeIcon;
    private View firstTile;
    private TextView tabControlBtn;
    private TextView tabNotifBtn;
    private FrameLayout tabBody;
    private LinearLayout controlPage;
    private LinearLayout notifPage;
    private LinearLayout notifList;
    private TextView notifStatusLine;
    private TextView notifClearBtn;
    private int activeTab = 0; // 0 = Kontrol, 1 = Notifikasi
    private final AppNotificationStore.Listener notifListener = this::refreshNotificationsUi;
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
        AppNotificationStore.addListener(notifListener);
        refreshDynamicInfo();
        refreshNotificationsUi();
        switchTab(activeTab, false);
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

        if (activeTab == 1 && tabNotifBtn != null) {
            tabNotifBtn.requestFocus();
            tabNotifBtn.post(tabNotifBtn::requestFocus);
            tabNotifBtn.postDelayed(() -> { if (open && activeTab == 1) tabNotifBtn.requestFocus(); }, 90L);
        } else if (firstTile != null) {
            firstTile.requestFocus();
            firstTile.post(firstTile::requestFocus);
            firstTile.postDelayed(() -> { if (open && activeTab == 0) firstTile.requestFocus(); }, 90L);
        }
    }

    void close() {
        if (!open || scrim == null) return;
        open = false;
        AppNotificationStore.removeListener(notifListener);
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
            View cur = host.findFocus();
            if (cur != null) cur.clearFocus();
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
        if (liveScoreFilterSub != null) {
            String lf = actions.liveScoreFilterSummary();
            liveScoreFilterSub.setText(lf == null || lf.isEmpty() ? "Atur" : lf + "  ›");
        }
        refreshGlassTheme();
        updateTabStyles();
    }

    void refreshGlassTheme() {
        boolean dark = GlassTheme.isDark(ctx);
        if (glassModeSub != null) {
            glassModeSub.setText(dark ? "Dark Glass  ●" : "Light Glass  ○");
            glassModeSub.setTextColor(dark ? 0xFFA5B4FC : 0xCC7DD3FC);
        }
        if (glassModeIcon != null) {
            glassModeIcon.setColorFilter(dark ? 0xFF818CF8 : 0xFF7DD3FC);
        }
        if (drawer != null) {
            drawer.refreshTheme();
        }
    }

    private void updateTabStyles() {
        int n = AppNotificationStore.count(ctx);
        if (tabControlBtn != null) {
            boolean sel = activeTab == 0;
            boolean foc = tabControlBtn.isFocused();
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(99));
            bg.setColor(foc ? 0xF5FFFFFF : (sel ? 0x3838BDF8 : 0x16FFFFFF));
            bg.setStroke(dp(1), foc ? 0xFFFFFFFF : (sel ? 0x807DD3FC : 0x26FFFFFF));
            tabControlBtn.setBackground(bg);
            tabControlBtn.setTextColor(foc ? 0xFF0A0D14 : (sel ? Color.WHITE : 0xB8FFFFFF));
        }
        if (tabNotifBtn != null) {
            tabNotifBtn.setText(n > 0 ? ("Notifikasi (" + n + ")") : "Notifikasi");
            boolean sel = activeTab == 1;
            boolean foc = tabNotifBtn.isFocused();
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(99));
            bg.setColor(foc ? 0xF5FFFFFF : (sel ? 0x3838BDF8 : 0x16FFFFFF));
            bg.setStroke(dp(1), foc ? 0xFFFFFFFF : (sel ? 0x807DD3FC : 0x26FFFFFF));
            tabNotifBtn.setBackground(bg);
            tabNotifBtn.setTextColor(foc ? 0xFF0A0D14 : (sel ? Color.WHITE : 0xB8FFFFFF));
        }
    }

    private void switchTab(int target, boolean animate) {
        int next = target == 1 ? 1 : 0;
        boolean changed = next != activeTab;
        activeTab = next;
        updateTabStyles();
        if (controlPage == null || notifPage == null) return;
        View inView = next == 0 ? controlPage : notifPage;
        View outView = next == 0 ? notifPage : controlPage;
        if (next == 1) {
            AppNotificationStore.markAllRead(ctx);
            refreshNotificationsUi();
        }

        inView.animate().cancel();
        outView.animate().cancel();
        if (!animate || !changed) {
            inView.setVisibility(View.VISIBLE);
            inView.setAlpha(1f);
            inView.setTranslationX(0f);
            outView.setVisibility(View.GONE);
            outView.setAlpha(0f);
            return;
        }
        float dir = next == 1 ? 1f : -1f;
        inView.setVisibility(View.VISIBLE);
        inView.setAlpha(0.15f);
        inView.setTranslationX(dir * dp(44));
        inView.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(220)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .start();
        outView.animate()
                .alpha(0f)
                .translationX(-dir * dp(44))
                .setDuration(180)
                .setInterpolator(new DecelerateInterpolator(1.5f))
                .withEndAction(() -> {
                    outView.setVisibility(View.GONE);
                    outView.setTranslationX(0f);
                })
                .start();
    }

    private void refreshNotificationsUi() {
        if (notifList == null || notifStatusLine == null || notifClearBtn == null) return;
        List<AppNotificationStore.Entry> items = AppNotificationStore.snapshot(ctx);
        boolean connected = GuardRevival.isConnected();
        updateTabStyles();
        notifList.removeAllViews();

        if (!connected) {
            notifStatusLine.setText("Izin Akses Notifikasi belum aktif");
            notifClearBtn.setText("Aktifkan Akses Notifikasi");
            notifClearBtn.setOnClickListener(v -> {
                close();
                try {
                    android.content.Intent i = new android.content.Intent(
                            android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Throwable ignored) {}
            });
        } else {
            notifStatusLine.setText(items.isEmpty()
                    ? "Belum ada notifikasi masuk"
                    : items.size() + " notifikasi · OK buka · Tahan/× hapus");
            notifClearBtn.setText(items.isEmpty() ? "Tutup" : "Hapus Semua Notifikasi");
            notifClearBtn.setOnClickListener(v -> {
                if (items.isEmpty()) close();
                else {
                    AppNotificationStore.clearAll(ctx);
                    refreshNotificationsUi();
                }
            });
        }

        if (items.isEmpty()) {
            TextView empty = label(connected
                    ? "Notifikasi aplikasi (WhatsApp, YouTube, sistem, dll.) akan terkumpul otomatis di sini."
                    : "Aktifkan layanan notifikasi CleanYourTV agar pesan masuk tampil di sini.",
                    11f, 400, 0x99FFFFFF);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(14), dp(26), dp(14), dp(26));
            GradientDrawable ebg = new GradientDrawable();
            ebg.setCornerRadius(dp(14));
            ebg.setColor(0x14FFFFFF);
            ebg.setStroke(dp(1), 0x22FFFFFF);
            empty.setBackground(ebg);
            notifList.addView(empty);
            return;
        }

        android.content.pm.PackageManager pm = ctx.getPackageManager();
        View[] rowCards = new View[items.size()];
        View[] rowXs = new View[items.size()];
        for (int i = 0; i < items.size(); i++) {
            final AppNotificationStore.Entry e = items.get(i);
            final int idx = i;

            // Non-focusable sibling wrapper so D-pad RIGHT smoothly moves focus from card -> circular X button!
            LinearLayout rowWrap = new LinearLayout(ctx);
            rowWrap.setOrientation(LinearLayout.HORIZONTAL);
            rowWrap.setGravity(Gravity.CENTER_VERTICAL);
            rowWrap.setFocusable(false);
            rowWrap.setClipChildren(false);
            rowWrap.setClipToPadding(false);

            LinearLayout card = new LinearLayout(ctx);
            card.setId(View.generateViewId());
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(10), dp(9), dp(10), dp(9));
            card.setFocusable(true);
            card.setClickable(true);
            GradientDrawable cIdle = new GradientDrawable();
            cIdle.setCornerRadius(dp(14));
            cIdle.setColor(0x1EFFFFFF);
            cIdle.setStroke(dp(1), 0x28FFFFFF);
            GradientDrawable cFocus = new GradientDrawable();
            cFocus.setCornerRadius(dp(14));
            cFocus.setColor(0xF2FFFFFF);
            card.setBackground(cIdle);

            ImageView icon = new ImageView(ctx);
            try {
                icon.setImageDrawable(pm.getApplicationIcon(e.pkg));
            } catch (Throwable ignored) {
                icon.setImageResource(R.drawable.ic_bell);
            }
            LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(dp(26), dp(26));
            icLp.rightMargin = dp(9);
            card.addView(icon, icLp);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout topMeta = new LinearLayout(ctx);
            topMeta.setOrientation(LinearLayout.HORIZONTAL);
            topMeta.setGravity(Gravity.CENTER_VERTICAL);
            TextView appTv = label(e.appLabel, 9.5f, 600, 0xFF7DD3FC);
            appTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Marquee.apply(appTv);
            topMeta.addView(appTv);
            TextView timeTv = label(AppNotificationStore.relativeTime(e.timestamp), 9f, 400, 0x99FFFFFF);
            timeTv.setPadding(dp(6), 0, 0, 0);
            topMeta.addView(timeTv);
            col.addView(topMeta);

            TextView titleTv = label(e.title.isEmpty() ? e.appLabel : e.title, 11.5f, 600, Color.WHITE);
            Marquee.apply(titleTv);
            col.addView(titleTv);

            if (!e.text.isEmpty()) {
                TextView bodyTv = label(e.text, 10f, 400, 0xC8FFFFFF);
                bodyTv.setMaxLines(3);
                bodyTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col.addView(bodyTv);
            }
            card.addView(col);

            TextView dismissBtn = label("×", 15f, 600, 0xD8FFFFFF);
            dismissBtn.setId(View.generateViewId());
            dismissBtn.setGravity(Gravity.CENTER);
            dismissBtn.setFocusable(true);
            dismissBtn.setClickable(true);
            GradientDrawable xIdle = new GradientDrawable();
            xIdle.setShape(GradientDrawable.OVAL);
            xIdle.setColor(0x28FFFFFF);
            xIdle.setStroke(dp(1), 0x38FFFFFF);
            GradientDrawable xFocus = new GradientDrawable();
            xFocus.setShape(GradientDrawable.OVAL);
            xFocus.setColor(0xFFEF4444);
            xFocus.setStroke(dp(1), 0xFFFFFFFF);
            dismissBtn.setBackground(xIdle);
            dismissBtn.setOnFocusChangeListener((v, f) -> {
                dismissBtn.setBackground(f ? xFocus : xIdle);
                dismissBtn.setTextColor(Color.WHITE);
                v.animate().scaleX(f ? 1.15f : 1f).scaleY(f ? 1.15f : 1f).setDuration(100).start();
            });
            dismissBtn.setOnClickListener(v -> {
                AppNotificationStore.dismiss(ctx, e);
                refreshNotificationsUi();
                if (notifList != null && notifList.getChildCount() > 0) {
                    int focusIdx = Math.min(idx, notifList.getChildCount() - 1);
                    View targetRow = notifList.getChildAt(focusIdx);
                    if (targetRow instanceof ViewGroup && ((ViewGroup) targetRow).getChildCount() > 0) {
                        ((ViewGroup) targetRow).getChildAt(0).requestFocus();
                        return;
                    }
                }
                if (tabNotifBtn != null) tabNotifBtn.requestFocus();
            });
            dismissBtn.setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) { card.requestFocus(); return true; }
                if (kc == KeyEvent.KEYCODE_BACK) { close(); return true; }
                return false;
            });

            final TextView bodyRef = col.getChildCount() > 2 ? (TextView) col.getChildAt(2) : null;
            card.setOnFocusChangeListener((v, f) -> {
                card.setBackground(f ? cFocus : cIdle);
                appTv.setTextColor(f ? 0xFF0369A1 : 0xFF7DD3FC);
                timeTv.setTextColor(f ? 0x990A0D14 : 0x99FFFFFF);
                titleTv.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
                if (bodyRef != null) bodyRef.setTextColor(f ? 0xCC1E293B : 0xC8FFFFFF);
                v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
            });
            card.setOnClickListener(v -> {
                close();
                AppNotificationStore.open(ctx, e);
            });
            card.setOnLongClickListener(v -> {
                AppNotificationStore.dismiss(ctx, e);
                refreshNotificationsUi();
                return true;
            });
            card.setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) { dismissBtn.requestFocus(); return true; }
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    switchTab(0, true);
                    if (tabControlBtn != null) tabControlBtn.requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_BACK) { close(); return true; }
                return false;
            });

            rowWrap.addView(card, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams xLp = new LinearLayout.LayoutParams(dp(28), dp(28));
            xLp.leftMargin = dp(7);
            rowWrap.addView(dismissBtn, xLp);

            LinearLayout.LayoutParams rwlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rwlp.bottomMargin = dp(7);
            notifList.addView(rowWrap, rwlp);
            rowCards[i] = card;
            rowXs[i] = dismissBtn;
        }
        int clearId = notifClearBtn.getId() != View.NO_ID ? notifClearBtn.getId() : View.generateViewId();
        notifClearBtn.setId(clearId);
        int tabId = tabNotifBtn != null ? tabNotifBtn.getId() : View.NO_ID;
        for (int i = 0; i < items.size(); i++) {
            rowCards[i].setNextFocusRightId(rowXs[i].getId());
            rowXs[i].setNextFocusLeftId(rowCards[i].getId());
            rowXs[i].setNextFocusRightId(rowXs[i].getId());
            rowCards[i].setNextFocusUpId(i > 0 ? rowCards[i - 1].getId() : tabId);
            rowXs[i].setNextFocusUpId(i > 0 ? rowXs[i - 1].getId() : tabId);
            rowCards[i].setNextFocusDownId(i + 1 < items.size() ? rowCards[i + 1].getId() : clearId);
            rowXs[i].setNextFocusDownId(i + 1 < items.size() ? rowXs[i + 1].getId() : clearId);
        }
        if (items.size() > 0) {
            notifClearBtn.setNextFocusUpId(rowCards[items.size() - 1].getId());
        }
    }

    private void buildView() {
        scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xA804060A);
        scrim.setElevation(dp(40));
        scrim.setTranslationZ(dp(40));
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setFocusableInTouchMode(false);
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
        drawer.setFocusable(false);

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.setPadding(dp(18), dp(6), dp(18), dp(5));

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

        // 1b. Two-tab switcher: Kontrol | Notifikasi (slide kiri/kanan)
        LinearLayout tabBar = new LinearLayout(ctx);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setClipChildren(false);
        tabBar.setClipToPadding(false);
        LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tblp.topMargin = dp(2);
        tblp.bottomMargin = dp(3);
        tabControlBtn = label("Kontrol", 10.5f, 600, Color.WHITE);
        tabControlBtn.setId(View.generateViewId());
        tabControlBtn.setGravity(Gravity.CENTER);
        tabControlBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        tabControlBtn.setFocusable(true);
        tabControlBtn.setClickable(true);
        tabNotifBtn = label("Notifikasi", 10.5f, 600, 0xB8FFFFFF);
        tabNotifBtn.setId(View.generateViewId());
        tabNotifBtn.setGravity(Gravity.CENTER);
        tabNotifBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        tabNotifBtn.setFocusable(true);
        tabNotifBtn.setClickable(true);
        LinearLayout.LayoutParams t1lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        t1lp.rightMargin = dp(3);
        LinearLayout.LayoutParams t2lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        t2lp.leftMargin = dp(3);
        tabBar.addView(tabControlBtn, t1lp);
        tabBar.addView(tabNotifBtn, t2lp);
        content.addView(tabBar, tblp);

        tabControlBtn.setOnFocusChangeListener((v, f) -> {
            if (f && activeTab != 0) switchTab(0, true);
            else updateTabStyles();
        });
        tabNotifBtn.setOnFocusChangeListener((v, f) -> {
            if (f && activeTab != 1) switchTab(1, true);
            else updateTabStyles();
        });
        tabControlBtn.setOnClickListener(v -> {
            switchTab(0, true);
            tabControlBtn.requestFocus();
        });
        tabNotifBtn.setOnClickListener(v -> {
            switchTab(1, true);
            tabNotifBtn.requestFocus();
        });
        tabControlBtn.setOnKeyListener((v, kc, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_DPAD_LEFT) { close(); return true; }
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) { switchTab(1, true); tabNotifBtn.requestFocus(); return true; }
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN && weatherLine != null) { weatherLine.requestFocus(); return true; }
            return kc == KeyEvent.KEYCODE_DPAD_UP;
        });
        tabNotifBtn.setOnKeyListener((v, kc, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (kc == KeyEvent.KEYCODE_BACK) { close(); return true; }
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) { switchTab(0, true); tabControlBtn.requestFocus(); return true; }
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN && notifList != null && notifList.getChildCount() > 0) {
                View first = notifList.getChildAt(0);
                if (first instanceof ViewGroup && ((ViewGroup) first).getChildCount() > 0 && ((ViewGroup) first).getChildAt(0).isFocusable()) {
                    ((ViewGroup) first).getChildAt(0).requestFocus();
                    return true;
                }
            }
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN && notifClearBtn != null) { notifClearBtn.requestFocus(); return true; }
            return kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_RIGHT;
        });

        tabBody = new FrameLayout(ctx);
        tabBody.setClipChildren(false);
        tabBody.setClipToPadding(false);
        content.addView(tabBody, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        controlPage = new LinearLayout(ctx);
        controlPage.setOrientation(LinearLayout.VERTICAL);
        controlPage.setClipChildren(false);
        controlPage.setClipToPadding(false);
        tabBody.addView(controlPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        notifPage = new LinearLayout(ctx);
        notifPage.setOrientation(LinearLayout.VERTICAL);
        notifPage.setClipChildren(false);
        notifPage.setClipToPadding(false);
        notifPage.setVisibility(View.GONE);

        notifStatusLine = label("Belum ada notifikasi masuk", 10f, 500, 0xB8FFFFFF);
        notifStatusLine.setPadding(dp(2), dp(2), dp(2), dp(6));
        Marquee.apply(notifStatusLine);
        notifPage.addView(notifStatusLine);

        FrameLayout notifWrap = new FrameLayout(ctx);
        ScrollView notifScroll = new ScrollView(ctx);
        notifScroll.setVerticalScrollBarEnabled(false);
        notifScroll.setClipToPadding(false);
        notifScroll.setClipChildren(false);
        notifList = new LinearLayout(ctx);
        notifList.setOrientation(LinearLayout.VERTICAL);
        notifList.setClipChildren(false);
        notifList.setClipToPadding(false);
        notifList.setPadding(dp(5), dp(5), dp(10), dp(6));
        notifScroll.addView(notifList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        notifWrap.addView(notifScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(notifWrap, notifScroll, 0, false);
        notifPage.addView(notifWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        notifClearBtn = label("Hapus Semua Notifikasi", 11.5f, 600, Color.WHITE);
        notifClearBtn.setGravity(Gravity.CENTER);
        notifClearBtn.setFocusable(true);
        notifClearBtn.setClickable(true);
        notifClearBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable ncIdle = new GradientDrawable();
        ncIdle.setCornerRadius(dp(99));
        ncIdle.setColor(0x2638BDF8);
        ncIdle.setStroke(dp(1), 0x557DD3FC);
        GradientDrawable ncFocus = new GradientDrawable();
        ncFocus.setCornerRadius(dp(99));
        ncFocus.setColor(0xF5FFFFFF);
        notifClearBtn.setBackground(ncIdle);
        notifClearBtn.setOnFocusChangeListener((v, f) -> {
            notifClearBtn.setBackground(f ? ncFocus : ncIdle);
            notifClearBtn.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
        });
        notifClearBtn.setOnKeyListener((v, kc, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) { switchTab(0, true); tabControlBtn.requestFocus(); return true; }
            if (kc == KeyEvent.KEYCODE_BACK) { close(); return true; }
            return false;
        });
        LinearLayout.LayoutParams nclp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nclp.topMargin = dp(6);
        notifPage.addView(notifClearBtn, nclp);

        tabBody.addView(notifPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        weatherLine = label("Pematangsiantar  ›  5 Hari", 11f, 500, 0xD9FFFFFF);
        Marquee.apply(weatherLine);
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
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && tabControlBtn != null) {
                tabControlBtn.requestFocus();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        controlPage.addView(weatherLine);

        // 2. Grid Row 1: Wi-Fi + Bluetooth
        View wifiTile = makeTile(R.drawable.ic_wifi, "Wi-Fi", "Jaringan", 0xFF38BDF8,
                true, () -> { close(); actions.openWifi(); }, () -> { close(); actions.openWifiLong(); });
        wifiSub = wifiTile.findViewWithTag("sub");
        View btTile = makeTile(R.drawable.ic_bluetooth, "Bluetooth", "Aksesoris & Remote", 0xFF60A5FA,
                false, () -> { close(); actions.openBluetooth(); }, null);
        controlPage.addView(makeRow(wifiTile, btTile));
        firstTile = wifiTile;

        // 3. Grid Row 2: Penyimpanan + Boost RAM (Hold: toggle weekly auto-clean)
        View storageTile = makeTile(R.drawable.ic_storage, "Penyimpanan", "Ruang TV", 0xFFA78BFA,
                true, () -> { close(); actions.openStorage(); }, () -> { actions.toggleWeeklyClean(); refreshDynamicInfo(); });
        storageSub = storageTile.findViewWithTag("sub");
        View boostTile = makeTile(R.drawable.ic_bolt, "Boost RAM", "1-Klik bersihkan", 0xFF34D399,
                false, () -> { actions.boostRam(); refreshDynamicInfo(); },
                () -> { actions.toggleWeeklyClean(); refreshDynamicInfo(); });
        ramSub = boostTile.findViewWithTag("sub");
        controlPage.addView(makeRow(storageTile, boostTile));

        // 4. Grid Row 3: Klasemen & Skor Bola + Remote Web & QR Wi-Fi
        View liveScoreTile = makeTile(R.drawable.ic_trophy, "Klasemen Bola", "Klasemen · Tahan: Tes Skor", 0xFFFBBF24,
                true, () -> { close(); actions.openSportsHub(); },
                () -> { close(); actions.testLiveScore(); });
        liveScoreSub = liveScoreTile.findViewWithTag("sub");
        View remoteTile = makeTile(R.drawable.ic_remote, "Remote & QR", "QR Remote Web", 0xFF38BDF8,
                false, () -> { close(); actions.showWebRemoteInfo(); }, null);
        remoteSub = remoteTile.findViewWithTag("sub");
        controlPage.addView(makeRow(liveScoreTile, remoteTile));

        // 5. Grid Row 4: Jadwal TV Harian (EPG) + Jadwal Sholat
        View tvGuideTile = makeTile(R.drawable.ic_bell, "Jadwal TV", "EPG Harian WIB", 0xFFFB923C,
                true, () -> { close(); actions.openTvGuide(); }, null);
        View prayerTile = makeTile(R.drawable.ic_moon, "Jadwal Sholat", "Tahan OK: Tes Popup", 0xFF4ADE80,
                false, () -> { close(); actions.openPrayerApp(); }, () -> { close(); actions.previewPrayerPopup(); });
        prayerSub = prayerTile.findViewWithTag("sub");
        controlPage.addView(makeRow(tvGuideTile, prayerTile));

        // 5b. Grid Row 5: Pengingat TV (moved from top bar) + Durasi Semua Popup
        View reminderTile = makeTile(R.drawable.ic_bell, "Pengingat TV", "Atur jadwal", 0xFFC084FC,
                true, () -> { close(); actions.openShowReminders(); }, null);
        reminderSub = reminderTile.findViewWithTag("sub");
        View popupDurTile = makeTile(R.drawable.ic_timer, "Durasi Popup", PopupDurations.summary(ctx), 0xFF38BDF8,
                false, () -> { close(); actions.openPopupDurations(); }, null);
        popupDurSub = popupDurTile.findViewWithTag("sub");
        controlPage.addView(makeRow(reminderTile, popupDurTile));

        // 5c. Compact 2-column row: Channel Beranda | Filter Popup Bola
        LinearLayout quickPair = new LinearLayout(ctx);
        quickPair.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout chRow = new LinearLayout(ctx);
        chRow.setOrientation(LinearLayout.HORIZONTAL);
        chRow.setGravity(Gravity.CENTER_VERTICAL);
        chRow.setPadding(dp(10), 0, dp(10), 0);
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
        LinearLayout.LayoutParams chilp = new LinearLayout.LayoutParams(dp(14), dp(14));
        chilp.rightMargin = dp(6);
        chRow.addView(chIcon, chilp);
        TextView chTitle = label("Channel", 11f, 600, Color.WHITE);
        chTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chRow.addView(chTitle);
        channelSourcesSub = label("Atur", 9.5f, 600, 0xCC7DD3FC);
        Marquee.apply(channelSourcesSub);
        chRow.addView(channelSourcesSub);
        chRow.setOnFocusChangeListener((v, f) -> {
            chRow.setBackground(f ? chFocus : chIdle);
            chTitle.setTextColor(f ? 0xFF0A0F1A : Color.WHITE);
            channelSourcesSub.setTextColor(f ? 0xFF0369A1 : 0xCC7DD3FC);
            chIcon.setColorFilter(f ? 0xFF0284C7 : 0xFF7DD3FC);
            v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
        });
        chRow.setOnClickListener(v -> { close(); actions.openChannelSources(); });
        LinearLayout.LayoutParams chLeftLp = new LinearLayout.LayoutParams(0, dp(29), 1f);
        chLeftLp.rightMargin = dp(4);
        quickPair.addView(chRow, chLeftLp);

        LinearLayout lfRow = new LinearLayout(ctx);
        lfRow.setOrientation(LinearLayout.HORIZONTAL);
        lfRow.setGravity(Gravity.CENTER_VERTICAL);
        lfRow.setPadding(dp(10), 0, dp(10), 0);
        lfRow.setFocusable(true);
        lfRow.setClickable(true);
        lfRow.setId(View.generateViewId());
        GradientDrawable lfIdle = new GradientDrawable();
        lfIdle.setCornerRadius(dp(12));
        lfIdle.setColor(0x1EFFFFFF);
        lfIdle.setStroke(dp(1), 0x36FFFFFF);
        GradientDrawable lfFocus = new GradientDrawable();
        lfFocus.setCornerRadius(dp(12));
        lfFocus.setColor(0xEBFFFFFF);
        lfRow.setBackground(lfIdle);
        ImageView lfIcon = new ImageView(ctx);
        lfIcon.setImageResource(R.drawable.ic_trophy);
        lfIcon.setColorFilter(0xFFFBBF24);
        LinearLayout.LayoutParams lfilp = new LinearLayout.LayoutParams(dp(14), dp(14));
        lfilp.rightMargin = dp(6);
        lfRow.addView(lfIcon, lfilp);
        TextView lfTitle = label("Popup Bola", 11f, 600, Color.WHITE);
        lfTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lfRow.addView(lfTitle);
        liveScoreFilterSub = label("Atur", 9.5f, 600, 0xCCFBBF24);
        Marquee.apply(liveScoreFilterSub);
        lfRow.addView(liveScoreFilterSub);
        lfRow.setOnFocusChangeListener((v, f) -> {
            lfRow.setBackground(f ? lfFocus : lfIdle);
            lfTitle.setTextColor(f ? 0xFF0A0F1A : Color.WHITE);
            liveScoreFilterSub.setTextColor(f ? 0xFFB45309 : 0xCCFBBF24);
            lfIcon.setColorFilter(f ? 0xFFD97706 : 0xFFFBBF24);
            v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
        });
        lfRow.setOnClickListener(v -> { close(); actions.openLiveScoreFilter(); });
        LinearLayout.LayoutParams lfRightLp = new LinearLayout.LayoutParams(0, dp(29), 1f);
        lfRightLp.leftMargin = dp(4);
        quickPair.addView(lfRow, lfRightLp);

        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(29));
        chLp.topMargin = dp(1);
        chLp.bottomMargin = dp(3);
        controlPage.addView(quickPair, chLp);

        // 5d. Compact full-width toggle: Home Liquid Glass Light / Dark Mode
        LinearLayout glassRow = new LinearLayout(ctx);
        glassRow.setOrientation(LinearLayout.HORIZONTAL);
        glassRow.setGravity(Gravity.CENTER_VERTICAL);
        glassRow.setPadding(dp(10), 0, dp(10), 0);
        glassRow.setFocusable(true);
        glassRow.setClickable(true);
        glassRow.setId(View.generateViewId());
        GradientDrawable glIdle = new GradientDrawable();
        glIdle.setCornerRadius(dp(12));
        glIdle.setColor(0x1EFFFFFF);
        glIdle.setStroke(dp(1), 0x36FFFFFF);
        GradientDrawable glFocus = new GradientDrawable();
        glFocus.setCornerRadius(dp(12));
        glFocus.setColor(0xEBFFFFFF);
        glassRow.setBackground(glIdle);

        glassModeIcon = new ImageView(ctx);
        glassModeIcon.setImageResource(R.drawable.ic_moon);
        glassModeIcon.setColorFilter(GlassTheme.isDark(ctx) ? 0xFF818CF8 : 0xFF7DD3FC);
        LinearLayout.LayoutParams glilp = new LinearLayout.LayoutParams(dp(14), dp(14));
        glilp.rightMargin = dp(7);
        glassRow.addView(glassModeIcon, glilp);

        TextView glassTitle = label("Mode Liquid Glass", 11f, 600, Color.WHITE);
        glassTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        glassRow.addView(glassTitle);

        boolean initDark = GlassTheme.isDark(ctx);
        glassModeSub = label(initDark ? "Dark Glass  ●" : "Light Glass  ○", 9.5f, 600,
                initDark ? 0xFFA5B4FC : 0xCC7DD3FC);
        glassRow.addView(glassModeSub);

        glassRow.setOnFocusChangeListener((v, f) -> {
            boolean d = GlassTheme.isDark(ctx);
            glassRow.setBackground(f ? glFocus : glIdle);
            glassTitle.setTextColor(f ? 0xFF0A0F1A : Color.WHITE);
            glassModeSub.setTextColor(f ? (d ? 0xFF4338CA : 0xFF0369A1) : (d ? 0xFFA5B4FC : 0xCC7DD3FC));
            glassModeIcon.setColorFilter(f ? (d ? 0xFF4F46E5 : 0xFF0284C7) : (d ? 0xFF818CF8 : 0xFF7DD3FC));
            v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
        });
        glassRow.setOnClickListener(v -> {
            actions.toggleGlassMode();
            refreshGlassTheme();
        });

        LinearLayout.LayoutParams glLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28));
        glLp.topMargin = dp(2);
        glLp.bottomMargin = dp(3);
        controlPage.addView(glassRow, glLp);

        View spacer = new View(ctx);
        controlPage.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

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
        controlPage.addView(makeRow4(sleepPill, dreamPill, tvSettings, launcherMenu));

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
        weatherLine.setNextFocusUpId(tabControlBtn.getId());
        weatherLine.setNextFocusLeftId(weatherLine.getId());
        weatherLine.setNextFocusRightId(weatherLine.getId());

        for (int r = 0; r < grid.length; r++) {
            for (int c = 0; c < 2; c++) {
                View cell = grid[r][c];
                cell.setNextFocusUpId(r > 0 ? grid[r - 1][c].getId() : weatherLine.getId());
                if (r + 1 < grid.length) {
                    cell.setNextFocusDownId(grid[r + 1][c].getId());
                } else {
                    cell.setNextFocusDownId(c == 0 ? chRow.getId() : lfRow.getId());
                }
                cell.setNextFocusLeftId(c == 1 ? grid[r][0].getId() : cell.getId());
                cell.setNextFocusRightId(c == 0 ? grid[r][1].getId() : cell.getId());
            }
        }

        chRow.setNextFocusUpId(reminderTile.getId());
        chRow.setNextFocusDownId(glassRow.getId());
        chRow.setNextFocusLeftId(chRow.getId());
        chRow.setNextFocusRightId(lfRow.getId());

        lfRow.setNextFocusUpId(popupDurTile.getId());
        lfRow.setNextFocusDownId(glassRow.getId());
        lfRow.setNextFocusLeftId(chRow.getId());
        lfRow.setNextFocusRightId(lfRow.getId());

        glassRow.setNextFocusUpId(chRow.getId());
        glassRow.setNextFocusDownId(sleepPill.getId());
        glassRow.setNextFocusLeftId(glassRow.getId());
        glassRow.setNextFocusRightId(glassRow.getId());

        sleepPill.setNextFocusUpId(glassRow.getId());
        sleepPill.setNextFocusDownId(sleepPill.getId());
        sleepPill.setNextFocusLeftId(sleepPill.getId());
        sleepPill.setNextFocusRightId(dreamPill.getId());

        dreamPill.setNextFocusUpId(glassRow.getId());
        dreamPill.setNextFocusDownId(dreamPill.getId());
        dreamPill.setNextFocusLeftId(sleepPill.getId());
        dreamPill.setNextFocusRightId(tvSettings.getId());

        tvSettings.setNextFocusUpId(glassRow.getId());
        tvSettings.setNextFocusDownId(tvSettings.getId());
        tvSettings.setNextFocusLeftId(dreamPill.getId());
        tvSettings.setNextFocusRightId(launcherMenu.getId());

        launcherMenu.setNextFocusUpId(glassRow.getId());
        launcherMenu.setNextFocusDownId(launcherMenu.getId());
        launcherMenu.setNextFocusLeftId(tvSettings.getId());
        launcherMenu.setNextFocusRightId(launcherMenu.getId());

        TextView hint = label("Tahan OK: Cuaca (BMKG) · Wi-Fi (Speed) · Boost (Auto) · Layar (Ambient)", 8.3f, 400, 0x85FFFFFF);
        Marquee.apply(hint);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(2), 0, 0);
        controlPage.addView(hint);

        Marquee.applyTree(content);
        updateTabStyles();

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
        rlp.bottomMargin = dp(2.5f);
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
        tile.setPadding(dp(10), dp(3f), dp(10), dp(3f));
        tile.setFocusable(true);
        tile.setClickable(true);

        FrameLayout iconWrap = new FrameLayout(ctx);
        int ibox = dp(18);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ibox, ibox);
        ilp.bottomMargin = dp(1.5f);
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

        TextView tvTitle = label(title, 12f, 600, Color.WHITE);
        Marquee.apply(tvTitle);
        tile.addView(tvTitle);

        TextView tvSub = label(subtitle, 9.8f, 400, 0xA8FFFFFF);
        Marquee.apply(tvSub);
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
            if (!isLeftCol && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                switchTab(1, true);
                if (tabNotifBtn != null) tabNotifBtn.requestFocus();
                return true;
            }
            return false;
        });
        return tile;
    }

    private View makePill(int iconRes, String title, boolean isLeftEdge, boolean isRightEdge, Runnable onClick) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(6), dp(5.5f), dp(6), dp(5.5f));
        pill.setFocusable(true);
        pill.setClickable(true);

        ImageView iv = new ImageView(ctx);
        iv.setImageResource(iconRes);
        iv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(14), dp(14));
        ilp.rightMargin = dp(5);
        pill.addView(iv, ilp);

        TextView tv = label(title, 11f, 600, Color.WHITE);
        Marquee.apply(tv);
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

        void refreshTheme() {
            rebuildShaders(getWidth(), getHeight());
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            rebuildShaders(w, h);
        }

        private void rebuildShaders(int w, int h) {
            if (w <= 0 || h <= 0) return;
            rect.set(0, 0, w, h);
            float half = strokeW * 0.5f;
            rimRect.set(half, half, w - half, h - half);
            boolean dark = GlassTheme.isDark(getContext());
            if (dark) {
                fill.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0xF2090D16, 0xF7060910, 0xFB04060B},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                sheen.setShader(new LinearGradient(0, 0, 0, h * 0.34f,
                        new int[]{0x16FFFFFF, 0x05FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                glow.setShader(new RadialGradient(w * 0.2f, h * 0.12f, w * 0.9f,
                        new int[]{0x166366F1, 0x0838BDF8, 0x00000000},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0x42FFFFFF, 0x1EFFFFFF, 0x14FFFFFF, 0x2AFFFFFF},
                        new float[]{0f, 0.25f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            } else {
                fill.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0xD91E2A3D, 0xDF152030, 0xE6101928},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                sheen.setShader(new LinearGradient(0, 0, 0, h * 0.34f,
                        new int[]{0x2EFFFFFF, 0x0EFFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                glow.setShader(new RadialGradient(w * 0.2f, h * 0.12f, w * 0.9f,
                        new int[]{0x2638BDF8, 0x104ADE80, 0x00000000},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0x76FFFFFF, 0x38FFFFFF, 0x24FFFFFF, 0x4AFFFFFF},
                        new float[]{0f, 0.25f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            }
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
