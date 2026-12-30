package com.gathin.tvhome;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.view.animation.DecelerateInterpolator;
import android.app.ActivityManager;
import android.app.Dialog;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Apple TV / tvOS-style translucent liquid-glass Recent Apps Switcher.
 * Uses UsageStatsManager (already granted via GET_USAGE_STATS) with fallback to LastOpened
 * so recently opened apps appear in exact recency order with 1-click launch, background close,
 * and "Tutup Semua Background" RAM boost.
 */
public class RecentAppsActivity extends Activity {
    private static final int MAX_RECENT = 14;
    private static final String PREFS_NAME = "recent_apps_prefs";
    private static final String KEY_CLEARED_ALL = "cleared_all_ms";
    private static final String KEY_CLEARED_PREFIX = "cleared_";
    private static final Set<String> EXCLUDED_PKGS = new HashSet<>(Arrays.asList(
            "com.gathin.tvhome",
            "com.android.systemui",
            "com.google.android.katniss",
            "com.google.android.inputmethod.latin",
            "com.android.inputmethod.latin",
            "com.google.android.gms",
            "com.android.vending.overlay",
            "com.google.android.tvlauncher",
            "com.google.android.leanbacklauncher",
            "com.android.tv.settings"
    ));

    private static final class RecentItem {
        final String pkg;
        final String label;
        final long lastUsedMs;
        final Drawable banner;
        final Drawable icon;

        RecentItem(String pkg, String label, long lastUsedMs, Drawable banner, Drawable icon) {
            this.pkg = pkg;
            this.label = label;
            this.lastUsedMs = lastUsedMs;
            this.banner = banner;
            this.icon = icon;
        }
    }

    private float density;
    private HorizontalScrollView deckScroll;
    private LinearLayout deckRow;
    private TextView countBadge;
    private TextView hintLabel;
    private TextView btnCloseAll;
    private TextView btnBack;
    private View lastTopBtn;
    private int lastCardIdx = 0;
    private final List<RecentItem> items = new ArrayList<>();
    private final List<View> cardViews = new ArrayList<>();
    private final List<View> closeBtnViews = new ArrayList<>();
    private boolean resumedOnce;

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
        overridePendingTransition(0, 0);
        density = getResources().getDisplayMetrics().density;
        buildUi();
        reloadRecentApps();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
        if (resumedOnce) {
            reloadRecentApps();
        }
        resumedOnce = true;
    }

    @Override
    protected void onPause() {
        TvWebRemoteServer.clearActiveActivity(this);
        super.onPause();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            View cur = getCurrentFocus();
            if ((cur == null || !isInteractiveChild(cur)) && !cardViews.isEmpty()) {
                cardViews.get(0).requestFocus();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private boolean isInteractiveChild(View v) {
        return v == btnCloseAll || v == btnBack || cardViews.contains(v) || closeBtnViews.contains(v);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(GlassTheme.hubRootDrawable(this,
                new int[]{0xF2080E1A, 0xF5050911, 0xF20D1020},
                new int[]{0xE6264468, 0xEB1E3654, 0xE62E3C60}
        ));
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setFocusable(false);
        root.setOnClickListener(v -> finish());

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        container.setPadding(dp(44), dp(30), dp(44), dp(28));
        container.setClipChildren(false);
        container.setClipToPadding(false);
        container.setFocusable(false);
        container.setClickable(true);
        container.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        // 1. Header bar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);
        top.setClipToPadding(false);
        top.setPadding(dp(6), dp(6), dp(6), dp(14));

        FrameLayout iconBadge = new FrameLayout(this);
        int isz = dp(38);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = dp(12);
        iconBadge.setLayoutParams(ilp);
        GradientDrawable ibg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0x4438BDF8, 0x446366F1}
        );
        ibg.setCornerRadius(dp(12));
        ibg.setStroke(dp(1), 0x607DD3FC);
        iconBadge.setBackground(ibg);
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.ic_recent_apps);
        iv.setColorFilter(Color.WHITE);
        iconBadge.addView(iv, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        top.addView(iconBadge);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(tv(L("Aplikasi Terakhir", "Recent Apps"), 22f, 700, Color.WHITE));

        countBadge = tv("0 APP", 10f, 700, 0xFF082F49);
        countBadge.setPadding(dp(9), dp(3), dp(9), dp(3));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(0xFF7DD3FC);
        cbg.setCornerRadius(dp(99));
        countBadge.setBackground(cbg);
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.leftMargin = dp(10);
        titleRow.addView(countBadge, cblp);
        titleCol.addView(titleRow);

        titleCol.addView(tv(L("OK: Buka  ·  Bawah (✕): Langsung Tutup  ·  Tahan OK: Info & Hentikan Paksa",
                "OK: Open  ·  Down (✕): Close App  ·  Hold OK: Info & Force Stop"), 11.5f, 400, 0xB8FFFFFF));
        top.addView(titleCol);

        btnCloseAll = makePill(L("Tutup Semua Background", "Close Background Apps"), R.drawable.ic_bolt, 0xFF34D399, this::closeAllBackground);
        btnCloseAll.setId(View.generateViewId());
        LinearLayout.LayoutParams calp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        calp.rightMargin = dp(9);
        top.addView(btnCloseAll, calp);

        btnBack = makePill(L("← Kembali", "← Back"), 0, 0xFFFFFFFF, this::finish);
        btnBack.setId(View.generateViewId());
        top.addView(btnBack);
        container.addView(top);

        // Deterministic top-bar focus memory & edge clamping so UP/DOWN returns to the exact last card
        View.OnKeyListener topNav = (v, kc, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (kc == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (v == btnBack && btnCloseAll != null) btnCloseAll.requestFocus();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (v == btnCloseAll && btnBack != null) btnBack.requestFocus();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                lastTopBtn = v;
                if (!cardViews.isEmpty()) {
                    int idx = Math.max(0, Math.min(lastCardIdx, cardViews.size() - 1));
                    cardViews.get(idx).requestFocus();
                }
                return true;
            }
            return false;
        };
        btnCloseAll.setOnKeyListener(topNav);
        btnBack.setOnKeyListener(topNav);

        // 2. Horizontal App Switcher Card Deck (strictly clipped inside margins with smooth fade)
        deckScroll = new HorizontalScrollView(this);
        deckScroll.setHorizontalScrollBarEnabled(false);
        deckScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        deckScroll.setClipChildren(true);
        deckScroll.setClipToPadding(true);
        deckScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        deckScroll.setClipToOutline(true);
        deckScroll.setHorizontalFadingEdgeEnabled(false);
        LinearLayout.LayoutParams dslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dslp.topMargin = dp(18);
        dslp.bottomMargin = dp(16);
        deckScroll.setLayoutParams(dslp);

        deckRow = new LinearLayout(this);
        deckRow.setOrientation(LinearLayout.HORIZONTAL);
        deckRow.setGravity(Gravity.CENTER_VERTICAL);
        deckRow.setClipChildren(false);
        deckRow.setClipToPadding(false);
        deckRow.setPadding(dp(26), dp(26), dp(26), dp(30));
        deckScroll.addView(deckRow);
        container.addView(deckScroll);

        // 3. Bottom RAM summary hint
        hintLabel = tv("", 12f, 500, 0xB8FFFFFF);
        hintLabel.setGravity(Gravity.CENTER);
        hintLabel.setPadding(0, dp(4), 0, 0);
        container.addView(hintLabel);

        root.addView(container, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        GlassTheme.enhanceLightReadability(root);
    }

    private void reloadRecentApps() {
        items.clear();
        cardViews.clear();
        closeBtnViews.clear();
        deckRow.removeAllViews();

        items.addAll(loadRecentItems());
        countBadge.setText(items.size() + " APP");
        hintLabel.setText(L("Memori tersedia saat ini: ", "Available RAM: ") + TvBooster.availMb(this)
                + L(" MB  ·  Urutan berdasarkan terakhir dibuka", " MB  ·  Sorted by most recently used"));

        if (items.isEmpty()) {
            showEmptyState("Belum ada riwayat aplikasi aktif.\nBuka aplikasi dari Beranda atau tekan Kembali.");
            btnBack.post(btnBack::requestFocus);
            return;
        }

        for (int i = 0; i < items.size(); i++) {
            final int idx = i;
            final RecentItem it = items.get(i);
            View column = makeAppColumn(it, idx);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(268), ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i + 1 < items.size()) lp.rightMargin = dp(18);
            deckRow.addView(column, lp);
        }

        rewireFocus();
        cardViews.get(0).post(() -> cardViews.get(0).requestFocus());
    }

    private void rewireFocus() {
        if (cardViews.isEmpty()) {
            btnCloseAll.setNextFocusDownId(View.NO_ID);
            btnBack.setNextFocusDownId(View.NO_ID);
            return;
        }
        btnCloseAll.setNextFocusDownId(cardViews.get(0).getId());
        btnBack.setNextFocusDownId(cardViews.get(cardViews.size() > 1 ? 1 : 0).getId());
        for (int i = 0; i < cardViews.size(); i++) {
            View card = cardViews.get(i);
            View xBtn = closeBtnViews.get(i);
            card.setNextFocusDownId(xBtn.getId());
            card.setNextFocusUpId(btnCloseAll.getId());
            card.setNextFocusLeftId(i > 0 ? cardViews.get(i - 1).getId() : card.getId());
            card.setNextFocusRightId(i + 1 < cardViews.size() ? cardViews.get(i + 1).getId() : card.getId());

            xBtn.setNextFocusUpId(card.getId());
            xBtn.setNextFocusLeftId(i > 0 ? closeBtnViews.get(i - 1).getId() : xBtn.getId());
            xBtn.setNextFocusRightId(i + 1 < closeBtnViews.size() ? closeBtnViews.get(i + 1).getId() : xBtn.getId());
            xBtn.setNextFocusDownId(xBtn.getId());
        }
    }

    private View makeAppColumn(RecentItem it, int idx) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setId(View.generateViewId());
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setFocusable(true);
        wrap.setClickable(true);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);

        // Glass poster container (16:9 tvOS preview card)
        FrameLayout tile = new FrameLayout(this);
        int h = dp(152);
        tile.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        tile.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(18));
            }
        });
        tile.setClipToOutline(true);

        GradientDrawable tileBg = GlassTheme.hubRootDrawable(this,
                new int[]{0xFF1A2438, 0xFF0E1422},
                new int[]{0xCC3C597E, 0xCC2C4464}
        );
        tileBg.setCornerRadius(dp(18));
        tileBg.setStroke(dp(1.2f), 0x45FFFFFF);
        tile.setBackground(tileBg);

        if (it.banner != null) {
            ImageView bv = new ImageView(this);
            bv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            bv.setImageDrawable(it.banner);
            tile.addView(bv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (it.icon != null) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageDrawable(it.icon);
            tile.addView(iv, new FrameLayout.LayoutParams(dp(74), dp(74), Gravity.CENTER));
        }

        // Small translucent recency badge at top-left
        String timeBadge = formatRecency(it.lastUsedMs, idx == 0);
        TextView badge = tv(timeBadge, 9.5f, 700, idx == 0 ? 0xFF052E16 : Color.WHITE);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable bbg = new GradientDrawable();
        bbg.setCornerRadius(dp(99));
        bbg.setColor(idx == 0 ? 0xE64ADE80 : 0xB8080D16);
        badge.setBackground(bbg);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        blp.leftMargin = dp(10);
        blp.topMargin = dp(10);
        tile.addView(badge, blp);

        // Focus ring overlay
        View ring = new View(this);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setCornerRadius(dp(18));
        rbg.setColor(Color.TRANSPARENT);
        rbg.setStroke(dp(3), Color.WHITE);
        ring.setBackground(rbg);
        ring.setAlpha(0f);
        tile.addView(ring, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wrap.addView(tile);

        // App name below card
        TextView name = tv(it.label, 14f, 600, 0xCCFFFFFF);
        name.setSingleLine(true);
        Marquee.apply(name);
        name.setGravity(Gravity.CENTER);
        name.setPadding(dp(6), dp(10), dp(6), dp(2));
        wrap.addView(name);

        // Direct circular X close button right below app name (1-click close, no hold required!)
        TextView closeBtn = tv("✕", 14f, 700, 0xE6FFFFFF);
        closeBtn.setId(View.generateViewId());
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setFocusable(true);
        closeBtn.setClickable(true);
        closeBtn.setContentDescription("Tutup " + it.label);
        GradientDrawable xIdle = new GradientDrawable();
        xIdle.setShape(GradientDrawable.OVAL);
        xIdle.setColor(0x36FFFFFF);
        xIdle.setStroke(dp(1), 0x62FFFFFF);
        GradientDrawable xFocus = new GradientDrawable();
        xFocus.setShape(GradientDrawable.OVAL);
        xFocus.setColor(0xFFEF4444);
        xFocus.setStroke(dp(2), 0xFFFFFFFF);
        closeBtn.setBackground(xIdle);
        LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(dp(36), dp(36));
        xlp.topMargin = dp(8);
        closeBtn.setLayoutParams(xlp);

        wrap.setOnFocusChangeListener((v, f) -> {
            v.animate().cancel();
            float s = f ? 1.07f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(135L).setInterpolator(new DecelerateInterpolator(1.6f)).start();
            ring.animate().cancel();
            ring.animate().alpha(f ? 1f : 0f).setDuration(120L).start();
            name.setTextColor(f ? Color.WHITE : 0xCCFFFFFF);
            v.setTranslationZ(f ? dp(10) : 0f);
            if (f && deckScroll != null) {
                deckScroll.post(() -> {
                    int tx = Math.max(0, col.getLeft() - (deckScroll.getWidth() - col.getWidth()) / 2);
                    Object prevAnim = deckScroll.getTag();
                    if (prevAnim instanceof ObjectAnimator) ((ObjectAnimator) prevAnim).cancel();
                    ObjectAnimator oa = ObjectAnimator.ofInt(deckScroll, "scrollX", deckScroll.getScrollX(), tx);
                    oa.setDuration(165L);
                    oa.setInterpolator(new DecelerateInterpolator(1.6f));
                    deckScroll.setTag(oa);
                    oa.start();
                });
            }
        });
        wrap.setOnClickListener(v -> launchApp(it));
        wrap.setOnLongClickListener(v -> {
            showManageDialog(it);
            return true;
        });
        wrap.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            int myIdx = cardViews.indexOf(v);
            if (myIdx >= 0) lastCardIdx = myIdx;
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                showManageDialog(it);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                View targetTop = (lastTopBtn != null && lastTopBtn.isAttachedToWindow()) ? lastTopBtn : btnBack;
                if (targetTop != null) targetTop.requestFocus();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && myIdx == 0) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && myIdx == cardViews.size() - 1) return true;
            return false;
        });

        closeBtn.setOnFocusChangeListener((v, f) -> {
            closeBtn.setBackground(f ? xFocus : xIdle);
            closeBtn.setTextColor(f ? Color.WHITE : 0xE6FFFFFF);
            v.animate().cancel();
            v.animate().scaleX(f ? 1.14f : 1f).scaleY(f ? 1.14f : 1f).setDuration(120L).setInterpolator(new DecelerateInterpolator(1.6f)).start();
            name.setTextColor(f ? 0xFFFCA5A5 : (wrap.isFocused() ? Color.WHITE : 0xCCFFFFFF));
            if (f && deckScroll != null) {
                deckScroll.post(() -> {
                    int tx = Math.max(0, col.getLeft() - (deckScroll.getWidth() - col.getWidth()) / 2);
                    Object prevAnim = deckScroll.getTag();
                    if (prevAnim instanceof ObjectAnimator) ((ObjectAnimator) prevAnim).cancel();
                    ObjectAnimator oa = ObjectAnimator.ofInt(deckScroll, "scrollX", deckScroll.getScrollX(), tx);
                    oa.setDuration(165L);
                    oa.setInterpolator(new DecelerateInterpolator(1.6f));
                    deckScroll.setTag(oa);
                    oa.start();
                });
            }
        });
        closeBtn.setOnClickListener(v -> dismissSingleApp(it));

        col.addView(wrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(closeBtn);

        cardViews.add(wrap);
        closeBtnViews.add(closeBtn);
        return col;
    }

    private void showManageDialog(RecentItem it) {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(GlassTheme.modalBackdropColor(this)));
            dlg.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(dp(24), dp(20), dp(24), dp(18));
        box.setClickable(true);
        box.setBackground(GlassTheme.modalPanelDrawable(this, dp(20)));

        box.addView(tv("KELOLA APLIKASI", 10f, 600, 0xFF7DD3FC));
        TextView hdr = tv(it.label, 18f, 700, Color.WHITE);
        hdr.setPadding(0, dp(3), 0, dp(14));
        box.addView(hdr);

        View bOpen = makeDialogBtn("Buka " + it.label, Color.WHITE, () -> {
            dlg.dismiss();
            launchApp(it);
        });
        View bKill = makeDialogBtn("Tutup Paksa / Background (Root)", 0xFFFCA5A5, () -> {
            dlg.dismiss();
            dismissSingleApp(it);
        });
        View bInfo = makeDialogBtn("Info Aplikasi / Hentikan Paksa", 0xFF7DD3FC, () -> {
            dlg.dismiss();
            try {
                Intent info = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + it.pkg));
                info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(info);
            } catch (Throwable ignored) {}
        });
        View bClose = makeDialogBtn("Batal", 0xCCFFFFFF, dlg::dismiss);

        box.addView(bOpen);
        box.addView(bKill);
        box.addView(bInfo);
        box.addView(bClose);

        outer.addView(box, new FrameLayout.LayoutParams(dp(440), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        GlassTheme.enhanceLightReadability(outer);
        dlg.setContentView(outer);
        dlg.show();
        bOpen.post(bOpen::requestFocus);
    }

    private void showEmptyState(String msg) {
        deckRow.removeAllViews();
        TextView empty = tv(msg, 14.5f, 500, 0xD8FFFFFF);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(48), dp(52), dp(48), dp(52));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                Math.max(dp(560), getResources().getDisplayMetrics().widthPixels - dp(124)),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        empty.setLayoutParams(elp);
        deckRow.addView(empty);
        btnCloseAll.setNextFocusDownId(View.NO_ID);
        btnBack.setNextFocusDownId(View.NO_ID);
    }

    private void dismissSingleApp(RecentItem it) {
        int idx = items.indexOf(it);
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) am.killBackgroundProcesses(it.pkg);
        } catch (Throwable ignored) {}

        // On rooted STB (Magisk/su), also execute true `am force-stop` asynchronously so services stop completely.
        final String targetPkg = it.pkg;
        final String targetLabel = it.label;
        new Thread(() -> {
            int rootRes = TvBooster.forceStopRoot(Collections.singletonList(targetPkg));
            if (rootRes > 0) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        long avail = TvBooster.availMb(RecentAppsActivity.this);
                        hintLabel.setText(targetLabel + " ditutup paksa (Root) · Sisa RAM " + avail + " MB");
                    }
                });
            }
        }, "tvhome-root-kill").start();

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putLong(KEY_CLEARED_PREFIX + it.pkg, System.currentTimeMillis()).apply();

        if (idx < 0 || idx >= cardViews.size()) {
            reloadRecentApps();
            return;
        }
        final View card = cardViews.get(idx);
        final View xBtn = closeBtnViews.get(idx);
        final View col = (View) card.getParent();
        card.setFocusable(false);
        xBtn.setFocusable(false);
        col.animate()
                .alpha(0f)
                .scaleX(0.72f)
                .scaleY(0.72f)
                .translationY(-dp(42))
                .setDuration(210)
                .withEndAction(() -> {
                    int curIdx = items.indexOf(it);
                    if (curIdx >= 0 && curIdx < cardViews.size()) {
                        View cView = cardViews.remove(curIdx);
                        closeBtnViews.remove(curIdx);
                        items.remove(curIdx);
                        View parentCol = (View) cView.getParent();
                        if (parentCol != null) deckRow.removeView(parentCol);
                    }
                    countBadge.setText(items.size() + " APP");
                    long avail = TvBooster.availMb(this);
                    String msg = it.label + " ditutup & dihapus dari daftar · Sisa RAM " + avail + " MB";
                    hintLabel.setText(msg);
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                    if (items.isEmpty()) {
                        showEmptyState("Semua aplikasi latar belakang sudah dibersihkan.\nBuka aplikasi dari Beranda untuk menampilkan kembali.");
                        btnBack.requestFocus();
                    } else {
                        rewireFocus();
                        int nextFocus = Math.min(Math.max(0, idx), cardViews.size() - 1);
                        View target = cardViews.get(nextFocus);
                        target.post(target::requestFocus);
                    }
                })
                .start();
    }

    private void closeAllBackground() {
        int beforeCount = items.size();
        final List<String> pkgsToForceStop = new ArrayList<>();
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            for (RecentItem it : items) {
                pkgsToForceStop.add(it.pkg);
                if (am != null) {
                    try { am.killBackgroundProcesses(it.pkg); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}

        // Execute batched root force-stop asynchronously so UI animation stays smooth and all processes truly stop.
        if (!pkgsToForceStop.isEmpty()) {
            new Thread(() -> {
                int rootStopped = TvBooster.forceStopRoot(pkgsToForceStop);
                if (rootStopped > 0) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            long avail = TvBooster.availMb(RecentAppsActivity.this);
                            String msg = rootStopped + " aplikasi ditutup paksa (Root) · Memori tersedia: " + avail + " MB";
                            hintLabel.setText(msg);
                        }
                    });
                }
            }, "tvhome-root-kill-all").start();
        }

        TvBooster.Result res = TvBooster.boost(this);
        long now = System.currentTimeMillis();
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        SharedPreferences.Editor ed = prefs.edit().clear();
        ed.putLong(KEY_CLEARED_ALL, now);
        ed.apply();

        if (cardViews.isEmpty()) {
            Toast.makeText(this, res.summary(), Toast.LENGTH_SHORT).show();
            hintLabel.setText(res.summary() + "  ·  Memori tersedia: " + TvBooster.availMb(this) + " MB");
            return;
        }

        final List<View> snap = new ArrayList<>();
        for (View cView : cardViews) {
            cView.setFocusable(false);
            View parentCol = (View) cView.getParent();
            if (parentCol != null) snap.add(parentCol);
        }
        for (View xb : closeBtnViews) xb.setFocusable(false);
        items.clear();
        cardViews.clear();
        closeBtnViews.clear();
        for (int i = 0; i < snap.size(); i++) {
            final View v = snap.get(i);
            final boolean isLast = (i == snap.size() - 1);
            v.setFocusable(false);
            v.animate()
                    .alpha(0f)
                    .scaleX(0.76f)
                    .scaleY(0.76f)
                    .translationY(-dp(48))
                    .setStartDelay(i * 28L)
                    .setDuration(220)
                    .withEndAction(() -> {
                        if (isLast) {
                            countBadge.setText("0 APP");
                            showEmptyState("Semua aplikasi latar belakang sudah dibersihkan.\nBuka aplikasi dari Beranda untuk menampilkan kembali.");
                            String summary = beforeCount + " aplikasi ditutup · " + res.summary();
                            hintLabel.setText(summary + "  ·  Memori tersedia: " + TvBooster.availMb(this) + " MB");
                            Toast.makeText(this, summary, Toast.LENGTH_SHORT).show();
                            btnBack.post(btnBack::requestFocus);
                        }
                    })
                    .start();
        }
    }

    private void launchApp(RecentItem it) {
        try {
            PackageManager pm = getPackageManager();
            Intent i = pm.getLeanbackLaunchIntentForPackage(it.pkg);
            if (i == null) i = pm.getLaunchIntentForPackage(it.pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                LastOpened.record(this, it.pkg);
                startActivity(i);
                finish();
                return;
            }
        } catch (Throwable ignored) {}
        Toast.makeText(this, "Tidak bisa membuka " + it.label, Toast.LENGTH_SHORT).show();
    }

    private List<RecentItem> loadRecentItems() {
        PackageManager pm = getPackageManager();
        Map<String, Long> usedMap = new LinkedHashMap<>();
        long now = System.currentTimeMillis();

        // 1. Real system UsageStats (works even for apps opened via remote hardware buttons!)
        try {
            UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm != null) {
                List<UsageStats> stats = usm.queryUsageStats(
                        UsageStatsManager.INTERVAL_DAILY, now - 48L * 3600_000L, now);
                if (stats != null) {
                    for (UsageStats s : stats) {
                        if (s == null || s.getPackageName() == null) continue;
                        String pkg = s.getPackageName();
                        long last = s.getLastTimeUsed();
                        if (last <= 0 || EXCLUDED_PKGS.contains(pkg)) continue;
                        Long prev = usedMap.get(pkg);
                        if (prev == null || last > prev) usedMap.put(pkg, last);
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 2. Fallback / supplement with launcher's own LastOpened history
        for (Intent q : new Intent[]{
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        }) {
            try {
                List<ResolveInfo> ris = pm.queryIntentActivities(q, 0);
                if (ris == null) continue;
                for (ResolveInfo ri : ris) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || EXCLUDED_PKGS.contains(pkg)) continue;
                    long lo = LastOpened.get(this, pkg);
                    if (lo > 0) {
                        Long prev = usedMap.get(pkg);
                        if (prev == null || lo > prev) usedMap.put(pkg, lo);
                    }
                }
            } catch (Throwable ignored) {}
        }

        List<Map.Entry<String, Long>> sorted = new ArrayList<>(usedMap.entrySet());
        Collections.sort(sorted, (a, b) -> Long.compare(b.getValue(), a.getValue()));

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        long clearedAllMs = prefs.getLong(KEY_CLEARED_ALL, 0L);

        List<RecentItem> out = new ArrayList<>();
        for (Map.Entry<String, Long> e : sorted) {
            if (out.size() >= MAX_RECENT) break;
            String pkg = e.getKey();
            long usedMs = e.getValue();
            long clearedCutoff = Math.max(clearedAllMs, prefs.getLong(KEY_CLEARED_PREFIX + pkg, 0L));
            if (usedMs <= clearedCutoff) continue;
            Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) continue;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                String label = pm.getApplicationLabel(ai).toString();
                if (label == null || label.trim().isEmpty()) label = pkg;
                Drawable banner = null;
                try { banner = pm.getApplicationBanner(ai); } catch (Throwable ignored) {}
                if (banner == null && launch.getComponent() != null) {
                    try { banner = pm.getActivityBanner(launch.getComponent()); } catch (Throwable ignored) {}
                }
                Drawable icon = null;
                try { icon = pm.getApplicationIcon(ai); } catch (Throwable ignored) {}
                out.add(new RecentItem(pkg, label, e.getValue(), banner, icon));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static String formatRecency(long whenMs, boolean isFirst) {
        long diffMin = Math.max(0L, (System.currentTimeMillis() - whenMs) / 60_000L);
        if (isFirst && diffMin <= 2) return "TERAKHIR DIPAKAI";
        if (diffMin < 1) return "Baru saja";
        if (diffMin < 60) return diffMin + " mnt lalu";
        long hrs = diffMin / 60L;
        if (hrs < 24) return hrs + " jam lalu";
        return (hrs / 24L) + " hari lalu";
    }

    private TextView makePill(String text, int iconRes, int tintColor, Runnable onClick) {
        TextView btn = tv(text, 12f, 600, Color.WHITE);
        btn.setPadding(dp(14), dp(8), dp(14), dp(8));
        btn.setSingleLine(true);
        btn.setFocusable(true);
        btn.setClickable(true);
        if (iconRes != 0) {
            Drawable d = getDrawable(iconRes);
            if (d != null) {
                d = d.mutate();
                d.setBounds(0, 0, dp(15), dp(15));
                d.setTint(tintColor);
                btn.setCompoundDrawablesRelative(d, null, null, null);
                btn.setCompoundDrawablePadding(dp(7));
            }
        }
        stylePill(btn, false, tintColor);
        btn.setOnFocusChangeListener((v, f) -> {
            stylePill(btn, f, tintColor);
            float s = f ? 1.04f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(110).start();
        });
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void stylePill(TextView btn, boolean focused, int tintColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            btn.setTextColor(0xFF0A0D14);
        } else {
            bg.setColor(0x2EFFFFFF);
            bg.setStroke(dp(1), 0x58FFFFFF);
            btn.setTextColor(Color.WHITE);
        }
        btn.setBackground(bg);
    }

    private View makeDialogBtn(String text, int color, Runnable onClick) {
        TextView b = tv(text, 13.5f, 600, color);
        b.setPadding(dp(16), dp(11), dp(16), dp(11));
        b.setFocusable(true);
        b.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        b.setLayoutParams(lp);
        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(dp(12));
        idle.setColor(0x20FFFFFF);
        idle.setStroke(dp(1), 0x35FFFFFF);
        GradientDrawable foc = new GradientDrawable();
        foc.setCornerRadius(dp(12));
        foc.setColor(0xF5FFFFFF);
        b.setBackground(idle);
        b.setOnFocusChangeListener((v, f) -> {
            b.setBackground(f ? foc : idle);
            b.setTextColor(f ? 0xFF0A0D14 : color);
            v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
        });
        b.setOnClickListener(v -> onClick.run());
        return b;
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
        overridePendingTransition(0, 0);
    }
}
