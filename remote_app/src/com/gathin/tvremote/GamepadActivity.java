package com.gathin.tvremote;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Fullscreen landscape native Gamepad controller (inspired by iNext Remote):
 * - Multi-touch L2/L1, R1/R2 shoulders, D-Pad OR Virtual Analog Thumbstick, SELECT/START/BACK/HOME, Y/X/B/A diamond
 * - True press/release (ACTION_DOWN / ACTION_UP) over Android TV Remote v1/v2 with HTTP /api/gamepad fallback
 * - Also forwards connected physical Bluetooth/USB gamepad buttons directly to the TV
 */
public class GamepadActivity extends Activity {
    static final String EXTRA_HOST = "host";

    private static final int BG = 0xFF070A12;
    private static final int PAD_BG = 0xFF101726;
    private static final int KEY_BG = 0xFF1A2438;
    private static final int LINE = 0xFF2B3852;
    private static final int INK = 0xFFF8FAFC;
    private static final int MUTED = 0xFF94A3B8;
    private static final int AMBER = 0xFFF59E0B;

    private HttpBridge http;
    private View dpadWrap;
    private AnalogStickView stickView;
    private TextView modeBtn;
    private TextView infoTv;
    private boolean stickMode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);

        String host = getIntent().getStringExtra(EXTRA_HOST);
        http = new HttpBridge();
        if (host != null && !host.isEmpty()) http.setHost(host);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(14), dp(10), dp(14), dp(10));

        // Top shoulder bar (L2 L1 | mode & exit | R1 R2)
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        top.addView(shoulderBtn("L2", KeyEvent.KEYCODE_BUTTON_L2, "L2"), lpSize(dp(76), dp(44), 0));
        top.addView(shoulderBtn("L1", KeyEvent.KEYCODE_BUTTON_L1, "L1"), lpSize(dp(76), dp(44), dp(8)));

        LinearLayout midBar = new LinearLayout(this);
        midBar.setOrientation(LinearLayout.HORIZONTAL);
        midBar.setGravity(Gravity.CENTER);
        modeBtn = barBtn("Mode: D-Pad", KEY_BG, LINE, INK);
        modeBtn.setOnClickListener(v -> {
            haptic(v);
            stickMode = !stickMode;
            if (dpadWrap != null) dpadWrap.setVisibility(stickMode ? View.GONE : View.VISIBLE);
            if (stickView != null) stickView.setVisibility(stickMode ? View.VISIBLE : View.GONE);
            modeBtn.setText(stickMode ? "Mode: Analog" : "Mode: D-Pad");
        });
        midBar.addView(modeBtn, lpSize(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38), 0));

        TextView closeBtn = barBtn("✕ Tutup", 0x33EF4444, 0x88EF4444, 0xFFFCA5A5);
        closeBtn.setOnClickListener(v -> { haptic(v); finish(); });
        midBar.addView(closeBtn, lpSize(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38), dp(8)));
        top.addView(midBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        top.addView(shoulderBtn("R1", KeyEvent.KEYCODE_BUTTON_R1, "R1"), lpSize(dp(76), dp(44), 0));
        top.addView(shoulderBtn("R2", KeyEvent.KEYCODE_BUTTON_R2, "R2"), lpSize(dp(76), dp(44), dp(8)));
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Main 3-column Gamepad deck
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.HORIZONTAL);
        main.setGravity(Gravity.CENTER_VERTICAL);

        // Left: D-Pad / Analog Stick
        FrameLayout leftCol = new FrameLayout(this);
        dpadWrap = buildDpadCluster();
        leftCol.addView(dpadWrap, new FrameLayout.LayoutParams(dp(200), dp(200), Gravity.CENTER));
        stickView = new AnalogStickView(this);
        stickView.setVisibility(View.GONE);
        leftCol.addView(stickView, new FrameLayout.LayoutParams(dp(194), dp(194), Gravity.CENTER));
        main.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Center: SELECT / START / BACK / HOME + Status
        LinearLayout centerCol = new LinearLayout(this);
        centerCol.setOrientation(LinearLayout.VERTICAL);
        centerCol.setGravity(Gravity.CENTER);

        LinearLayout r1 = new LinearLayout(this);
        r1.setGravity(Gravity.CENTER);
        r1.addView(midBtn("SELECT", KeyEvent.KEYCODE_BUTTON_SELECT, "SELECT"), lpSize(dp(76), dp(40), 0));
        r1.addView(midBtn("START", KeyEvent.KEYCODE_BUTTON_START, "START"), lpSize(dp(76), dp(40), dp(10)));
        centerCol.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        r2.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(10);
        r2.addView(midBtn("BACK", KeyEvent.KEYCODE_BACK, "BACK"), lpSize(dp(76), dp(40), 0));
        r2.addView(midBtn("HOME", KeyEvent.KEYCODE_HOME, "HOME"), lpSize(dp(76), dp(40), dp(10)));
        centerCol.addView(r2, r2lp);

        AtvRemoteClient atv = AtvRemoteClient.active();
        infoTv = new TextView(this);
        infoTv.setText(atv != null && atv.isConnected()
                ? "Remote TV v" + atv.getProtoVer() + " · Low-Latency"
                : "HTTP Gamepad · Multi-touch");
        infoTv.setTextColor(atv != null && atv.isConnected() ? 0xFF4ADE80 : MUTED);
        infoTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        infoTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(14);
        centerCol.addView(infoTv, ilp);
        main.addView(centerCol, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Right: Y / X / B / A diamond
        FrameLayout rightCol = new FrameLayout(this);
        rightCol.addView(buildAbxyDiamond(), new FrameLayout.LayoutParams(dp(200), dp(200), Gravity.CENTER));
        main.addView(rightCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        root.addView(main, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private FrameLayout buildDpadCluster() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackground(oval(PAD_BG, LINE, dp(1)));
        wrap.addView(holdKey("▲", KeyEvent.KEYCODE_DPAD_UP, "UP", KEY_BG, LINE, INK, false),
                pos(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(8), 0, 0, dp(64), dp(64)));
        wrap.addView(holdKey("▼", KeyEvent.KEYCODE_DPAD_DOWN, "DOWN", KEY_BG, LINE, INK, false),
                pos(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, dp(8), dp(64), dp(64)));
        wrap.addView(holdKey("◀", KeyEvent.KEYCODE_DPAD_LEFT, "LEFT", KEY_BG, LINE, INK, false),
                pos(Gravity.START | Gravity.CENTER_VERTICAL, dp(8), 0, 0, 0, dp(64), dp(64)));
        wrap.addView(holdKey("▶", KeyEvent.KEYCODE_DPAD_RIGHT, "RIGHT", KEY_BG, LINE, INK, false),
                pos(Gravity.END | Gravity.CENTER_VERTICAL, 0, 0, dp(8), 0, dp(64), dp(64)));
        return wrap;
    }

    private FrameLayout buildAbxyDiamond() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackground(oval(PAD_BG, LINE, dp(1)));
        wrap.addView(holdKey("Y", KeyEvent.KEYCODE_BUTTON_Y, "Y", 0x33F59E0B, 0xFFF59E0B, 0xFFFCD34D, true),
                pos(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(8), 0, 0, dp(64), dp(64)));
        wrap.addView(holdKey("A", KeyEvent.KEYCODE_BUTTON_A, "A", 0x3322C55E, 0xFF22C55E, 0xFF86EFAC, true),
                pos(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, dp(8), dp(64), dp(64)));
        wrap.addView(holdKey("X", KeyEvent.KEYCODE_BUTTON_X, "X", 0x333B82F6, 0xFF3B82F6, 0xFF93C5FD, true),
                pos(Gravity.START | Gravity.CENTER_VERTICAL, dp(8), 0, 0, 0, dp(64), dp(64)));
        wrap.addView(holdKey("B", KeyEvent.KEYCODE_BUTTON_B, "B", 0x33EF4444, 0xFFEF4444, 0xFFFCA5A5, true),
                pos(Gravity.END | Gravity.CENTER_VERTICAL, 0, 0, dp(8), 0, dp(64), dp(64)));
        return wrap;
    }

    private TextView shoulderBtn(String txt, int kc, String code) {
        return holdKey(txt, kc, code, KEY_BG, LINE, INK, false);
    }

    private TextView midBtn(String txt, int kc, String code) {
        TextView t = holdKey(txt, kc, code, PAD_BG, LINE, MUTED, false);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        return t;
    }

    private TextView holdKey(String txt, int kc, String code, int fill, int stroke, int textCol, boolean circle) {
        TextView t = new TextView(this);
        t.setText(txt);
        t.setTextColor(textCol);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, circle ? 19f : 15f);
        t.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        final GradientDrawable idleBg = circle ? oval(fill, stroke, dp(2)) : round(fill, dp(14), stroke, dp(1));
        final GradientDrawable pressBg = circle ? oval(stroke, AMBER, dp(2)) : round(0x44F59E0B, dp(14), AMBER, dp(2));
        t.setBackground(idleBg);
        t.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                v.setBackground(pressBg);
                v.setScaleX(0.93f);
                v.setScaleY(0.93f);
                haptic(v);
                dispatchGamepad(kc, code, true);
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                v.setBackground(idleBg);
                v.setScaleX(1f);
                v.setScaleY(1f);
                dispatchGamepad(kc, code, false);
                return true;
            }
            return true;
        });
        return t;
    }

    private void dispatchGamepad(int keyCode, String strCode, boolean down) {
        AtvRemoteClient atv = AtvRemoteClient.active();
        if (atv != null && atv.sendKeyAction(keyCode, down ? 0 : 1)) {
            return;
        }
        http.postGamepad(strCode, down ? "down" : "up");
    }

    /** Forward connected physical Bluetooth/USB gamepad buttons directly to the TV! */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                AtvRemoteClient atv = AtvRemoteClient.active();
                if (atv == null || !atv.sendKey(kc)) {
                    http.post("/api/volume", "dir=" + (kc == KeyEvent.KEYCODE_VOLUME_UP ? "up" : "down"), null);
                }
            }
            return true;
        }
        if (KeyEvent.isGamepadButton(kc)
                || kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN
                || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                dispatchGamepad(kc, String.valueOf(kc), true);
                return true;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                dispatchGamepad(kc, String.valueOf(kc), false);
                return true;
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        if (http != null) http.destroy();
        super.onDestroy();
    }

    private final class AnalogStickView extends View {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float knobDx, knobDy;
        private int activeDir = -1; // 19,20,21,22
        private String activeName = "";

        AnalogStickView(Context c) {
            super(c);
            ringPaint.setColor(PAD_BG);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(dp(2));
            strokePaint.setColor(LINE);
            knobPaint.setColor(0xFF475569);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float rad = Math.min(cx, cy) - dp(4);
            canvas.drawCircle(cx, cy, rad, ringPaint);
            canvas.drawCircle(cx, cy, rad, strokePaint);
            knobPaint.setColor(activeDir >= 0 ? AMBER : 0xFF475569);
            canvas.drawCircle(cx + knobDx, cy + knobDy, rad * 0.36f, knobPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float maxR = Math.min(cx, cy) * 0.56f;
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - cx;
                float dy = ev.getY() - cy;
                float dist = (float) Math.hypot(dx, dy);
                if (dist > maxR && dist > 0f) {
                    dx = dx * maxR / dist;
                    dy = dy * maxR / dist;
                }
                knobDx = dx;
                knobDy = dy;
                int nextDir = -1;
                String nextName = "";
                if (dist > dp(20)) {
                    if (Math.abs(dx) > Math.abs(dy)) {
                        nextDir = dx > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
                        nextName = dx > 0 ? "RIGHT" : "LEFT";
                    } else {
                        nextDir = dy > 0 ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP;
                        nextName = dy > 0 ? "DOWN" : "UP";
                    }
                }
                if (nextDir != activeDir) {
                    if (activeDir >= 0) dispatchGamepad(activeDir, activeName, false);
                    activeDir = nextDir;
                    activeName = nextName;
                    if (activeDir >= 0) {
                        haptic(this);
                        dispatchGamepad(activeDir, activeName, true);
                    }
                }
                invalidate();
                return true;
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                knobDx = 0f;
                knobDy = 0f;
                if (activeDir >= 0) {
                    dispatchGamepad(activeDir, activeName, false);
                    activeDir = -1;
                    activeName = "";
                }
                invalidate();
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private TextView barBtn(String txt, int fill, int stroke, int col) {
        TextView t = new TextView(this);
        t.setText(txt);
        t.setTextColor(col);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), 0, dp(12), 0);
        t.setBackground(round(fill, dp(10), stroke, dp(1)));
        return t;
    }

    private LinearLayout.LayoutParams lpSize(int w, int h, int startMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.setMarginStart(startMargin);
        return lp;
    }

    private FrameLayout.LayoutParams pos(int grav, int l, int t, int r, int b, int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, grav);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private GradientDrawable round(int fill, int rad, int stroke, int sw) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(rad);
        if (sw > 0) d.setStroke(sw, stroke);
        return d;
    }

    private GradientDrawable oval(int fill, int stroke, int sw) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        if (sw > 0) d.setStroke(sw, stroke);
        return d;
    }

    private void haptic(View v) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
