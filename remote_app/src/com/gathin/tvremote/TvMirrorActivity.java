package com.gathin.tvremote;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * TV -> HP Live Screencast with Zank Remote-style direct touch, swipe, long-press,
 * floating quick D-pad/navigation controls, TV screenshot, and hardware phone volume keys.
 */
public class TvMirrorActivity extends Activity {
    static final String EXTRA_HOST = "host";
    static final String EXTRA_HW_VOL = "hw_vol";
    static final String EXTRA_SS_MODE = "ss_mode";

    private static final int BG = 0xFF070A10;
    private static final int SURF = 0xE6111827;
    private static final int SURF2 = 0xFF1E293B;
    private static final int LINE = 0xFF334155;
    private static final int INK = 0xFFF8FAFC;
    private static final int MUTED = 0xFF94A3B8;
    private static final int AMBER = 0xFFF59E0B;
    private static final int AMBER_DIM = 0x33F59E0B;

    private final Handler main = new Handler(Looper.getMainLooper());
    private HttpBridge http;
    private boolean hwVolOn = true;
    private String ssMode = "hp";

    private ImageView tvStage;
    private View touchDot;
    private TextView statusPill;
    private TextView qualBtn;
    private LinearLayout ctrlBar;
    private LinearLayout dpadOverlay;
    private boolean highQuality;
    private boolean dpadVisible;
    private boolean controlsVisible = true;
    private volatile boolean polling;
    private Thread pollThread;
    private Bitmap currentBmp;
    private int tvW = 1920;
    private int tvH = 1080;

    private float downX, downY;
    private float downNx, downNy;
    private long downTs;
    private boolean downValid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        String host = getIntent().getStringExtra(EXTRA_HOST);
        hwVolOn = getIntent().getBooleanExtra(EXTRA_HW_VOL, true);
        String sm = getIntent().getStringExtra(EXTRA_SS_MODE);
        if (sm != null && !sm.isEmpty()) ssMode = sm;

        http = new HttpBridge();
        if (host != null && !host.isEmpty()) http.setHost(host);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        tvStage = new ImageView(this);
        tvStage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        tvStage.setBackgroundColor(Color.BLACK);
        tvStage.setOnTouchListener(this::handleStageTouch);
        root.addView(tvStage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtle amber touch indicator dot
        touchDot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(0x55F59E0B);
        dotBg.setStroke(dp(2), AMBER);
        touchDot.setBackground(dotBg);
        touchDot.setVisibility(View.GONE);
        root.addView(touchDot, new FrameLayout.LayoutParams(dp(34), dp(34)));

        // Top overlay strip
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(10), dp(12), dp(10));

        statusPill = label("Menyambungkan layar TV...", 12f, Typeface.BOLD, INK);
        statusPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        statusPill.setBackground(round(SURF, dp(16), LINE, dp(1)));
        topBar.addView(statusPill);

        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        qualBtn = pill("Cepat", SURF, LINE, INK, 11.5f);
        qualBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        qualBtn.setOnClickListener(v -> {
            haptic(v);
            highQuality = !highQuality;
            qualBtn.setText(highQuality ? "HD" : "Cepat");
            qualBtn.setTextColor(highQuality ? AMBER : INK);
        });
        topBar.addView(qualBtn);

        TextView toggleUiBtn = pill("Panel", SURF, LINE, INK, 11.5f);
        toggleUiBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        toggleUiBtn.setOnClickListener(v -> {
            haptic(v);
            controlsVisible = !controlsVisible;
            if (ctrlBar != null) ctrlBar.setVisibility(controlsVisible ? View.VISIBLE : View.GONE);
            if (!controlsVisible && dpadOverlay != null) {
                dpadVisible = false;
                dpadOverlay.setVisibility(View.GONE);
            }
        });
        LinearLayout.LayoutParams tulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tulp.setMarginStart(dp(6));
        topBar.addView(toggleUiBtn, tulp);

        TextView closeBtn = pill("Tutup", SURF, 0x88EF4444, 0xFFFCA5A5, 11.5f);
        closeBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        closeBtn.setOnClickListener(v -> { haptic(v); finish(); });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMarginStart(dp(6));
        topBar.addView(closeBtn, clp);

        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Collapsible D-pad floating overlay
        dpadOverlay = buildFloatingDpad();
        dpadOverlay.setVisibility(View.GONE);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        dlp.bottomMargin = dp(68);
        dlp.rightMargin = dp(12);
        root.addView(dpadOverlay, dlp);

        // Bottom control bar (Back, Home, OK, D-Pad, Vol-, Vol+, SS)
        ctrlBar = new LinearLayout(this);
        ctrlBar.setOrientation(LinearLayout.HORIZONTAL);
        ctrlBar.setGravity(Gravity.CENTER_VERTICAL);
        ctrlBar.setPadding(dp(8), dp(8), dp(8), dp(10));
        ctrlBar.setBackgroundColor(SURF);

        String[] lbls = {"Kembali", "Home", "OK", "D-Pad", "Vol−", "Vol+", "SS"};
        for (int i = 0; i < lbls.length; i++) {
            final int fi = i;
            TextView b = pill(lbls[i], i == 2 ? AMBER_DIM : SURF2, i == 2 ? AMBER : LINE, i == 2 ? AMBER : INK, 11.5f);
            b.setOnClickListener(v -> {
                haptic(v);
                switch (fi) {
                    case 0: sendTvKey(KeyEvent.KEYCODE_BACK, "BACK"); break;
                    case 1: sendTvKey(KeyEvent.KEYCODE_HOME, "HOME"); break;
                    case 2: sendTvKey(KeyEvent.KEYCODE_DPAD_CENTER, "OK"); break;
                    case 3:
                        dpadVisible = !dpadVisible;
                        dpadOverlay.setVisibility(dpadVisible ? View.VISIBLE : View.GONE);
                        break;
                    case 4: sendVolume("down"); break;
                    case 5: sendVolume("up"); break;
                    case 6: takeQuickScreenshot(); break;
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), 1f);
            if (i > 0) lp.setMarginStart(dp(5));
            ctrlBar.addView(b, lp);
        }
        root.addView(ctrlBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        setContentView(root);
    }

    private LinearLayout buildFloatingDpad() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(10), dp(10), dp(10), dp(10));
        box.setBackground(round(SURF, dp(16), LINE, dp(1)));

        LinearLayout r1 = new LinearLayout(this);
        r1.setGravity(Gravity.CENTER);
        r1.addView(dpKey("▲", KeyEvent.KEYCODE_DPAD_UP, "UP"));
        box.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        r2.setGravity(Gravity.CENTER);
        r2.addView(dpKey("◀", KeyEvent.KEYCODE_DPAD_LEFT, "LEFT"));
        TextView ok = dpKey("OK", KeyEvent.KEYCODE_DPAD_CENTER, "OK");
        ok.setTextColor(AMBER);
        r2.addView(ok);
        r2.addView(dpKey("▶", KeyEvent.KEYCODE_DPAD_RIGHT, "RIGHT"));
        box.addView(r2);

        LinearLayout r3 = new LinearLayout(this);
        r3.setGravity(Gravity.CENTER);
        r3.addView(dpKey("▼", KeyEvent.KEYCODE_DPAD_DOWN, "DOWN"));
        box.addView(r3);
        return box;
    }

    private TextView dpKey(String txt, int kc, String sc) {
        TextView t = pill(txt, SURF2, LINE, INK, 14f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(42));
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> { haptic(v); sendTvKey(kc, sc); });
        return t;
    }

    private boolean handleStageTouch(View v, MotionEvent ev) {
        RectF imgRect = computeDisplayedImageRect();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                downTs = System.currentTimeMillis();
                downValid = imgRect != null && imgRect.width() > 10f && imgRect.height() > 10f
                        && imgRect.contains(downX, downY);
                if (downValid) {
                    downNx = (downX - imgRect.left) / imgRect.width();
                    downNy = (downY - imgRect.top) / imgRect.height();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!downValid || imgRect == null) return true;
                float upX = ev.getX();
                float upY = ev.getY();
                float dist = (float) Math.hypot(upX - downX, upY - downY);
                long dur = System.currentTimeMillis() - downTs;
                float upNx = Math.max(0f, Math.min(1f, (upX - imgRect.left) / imgRect.width()));
                float upNy = Math.max(0f, Math.min(1f, (upY - imgRect.top) / imgRect.height()));
                showTouchPulse(upX, upY);
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (dist > dp(18)) {
                    http.postScreenTouch("swipe", downNx, downNy, upNx, upNy,
                            (int) Math.max(120L, Math.min(600L, dur)));
                } else if (dur >= 520L) {
                    http.postScreenTouch("longpress", downNx, downNy, downNx, downNy, 650);
                } else {
                    http.postScreenTouch("tap", downNx, downNy, downNx, downNy, 60);
                }
                downValid = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                downValid = false;
                return true;
        }
        return false;
    }

    private RectF computeDisplayedImageRect() {
        Drawable d = tvStage != null ? tvStage.getDrawable() : null;
        if (d == null) return null;
        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return null;
        RectF r = new RectF(0, 0, dw, dh);
        Matrix m = tvStage.getImageMatrix();
        if (m != null) m.mapRect(r);
        return r;
    }

    private void showTouchPulse(float x, float y) {
        if (touchDot == null) return;
        touchDot.animate().cancel();
        touchDot.setX(x - dp(17));
        touchDot.setY(y - dp(17));
        touchDot.setScaleX(0.6f);
        touchDot.setScaleY(0.6f);
        touchDot.setAlpha(1f);
        touchDot.setVisibility(View.VISIBLE);
        touchDot.animate().scaleX(1.35f).scaleY(1.35f).alpha(0f).setDuration(280L)
                .withEndAction(() -> touchDot.setVisibility(View.GONE)).start();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (hwVolOn && (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                sendVolume(kc == KeyEvent.KEYCODE_VOLUME_UP ? "up" : "down");
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void sendVolume(String dir) {
        AtvRemoteClient atv = AtvRemoteClient.active();
        int kc = "up".equals(dir) ? KeyEvent.KEYCODE_VOLUME_UP : KeyEvent.KEYCODE_VOLUME_DOWN;
        if (atv != null && atv.sendKey(kc)) return;
        http.post("/api/volume", "dir=" + dir, null);
    }

    private void sendTvKey(int kc, String sc) {
        AtvRemoteClient atv = AtvRemoteClient.active();
        if (atv != null && atv.sendKey(kc)) return;
        http.postKey(sc, null);
    }

    private void takeQuickScreenshot() {
        Toast.makeText(this, "Mengambil screenshot TV...", Toast.LENGTH_SHORT).show();
        http.downloadBinary("/api/screenshot?save=" + HttpBridge.enc(ssMode), (ok, bytes, ct, hdrs, msg) -> {
            if (!ok) {
                main.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
                return;
            }
            if (ct != null && ct.toLowerCase(Locale.ROOT).contains("image/png") && bytes != null && bytes.length > 64) {
                String fn = hdrs.get("x-file-name");
                if (fn == null || fn.isEmpty()) fn = "CleanYourTV_" + System.currentTimeMillis() + ".png";
                boolean savedStb = "1".equals(hdrs.get("x-saved-stb"));
                boolean savedHp = savePngToPhone(this, bytes, fn);
                String toast = savedHp
                        ? (savedStb ? "Screenshot tersimpan di HP & STB!" : "Screenshot tersimpan di Galeri HP")
                        : "Gagal menyimpan ke Galeri HP";
                main.post(() -> Toast.makeText(this, toast, Toast.LENGTH_SHORT).show());
            } else {
                main.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
            }
        });
    }

    static boolean savePngToPhone(Context ctx, byte[] png, String filename) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CleanYourTV");
                Uri uri = ctx.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return false;
                try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
                    if (os == null) return false;
                    os.write(png);
                    os.flush();
                }
                return true;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_PICTURES), "CleanYourTV");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, filename);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(png);
                    fos.flush();
                }
                MediaScannerConnection.scanFile(ctx, new String[]{f.getAbsolutePath()}, new String[]{"image/png"}, null);
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        startPolling();
    }

    @Override
    protected void onPause() {
        stopPolling();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopPolling();
        if (tvStage != null) tvStage.setImageDrawable(null);
        if (currentBmp != null && !currentBmp.isRecycled()) {
            currentBmp.recycle();
            currentBmp = null;
        }
        if (http != null) http.destroy();
        super.onDestroy();
    }

    private void startPolling() {
        if (polling) return;
        polling = true;
        pollThread = new Thread(() -> {
            int okFrames = 0;
            while (polling) {
                long t0 = System.currentTimeMillis();
                int reqW = highQuality ? 960 : 640;
                int reqQ = highQuality ? 78 : 56;
                HttpBridge.ScreenFrame f = http.fetchScreenFrameSync(reqW, reqQ);
                if (!polling) {
                    if (f.bitmap != null && !f.bitmap.isRecycled()) f.bitmap.recycle();
                    break;
                }
                if (f.bitmap != null) {
                    tvW = f.tvWidth;
                    tvH = f.tvHeight;
                    okFrames++;
                    final long dt = Math.max(1L, System.currentTimeMillis() - t0);
                    final int fCount = okFrames;
                    main.post(() -> {
                        if (!polling || tvStage == null) {
                            if (!f.bitmap.isRecycled()) f.bitmap.recycle();
                            return;
                        }
                        Bitmap old = currentBmp;
                        currentBmp = f.bitmap;
                        tvStage.setImageBitmap(f.bitmap);
                        if (old != null && old != f.bitmap && !old.isRecycled()) old.recycle();
                        if (fCount == 1 || (fCount % 3 == 0)) {
                            int fps = (int) Math.max(1, Math.min(30, Math.round(1000.0 / Math.max(33L, dt))));
                            statusPill.setText("TV Live · " + fps + " FPS (" + dt + " ms)");
                            statusPill.setTextColor(0xFF4ADE80);
                        }
                    });
                    long sleep = dt < 45L ? (45L - dt) : 12L;
                    try { Thread.sleep(sleep); } catch (InterruptedException ie) { break; }
                } else {
                    final String err = f.error == null ? "Menunggu layar TV..." : f.error;
                    main.post(() -> {
                        if (statusPill != null) {
                            statusPill.setText(err);
                            statusPill.setTextColor(AMBER);
                        }
                    });
                    try { Thread.sleep(700L); } catch (InterruptedException ie) { break; }
                }
            }
        }, "tvremote-mirror");
        pollThread.setDaemon(true);
        pollThread.start();
    }

    private void stopPolling() {
        polling = false;
        Thread t = pollThread;
        pollThread = null;
        if (t != null) t.interrupt();
    }

    private TextView label(String s, float sp, int style, int col) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.SANS_SERIF, style);
        t.setTextColor(col);
        return t;
    }

    private TextView pill(String txt, int fill, int stroke, int col, float sp) {
        TextView t = label(txt, sp, Typeface.BOLD, col);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33F59E0B),
                round(fill, dp(10), stroke, dp(1)), round(Color.WHITE, dp(10), 0, 0)));
        return t;
    }

    private GradientDrawable round(int fill, int rad, int stroke, int sw) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(rad);
        if (sw > 0) d.setStroke(sw, stroke);
        return d;
    }

    private void haptic(View v) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
