package com.majnioui.tv.prayer;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Non-intrusive dark frosted / liquid glass prayer-time floating popup rendered via
 * TYPE_APPLICATION_OVERLAY at the bottom-right corner of the TV screen.
 * Appears smoothly over live TV, YouTube, Netflix, or any foreground app without stealing
 * remote focus or pausing playback, stays visible for 45 seconds, then fades away.
 */
public class PrayerOverlayService extends Service {
    private static final String TAG = "PrayerOverlay";
    private static final String CHANNEL_ID = "prayer_reminder";
    private static final int NOTIFICATION_ID = 1001;
    public static final int DURATION_SECONDS = 15;
    public static final String EXTRA_DURATION_SECONDS = "duration_seconds";
    private static final String POPUP_PREFS = "prayer_popup_prefs";
    private static final String KEY_POPUP_DUR = "popup_duration_sec";
    private static final int CARD_WIDTH_DP = 326;

    public static int getDurationSec(Context ctx) {
        int v = ctx.getApplicationContext().getSharedPreferences(POPUP_PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_POPUP_DUR, DURATION_SECONDS);
        return Math.max(3, Math.min(120, v));
    }

    public static void setDurationSec(Context ctx, int sec) {
        int clamped = Math.max(3, Math.min(120, sec));
        ctx.getApplicationContext().getSharedPreferences(POPUP_PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_POPUP_DUR, clamped).apply();
    }
    private static final int MARGIN_RIGHT_DP = 34;
    private static final int MARGIN_BOTTOM_DP = 28;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View overlayRoot;
    private TextView timerView;
    private ValueAnimator progressAnim;
    private int secondsRemaining = DURATION_SECONDS;
    private boolean dismissing;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            secondsRemaining--;
            if (secondsRemaining <= 0) {
                dismissOverlay(true);
            } else {
                if (timerView != null) {
                    timerView.setText(secondsRemaining + "d");
                }
                handler.postDelayed(this, 1000L);
            }
        }
    };

    public static void show(Context context, String name, String time, String place, boolean silent) {
        show(context, name, time, place, silent, -1);
    }

    public static void show(Context context, String name, String time, String place, boolean silent, int durationSec) {
        Intent i = new Intent(context, PrayerOverlayService.class);
        i.putExtra(PrayerScheduler.EXTRA_PRAYER_NAME, name);
        i.putExtra(PrayerScheduler.EXTRA_PRAYER_TIME, time);
        i.putExtra(PrayerScheduler.EXTRA_PLACE, place);
        i.putExtra("silent", silent);
        if (durationSec > 0) i.putExtra(EXTRA_DURATION_SECONDS, durationSec);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String rawName = intent != null ? intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_NAME) : null;
        String time = intent != null ? intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_TIME) : null;
        String place = intent != null ? intent.getStringExtra(PrayerScheduler.EXTRA_PLACE) : null;
        boolean silent = intent != null && intent.getBooleanExtra("silent", false);
        int extraDur = intent != null ? intent.getIntExtra(EXTRA_DURATION_SECONDS, -1) : -1;
        int effectiveDur = extraDur > 0 ? Math.max(3, Math.min(120, extraDur)) : getDurationSec(this);
        if (extraDur > 0) setDurationSec(this, effectiveDur);

        if (rawName == null || rawName.isEmpty()) rawName = "Asr";
        if (time == null) time = "";
        if (place == null || place.isEmpty()) place = getString(R.string.place);

        boolean isImsak = "Imsak".equalsIgnoreCase(rawName);
        int idx = PrayerScheduler.getPrayerIndex(rawName);
        String localizedName = isImsak ? "Imsak" : (idx >= 0 ? getString(PrayerScheduler.NAME_RES[idx]) : rawName);

        startForeground(NOTIFICATION_ID, buildNotification(localizedName, time, place, silent));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission missing, falling back to PrayerAlertActivity");
            try {
                Intent fallback = new Intent(this, PrayerAlertActivity.class);
                fallback.putExtra(PrayerScheduler.EXTRA_PRAYER_NAME, rawName);
                fallback.putExtra(PrayerScheduler.EXTRA_PRAYER_TIME, time);
                fallback.putExtra(PrayerScheduler.EXTRA_PLACE, place);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(fallback);
            } catch (Throwable ignored) {
            }
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        showGlassPopup(rawName, localizedName, time, place, effectiveDur);
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String localizedName, String time, String place, boolean silent) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        String chId = silent ? CHANNEL_ID + "_silent" : CHANNEL_ID;
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    chId,
                    getString(R.string.app_name),
                    silent ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_HIGH
            );
            ch.setDescription(getString(R.string.app_name));
            if (!silent) {
                ch.enableLights(true);
                ch.setLightColor(Color.parseColor("#2BB673"));
                Uri soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                AudioAttributes aa = new AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                        .build();
                ch.setSound(soundUri, aa);
            } else {
                ch.setSound(null, null);
            }
            nm.createNotificationChannel(ch);
        }

        Intent mainIntent = new Intent(this, MainActivity.class);
        mainIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(
                this,
                0,
                mainIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
        );

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, chId)
                : new Notification.Builder(this);

        String title = getString(R.string.notification_title, localizedName);
        String body = getString(R.string.notification_body, localizedName, time, place);

        return nb.setContentTitle(title)
                .setContentText(body)
                .setSmallIcon(R.drawable.icon)
                .setAutoCancel(true)
                .setContentIntent(contentPi)
                .setPriority(silent ? Notification.PRIORITY_LOW : Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setColor(Color.parseColor("#2BB673"))
                .build();
    }

    private void showGlassPopup(String rawName, String displayName, String time, String place, int durSec) {
        removeViewNow();
        dismissing = false;
        handler.removeCallbacks(tickRunnable);
        final int totalSec = Math.max(3, durSec);
        secondsRemaining = totalSec;

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) {
            stopForeground(true);
            stopSelf();
            return;
        }

        boolean isImsak = "Imsak".equalsIgnoreCase(rawName);
        int idx = PrayerScheduler.getPrayerIndex(rawName);
        int iconRes = isImsak ? R.drawable.ic_fajr : (idx >= 0 ? PrayerScheduler.ICONS[idx] : R.drawable.icon);
        String arabicText = isImsak ? "الإمساك" : (idx >= 0 ? PrayerScheduler.ARABIC[idx] : "");

        Typeface baseFont;
        try {
            baseFont = getResources().getFont(R.font.google_sans_flex);
        } catch (Throwable ignored) {
            baseFont = getResources().getFont(R.font.outfit);
        }
        Typeface fontRegular = Build.VERSION.SDK_INT >= 28 ? Typeface.create(baseFont, 400, false) : baseFont;
        Typeface fontMedium = Build.VERSION.SDK_INT >= 28 ? Typeface.create(baseFont, 500, false) : baseFont;
        Typeface fontSemi = Build.VERSION.SDK_INT >= 28 ? Typeface.create(baseFont, 600, false) : baseFont;
        Typeface fontBold = Build.VERSION.SDK_INT >= 28 ? Typeface.create(baseFont, 700, false) : baseFont;

        // Outer host draws a bug-free soft Gaussian drop-shadow (never clips at overlay bounds or muddies light glass)
        SoftShadowHost wrapper = new SoftShadowHost(this, dp(20), isGlassDark(this));
        int shadowPad = wrapper.padPx;

        LiquidGlassCard card = new LiquidGlassCard(this, dp(20), isGlassDark(this));
        card.setElevation(0f);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
            }
        });
        card.setClipToOutline(true);

        LinearLayout cardBody = new LinearLayout(this);
        cardBody.setOrientation(LinearLayout.VERTICAL);

        // Top content row
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(15), dp(13), dp(15), dp(12));

        // 1. Frosted emerald glass icon tile
        FrameLayout iconTile = new FrameLayout(this);
        int box = dp(42);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(box, box);
        blp.rightMargin = dp(13);
        iconTile.setLayoutParams(blp);
        GradientDrawable iconBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0x3834D399, 0x1A10B981}
        );
        iconBg.setCornerRadius(dp(13));
        iconBg.setStroke(dp(1), 0x4D4ADE80);
        iconTile.setBackground(iconBg);

        ImageView iconView = new ImageView(this);
        iconView.setImageResource(iconRes);
        iconView.setImageTintList(ColorStateList.valueOf(0xFF5EEAD4));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER);
        iconTile.addView(iconView, ilp);
        row.addView(iconTile);

        // 2. Text column
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Eyebrow row: WAKTU SHOLAT · PEMATANGSIANTAR + countdown right
        LinearLayout eyebrowRow = new LinearLayout(this);
        eyebrowRow.setOrientation(LinearLayout.HORIZONTAL);
        eyebrowRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView eyebrow = new TextView(this);
        eyebrow.setText(((isImsak ? "WAKTU IMSAK · " : "WAKTU SHOLAT · ") + place).toUpperCase(java.util.Locale.ROOT));
        eyebrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        eyebrow.setLetterSpacing(0.09f);
        eyebrow.setTextColor(isGlassDark(this) ? 0xB8FFFFFF : 0xF0FFFFFF);
        eyebrow.setTypeface(fontMedium);
        if (!isGlassDark(this)) eyebrow.setShadowLayer(dp(2.4f), 0f, dp(1), 0xA8040B16);
        eyebrow.setSingleLine(true);
        eyebrow.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        eyebrowRow.addView(eyebrow);

        timerView = new TextView(this);
        timerView.setText(secondsRemaining + "d");
        timerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        timerView.setTextColor(isGlassDark(this) ? 0x99FFFFFF : 0xEAFFFFFF);
        timerView.setTypeface(fontRegular);
        if (!isGlassDark(this)) timerView.setShadowLayer(dp(2.4f), 0f, dp(1), 0xA8040B16);
        timerView.setPadding(dp(8), 0, 0, 0);
        eyebrowRow.addView(timerView);
        col.addView(eyebrowRow);

        // Main row: Prayer Name + Time + Arabic
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPadding(0, dp(2), 0, 0);

        TextView nameView = new TextView(this);
        nameView.setText(displayName);
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        nameView.setTextColor(Color.WHITE);
        nameView.setTypeface(fontBold);
        if (!isGlassDark(this)) nameView.setShadowLayer(dp(2.6f), 0f, dp(1), 0xA8040B16);
        titleRow.addView(nameView);

        if (!time.isEmpty()) {
            TextView timeView = new TextView(this);
            timeView.setText("  " + time);
            timeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
            timeView.setTextColor(0xFF4ADE80);
            timeView.setTypeface(fontSemi);
            titleRow.addView(timeView);
        }

        if (!arabicText.isEmpty()) {
            TextView arView = new TextView(this);
            arView.setText(arabicText);
            arView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            arView.setTextColor(0xA65EEAD4);
            arView.setPadding(dp(8), 0, 0, 0);
            titleRow.addView(arView);
        }
        col.addView(titleRow);

        // Subtitle line
        TextView subView = new TextView(this);
        subView.setText(isImsak ? "10 menit menuju waktu Subuh" : "Telah masuk waktu sholat " + displayName);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        subView.setTextColor(isGlassDark(this) ? 0xCCFFFFFF : 0xF4FFFFFF);
        subView.setTypeface(fontRegular);
        if (!isGlassDark(this)) subView.setShadowLayer(dp(2.4f), 0f, dp(1), 0xA8040B16);
        subView.setSingleLine(true);
        subView.setPadding(0, dp(1), 0, 0);
        col.addView(subView);

        row.addView(col);
        cardBody.addView(row);

        // 3. Slim bottom liquid progress bar (45s smooth drain)
        FrameLayout progressTrack = new FrameLayout(this);
        progressTrack.setBackgroundColor(0x18FFFFFF);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2.5f));
        cardBody.addView(progressTrack, tlp);

        View progressFill = new View(this);
        GradientDrawable fillBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF34D399, 0xFF38BDF8}
        );
        progressFill.setBackground(fillBg);
        progressTrack.addView(progressFill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        card.addView(cardBody, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        wrapper.addView(card, new FrameLayout.LayoutParams(
                dp(CARD_WIDTH_DP), FrameLayout.LayoutParams.WRAP_CONTENT));

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.x = dp(MARGIN_RIGHT_DP) - shadowPad;
        lp.y = dp(MARGIN_BOTTOM_DP) - shadowPad;

        try {
            wm.addView(wrapper, lp);
            overlayRoot = wrapper;
        } catch (Throwable t) {
            Log.e(TAG, "addView failed: " + t);
            stopForeground(true);
            stopSelf();
            return;
        }

        // Smooth Apple liquid-glass entrance
        card.setAlpha(0f);
        card.setTranslationY(dp(18));
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        card.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(380L)
                .setInterpolator(new DecelerateInterpolator(2.2f))
                .start();

        // Smooth draining progress bar synced to configured duration
        progressFill.setPivotX(0f);
        progressAnim = ValueAnimator.ofFloat(1f, 0f);
        progressAnim.setDuration(totalSec * 1000L);
        progressAnim.setInterpolator(new LinearInterpolator());
        progressAnim.addUpdateListener(a -> progressFill.setScaleX((float) a.getAnimatedValue()));
        progressAnim.start();

        handler.postDelayed(tickRunnable, 1000L);
    }

    private void dismissOverlay(boolean stopServiceAfter) {
        if (dismissing) return;
        dismissing = true;
        handler.removeCallbacks(tickRunnable);
        if (progressAnim != null) {
            progressAnim.cancel();
            progressAnim = null;
        }
        final View root = overlayRoot;
        if (root == null) {
            if (stopServiceAfter) {
                stopForeground(true);
                stopSelf();
            }
            return;
        }
        View card = root instanceof FrameLayout && ((FrameLayout) root).getChildCount() > 0
                ? ((FrameLayout) root).getChildAt(0) : root;
        card.animate()
                .alpha(0f)
                .translationY(dp(12))
                .scaleX(0.97f)
                .scaleY(0.97f)
                .setDuration(420L)
                .setInterpolator(new DecelerateInterpolator(1.8f))
                .withEndAction(() -> {
                    removeViewNow();
                    if (stopServiceAfter) {
                        stopForeground(true);
                        stopSelf();
                    }
                })
                .start();
    }

    private void removeViewNow() {
        if (progressAnim != null) {
            progressAnim.cancel();
            progressAnim = null;
        }
        if (overlayRoot != null && wm != null) {
            try {
                wm.removeViewImmediate(overlayRoot);
            } catch (Throwable ignored) {
            }
            overlayRoot = null;
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tickRunnable);
        removeViewNow();
        super.onDestroy();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    static boolean isGlassDark(Context ctx) {
        if (ctx == null) return false;
        return ctx.getApplicationContext()
                .getSharedPreferences("prayer_overlay_prefs", MODE_PRIVATE)
                .getBoolean("glass_dark", false);
    }

    static void setGlassDark(Context ctx, boolean dark) {
        if (ctx == null) return;
        ctx.getApplicationContext()
                .getSharedPreferences("prayer_overlay_prefs", MODE_PRIVATE)
                .edit().putBoolean("glass_dark", dark).apply();
    }

    static final class SoftShadowHost extends FrameLayout {
        private final float cardRadiusPx;
        final int padPx;
        private final float density;
        private final boolean dark;
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Rect fullBounds = new Rect();
        private Bitmap shadowBmp;
        private int lastW, lastH;

        SoftShadowHost(Context ctx, float cardRadiusPx, boolean dark) {
            super(ctx);
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.cardRadiusPx = cardRadiusPx;
            this.dark = dark;
            this.padPx = Math.round(22f * density);
            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);
            setPadding(padPx, padPx, padPx, padPx);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w > padPx * 2 && h > padPx * 2) {
                if (shadowBmp == null || shadowBmp.isRecycled() || lastW != w || lastH != h) {
                    if (shadowBmp != null && !shadowBmp.isRecycled()) shadowBmp.recycle();
                    float s = 0.34f;
                    int bw = Math.max(24, Math.round(w * s));
                    int bh = Math.max(24, Math.round(h * s));
                    Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(bmp);
                    float pS = padPx * s, rS = cardRadiusPx * s, yOff = 4.5f * density * s;
                    Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
                    sh.setColor(dark ? 0xA8000000 : 0x7A081324);
                    sh.setMaskFilter(new BlurMaskFilter(Math.max(2f, 11.5f * density * s), BlurMaskFilter.Blur.NORMAL));
                    c.drawRoundRect(new RectF(pS, pS + yOff, bw - pS, bh - pS + yOff), rS, rS, sh);
                    Paint cl = new Paint(Paint.ANTI_ALIAS_FLAG);
                    cl.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
                    c.drawRoundRect(new RectF(pS, pS, bw - pS, bh - pS), rS, rS, cl);
                    shadowBmp = bmp;
                    lastW = w;
                    lastH = h;
                }
                fullBounds.set(0, 0, w, h);
                canvas.drawBitmap(shadowBmp, null, fullBounds, bmpPaint);
            }
            super.onDraw(canvas);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (shadowBmp != null && !shadowBmp.isRecycled()) shadowBmp.recycle();
            shadowBmp = null;
        }
    }

    /** Adaptive Light/Dark Liquid Glass card synced with CleanYourTV Launcher GlassTheme. */
    static final class LiquidGlassCard extends FrameLayout {
        private final float radius;
        private final boolean dark;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private final RectF rimBounds = new RectF();
        private final float strokeW;

        LiquidGlassCard(Context ctx, float radiusPx, boolean dark) {
            super(ctx);
            this.radius = radiusPx;
            this.dark = dark;
            this.strokeW = Math.max(1.5f, ctx.getResources().getDisplayMetrics().density * 1.15f);
            setWillNotDraw(false);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(strokeW);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) return;
            bounds.set(0, 0, w, h);
            float half = strokeW * 0.5f;
            rimBounds.set(half, half, w - half, h - half);

            if (dark) {
                fillPaint.setShader(new LinearGradient(
                        0, 0, 0, h,
                        new int[]{0xF0080C15, 0xF505080F, 0xFA03050A},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                sheenPaint.setShader(new LinearGradient(
                        0, 0, 0, h * 0.56f,
                        new int[]{0x1AFFFFFF, 0x06FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                glowPaint.setShader(new RadialGradient(
                        w * 0.14f, h * 0.46f, Math.max(w * 0.36f, h * 0.9f),
                        new int[]{0x2634D399, 0x0A10B981, 0x00000000},
                        new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
                rimPaint.setShader(new LinearGradient(
                        0, 0, w * 0.35f, h,
                        new int[]{0x5CFFFFFF, 0x20FFFFFF, 0x14FFFFFF, 0x34FFFFFF},
                        new float[]{0f, 0.28f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            } else {
                fillPaint.setShader(new LinearGradient(
                        0, 0, 0, h,
                        new int[]{0xD03C5678, 0xDC2E4564, 0xE4243752},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                sheenPaint.setShader(new LinearGradient(
                        0, 0, 0, h * 0.50f,
                        new int[]{0x38FFFFFF, 0x10FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                glowPaint.setShader(new RadialGradient(
                        w * 0.14f, h * 0.46f, Math.max(w * 0.36f, h * 0.9f),
                        new int[]{0x3034D399, 0x1010B981, 0x00000000},
                        new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
                rimPaint.setShader(new LinearGradient(
                        0, 0, w * 0.35f, h,
                        new int[]{0xE6FFFFFF, 0x5EFFFFFF, 0x3EFFFFFF, 0x98FFFFFF},
                        new float[]{0f, 0.28f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRoundRect(bounds, radius, radius, fillPaint);
            canvas.drawRoundRect(bounds, radius, radius, glowPaint);
            canvas.drawRoundRect(bounds, radius, radius, sheenPaint);
            canvas.drawRoundRect(rimBounds, radius, radius, rimPaint);
            super.onDraw(canvas);
        }
    }
}
