package com.gathin.tvremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight Phone -> TV Screencast foreground service using Android MediaProjection + VirtualDisplay.
 * Streams downscaled JPEG frames (~720px longest side, 8-10 FPS, zero disk cache) to CleanYourTV (:8765/api/cast/frame).
 */
public class PhoneCastService extends Service {
    static final String ACTION_START = "com.gathin.tvremote.CAST_START";
    static final String ACTION_STOP = "com.gathin.tvremote.CAST_STOP";
    static final String EXTRA_CODE = "result_code";
    static final String EXTRA_DATA = "result_data";
    static final String EXTRA_HOST = "host";
    static final String EXTRA_QUALITY = "quality"; // "fast" or "hd"

    private static final String CH_ID = "cleanyourtv_cast";
    private static final int NOTIF_ID = 4102;

    interface StateListener {
        void onCastStateChanged(boolean casting);
    }

    private static volatile boolean casting;
    private static volatile String activeQuality = "hd";
    private static volatile StateListener listener;

    static boolean isCasting() { return casting; }
    static String getActiveQuality() { return activeQuality; }
    static void setListener(StateListener l) { listener = l; }

    private static void notifyState(boolean on) {
        casting = on;
        StateListener l = listener;
        if (l != null) l.onCastStateChanged(on);
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader reader;
    private HandlerThread captureThread;
    private Handler captureHandler;
    private HttpBridge http;
    private java.util.concurrent.ExecutorService txExec;
    private final AtomicBoolean sending = new AtomicBoolean(false);
    private volatile long lastSendMs;
    private int capW;
    private int capH;
    private int jpegQuality = 84;
    private long minIntervalMs = 60L;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopCast(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(intent.getAction())) {
            int code = intent.getIntExtra(EXTRA_CODE, 0);
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            String host = intent.getStringExtra(EXTRA_HOST);
            String qual = intent.getStringExtra(EXTRA_QUALITY);
            activeQuality = "fast".equalsIgnoreCase(qual) ? "fast" : "hd";
            if (data == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            startForegroundNotif();
            startCast(code, data, host, activeQuality);
        }
        return START_NOT_STICKY;
    }

    private void startForegroundNotif() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "Screencast HP ke TV",
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent stopI = new Intent(this, PhoneCastService.class).setAction(ACTION_STOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopI, piFlags);

        Intent openI = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(this, 2, openI, piFlags);

        Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        String qLabel = "fast".equals(activeQuality) ? "Cepat (Low)" : "HD (Tajam)";
        Notification notif = nb
                .setContentTitle("Screencast HP → TV Aktif (" + qLabel + ")")
                .setContentText("Menampilkan layar HP ke CleanYourTV. Ketuk Hentikan untuk keluar.")
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentIntent(openPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Hentikan", stopPi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void startCast(int resultCode, Intent data, String host, String qualityMode) {
        stopCast(false);
        try {
            boolean isFast = "fast".equalsIgnoreCase(qualityMode);
            int maxLongest = isFast ? 960 : 1440;
            jpegQuality = isFast ? 68 : 85;
            minIntervalMs = isFast ? 50L : 60L;

            http = new HttpBridge();
            if (host != null && !host.isEmpty()) http.setHost(host);
            txExec = java.util.concurrent.Executors.newSingleThreadExecutor();
            http.post("/api/cast/start", "", null);

            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) { stopSelf(); return; }
            projection = mpm.getMediaProjection(resultCode, data);
            if (projection == null) { stopSelf(); return; }

            DisplayMetrics dm = new DisplayMetrics();
            WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
            } else {
                dm = getResources().getDisplayMetrics();
            }
            int srcW = Math.max(360, dm.widthPixels);
            int srcH = Math.max(360, dm.heightPixels);
            float scale = Math.min(1f, maxLongest / (float) Math.max(srcW, srcH));
            capW = Math.max(360, (Math.round(srcW * scale) / 2) * 2);
            capH = Math.max(360, (Math.round(srcH * scale) / 2) * 2);
            int capDpi = Math.max(140, Math.round(dm.densityDpi * scale));

            captureThread = new HandlerThread("tvremote-cast-cap");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());

            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    stopCast(true);
                    stopSelf();
                }
            }, captureHandler);

            reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(this::onFrameAvailable, captureHandler);
            virtualDisplay = projection.createVirtualDisplay(
                    "CleanYourTVCast", capW, capH, capDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, captureHandler);
            notifyState(true);
        } catch (Throwable t) {
            stopCast(true);
            stopSelf();
        }
    }

    private void onFrameAvailable(ImageReader ir) {
        Image img = null;
        try {
            img = ir.acquireLatestImage();
            if (img == null) return;
            long now = System.currentTimeMillis();
            if ((now - lastSendMs) < minIntervalMs || !sending.compareAndSet(false, true)) {
                return;
            }
            lastSendMs = now;
            Image.Plane plane = img.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int w = img.getWidth();
            int h = img.getHeight();
            int rowPadding = rowStride - pixelStride * w;
            int bmpW = w + rowPadding / Math.max(1, pixelStride);

            Bitmap rawBmp = Bitmap.createBitmap(bmpW, h, Bitmap.Config.ARGB_8888);
            rawBmp.copyPixelsFromBuffer(buf);
            Bitmap cropped = (bmpW == w) ? rawBmp : Bitmap.createBitmap(rawBmp, 0, 0, w, h);
            if (cropped != rawBmp) rawBmp.recycle();

            ByteArrayOutputStream bos = new ByteArrayOutputStream(96 * 1024);
            cropped.compress(Bitmap.CompressFormat.JPEG, jpegQuality, bos);
            cropped.recycle();
            final byte[] jpg = bos.toByteArray();
            final HttpBridge bridge = http;
            final java.util.concurrent.ExecutorService ex = txExec;
            if (bridge == null || ex == null || ex.isShutdown()) {
                sending.set(false);
                return;
            }
            ex.execute(() -> {
                try {
                    bridge.postRawBytesSync("/api/cast/frame", jpg, "image/jpeg");
                } finally {
                    sending.set(false);
                }
            });
        } catch (Throwable ignored) {
            sending.set(false);
        } finally {
            if (img != null) {
                try { img.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private void stopCast(boolean notifyTv) {
        if (virtualDisplay != null) {
            try { virtualDisplay.release(); } catch (Throwable ignored) {}
            virtualDisplay = null;
        }
        if (reader != null) {
            try { reader.setOnImageAvailableListener(null, null); reader.close(); } catch (Throwable ignored) {}
            reader = null;
        }
        if (projection != null) {
            try { projection.stop(); } catch (Throwable ignored) {}
            projection = null;
        }
        if (captureThread != null) {
            try { captureThread.quitSafely(); } catch (Throwable ignored) {}
            captureThread = null;
            captureHandler = null;
        }
        if (txExec != null) {
            try { txExec.shutdownNow(); } catch (Throwable ignored) {}
            txExec = null;
        }
        if (http != null) {
            final HttpBridge b = http;
            http = null;
            if (notifyTv) {
                new Thread(() -> {
                    try { b.postRawBytesSync("/api/cast/stop", new byte[0], "text/plain"); }
                    finally { b.destroy(); }
                }, "tvremote-cast-stop").start();
            } else {
                b.destroy();
            }
        }
        notifyState(false);
    }

    @Override
    public void onDestroy() {
        stopCast(true);
        super.onDestroy();
    }
}
