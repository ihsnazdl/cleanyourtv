package com.gathin.tvhome;

import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

/**
 * Enables reliable horizontal marquee scrolling on single-line TextViews,
 * working around Android 10's quirk where setSelected(true) before attach/VISIBLE
 * or after setText() leaves marquee permanently stopped at "...".
 */
final class Marquee {
    private static final int TAG_ATTACH_HOOK = 0x7f0e91a1;

    private Marquee() {}

    /** Configures a TextView for marquee and starts scrolling after layout/attach. */
    static void apply(TextView tv) {
        if (tv == null || tv instanceof EditText) return;
        configure(tv);
        ensureAttachHook(tv);
        restart(tv);
    }

    /** Configures a TextView for marquee but keeps it stationary until focused via setRunning(). */
    static void prepareFocusOnly(TextView tv) {
        if (tv == null || tv instanceof EditText) return;
        configure(tv);
        tv.setSelected(false);
    }

    /** Starts or stops marquee cleanly (e.g. on card focus change in a RecyclerView). */
    static void setRunning(TextView tv, boolean run) {
        if (tv == null || tv instanceof EditText) return;
        if (run) {
            configure(tv);
            restart(tv);
        } else {
            tv.setSelected(false);
        }
    }

    private static void configure(TextView tv) {
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        tv.setMarqueeRepeatLimit(-1);
        tv.setHorizontallyScrolling(true);
    }

    private static void restart(TextView tv) {
        tv.setSelected(false);
        tv.post(() -> {
            if (tv.isAttachedToWindow() && tv.getVisibility() == View.VISIBLE) {
                tv.setSelected(false);
                tv.setSelected(true);
            } else {
                tv.setSelected(true);
            }
        });
    }

    private static void ensureAttachHook(TextView tv) {
        if (Boolean.TRUE.equals(tv.getTag(TAG_ATTACH_HOOK))) return;
        tv.setTag(TAG_ATTACH_HOOK, Boolean.TRUE);
        tv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                if (v instanceof TextView && v.isSelected()) {
                    restart((TextView) v);
                }
            }

            @Override
            public void onViewDetachedFromWindow(View v) {}
        });
    }

    /**
     * Recursively converts every single-line ellipsized TextView in a hierarchy
     * to running marquee text, leaving multi-line paragraphs untouched.
     */
    static void applyTree(View root) {
        if (root == null) return;
        if (root instanceof TextView && !(root instanceof EditText)) {
            TextView tv = (TextView) root;
            TextUtils.TruncateAt el = tv.getEllipsize();
            if ((el == TextUtils.TruncateAt.END || el == TextUtils.TruncateAt.MARQUEE) && tv.getMaxLines() <= 1) {
                apply(tv);
            }
            return;
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyTree(vg.getChildAt(i));
            }
        }
    }
}
