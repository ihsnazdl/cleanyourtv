package com.gathin.tvhome;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Instant TV Internet Speed Test & Ping dialog (pure Java, zero external libraries).
 * Measures median HTTPS latency (ms) and timed download speed (Mbps), then shows a streaming verdict.
 */
final class SpeedTestDialog {
    private static final String[] PING_URLS = {
            "https://1.1.1.1/cdn-cgi/trace",
            "https://connectivitycheck.gstatic.com/generate_204"
    };
    private static final String[] DOWNLOAD_URLS = {
            "https://speed.cloudflare.com/__down?bytes=10000000",
            "https://proof.ovh.net/files/10Mb.dat",
            "https://ash-speed.hetzner.com/10MB.bin"
    };

    static void show(Activity act) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        float d = act.getResources().getDisplayMetrics().density;
        Handler main = new Handler(Looper.getMainLooper());
        AtomicBoolean cancelled = new AtomicBoolean(false);

        Dialog dlg = new Dialog(act);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LiquidGlassWidgetLayout card = new LiquidGlassWidgetLayout(act);
        card.setLiquidAccent(0x2438BDF8, 0x104ADE80, 0.25f);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(d, 28), dp(d, 22), dp(d, 28), dp(d, 22));

        // Dark frosted backing behind the Light Liquid Glass sheen for crisp contrast over any wallpaper
        LinearLayout outer = new LinearLayout(act);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        GradientDrawable outerBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xF20D1524, 0xF5090E18});
        outerBg.setCornerRadius(dp(d, 22));
        outerBg.setStroke(dp(d, 1.2f), 0x45FFFFFF);
        outer.setBackground(outerBg);
        outer.addView(card, new LinearLayout.LayoutParams(dp(d, 440), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView eyebrow = label(act, "SPEED TEST · KONEKSI TV", 10.5f, 600, 0xFF7DD3FC);
        eyebrow.setLetterSpacing(0.18f);
        card.addView(eyebrow);

        TextView speedNum = label(act, "--.-", 46f, 300, Color.WHITE);
        speedNum.setIncludeFontPadding(false);
        speedNum.setPadding(0, dp(d, 8), 0, 0);
        card.addView(speedNum);

        TextView speedUnit = label(act, "Mbps · Download", 12.5f, 500, 0xCCFFFFFF);
        card.addView(speedUnit);

        // Progress bar
        ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 8));
        blp.topMargin = dp(d, 14);
        blp.bottomMargin = dp(d, 14);
        bar.setLayoutParams(blp);
        card.addView(bar);

        // Metrics row: Ping | Status
        LinearLayout metrics = new LinearLayout(act);
        metrics.setOrientation(LinearLayout.HORIZONTAL);
        metrics.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.bottomMargin = dp(d, 12);
        metrics.setLayoutParams(mlp);

        TextView pingBox = makeMetricPill(act, d, "PING\n-- ms");
        TextView dataBox = makeMetricPill(act, d, "TERUNDUH\n0.0 MB");
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p1.rightMargin = dp(d, 6);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p2.leftMargin = dp(d, 6);
        metrics.addView(pingBox, p1);
        metrics.addView(dataBox, p2);
        card.addView(metrics);

        TextView verdict = label(act, "Mengukur latensi (ping)...", 12.5f, 600, 0xFFE2E8F0);
        verdict.setGravity(Gravity.CENTER);
        verdict.setPadding(dp(d, 12), dp(d, 7), dp(d, 12), dp(d, 7));
        GradientDrawable vbg = new GradientDrawable();
        vbg.setCornerRadius(dp(d, 12));
        vbg.setColor(0x22FFFFFF);
        verdict.setBackground(vbg);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.bottomMargin = dp(d, 16);
        card.addView(verdict, vlp);

        // Action Buttons
        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        btnRow.setClipChildren(false);
        btnRow.setClipToPadding(false);
        btnRow.setPadding(dp(d, 4), dp(d, 4), dp(d, 4), dp(d, 4));

        final Runnable[] runner = new Runnable[1];
        TextView btnAgain = makeBtn(act, d, "↻ Tes Ulang", () -> {
            if (runner[0] != null) runner[0].run();
        });
        TextView btnClose = makeBtn(act, d, "Tutup", dlg::dismiss);

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = dp(d, 6);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b2.leftMargin = dp(d, 6);
        btnRow.addView(btnAgain, b1);
        btnRow.addView(btnClose, b2);
        card.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        runner[0] = () -> {
            cancelled.set(false);
            btnAgain.setEnabled(false);
            btnAgain.setAlpha(0.55f);
            speedNum.setText("--.-");
            bar.setProgress(5);
            pingBox.setText("PING\nMengukur...");
            dataBox.setText("TERUNDUH\n0.0 MB");
            verdict.setText("Mengukur latensi (ping)...");
            verdict.setTextColor(0xFFE2E8F0);

            new Thread(() -> {
                long pingMs = measureMedianPing(cancelled);
                if (cancelled.get()) return;
                main.post(() -> {
                    pingBox.setText("PING\n" + (pingMs >= 0 ? pingMs + " ms" : "N/A"));
                    bar.setProgress(20);
                    verdict.setText("Mengukur kecepatan unduh...");
                });

                double[] dlRes = measureDownload(cancelled, (mbps, mbRead, pct) -> main.post(() -> {
                    if (cancelled.get()) return;
                    speedNum.setText(String.format(Locale.US, "%.1f", mbps));
                    dataBox.setText(String.format(Locale.US, "TERUNDUH\n%.1f MB", mbRead));
                    bar.setProgress(20 + Math.round(pct * 0.8f));
                }));
                if (cancelled.get()) return;

                double finalMbps = dlRes[0];
                double finalMb = dlRes[1];
                main.post(() -> {
                    btnAgain.setEnabled(true);
                    btnAgain.setAlpha(1f);
                    bar.setProgress(100);
                    if (finalMbps <= 0) {
                        speedNum.setText("0.0");
                        verdict.setText("Gagal terhubung · Periksa jaringan Wi-Fi TV");
                        verdict.setTextColor(0xFFFCA5A5);
                        return;
                    }
                    speedNum.setText(String.format(Locale.US, "%.1f", finalMbps));
                    dataBox.setText(String.format(Locale.US, "TERUNDUH\n%.1f MB", finalMb));
                    if (finalMbps >= 25.0) {
                        verdict.setText("✓ Sangat Lancar · Siap 4K HDR & Live TV");
                        verdict.setTextColor(0xFF4ADE80);
                    } else if (finalMbps >= 10.0) {
                        verdict.setText("✓ Lancar · Siap Streaming Full HD 1080p");
                        verdict.setTextColor(0xFF7DD3FC);
                    } else if (finalMbps >= 4.0) {
                        verdict.setText("• Cukup · Nyaman untuk HD 720p");
                        verdict.setTextColor(0xFFFDE047);
                    } else {
                        verdict.setText("⚠ Lambat · Coba cek sinyal Wi-Fi / Router");
                        verdict.setTextColor(0xFFFCA5A5);
                    }
                });
            }, "tvhome-speedtest").start();
        };

        dlg.setOnDismissListener(di -> cancelled.set(true));
        dlg.setContentView(outer);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        dlg.show();
        btnClose.post(btnClose::requestFocus);
        runner[0].run();
    }

    private interface DlProgress {
        void onTick(double mbps, double mbRead, int pct);
    }

    private static long measureMedianPing(AtomicBoolean cancelled) {
        for (String u : PING_URLS) {
            long[] samples = new long[4];
            int count = 0;
            for (int i = 0; i < 5 && !cancelled.get(); i++) {
                HttpURLConnection c = null;
                try {
                    long t0 = SystemClock.elapsedRealtime();
                    c = (HttpURLConnection) new URL(u).openConnection();
                    c.setRequestMethod("GET");
                    c.setConnectTimeout(4000);
                    c.setReadTimeout(4000);
                    c.setUseCaches(false);
                    c.setRequestProperty("Cache-Control", "no-cache");
                    int code = c.getResponseCode();
                    long dt = SystemClock.elapsedRealtime() - t0;
                    if (code >= 200 && code < 400 && i > 0) {
                        samples[count++] = Math.max(1, dt);
                    }
                } catch (Throwable ignored) {
                    break;
                } finally {
                    if (c != null) c.disconnect();
                }
            }
            if (count > 0) {
                long[] valid = Arrays.copyOf(samples, count);
                Arrays.sort(valid);
                return valid[valid.length / 2];
            }
        }
        return -1;
    }

    private static double[] measureDownload(AtomicBoolean cancelled, DlProgress cb) {
        final long MAX_DURATION_MS = 4800L;
        final long TARGET_BYTES = 10_000_000L;
        for (String u : DOWNLOAD_URLS) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(u).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(6000);
                c.setUseCaches(false);
                c.setRequestProperty("User-Agent", "CleanYourTV-SpeedTest/1.0");
                if (c.getResponseCode() != 200) continue;
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[32768];
                    long totalBytes = 0;
                    long startMs = SystemClock.elapsedRealtime();
                    long lastUiMs = startMs;
                    int n;
                    while (!cancelled.get() && (n = in.read(buf)) > 0) {
                        totalBytes += n;
                        long now = SystemClock.elapsedRealtime();
                        long elapsed = now - startMs;
                        if (now - lastUiMs >= 150 && elapsed > 80) {
                            double mbps = (totalBytes * 8.0) / (elapsed * 1000.0);
                            double mb = totalBytes / (1024.0 * 1024.0);
                            int pct = (int) Math.min(99, Math.max(
                                    (elapsed * 100L) / MAX_DURATION_MS,
                                    (totalBytes * 100L) / TARGET_BYTES));
                            cb.onTick(mbps, mb, pct);
                            lastUiMs = now;
                        }
                        if (elapsed >= MAX_DURATION_MS || totalBytes >= TARGET_BYTES) break;
                    }
                    long elapsed = Math.max(1, SystemClock.elapsedRealtime() - startMs);
                    if (totalBytes > 0) {
                        double mbps = (totalBytes * 8.0) / (elapsed * 1000.0);
                        double mb = totalBytes / (1024.0 * 1024.0);
                        return new double[]{mbps, mb};
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return new double[]{0.0, 0.0};
    }

    private static TextView makeMetricPill(Activity act, float d, String text) {
        TextView tv = label(act, text, 12.5f, 600, Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(d, 10), dp(d, 9), dp(d, 10), dp(d, 9));
        tv.setLineSpacing(dp(d, 3), 1f);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(d, 14));
        bg.setColor(0x1EFFFFFF);
        bg.setStroke(dp(d, 1), 0x2EFFFFFF);
        tv.setBackground(bg);
        return tv;
    }

    private static TextView makeBtn(Activity act, float d, String text, Runnable onClick) {
        TextView b = label(act, text, 13f, 600, Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(d, 14), dp(d, 10), dp(d, 14), dp(d, 10));
        b.setFocusable(true);
        b.setClickable(true);
        styleBtn(b, d, false);
        b.setOnFocusChangeListener((v, f) -> {
            styleBtn(b, d, f);
            float s = f ? 1.04f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(110).start();
        });
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private static void styleBtn(TextView b, float d, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(d, 99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            b.setTextColor(0xFF0A0D14);
        } else {
            bg.setColor(0x26FFFFFF);
            bg.setStroke(dp(d, 1), 0x3DFFFFFF);
            b.setTextColor(Color.WHITE);
        }
        b.setBackground(bg);
    }

    private static TextView label(Activity act, String text, float sp, int weight, int color) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        try {
            Typeface base = act.getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {
        }
        return tv;
    }

    private static int dp(float d, float v) {
        return Math.round(v * d);
    }
}
