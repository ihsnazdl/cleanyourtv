package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.SparseIntArray;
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
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen Indonesian Daily TV EPG Guide (WIB) powered by LiveEpg cache.
 * Left pane: Indonesian national & sports channels; Right pane: live & upcoming shows today.
 * 1-click on a LIVE show opens Sparkle TV; 1-click on an upcoming show schedules a Show Reminder.
 */
public class TvGuideActivity extends Activity {

    private LinearLayout channelList;
    private LinearLayout showList;
    private ScrollView chScroll;
    private ScrollView showScroll;
    private TextView chHdrLabel;
    private TextView selectedChannelHeader;
    private TextView selectedChannelSub;
    private final List<LiveEpg.ChannelGuide> guides = new ArrayList<>();
    private final List<View> channelRows = new ArrayList<>();
    private final List<View> showRows = new ArrayList<>();
    private final SparseIntArray lastShowIdxByChannel = new SparseIntArray();
    private int selectedIdx = -1;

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
        buildUi();
        loadChannels();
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

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setBackground(GlassTheme.hubRootDrawable(this,
                new int[]{0xFF0A1424, 0xFF06080E, 0xFF0E1B2A},
                new int[]{0xFF26456C, 0xFF1D3554, 0xFF284B6E}
        ));

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setPadding(dp(44), dp(26), dp(44), dp(26));

        // Top Header
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ey = label(L("PANDUAN ACARA TV · INDONESIA, ASIA & SPORTS (WIB)",
                "TV PROGRAM GUIDE · LIVE & UPCOMING (WIB)"), 10.5f, 600, 0xFF7DD3FC);
        ey.setLetterSpacing(0.14f);
        titleCol.addView(ey);
        titleCol.addView(label(L("Jadwal TV Hari Ini", "Today's TV Guide"), 24f, 600, Color.WHITE));
        top.addView(titleCol);
        top.addView(label(L("OK di Acara LIVE: Buka Sparkle TV  ·  OK di Acara Berikutnya: Pasang Pengingat",
                "OK on LIVE: Open Sparkle TV  ·  OK on Upcoming: Set Reminder"), 11f, 400, 0xA8FFFFFF));
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(16);
        outer.addView(top, topLp);

        // 2-Pane Light Liquid Glass Content
        LinearLayout panes = new LinearLayout(this);
        panes.setOrientation(LinearLayout.HORIZONTAL);
        panes.setClipChildren(false);
        panes.setClipToPadding(false);

        // Left Pane: Channels
        LiquidGlassWidgetLayout leftCard = new LiquidGlassWidgetLayout(this);
        leftCard.setLiquidAccent(0x1C38BDF8, 0x0A818CF8, 0.22f);
        leftCard.setOrientation(LinearLayout.VERTICAL);
        leftCard.setClipChildren(true);
        leftCard.setClipToPadding(true);
        leftCard.setPadding(dp(14), dp(14), dp(14), dp(14));
        chHdrLabel = label(L("DAFTAR CHANNEL", "CHANNELS"), 10f, 600, 0xB8FFFFFF);
        chHdrLabel.setLetterSpacing(0.12f);
        chHdrLabel.setPadding(dp(8), 0, 0, dp(8));
        leftCard.addView(chHdrLabel);

        FrameLayout chWrap = new FrameLayout(this);
        chWrap.setClipChildren(true);
        chWrap.setClipToPadding(true);
        chWrap.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        chWrap.setClipToOutline(true);
        chScroll = new ScrollView(this);
        chScroll.setVerticalScrollBarEnabled(false);
        chScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chScroll.setFocusable(false);
        chScroll.setClipChildren(true);
        chScroll.setClipToPadding(true);
        chScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        chScroll.setClipToOutline(true);
        chScroll.setVerticalFadingEdgeEnabled(true);
        chScroll.setFadingEdgeLength(dp(18));
        channelList = new LinearLayout(this);
        channelList.setOrientation(LinearLayout.VERTICAL);
        channelList.setClipChildren(true);
        channelList.setClipToPadding(true);
        channelList.setPadding(dp(4), dp(6), dp(10), dp(8));
        chScroll.addView(channelList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        chWrap.addView(chScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(chWrap, chScroll, 0, false);
        leftCard.addView(chWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(dp(250), ViewGroup.LayoutParams.MATCH_PARENT);
        leftLp.rightMargin = dp(18);
        panes.addView(leftCard, leftLp);

        // Right Pane: Schedule
        LiquidGlassWidgetLayout rightCard = new LiquidGlassWidgetLayout(this);
        rightCard.setLiquidAccent(0x184ADE80, 0x0A38BDF8, 0.80f);
        rightCard.setOrientation(LinearLayout.VERTICAL);
        rightCard.setClipChildren(true);
        rightCard.setClipToPadding(true);
        rightCard.setPadding(dp(22), dp(16), dp(22), dp(16));

        selectedChannelHeader = label(L("Pilih Channel", "Select Channel"), 19f, 600, Color.WHITE);
        rightCard.addView(selectedChannelHeader);
        selectedChannelSub = label(L("Memuat jadwal WIB...", "Loading schedule..."), 11.5f, 400, 0xB3FFFFFF);
        selectedChannelSub.setPadding(0, dp(2), 0, dp(12));
        rightCard.addView(selectedChannelSub);

        FrameLayout showWrap = new FrameLayout(this);
        showWrap.setClipChildren(true);
        showWrap.setClipToPadding(true);
        showWrap.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        showWrap.setClipToOutline(true);
        showScroll = new ScrollView(this);
        showScroll.setVerticalScrollBarEnabled(false);
        showScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        showScroll.setFocusable(false);
        showScroll.setClipChildren(true);
        showScroll.setClipToPadding(true);
        showScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        showScroll.setClipToOutline(true);
        showScroll.setVerticalFadingEdgeEnabled(true);
        showScroll.setFadingEdgeLength(dp(18));
        showList = new LinearLayout(this);
        showList.setOrientation(LinearLayout.VERTICAL);
        showList.setClipChildren(true);
        showList.setClipToPadding(true);
        showList.setPadding(dp(4), dp(6), dp(10), dp(8));
        showScroll.addView(showList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        showWrap.addView(showScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(showWrap, showScroll, 0, false);
        rightCard.addView(showWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        panes.addView(rightCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        outer.addView(panes, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(outer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        GlassTheme.enhanceLightReadability(root);
    }

    private void loadChannels() {
        guides.clear();
        guides.addAll(LiveEpg.guideSnapshot());
        if (chHdrLabel != null) {
            chHdrLabel.setText(L("DAFTAR CHANNEL · ", "CHANNELS · ") + guides.size() + L(" SIARAN", " CHANNELS"));
        }
        channelList.removeAllViews();
        channelRows.clear();

        if (guides.isEmpty()) {
            selectedChannelHeader.setText(L("Jadwal TV sedang dimuat", "Loading TV schedule"));
            selectedChannelSub.setText(L("Tunggu sebentar di Beranda hingga EPG selesai diunduh, lalu buka lagi.",
                    "Wait briefly on Home until EPG finishes downloading, then reopen."));
            return;
        }

        for (int i = 0; i < guides.size(); i++) {
            final int idx = i;
            LiveEpg.ChannelGuide cg = guides.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(9), dp(12), dp(9));
            row.setFocusable(true);
            row.setClickable(true);
            styleRow(row, false, false);

            TextView name = label(cg.displayName, 13.5f, 600, Color.WHITE);
            name.setSingleLine(true);
            name.setTag("title");
            row.addView(name);

            String liveTitle = (!cg.shows.isEmpty() && cg.shows.get(0).isLive)
                    ? "● " + cg.shows.get(0).title : (cg.shows.isEmpty() ? "" : cg.shows.get(0).timeLabel + " · " + cg.shows.get(0).title);
            TextView sub = label(liveTitle, 10.5f, 400, 0xB3FFFFFF);
            sub.setSingleLine(true);
            Marquee.apply(sub);
            sub.setTag("sub");
            row.addView(sub);

            row.setOnFocusChangeListener((v, f) -> {
                if (f) {
                    if (idx != selectedIdx) selectChannel(idx);
                    ensureRowVisible(chScroll, v);
                }
                updateChannelRowStyles();
            });
            row.setOnClickListener(v -> selectChannel(idx));
            row.setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    focusLastShowForSelectedChannel();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                    if (idx > 0) channelRows.get(idx - 1).requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (idx + 1 < channelRows.size()) channelRows.get(idx + 1).requestFocus();
                    return true;
                }
                return false;
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(5);
            channelList.addView(row, lp);
            channelRows.add(row);
        }

        selectChannel(0);
        if (!channelRows.isEmpty()) channelRows.get(0).requestFocus();
    }

    private void updateChannelRowStyles() {
        for (int i = 0; i < channelRows.size(); i++) {
            View r = channelRows.get(i);
            styleRow(r, r.isFocused(), i == selectedIdx);
        }
    }

    private void focusLastShowForSelectedChannel() {
        if (showRows.isEmpty()) return;
        int saved = lastShowIdxByChannel.get(selectedIdx, 0);
        int target = Math.max(0, Math.min(saved, showRows.size() - 1));
        View v = showRows.get(target);
        v.requestFocus();
        ensureRowVisible(showScroll, v);
    }

    private void selectChannel(int idx) {
        if (idx < 0 || idx >= guides.size()) return;
        selectedIdx = idx;
        updateChannelRowStyles();
        LiveEpg.ChannelGuide cg = guides.get(idx);
        selectedChannelHeader.setText(cg.displayName);
        selectedChannelSub.setText(cg.shows.size() + L(" tayangan hari ini · Tekan Kanan untuk pilih acara",
                " shows today · Press Right to pick a show"));

        showList.removeAllViews();
        showRows.clear();
        if (showScroll != null) showScroll.scrollTo(0, 0);
        for (int si = 0; si < cg.shows.size(); si++) {
            final int showIdx = si;
            final LiveEpg.ShowSlot s = cg.shows.get(si);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(14), dp(11), dp(14), dp(11));
            card.setFocusable(true);
            card.setClickable(true);
            styleShowCard(card, false, s.isLive);

            TextView time = label(s.timeLabel, 14f, 600, s.isLive ? 0xFF4ADE80 : 0xFF7DD3FC);
            time.setTag("time");
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT);
            card.addView(time, tlp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView title = label(s.title, 14.5f, 500, Color.WHITE);
            title.setSingleLine(true);
            Marquee.apply(title);
            title.setTag("title");
            info.addView(title);
            TextView hint = label(s.isLive
                    ? L("SEDANG TAYANG · OK untuk tonton di Sparkle TV", "ON AIR · Press OK to watch on Sparkle TV")
                    : L("Akan tayang · OK untuk pasang pengingat", "Upcoming · Press OK to set reminder"),
                    10.5f, 400, s.isLive ? 0xFF86EFAC : 0x99FFFFFF);
            hint.setTag("sub");
            info.addView(hint);
            card.addView(info);

            TextView badge = label(s.isLive ? "LIVE" : L("+ INGATKAN", "+ REMIND"), 10f, 700,
                    s.isLive ? 0xFF052E16 : Color.WHITE);
            badge.setPadding(dp(9), dp(4), dp(9), dp(4));
            GradientDrawable bbg = new GradientDrawable();
            bbg.setCornerRadius(dp(99));
            bbg.setColor(s.isLive ? 0xFF4ADE80 : 0x33FFFFFF);
            badge.setBackground(bbg);
            card.addView(badge);

            card.setOnFocusChangeListener((v, f) -> {
                if (f) {
                    if (selectedIdx >= 0) lastShowIdxByChannel.put(selectedIdx, showIdx);
                    ensureRowVisible(showScroll, v);
                }
                styleShowCard(card, f, s.isLive);
            });
            card.setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (selectedIdx >= 0 && selectedIdx < channelRows.size()) {
                        channelRows.get(selectedIdx).requestFocus();
                    }
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                    if (showIdx > 0) showRows.get(showIdx - 1).requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (showIdx + 1 < showRows.size()) showRows.get(showIdx + 1).requestFocus();
                    return true;
                }
                return false;
            });
            card.setOnClickListener(v -> {
                if (s.isLive) {
                    tuneToLiveChannel(cg.displayName);
                } else {
                    ShowReminders.addExact(this, s.title, cg.displayName, s.startMs);
                    Toast.makeText(this, L("Pengingat disetel: ", "Reminder set: ") + s.timeLabel + " · " + s.title + " (" + cg.displayName + ")",
                            Toast.LENGTH_LONG).show();
                }
            });

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = dp(7);
            showList.addView(card, clp);
            showRows.add(card);
        }
    }

    private void ensureRowVisible(ScrollView sv, View row) {
        if (sv == null || row == null) return;
        sv.post(() -> {
            int pad = dp(10);
            int top = row.getTop() - pad;
            int bottom = row.getBottom() + pad;
            int curY = sv.getScrollY();
            int vh = sv.getHeight();
            if (vh <= 0) return;
            if (top < curY) {
                sv.smoothScrollTo(0, Math.max(0, top));
            } else if (bottom > curY + vh) {
                sv.smoothScrollTo(0, Math.max(0, bottom - vh));
            }
        });
    }

    private volatile boolean tuningLive;

    private void tuneToLiveChannel(String channelName) {
        if (tuningLive) return;
        tuningLive = true;
        final String target = channelName == null ? "" : channelName.trim();
        Toast.makeText(this, L("Membuka ", "Tuning to ") + target + "...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            ChannelAutoTuner.TuneResult res = ChannelAutoTuner.tuneLiveChannel(getApplicationContext(), target);
            runOnUiThread(() -> {
                tuningLive = false;
                if (res != null && res.ok) {
                    if (!res.exactChannel && res.message != null && !res.message.isEmpty()) {
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                    }
                    finish();
                } else {
                    openSparkleTv();
                }
            });
        }, "tvguide-tune").start();
    }

    private void openSparkleTv() {
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage("se.hedekonsult.sparkle");
        if (i == null) i = getPackageManager().getLaunchIntentForPackage("se.hedekonsult.sparkle");
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(i); finish(); } catch (Throwable ignored) {}
        }
    }

    private void styleRow(View row, boolean focused, boolean selected) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(12));
        if (focused) {
            d.setColor(0xFFFFFFFF);
        } else if (selected) {
            d.setColor(0x36FFFFFF);
            d.setStroke(dp(1), 0x66FFFFFF);
        } else {
            d.setColor(0x14FFFFFF);
        }
        row.setBackground(d);
        TextView t = row.findViewWithTag("title");
        TextView s = row.findViewWithTag("sub");
        if (t != null) t.setTextColor(focused ? 0xFF0A0D14 : Color.WHITE);
        if (s != null) s.setTextColor(focused ? 0xCC0A0D14 : 0xB3FFFFFF);
    }

    private void styleShowCard(View card, boolean focused, boolean isLive) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(13));
        if (focused) {
            d.setColor(0xFFFFFFFF);
        } else {
            d.setColor(isLive ? 0x264ADE80 : 0x16FFFFFF);
            d.setStroke(dp(1), isLive ? 0x664ADE80 : 0x26FFFFFF);
        }
        card.setBackground(d);
        TextView tm = card.findViewWithTag("time");
        TextView t = card.findViewWithTag("title");
        TextView s = card.findViewWithTag("sub");
        if (tm != null) tm.setTextColor(focused ? 0xFF0F172A : (isLive ? 0xFF4ADE80 : 0xFF7DD3FC));
        if (t != null) t.setTextColor(focused ? 0xFF0A0D14 : Color.WHITE);
        if (s != null) s.setTextColor(focused ? 0xB30A0D14 : (isLive ? 0xFF86EFAC : 0x99FFFFFF));
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {}
        return tv;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    public void finish() {
        super.finish();
        MotionFX.finishHub(this);
    }
}
