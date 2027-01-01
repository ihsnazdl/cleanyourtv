package com.gathin.tvhome;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.net.Uri;
import android.os.Handler;
import android.util.LruCache;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Reads Android TV preview channels (YouTube, Netflix, Vidio, Sparkle TV, OTT Navigator, etc.)
 * from TvProvider using READ_TV_LISTINGS without a selection clause (docs/watch-next.md),
 * and renders lightweight horizontal rows with downsampled RGB_565 poster caching.
 */
final class TvChannels {
    private static final Uri CHANNELS_URI = Uri.parse("content://android.media.tv/channel");
    private static final Uri PROGRAMS_URI = Uri.parse("content://android.media.tv/preview_program");
    private static final Uri EPG_PROGRAMS_URI = Uri.parse("content://android.media.tv/program");
    private static final Uri WATCH_NEXT_URI = Uri.parse("content://android.media.tv/watch_next_program");
    private static final int DEFAULT_OTHER_CHANNEL_LIMIT = 20;
    private static final int DEFAULT_SPARKLE_RECENT = 30;
    private static final int MAX_CHANNELS = 32;
    private static final String PREF_SPARKLE_HISTORY = "sparkle_recent_history";
    private static final String KEY_SPARKLE_HISTORY_JSON = "items_v1";
    private static final String PREF_CHANNEL_SOURCES = "channel_sources_prefs";
    private static final String KEY_DISABLED_PKGS = "disabled_channel_pkgs";
    private static final String KEY_ORDER_PKGS = "ordered_channel_pkgs";
    private static final String KEY_SPARKLE_RECENT_LIMIT = "sparkle_recent_limit";
    private static final String KEY_OTHER_CHANNEL_LIMIT = "other_channel_limit";
    private static final Set<String> AUTO_INITIALIZED_PKGS = Collections.synchronizedSet(new HashSet<>());

    static int getSparkleRecentLimit(Context ctx) {
        if (ctx == null) return DEFAULT_SPARKLE_RECENT;
        int v = ctx.getApplicationContext()
                .getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE)
                .getInt(KEY_SPARKLE_RECENT_LIMIT, DEFAULT_SPARKLE_RECENT);
        if (v == 20 || v == 30 || v == 40 || v == 50) return v;
        return DEFAULT_SPARKLE_RECENT;
    }

    static void setSparkleRecentLimit(Context ctx, int limit) {
        if (ctx == null) return;
        int safe = (limit == 20 || limit == 30 || limit == 40 || limit == 50) ? limit : DEFAULT_SPARKLE_RECENT;
        ctx.getApplicationContext()
                .getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE)
                .edit().putInt(KEY_SPARKLE_RECENT_LIMIT, safe).apply();
        ChannelAutoTuner.clearLiveCache();
    }

    static int getOtherChannelLimit(Context ctx) {
        if (ctx == null) return DEFAULT_OTHER_CHANNEL_LIMIT;
        int v = ctx.getApplicationContext()
                .getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE)
                .getInt(KEY_OTHER_CHANNEL_LIMIT, DEFAULT_OTHER_CHANNEL_LIMIT);
        if (v == 12 || v == 20 || v == 30) return v;
        return DEFAULT_OTHER_CHANNEL_LIMIT;
    }

    static void setOtherChannelLimit(Context ctx, int limit) {
        if (ctx == null) return;
        int safe = (limit == 12 || limit == 20 || limit == 30) ? limit : DEFAULT_OTHER_CHANNEL_LIMIT;
        ctx.getApplicationContext()
                .getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE)
                .edit().putInt(KEY_OTHER_CHANNEL_LIMIT, safe).apply();
    }

    static final class ChannelAppOption {
        final String pkg;
        final String label;
        final int itemCount;
        boolean enabled;

        ChannelAppOption(String pkg, String label, boolean enabled, int itemCount) {
            this.pkg = pkg;
            this.label = label;
            this.enabled = enabled;
            this.itemCount = itemCount;
        }
    }

    private static final Set<String> HIDDEN_DUPLICATE_PKGS = new HashSet<>(Arrays.asList(
            "com.gathin.tvhome",
            "se.hedekonsult.pvrlive"
    ));

    static boolean isPkgEnabled(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty() || HIDDEN_DUPLICATE_PKGS.contains(pkg)) return false;
        android.content.SharedPreferences sp = ctx.getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE);
        Set<String> disabled = sp.getStringSet(KEY_DISABLED_PKGS, null);
        if (disabled == null) {
            // Default clean initial state: keep known noisy browser/transfer rows OFF until user enables them
            return !BLOCKED_PKGS.contains(pkg);
        }
        return !disabled.contains(pkg);
    }

    static void setPkgEnabled(Context ctx, String pkg, boolean enabled) {
        if (pkg == null || pkg.isEmpty() || HIDDEN_DUPLICATE_PKGS.contains(pkg)) return;
        android.content.SharedPreferences sp = ctx.getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE);
        Set<String> next = new HashSet<>();
        Set<String> cur = sp.getStringSet(KEY_DISABLED_PKGS, null);
        if (cur != null) {
            next.addAll(cur);
        } else {
            next.addAll(BLOCKED_PKGS);
        }
        if (enabled) next.remove(pkg);
        else next.add(pkg);
        sp.edit().putStringSet(KEY_DISABLED_PKGS, next).apply();
    }

    static List<String> loadPkgOrder(Context ctx) {
        android.content.SharedPreferences sp = ctx.getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_ORDER_PKGS, "");
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String p : raw.split(",")) {
            String t = p.trim();
            if (!t.isEmpty() && !out.contains(t)) out.add(t);
        }
        return out;
    }

    static void savePkgOrder(Context ctx, List<String> orderedPkgs) {
        if (ctx == null || orderedPkgs == null) return;
        StringBuilder sb = new StringBuilder();
        for (String p : orderedPkgs) {
            if (p == null || p.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(p.trim());
        }
        ctx.getSharedPreferences(PREF_CHANNEL_SOURCES, Context.MODE_PRIVATE)
                .edit().putString(KEY_ORDER_PKGS, sb.toString()).apply();
    }

    private static int orderRank(List<String> customOrder, String pkg) {
        if (customOrder != null && !customOrder.isEmpty()) {
            int ci = customOrder.indexOf(pkg);
            if (ci >= 0) return ci;
            int pi = PREFERRED_ORDER.indexOf(pkg);
            return customOrder.size() + (pi >= 0 ? pi : PREFERRED_ORDER.size());
        }
        int pi = PREFERRED_ORDER.indexOf(pkg);
        return pi >= 0 ? pi : PREFERRED_ORDER.size();
    }

    /**
     * Sends explicit component-targeted android.media.tv.action.INITIALIZE_PROGRAMS broadcasts
     * (Android 8+ safe) so newly installed or enabled TV apps publish their preview channels.
     */
    static void initializePackageChannels(Context ctx, String targetPkg) {
        if (ctx == null || targetPkg == null || targetPkg.isEmpty()) return;
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent q = new Intent("android.media.tv.action.INITIALIZE_PROGRAMS");
            q.setPackage(targetPkg);
            List<android.content.pm.ResolveInfo> ris = pm.queryBroadcastReceivers(q, 0);
            boolean sentExplicit = false;
            if (ris != null) {
                for (android.content.pm.ResolveInfo ri : ris) {
                    if (ri == null || ri.activityInfo == null) continue;
                    Intent explicit = new Intent("android.media.tv.action.INITIALIZE_PROGRAMS");
                    explicit.setComponent(new android.content.ComponentName(
                            ri.activityInfo.packageName, ri.activityInfo.name));
                    explicit.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                    try {
                        ctx.sendBroadcast(explicit);
                        sentExplicit = true;
                    } catch (Throwable ignored) {}
                }
            }
            if (!sentExplicit) {
                Intent fallback = new Intent("android.media.tv.action.INITIALIZE_PROGRAMS");
                fallback.setPackage(targetPkg);
                fallback.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                ctx.sendBroadcast(fallback);
            }
        } catch (Throwable ignored) {}
    }

    /** Discovers ALL installed apps that support or publish Home preview channels / Watch Next rows. */
    static List<ChannelAppOption> discoverChannelApps(Context ctx) {
        Map<String, String> found = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        PackageManager pm = ctx.getPackageManager();
        ContentResolver cr = ctx.getContentResolver();
        // 1. All TYPE_PREVIEW channel providers (including browsable=0)
        try (Cursor c = cr.query(CHANNELS_URI,
                new String[]{"package_name", "type"}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String type = safe(c, "type");
                    if (!"TYPE_PREVIEW".equals(type)) continue;
                    addChannelCandidate(pm, found, safe(c, "package_name"));
                }
            }
        } catch (Throwable ignored) {}
        // 1b. Count published preview_program rows per package
        try (Cursor c = cr.query(PROGRAMS_URI,
                new String[]{"package_name"}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String pk = safe(c, "package_name");
                    if (!pk.isEmpty()) {
                        addChannelCandidate(pm, found, pk);
                        Integer cur = counts.get(pk);
                        counts.put(pk, cur == null ? 1 : (cur + 1));
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 2. All Watch Next publishers
        try (Cursor c = cr.query(WATCH_NEXT_URI,
                new String[]{"package_name"}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String pk = safe(c, "package_name");
                    if (!pk.isEmpty()) {
                        addChannelCandidate(pm, found, pk);
                        Integer cur = counts.get(pk);
                        counts.put(pk, cur == null ? 1 : (cur + 1));
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 3. All installed apps declaring Android TV channel initializer receiver
        try {
            Intent q = new Intent("android.media.tv.action.INITIALIZE_PROGRAMS");
            List<android.content.pm.ResolveInfo> ris = pm.queryBroadcastReceivers(q, 0);
            if (ris != null) {
                for (android.content.pm.ResolveInfo ri : ris) {
                    if (ri != null && ri.activityInfo != null) {
                        addChannelCandidate(pm, found, ri.activityInfo.packageName);
                    }
                }
            }
        } catch (Throwable ignored) {}

        List<ChannelAppOption> out = new ArrayList<>();
        for (Map.Entry<String, String> e : found.entrySet()) {
            Integer cnt = counts.get(e.getKey());
            out.add(new ChannelAppOption(e.getKey(), e.getValue(),
                    isPkgEnabled(ctx, e.getKey()), cnt == null ? 0 : cnt));
        }
        List<String> customOrder = loadPkgOrder(ctx);
        Collections.sort(out, (a, b) -> {
            int ia = orderRank(customOrder, a.pkg);
            int ib = orderRank(customOrder, b.pkg);
            if (ia != ib) return Integer.compare(ia, ib);
            return a.label.compareToIgnoreCase(b.label);
        });
        return out;
    }

    private static void addChannelCandidate(PackageManager pm, Map<String, String> found, String pkg) {
        if (pkg == null || pkg.isEmpty() || HIDDEN_DUPLICATE_PKGS.contains(pkg) || found.containsKey(pkg)) return;
        String lbl = pkg;
        try {
            lbl = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return; // skip uninstalled ghosts
        }
        found.put(pkg, lbl);
    }

    static String enabledSummary(Context ctx) {
        List<ChannelAppOption> apps = discoverChannelApps(ctx);
        if (apps.isEmpty()) return "Tidak ada";
        int on = 0;
        for (ChannelAppOption a : apps) if (a.enabled) on++;
        return on + "/" + apps.size() + " aktif";
    }

    private static final Set<String> BLOCKED_PKGS = new HashSet<>(Arrays.asList(
            "com.tcl.browser",
            "com.internet.tvbrowser",
            "com.yablio.sendfilestotv",
            "se.hedekonsult.pvrlive"
    ));

    private static final List<String> PREFERRED_ORDER = Arrays.asList(
            "com.google.android.youtube.tv",
            "com.netflix.ninja",
            "com.vidio.android.tv",
            "id.visionplus.android.atv",
            "se.hedekonsult.sparkle",
            "studio.scillarium.ottnavigator",
            "com.vuclip.viu.tv",
            "com.spotify.tv.android"
    );

    static final class Program {
        final long id;
        final int weight;
        final String pkg;
        final String title;
        final String subtitle;
        final String posterUri;
        final String thumbnailUri;
        final String intentUri;
        final String previewVideoUri;
        final long durationMs;
        final long positionMs;

        Program(long id, int weight, String pkg, String title, String subtitle, String posterUri,
                String thumbnailUri, String intentUri, String previewVideoUri) {
            this(id, weight, pkg, title, subtitle, posterUri, thumbnailUri, intentUri, previewVideoUri, 0L, 0L);
        }

        Program(long id, int weight, String pkg, String title, String subtitle, String posterUri,
                String thumbnailUri, String intentUri, String previewVideoUri, long durationMs, long positionMs) {
            this.id = id;
            this.weight = weight;
            this.pkg = pkg;
            this.title = title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.posterUri = posterUri == null ? "" : posterUri;
            this.thumbnailUri = thumbnailUri == null ? "" : thumbnailUri;
            this.intentUri = intentUri;
            this.previewVideoUri = previewVideoUri == null ? "" : previewVideoUri;
            this.durationMs = durationMs;
            this.positionMs = positionMs;
        }

        float watchProgress() {
            if (durationMs > 0L && positionMs > 0L) {
                return Math.max(0.02f, Math.min(1f, (float) positionMs / (float) durationMs));
            }
            return -1f;
        }
    }

    static final class ChannelRow {
        final long id;
        final String pkg;
        final String header;
        final List<Program> programs;

        ChannelRow(long id, String pkg, String header, List<Program> programs) {
            this.id = id;
            this.pkg = pkg;
            this.header = header;
            this.programs = programs;
        }
    }

    interface RowNavListener {
        void onProgramFocused(int channelIndex, View card);
        boolean onChannelVerticalKey(int channelIndex, int keyCode);
        default void onProgramLongClick(int channelIndex, Program program) {}
        default void onProgramRowScrolled(RecyclerView list, int dx, int dy) {}
    }

    private final Context appContext;
    private final Handler mainHandler;
    private final LiveEpg liveEpg;
    private final TvChannelLogos channelLogos;
    private final ExecutorService queryExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-channels");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService imgExec = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "tvhome-posters");
        t.setDaemon(true);
        return t;
    });
    private final LruCache<String, Bitmap> posterCache = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private static final String SPARKLE_PKG = "se.hedekonsult.sparkle";

    private static final int[] BADGE_TOP = {
            0xFF182A3A, 0xFF231D38, 0xFF172F2B, 0xFF33202A, 0xFF1C263B, 0xFF2B241A
    };
    private static final int[] BADGE_BOT = {
            0xFF0E1620, 0xFF141122, 0xFF0D1B19, 0xFF1D1218, 0xFF101624, 0xFF18140E
    };

    private volatile ChannelRow pinnedRow;
    private volatile ChannelRow watchNextRow;
    private volatile List<ChannelRow> rows = Collections.emptyList();
    private volatile int logoEpoch = 0;
    private android.database.ContentObserver observer;
    private boolean observing;
    private Runnable onAutoRefresh;

    TvChannels(Context ctx, Handler handler) {
        this.appContext = ctx.getApplicationContext();
        this.mainHandler = handler;
        this.channelLogos = new TvChannelLogos(ctx, handler, () -> {
            logoEpoch++;
            if (onAutoRefresh != null) mainHandler.post(onAutoRefresh);
        });
        this.liveEpg = new LiveEpg(ctx, handler, () -> {
            if (onAutoRefresh != null) load(onAutoRefresh);
        });
    }

    void refreshEpg() {
        liveEpg.refreshIfNeeded();
        if (onAutoRefresh != null) load(onAutoRefresh);
    }

    LiveEpg liveEpg() {
        return liveEpg;
    }

    ChannelRow pinnedRow() {
        return pinnedRow;
    }

    ChannelRow watchNextRow() {
        return watchNextRow;
    }

    List<ChannelRow> rows() {
        return rows;
    }

    /** Returns the best matching preview channel row for a focused dock app (e.g. YouTube, Netflix, Vidio). */
    ChannelRow channelForPackage(String pkg) {
        if (pkg == null || pkg.isEmpty() || SPARKLE_PKG.equals(pkg)) return null;
        ChannelRow best = null;
        for (ChannelRow r : rows) {
            if (pkg.equals(r.pkg) && r.programs != null && !r.programs.isEmpty()) {
                if (best == null || r.programs.size() > best.programs.size()) {
                    best = r;
                }
            }
        }
        return best;
    }

    void startObserving(Runnable onUpdate) {
        this.onAutoRefresh = onUpdate;
        if (!observing) {
            observer = new android.database.ContentObserver(mainHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    if (onAutoRefresh != null) load(onAutoRefresh);
                }
            };
            try {
                appContext.getContentResolver().registerContentObserver(CHANNELS_URI, true, observer);
                appContext.getContentResolver().registerContentObserver(PROGRAMS_URI, true, observer);
                appContext.getContentResolver().registerContentObserver(WATCH_NEXT_URI, true, observer);
                observing = true;
            } catch (Throwable ignored) {
            }
        }
        load(onUpdate);
    }

    void stopObserving() {
        if (observing && observer != null) {
            try {
                appContext.getContentResolver().unregisterContentObserver(observer);
            } catch (Throwable ignored) {
            }
            observing = false;
        }
    }

    void load(Runnable onLoaded) {
        liveEpg.refreshIfNeeded();
        if (queryExec.isShutdown()) return;
        queryExec.execute(() -> {
            List<ChannelRow> all = queryChannels();
            int otherLim = getOtherChannelLimit(appContext);
            ChannelRow pinned = null;
            ChannelRow continueFromPreview = null;
            List<ChannelRow> rest = new ArrayList<>();
            Set<String> loadedPkgs = new HashSet<>();
            String watchNextTitle = LauncherLocale.pick(appContext, "Lanjutkan Menonton", "Continue Watching");
            for (ChannelRow r : all) {
                loadedPkgs.add(r.pkg);
                if (pinned == null && SPARKLE_PKG.equals(r.pkg)) {
                    pinned = r;
                } else {
                    // Always keep EVERY enabled app's row (never drop Nuvio or any app whose channel
                    // is titled "Lanjutkan Menonton" / "Continue Watching"!).
                    if (continueFromPreview == null && isContinueHeader(r.header)) {
                        continueFromPreview = new ChannelRow(-200L, r.pkg, watchNextTitle, r.programs);
                    }
                    rest.add(r);
                }
            }
            // Auto-initialize newly installed/enabled apps declaring INITIALIZE_PROGRAMS with 0 rows yet
            triggerAutoInitForMissingApps(loadedPkgs);

            ChannelRow wn = queryWatchNext();
            if (wn == null) wn = continueFromPreview;
            if (wn == null && !rest.isEmpty()) {
                // Build a smart "Lanjutkan Menonton" mix from top video/streaming apps when Watch Next is empty.
                List<Program> mixed = new ArrayList<>();
                for (ChannelRow r : rest) {
                    if (r.pkg.contains("spotify")) continue;
                    int take = Math.min(3, r.programs.size());
                    for (int i = 0; i < take && mixed.size() < otherLim; i++) {
                        mixed.add(r.programs.get(i));
                    }
                }
                if (!mixed.isEmpty()) {
                    wn = new ChannelRow(-201L, "watch_next", watchNextTitle, mixed);
                }
            }
            pinnedRow = pinned;
            watchNextRow = wn;
            rows = rest;
            mainHandler.post(onLoaded);
        });
    }

    private void triggerAutoInitForMissingApps(Set<String> loadedPkgs) {
        try {
            PackageManager pm = appContext.getPackageManager();
            Intent q = new Intent("android.media.tv.action.INITIALIZE_PROGRAMS");
            List<android.content.pm.ResolveInfo> ris = pm.queryBroadcastReceivers(q, 0);
            if (ris == null || ris.isEmpty()) return;
            for (android.content.pm.ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.isEmpty() || loadedPkgs.contains(pkg)) continue;
                if (!isPkgEnabled(appContext, pkg)) continue;
                if (AUTO_INITIALIZED_PKGS.add(pkg)) {
                    android.util.Log.i("TvHomePreview", "Auto-initializing newly detected channel app: " + pkg);
                    initializePackageChannels(appContext, pkg);
                }
            }
        } catch (Throwable ignored) {}
    }

    private String localizeChannelName(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String low = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (low.equals("recent channels") || low.equals("saluran terbaru")) {
            return LauncherLocale.pick(appContext, "Saluran Terbaru", "Recent Channels");
        }
        if (low.equals("continue watching") || low.equals("lanjutkan menonton") || low.equals("play next")) {
            return LauncherLocale.pick(appContext, "Lanjutkan Menonton", "Continue Watching");
        }
        if (low.equals("recommended") || low.equals("rekomendasi")) {
            return LauncherLocale.pick(appContext, "Rekomendasi", "Recommended");
        }
        return raw;
    }

    private static boolean isContinueHeader(String h) {
        if (h == null) return false;
        String l = h.toLowerCase(java.util.Locale.ROOT);
        return l.contains("lanjutkan") || l.contains("continue watching") || l.contains("play next") || l.contains("watch next");
    }

    private ChannelRow queryWatchNext() {
        ContentResolver cr = appContext.getContentResolver();
        List<long[]> order = new ArrayList<>();
        List<Program> items = new ArrayList<>();
        int withProgress = 0;
        Cursor c = null;
        try {
            try {
                c = cr.query(WATCH_NEXT_URI,
                        new String[]{"_id", "package_name", "title", "episode_title", "poster_art_uri",
                                "thumbnail_uri", "intent_uri", "preview_video_uri",
                                "last_engagement_time_utc_millis", "duration_millis", "last_playback_position_millis"},
                        null, null, null);
            } catch (Throwable fallbackQuery) {
                c = cr.query(WATCH_NEXT_URI,
                        new String[]{"_id", "package_name", "title", "episode_title", "poster_art_uri",
                                "thumbnail_uri", "intent_uri", "preview_video_uri", "last_engagement_time_utc_millis"},
                        null, null, null);
            }
            if (c != null) {
                while (c.moveToNext()) {
                    String pkg = safe(c, "package_name");
                    if (pkg.isEmpty() || HIDDEN_DUPLICATE_PKGS.contains(pkg) || !isPkgEnabled(appContext, pkg)) continue;
                    String title = safe(c, "title");
                    String ep = safe(c, "episode_title");
                    if (!ep.isEmpty() && !ep.equalsIgnoreCase(title)) {
                        title = title.isEmpty() ? ep : title + " · " + ep;
                    }
                    String poster = safe(c, "poster_art_uri");
                    String thumb = safe(c, "thumbnail_uri");
                    String intentUri = safe(c, "intent_uri");
                    String previewUri = safe(c, "preview_video_uri");
                    if (title.isEmpty() && poster.isEmpty()) continue;
                    long ts = safeLong(c, "last_engagement_time_utc_millis");
                    long dur = safeLong(c, "duration_millis");
                    long pos = safeLong(c, "last_playback_position_millis");
                    if (dur > 0L && pos > 0L) withProgress++;
                    order.add(new long[]{items.size(), ts});
                    items.add(new Program(safeLong(c, "_id"), 0, pkg, title, "", poster, thumb, intentUri, previewUri, dur, pos));
                }
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) {
                try { c.close(); } catch (Throwable ignored) {}
            }
        }
        android.util.Log.i("TvHomePreview", "WatchNext rows found: " + items.size() + " (withProgress=" + withProgress + ")");
        if (items.isEmpty()) return null;
        Collections.sort(order, (a, b) -> Long.compare(b[1], a[1]));
        int wnLim = getOtherChannelLimit(appContext);
        List<Program> sorted = new ArrayList<>();
        for (int i = 0; i < order.size() && sorted.size() < wnLim; i++) {
            sorted.add(items.get((int) order.get(i)[0]));
        }
        return new ChannelRow(-100L, "watch_next",
                LauncherLocale.pick(appContext, "Lanjutkan Menonton", "Continue Watching"), sorted);
    }

    void clearMemory() {
        posterCache.evictAll();
        channelLogos.clearMemory();
    }

    void shutdown() {
        stopObserving();
        liveEpg.shutdown();
        channelLogos.shutdown();
        queryExec.shutdownNow();
        imgExec.shutdownNow();
        posterCache.evictAll();
    }

    private List<ChannelRow> queryChannels() {
        ContentResolver cr = appContext.getContentResolver();
        PackageManager pm = appContext.getPackageManager();
        Map<Long, String[]> channelMeta = new LinkedHashMap<>();
        try (Cursor c = cr.query(CHANNELS_URI,
                new String[]{"_id", "package_name", "display_name", "type", "browsable"},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String type = safe(c, "type");
                    if (!"TYPE_PREVIEW".equals(type)) continue;
                    String pkg = safe(c, "package_name");
                    if (pkg.isEmpty() || HIDDEN_DUPLICATE_PKGS.contains(pkg) || !isPkgEnabled(appContext, pkg)) continue;
                    // Respect user's explicit toggle in Sumber Channel Beranda (do not drop browsable=0 channels)
                    long id = safeLong(c, "_id");
                    String name = safe(c, "display_name");
                    int browsable = safeInt(c, "browsable");
                    channelMeta.put(id, new String[]{pkg, name});
                    android.util.Log.d("TvHomePreview", "Channel meta id=" + id + " pkg=" + pkg + " name=" + name + " browsable=" + browsable);
                }
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
        if (channelMeta.isEmpty()) return Collections.emptyList();

        Map<Long, String> liveEpgByChannel = queryCurrentEpg(cr);
        Map<Long, List<Program>> byChannel = new LinkedHashMap<>();
        int loggedSparkle = 0;
        int previewWithProgress = 0;
        Cursor c = null;
        try {
            try {
                c = cr.query(PROGRAMS_URI,
                        new String[]{"_id", "package_name", "channel_id", "title", "short_description",
                                "episode_title", "poster_art_uri", "thumbnail_uri", "intent_uri",
                                "preview_video_uri", "weight", "duration_millis", "last_playback_position_millis"},
                        null, null, null);
            } catch (Throwable fallbackQuery) {
                try {
                    c = cr.query(PROGRAMS_URI,
                            new String[]{"_id", "package_name", "channel_id", "title", "short_description",
                                    "episode_title", "poster_art_uri", "thumbnail_uri", "intent_uri", "preview_video_uri", "weight"},
                            null, null, null);
                } catch (Throwable fallbackQuery2) {
                    c = cr.query(PROGRAMS_URI,
                            new String[]{"_id", "package_name", "channel_id", "title", "poster_art_uri",
                                    "intent_uri", "preview_video_uri", "weight"},
                            null, null, null);
                }
            }
            if (c != null) {
                while (c.moveToNext()) {
                    long chId = safeLong(c, "channel_id");
                    if (!channelMeta.containsKey(chId)) continue;
                    List<Program> list = byChannel.get(chId);
                    if (list == null) {
                        list = new ArrayList<>();
                        byChannel.put(chId, list);
                    }
                    String pkg = safe(c, "package_name");
                    String title = safe(c, "title");
                    String shortDesc = safe(c, "short_description");
                    String epTitle = safe(c, "episode_title");
                    String poster = safe(c, "poster_art_uri");
                    String thumb = safe(c, "thumbnail_uri");
                    String intentUri = safe(c, "intent_uri");
                    String previewUri = safe(c, "preview_video_uri");
                    long progId = safeLong(c, "_id");
                    String epg = "";
                    if (SPARKLE_PKG.equals(pkg)) {
                        epg = !epTitle.isEmpty() ? epTitle : shortDesc;
                        if (epg.isEmpty()) {
                            long sparkleChId = parseSparkleChannelId(previewUri, intentUri);
                            if (sparkleChId > 0 && liveEpgByChannel.containsKey(sparkleChId)) {
                                epg = liveEpgByChannel.get(sparkleChId);
                            }
                        }
                        if (epg.isEmpty()) {
                            epg = liveEpg.currentShow(title);
                        }
                        if (loggedSparkle < 3) {
                            loggedSparkle++;
                            android.util.Log.i("TvHomePreview", "Sparkle EPG sample title=" + title
                                    + " shortDesc=" + shortDesc + " ep=" + epTitle + " resolvedEpg=" + epg);
                        }
                    }
                    if (title.isEmpty() && poster.isEmpty()) continue;
                    long dur = safeLong(c, "duration_millis");
                    long pos = safeLong(c, "last_playback_position_millis");
                    if (dur > 0L && pos > 0L) previewWithProgress++;
                    list.add(new Program(progId, safeInt(c, "weight"),
                            pkg, title, epg, poster, thumb, intentUri, previewUri, dur, pos));
                }
            }
            if (previewWithProgress > 0) {
                android.util.Log.i("TvHomePreview", "PreviewPrograms with watch progress: " + previewWithProgress);
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        } finally {
            if (c != null) {
                try { c.close(); } catch (Throwable ignored) {}
            }
        }

        List<ChannelRow> out = new ArrayList<>();
        Set<String> emptyEnabledPkgs = new HashSet<>();
        Set<String> loadedPkgs = new HashSet<>();
        for (Map.Entry<Long, String[]> entry : channelMeta.entrySet()) {
            List<Program> progs = byChannel.get(entry.getKey());
            String pkg = entry.getValue()[0];
            if (progs == null || progs.isEmpty()) {
                emptyEnabledPkgs.add(pkg);
                continue;
            }
            loadedPkgs.add(pkg);
            // Sort by weight DESC (most recently watched / highest priority first!), then _id DESC.
            Collections.sort(progs, (a, b) -> {
                int cmp = Integer.compare(b.weight, a.weight);
                return cmp != 0 ? cmp : Long.compare(b.id, a.id);
            });
            int limit = SPARKLE_PKG.equals(pkg) ? getSparkleRecentLimit(appContext) : getOtherChannelLimit(appContext);
            if (SPARKLE_PKG.equals(pkg)) {
                progs = mergeSparkleHistory(progs, limit);
            } else if (progs.size() > limit) {
                progs = new ArrayList<>(progs.subList(0, limit));
            }
            String chName = localizeChannelName(entry.getValue()[1]);
            String appName = appLabel(pm, pkg);
            String header;
            if (chName.isEmpty()) {
                header = appName;
            } else if (appName.isEmpty() || chName.toLowerCase().contains(appName.toLowerCase())) {
                header = chName;
            } else {
                header = appName + "  ·  " + chName;
            }
            out.add(new ChannelRow(entry.getKey(), pkg, header, progs));
        }

        List<String> customOrder = loadPkgOrder(appContext);
        Collections.sort(out, Comparator.comparingInt(r -> orderRank(customOrder, r.pkg)));
        if (out.size() > MAX_CHANNELS) {
            out = new ArrayList<>(out.subList(0, MAX_CHANNELS));
        }
        StringBuilder summary = new StringBuilder();
        for (ChannelRow r : out) {
            if (summary.length() > 0) summary.append(", ");
            summary.append(r.pkg).append("(").append(r.programs.size()).append(")");
        }
        android.util.Log.i("TvHomePreview", "Channels loaded: " + summary);
        emptyEnabledPkgs.removeAll(loadedPkgs);
        if (!emptyEnabledPkgs.isEmpty()) {
            android.util.Log.i("TvHomePreview", "Enabled channels with 0 programs in TvProvider: " + emptyEnabledPkgs);
        }
        return out;
    }

    /**
     * Keeps up to {@code limit} (20) Sparkle TV recent channels: live TvProvider items always
     * come first in Sparkle's exact recency order, followed by previously watched Sparkle channels
     * remembered in SharedPreferences so the row scales to 20 even if Sparkle caps TvProvider lower.
     */
    private List<Program> mergeSparkleHistory(List<Program> fresh, int limit) {
        List<Program> merged = new ArrayList<>(limit);
        Set<String> seen = new HashSet<>();
        for (Program p : fresh) {
            if (merged.size() >= limit) break;
            String k = sparkleDedupKey(p.title, p.intentUri);
            if (!k.isEmpty() && seen.add(k)) {
                merged.add(p);
            }
        }
        android.content.SharedPreferences prefs = appContext.getSharedPreferences(PREF_SPARKLE_HISTORY, Context.MODE_PRIVATE);
        String saved = prefs.getString(KEY_SPARKLE_HISTORY_JSON, "");
        if (merged.size() < limit && saved != null && !saved.isEmpty()) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(saved);
                for (int i = 0; i < arr.length() && merged.size() < limit; i++) {
                    org.json.JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String title = o.optString("t", "");
                    String intentUri = o.optString("i", "");
                    String k = sparkleDedupKey(title, intentUri);
                    if (k.isEmpty() || !seen.add(k)) continue;
                    String epg = liveEpg.currentShow(title);
                    merged.add(new Program(
                            o.optLong("id", 0L),
                            0,
                            SPARKLE_PKG,
                            title,
                            epg,
                            o.optString("p", ""),
                            o.optString("th", ""),
                            intentUri,
                            o.optString("pv", "")
                    ));
                }
            } catch (Throwable ignored) {
            }
        }
        // Fill any remaining slots up to user's Sparkle Recent limit directly from Sparkle base.db watched history
        if (merged.size() < limit) {
            List<ChannelAutoTuner.LiveChannelItem> dbRecent = ChannelAutoTuner.fetchSparkleRecentFromDb(appContext, limit + 10);
            for (ChannelAutoTuner.LiveChannelItem it : dbRecent) {
                if (merged.size() >= limit) break;
                String k = sparkleDedupKey(it.name, it.uri);
                if (k.isEmpty() || !seen.add(k)) continue;
                String epg = liveEpg.currentShow(it.name);
                merged.add(new Program(
                        it.watchedMs > 0 ? it.watchedMs : 0L,
                        0,
                        SPARKLE_PKG,
                        it.name,
                        epg,
                        it.iconUrl,
                        "",
                        it.uri,
                        ""
                ));
            }
        }
        // Enrich Sparkle Recent Channels with exact logotype URLs from Sparkle base.db
        List<Long> sparkleIds = new ArrayList<>();
        for (Program p : merged) {
            if (p.posterUri == null || !p.posterUri.startsWith("http")) {
                long cid = parseSparkleChannelId(p.previewVideoUri, p.intentUri);
                if (cid > 0L) sparkleIds.add(cid);
            }
        }
        if (!sparkleIds.isEmpty()) {
            Map<Long, String> resolvedLogos = ChannelAutoTuner.resolveSparkleLogosByIds(appContext, sparkleIds);
            if (!resolvedLogos.isEmpty()) {
                for (int i = 0; i < merged.size(); i++) {
                    Program p = merged.get(i);
                    long cid = parseSparkleChannelId(p.previewVideoUri, p.intentUri);
                    String logoHttp = cid > 0L ? resolvedLogos.get(cid) : null;
                    if (logoHttp != null && !logoHttp.isEmpty() && !logoHttp.equals(p.posterUri)) {
                        merged.set(i, new Program(p.id, p.weight, p.pkg, p.title, p.subtitle,
                                logoHttp, p.thumbnailUri, p.intentUri, p.previewVideoUri,
                                p.durationMs, p.positionMs));
                    }
                }
            }
        }
        try {
            org.json.JSONArray out = new org.json.JSONArray();
            for (Program p : merged) {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("id", p.id);
                o.put("t", p.title);
                o.put("p", p.posterUri);
                o.put("th", p.thumbnailUri);
                o.put("i", p.intentUri);
                o.put("pv", p.previewVideoUri);
                out.put(o);
            }
            prefs.edit().putString(KEY_SPARKLE_HISTORY_JSON, out.toString()).apply();
        } catch (Throwable ignored) {
        }
        android.util.Log.i("TvHomePreview", "Sparkle recent channels: raw=" + fresh.size() + " merged=" + merged.size());
        ChannelAutoTuner.rememberSparkleChannels(appContext, fresh);
        ChannelAutoTuner.rememberSparkleChannels(appContext, merged);
        return merged;
    }

    private static String sparkleDedupKey(String title, String intentUri) {
        if (title != null && !title.trim().isEmpty()) {
            return "t:" + title.trim().toLowerCase(java.util.Locale.ROOT);
        }
        if (intentUri != null && !intentUri.trim().isEmpty()) {
            return "i:" + intentUri.trim();
        }
        return "";
    }

    private static Map<Long, String> queryCurrentEpg(ContentResolver cr) {
        Map<Long, String> map = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        try (Cursor c = cr.query(EPG_PROGRAMS_URI,
                new String[]{"channel_id", "title", "start_time_utc_millis", "end_time_utc_millis"},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    long start = safeLong(c, "start_time_utc_millis");
                    long end = safeLong(c, "end_time_utc_millis");
                    if (start <= now && end > now) {
                        long chId = safeLong(c, "channel_id");
                        String title = safe(c, "title");
                        if (chId > 0 && !title.isEmpty()) map.put(chId, title);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private static long parseSparkleChannelId(String previewUri, String intentUri) {
        for (String s : new String[]{previewUri, intentUri}) {
            if (s == null || s.isEmpty()) continue;
            int idx = s.indexOf("preview_program/");
            if (idx >= 0) {
                long v = parseLeadingLong(s.substring(idx + "preview_program/".length()));
                if (v > 0) return v;
            }
            idx = s.indexOf("/channel/");
            if (idx >= 0) {
                long v = parseLeadingLong(s.substring(idx + "/channel/".length()));
                if (v > 0) return v;
            }
        }
        return -1L;
    }

    private static long parseLeadingLong(String s) {
        int end = 0;
        while (end < s.length() && Character.isDigit(s.charAt(end))) end++;
        if (end == 0) return -1L;
        try {
            return Long.parseLong(s.substring(0, end));
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    void bindPoster(ImageView view, View fallback, TextView fallbackBadge,
                    ImageView channelLogo, TextView fallbackTitle, TextView fallbackEpg,
                    View epgTrack, View epgFill, Program p) {
        bindProgressBar(epgTrack, epgFill, p);
        String uri = !p.posterUri.isEmpty() ? p.posterUri : p.thumbnailUri;
        view.setTag(uri);
        boolean sparkle = SPARKLE_PKG.equals(p.pkg);
        if (sparkle || uri.isEmpty()) {
            view.setImageBitmap(null);
            showFallback(fallback, fallbackBadge, channelLogo, fallbackTitle, fallbackEpg, p);
            return;
        }
        Bitmap hit = posterCache.get(uri);
        if (hit != null) {
            fallback.setVisibility(View.GONE);
            view.setImageBitmap(hit);
            return;
        }
        view.setImageBitmap(null);
        showFallback(fallback, fallbackBadge, channelLogo, fallbackTitle, fallbackEpg, p);
        if (imgExec.isShutdown()) return;
        imgExec.execute(() -> {
            Bitmap bmp = fetchBitmap(uri);
            if (bmp == null && !p.thumbnailUri.isEmpty() && !p.thumbnailUri.equals(uri)) {
                bmp = fetchBitmap(p.thumbnailUri);
            }
            if (bmp != null) {
                posterCache.put(uri, bmp);
                final Bitmap ready = bmp;
                mainHandler.post(() -> {
                    if (uri.equals(view.getTag())) {
                        fallback.setVisibility(View.GONE);
                        view.setImageBitmap(ready);
                    }
                });
            }
        });
    }

    private void bindProgressBar(View epgTrack, View epgFill, Program p) {
        if (epgTrack == null || epgFill == null) return;
        float prog = SPARKLE_PKG.equals(p.pkg) ? liveEpg.currentProgress(p.title) : p.watchProgress();
        if (prog >= 0f) {
            final float fp = prog;
            final float d = epgTrack.getResources().getDisplayMetrics().density;
            android.graphics.drawable.GradientDrawable trackBg = new android.graphics.drawable.GradientDrawable();
            trackBg.setCornerRadius(1.5f * d);
            trackBg.setColor(SPARKLE_PKG.equals(p.pkg) ? 0x44FFFFFF : 0x73000000);
            epgTrack.setBackground(trackBg);
            android.graphics.drawable.GradientDrawable fillBg = new android.graphics.drawable.GradientDrawable();
            fillBg.setCornerRadius(1.5f * d);
            fillBg.setColor(0xFF5CE1E6);
            epgFill.setBackground(fillBg);
            epgTrack.setVisibility(View.VISIBLE);
            final Runnable applyFill = () -> {
                int tw = epgTrack.getWidth();
                if (tw <= 0) tw = epgTrack.getMeasuredWidth();
                if (tw <= 0) return;
                ViewGroup.LayoutParams flp = epgFill.getLayoutParams();
                flp.width = Math.max(Math.round(4f * d), Math.round(tw * fp));
                epgFill.setLayoutParams(flp);
            };
            epgTrack.post(applyFill);
            if (epgTrack.getWidth() <= 0) {
                epgTrack.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override
                    public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                        if (r - l > 0) {
                            v.removeOnLayoutChangeListener(this);
                            applyFill.run();
                        }
                    }
                });
            }
        } else {
            epgTrack.setVisibility(View.GONE);
        }
    }

    private void showFallback(View fallback, TextView fallbackBadge, ImageView channelLogo,
                              TextView fallbackTitle, TextView fallbackEpg, Program p) {
        int h = Math.abs((p.title == null ? "" : p.title).hashCode()) % BADGE_TOP.length;
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{BADGE_TOP[h], BADGE_BOT[h]});
        bg.setCornerRadius(14f * fallback.getResources().getDisplayMetrics().density);
        fallback.setBackground(bg);

        if (fallbackBadge != null) {
            applyFallbackBadge(fallbackBadge, p.pkg);
        }

        fallbackTitle.setText(p.title.isEmpty() ? p.pkg : p.title);
        fallbackTitle.setTextColor(0xFFFFFFFF);
        if (fallbackEpg != null) fallbackEpg.setTextColor(0xEBFFFFFF);
        if (SPARKLE_PKG.equals(p.pkg) && channelLogo != null) {
            channelLogos.bind(channelLogo, fallbackTitle, fallback, fallbackBadge, fallbackEpg,
                    p.title, p.posterUri, liveEpg.iconUrl(p.title));
        } else {
            if (channelLogo != null) {
                channelLogo.setTag(null);
                channelLogo.setImageBitmap(null);
                channelLogo.setVisibility(View.GONE);
            }
            fallbackTitle.setVisibility(View.VISIBLE);
        }

        if (fallbackEpg != null) {
            String epg = p.subtitle == null ? "" : p.subtitle.trim();
            if (!epg.isEmpty() && !epg.equalsIgnoreCase(p.title)) {
                fallbackEpg.setText(epg);
                fallbackEpg.setVisibility(View.VISIBLE);
            } else {
                fallbackEpg.setVisibility(View.GONE);
            }
        }
        fallback.setVisibility(View.VISIBLE);
    }

    private void applyFallbackBadge(TextView badge, String pkg) {
        if (pkg == null) pkg = "";
        if (SPARKLE_PKG.equals(pkg) || "studio.scillarium.ottnavigator".equals(pkg)) {
            badge.setText(LauncherLocale.pick(badge.getContext(), "TV LANGSUNG", "LIVE TV"));
            badge.setTextColor(0xFF5CE1E6);
            badge.setVisibility(View.VISIBLE);
            return;
        }
        if ("com.google.android.youtube.tv".equals(pkg) || pkg.contains("youtube")) {
            badge.setText("YOUTUBE");
            badge.setTextColor(0xFFFF6B6B);
            badge.setVisibility(View.VISIBLE);
            return;
        }
        if ("com.netflix.ninja".equals(pkg)) {
            badge.setText("NETFLIX");
            badge.setTextColor(0xFFF87171);
            badge.setVisibility(View.VISIBLE);
            return;
        }
        if ("com.vidio.android.tv".equals(pkg)) {
            badge.setText("VIDIO");
            badge.setTextColor(0xFFFB7185);
            badge.setVisibility(View.VISIBLE);
            return;
        }
        if ("id.visionplus.android.atv".equals(pkg)) {
            badge.setText("VISION+");
            badge.setTextColor(0xFF38BDF8);
            badge.setVisibility(View.VISIBLE);
            return;
        }
        if ("com.spotify.tv.android".equals(pkg)) {
            badge.setText("SPOTIFY");
            badge.setTextColor(0xFF4ADE80);
            badge.setVisibility(View.VISIBLE);
            return;
        }
        String lbl = appLabel(appContext.getPackageManager(), pkg);
        if (lbl != null && !lbl.trim().isEmpty()) {
            badge.setText(lbl.trim().toUpperCase(java.util.Locale.ROOT));
            badge.setTextColor(0xFFCBD5E1);
            badge.setVisibility(View.VISIBLE);
        } else {
            badge.setVisibility(View.GONE);
        }
    }

    private Bitmap fetchBitmap(String uriStr) {
        try {
            byte[] bytes;
            if (uriStr.startsWith("http://") || uriStr.startsWith("https://")) {
                HttpURLConnection conn = (HttpURLConnection) new URL(uriStr).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; Android TV)");
                try (InputStream in = conn.getInputStream()) {
                    bytes = readAll(in, 2 * 1024 * 1024);
                } finally {
                    conn.disconnect();
                }
            } else {
                try (InputStream in = appContext.getContentResolver().openInputStream(Uri.parse(uriStr))) {
                    if (in == null) return null;
                    bytes = readAll(in, 2 * 1024 * 1024);
                }
            }
            if (bytes == null || bytes.length == 0) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= 320 && bounds.outHeight / (sample * 2) >= 180) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static void openProgram(Context ctx, Program p) {
        openProgram(ctx, p, null);
    }

    static void openProgram(Context ctx, Program p, View sourceCard) {
        try {
            if (p.intentUri != null && !p.intentUri.isEmpty()) {
                Intent intent;
                if (p.intentUri.startsWith("intent:")) {
                    intent = Intent.parseUri(p.intentUri, Intent.URI_INTENT_SCHEME);
                } else {
                    intent = new Intent(Intent.ACTION_VIEW, Uri.parse(p.intentUri));
                    if (!p.pkg.isEmpty()) intent.setPackage(p.pkg);
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                MotionFX.openApp(ctx, intent, sourceCard, null);
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Intent fallback = ctx.getPackageManager().getLeanbackLaunchIntentForPackage(p.pkg);
            if (fallback == null) fallback = ctx.getPackageManager().getLaunchIntentForPackage(p.pkg);
            if (fallback != null) {
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                MotionFX.openApp(ctx, fallback, sourceCard, null);
                return;
            }
        } catch (Throwable ignored) {
        }
        Toast.makeText(ctx, p.title.isEmpty() ? p.pkg : p.title, Toast.LENGTH_SHORT).show();
    }

    static final class SafeFocusLayoutManager extends LinearLayoutManager {
        private final int safeEdgePx;

        SafeFocusLayoutManager(Context ctx, int safeEdgePx) {
            super(ctx, HORIZONTAL, false);
            this.safeEdgePx = safeEdgePx;
        }

        @Override
        public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                   @NonNull android.graphics.Rect rect, boolean immediate,
                                                   boolean focusedChildVisible) {
            android.graphics.Rect padded = new android.graphics.Rect(
                    rect.left - safeEdgePx, rect.top, rect.right + safeEdgePx, rect.bottom);
            return super.requestChildRectangleOnScreen(parent, child, padded, immediate, focusedChildVisible);
        }
    }

    static final class EdgeSpaceDecoration extends RecyclerView.ItemDecoration {
        private final int edgePx;

        EdgeSpaceDecoration(int edgePx) {
            this.edgePx = edgePx;
        }

        @Override
        public void getItemOffsets(@NonNull android.graphics.Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
            int pos = parent.getChildAdapterPosition(view);
            if (pos == RecyclerView.NO_POSITION) return;
            if (pos == 0) outRect.left = edgePx;
            if (pos == state.getItemCount() - 1) outRect.right = edgePx;
        }
    }

    static final class RowHolder extends RecyclerView.ViewHolder {
        private static final RecyclerView.RecycledViewPool SHARED_POOL = new RecyclerView.RecycledViewPool();
        static {
            SHARED_POOL.setMaxRecycledViews(0, 36);
        }

        final TextView title;
        final RecyclerView list;
        final ProgramAdapter adapter;

        RowHolder(View root, TvChannels channels, RowNavListener nav) {
            super(root);
            title = root.findViewById(R.id.channelTitle);
            list = root.findViewById(R.id.channelList);
            float d = root.getResources().getDisplayMetrics().density;
            SafeFocusLayoutManager lm = new SafeFocusLayoutManager(root.getContext(), Math.round(74 * d));
            lm.setInitialPrefetchItemCount(5);
            list.setLayoutManager(lm);
            list.setHasFixedSize(true);
            list.setRecycledViewPool(SHARED_POOL);
            list.setItemViewCacheSize(4);
            list.setItemAnimator(null);
            list.setHorizontalFadingEdgeEnabled(true);
            list.setFadingEdgeLength(Math.round(64 * d));
            list.addItemDecoration(new EdgeSpaceDecoration(Math.round(66 * d)));
            adapter = new ProgramAdapter(channels, nav);
            list.setAdapter(adapter);
            list.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    if (nav != null && (dx != 0 || dy != 0)) nav.onProgramRowScrolled(rv, dx, dy);
                }
            });
        }

        void bind(ChannelRow row, int channelIndex) {
            title.setText(row.header);
            Marquee.apply(title);
            adapter.setData(row.programs, channelIndex);
        }
    }

    static final class ProgramAdapter extends RecyclerView.Adapter<ProgramAdapter.ProgHolder> {
        private final TvChannels channels;
        private final RowNavListener nav;
        private final int layoutRes;
        private List<Program> items = Collections.emptyList();
        private int channelIndex;
        private int boundLogoEpoch = -1;

        ProgramAdapter(TvChannels channels, RowNavListener nav) {
            this(channels, nav, R.layout.item_channel_program);
        }

        ProgramAdapter(TvChannels channels, RowNavListener nav, int layoutRes) {
            this.channels = channels;
            this.nav = nav;
            this.layoutRes = layoutRes;
        }

        void setData(List<Program> items, int channelIndex) {
            int ep = channels.logoEpoch;
            if (this.channelIndex == channelIndex && this.boundLogoEpoch == ep && samePrograms(this.items, items)) return;
            this.items = items;
            this.channelIndex = channelIndex;
            this.boundLogoEpoch = ep;
            notifyDataSetChanged();
        }

        private static boolean samePrograms(List<Program> a, List<Program> b) {
            if (a == b) return true;
            if (a == null || b == null || a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) {
                Program x = a.get(i), y = b.get(i);
                if (x.id != y.id || !x.title.equals(y.title) || !x.subtitle.equals(y.subtitle)
                        || !x.posterUri.equals(y.posterUri)
                        || !x.previewVideoUri.equals(y.previewVideoUri)) {
                    return false;
                }
            }
            return true;
        }

        @NonNull
        @Override
        public ProgHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View v = LayoutInflater.from(parent.getContext()).inflate(layoutRes, parent, false);
            return new ProgHolder(v);
        }

        @Override
        public void onBindViewHolder(@NonNull ProgHolder h, int position) {
            Program p = items.get(position);
            h.card.setTag(R.id.programCard, p);
            h.title.setText(p.title);
            channels.bindPoster(h.poster, h.fallback, h.fallbackBadge, h.channelLogo, h.fallbackTitle, h.fallbackEpg,
                    h.epgTrack, h.epgFill, p);
            boolean isFoc = h.card.isFocused();
            if (!isFoc) {
                h.card.animate().cancel();
                h.card.setScaleX(1f);
                h.card.setScaleY(1f);
                h.card.setTranslationZ(0f);
                h.title.setTextColor(0xE0FFFFFF);
            }
            Marquee.setRunning(h.title, isFoc);
            Marquee.setRunning(h.fallbackTitle, isFoc);
            Marquee.setRunning(h.fallbackEpg, isFoc);
            h.card.setOnClickListener(v -> openProgram(v.getContext(), p, v));
            h.card.setOnLongClickListener(v -> {
                if (channelIndex == -1 && nav != null) {
                    nav.onProgramLongClick(channelIndex, p);
                    return true;
                }
                return false;
            });
            h.card.setOnFocusChangeListener((v, focused) -> {
                float scale = focused ? 1.055f : 1.0f;
                v.animate().scaleX(scale).scaleY(scale).setDuration(140).start();
                v.setTranslationZ(focused ? 8f : 0f);
                h.title.setTextColor(focused ? 0xFFFFFFFF : 0xE0FFFFFF);
                Marquee.setRunning(h.title, focused);
                Marquee.setRunning(h.fallbackTitle, focused);
                Marquee.setRunning(h.fallbackEpg, focused);
                if (focused) nav.onProgramFocused(channelIndex, v);
            });
            h.card.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    return nav.onChannelVerticalKey(channelIndex, keyCode);
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int pos = h.getBindingAdapterPosition();
                    if (pos == RecyclerView.NO_POSITION || items.isEmpty()) return true;
                    int dir = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                    int target = pos + dir;
                    if (target < 0 || target >= items.size()) return true;
                    RecyclerView rv = findParentRecyclerView(v);
                    if (rv == null) return true;
                    RecyclerView.ViewHolder next = rv.findViewHolderForAdapterPosition(target);
                    if (next != null) {
                        View nextCard = next.itemView.findViewById(R.id.programCard);
                        if (nextCard != null && nextCard.requestFocus()) {
                            rv.playSoundEffect(dir > 0
                                    ? android.view.SoundEffectConstants.NAVIGATION_RIGHT
                                    : android.view.SoundEffectConstants.NAVIGATION_LEFT);
                        }
                    } else {
                        final int t = target;
                        rv.scrollToPosition(t);
                        rv.post(() -> {
                            RecyclerView.ViewHolder nh = rv.findViewHolderForAdapterPosition(t);
                            if (nh != null) {
                                View nc = nh.itemView.findViewById(R.id.programCard);
                                if (nc != null) nc.requestFocus();
                            }
                        });
                    }
                    // Always consume horizontal keys so Android FocusFinder can NEVER jump out
                    // of Recent Channels or any channel row onto widgets or the dock during rapid presses.
                    return true;
                }
                return false;
            });
        }

        private static RecyclerView findParentRecyclerView(View v) {
            View cur = v;
            while (cur != null) {
                android.view.ViewParent p = cur.getParent();
                if (p instanceof RecyclerView) return (RecyclerView) p;
                cur = p instanceof View ? (View) p : null;
            }
            return null;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        static final class ProgHolder extends RecyclerView.ViewHolder {
            final View card;
            final ImageView poster;
            final View fallback;
            final TextView fallbackBadge;
            final ImageView channelLogo;
            final TextView fallbackTitle;
            final TextView fallbackEpg;
            final View epgTrack;
            final View epgFill;
            final TextView title;

            ProgHolder(View v) {
                super(v);
                card = v.findViewById(R.id.programCard);
                poster = v.findViewById(R.id.programPoster);
                fallback = v.findViewById(R.id.programFallback);
                fallbackBadge = v.findViewById(R.id.programBadge);
                channelLogo = v.findViewById(R.id.programChannelLogo);
                fallbackTitle = v.findViewById(R.id.programFallbackTitle);
                fallbackEpg = v.findViewById(R.id.programFallbackEpg);
                epgTrack = v.findViewById(R.id.programEpgTrack);
                epgFill = v.findViewById(R.id.programEpgFill);
                title = v.findViewById(R.id.programTitle);
                Marquee.prepareFocusOnly(title);
                if (fallbackTitle != null) Marquee.prepareFocusOnly(fallbackTitle);
                if (fallbackEpg != null) Marquee.prepareFocusOnly(fallbackEpg);
                float r = 14f * v.getResources().getDisplayMetrics().density;
                poster.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
                    }
                });
                poster.setClipToOutline(true);
            }
        }
    }

    private static String appLabel(PackageManager pm, String pkg) {
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safe(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        if (i < 0 || c.isNull(i)) return "";
        String v = c.getString(i);
        return v == null ? "" : v.trim();
    }

    private static int safeInt(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return (i < 0 || c.isNull(i)) ? 0 : c.getInt(i);
    }

    private static long safeLong(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return (i < 0 || c.isNull(i)) ? 0L : c.getLong(i);
    }
}
