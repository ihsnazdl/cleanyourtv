package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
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
import android.widget.Toast;

import java.util.Locale;

/**
 * Non-intrusive dark frosted / liquid glass TV Show Reminder floating popup rendered via
 * TYPE_APPLICATION_OVERLAY at the bottom-right corner for 45 seconds over any foreground app
 * (Sparkle TV, YouTube, Netflix, Vidio, etc.) without stealing remote focus or pausing playback.
 */
public class ShowReminderOverlayService extends Service {
    private static final String TAG = "ShowReminderOverlay";
    private static final String CHANNEL_ID = "tv_show_reminder";
    private static final int NOTIFICATION_ID = 2002;
    public static final int DURATION_SECONDS = 45;
    private static final int CARD_WIDTH_DP = 336;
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
                if (timerView != null) timerView.setText(secondsRemaining + "d");
                handler.postDelayed(this, 1000L);
            }
        }
    };

    public static void show(Context ctx, String title, String channel, String time, boolean silent) {
        show(ctx, title, channel, time, silent, 0, false);
    }

    public static void show(Context ctx, String title, String channel, String time, boolean silent, int preMinutes) {
        show(ctx, title, channel, time, silent, preMinutes, false);
    }

    public static void show(Context ctx, String title, String channel, String time, boolean silent, int preMinutes, boolean autoSwitch) {
        Intent i = new Intent(ctx, ShowReminderOverlayService.class);
        i.putExtra(ShowReminders.EXTRA_TITLE, title == null ? "Tayangan TV" : title);
        i.putExtra(ShowReminders.EXTRA_CHANNEL, channel == null ? "" : channel);
        i.putExtra(ShowReminders.EXTRA_TIME, time == null ? "" : time);
        i.putExtra(ShowReminders.EXTRA_SILENT, silent);
        i.putExtra(ShowReminders.EXTRA_PRE_MINUTES, preMinutes);
        i.putExtra(ShowReminders.EXTRA_AUTO_SWITCH, autoSwitch);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String title = intent != null ? intent.getStringExtra(ShowReminders.EXTRA_TITLE) : "Tayangan TV";
        String channel = intent != null ? intent.getStringExtra(ShowReminders.EXTRA_CHANNEL) : "";
        String time = intent != null ? intent.getStringExtra(ShowReminders.EXTRA_TIME) : "";
        boolean silent = intent != null && intent.getBooleanExtra(ShowReminders.EXTRA_SILENT, false);
        int preMinutes = intent != null ? intent.getIntExtra(ShowReminders.EXTRA_PRE_MINUTES, 0) : 0;
        boolean autoSwitch = intent != null && intent.getBooleanExtra(ShowReminders.EXTRA_AUTO_SWITCH, false);
        if (title == null || title.isEmpty()) title = "Tayangan TV";
        if (channel == null) channel = "";
        if (time == null) time = "";

        startForeground(NOTIFICATION_ID, buildNotification(title, channel, time, silent));

        // On-time show alert with Auto-Switch enabled: tune directly to channel/app after short visual lead-in
        final String tuneTarget = channel;
        final boolean shouldAutoTune = (preMinutes <= 0) && autoSwitch && !tuneTarget.isEmpty();
        if (shouldAutoTune) {
            handler.postDelayed(() -> {
                ChannelAutoTuner.TuneResult res = ChannelAutoTuner.tune(ShowReminderOverlayService.this, tuneTarget);
                Log.i(TAG, "Auto-switch result for '" + tuneTarget + "': ok=" + res.ok + " exact=" + res.exactChannel + " msg=" + res.message);
                if (!res.ok || !res.exactChannel) {
                    Toast.makeText(getApplicationContext(), res.message, Toast.LENGTH_LONG).show();
                }
            }, 900L);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted to tvhome");
            String msg = (preMinutes > 0 ? preMinutes + " menit lagi: " : "Dimulai sekarang: ")
                    + title + (channel.isEmpty() ? "" : " di " + channel);
            handler.post(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
            if (shouldAutoTune) {
                handler.postDelayed(() -> {
                    stopForeground(true);
                    stopSelf();
                }, 1400L);
            } else {
                stopForeground(true);
                stopSelf();
            }
            return START_NOT_STICKY;
        }

        showGlassPopup(title, channel, time, preMinutes, autoSwitch);
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String title, String channel, String time, boolean silent) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        String chId = silent ? CHANNEL_ID + "_silent" : CHANNEL_ID;
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    chId,
                    "Pengingat Tayangan TV",
                    silent ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_HIGH
            );
            if (!silent) {
                Uri sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                AudioAttributes aa = new AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                        .build();
                ch.setSound(sound, aa);
            } else {
                ch.setSound(null, null);
            }
            nm.createNotificationChannel(ch);
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, chId)
                : new Notification.Builder(this);
        String body = (time.isEmpty() ? "" : time + " · ") + title
                + (channel.isEmpty() ? "" : " di " + channel);
        return nb.setContentTitle("Pengingat Tayangan TV")
                .setContentText(body)
                .setSmallIcon(R.drawable.ic_bell)
                .setAutoCancel(true)
                .setPriority(silent ? Notification.PRIORITY_LOW : Notification.PRIORITY_HIGH)
                .build();
    }

    private void showGlassPopup(String title, String channel, String time, int preMinutes, boolean autoSwitch) {
        removeViewNow();
        dismissing = false;
        handler.removeCallbacks(tickRunnable);
        final int totalSec = PopupDurations.reminderSec(this);
        secondsRemaining = totalSec;

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) {
            stopForeground(true);
            stopSelf();
            return;
        }

        Typeface fontRegular = font(400);
        Typeface fontMedium = font(500);
        Typeface fontSemi = font(600);
        Typeface fontBold = font(700);

        FrameLayout wrapper = new FrameLayout(this);
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);
        int shadowPad = dp(10);
        wrapper.setPadding(shadowPad, shadowPad, shadowPad, shadowPad);

        LiquidTvGlassCard card = new LiquidTvGlassCard(this, dp(20));
        card.setElevation(dp(14));
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
            }
        });
        card.setClipToOutline(true);

        LinearLayout cardBody = new LinearLayout(this);
        cardBody.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(15), dp(13), dp(15), dp(12));

        // 1. Frosted cyan-blue glass bell icon tile
        FrameLayout iconTile = new FrameLayout(this);
        int box = dp(42);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(box, box);
        blp.rightMargin = dp(13);
        iconTile.setLayoutParams(blp);
        GradientDrawable iconBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0x3838BDF8, 0x1E6366F1}
        );
        iconBg.setCornerRadius(dp(13));
        iconBg.setStroke(dp(1), 0x557DD3FC);
        iconTile.setBackground(iconBg);

        ImageView iconView = new ImageView(this);
        iconView.setImageResource(R.drawable.ic_bell);
        iconView.setImageTintList(ColorStateList.valueOf(0xFF7DD3FC));
        iconTile.addView(iconView, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        row.addView(iconTile);

        // 2. Text column
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Eyebrow row
        LinearLayout eyebrowRow = new LinearLayout(this);
        eyebrowRow.setOrientation(LinearLayout.HORIZONTAL);
        eyebrowRow.setGravity(Gravity.CENTER_VERTICAL);

        String eyebrowText;
        int eyebrowColor;
        if (preMinutes > 0) {
            eyebrowText = channel.isEmpty()
                    ? ("SEGERA TAYANG · " + preMinutes + " MENIT LAGI")
                    : ("SEGERA TAYANG · " + preMinutes + " MNT LAGI · " + channel).toUpperCase(Locale.ROOT);
            eyebrowColor = 0xFFFBBF24;
        } else {
            eyebrowText = channel.isEmpty()
                    ? "TAYANGAN DIMULAI SEKARANG"
                    : ("DIMULAI SEKARANG · " + channel).toUpperCase(Locale.ROOT);
            eyebrowColor = 0xFF7DD3FC;
        }
        TextView eyebrow = new TextView(this);
        eyebrow.setText(eyebrowText);
        eyebrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        eyebrow.setLetterSpacing(0.09f);
        eyebrow.setTextColor(eyebrowColor);
        eyebrow.setTypeface(fontMedium);
        eyebrow.setSingleLine(true);
        eyebrow.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        eyebrowRow.addView(eyebrow);

        timerView = new TextView(this);
        timerView.setText(secondsRemaining + "d");
        timerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        timerView.setTextColor(0x80FFFFFF);
        timerView.setTypeface(fontRegular);
        timerView.setPadding(dp(8), 0, 0, 0);
        eyebrowRow.addView(timerView);
        col.addView(eyebrowRow);

        // Main row: Show Title
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        titleView.setTextColor(Color.WHITE);
        titleView.setTypeface(fontBold);
        titleView.setSingleLine(true);
        Marquee.apply(titleView);
        titleView.setPadding(0, dp(2), 0, 0);
        col.addView(titleView);

        // Subtitle: Time + Channel info
        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        subRow.setPadding(0, dp(1), 0, 0);

        if (!time.isEmpty()) {
            TextView tvTime = new TextView(this);
            tvTime.setText(time);
            tvTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tvTime.setTextColor(0xFF38BDF8);
            tvTime.setTypeface(fontSemi);
            subRow.addView(tvTime);

            TextView sep = new TextView(this);
            sep.setText(" · ");
            sep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            sep.setTextColor(0x70FFFFFF);
            subRow.addView(sep);
        }

        TextView subView = new TextView(this);
        String subTxt;
        if (preMinutes > 0) {
            if (!channel.isEmpty() && autoSwitch) {
                subTxt = "Auto-pindah ke " + channel + " dalam " + preMinutes + " mnt";
            } else {
                subTxt = channel.isEmpty()
                        ? "Bersiap, tayang " + preMinutes + " menit lagi"
                        : "Segera tayang di " + channel + " (" + preMinutes + " mnt lagi)";
            }
        } else {
            if (!channel.isEmpty() && autoSwitch) {
                subTxt = "Pindah otomatis ke " + channel + "...";
            } else {
                subTxt = channel.isEmpty()
                        ? "Waktunya menonton acara ini sekarang!"
                        : "Sedang dimulai di " + channel;
            }
        }
        subView.setText(subTxt);
        subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        subView.setTextColor(0xC2FFFFFF);
        subView.setTypeface(fontRegular);
        subView.setSingleLine(true);
        Marquee.apply(subView);
        subRow.addView(subView);

        col.addView(subRow);
        row.addView(col);
        cardBody.addView(row);

        // 3. Slim bottom liquid progress bar (45s smooth drain)
        FrameLayout progressTrack = new FrameLayout(this);
        progressTrack.setBackgroundColor(0x18FFFFFF);
        cardBody.addView(progressTrack, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2.5f)));

        View progressFill = new View(this);
        GradientDrawable fillBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF38BDF8, 0xFF818CF8}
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

        progressFill.setPivotX(0f);
        progressAnim = ValueAnimator.ofFloat(1f, 0f);
        progressAnim.setDuration(totalSec * 1000L);
        progressAnim.setInterpolator(new LinearInterpolator());
        progressAnim.addUpdateListener(a -> progressFill.setScaleX((float) a.getAnimatedValue()));
        progressAnim.start();

        handler.postDelayed(tickRunnable, 1000L);
    }

    private void dismissOverlay(boolean stopAfter) {
        if (dismissing) return;
        dismissing = true;
        handler.removeCallbacks(tickRunnable);
        if (progressAnim != null) {
            progressAnim.cancel();
            progressAnim = null;
        }
        final View root = overlayRoot;
        if (root == null) {
            if (stopAfter) {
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
                    if (stopAfter) {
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

    private Typeface font(int weight) {
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            return Typeface.DEFAULT;
        }
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    static final class LiquidTvGlassCard extends FrameLayout {
        private final float radius;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private final RectF rimBounds = new RectF();
        private final RectF innerRimBounds = new RectF();
        private final float strokeW;
        private final float innerInset;

        LiquidTvGlassCard(Context ctx, float radiusPx) {
            super(ctx);
            this.radius = radiusPx;
            float d = ctx.getResources().getDisplayMetrics().density;
            this.strokeW = Math.max(1.5f, d * 1.15f);
            this.innerInset = 1.6f * d;
            setWillNotDraw(false);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(strokeW);
            innerRimPaint.setStyle(Paint.Style.STROKE);
            innerRimPaint.setStrokeWidth(Math.max(0.85f, d * 0.85f));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) return;
            bounds.set(0, 0, w, h);
            float half = strokeW * 0.5f;
            rimBounds.set(half, half, w - half, h - half);
            float ih = innerInset + innerRimPaint.getStrokeWidth() * 0.5f;
            innerRimBounds.set(ih, ih, w - ih, h - ih);

            boolean dark = GlassTheme.isDark(getContext());
            int adaptGlow = GlassBackdrop.getTintArgb(dark ? 0x20 : 0x2C);
            if (dark) {
                fillPaint.setShader(new LinearGradient(
                        0, 0, 0, h,
                        new int[]{0xED090D16, 0xF3060910, 0xF804060B},
                        new float[]{0f, 0.55f, 1f},
                        Shader.TileMode.CLAMP
                ));
                sheenPaint.setShader(new LinearGradient(
                        0, 0, 0, h * 0.56f,
                        new int[]{0x1CFFFFFF, 0x06FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f},
                        Shader.TileMode.CLAMP
                ));
                glowPaint.setShader(new RadialGradient(
                        w * 0.14f, h * 0.46f, Math.max(w * 0.36f, h * 0.9f),
                        new int[]{adaptGlow, 0x0E6366F1, 0x00000000},
                        new float[]{0f, 0.48f, 1f},
                        Shader.TileMode.CLAMP
                ));
                rimPaint.setShader(new LinearGradient(
                        0, 0, w * 0.35f, h,
                        new int[]{0x64FFFFFF, 0x22FFFFFF, 0x16FFFFFF, 0x3AFFFFFF},
                        new float[]{0f, 0.28f, 0.78f, 1f},
                        Shader.TileMode.CLAMP
                ));
                innerRimPaint.setShader(new LinearGradient(
                        0, h, w * 0.25f, 0,
                        new int[]{0x22FFFFFF, 0x08FFFFFF, 0x1EFFFFFF},
                        new float[]{0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP
                ));
            } else {
                fillPaint.setShader(new LinearGradient(
                        0, 0, 0, h,
                        new int[]{0xCE28364A, 0xD81E293B, 0xE0182233},
                        new float[]{0f, 0.55f, 1f},
                        Shader.TileMode.CLAMP
                ));
                sheenPaint.setShader(new LinearGradient(
                        0, 0, 0, h * 0.56f,
                        new int[]{0x3CFFFFFF, 0x14FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f},
                        Shader.TileMode.CLAMP
                ));
                glowPaint.setShader(new RadialGradient(
                        w * 0.14f, h * 0.46f, Math.max(w * 0.36f, h * 0.9f),
                        new int[]{adaptGlow, 0x1638BDF8, 0x00000000},
                        new float[]{0f, 0.48f, 1f},
                        Shader.TileMode.CLAMP
                ));
                rimPaint.setShader(new LinearGradient(
                        0, 0, w * 0.35f, h,
                        new int[]{0xB0FFFFFF, 0x3EFFFFFF, 0x2AFFFFFF, 0x6AFFFFFF},
                        new float[]{0f, 0.28f, 0.78f, 1f},
                        Shader.TileMode.CLAMP
                ));
                innerRimPaint.setShader(new LinearGradient(
                        0, h, w * 0.25f, 0,
                        new int[]{0x38FFFFFF, 0x0EFFFFFF, 0x36FFFFFF},
                        new float[]{0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP
                ));
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRoundRect(bounds, radius, radius, fillPaint);
            canvas.drawRoundRect(bounds, radius, radius, glowPaint);
            canvas.drawRoundRect(bounds, radius, radius, sheenPaint);
            canvas.drawRoundRect(innerRimBounds, Math.max(0f, radius - innerInset), Math.max(0f, radius - innerInset), innerRimPaint);
            canvas.drawRoundRect(rimBounds, radius, radius, rimPaint);
            super.onDraw(canvas);
        }
    }
}
