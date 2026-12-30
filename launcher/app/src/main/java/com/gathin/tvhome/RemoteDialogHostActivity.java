package com.gathin.tvhome;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Window;

/**
 * Translucent floating host Activity so Web/APK Remote dialogs (Speed Test, Popup & Slide Durations,
 * QR Web Remote) can appear directly over ANY running TV app (Sparkle TV, YouTube, Netflix, Hubs,
 * Settings) without forcing the user back to Home first.
 *
 * Uses its own empty taskAffinity + Theme.Translucent.NoTitleBar.Fullscreen (no fixed screenOrientation
 * per API 26+ restriction #1122). Dismissing the dialog immediately finishes this host and restores
 * focus to the underlying app seamlessly.
 */
public final class RemoteDialogHostActivity extends Activity {
    static final String EXTRA_MODE = "remote_dialog_mode";
    static final String MODE_SPEED_TEST = "speed_test";
    static final String MODE_POPUP_DURATIONS = "popup_durations";
    static final String MODE_QR = "qr";

    private Dialog activeDialog;
    private int dialogSeq = 0;

    static boolean launch(Context ctx, String mode) {
        if (ctx == null || mode == null || mode.isEmpty()) return false;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), RemoteDialogHostActivity.class);
            i.putExtra(EXTRA_MODE, mode);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ctx.getApplicationContext().startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LauncherLocale.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        overridePendingTransition(0, 0);
        showFromIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showFromIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
    }

    @Override
    protected void onPause() {
        TvWebRemoteServer.clearActiveActivity(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        dialogSeq++;
        try {
            if (activeDialog != null && activeDialog.isShowing()) {
                activeDialog.dismiss();
            }
        } catch (Throwable ignored) {
        }
        activeDialog = null;
        super.onDestroy();
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }

    private void showFromIntent(Intent intent) {
        String mode = intent == null ? null : intent.getStringExtra(EXTRA_MODE);
        if (mode == null || mode.isEmpty()) {
            finish();
            return;
        }
        final int seq = ++dialogSeq;
        Dialog prev = activeDialog;
        activeDialog = null;
        try {
            if (prev != null && prev.isShowing()) {
                prev.dismiss();
            }
        } catch (Throwable ignored) {
        }

        Runnable onDismiss = () -> {
            if (seq == dialogSeq && !isFinishing()) {
                finish();
            }
        };

        if (MODE_SPEED_TEST.equals(mode)) {
            activeDialog = SpeedTestDialog.show(this, onDismiss);
        } else if (MODE_POPUP_DURATIONS.equals(mode)) {
            activeDialog = PopupDurations.showDialog(this, null, onDismiss);
        } else if (MODE_QR.equals(mode)) {
            activeDialog = MainActivity.showWebRemoteDialog(this, onDismiss);
        } else {
            finish();
            return;
        }

        if (activeDialog == null && !isFinishing()) {
            finish();
        }
    }
}
