package com.gathin.tvhome;

import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

/**
 * Enables smooth infinite horizontal marquee scrolling on single-line TextViews
 * that would otherwise clip with "..." across the launcher.
 */
final class Marquee {
    private Marquee() {}

    static void apply(TextView tv) {
        if (tv == null || tv instanceof EditText) return;
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        tv.setMarqueeRepeatLimit(-1);
        tv.setHorizontallyScrolling(true);
        tv.setSelected(true);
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
