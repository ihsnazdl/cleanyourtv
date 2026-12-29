package com.gathin.tvhome;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.view.animation.DecelerateInterpolator;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Dark liquid-glass TV Show Reminder manager built for Android TV remote navigation.
 * Supports natural-language Voice input ("jam 7.30 malam ada sinetron terikat janji di RCTI"),
 * manual text entry, instant popup preview, and D-pad management of scheduled reminders.
 */
public class ShowReminderActivity extends Activity {
    private static final int VOICE_REQ = 7801;
    static final String EXTRA_FOCUS_INPUT = "focus_input";
    static final String EXTRA_AUTO_VOICE = "auto_voice";
    static final String EXTRA_VOICE_LANG = "voice_lang";

    private float density;
    private ScrollView listScroll;
    private LinearLayout listContainer;
    private TextView countBadge;
    private EditText inputBox;
    private View btnVoice;
    private View btnSave;
    private View btnTest;
    private TextView btnAutoToggle;
    private TextView btnPreAlert;
    private TextView tvSubHeader;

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

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xA8030509);
        root.setOnClickListener(v -> finish());

        ControlCenter.LiquidGlassDrawer card = new ControlCenter.LiquidGlassDrawer(this, dp(24));
        card.setElevation(dp(20));
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(24));
            }
        });
        card.setClipToOutline(true);
        card.setClickable(true);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        layout.setPadding(dp(26), dp(22), dp(26), dp(20));

        // 1. Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        header.setPadding(dp(2), dp(4), dp(6), dp(4));

        FrameLayout iconBox = new FrameLayout(this);
        int isz = dp(38);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = dp(12);
        iconBox.setLayoutParams(ilp);
        GradientDrawable ibg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0x4438BDF8, 0x446366F1}
        );
        ibg.setCornerRadius(dp(12));
        ibg.setStroke(dp(1), 0x557DD3FC);
        iconBox.setBackground(ibg);

        ImageView bell = new ImageView(this);
        bell.setImageResource(R.drawable.ic_bell);
        bell.setImageTintList(ColorStateList.valueOf(0xFF7DD3FC));
        iconBox.addView(bell, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        header.addView(iconBox);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = label(L("Pengingat Tayangan TV", "TV Show Reminders"), 20f, 600, Color.WHITE);
        titleRow.addView(tvTitle);

        countBadge = label("0 AKTIF", 10f, 600, 0xFF082F49);
        countBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(0xFF38BDF8);
        cbg.setCornerRadius(dp(99));
        countBadge.setBackground(cbg);
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.leftMargin = dp(10);
        titleRow.addView(countBadge, cblp);
        titleCol.addView(titleRow);

        tvSubHeader = label("", 11.5f, 400, 0xA6FFFFFF);
        tvSubHeader.setPadding(0, dp(2), 0, 0);
        Marquee.apply(tvSubHeader);
        titleCol.addView(tvSubHeader);
        header.addView(titleCol);

        btnPreAlert = makePreAlertPill();
        LinearLayout.LayoutParams palp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        palp.rightMargin = dp(8);
        header.addView(btnPreAlert, palp);
        syncHeaderSub();

        btnAutoToggle = makeAutoTogglePill();
        LinearLayout.LayoutParams atlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        atlp.rightMargin = dp(8);
        header.addView(btnAutoToggle, atlp);

        btnTest = makeActionPill(L("Tes Popup", "Test Popup"), R.drawable.ic_bell, this::previewPopup);
        header.addView(btnTest);

        layout.addView(header);

        // Divider
        View div = new View(this);
        div.setBackgroundColor(0x1EFFFFFF);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.setMargins(0, dp(14), 0, dp(12));
        layout.addView(div, dlp);

        // 2. Scheduled reminders list
        FrameLayout listWrap = new FrameLayout(this);
        listScroll = new ScrollView(this);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setFocusable(false);
        listScroll.setClipChildren(true);
        listScroll.setClipToPadding(true);
        listScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        listScroll.setClipToOutline(true);
        listWrap.addView(listScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(listWrap, listScroll, 2, false);
        layout.addView(listWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setClipChildren(false);
        listContainer.setClipToPadding(false);
        listContainer.setPadding(dp(10), dp(6), dp(10), dp(10));
        listScroll.addView(listContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Expanded horizontally scrollable quick suggestion chips (12 practical Indonesian TV reminders)
        android.widget.HorizontalScrollView chipsScroll = new android.widget.HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipsScroll.setClipChildren(true);
        chipsScroll.setClipToPadding(true);
        chipsScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        chipsScroll.setClipToOutline(true);
        chipsScroll.setHorizontalFadingEdgeEnabled(true);
        chipsScroll.setFadingEdgeLength(dp(34));
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chlp.setMargins(0, dp(6), 0, dp(8));

        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setClipChildren(false);
        chipsRow.setClipToPadding(false);
        chipsRow.setPadding(dp(6), dp(6), dp(6), dp(6));
        String[] examples = {
                "19:30 Sinetron Terikat Janji di RCTI",
                "20:00 Live Bola di Indosiar",
                "18:30 Sinetron Malam di SCTV",
                "19:00 Upin & Ipin di MNCTV",
                "21:00 Bioskop Trans TV di Trans TV",
                "20:30 Lapor Pak! di Trans 7",
                "18:00 Berita Sore di CNN Indonesia",
                "19:30 Berita Utama di Metro TV",
                "21:30 Balapan MotoGP / F1 di Vision+",
                "10 menit lagi tayangan di GTV",
                "15 menit lagi nonton di Vidio",
                "30 menit lagi film di Netflix"
        };
        for (int i = 0; i < examples.length; i++) {
            final String ex = examples[i];
            View chip = makeChip(ex, () -> addReminder(ex));
            chip.setPadding(dp(14), dp(7), dp(14), dp(7));
            final View.OnFocusChangeListener origFocus = chip.getOnFocusChangeListener();
            chip.setOnFocusChangeListener((v, f) -> {
                if (origFocus != null) origFocus.onFocusChange(v, f);
                if (f) {
                    chipsScroll.post(() -> {
                        int tx = Math.max(0, v.getLeft() - (chipsScroll.getWidth() - v.getWidth()) / 2);
                        Object prevAnim = chipsScroll.getTag();
                        if (prevAnim instanceof ObjectAnimator) ((ObjectAnimator) prevAnim).cancel();
                        ObjectAnimator oa = ObjectAnimator.ofInt(chipsScroll, "scrollX", chipsScroll.getScrollX(), tx);
                        oa.setDuration(150L);
                        oa.setInterpolator(new DecelerateInterpolator(1.6f));
                        chipsScroll.setTag(oa);
                        oa.start();
                    });
                }
            });
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) itemLp.leftMargin = dp(8);
            chipsRow.addView(chip, itemLp);
        }
        chipsScroll.addView(chipsRow);
        layout.addView(chipsScroll, chlp);

        // 4. Bottom Input bar: Voice + EditText + Save
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        bar.setPadding(dp(4), dp(4), dp(6), dp(4));

        btnVoice = makeActionPill(L("Bicara", "Voice"), R.drawable.ic_mic, this::launchVoice);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        vlp.rightMargin = dp(10);
        bar.addView(btnVoice, vlp);

        inputBox = new EditText(this);
        inputBox.setHint("Contoh: jam 7.30 malam sinetron terikat janji di RCTI");
        inputBox.setHintTextColor(0x80FFFFFF);
        inputBox.setTextColor(Color.WHITE);
        inputBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        inputBox.setTypeface(font(400));
        inputBox.setSingleLine(true);
        inputBox.setImeOptions(EditorInfo.IME_ACTION_DONE);
        inputBox.setPadding(dp(16), dp(10), dp(16), dp(10));
        styleInput(false);
        inputBox.setOnFocusChangeListener((v, f) -> styleInput(f));
        inputBox.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                saveFromInput();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        elp.rightMargin = dp(10);
        bar.addView(inputBox, elp);

        btnSave = makeActionPill(L("Simpan", "Save"), R.drawable.ic_bell, this::saveFromInput);
        bar.addView(btnSave, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));

        layout.addView(bar);

        card.addView(layout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(card, new FrameLayout.LayoutParams(dp(780), dp(486), Gravity.CENTER));
        setContentView(root);

        refreshList();
        btnVoice.post(btnVoice::requestFocus);
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        boolean autoVoice = intent.getBooleanExtra(EXTRA_AUTO_VOICE, false);
        boolean focusInput = intent.getBooleanExtra(EXTRA_FOCUS_INPUT, false);
        intent.removeExtra(EXTRA_AUTO_VOICE);
        intent.removeExtra(EXTRA_FOCUS_INPUT);
        if (autoVoice) {
            btnVoice.postDelayed(this::launchVoice, 280L);
        } else if (focusInput && inputBox != null) {
            inputBox.postDelayed(() -> {
                inputBox.requestFocus();
                inputBox.setSelection(inputBox.getText() == null ? 0 : inputBox.getText().length());
            }, 180L);
        }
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

    private void refreshList() {
        listContainer.removeAllViews();
        List<ShowReminders.Item> items = ShowReminders.loadAll(this);
        countBadge.setText(items.size() + " AKTIF");

        if (items.isEmpty()) {
            TextView empty = label(
                    "Belum ada pengingat jadwal tayangan.\n\n"
                            + "Tekan tombol \"Bicara\" lalu ucapkan seperti:\n"
                            + "• \"Jam 7.30 malam ada sinetron Terikat Janji di RCTI\"\n"
                            + "• \"Pukul 20.00 bola di Indosiar\"  atau  \"15 menit lagi acara di Trans TV\"\n\n"
                            + "Kamu juga bisa mengetik manual di kolom bawah atau coba salah satu contoh cepat.",
                    13f, 400, 0xCCFFFFFF);
            empty.setLineSpacing(dp(3), 1f);
            empty.setPadding(dp(16), dp(14), dp(16), dp(14));
            GradientDrawable ebg = new GradientDrawable();
            ebg.setCornerRadius(dp(16));
            ebg.setColor(0x18FFFFFF);
            ebg.setStroke(dp(1), 0x22FFFFFF);
            empty.setBackground(ebg);
            listContainer.addView(empty);
            return;
        }

        for (ShowReminders.Item it : items) {
            listContainer.addView(makeReminderRow(it));
        }
    }

    private View makeReminderRow(ShowReminders.Item it) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(15), dp(11), dp(15), dp(11));
        row.setFocusable(true);
        row.setClickable(true);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(8);
        row.setLayoutParams(rlp);

        // Time badge
        LinearLayout timeCol = new LinearLayout(this);
        timeCol.setOrientation(LinearLayout.VERTICAL);
        timeCol.setGravity(Gravity.CENTER);
        timeCol.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(82), ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = dp(14);
        timeCol.setLayoutParams(tlp);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setCornerRadius(dp(12));
        tbg.setColor(0x2E38BDF8);
        tbg.setStroke(dp(1), 0x4D7DD3FC);
        timeCol.setBackground(tbg);

        TextView tvTime = label(it.timeLabel, 16f, 700, 0xFF7DD3FC);
        tvTime.setGravity(Gravity.CENTER);
        timeCol.addView(tvTime);

        TextView tvDay = label(ShowReminders.dayLabel(it.triggerMs), 9.5f, 500, 0xB8FFFFFF);
        tvDay.setGravity(Gravity.CENTER);
        timeCol.addView(tvDay);
        row.addView(timeCol);

        // Show title + channel
        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = label(it.title, 15f, 600, Color.WHITE);
        Marquee.apply(tvTitle);
        info.addView(tvTitle);

        TextView tvCh = label(it.channel.isEmpty() ? "Pengingat TV" : "Saluran: " + it.channel, 11.5f, 400, 0xB3FFFFFF);
        Marquee.apply(tvCh);
        tvCh.setPadding(0, dp(2), 0, 0);
        info.addView(tvCh);
        row.addView(info);

        int itemPre = ShowReminders.effectivePreMinutes(this, it);
        TextView preBadge = label(itemPre > 0 ? ("H-" + itemPre + "m") : "TEPAT", 9.5f, 700,
                itemPre > 0 ? 0xFFFDE047 : 0xB3FFFFFF);
        preBadge.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable pbg = new GradientDrawable();
        pbg.setCornerRadius(dp(99));
        pbg.setColor(itemPre > 0 ? 0x26FACC15 : 0x1AFFFFFF);
        pbg.setStroke(dp(1), itemPre > 0 ? 0x66FDE047 : 0x33FFFFFF);
        preBadge.setBackground(pbg);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.rightMargin = dp(8);
        row.addView(preBadge, pblp);

        boolean canAuto = it.autoSwitch && !it.channel.isEmpty();
        TextView autoBadge = label(canAuto ? "AUTO-PINDAH" : "POPUP SAJA", 9.5f, 700,
                canAuto ? 0xFF86EFAC : 0xB3FFFFFF);
        autoBadge.setPadding(dp(9), dp(4), dp(9), dp(4));
        GradientDrawable abg = new GradientDrawable();
        abg.setCornerRadius(dp(99));
        abg.setColor(canAuto ? 0x2E34D399 : 0x1AFFFFFF);
        abg.setStroke(dp(1), canAuto ? 0x664ADE80 : 0x33FFFFFF);
        autoBadge.setBackground(abg);
        LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ablp.rightMargin = dp(10);
        row.addView(autoBadge, ablp);

        TextView delHint = label("OK: Kelola", 11f, 500, 0x80FFFFFF);
        row.addView(delHint);

        styleRow(row, tvTitle, tvCh, delHint, false);
        row.setOnFocusChangeListener((v, f) -> {
            styleRow(row, tvTitle, tvCh, delHint, f);
            v.animate().scaleX(f ? 1.015f : 1f).scaleY(f ? 1.015f : 1f).setDuration(120).start();
        });
        row.setOnClickListener(v -> showItemActionDialog(it));
        return row;
    }

    private void showItemActionDialog(ShowReminders.Item it) {
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xCC040810));
            dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(20), dp(24), dp(18));
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setClickable(true);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xF80F1D2C, 0xF80A101D}
        );
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x48FFFFFF);
        box.setBackground(bg);

        TextView kicker = label("KELOLA PENGINGAT · " + it.timeLabel, 10f, 600, 0xFF7DD3FC);
        kicker.setLetterSpacing(0.12f);
        box.addView(kicker);

        TextView hdr = label(it.title + (it.channel.isEmpty() ? "" : " · " + it.channel), 17f, 700, Color.WHITE);
        hdr.setPadding(0, dp(3), 0, dp(14));
        box.addView(hdr);

        final List<View> btns = new ArrayList<>();
        int curPre = ShowReminders.effectivePreMinutes(this, it);
        View bPre = makeDialogActionBtn(
                "Pengingat Sebelum Tayang: " + (curPre > 0 ? (curPre + " menit sebelum") : "Tepat Waktu (Off)") + "  (Ubah Manual)",
                0xFFFDE047,
                () -> {
                    dlg.dismiss();
                    showManualPreMinDialog("Pengingat Sebelum Tayang · " + it.title, curPre, chosen -> {
                        ShowReminders.setPreMinutes(this, it.id, chosen);
                        Toast.makeText(this, chosen > 0
                                ? ("Popup awal disetel " + chosen + " menit sebelum \"" + it.title + "\"")
                                : ("Popup awal dimatikan (muncul tepat waktu)"), Toast.LENGTH_SHORT).show();
                        refreshList();
                    });
                });
        btns.add(bPre);
        box.addView(bPre);

        if (!it.channel.isEmpty()) {
            boolean nextAuto = !it.autoSwitch;
            View bToggle = makeDialogActionBtn(
                    it.autoSwitch ? "Auto-Pindah Channel: AKTIF  (Klik untuk Matikan)"
                            : "Auto-Pindah Channel: MATI  (Klik untuk Aktifkan)",
                    it.autoSwitch ? 0xFF86EFAC : 0xFFE2E8F0,
                    () -> {
                        ShowReminders.setAutoSwitch(this, it.id, nextAuto);
                        Toast.makeText(this, nextAuto
                                ? "Auto-pindah ke " + it.channel + " diaktifkan"
                                : "Diubah ke popup saja (tidak otomatis pindah)", Toast.LENGTH_SHORT).show();
                        dlg.dismiss();
                        refreshList();
                    });
            btns.add(bToggle);
            box.addView(bToggle);

            View bTune = makeDialogActionBtn(
                    "Tes Pindah Sekarang ke " + it.channel,
                    0xFF7DD3FC,
                    () -> {
                        dlg.dismiss();
                        ChannelAutoTuner.TuneResult r = ChannelAutoTuner.tune(this, it.channel);
                        Toast.makeText(this, r.message, Toast.LENGTH_SHORT).show();
                        if (r.ok) finish();
                    });
            btns.add(bTune);
            box.addView(bTune);
        }

        View bDel = makeDialogActionBtn("Hapus Pengingat Ini", 0xFFFCA5A5, () -> {
            ShowReminders.remove(this, it.id);
            Toast.makeText(this, "Pengingat \"" + it.title + "\" dihapus", Toast.LENGTH_SHORT).show();
            dlg.dismiss();
            refreshList();
            btnVoice.post(btnVoice::requestFocus);
        });
        btns.add(bDel);
        box.addView(bDel);

        View bClose = makeDialogActionBtn("Tutup", 0xCCFFFFFF, dlg::dismiss);
        btns.add(bClose);
        box.addView(bClose);

        for (int i = 0; i < btns.size(); i++) {
            btns.get(i).setId(View.generateViewId());
        }
        for (int i = 0; i < btns.size(); i++) {
            View cur = btns.get(i);
            cur.setNextFocusUpId(i > 0 ? btns.get(i - 1).getId() : cur.getId());
            cur.setNextFocusDownId(i + 1 < btns.size() ? btns.get(i + 1).getId() : cur.getId());
            cur.setNextFocusLeftId(cur.getId());
            cur.setNextFocusRightId(cur.getId());
        }

        outer.addView(box, new FrameLayout.LayoutParams(dp(490), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.show();
        if (!btns.isEmpty()) btns.get(0).post(btns.get(0)::requestFocus);
    }

    private View makeDialogActionBtn(String text, int normalColor, Runnable onClick) {
        TextView btn = label(text, 13.5f, 600, normalColor);
        btn.setPadding(dp(16), dp(11), dp(16), dp(11));
        btn.setFocusable(true);
        btn.setClickable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        btn.setLayoutParams(lp);
        GradientDrawable idle = new GradientDrawable();
        idle.setCornerRadius(dp(12));
        idle.setColor(0x1EFFFFFF);
        idle.setStroke(dp(1), 0x33FFFFFF);
        GradientDrawable foc = new GradientDrawable();
        foc.setCornerRadius(dp(12));
        foc.setColor(0xF5FFFFFF);
        btn.setBackground(idle);
        btn.setOnFocusChangeListener((v, f) -> {
            btn.setBackground(f ? foc : idle);
            btn.setTextColor(f ? 0xFF0A0D14 : normalColor);
            v.animate().scaleX(f ? 1.02f : 1f).scaleY(f ? 1.02f : 1f).setDuration(110).start();
        });
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void syncHeaderSub() {
        int preMin = PopupDurations.preReminderMin(this);
        if (tvSubHeader != null) {
            tvSubHeader.setText(preMin > 0
                    ? ("Popup muncul 2x: " + preMin + " menit sebelum tayang & tepat saat mulai · Bisa diubah manual per jadwal")
                    : "Popup muncul 1x tepat saat tayang · Tekan tombol Awal untuk atur pengingat sebelum acara");
        }
        if (btnPreAlert != null) {
            btnPreAlert.setText(preMin > 0 ? ("Awal: " + preMin + " mnt") : "Awal: Off");
            stylePrePill(btnPreAlert, preMin > 0, btnPreAlert.isFocused());
        }
    }

    private TextView makePreAlertPill() {
        TextView tv = label("", 12f, 700, Color.WHITE);
        tv.setPadding(dp(14), dp(9), dp(14), dp(9));
        tv.setSingleLine(true);
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setOnFocusChangeListener((v, f) -> {
            stylePrePill(tv, PopupDurations.preReminderMin(this) > 0, f);
            v.animate().scaleX(f ? 1.04f : 1f).scaleY(f ? 1.04f : 1f).setDuration(120).start();
        });
        tv.setOnClickListener(v -> showManualPreMinDialog(
                "Atur Waktu Popup Sebelum Acara (Default)",
                PopupDurations.preReminderMin(this),
                chosen -> {
                    PopupDurations.setPreReminderMin(this, chosen);
                    syncHeaderSub();
                    refreshList();
                    Toast.makeText(this, chosen > 0
                            ? ("Default pengingat awal disetel: " + chosen + " menit sebelum tayang")
                            : "Default pengingat awal dimatikan (muncul tepat saat mulai)", Toast.LENGTH_SHORT).show();
                }));
        return tv;
    }

    private void stylePrePill(TextView tv, boolean on, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            tv.setTextColor(0xFF0A0D14);
        } else if (on) {
            bg.setColor(0x30FACC15);
            bg.setStroke(dp(1), 0x80FDE047);
            tv.setTextColor(0xFFFDE047);
        } else {
            bg.setColor(0x1FFFFFFF);
            bg.setStroke(dp(1), 0x33FFFFFF);
            tv.setTextColor(0xCCFFFFFF);
        }
        tv.setBackground(bg);
    }

    private void showManualPreMinDialog(String title, int initialMin, java.util.function.IntConsumer onConfirm) {
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xD4040810));
            dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        final int[] val = {Math.max(0, Math.min(120, initialMin))};

        FrameLayout outer = new FrameLayout(this);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(dp(26), dp(20), dp(26), dp(20));
        box.setClickable(true);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xF80F1D2C, 0xF80A101D});
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x48FFFFFF);
        box.setBackground(bg);

        TextView k = label("PENGINGAT SEBELUM ACARA · ATUR MANUAL", 10f, 600, 0xFFFDE047);
        k.setLetterSpacing(0.12f);
        box.addView(k);
        TextView h = label(title, 17f, 700, Color.WHITE);
        h.setPadding(0, dp(3), 0, dp(14));
        box.addView(h);

        // Fine stepper: -5m | -1m | VALUE | +1m | +5m
        LinearLayout stepRow = new LinearLayout(this);
        stepRow.setOrientation(LinearLayout.HORIZONTAL);
        stepRow.setGravity(Gravity.CENTER);
        stepRow.setClipChildren(false);
        stepRow.setClipToPadding(false);
        stepRow.setPadding(dp(4), dp(8), dp(4), dp(12));

        TextView valTv = label("", 22f, 700, 0xFFFDE047);
        valTv.setGravity(Gravity.CENTER);
        valTv.setMinWidth(dp(170));
        Runnable syncVal = () -> valTv.setText(val[0] <= 0 ? "Tepat Waktu (0m)" : (val[0] + " menit sebelum"));
        syncVal.run();

        View bM5 = makeChip("−5m", () -> { val[0] = Math.max(0, val[0] - 5); syncVal.run(); });
        View bM1 = makeChip("−1m", () -> { val[0] = Math.max(0, val[0] - 1); syncVal.run(); });
        View bP1 = makeChip("+1m", () -> { val[0] = Math.min(120, val[0] + 1); syncVal.run(); });
        View bP5 = makeChip("+5m", () -> { val[0] = Math.min(120, val[0] + 5); syncVal.run(); });
        bM5.setId(View.generateViewId());
        bM1.setId(View.generateViewId());
        bP1.setId(View.generateViewId());
        bP5.setId(View.generateViewId());

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.rightMargin = dp(6);
        stepRow.addView(bM5, slp);
        stepRow.addView(bM1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stepRow.addView(valTv);
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp2.rightMargin = dp(6);
        stepRow.addView(bP1, slp2);
        stepRow.addView(bP5);
        box.addView(stepRow);

        // Quick preset row
        LinearLayout preRow = new LinearLayout(this);
        preRow.setOrientation(LinearLayout.HORIZONTAL);
        preRow.setGravity(Gravity.CENTER);
        preRow.setClipChildren(false);
        preRow.setClipToPadding(false);
        preRow.setPadding(dp(2), dp(2), dp(2), dp(14));
        int[] presets = {0, 3, 5, 10, 15, 30, 60};
        View[] pBtns = new View[presets.length];
        for (int i = 0; i < presets.length; i++) {
            final int pm = presets[i];
            View pb = makeChip(pm == 0 ? "Off" : (pm + "m"), () -> { val[0] = pm; syncVal.run(); });
            pb.setId(View.generateViewId());
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) plp.leftMargin = dp(6);
            preRow.addView(pb, plp);
            pBtns[i] = pb;
        }
        box.addView(preRow);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setClipChildren(false);
        foot.setClipToPadding(false);
        View bCancel = makeActionPill("Batal", 0, dlg::dismiss);
        bCancel.setId(View.generateViewId());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(10);
        foot.addView(bCancel, clp);
        View bOk = makeActionPill("Simpan", R.drawable.ic_bell, () -> {
            dlg.dismiss();
            if (onConfirm != null) onConfirm.accept(val[0]);
        });
        bOk.setId(View.generateViewId());
        foot.addView(bOk);
        box.addView(foot);

        // Explicit 4-way D-pad wiring
        bM5.setNextFocusRightId(bM1.getId()); bM5.setNextFocusLeftId(bM5.getId()); bM5.setNextFocusDownId(pBtns[0].getId()); bM5.setNextFocusUpId(bM5.getId());
        bM1.setNextFocusLeftId(bM5.getId()); bM1.setNextFocusRightId(bP1.getId()); bM1.setNextFocusDownId(pBtns[1].getId()); bM1.setNextFocusUpId(bM1.getId());
        bP1.setNextFocusLeftId(bM1.getId()); bP1.setNextFocusRightId(bP5.getId()); bP1.setNextFocusDownId(pBtns[4].getId()); bP1.setNextFocusUpId(bP1.getId());
        bP5.setNextFocusLeftId(bP1.getId()); bP5.setNextFocusRightId(bP5.getId()); bP5.setNextFocusDownId(pBtns[pBtns.length - 1].getId()); bP5.setNextFocusUpId(bP5.getId());
        for (int i = 0; i < pBtns.length; i++) {
            pBtns[i].setNextFocusLeftId(i > 0 ? pBtns[i - 1].getId() : pBtns[i].getId());
            pBtns[i].setNextFocusRightId(i + 1 < pBtns.length ? pBtns[i + 1].getId() : pBtns[i].getId());
            pBtns[i].setNextFocusUpId(i < 3 ? bM1.getId() : bP1.getId());
            pBtns[i].setNextFocusDownId(bOk.getId());
        }
        bCancel.setNextFocusUpId(pBtns[0].getId()); bCancel.setNextFocusRightId(bOk.getId()); bCancel.setNextFocusLeftId(bCancel.getId()); bCancel.setNextFocusDownId(bCancel.getId());
        bOk.setNextFocusUpId(pBtns[pBtns.length - 1].getId()); bOk.setNextFocusLeftId(bCancel.getId()); bOk.setNextFocusRightId(bOk.getId()); bOk.setNextFocusDownId(bOk.getId());

        outer.addView(box, new FrameLayout.LayoutParams(dp(560), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.show();
        bP1.post(bP1::requestFocus);
    }

    private TextView makeAutoTogglePill() {
        TextView tv = label("", 12f, 700, Color.WHITE);
        tv.setPadding(dp(14), dp(9), dp(14), dp(9));
        tv.setSingleLine(true);
        tv.setFocusable(true);
        tv.setClickable(true);
        Runnable syncUi = () -> {
            boolean on = PopupDurations.autoSwitchChannel(this);
            tv.setText(on ? "Auto-Pindah: ON" : "Auto-Pindah: OFF");
            styleAutoToggle(tv, on, tv.isFocused());
        };
        syncUi.run();
        tv.setOnFocusChangeListener((v, f) -> {
            styleAutoToggle(tv, PopupDurations.autoSwitchChannel(this), f);
            v.animate().scaleX(f ? 1.04f : 1f).scaleY(f ? 1.04f : 1f).setDuration(120).start();
        });
        tv.setOnClickListener(v -> {
            boolean next = !PopupDurations.autoSwitchChannel(this);
            PopupDurations.setAutoSwitchChannel(this, next);
            ShowReminders.setAutoSwitchAll(this, next);
            syncUi.run();
            refreshList();
            Toast.makeText(this, next
                    ? "Auto-Pindah Channel saat tayang: AKTIF"
                    : "Auto-Pindah Channel dimatikan (popup saja)", Toast.LENGTH_SHORT).show();
        });
        return tv;
    }

    private void styleAutoToggle(TextView tv, boolean on, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            tv.setTextColor(on ? 0xFF065F46 : 0xFF0A0D14);
        } else if (on) {
            bg.setColor(0x3334D399);
            bg.setStroke(dp(1), 0x804ADE80);
            tv.setTextColor(0xFF86EFAC);
        } else {
            bg.setColor(0x1FFFFFFF);
            bg.setStroke(dp(1), 0x33FFFFFF);
            tv.setTextColor(0xCCFFFFFF);
        }
        tv.setBackground(bg);
    }

    private void styleRow(LinearLayout row, TextView title, TextView ch, TextView hint, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(15));
        if (focused) {
            bg.setColor(0xF0FFFFFF);
            title.setTextColor(0xFF0A0D14);
            ch.setTextColor(0xB30A0D14);
            hint.setTextColor(0xFF0284C7);
        } else {
            bg.setColor(0x1CFFFFFF);
            bg.setStroke(dp(1), 0x26FFFFFF);
            title.setTextColor(Color.WHITE);
            ch.setTextColor(0xB3FFFFFF);
            hint.setTextColor(0x80FFFFFF);
        }
        row.setBackground(bg);
    }

    private void saveFromInput() {
        String txt = inputBox.getText() == null ? "" : inputBox.getText().toString().trim();
        if (txt.isEmpty()) return;
        if (addReminder(txt)) {
            inputBox.setText("");
        }
    }

    private boolean addReminder(String raw) {
        ShowReminders.Item added = ShowReminders.addFromText(this, raw);
        if (added == null) {
            Toast.makeText(this, "Jam tidak terbaca. Contoh: \"19:30 Terikat Janji di RCTI\" atau \"10 menit lagi\"", Toast.LENGTH_LONG).show();
            return false;
        }
        String ch = added.channel.isEmpty() ? "" : " di " + added.channel;
        Toast.makeText(this, "Pengingat disetel: " + added.timeLabel + " (" + ShowReminders.dayLabel(added.triggerMs) + ") · " + added.title + ch, Toast.LENGTH_LONG).show();
        refreshList();
        return true;
    }

    private void previewPopup() {
        List<ShowReminders.Item> items = ShowReminders.loadAll(this);
        String title = items.isEmpty() ? "Sinetron Terikat Janji" : items.get(0).title;
        String channel = items.isEmpty() ? "RCTI" : (items.get(0).channel.isEmpty() ? "RCTI" : items.get(0).channel);
        String time = items.isEmpty() ? "19:30" : items.get(0).timeLabel;
        ShowReminderOverlayService.show(this, title, channel, time, true);
        finish();
    }

    private void launchVoice() {
        try {
            String lang = getIntent() != null ? getIntent().getStringExtra(EXTRA_VOICE_LANG) : null;
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            if (lang != null && !lang.isEmpty() && !"auto".equals(lang)) {
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
            } else {
                i.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"id-ID", "en-US"});
            }
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Contoh: Jam 7.30 malam sinetron Terikat Janji di RCTI");
            startActivityForResult(i, VOICE_REQ);
        } catch (Throwable t) {
            Toast.makeText(this, "Input suara tidak tersedia, ketik jadwal di kolom teks", Toast.LENGTH_SHORT).show();
            inputBox.requestFocus();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == VOICE_REQ && resultCode == RESULT_OK && data != null) {
            ArrayList<String> res = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (res != null && !res.isEmpty()) {
                String spoken = res.get(0).trim();
                if (!spoken.isEmpty()) addReminder(spoken);
            }
        }
    }

    private void styleInput(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        bg.setColor(focused ? 0x2EFFFFFF : 0x1AFFFFFF);
        bg.setStroke(dp(1), focused ? 0xCC7DD3FC : 0x33FFFFFF);
        inputBox.setBackground(bg);
    }

    private View makeChip(String text, Runnable onClick) {
        TextView tv = label(text, 11f, 500, 0xE6FFFFFF);
        tv.setSingleLine(true);
        Marquee.apply(tv);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setBackground(pillBg(false));
        tv.setOnFocusChangeListener((v, f) -> {
            tv.setBackground(pillBg(f));
            tv.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
            v.animate().scaleX(f ? 1.03f : 1f).scaleY(f ? 1.03f : 1f).setDuration(120).start();
        });
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private View makeActionPill(String text, int iconRes, Runnable onClick) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(15), dp(9), dp(15), dp(9));
        pill.setFocusable(true);
        pill.setClickable(true);

        ImageView iv = null;
        if (iconRes != 0) {
            iv = new ImageView(this);
            iv.setImageResource(iconRes);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(16), dp(16));
            ilp.rightMargin = dp(7);
            pill.addView(iv, ilp);
        }
        TextView tv = label(text, 12.5f, 600, Color.WHITE);
        tv.setSingleLine(true);
        pill.addView(tv);

        final ImageView finalIv = iv;
        pill.setBackground(pillBg(false));
        if (finalIv != null) finalIv.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        pill.setOnFocusChangeListener((v, f) -> {
            pill.setBackground(pillBg(f));
            tv.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
            if (finalIv != null) finalIv.setImageTintList(ColorStateList.valueOf(f ? 0xFF0A0D14 : Color.WHITE));
            v.animate().scaleX(f ? 1.04f : 1f).scaleY(f ? 1.04f : 1f).setDuration(120).start();
        });
        pill.setOnClickListener(v -> onClick.run());
        return pill;
    }

    private GradientDrawable pillBg(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF2FFFFFF);
        } else {
            bg.setColor(0x1FFFFFFF);
            bg.setStroke(dp(1), 0x33FFFFFF);
        }
        return bg;
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(font(weight));
        return tv;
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
}
