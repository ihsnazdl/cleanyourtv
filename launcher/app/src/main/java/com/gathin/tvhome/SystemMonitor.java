package com.gathin.tvhome;

import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Process;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Collects real per-app Screen Time (UsageStatsManager), Storage Usage (StorageStatsManager),
 * and Wi-Fi / Ethernet Data Quota Usage (NetworkStatsManager) on a background thread with 60s caching.
 */
final class SystemMonitor {
    private static final String TAG = "TvHomeMonitor";
    private static final long CACHE_TTL_MS = 60_000L;

    static final class AppStat {
        final String pkg;
        final String label;
        final long primaryValue;  // ms for screenTime, bytes for storage / quota
        final long extra1;        // appBytes or rxBytes
        final long extra2;        // dataBytes or txBytes
        final long extra3;        // cacheBytes

        AppStat(String pkg, String label, long primaryValue, long extra1, long extra2, long extra3) {
            this.pkg = pkg;
            this.label = label;
            this.primaryValue = primaryValue;
            this.extra1 = extra1;
            this.extra2 = extra2;
            this.extra3 = extra3;
        }
    }

    static final class QuotaResult {
        final long totalBytes;
        final List<AppStat> apps;
        final long startMs;
        final long endMs;

        QuotaResult(long totalBytes, List<AppStat> apps, long startMs, long endMs) {
            this.totalBytes = totalBytes;
            this.apps = apps;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    static final class ScreenTimeResult {
        final long totalMs;
        final List<AppStat> apps;
        final long startMs;
        final long endMs;

        ScreenTimeResult(long totalMs, List<AppStat> apps, long startMs, long endMs) {
            this.totalMs = totalMs;
            this.apps = apps;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    static final class Snapshot {
        final boolean usageAccessGranted;
        final long totalScreenTimeMs;
        final List<AppStat> screenTimeApps;
        final long storageTotalBytes;
        final long storageFreeBytes;
        final List<AppStat> storageApps;
        final long quotaTodayBytes;
        final List<AppStat> quotaTodayApps;
        final long quota30dBytes;
        final List<AppStat> quota30dApps;
        final long updatedAtMs;

        Snapshot(boolean usageAccessGranted,
                 long totalScreenTimeMs, List<AppStat> screenTimeApps,
                 long storageTotalBytes, long storageFreeBytes, List<AppStat> storageApps,
                 long quotaTodayBytes, List<AppStat> quotaTodayApps,
                 long quota30dBytes, List<AppStat> quota30dApps) {
            this.usageAccessGranted = usageAccessGranted;
            this.totalScreenTimeMs = totalScreenTimeMs;
            this.screenTimeApps = screenTimeApps;
            this.storageTotalBytes = storageTotalBytes;
            this.storageFreeBytes = storageFreeBytes;
            this.storageApps = storageApps;
            this.quotaTodayBytes = quotaTodayBytes;
            this.quotaTodayApps = quotaTodayApps;
            this.quota30dBytes = quota30dBytes;
            this.quota30dApps = quota30dApps;
            this.updatedAtMs = System.currentTimeMillis();
        }
    }

    private static volatile SystemMonitor shared;
    private final Context appCtx;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-sysmon");
        t.setDaemon(true);
        return t;
    });
    private volatile Snapshot cached;
    private volatile boolean loading;

    private SystemMonitor(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    static synchronized SystemMonitor get(Context ctx) {
        if (shared == null) shared = new SystemMonitor(ctx);
        return shared;
    }

    Snapshot snapshot() {
        return cached;
    }

    void refreshIfNeeded(Handler main, Runnable onUpdated, boolean force) {
        if (loading || io.isShutdown()) return;
        Snapshot cur = cached;
        if (!force && cur != null && (System.currentTimeMillis() - cur.updatedAtMs) < CACHE_TTL_MS) return;
        loading = true;
        io.execute(() -> {
            try {
                Snapshot s = collectNow(appCtx);
                cached = s;
                if (main != null && onUpdated != null) main.post(onUpdated);
            } catch (Throwable t) {
                Log.w(TAG, "collect failed: " + t);
            } finally {
                loading = false;
            }
        });
    }

    /** Queries real Wi-Fi/Ethernet quota for any custom [startMs, endMs] window on background thread. */
    void queryQuotaRangeAsync(long startMs, long endMs, Handler main, java.util.function.Consumer<QuotaResult> cb) {
        if (io.isShutdown() || cb == null) return;
        io.execute(() -> {
            List<AppStat> out = new ArrayList<>();
            long total = 0L;
            try {
                if (hasUsageAccess(appCtx) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PackageManager pm = appCtx.getPackageManager();
                    String selfPkg = appCtx.getPackageName();
                    Map<String, String> appLabels = new HashMap<>();
                    Map<Integer, String> uidToPkg = new HashMap<>();
                    buildAppMaps(pm, selfPkg, appLabels, uidToPkg, null);
                    total = collectNetworkRange(appCtx, startMs, endMs, uidToPkg, appLabels, selfPkg, out);
                }
            } catch (Throwable t) {
                Log.w(TAG, "queryQuotaRange failed: " + t);
            }
            QuotaResult res = new QuotaResult(total, out, startMs, endMs);
            if (main != null) main.post(() -> cb.accept(res));
            else cb.accept(res);
        });
    }

    /** Queries real Screen Time (UsageStatsManager) for any custom [startMs, endMs] window on background thread. */
    void queryScreenTimeRangeAsync(long startMs, long endMs, Handler main, java.util.function.Consumer<ScreenTimeResult> cb) {
        if (io.isShutdown() || cb == null) return;
        io.execute(() -> {
            List<AppStat> out = new ArrayList<>();
            long total = 0L;
            try {
                if (hasUsageAccess(appCtx)) {
                    PackageManager pm = appCtx.getPackageManager();
                    String selfPkg = appCtx.getPackageName();
                    Map<String, String> appLabels = new HashMap<>();
                    Map<Integer, String> uidToPkg = new HashMap<>();
                    buildAppMaps(pm, selfPkg, appLabels, uidToPkg, null);
                    total = collectScreenTimeRange(appCtx, startMs, endMs, appLabels, selfPkg, out);
                }
            } catch (Throwable t) {
                Log.w(TAG, "queryScreenTimeRange failed: " + t);
            }
            ScreenTimeResult res = new ScreenTimeResult(total, out, startMs, endMs);
            if (main != null) main.post(() -> cb.accept(res));
            else cb.accept(res);
        });
    }

    private static long collectScreenTimeRange(Context ctx, long startMs, long endMs,
                                               Map<String, String> appLabels, String selfPkg,
                                               List<AppStat> outList) {
        long totalScreenMs = 0L;
        try {
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return 0L;
            long spanMs = Math.max(0L, endMs - startMs);
            int interval = spanMs <= 2L * 86_400_000L
                    ? UsageStatsManager.INTERVAL_DAILY
                    : UsageStatsManager.INTERVAL_BEST;
            List<UsageStats> stats = usm.queryUsageStats(interval, startMs, endMs);
            if ((stats == null || stats.isEmpty()) && interval != UsageStatsManager.INTERVAL_DAILY) {
                stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startMs, endMs);
            }
            Map<String, Long> perPkg = new HashMap<>();
            if (stats != null) {
                for (UsageStats u : stats) {
                    if (u == null) continue;
                    String p = u.getPackageName();
                    if (p == null || p.equals(selfPkg) || isSystemNoise(p)) continue;
                    if (u.getLastTimeUsed() > 0L && u.getLastTimeUsed() < startMs) continue;
                    long fg = u.getTotalTimeInForeground();
                    if (fg < 5_000L) continue;
                    perPkg.put(p, perPkg.getOrDefault(p, 0L) + fg);
                }
            }
            for (Map.Entry<String, Long> e : perPkg.entrySet()) {
                totalScreenMs += e.getValue();
                String lbl = appLabels.getOrDefault(e.getKey(), e.getKey());
                outList.add(new AppStat(e.getKey(), lbl, e.getValue(), 0, 0, 0));
            }
            Collections.sort(outList, (a, b) -> Long.compare(b.primaryValue, a.primaryValue));
        } catch (Throwable ignored) {}
        return totalScreenMs;
    }

    private static void buildAppMaps(PackageManager pm, String selfPkg,
                                     Map<String, String> appLabels,
                                     Map<Integer, String> uidToPkg,
                                     Set<String> userPkgs) {
        Intent[] intents = {
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        };
        for (Intent q : intents) {
            try {
                List<ResolveInfo> ris = pm.queryIntentActivities(q, 0);
                if (ris == null) continue;
                for (ResolveInfo ri : ris) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.isEmpty() || pkg.equals(selfPkg)) continue;
                    if (userPkgs != null) userPkgs.add(pkg);
                    if (!appLabels.containsKey(pkg)) {
                        CharSequence l = ri.loadLabel(pm);
                        appLabels.put(pkg, l == null || l.length() == 0 ? pkg : l.toString().trim());
                    }
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        uidToPkg.putIfAbsent(ai.uid, pkg);
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        try {
            List<ApplicationInfo> all = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : all) {
                if (ai == null || ai.packageName == null) continue;
                if (!appLabels.containsKey(ai.packageName)) {
                    CharSequence l = ai.loadLabel(pm);
                    appLabels.put(ai.packageName, l == null || l.length() == 0 ? ai.packageName : l.toString().trim());
                }
                if (!uidToPkg.containsKey(ai.uid) && !ai.packageName.equals(selfPkg)) {
                    uidToPkg.put(ai.uid, ai.packageName);
                }
            }
        } catch (Throwable ignored) {}
    }

    static boolean hasUsageAccess(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Snapshot collectNow(Context ctx) {
        boolean granted = hasUsageAccess(ctx);
        PackageManager pm = ctx.getPackageManager();
        String selfPkg = ctx.getPackageName();

        // Build launchable / user app label map & UID -> best app map
        Map<String, String> appLabels = new HashMap<>();
        Map<Integer, String> uidToPkg = new HashMap<>();
        Set<String> userPkgs = new HashSet<>();

        Intent[] intents = {
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        };
        for (Intent q : intents) {
            try {
                List<ResolveInfo> ris = pm.queryIntentActivities(q, 0);
                if (ris == null) continue;
                for (ResolveInfo ri : ris) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.isEmpty() || pkg.equals(selfPkg)) continue;
                    userPkgs.add(pkg);
                    if (!appLabels.containsKey(pkg)) {
                        CharSequence l = ri.loadLabel(pm);
                        appLabels.put(pkg, l == null || l.length() == 0 ? pkg : l.toString().trim());
                    }
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        uidToPkg.putIfAbsent(ai.uid, pkg);
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }

        // Also map non-launchable installed apps by UID as fallback labels
        try {
            List<ApplicationInfo> all = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : all) {
                if (ai == null || ai.packageName == null) continue;
                if (!appLabels.containsKey(ai.packageName)) {
                    CharSequence l = ai.loadLabel(pm);
                    appLabels.put(ai.packageName, l == null || l.length() == 0 ? ai.packageName : l.toString().trim());
                }
                if (!uidToPkg.containsKey(ai.uid) && !ai.packageName.equals(selfPkg)) {
                    uidToPkg.put(ai.uid, ai.packageName);
                }
            }
        } catch (Throwable ignored) {}

        // 1. Screen Time Today (UsageStatsManager)
        long now = System.currentTimeMillis();
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long startOfDay = cal.getTimeInMillis();
        long start30d = now - 30L * 86_400_000L;

        long totalScreenMs = 0L;
        List<AppStat> screenList = new ArrayList<>();
        if (granted) {
            totalScreenMs = collectScreenTimeRange(ctx, startOfDay, now, appLabels, selfPkg, screenList);
        }

        // 2. Storage Usage (Overall + Per App via StorageStatsManager)
        long totalStorage = 0L, freeStorage = 0L;
        try {
            StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
            totalStorage = sf.getTotalBytes();
            freeStorage = sf.getAvailableBytes();
        } catch (Throwable ignored) {}

        List<AppStat> storageList = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                StorageStatsManager ssm = (StorageStatsManager) ctx.getSystemService(Context.STORAGE_STATS_SERVICE);
                if (ssm != null) {
                    for (String pkg : userPkgs) {
                        try {
                            StorageStats st = ssm.queryStatsForPackage(
                                    StorageManager.UUID_DEFAULT, pkg, Process.myUserHandle());
                            long appB = st.getAppBytes();
                            long dataB = st.getDataBytes();
                            long cacheB = st.getCacheBytes();
                            long sum = appB + dataB;
                            if (sum > 0) {
                                String lbl = appLabels.getOrDefault(pkg, pkg);
                                storageList.add(new AppStat(pkg, lbl, sum, appB, dataB, cacheB));
                            }
                        } catch (Throwable ignored) {}
                    }
                    Collections.sort(storageList, (a, b) -> Long.compare(b.primaryValue, a.primaryValue));
                }
            } catch (Throwable ignored) {}
        }

        // 3. Network Data Quota Used Per App (Today & Last 30 Days)
        List<AppStat> qTodayList = new ArrayList<>();
        long qTodayTotal = 0L;
        List<AppStat> q30dList = new ArrayList<>();
        long q30dTotal = 0L;
        if (granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            qTodayTotal = collectNetworkRange(ctx, startOfDay, now, uidToPkg, appLabels, selfPkg, qTodayList);
            q30dTotal = collectNetworkRange(ctx, start30d, now, uidToPkg, appLabels, selfPkg, q30dList);
        }

        return new Snapshot(granted, totalScreenMs, screenList,
                totalStorage, freeStorage, storageList,
                qTodayTotal, qTodayList, q30dTotal, q30dList);
    }

    private static long collectNetworkRange(Context ctx, long startMs, long endMs,
                                            Map<Integer, String> uidToPkg, Map<String, String> appLabels,
                                            String selfPkg, List<AppStat> outList) {
        long grandTotal = 0L;
        try {
            NetworkStatsManager nsm = (NetworkStatsManager) ctx.getSystemService(Context.NETWORK_STATS_SERVICE);
            if (nsm == null) return 0L;
            Map<Integer, long[]> perUid = new HashMap<>();
            int[] types = {ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_ETHERNET};
            for (int type : types) {
                NetworkStats ns = null;
                try {
                    ns = nsm.querySummary(type, "", startMs, endMs);
                    if (ns == null) continue;
                    NetworkStats.Bucket b = new NetworkStats.Bucket();
                    while (ns.hasNextBucket()) {
                        ns.getNextBucket(b);
                        int uid = b.getUid();
                        if (uid <= 0) continue;
                        long rx = Math.max(0L, b.getRxBytes());
                        long tx = Math.max(0L, b.getTxBytes());
                        if (rx + tx == 0L) continue;
                        long[] acc = perUid.get(uid);
                        if (acc == null) {
                            acc = new long[]{0L, 0L};
                            perUid.put(uid, acc);
                        }
                        acc[0] += rx;
                        acc[1] += tx;
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (ns != null) {
                        try { ns.close(); } catch (Throwable ignored) {}
                    }
                }
            }
            PackageManager pm = ctx.getPackageManager();
            for (Map.Entry<Integer, long[]> e : perUid.entrySet()) {
                int uid = e.getKey();
                long rx = e.getValue()[0];
                long tx = e.getValue()[1];
                long tot = rx + tx;
                if (tot < 64 * 1024L) continue; // ignore < 64 KB noise
                grandTotal += tot;
                String pkg = uidToPkg.get(uid);
                String lbl;
                if (pkg != null && !pkg.isEmpty()) {
                    if (pkg.equals(selfPkg)) lbl = "CleanYourTV Launcher";
                    else lbl = appLabels.getOrDefault(pkg, pkg);
                } else if (uid == 1000) {
                    pkg = "android";
                    lbl = "Sistem Android";
                } else {
                    String resolvedPkg = null;
                    String resolvedLbl = null;
                    try {
                        String[] uidPkgs = pm.getPackagesForUid(uid);
                        if (uidPkgs != null && uidPkgs.length > 0 && uidPkgs[0] != null) {
                            resolvedPkg = uidPkgs[0];
                            ApplicationInfo ai = pm.getApplicationInfo(resolvedPkg, 0);
                            CharSequence cl = ai != null ? pm.getApplicationLabel(ai) : null;
                            if (cl != null && cl.length() > 0) resolvedLbl = cl.toString().trim();
                        }
                    } catch (Throwable ignored) {}
                    if (resolvedPkg != null && resolvedPkg.equals(selfPkg)) {
                        pkg = selfPkg;
                        lbl = "CleanYourTV Launcher";
                    } else if (resolvedLbl != null && !resolvedLbl.isEmpty()) {
                        pkg = resolvedPkg;
                        lbl = resolvedLbl;
                    } else {
                        String name = null;
                        try { name = pm.getNameForUid(uid); } catch (Throwable ignored) {}
                        if (name != null && name.contains(":")) name = name.substring(0, name.indexOf(':'));
                        pkg = resolvedPkg != null ? resolvedPkg : ("uid:" + uid);
                        lbl = (name != null && !name.isEmpty()) ? name : "Layanan Sistem";
                    }
                }
                outList.add(new AppStat(pkg, lbl, tot, rx, tx, 0L));
            }
            Collections.sort(outList, (a, b) -> Long.compare(b.primaryValue, a.primaryValue));
        } catch (Throwable ignored) {}
        return grandTotal;
    }

    private static boolean isSystemNoise(String pkg) {
        return pkg.equals("android")
                || pkg.equals("com.android.systemui")
                || pkg.equals("com.android.tv.settings")
                || pkg.startsWith("com.google.android.inputmethod")
                || pkg.startsWith("com.android.providers.");
    }

    static String formatDuration(long ms) {
        long mins = Math.max(0L, ms / 60_000L);
        if (mins < 1L) {
            long secs = Math.max(0L, ms / 1000L);
            return secs > 0 ? secs + "d" : "0m";
        }
        long h = mins / 60L;
        long m = mins % 60L;
        if (h > 0) return m > 0 ? (h + "j " + m + "m") : (h + "j");
        return m + "m";
    }

    static String formatBytes(long bytes) {
        if (bytes < 0L) return "0 MB";
        double kb = bytes / 1024.0;
        double mb = kb / 1024.0;
        double gb = mb / 1024.0;
        if (gb >= 1.0) return String.format(new Locale("id", "ID"), "%.2f GB", gb);
        if (mb >= 1.0) return String.format(new Locale("id", "ID"), "%.0f MB", mb);
        return String.format(new Locale("id", "ID"), "%.0f KB", Math.max(1.0, kb));
    }
}
