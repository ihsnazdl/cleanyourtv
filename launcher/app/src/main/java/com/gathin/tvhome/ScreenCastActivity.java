package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lightweight zero-disk-cache Phone -> TV Screencast receiver.
 * Keeps only the single latest JPEG frame in RAM (~30-70 KB) and recycles previous bitmaps
 * immediately so it stays fast and safe on 2 GB RAM Android TV boxes.
 */
public class ScreenCastActivity extends Activity {
    private static final long IDLE_TIMEOUT_MS = 18_000L;

    private static final AtomicReference<byte[]> LATEST_JPEG = new AtomicReference<>(null);
    private static final AtomicLong FRAME_SEQ = new AtomicLong(0L);
    private static final AtomicLong LAST_FRAME_MS = new AtomicLong(0L);
    private static final Object FRAME_MONITOR = new Object();
    private static volatile WeakReference<ScreenCastActivity> activeRef = new WeakReference<>(null);
    private static volatile boolean castRequested;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ImageView stageView;
    private TextView badgeView;
    private TextView waitView;
    private Bitmap currentBmp;
    private volatile boolean alive;
    private Thread decodeThread;
    private long lastRenderedSeq = -1L;

    private final Runnable hideBadge = () -> {
        if (badgeView != null) {
            badgeView.animate().alpha(0f).setDuration(350L).start();
        }
    };

    private final Runnable idleWatch = new Runnable() {
        @Override
        public void run() {
            if (!alive || isFinishing()) return;
            long last = LAST_FRAME_MS.get();
            if (last > 0L && (System.currentTimeMillis() - last) > IDLE_TIMEOUT_MS) {
                finish();
                return;
            }
            main.postDelayed(this, 2500L);
        }
    };

    static void startReceiver(Context ctx) {
        castRequested = true;
        LAST_FRAME_MS.set(System.currentTimeMillis());
        ScreenCastActivity cur = activeRef.get();
        if (cur != null && !cur.isFinishing() && !cur.isDestroyed()) return;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), ScreenCastActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            ctx.getApplicationContext().startActivity(i);
        } catch (Throwable ignored) {}
    }

    static void pushFrame(Context ctx, byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length < 32) return;
        castRequested = true;
        LATEST_JPEG.set(jpegBytes);
        LAST_FRAME_MS.set(System.currentTimeMillis());
        FRAME_SEQ.incrementAndGet();
        synchronized (FRAME_MONITOR) {
            FRAME_MONITOR.notifyAll();
        }
        ScreenCastActivity cur = activeRef.get();
        if (cur == null || cur.isFinishing() || cur.isDestroyed()) {
            startReceiver(ctx);
        }
    }

    static void stopReceiver() {
        castRequested = false;
        LATEST_JPEG.set(null);
        synchronized (FRAME_MONITOR) {
            FRAME_MONITOR.notifyAll();
        }
        ScreenCastActivity cur = activeRef.get();
        if (cur != null && !cur.isFinishing()) {
            cur.runOnUiThread(cur::finish);
        }
    }

    static boolean isActive() {
        ScreenCastActivity cur = activeRef.get();
        return cur != null && !cur.isFinishing() && !cur.isDestroyed();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        stageView = new ImageView(this);
        stageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        stageView.setBackgroundColor(Color.BLACK);
        root.addView(stageView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        waitView = new TextView(this);
        waitView.setText("Menunggu tampilan layar dari HP...");
        waitView.setTextColor(0xCCFFFFFF);
        waitView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        waitView.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        waitView.setGravity(Gravity.CENTER);
        root.addView(waitView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        float d = getResources().getDisplayMetrics().density;
        badgeView = new TextView(this);
        badgeView.setText("Screencast HP · Tekan BACK untuk keluar");
        badgeView.setTextColor(0xE6FFFFFF);
        badgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        badgeView.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        int ph = Math.round(14 * d), pv = Math.round(7 * d);
        badgeView.setPadding(ph, pv, ph, pv);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xAA0F172A);
        bg.setCornerRadius(20 * d);
        bg.setStroke(Math.max(1, Math.round(d)), 0x44FFFFFF);
        badgeView.setBackground(bg);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        blp.topMargin = Math.round(18 * d);
        blp.rightMargin = Math.round(22 * d);
        root.addView(badgeView, blp);

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeRef = new WeakReference<>(this);
        TvWebRemoteServer.setActiveActivity(this);
        alive = true;
        LAST_FRAME_MS.set(System.currentTimeMillis());
        startDecodeLoop();
        main.removeCallbacks(hideBadge);
        if (badgeView != null) badgeView.setAlpha(1f);
        main.postDelayed(hideBadge, 4500L);
        main.removeCallbacks(idleWatch);
        main.postDelayed(idleWatch, 3000L);
    }

    @Override
    protected void onPause() {
        alive = false;
        main.removeCallbacks(hideBadge);
        main.removeCallbacks(idleWatch);
        synchronized (FRAME_MONITOR) {
            FRAME_MONITOR.notifyAll();
        }
        TvWebRemoteServer.clearActiveActivity(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        alive = false;
        ScreenCastActivity cur = activeRef.get();
        if (cur == this) activeRef = new WeakReference<>(null);
        if (!castRequested) LATEST_JPEG.set(null);
        synchronized (FRAME_MONITOR) {
            FRAME_MONITOR.notifyAll();
        }
        if (stageView != null) stageView.setImageDrawable(null);
        if (currentBmp != null && !currentBmp.isRecycled()) {
            currentBmp.recycle();
            currentBmp = null;
        }
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
            castRequested = false;
            LATEST_JPEG.set(null);
            finish();
            return true;
        }
        if (badgeView != null) {
            badgeView.animate().cancel();
            badgeView.setAlpha(1f);
            main.removeCallbacks(hideBadge);
            main.postDelayed(hideBadge, 3000L);
        }
        return super.onKeyDown(keyCode, event);
    }

    private void startDecodeLoop() {
        if (decodeThread != null && decodeThread.isAlive()) return;
        decodeThread = new Thread(() -> {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            while (alive) {
                long seq = FRAME_SEQ.get();
                byte[] jpg = LATEST_JPEG.get();
                if (jpg == null || seq == lastRenderedSeq) {
                    synchronized (FRAME_MONITOR) {
                        try {
                            FRAME_MONITOR.wait(400L);
                        } catch (InterruptedException ie) {
                            break;
                        }
                    }
                    continue;
                }
                lastRenderedSeq = seq;
                try {
                    Bitmap decoded = BitmapFactory.decodeByteArray(jpg, 0, jpg.length, opts);
                    if (decoded != null && alive) {
                        main.post(() -> {
                            if (!alive || stageView == null) {
                                decoded.recycle();
                                return;
                            }
                            if (waitView != null && waitView.getVisibility() != View.GONE) {
                                waitView.setVisibility(View.GONE);
                            }
                            Bitmap old = currentBmp;
                            currentBmp = decoded;
                            stageView.setImageBitmap(decoded);
                            if (old != null && old != decoded && !old.isRecycled()) {
                                old.recycle();
                            }
                        });
                    } else if (decoded != null) {
                        decoded.recycle();
                    }
                } catch (Throwable ignored) {}
            }
        }, "tvhome-cast-dec");
        decodeThread.setDaemon(true);
        decodeThread.start();
    }
}
