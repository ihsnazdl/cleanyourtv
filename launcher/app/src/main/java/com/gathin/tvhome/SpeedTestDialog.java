package com.gathin.tvhome;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SweepGradient;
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
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ookla Speedtest-style TV Network Diagnostics dialog (pure Java, zero cache, zero external libs).
 * Features:
 * 1. Smooth custom semicircular speedometer gauge with animated needle & logarithmic scale (0..500 Mbps)
 * 2. Multi-probe Latency phase: Median Ping (ms) + Jitter (ms)
 * 3. Sustained multi-stream Download phase (~6.5s, warmup discarded, rolling sliding-window Mbps)
 * 4. Sustained Upload phase (~5.5s, fixed-length streaming POSTs, warmup discarded, rolling Mbps)
 */
final class SpeedTestDialog {
    private static final String[] PING_URLS = {
            "https://1.1.1.1/cdn-cgi/trace",
            "https://connectivitycheck.gstatic.com/generate_204"
    };
    private static final String[] DOWNLOAD_URLS = {
            "https://speed.cloudflare.com/__down?bytes=25000000",
            "https://proof.ovh.net/files/10Mb.dat",
            "https://ash-speed.hetzner.com/10MB.bin"
    };
    private static final String[] UPLOAD_URLS = {
            "https://speed.cloudflare.com/__up",
            "https://httpbin.org/post"
    };

    private static final int PHASE_IDLE = 0;
    private static final int PHASE_PING = 1;
    private static final int PHASE_DOWN = 2;
    private static final int PHASE_UP = 3;
    private static final int PHASE_DONE = 4;

    private static final double[] GAUGE_TICKS = {0, 5, 10, 25, 50, 100, 250, 500};

    private static final class SpeedGaugeView extends View {
        private final float d;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint needlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bigValPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint unitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint phasePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arcRect = new RectF();

        private float targetFrac = 0f;
        private float displayFrac = 0f;
        private String centerValue = "--.-";
        private String centerUnit = "Mbps";
        private String phaseText = "SIAP";
        private int accentStart = 0xFF22D3EE;
        private int accentEnd = 0xFF38BDF8;
        private boolean animating = false;

        private final Runnable frameTick = new Runnable() {
            @Override
            public void run() {
                float diff = targetFrac - displayFrac;
                if (Math.abs(diff) < 0.002f) {
                    displayFrac = targetFrac;
                    animating = false;
                    invalidate();
                    return;
                }
                displayFrac += diff * 0.18f;
                invalidate();
                postOnAnimation(this);
            }
        };

        SpeedGaugeView(Context ctx, float density, Typeface tfLight, Typeface tfBold) {
            super(ctx);
            this.d = density;

            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(11f * d);
            trackPaint.setStrokeCap(Paint.Cap.ROUND);
            trackPaint.setColor(0x28FFFFFF);

            activePaint.setStyle(Paint.Style.STROKE);
            activePaint.setStrokeWidth(11f * d);
            activePaint.setStrokeCap(Paint.Cap.ROUND);

            glowPaint.setStyle(Paint.Style.STROKE);
            glowPaint.setStrokeWidth(18f * d);
            glowPaint.setStrokeCap(Paint.Cap.ROUND);

            tickPaint.setStyle(Paint.Style.STROKE);
            tickPaint.setStrokeWidth(1.5f * d);
            tickPaint.setColor(0x55FFFFFF);

            tickTextPaint.setColor(0x99FFFFFF);
            tickTextPaint.setTextSize(9.5f * d);
            tickTextPaint.setTextAlign(Paint.Align.CENTER);
            if (tfBold != null) tickTextPaint.setTypeface(tfBold);

            needlePaint.setStyle(Paint.Style.FILL);
            needlePaint.setColor(Color.WHITE);

            hubPaint.setStyle(Paint.Style.FILL);
            hubPaint.setColor(0xFFFFFFFF);

            bigValPaint.setColor(Color.WHITE);
            bigValPaint.setTextSize(38f * d);
            bigValPaint.setTextAlign(Paint.Align.CENTER);
            if (tfLight != null) bigValPaint.setTypeface(tfLight);

            unitPaint.setColor(0xCCFFFFFF);
            unitPaint.setTextSize(12f * d);
            unitPaint.setTextAlign(Paint.Align.CENTER);
            if (tfBold != null) unitPaint.setTypeface(tfBold);

            phasePaint.setColor(0xFF38BDF8);
            phasePaint.setTextSize(10.5f * d);
            phasePaint.setTextAlign(Paint.Align.CENTER);
            phasePaint.setLetterSpacing(0.14f);
            if (tfBold != null) phasePaint.setTypeface(tfBold);
        }

        void setReading(int phase, double mbps, String customCenter, String unit, String phaseLbl) {
            if (phase == PHASE_PING) {
                accentStart = 0xFFFBBF24;
                accentEnd = 0xFF38BDF8;
                targetFrac = (float) Math.max(0.05, Math.min(0.95, mbps));
            } else if (phase == PHASE_DOWN) {
                accentStart = 0xFF06B6D4;
                accentEnd = 0xFF38BDF8;
                targetFrac = mbpsToFraction(mbps);
            } else if (phase == PHASE_UP) {
                accentStart = 0xFF8B5CF6;
                accentEnd = 0xFFC084FC;
                targetFrac = mbpsToFraction(mbps);
            } else if (phase == PHASE_DONE) {
                accentStart = 0xFF10B981;
                accentEnd = 0xFF4ADE80;
                targetFrac = mbpsToFraction(mbps);
            } else {
                accentStart = 0xFF38BDF8;
                accentEnd = 0xFF7DD3FC;
                targetFrac = 0f;
            }
            centerValue = customCenter;
            centerUnit = unit;
            phaseText = phaseLbl;
            phasePaint.setColor(accentEnd);
            if (!animating) {
                animating = true;
                postOnAnimation(frameTick);
            } else {
                invalidate();
            }
        }

        private static float mbpsToFraction(double mbps) {
            if (mbps <= 0.0) return 0f;
            int n = GAUGE_TICKS.length;
            if (mbps >= GAUGE_TICKS[n - 1]) return 1f;
            for (int i = 0; i < n - 1; i++) {
                double a = GAUGE_TICKS[i];
                double b = GAUGE_TICKS[i + 1];
                if (mbps >= a && mbps <= b) {
                    float seg = 1f / (n - 1);
                    float local = (float) ((mbps - a) / (b - a));
                    return i * seg + local * seg;
                }
            }
            return 1f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;

            float cx = w * 0.5f;
            float radius = Math.min(w * 0.41f, h * 0.50f);
            float cy = h * 0.56f;

            arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius);

            // Background 240-deg arc (150 deg to 390 deg)
            canvas.drawArc(arcRect, 150f, 240f, false, trackPaint);

            // Scale tick labels around outer rim
            int n = GAUGE_TICKS.length;
            for (int i = 0; i < n; i++) {
                float frac = i / (float) (n - 1);
                double deg = 150.0 + frac * 240.0;
                double rad = Math.toRadians(deg);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);

                float rIn = radius - 12f * d;
                float rOut = radius - 7f * d;
                canvas.drawLine(cx + cos * rIn, cy + sin * rIn, cx + cos * rOut, cy + sin * rOut, tickPaint);

                float rTxt = radius - 22f * d;
                String lbl = String.valueOf((int) GAUGE_TICKS[i]);
                canvas.drawText(lbl, cx + cos * rTxt, cy + sin * rTxt + 3.5f * d, tickTextPaint);
            }

            // Active sweep arc + glow
            float sweep = Math.max(0f, Math.min(240f, displayFrac * 240f));
            if (sweep > 0.5f) {
                glowPaint.setColor((accentEnd & 0x00FFFFFF) | 0x30000000);
                canvas.drawArc(arcRect, 150f, sweep, false, glowPaint);

                activePaint.setColor(accentEnd);
                canvas.drawArc(arcRect, 150f, sweep, false, activePaint);

                // Glowing tip indicator dot at end of arc
                double tipRad = Math.toRadians(150.0 + sweep);
                float tipX = cx + (float) Math.cos(tipRad) * radius;
                float tipY = cy + (float) Math.sin(tipRad) * radius;
                hubPaint.setColor(Color.WHITE);
                canvas.drawCircle(tipX, tipY, 5.5f * d, hubPaint);
            }

            // Center readout (Ookla layout)
            canvas.drawText(phaseText, cx, cy - 28f * d, phasePaint);
            canvas.drawText(centerValue, cx, cy + 12f * d, bigValPaint);
            canvas.drawText(centerUnit, cx, cy + 31f * d, unitPaint);
        }
    }

    static Dialog show(Activity act) {
        return show(act, null);
    }

    static Dialog show(Activity act, Runnable onDismiss) {
        if (act == null || act.isFinishing() || act.isDestroyed()) return null;
        float d = act.getResources().getDisplayMetrics().density;
        Handler main = new Handler(Looper.getMainLooper());
        AtomicBoolean cancelled = new AtomicBoolean(false);

        Dialog dlg = new Dialog(act);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LiquidGlassWidgetLayout card = new LiquidGlassWidgetLayout(act);
        card.setLiquidAccent(0x2638BDF8, 0x16A855F7, 0.25f);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(dp(d, 26), dp(d, 18), dp(d, 26), dp(d, 18));

        LinearLayout outer = new LinearLayout(act);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setBackground(GlassTheme.modalPanelDrawable(act, dp(d, 24)));
        outer.addView(card, new LinearLayout.LayoutParams(dp(d, 610), ViewGroup.LayoutParams.WRAP_CONTENT));

        // Header
        LinearLayout hdr = new LinearLayout(act);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView eyebrow = label(act, LauncherLocale.pick(act,
                "UJI KECEPATAN · KONEKSI INTERNET TV",
                "SPEED TEST · TV INTERNET CONNECTION"), 10.5f, 700, 0xFF7DD3FC);
        eyebrow.setLetterSpacing(0.16f);
        eyebrow.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hdr.addView(eyebrow);
        TextView serverTag = label(act, "Server: Cloudflare Edge", 10f, 500, 0x99FFFFFF);
        hdr.addView(serverTag);
        card.addView(hdr, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Live ISP / Provider badge row
        TextView ispLine = label(act, "ISP: Mendeteksi penyedia jaringan...", 11.5f, 600, 0xE6FFFFFF);
        ispLine.setSingleLine(true);
        Marquee.apply(ispLine);
        ispLine.setPadding(dp(d, 11), dp(d, 5), dp(d, 11), dp(d, 5));
        GradientDrawable ispBg = new GradientDrawable();
        ispBg.setCornerRadius(dp(d, 10));
        ispBg.setColor(0x18FFFFFF);
        ispBg.setStroke(dp(d, 1), 0x2BFFFFFF);
        ispLine.setBackground(ispBg);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(d, 6);
        ilp.bottomMargin = dp(d, 2);
        card.addView(ispLine, ilp);

        // Ookla-style Speedometer Gauge
        Typeface tfLight = loadFont(act, 300);
        Typeface tfBold = loadFont(act, 700);
        SpeedGaugeView gauge = new SpeedGaugeView(act, d, tfLight, tfBold);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 198));
        glp.topMargin = dp(d, 2);
        glp.bottomMargin = dp(d, 4);
        card.addView(gauge, glp);

        // 5-Column Ookla Metrics Row: PING | JITTER | UNDUH | UNGGAH | DATA TERPAKAI
        LinearLayout metrics = new LinearLayout(act);
        metrics.setOrientation(LinearLayout.HORIZONTAL);
        metrics.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.bottomMargin = dp(d, 12);
        metrics.setLayoutParams(mlp);

        TextView[] pingVal = new TextView[1];
        TextView[] jitterVal = new TextView[1];
        TextView[] downVal = new TextView[1];
        TextView[] upVal = new TextView[1];
        TextView[] dataVal = new TextView[1];

        View mPing = makeMetricCard(act, d, "PING", "-- ms", 0xFFFBBF24, pingVal);
        View mJitter = makeMetricCard(act, d, "JITTER", "-- ms", 0xFF94A3B8, jitterVal);
        View mDown = makeMetricCard(act, d, "↓ UNDUH", "--.-", 0xFF38BDF8, downVal);
        View mUp = makeMetricCard(act, d, "↑ UNGGAH", "--.-", 0xFFC084FC, upVal);
        View mData = makeMetricCard(act, d, "DATA TES", "0.0 MB", 0xFF34D399, dataVal);

        addMetric(metrics, mPing, d, 0);
        addMetric(metrics, mJitter, d, 6);
        addMetric(metrics, mDown, d, 6);
        addMetric(metrics, mUp, d, 6);
        addMetric(metrics, mData, d, 6);
        card.addView(metrics);

        // Live Phase / Verdict Banner
        TextView verdict = label(act, "Mempersiapkan pengujian jaringan...", 12f, 600, 0xFFE2E8F0);
        verdict.setGravity(Gravity.CENTER);
        verdict.setPadding(dp(d, 12), dp(d, 8), dp(d, 12), dp(d, 8));
        GradientDrawable vbg = new GradientDrawable();
        vbg.setCornerRadius(dp(d, 12));
        vbg.setColor(0x1EFFFFFF);
        verdict.setBackground(vbg);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.bottomMargin = dp(d, 12);
        card.addView(verdict, vlp);

        // Action Buttons (padded & unclipped so 1.04x focus scale never clips)
        LinearLayout btnRow = new LinearLayout(act);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        btnRow.setClipChildren(false);
        btnRow.setClipToPadding(false);
        btnRow.setPadding(dp(d, 6), dp(d, 6), dp(d, 6), dp(d, 6));

        final Runnable[] runner = new Runnable[1];
        TextView btnAgain = makeBtn(act, d, LauncherLocale.pick(act, "↻ Tes Ulang", "↻ Test Again"), () -> {
            if (runner[0] != null) runner[0].run();
        });
        TextView btnClose = makeBtn(act, d, LauncherLocale.pick(act, "Tutup", "Close"), dlg::dismiss);

        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b1.rightMargin = dp(d, 8);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        b2.leftMargin = dp(d, 8);
        btnRow.addView(btnAgain, b1);
        btnRow.addView(btnClose, b2);
        card.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        runner[0] = () -> {
            cancelled.set(false);
            btnAgain.setEnabled(false);
            btnAgain.setAlpha(0.50f);
            pingVal[0].setText("-- ms");
            jitterVal[0].setText("-- ms");
            downVal[0].setText("--.-");
            upVal[0].setText("--.-");
            dataVal[0].setText("0.0 MB");
            gauge.setReading(PHASE_PING, 0.08, "--", "ms", "MENGUKUR LATENSI");
            verdict.setText(LauncherLocale.pick(act,
                    "Tahap 1/3 · Mengukur latensi (Ping & Jitter)...",
                    "Step 1/3 · Measuring latency (Ping & Jitter)..."));
            verdict.setTextColor(0xFFFDE68A);

            new Thread(() -> {
                // Parallel ISP detection (zero cache, non-blocking)
                new Thread(() -> {
                    String ispInfo = fetchIspSummary();
                    if (!cancelled.get()) {
                        main.post(() -> {
                            if (!cancelled.get()) {
                                ispLine.setText(ispInfo != null && !ispInfo.isEmpty()
                                        ? ispInfo : "ISP: Tidak terdeteksi (Jaringan lokal)");
                            }
                        });
                    }
                }, "tvhome-st-isp").start();

                // Phase 1: Ping & Jitter (~2.0-2.5s)
                long[] lat = measurePingAndJitter(cancelled, (curPing, curJitter, stepFrac) -> main.post(() -> {
                    if (cancelled.get()) return;
                    if (curPing >= 0) pingVal[0].setText(curPing + " ms");
                    if (curJitter >= 0) jitterVal[0].setText(curJitter + " ms");
                    gauge.setReading(PHASE_PING, stepFrac,
                            curPing >= 0 ? String.valueOf(curPing) : "--",
                            "ms · Ping", "TAHAP 1/3 · LATENSI");
                }));
                if (cancelled.get()) return;
                long finalPing = lat[0];
                long finalJitter = lat[1];

                main.post(() -> {
                    pingVal[0].setText(finalPing >= 0 ? finalPing + " ms" : "N/A");
                    jitterVal[0].setText(finalJitter >= 0 ? finalJitter + " ms" : "N/A");
                    gauge.setReading(PHASE_DOWN, 0.0, "0.0", "Mbps · Download", "TAHAP 2/3 · UNDUH");
                    verdict.setText(LauncherLocale.pick(act,
                            "Tahap 2/3 · Mengukur kecepatan unduh (stabil ~6.5 detik)...",
                            "Step 2/3 · Measuring download speed (~6.5 sec)..."));
                    verdict.setTextColor(0xFF7DD3FC);
                });

                // Phase 2: Sustained Download (~6.5s)
                double[] dlRes = measureSustainedDownload(cancelled, (liveMbps, mbRead) -> main.post(() -> {
                    if (cancelled.get()) return;
                    String s = fmtMbps(liveMbps);
                    downVal[0].setText(s + " Mbps");
                    dataVal[0].setText(String.format(Locale.US, "%.1f MB", mbRead));
                    gauge.setReading(PHASE_DOWN, liveMbps, s, "Mbps · Download", "TAHAP 2/3 · UNDUH");
                    verdict.setText(String.format(Locale.US,
                            "Tahap 2/3 · Mengunduh stabil... (%.1f MB terpakai)", mbRead));
                }));
                if (cancelled.get()) return;
                double finalDown = dlRes[0];
                final double downMb = dlRes[1];

                main.post(() -> {
                    downVal[0].setText(finalDown > 0 ? fmtMbps(finalDown) + " Mbps" : "0.0 Mbps");
                    dataVal[0].setText(String.format(Locale.US, "%.1f MB", downMb));
                    gauge.setReading(PHASE_UP, 0.0, "0.0", "Mbps · Upload", "TAHAP 3/3 · UNGGAH");
                    verdict.setText(LauncherLocale.pick(act,
                            "Tahap 3/3 · Mengukur kecepatan unggah (stabil ~5.5 detik)...",
                            "Step 3/3 · Measuring upload speed (~5.5 sec)..."));
                    verdict.setTextColor(0xFFD8B4FE);
                });

                // Phase 3: Sustained Upload (~5.5s)
                double[] ulRes = measureSustainedUpload(cancelled, (liveMbps, mbSent) -> main.post(() -> {
                    if (cancelled.get()) return;
                    String s = fmtMbps(liveMbps);
                    upVal[0].setText(s + " Mbps");
                    dataVal[0].setText(String.format(Locale.US, "%.1f MB", downMb + mbSent));
                    gauge.setReading(PHASE_UP, liveMbps, s, "Mbps · Upload", "TAHAP 3/3 · UNGGAH");
                    verdict.setText(String.format(Locale.US,
                            "Tahap 3/3 · Mengunggah stabil... (total %.1f MB terpakai)", downMb + mbSent));
                }));
                if (cancelled.get()) return;
                double finalUp = ulRes[0];
                final double totalMb = downMb + ulRes[1];

                main.post(() -> {
                    btnAgain.setEnabled(true);
                    btnAgain.setAlpha(1f);
                    dataVal[0].setText(String.format(Locale.US, "%.1f MB", totalMb));
                    if (finalDown <= 0 && finalUp <= 0) {
                        gauge.setReading(PHASE_IDLE, 0.0, "0.0", "Mbps", "GAGAL");
                        verdict.setText(LauncherLocale.pick(act,
                                "Gagal terhubung · Periksa jaringan Wi-Fi / LAN TV",
                                "Connection failed · Check TV Wi-Fi / LAN network"));
                        verdict.setTextColor(0xFFFCA5A5);
                        return;
                    }
                    downVal[0].setText(fmtMbps(finalDown) + " Mbps");
                    upVal[0].setText(finalUp > 0 ? fmtMbps(finalUp) + " Mbps" : "N/A");
                    gauge.setReading(PHASE_DONE, finalDown, fmtMbps(finalDown),
                            "Mbps ↓ · " + (finalUp > 0 ? fmtMbps(finalUp) + " ↑" : "-- ↑"),
                            "HASIL SELESAI");

                    String pingNote = finalPing >= 0
                            ? (finalPing <= 35 ? "Latensi responsif" : (finalPing <= 80 ? "Latensi normal" : "Latensi tinggi"))
                            : "";
                    String dataNote = String.format(Locale.US, "Data %.1f MB", totalMb);
                    if (finalDown >= 25.0) {
                        verdict.setText("✓ Sangat Lancar · Siap 4K HDR & Live TV · " + dataNote + (pingNote.isEmpty() ? "" : " · " + pingNote));
                        verdict.setTextColor(0xFF4ADE80);
                    } else if (finalDown >= 10.0) {
                        verdict.setText("✓ Lancar · Siap Full HD 1080p · " + dataNote + (pingNote.isEmpty() ? "" : " · " + pingNote));
                        verdict.setTextColor(0xFF7DD3FC);
                    } else if (finalDown >= 4.0) {
                        verdict.setText("• Cukup · Nyaman HD 720p · " + dataNote + (pingNote.isEmpty() ? "" : " · " + pingNote));
                        verdict.setTextColor(0xFFFDE047);
                    } else {
                        verdict.setText("⚠ Lambat · Cek sinyal Wi-Fi / router · " + dataNote);
                        verdict.setTextColor(0xFFFCA5A5);
                    }
                });
            }, "tvhome-speedtest-ookla").start();
        };

        dlg.setOnDismissListener(di -> {
            cancelled.set(true);
            if (onDismiss != null) onDismiss.run();
        });
        GlassTheme.enhanceLightReadability(outer);
        dlg.setContentView(outer);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            dlg.getWindow().setDimAmount(0.62f);
        }
        dlg.show();
        btnClose.post(btnClose::requestFocus);
        runner[0].run();
        return dlg;
    }

    private interface PingProgress {
        void onProbe(long pingMs, long jitterMs, double stepFrac);
    }

    private interface TransferProgress {
        void onTick(double mbps, double mbTransferred);
    }

    private static long[] measurePingAndJitter(AtomicBoolean cancelled, PingProgress cb) {
        final int PROBES = 8; // probe 0 is TCP/TLS warmup; probes 1..7 measured
        for (String u : PING_URLS) {
            long[] samples = new long[PROBES];
            int count = 0;
            for (int i = 0; i < PROBES && !cancelled.get(); i++) {
                HttpURLConnection c = null;
                try {
                    long t0 = SystemClock.elapsedRealtime();
                    c = (HttpURLConnection) new URL(u).openConnection();
                    c.setRequestMethod("GET");
                    c.setConnectTimeout(3500);
                    c.setReadTimeout(3500);
                    c.setUseCaches(false);
                    c.setRequestProperty("Cache-Control", "no-cache");
                    c.setRequestProperty("Connection", "keep-alive");
                    int code = c.getResponseCode();
                    try (InputStream in = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream()) {
                        if (in != null) {
                            byte[] sink = new byte[512];
                            while (in.read(sink) > 0) { /* drain for connection reuse */ }
                        }
                    } catch (Throwable ignored) {}
                    long dt = Math.max(1L, SystemClock.elapsedRealtime() - t0);
                    if (code >= 200 && code < 400 && i > 0) {
                        samples[count++] = dt;
                        long curMed = medianOf(samples, count);
                        long curJit = jitterOf(samples, count);
                        cb.onProbe(curMed, curJit, (i / (double) (PROBES - 1)));
                    }
                    if (!cancelled.get() && i + 1 < PROBES) {
                        SystemClock.sleep(140L);
                    }
                } catch (Throwable ignored) {
                    break;
                } finally {
                    if (c != null) c.disconnect();
                }
            }
            if (count > 0) {
                return new long[]{medianOf(samples, count), jitterOf(samples, count)};
            }
        }
        return new long[]{-1L, -1L};
    }

    private static long medianOf(long[] arr, int n) {
        if (n <= 0) return -1L;
        long[] copy = Arrays.copyOf(arr, n);
        Arrays.sort(copy);
        return copy[n / 2];
    }

    private static long jitterOf(long[] arr, int n) {
        if (n < 2) return 0L;
        long sum = 0L;
        for (int i = 1; i < n; i++) {
            sum += Math.abs(arr[i] - arr[i - 1]);
        }
        return Math.round(sum / (double) (n - 1));
    }

    private static double[] measureSustainedDownload(AtomicBoolean cancelled, TransferProgress cb) {
        final long TOTAL_MS = 6500L;
        final long WARMUP_MS = 650L;
        final int STREAMS = 2;

        // Pick first reachable download endpoint
        String activeUrl = DOWNLOAD_URLS[0];
        for (String u : DOWNLOAD_URLS) {
            HttpURLConnection probe = null;
            try {
                probe = (HttpURLConnection) new URL(u).openConnection();
                probe.setRequestMethod("HEAD");
                probe.setConnectTimeout(3500);
                probe.setReadTimeout(3500);
                int code = probe.getResponseCode();
                if (code >= 200 && code < 400) {
                    activeUrl = u;
                    break;
                }
            } catch (Throwable ignored) {
            } finally {
                if (probe != null) probe.disconnect();
            }
        }

        final String urlToUse = activeUrl;
        final AtomicLong totalBytes = new AtomicLong(0L);
        final AtomicLong postWarmupBytes = new AtomicLong(0L);
        final AtomicBoolean stopWorkers = new AtomicBoolean(false);
        final long startMs = SystemClock.elapsedRealtime();
        final CountDownLatch latch = new CountDownLatch(STREAMS);

        for (int s = 0; s < STREAMS; s++) {
            final int sid = s;
            new Thread(() -> {
                byte[] buf = new byte[32768];
                try {
                    while (!cancelled.get() && !stopWorkers.get()) {
                        HttpURLConnection c = null;
                        try {
                            c = (HttpURLConnection) new URL(urlToUse).openConnection();
                            c.setConnectTimeout(4500);
                            c.setReadTimeout(5000);
                            c.setUseCaches(false);
                            c.setRequestProperty("User-Agent", "CleanYourTV-SpeedTest/2.0");
                            if (c.getResponseCode() != 200) break;
                            try (InputStream in = c.getInputStream()) {
                                int n;
                                while (!cancelled.get() && !stopWorkers.get() && (n = in.read(buf)) > 0) {
                                    totalBytes.addAndGet(n);
                                    if (SystemClock.elapsedRealtime() - startMs >= WARMUP_MS) {
                                        postWarmupBytes.addAndGet(n);
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                            break;
                        } finally {
                            if (c != null) c.disconnect();
                        }
                    }
                } finally {
                    latch.countDown();
                }
            }, "tvhome-st-dl-" + sid).start();
        }

        // Sliding window sampler every 110ms for Ookla-smooth gauge movement
        long[] winTime = new long[14];
        long[] winBytes = new long[14];
        int winCount = 0;
        double smoothMbps = 0.0;

        while (!cancelled.get()) {
            SystemClock.sleep(110L);
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - startMs;
            long curTotal = totalBytes.get();

            if (winCount < winTime.length) {
                winTime[winCount] = now;
                winBytes[winCount] = curTotal;
                winCount++;
            } else {
                System.arraycopy(winTime, 1, winTime, 0, winTime.length - 1);
                System.arraycopy(winBytes, 1, winBytes, 0, winBytes.length - 1);
                winTime[winTime.length - 1] = now;
                winBytes[winBytes.length - 1] = curTotal;
            }

            long dt = winCount > 1 ? Math.max(1L, winTime[winCount - 1] - winTime[0]) : Math.max(1L, elapsed);
            long db = winCount > 1 ? Math.max(0L, winBytes[winCount - 1] - winBytes[0]) : curTotal;
            double instMbps = (db * 8.0) / (dt * 1000.0);
            smoothMbps = smoothMbps <= 0.01 ? instMbps : (smoothMbps * 0.60 + instMbps * 0.40);

            cb.onTick(smoothMbps, curTotal / (1024.0 * 1024.0));
            if (elapsed >= TOTAL_MS) break;
        }

        stopWorkers.set(true);
        try { latch.await(800L, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Throwable ignored) {}

        long endMs = SystemClock.elapsedRealtime();
        long measuredMs = Math.max(1L, (endMs - startMs) - WARMUP_MS);
        long measuredBytes = postWarmupBytes.get();
        double finalMbps = measuredBytes > 0
                ? (measuredBytes * 8.0) / (measuredMs * 1000.0)
                : (totalBytes.get() * 8.0) / (Math.max(1L, endMs - startMs) * 1000.0);
        return new double[]{finalMbps, totalBytes.get() / (1024.0 * 1024.0)};
    }

    private static double[] measureSustainedUpload(AtomicBoolean cancelled, TransferProgress cb) {
        final long TOTAL_MS = 5600L;
        final long WARMUP_MS = 550L;
        final int CHUNK_SIZE = 262_144; // 256 KB reusable payload (low RAM on 2GB STB)
        final int STREAMS = 2;

        final byte[] payload = new byte[CHUNK_SIZE];
        new Random(42L).nextBytes(payload);

        final AtomicLong totalBytes = new AtomicLong(0L);
        final AtomicLong postWarmupBytes = new AtomicLong(0L);
        final AtomicBoolean stopWorkers = new AtomicBoolean(false);
        final long startMs = SystemClock.elapsedRealtime();
        final CountDownLatch latch = new CountDownLatch(STREAMS);

        for (int s = 0; s < STREAMS; s++) {
            final int sid = s;
            new Thread(() -> {
                int urlIdx = 0;
                try {
                    while (!cancelled.get() && !stopWorkers.get() && urlIdx < UPLOAD_URLS.length) {
                        HttpURLConnection c = null;
                        try {
                            c = (HttpURLConnection) new URL(UPLOAD_URLS[urlIdx]).openConnection();
                            c.setRequestMethod("POST");
                            c.setDoOutput(true);
                            c.setConnectTimeout(4000);
                            c.setReadTimeout(5000);
                            c.setUseCaches(false);
                            c.setFixedLengthStreamingMode(CHUNK_SIZE);
                            c.setRequestProperty("Content-Type", "application/octet-stream");
                            c.setRequestProperty("Connection", "keep-alive");

                            int sent = 0;
                            final int step = 16384;
                            try (OutputStream out = c.getOutputStream()) {
                                while (sent < CHUNK_SIZE && !cancelled.get() && !stopWorkers.get()) {
                                    int n = Math.min(step, CHUNK_SIZE - sent);
                                    out.write(payload, sent, n);
                                    sent += n;
                                    totalBytes.addAndGet(n);
                                    if (SystemClock.elapsedRealtime() - startMs >= WARMUP_MS) {
                                        postWarmupBytes.addAndGet(n);
                                    }
                                }
                                out.flush();
                            }
                            if (!cancelled.get() && !stopWorkers.get()) {
                                int code = c.getResponseCode();
                                try (InputStream in = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream()) {
                                    if (in != null) {
                                        byte[] sink = new byte[1024];
                                        while (in.read(sink) > 0) { /* drain */ }
                                    }
                                } catch (Throwable ignored) {}
                                if (code < 200 || code >= 400) {
                                    urlIdx++;
                                }
                            }
                        } catch (Throwable ignored) {
                            urlIdx++;
                        } finally {
                            if (c != null) c.disconnect();
                        }
                    }
                } finally {
                    latch.countDown();
                }
            }, "tvhome-st-ul-" + sid).start();
        }

        long[] winTime = new long[14];
        long[] winBytes = new long[14];
        int winCount = 0;
        double smoothMbps = 0.0;

        while (!cancelled.get()) {
            SystemClock.sleep(110L);
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - startMs;
            long curTotal = totalBytes.get();

            if (winCount < winTime.length) {
                winTime[winCount] = now;
                winBytes[winCount] = curTotal;
                winCount++;
            } else {
                System.arraycopy(winTime, 1, winTime, 0, winTime.length - 1);
                System.arraycopy(winBytes, 1, winBytes, 0, winBytes.length - 1);
                winTime[winTime.length - 1] = now;
                winBytes[winBytes.length - 1] = curTotal;
            }

            long dt = winCount > 1 ? Math.max(1L, winTime[winCount - 1] - winTime[0]) : Math.max(1L, elapsed);
            long db = winCount > 1 ? Math.max(0L, winBytes[winCount - 1] - winBytes[0]) : curTotal;
            double instMbps = (db * 8.0) / (dt * 1000.0);
            smoothMbps = smoothMbps <= 0.01 ? instMbps : (smoothMbps * 0.62 + instMbps * 0.38);

            cb.onTick(smoothMbps, curTotal / (1024.0 * 1024.0));
            if (elapsed >= TOTAL_MS) break;
        }

        stopWorkers.set(true);
        try { latch.await(800L, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Throwable ignored) {}

        long endMs = SystemClock.elapsedRealtime();
        long measuredMs = Math.max(1L, (endMs - startMs) - WARMUP_MS);
        long measuredBytes = postWarmupBytes.get();
        double finalMbps = measuredBytes > 0
                ? (measuredBytes * 8.0) / (measuredMs * 1000.0)
                : (totalBytes.get() * 8.0) / (Math.max(1L, endMs - startMs) * 1000.0);
        return new double[]{finalMbps, totalBytes.get() / (1024.0 * 1024.0)};
    }

    private static String fmtMbps(double v) {
        if (v >= 100.0) return String.format(Locale.US, "%.0f", v);
        return String.format(Locale.US, "%.1f", Math.max(0.0, v));
    }

    private static String fetchIspSummary() {
        // 1. Primary HTTPS endpoint: ipwho.is (returns ISP, org, ASN, city, country)
        String s = readUrl("https://ipwho.is/", 3800);
        if (s != null) {
            try {
                JSONObject o = new JSONObject(s);
                if (o.optBoolean("success", false)) {
                    JSONObject conn = o.optJSONObject("connection");
                    String isp = conn != null ? conn.optString("isp", "").trim() : "";
                    if (isp.isEmpty() && conn != null) isp = conn.optString("org", "").trim();
                    int asn = conn != null ? conn.optInt("asn", 0) : 0;
                    String city = o.optString("city", "").trim();
                    String country = o.optString("country", "").trim();
                    if (!isp.isEmpty()) {
                        StringBuilder sb = new StringBuilder("ISP: ").append(isp);
                        if (asn > 0) sb.append(" (AS").append(asn).append(")");
                        if (!city.isEmpty()) sb.append("  ·  ").append(city);
                        else if (!country.isEmpty()) sb.append("  ·  ").append(country);
                        return sb.toString();
                    }
                }
            } catch (Throwable ignored) {}
        }
        // 2. Fallback endpoint: ip-api.com
        String s2 = readUrl("http://ip-api.com/json/?fields=status,isp,org,as,city,country", 3500);
        if (s2 != null) {
            try {
                JSONObject o = new JSONObject(s2);
                if ("success".equalsIgnoreCase(o.optString("status", ""))) {
                    String isp = o.optString("isp", "").trim();
                    if (isp.isEmpty()) isp = o.optString("org", "").trim();
                    String city = o.optString("city", "").trim();
                    if (!isp.isEmpty()) {
                        return city.isEmpty() ? ("ISP: " + isp) : ("ISP: " + isp + "  ·  " + city);
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String readUrl(String urlStr, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", "CleanYourTV-SpeedTest/2.0");
            if (c.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static View makeMetricCard(Activity act, float d, String title, String val, int accent, TextView[] valOut) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(d, 8), dp(d, 9), dp(d, 8), dp(d, 9));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(d, 13));
        bg.setColor(0x1CFFFFFF);
        bg.setStroke(dp(d, 1), 0x2EFFFFFF);
        box.setBackground(bg);

        TextView t = label(act, title, 9.5f, 700, accent);
        t.setLetterSpacing(0.10f);
        t.setSingleLine(true);
        box.addView(t);

        TextView v = label(act, val, 13f, 700, Color.WHITE);
        v.setSingleLine(true);
        v.setPadding(0, dp(d, 3), 0, 0);
        box.addView(v);
        valOut[0] = v;
        return box;
    }

    private static void addMetric(LinearLayout row, View item, float d, int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (leftMarginDp > 0) lp.leftMargin = dp(d, leftMarginDp);
        row.addView(item, lp);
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

    private static Typeface loadFont(Activity act, int weight) {
        try {
            Typeface base = act.getResources().getFont(R.font.google_sans_flex);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            return weight >= 600 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
        }
    }

    private static TextView label(Activity act, String text, float sp, int weight, int color) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(loadFont(act, weight));
        return tv;
    }

    private static int dp(float d, float v) {
        return Math.round(v * d);
    }
}
