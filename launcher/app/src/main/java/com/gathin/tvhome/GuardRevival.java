package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.UserManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Keeps the launcher process alive after firmware kills AND feeds real app notifications
 * into AppNotificationStore for the Control Center "Notifikasi" tab.
 * Enable with {@code cmd notification allow_listener com.gathin.tvhome/.GuardRevival}.
 */
public class GuardRevival extends NotificationListenerService {
    private static volatile GuardRevival instance;
    private BroadcastReceiver unlocked;

    static boolean isConnected() {
        return instance != null;
    }

    static void cancelKey(String key) {
        GuardRevival svc = instance;
        if (svc == null || key == null || key.isEmpty()) return;
        try {
            svc.cancelNotification(key);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onListenerConnected() {
        instance = this;
        try {
            AppNotificationStore.syncActive(this, getActiveNotifications());
        } catch (Throwable ignored) {}
        UserManager users = getSystemService(UserManager.class);
        if (users != null && !users.isUserUnlocked()) {
            if (unlocked != null) return;
            unlocked = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    stopWaiting();
                    GuardKeep.ensureHomeKey(GuardRevival.this);
                }
            };
            registerReceiver(unlocked, new IntentFilter(Intent.ACTION_USER_UNLOCKED));
            if (users.isUserUnlocked()) {
                stopWaiting();
                GuardKeep.ensureHomeKey(this);
            }
            return;
        }
        GuardKeep.ensureHomeKey(this);
    }

    @Override
    public void onListenerDisconnected() {
        if (instance == this) instance = null;
        super.onListenerDisconnected();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            AppNotificationStore.onPosted(this, sbn);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        try {
            AppNotificationStore.onRemoved(this, sbn);
        } catch (Throwable ignored) {}
    }

    private void stopWaiting() {
        if (unlocked == null) return;
        try {
            unregisterReceiver(unlocked);
        } catch (RuntimeException ignored) {
        }
        unlocked = null;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        stopWaiting();
        super.onDestroy();
    }
}
