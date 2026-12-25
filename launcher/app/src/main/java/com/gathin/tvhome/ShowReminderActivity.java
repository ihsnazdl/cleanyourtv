package com.gathin.tvhome;

import android.app.Activity;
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

    private float density;
    private ScrollView listScroll;
    private LinearLayout listContainer;
    private TextView countBadge;
    private EditText inputBox;
    private View btnVoice;
    private View btnSave;
    private View btnTest;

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
        layout.setPadding(dp(26), dp(22), dp(26), dp(20));

        // 1. Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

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

        TextView tvTitle = label("Pengingat Tayangan TV", 20f, 600, Color.WHITE);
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

        TextView tvSub = label("Ucapkan atau ketik jadwal acara · Popup otomatis muncul di kanan bawah saat waktu tiba", 11.5f, 400, 0xA6FFFFFF);
        tvSub.setPadding(0, dp(2), 0, 0);
        titleCol.addView(tvSub);
        header.addView(titleCol);

        btnTest = makeActionPill("Tes Popup", R.drawable.ic_bell, this::previewPopup);
        header.addView(btnTest);

        layout.addView(header);

        // Divider
        View div = new View(this);
        div.setBackgroundColor(0x1EFFFFFF);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.setMargins(0, dp(14), 0, dp(12));
        layout.addView(div, dlp);

        // 2. Scheduled reminders list
        listScroll = new ScrollView(this);
        listScroll.setVerticalScrollBarEnabled(true);
        listScroll.setFocusable(false);
        layout.addView(listScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(dp(2), dp(2), dp(6), dp(8));
        listScroll.addView(listContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Example quick chips
        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chlp.setMargins(0, dp(8), 0, dp(10));
        String[] examples = {
                "19:30 Sinetron Terikat Janji di RCTI",
                "20:00 Live Bola di Indosiar",
                "10 menit lagi tayangan di Trans TV"
        };
        for (int i = 0; i < examples.length; i++) {
            final String ex = examples[i];
            View chip = makeChip(ex, () -> addReminder(ex));
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) itemLp.leftMargin = dp(8);
            chipsRow.addView(chip, itemLp);
        }
        layout.addView(chipsRow, chlp);

        // 4. Bottom Input bar: Voice + EditText + Save
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        btnVoice = makeActionPill("Bicara", R.drawable.ic_mic, this::launchVoice);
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

        btnSave = makeActionPill("Simpan", R.drawable.ic_bell, this::saveFromInput);
        bar.addView(btnSave, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));

        layout.addView(bar);

        card.addView(layout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(card, new FrameLayout.LayoutParams(dp(780), dp(486), Gravity.CENTER));
        setContentView(root);

        refreshList();
        btnVoice.post(btnVoice::requestFocus);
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
        tvTitle.setSingleLine(true);
        info.addView(tvTitle);

        TextView tvCh = label(it.channel.isEmpty() ? "Pengingat TV" : "Saluran: " + it.channel, 11.5f, 400, 0xB3FFFFFF);
        tvCh.setSingleLine(true);
        tvCh.setPadding(0, dp(2), 0, 0);
        info.addView(tvCh);
        row.addView(info);

        TextView delHint = label("OK: Hapus", 11f, 500, 0x80FFFFFF);
        row.addView(delHint);

        styleRow(row, tvTitle, tvCh, delHint, false);
        row.setOnFocusChangeListener((v, f) -> {
            styleRow(row, tvTitle, tvCh, delHint, f);
            v.animate().scaleX(f ? 1.015f : 1f).scaleY(f ? 1.015f : 1f).setDuration(120).start();
        });
        row.setOnClickListener(v -> {
            ShowReminders.remove(this, it.id);
            Toast.makeText(this, "Pengingat \"" + it.title + "\" dihapus", Toast.LENGTH_SHORT).show();
            refreshList();
            btnVoice.post(btnVoice::requestFocus);
        });
        return row;
    }

    private void styleRow(LinearLayout row, TextView title, TextView ch, TextView hint, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(15));
        if (focused) {
            bg.setColor(0xF0FFFFFF);
            title.setTextColor(0xFF0A0D14);
            ch.setTextColor(0xB30A0D14);
            hint.setTextColor(0xFFDC2626);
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
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID");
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
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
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
