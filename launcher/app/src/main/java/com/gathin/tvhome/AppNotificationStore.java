package com.gathin.tvhome;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.text.format.DateUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lightweight in-memory + SharedPreferences store for app notifications captured by
 * GuardRevival (NotificationListenerService). Keeps the latest 30 real app notifications.
 */
final class AppNotificationStore {
    private static final String PREF = "app_notifications_store";
    private static final String KEY_ITEMS = "items_v1";
    private static final String KEY_LAST_SEEN_TS = "last_seen_ts";
    private static final int MAX_ITEMS = 30;
    private static final Set<String> IGNORED_PKGS = new HashSet<>();

    static {
        IGNORED_PKGS.add("android");
        IGNORED_PKGS.add("com.android.systemui");
        IGNORED_PKGS.add("com.gathin.tvhome");
    }

    static final class Entry {
        final String key;
        final String pkg;
        final String appLabel;
        final String title;
        final String text;
        final long timestamp;
        final boolean clearable;
        final PendingIntent pendingIntent;

        Entry(String key, String pkg, String appLabel, String title, String text,
              long timestamp, boolean clearable, PendingIntent pendingIntent) {
            this.key = key == null ? "" : key;
            this.pkg = pkg == null ? "" : pkg;
            this.appLabel = appLabel == null ? "" : appLabel;
            this.title = title == null ? "" : title;
            this.text = text == null ? "" : text;
            this.timestamp = timestamp;
            this.clearable = clearable;
            this.pendingIntent = pendingIntent;
        }
    }

    interface Listener {
        void onNotificationsChanged();
    }

    private static final List<Entry> ITEMS = new ArrayList<>();
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean loaded;
    private static long lastSeenTs;

    private AppNotificationStore() {}

    static void addListener(Listener l) {
        if (l != null) LISTENERS.addIfAbsent(l);
    }

    static void removeListener(Listener l) {
        if (l != null) LISTENERS.remove(l);
    }

    static synchronized void ensureLoaded(Context ctx) {
        if (loaded || ctx == null) return;
        loaded = true;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
            lastSeenTs = sp.getLong(KEY_LAST_SEEN_TS, 0L);
            String raw = sp.getString(KEY_ITEMS, "");
            if (raw == null || raw.isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && ITEMS.size() < MAX_ITEMS; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String pkg = o.optString("p", "");
                if (pkg.isEmpty() || IGNORED_PKGS.contains(pkg)) continue;
                ITEMS.add(new Entry(
                        o.optString("k", pkg + ":" + o.optLong("t", 0)),
                        pkg,
                        o.optString("a", pkg),
                        o.optString("ti", ""),
                        o.optString("tx", ""),
                        o.optLong("t", 0),
                        true,
                        null
                ));
            }
        } catch (Throwable ignored) {}
    }

    static synchronized List<Entry> snapshot(Context ctx) {
        ensureLoaded(ctx);
        return new ArrayList<>(ITEMS);
    }

    static synchronized int count(Context ctx) {
        ensureLoaded(ctx);
        return ITEMS.size();
    }

    static synchronized int unreadCount(Context ctx) {
        ensureLoaded(ctx);
        int n = 0;
        for (Entry e : ITEMS) {
            if (e.timestamp > lastSeenTs) n++;
        }
        return n;
    }

    static void markAllRead(Context ctx) {
        if (ctx == null) return;
        ensureLoaded(ctx);
        long newest = System.currentTimeMillis();
        boolean changed;
        synchronized (AppNotificationStore.class) {
            for (Entry e : ITEMS) {
                if (e.timestamp > newest) newest = e.timestamp;
            }
            changed = newest > lastSeenTs;
            lastSeenTs = newest;
        }
        if (changed) {
            try {
                ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_SEEN_TS, newest).apply();
            } catch (Throwable ignored) {}
            notifyListeners();
        }
    }

    static void syncActive(Context ctx, StatusBarNotification[] active) {
        if (ctx == null) return;
        ensureLoaded(ctx);
        if (active == null) return;
        boolean changed = false;
        for (StatusBarNotification sbn : active) {
            Entry e = parse(ctx, sbn);
            if (e != null && upsertInternal(e)) changed = true;
        }
        if (changed) {
            persist(ctx);
            notifyListeners();
        }
    }

    static void onPosted(Context ctx, StatusBarNotification sbn) {
        if (ctx == null || sbn == null) return;
        ensureLoaded(ctx);
        Entry e = parse(ctx, sbn);
        if (e == null) return;
        if (upsertInternal(e)) {
            persist(ctx);
            notifyListeners();
        }
    }

    static void onRemoved(Context ctx, StatusBarNotification sbn) {
        if (ctx == null || sbn == null) return;
        ensureLoaded(ctx);
        String key = sbn.getKey();
        if (key == null || key.isEmpty()) return;
        synchronized (AppNotificationStore.class) {
            boolean changed = false;
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                Entry cur = ITEMS.get(i);
                if (key.equals(cur.key) && cur.pendingIntent != null) {
                    // Keep history entry without stale pending intent unless user dismisses explicitly
                    ITEMS.set(i, new Entry(cur.key, cur.pkg, cur.appLabel, cur.title, cur.text, cur.timestamp, true, null));
                    changed = true;
                }
            }
            if (!changed) return;
        }
        notifyListeners();
    }

    static void dismiss(Context ctx, Entry e) {
        if (ctx == null || e == null) return;
        ensureLoaded(ctx);
        GuardRevival.cancelKey(e.key);
        boolean changed = false;
        synchronized (AppNotificationStore.class) {
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                if (ITEMS.get(i).key.equals(e.key) && ITEMS.get(i).timestamp == e.timestamp) {
                    ITEMS.remove(i);
                    changed = true;
                }
            }
        }
        if (changed) {
            persist(ctx);
            notifyListeners();
        }
    }

    static void clearAll(Context ctx) {
        if (ctx == null) return;
        ensureLoaded(ctx);
        List<String> keys = new ArrayList<>();
        synchronized (AppNotificationStore.class) {
            for (Entry e : ITEMS) {
                if (e.clearable && !e.key.isEmpty()) keys.add(e.key);
            }
            ITEMS.clear();
            lastSeenTs = Math.max(lastSeenTs, System.currentTimeMillis());
        }
        for (String k : keys) GuardRevival.cancelKey(k);
        try {
            ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putLong(KEY_LAST_SEEN_TS, lastSeenTs).apply();
        } catch (Throwable ignored) {}
        persist(ctx);
        notifyListeners();
    }

    static void open(Context ctx, Entry e) {
        if (ctx == null || e == null) return;
        if (e.pendingIntent != null) {
            try {
                e.pendingIntent.send();
                return;
            } catch (Throwable ignored) {}
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent intent = pm.getLeanbackLaunchIntentForPackage(e.pkg);
            if (intent == null) intent = pm.getLaunchIntentForPackage(e.pkg);
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(intent);
            }
        } catch (Throwable ignored) {}
    }

    static String relativeTime(long ts) {
        if (ts <= 0) return "";
        long diff = Math.max(0L, System.currentTimeMillis() - ts);
        if (diff < 60_000L) return "Baru saja";
        if (diff < 3_600_000L) return (diff / 60_000L) + " mnt lalu";
        if (diff < 86_400_000L) return (diff / 3_600_000L) + " jam lalu";
        return DateUtils.getRelativeTimeSpanString(ts, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString();
    }

    private static boolean upsertInternal(Entry e) {
        synchronized (AppNotificationStore.class) {
            for (int i = ITEMS.size() - 1; i >= 0; i--) {
                Entry cur = ITEMS.get(i);
                if (cur.key.equals(e.key)
                        || (cur.pkg.equals(e.pkg) && cur.title.equals(e.title) && cur.text.equals(e.text))) {
                    ITEMS.remove(i);
                }
            }
            ITEMS.add(0, e);
            ITEMS.sort((a, b) -> Long.compare(b.timestamp, a.timestamp));
            while (ITEMS.size() > MAX_ITEMS) ITEMS.remove(ITEMS.size() - 1);
            return true;
        }
    }

    private static Entry parse(Context ctx, StatusBarNotification sbn) {
        if (sbn == null) return null;
        String pkg = sbn.getPackageName();
        if (pkg == null || pkg.isEmpty() || IGNORED_PKGS.contains(pkg)) return null;
        Notification n = sbn.getNotification();
        if (n == null) return null;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return null;
        if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) return null;
        Bundle extras = n.extras;
        if (extras == null) return null;
        String title = str(extras.getCharSequence(Notification.EXTRA_TITLE));
        String bigText = str(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        String text = !bigText.isEmpty() ? bigText : str(extras.getCharSequence(Notification.EXTRA_TEXT));
        if (title.isEmpty() && text.isEmpty()) return null;
        String appLabel = pkg;
        try {
            PackageManager pm = ctx.getPackageManager();
            appLabel = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {}
        long ts = sbn.getPostTime() > 0 ? sbn.getPostTime() : System.currentTimeMillis();
        return new Entry(sbn.getKey(), pkg, appLabel, title, text, ts, sbn.isClearable(), n.contentIntent);
    }

    private static void persist(Context ctx) {
        try {
            JSONArray arr = new JSONArray();
            synchronized (AppNotificationStore.class) {
                for (Entry e : ITEMS) {
                    JSONObject o = new JSONObject();
                    o.put("k", e.key);
                    o.put("p", e.pkg);
                    o.put("a", e.appLabel);
                    o.put("ti", e.title);
                    o.put("tx", e.text);
                    o.put("t", e.timestamp);
                    arr.put(o);
                }
            }
            ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putString(KEY_ITEMS, arr.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static void notifyListeners() {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try { l.onNotificationsChanged(); } catch (Throwable ignored) {}
            }
        });
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim().replace('\n', ' ');
    }
}
