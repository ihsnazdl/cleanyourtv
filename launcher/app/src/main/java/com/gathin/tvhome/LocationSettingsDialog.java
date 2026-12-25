package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.widget.Toast;

import java.util.Locale;

/**
 * Clean TV dialog to switch between Automatic (STB GPS/Network Location) and Manual City,
 * immediately syncing Weather, 5-Day Forecast, Prayer Times, and BMKG Quake distance.
 */
final class LocationSettingsDialog {
    private static final String[][] PRESETS = {
            {"Pematangsiantar", "Sumatera Utara", "2.9595", "99.0687"},
            {"Medan", "Sumatera Utara", "3.5952", "98.6722"},
            {"Jakarta", "DKI Jakarta", "-6.2088", "106.8456"},
            {"Bandung", "Jawa Barat", "-6.9175", "107.6191"},
            {"Surabaya", "Jawa Timur", "-7.2575", "112.7521"},
            {"Yogyakarta", "DI Yogyakarta", "-7.7956", "110.3695"},
            {"Semarang", "Jawa Tengah", "-6.9667", "110.4167"},
            {"Palembang", "Sumatera Selatan", "-2.9761", "104.7754"},
            {"Pekanbaru", "Riau", "0.5071", "101.4478"},
            {"Padang", "Sumatera Barat", "-0.9471", "100.4172"},
            {"Banda Aceh", "Aceh", "5.5483", "95.3238"},
            {"Makassar", "Sulawesi Selatan", "-5.1477", "119.4327"},
            {"Denpasar", "Bali", "-8.6705", "115.2126"},
            {"Batam", "Kepulauan Riau", "1.0456", "104.0305"}
    };

    static void show(Activity act, Runnable onUpdated) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        DeviceLocation.Info cur = DeviceLocation.get(act);
        String status = String.format(Locale.US, "%s (%s · %.3f, %.3f)",
                cur.displayPlace(), cur.modeLabel(), cur.lat, cur.lon);

        String[] items = {
                (cur.auto ? "✓ " : "") + "Otomatis (Deteksi GPS / Lokasi STB)",
                "Cari & Ketik Nama Kota Manual...",
                "Pilih dari Daftar Kota Indonesia..."
        };

        new AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Lokasi TV · " + cur.city)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        Toast.makeText(act, "Mendeteksi lokasi STB otomatis...", Toast.LENGTH_SHORT).show();
                        DeviceLocation.refreshAuto(act, (info, ok, msg) -> {
                            Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                            if (onUpdated != null) onUpdated.run();
                        });
                    } else if (which == 1) {
                        showManualInput(act, onUpdated);
                    } else if (which == 2) {
                        showPresetPicker(act, onUpdated);
                    }
                })
                .setNeutralButton(status, null)
                .setNegativeButton("Tutup", null)
                .show();
    }

    private static void showManualInput(Activity act, Runnable onUpdated) {
        EditText input = new EditText(act);
        input.setHint("Contoh: Pematangsiantar, Medan, Bandung...");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setText(DeviceLocation.get(act).city);
        input.setSelection(input.getText().length());

        new AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Setel Kota Manual")
                .setView(input)
                .setPositiveButton("Simpan", (d, w) -> {
                    String q = input.getText().toString().trim();
                    if (q.isEmpty()) return;
                    Toast.makeText(act, "Mencari " + q + "...", Toast.LENGTH_SHORT).show();
                    DeviceLocation.setManualCity(act, q, (info, ok, msg) -> {
                        Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                        if (ok && onUpdated != null) onUpdated.run();
                    });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private static void showPresetPicker(Activity act, Runnable onUpdated) {
        String[] labels = new String[PRESETS.length];
        for (int i = 0; i < PRESETS.length; i++) {
            labels[i] = PRESETS[i][0] + " · " + PRESETS[i][1];
        }
        new AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Pilih Kota Manual")
                .setItems(labels, (d, which) -> {
                    String[] p = PRESETS[which];
                    DeviceLocation.setManualPreset(act, p[0], p[1],
                            Double.parseDouble(p[2]), Double.parseDouble(p[3]),
                            (info, ok, msg) -> {
                                Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
                                if (onUpdated != null) onUpdated.run();
                            });
                })
                .setNegativeButton("Kembali", null)
                .show();
    }
}
