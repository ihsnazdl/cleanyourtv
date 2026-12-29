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
        final long earliestRecordMs;
        final boolean includesEthernet;

        QuotaResult(long totalBytes, List<AppStat> apps, long startMs, long endMs,
                    long earliestRecordMs, boolean includesEthernet) {
            this.totalBytes = totalBytes;
            this.apps = apps;
            this.startMs = startMs;
            this.endMs = endMs;
            this.earliestRecordMs = earliestRecordMs;
            this.includesEthernet = includesEthernet;
        }
    }

    static final class ScreenTimeResult {
        final long totalMs;
        final List<AppStat> apps;
        final long startMs;
        final long endMs;
        final long earliestRecordMs;

        ScreenTimeResult(long totalMs, List<AppStat> apps, long startMs, long endMs, long earliestRecordMs) {
            this.totalMs = totalMs;
            this.apps = apps;
            this.startMs = startMs;
            this.endMs = endMs;
            this.earliestRecordMs = earliestRecordMs;
        }
    }

    static final class Snapshot {
        final boolean usageAccessGranted;
        final long totalScreenTimeMs;
        final List<AppStat> screenTimeApps;
        final long earliestScreenRecordMs;
        final long storageTotalBytes;
        final long storageFreeBytes;
        final List<AppStat> storageApps;
        final long quotaTodayBytes;
        final List<AppStat> quotaTodayApps;
        final long quota30dBytes;
        final List<AppStat> quota30dApps;
        final long earliestQuotaRecordMs;
        final boolean quotaIncludesEthernet;
        final long updatedAtMs;

        Snapshot(boolean usageAccessGranted,
                 long totalScreenTimeMs, List<AppStat> screenTimeApps, long earliestScreenRecordMs,
                 long storageTotalBytes, long storageFreeBytes, List<AppStat> storageApps,
                 long quotaTodayBytes, List<AppStat> quotaTodayApps,
                 long quota30dBytes, List<AppStat> quota30dApps,
                 long earliestQuotaRecordMs, boolean quotaIncludesEthernet) {
            this.usageAccessGranted = usageAccessGranted;
            this.totalScreenTimeMs = totalScreenTimeMs;
            this.screenTimeApps = screenTimeApps;
            this.earliestScreenRecordMs = earliestScreenRecordMs;
            this.storageTotalBytes = storageTotalBytes;
            this.storageFreeBytes = storageFreeBytes;
            this.storageApps = storageApps;
            this.quotaTodayBytes = quotaTodayBytes;
            this.quotaTodayApps = quotaTodayApps;
            this.quota30dBytes = quota30dBytes;
            this.quota30dApps = quota30dApps;
            this.earliestQuotaRecordMs = earliestQuotaRecordMs;
            this.quotaIncludesEthernet = quotaIncludesEthernet;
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
            long[] earliestRef = new long[]{0L};
            boolean[] ethRef = new boolean[]{false};
            try {
                if (hasUsageAccess(appCtx) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PackageManager pm = appCtx.getPackageManager();
                    String selfPkg = appCtx.getPackageName();
                    Map<String, String> appLabels = new HashMap<>();
                    Map<Integer, String> uidToPkg = new HashMap<>();
                    buildAppMaps(pm, selfPkg, appLabels, uidToPkg, null);
                    total = collectNetworkRange(appCtx, startMs, endMs, uidToPkg, appLabels, selfPkg, out, earliestRef, ethRef);
                }
            } catch (Throwable t) {
                Log.w(TAG, "queryQuotaRange failed: " + t);
            }
            QuotaResult res = new QuotaResult(total, out, startMs, endMs, earliestRef[0], ethRef[0]);
            if (main != null) main.post(() -> cb.accept(res));
            else cb.accept(res);
        });
    }

    private static final String LEDGER_PREFS = "tvhome_screentime_ledger_v2";
    private static final String LEDGER_KEY = "daily_json";
    private static final String QUOTA_LEDGER_PREFS = "tvhome_quota_ledger_v1";
    private static final String QUOTA_LEDGER_KEY = "daily_json";

    /** Queries real Screen Time for any custom [startMs, endMs] window with exact event replay + strict bucket bounds + persistent daily ledger. */
    void queryScreenTimeRangeAsync(long startMs, long endMs, Handler main, java.util.function.Consumer<ScreenTimeResult> cb) {
        if (io.isShutdown() || cb == null) return;
        io.execute(() -> {
            List<AppStat> out = new ArrayList<>();
            long total = 0L;
            long[] earliestRef = new long[]{0L};
            try {
                if (hasUsageAccess(appCtx)) {
                    PackageManager pm = appCtx.getPackageManager();
                    String selfPkg = appCtx.getPackageName();
                    Map<String, String> appLabels = new HashMap<>();
                    Map<Integer, String> uidToPkg = new HashMap<>();
                    buildAppMaps(pm, selfPkg, appLabels, uidToPkg, null);
                    total = collectScreenTimeRange(appCtx, startMs, endMs, appLabels, selfPkg, out, earliestRef);
                }
            } catch (Throwable t) {
                Log.w(TAG, "queryScreenTimeRange failed: " + t);
            }
            ScreenTimeResult res = new ScreenTimeResult(total, out, startMs, endMs, earliestRef[0]);
            if (main != null) main.post(() -> cb.accept(res));
            else cb.accept(res);
        });
    }

    private static long collectScreenTimeRange(Context ctx, long startMs, long endMs,
                                               Map<String, String> appLabels, String selfPkg,
                                               List<AppStat> outList, long[] earliestOut) {
        if (endMs <= startMs) return 0L;
        long now = System.currentTimeMillis();
        long clampedEnd = Math.min(endMs, now);
        if (clampedEnd <= startMs) return 0L;

        Map<String, Long> perPkg = new HashMap<>();
        long earliestSeen = Long.MAX_VALUE;
        long todayStart = startOfDayMs(0);
        boolean isPureToday = (startMs >= todayStart - 60_000L && clampedEnd >= todayStart);
        try {
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm != null) {
                // Discover earliest timestamp in system daily stats for honest transparency
                long sysEarliest = findEarliestSystemUsageTs(usm, now);
                if (sysEarliest > 0L && sysEarliest < earliestSeen) earliestSeen = sysEarliest;

                // Fast & exact path for "Today" when Android's in-memory daily bucket starts on or after today 00:00
                // (matches Android's authoritative totalTimeUsed to the second!)
                boolean usedAuthoritativeDaily = false;
                if (isPureToday) {
                    List<UsageStats> todayDaily = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startMs, clampedEnd);
                    if (todayDaily != null) {
                        Map<String, Long> exactDaily = new HashMap<>();
                        boolean allBucketsStrictlyToday = true;
                        boolean anyNonZero = false;
                        for (UsageStats u : todayDaily) {
                            if (u == null) continue;
                            long fg = u.getTotalTimeInForeground();
                            if (fg < 5_000L) continue;
                            long bStart = u.getFirstTimeStamp();
                            long bEnd = u.getLastTimeStamp();
                            if (bEnd <= startMs || bStart >= clampedEnd + 60_000L) continue;
                            // If a bucket started yesterday (straddles midnight), fall back to event replay
                            if (bStart < todayStart - 60_000L) {
                                allBucketsStrictlyToday = false;
                                break;
                            }
                            String p = u.getPackageName();
                            if (p == null || p.equals(selfPkg) || isSystemNoise(p)) continue;
                            exactDaily.put(p, exactDaily.getOrDefault(p, 0L) + fg);
                            anyNonZero = true;
                            if (bStart > 1_577_836_800_000L && bStart < earliestSeen) earliestSeen = bStart;
                        }
                        if (allBucketsStrictlyToday && anyNonZero) {
                            perPkg.putAll(exactDaily);
                            usedAuthoritativeDaily = true;
                        }
                    }
                }

                if (!usedAuthoritativeDaily) {
                    // 1. Exact millisecond event replay strictly inside [startMs, clampedEnd]
                    long eventWindowFloor = Math.max(startMs, now - 48L * 3_600_000L);
                    Map<String, Long> eventMs = new HashMap<>();
                    long earliestEventInRange = Long.MAX_VALUE;
                    if (clampedEnd > eventWindowFloor) {
                        earliestEventInRange = replayUsageEvents(usm, eventWindowFloor, clampedEnd, selfPkg, eventMs);
                        if (earliestEventInRange < earliestSeen) earliestSeen = earliestEventInRange;
                    }

                    // 2. Historical buckets strictly BEFORE the event window (or when event replay returned nothing)
                    boolean needBuckets = (startMs < eventWindowFloor) || eventMs.isEmpty();
                    long bucketEnd = (!eventMs.isEmpty() && earliestEventInRange < Long.MAX_VALUE)
                            ? Math.min(clampedEnd, Math.max(startMs, earliestEventInRange))
                            : clampedEnd;

                    Map<String, Long> bucketMs = new HashMap<>();
                    if (needBuckets && bucketEnd > startMs) {
                        List<UsageStats> daily = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startMs, bucketEnd);
                        long coveredMinStart = Long.MAX_VALUE;
                        if (daily != null) {
                            for (UsageStats u : daily) {
                                if (u == null) continue;
                                long bStart = u.getFirstTimeStamp();
                                long bEnd = u.getLastTimeStamp();
                                if (bEnd <= bStart) continue;
                                // STRICT overlap check: reject buckets completely outside [startMs, bucketEnd]!
                                if (bStart >= bucketEnd || bEnd <= startMs) continue;
                                long lastUsed = u.getLastTimeUsed();
                                if (lastUsed > 0L && lastUsed < startMs) continue;
                                // Reject buckets whose activity only happened AFTER bucketEnd
                                if (bStart < startMs && lastUsed > bucketEnd && bEnd > bucketEnd) continue;
                                String p = u.getPackageName();
                                if (p == null || p.equals(selfPkg) || isSystemNoise(p)) continue;
                                long fg = u.getTotalTimeInForeground();
                                if (fg < 5_000L) continue;
                                long ovStart = Math.max(bStart, startMs);
                                long ovEnd = Math.min(bEnd, bucketEnd);
                                if (ovEnd <= ovStart) continue;
                                long bucketDur = Math.max(1L, bEnd - bStart);
                                long ovDur = ovEnd - ovStart;
                                long contrib = (ovDur >= bucketDur - 60_000L) ? fg : Math.round(fg * (ovDur / (double) bucketDur));
                                if (contrib >= 5_000L) {
                                    bucketMs.put(p, bucketMs.getOrDefault(p, 0L) + contrib);
                                    if (bStart < coveredMinStart) coveredMinStart = bStart;
                                }
                            }
                        }
                        // Only query WEEKLY/MONTHLY for history strictly older than the earliest daily bucket
                        long olderEnd = coveredMinStart < Long.MAX_VALUE ? Math.min(bucketEnd, coveredMinStart) : bucketEnd;
                        if (startMs < olderEnd - 86_400_000L) {
                            int olderInterval = (olderEnd - startMs) > 21L * 86_400_000L
                                    ? UsageStatsManager.INTERVAL_MONTHLY
                                    : UsageStatsManager.INTERVAL_WEEKLY;
                            List<UsageStats> older = usm.queryUsageStats(olderInterval, startMs, olderEnd);
                            if (older != null) {
                                for (UsageStats u : older) {
                                    if (u == null) continue;
                                    long bStart = u.getFirstTimeStamp();
                                    long bEnd = u.getLastTimeStamp();
                                    if (bEnd <= bStart || bStart >= olderEnd || bEnd <= startMs) continue;
                                    long lastUsed = u.getLastTimeUsed();
                                    if (lastUsed > 0L && lastUsed < startMs) continue;
                                    String p = u.getPackageName();
                                    if (p == null || p.equals(selfPkg) || isSystemNoise(p)) continue;
                                    long fg = u.getTotalTimeInForeground();
                                    if (fg < 5_000L) continue;
                                    long ovStart = Math.max(bStart, startMs);
                                    long ovEnd = Math.min(bEnd, olderEnd);
                                    if (ovEnd <= ovStart) continue;
                                    long bucketDur = Math.max(1L, bEnd - bStart);
                                    long ovDur = ovEnd - ovStart;
                                    long contrib = (ovDur >= bucketDur - 60_000L) ? fg : Math.round(fg * (ovDur / (double) bucketDur));
                                    if (contrib >= 5_000L) {
                                        bucketMs.put(p, bucketMs.getOrDefault(p, 0L) + contrib);
                                    }
                                }
                            }
                        }
                    }

                    // Combine exact recent event replay + strictly non-overlapping historical buckets
                    for (Map.Entry<String, Long> e : bucketMs.entrySet()) {
                        perPkg.put(e.getKey(), perPkg.getOrDefault(e.getKey(), 0L) + e.getValue());
                    }
                    for (Map.Entry<String, Long> e : eventMs.entrySet()) {
                        perPkg.put(e.getKey(), perPkg.getOrDefault(e.getKey(), 0L) + e.getValue());
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 3. Merge with persistent 90-day local daily ledger (protects history across STB reboots/clock resets!)
        // IMPORTANT: Ledger is stored per calendar day (yyyy-MM-dd), so only add days STRICTLY BEFORE
        // the calendar day of sysFloor (yesterday 23:59:59 or earlier) — NEVER re-add the same calendar day!
        long[] ledgerEarliest = new long[]{0L};
        long sysFloor = (earliestSeen < Long.MAX_VALUE) ? earliestSeen : Long.MAX_VALUE;
        if (sysFloor < Long.MAX_VALUE) {
            long preSysDayEnd = startOfCalendarDayMs(sysFloor) - 1L;
            if (preSysDayEnd >= startMs) {
                long preEnd = Math.min(clampedEnd, preSysDayEnd);
                Map<String, Long> preLedger = readLedgerRange(ctx, startMs, preEnd, selfPkg, ledgerEarliest);
                for (Map.Entry<String, Long> e : preLedger.entrySet()) {
                    perPkg.put(e.getKey(), perPkg.getOrDefault(e.getKey(), 0L) + e.getValue());
                }
            }
        }
        Map<String, Long> fullLedger = readLedgerRange(ctx, startMs, clampedEnd, selfPkg, ledgerEarliest);
        if (ledgerEarliest[0] > 0L && ledgerEarliest[0] < earliestSeen) earliestSeen = ledgerEarliest[0];
        for (Map.Entry<String, Long> e : fullLedger.entrySet()) {
            long cur = perPkg.getOrDefault(e.getKey(), 0L);
            if (e.getValue() > cur) perPkg.put(e.getKey(), e.getValue());
        }

        long totalScreenMs = 0L;
        for (Map.Entry<String, Long> e : perPkg.entrySet()) {
            long v = e.getValue();
            if (v < 5_000L) continue;
            totalScreenMs += v;
            String lbl = appLabels.getOrDefault(e.getKey(), e.getKey());
            outList.add(new AppStat(e.getKey(), lbl, v, 0, 0, 0));
        }
        Collections.sort(outList, (a, b) -> Long.compare(b.primaryValue, a.primaryValue));
        if (earliestOut != null && earliestOut.length > 0) {
            earliestOut[0] = (earliestSeen < Long.MAX_VALUE) ? earliestSeen : 0L;
        }
        return totalScreenMs;
    }

    /** Exact millisecond foreground replay from Android UsageEvents strictly clamped to [startMs, endMs]. */
    private static long replayUsageEvents(UsageStatsManager usm, long startMs, long endMs,
                                          String selfPkg, Map<String, Long> outMs) {
        long earliest = Long.MAX_VALUE;
        try {
            long queryFrom = Math.max(0L, startMs - 2L * 3_600_000L);
            android.app.usage.UsageEvents events = usm.queryEvents(queryFrom, endMs);
            if (events == null) return Long.MAX_VALUE;
            android.app.usage.UsageEvents.Event ev = new android.app.usage.UsageEvents.Event();
            // Track active resumed Activity classes per package so ACTIVITY_STOPPED from a previous
            // Activity never prematurely closes a newly resumed Activity inside the same app!
            Map<String, Long> openSince = new HashMap<>();
            Map<String, Set<String>> activeClasses = new HashMap<>();
            long now = System.currentTimeMillis();
            while (events.hasNextEvent()) {
                events.getNextEvent(ev);
                long ts = ev.getTimeStamp();
                if (ts < queryFrom || ts > endMs) continue;
                int type = ev.getEventType();
                String pkg = ev.getPackageName();
                if (type == android.app.usage.UsageEvents.Event.SCREEN_NON_INTERACTIVE
                        || type == android.app.usage.UsageEvents.Event.DEVICE_SHUTDOWN) {
                    for (Map.Entry<String, Long> oe : openSince.entrySet()) {
                        addClampedSpan(oe.getKey(), oe.getValue(), ts, startMs, endMs, selfPkg, outMs);
                    }
                    openSince.clear();
                    activeClasses.clear();
                    continue;
                }
                if (pkg == null || pkg.isEmpty()) continue;
                if (ts >= startMs && ts < earliest) earliest = ts;
                String cls = ev.getClassName() != null ? ev.getClassName() : "*";

                if (type == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND /* ACTIVITY_RESUMED */) {
                    // If a different package resumed (and isn't transient system IME), close prior open package
                    if (!openSince.isEmpty() && !openSince.containsKey(pkg) && !isSystemNoise(pkg)) {
                        for (Map.Entry<String, Long> oe : openSince.entrySet()) {
                            addClampedSpan(oe.getKey(), oe.getValue(), ts, startMs, endMs, selfPkg, outMs);
                        }
                        openSince.clear();
                        activeClasses.clear();
                    }
                    Set<String> set = activeClasses.get(pkg);
                    if (set == null) {
                        set = new HashSet<>();
                        activeClasses.put(pkg, set);
                    }
                    set.add(cls);
                    openSince.putIfAbsent(pkg, ts);
                } else if (type == android.app.usage.UsageEvents.Event.MOVE_TO_BACKGROUND /* ACTIVITY_PAUSED */) {
                    Set<String> set = activeClasses.get(pkg);
                    if (set != null) {
                        set.remove(cls);
                        if (set.isEmpty()) activeClasses.remove(pkg);
                    }
                    if (!activeClasses.containsKey(pkg)) {
                        Long started = openSince.remove(pkg);
                        if (started != null) {
                            addClampedSpan(pkg, started, ts, startMs, endMs, selfPkg, outMs);
                        }
                    }
                }
            }
            if (Math.abs(now - endMs) < 90_000L) {
                for (Map.Entry<String, Long> oe : openSince.entrySet()) {
                    addClampedSpan(oe.getKey(), oe.getValue(), endMs, startMs, endMs, selfPkg, outMs);
                }
            }
        } catch (Throwable ignored) {}
        return earliest;
    }

    private static long startOfDayMs(int daysAgo) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (daysAgo > 0) cal.add(Calendar.DAY_OF_YEAR, -daysAgo);
        return cal.getTimeInMillis();
    }

    private static long startOfCalendarDayMs(long tsMs) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(tsMs);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static void addClampedSpan(String pkg, long fromTs, long toTs, long winStart, long winEnd,
                                       String selfPkg, Map<String, Long> outMs) {
        if (pkg == null || pkg.equals(selfPkg) || isSystemNoise(pkg)) return;
        long a = Math.max(fromTs, winStart);
        long b = Math.min(toTs, winEnd);
        long dur = b - a;
        // Sanity cap single uninterrupted session at 12h to guard against missing PAUSED events across sleep
        if (dur > 0L && dur <= 12L * 3_600_000L) {
            outMs.put(pkg, outMs.getOrDefault(pkg, 0L) + dur);
        }
    }

    private static long findEarliestSystemUsageTs(UsageStatsManager usm, long now) {
        long minTs = Long.MAX_VALUE;
        try {
            List<UsageStats> list = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 90L * 86_400_000L, now);
            if (list != null) {
                for (UsageStats u : list) {
                    if (u != null && u.getTotalTimeInForeground() >= 5_000L && u.getFirstTimeStamp() > 1_577_836_800_000L) {
                        if (u.getFirstTimeStamp() < minTs) minTs = u.getFirstTimeStamp();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return minTs < Long.MAX_VALUE ? minTs : 0L;
    }

    private static String ymdOf(long ms) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new java.util.Date(ms));
    }

    private static void saveTodayToLedger(Context ctx, long todayStartMs, List<AppStat> todayApps) {
        if (ctx == null || todayApps == null || todayApps.isEmpty()) return;
        try {
            android.content.SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(LEDGER_PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(LEDGER_KEY, "{}");
            org.json.JSONObject root = new org.json.JSONObject(raw);
            String todayKey = ymdOf(todayStartMs);
            org.json.JSONObject dayObj = root.optJSONObject(todayKey);
            if (dayObj == null) dayObj = new org.json.JSONObject();
            for (AppStat st : todayApps) {
                if (st.primaryValue < 5_000L) continue;
                long prev = dayObj.optLong(st.pkg, 0L);
                if (st.primaryValue > prev) dayObj.put(st.pkg, st.primaryValue);
            }
            root.put(todayKey, dayObj);
            // Prune entries older than 90 days so SharedPreferences stays tiny (< 8 KB)
            String cutoffKey = ymdOf(todayStartMs - 90L * 86_400_000L);
            java.util.Iterator<String> it = root.keys();
            List<String> toDrop = new ArrayList<>();
            while (it.hasNext()) {
                String k = it.next();
                if (k.compareTo(cutoffKey) < 0) toDrop.add(k);
            }
            for (String k : toDrop) root.remove(k);
            sp.edit().putString(LEDGER_KEY, root.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static Map<String, Long> readLedgerRange(Context ctx, long startMs, long endMs,
                                                     String selfPkg, long[] earliestOut) {
        Map<String, Long> out = new HashMap<>();
        try {
            android.content.SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(LEDGER_PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(LEDGER_KEY, "{}");
            org.json.JSONObject root = new org.json.JSONObject(raw);
            String startKey = ymdOf(startMs);
            String endKey = ymdOf(endMs);
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            long earliest = Long.MAX_VALUE;
            java.util.Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String dk = it.next();
                try {
                    java.util.Date dd = sdf.parse(dk);
                    if (dd != null && dd.getTime() < earliest) earliest = dd.getTime();
                } catch (Throwable ignored) {}
                if (dk.compareTo(startKey) < 0 || dk.compareTo(endKey) > 0) continue;
                org.json.JSONObject dayObj = root.optJSONObject(dk);
                if (dayObj == null) continue;
                java.util.Iterator<String> pkIt = dayObj.keys();
                while (pkIt.hasNext()) {
                    String pkg = pkIt.next();
                    if (pkg.equals(selfPkg) || isSystemNoise(pkg)) continue;
                    long v = dayObj.optLong(pkg, 0L);
                    if (v >= 5_000L) out.put(pkg, out.getOrDefault(pkg, 0L) + v);
                }
            }
            if (earliestOut != null && earliestOut.length > 0) {
                earliestOut[0] = earliest < Long.MAX_VALUE ? earliest : 0L;
            }
        } catch (Throwable ignored) {}
        return out;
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
        long startOfDay = startOfDayMs(0);
        long start30d = startOfDayMs(29);

        long totalScreenMs = 0L;
        long[] earliestScreen = new long[]{0L};
        List<AppStat> screenList = new ArrayList<>();
        if (granted) {
            totalScreenMs = collectScreenTimeRange(ctx, startOfDay, now, appLabels, selfPkg, screenList, earliestScreen);
            saveTodayToLedger(ctx, startOfDay, screenList);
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

        // 3. Network Data Quota Used Per App (Today & Last 30 Days — Wi-Fi + Ethernet)
        List<AppStat> qTodayList = new ArrayList<>();
        long qTodayTotal = 0L;
        List<AppStat> q30dList = new ArrayList<>();
        long q30dTotal = 0L;
        long[] earliestQuota = new long[]{0L};
        boolean[] ethIncluded = new boolean[]{false};
        if (granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            qTodayTotal = collectNetworkRange(ctx, startOfDay, now, uidToPkg, appLabels, selfPkg, qTodayList, null, ethIncluded);
            saveTodayQuotaToLedger(ctx, startOfDay, qTodayList);
            q30dTotal = collectNetworkRange(ctx, start30d, now, uidToPkg, appLabels, selfPkg, q30dList, earliestQuota, ethIncluded);
        }

        return new Snapshot(granted, totalScreenMs, screenList, earliestScreen[0],
                totalStorage, freeStorage, storageList,
                qTodayTotal, qTodayList, q30dTotal, q30dList,
                earliestQuota[0], ethIncluded[0]);
    }

    private static final class EthBucket {
        final int uid;
        final long startMs;
        final long endMs;
        final long rx;
        final long tx;

        EthBucket(int uid, long startMs, long endMs, long rx, long tx) {
            this.uid = uid;
            this.startMs = startMs;
            this.endMs = endMs;
            this.rx = rx;
            this.tx = tx;
        }
    }

    private static final Object ETH_CACHE_LOCK = new Object();
    private static List<EthBucket> cachedEthBuckets = null;
    private static long cachedEthAtMs = 0L;
    private static long cachedEthEarliestMs = 0L;
    private static long rootBlockedUntilMs = 0L;

    /**
     * Reads per-UID Ethernet buckets on Android 6-10 (where NetworkStatsManager.querySummary(TYPE_ETHERNET)
     * throws IllegalArgumentException) via rooted `dumpsys netstats --full --uid`, cached 60s in RAM.
     */
    private static boolean collectEthernetViaRoot(long startMs, long endMs,
                                                  Map<Integer, long[]> perUid,
                                                  long[] earliestRef) {
        long now = System.currentTimeMillis();
        List<EthBucket> buckets;
        long globalEarliest;
        synchronized (ETH_CACHE_LOCK) {
            if (cachedEthBuckets != null && (now - cachedEthAtMs) < CACHE_TTL_MS) {
                buckets = cachedEthBuckets;
                globalEarliest = cachedEthEarliestMs;
            } else if (now < rootBlockedUntilMs) {
                return false;
            } else {
                List<EthBucket> parsed = new ArrayList<>();
                long minTs = Long.MAX_VALUE;
                boolean ok = false;
                java.lang.Process proc = null;
                try {
                    proc = new ProcessBuilder("su", "-c", "dumpsys netstats --full --uid")
                            .redirectErrorStream(false)
                            .start();
                    java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(proc.getInputStream()), 32768);
                    String line;
                    boolean inUidStats = false;
                    boolean wantEth = false;
                    int curUid = -1;
                    long curBucketDurMs = 7_200_000L;
                    // Ignore pre-2024 bogus pre-NTP boot timestamps (e.g. HG680FJ 2023-12-15) when clock is >= 2024
                    long minValidTs = now >= 1_704_067_200_000L ? 1_704_067_200_000L : 1_577_836_800_000L;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("UID stats:")) {
                            inUidStats = true;
                            continue;
                        }
                        if (inUidStats && line.startsWith("UID tag stats:")) {
                            break;
                        }
                        if (!inUidStats) continue;
                        if (line.contains("ident=")) {
                            wantEth = line.contains("type=ETHERNET")
                                    && line.contains("tag=0x0")
                                    && (line.contains("set=DEFAULT") || line.contains("set=FOREGROUND"));
                            curUid = wantEth ? parseIntToken(line, "uid=") : -1;
                            if (curUid <= 0) wantEth = false;
                            curBucketDurMs = 7_200_000L;
                            continue;
                        }
                        if (!wantEth) continue;
                        int bdIdx = line.indexOf("bucketDuration=");
                        if (bdIdx >= 0) {
                            long bdSec = parseLongAfter(line, bdIdx + 15);
                            if (bdSec > 0L) curBucketDurMs = bdSec * 1000L;
                            continue;
                        }
                        int stIdx = line.indexOf("st=");
                        if (stIdx >= 0) {
                            long stSec = parseLongAfter(line, stIdx + 3);
                            long stMs = stSec * 1000L;
                            if (stMs < minValidTs) continue;
                            int rbIdx = line.indexOf("rb=", stIdx);
                            int tbIdx = line.indexOf("tb=", stIdx);
                            if (rbIdx < 0 || tbIdx < 0) continue;
                            long rx = Math.max(0L, parseLongAfter(line, rbIdx + 3));
                            long tx = Math.max(0L, parseLongAfter(line, tbIdx + 3));
                            if (rx + tx == 0L) continue;
                            parsed.add(new EthBucket(curUid, stMs, stMs + curBucketDurMs, rx, tx));
                            if (stMs < minTs) minTs = stMs;
                        }
                    }
                    br.close();
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        ok = proc.waitFor(4, java.util.concurrent.TimeUnit.SECONDS) && proc.exitValue() == 0;
                    } else {
                        ok = proc.waitFor() == 0;
                    }
                } catch (Throwable ignored) {
                    ok = false;
                } finally {
                    if (proc != null) {
                        try { proc.destroyForcibly(); } catch (Throwable ignored) {}
                    }
                }
                if (!ok) {
                    rootBlockedUntilMs = now + 600_000L;
                    return false;
                }
                cachedEthBuckets = parsed;
                cachedEthAtMs = now;
                cachedEthEarliestMs = (minTs < Long.MAX_VALUE) ? minTs : 0L;
                buckets = parsed;
                globalEarliest = cachedEthEarliestMs;
            }
        }
        if (globalEarliest > 0L && earliestRef != null && earliestRef.length > 0) {
            if (earliestRef[0] == 0L || globalEarliest < earliestRef[0]) earliestRef[0] = globalEarliest;
        }
        for (EthBucket eb : buckets) {
            // Strict window check: bucket must intersect [startMs, endMs]
            if (eb.endMs <= startMs || eb.startMs >= endMs) continue;
            long[] acc = perUid.get(eb.uid);
            if (acc == null) {
                acc = new long[]{0L, 0L};
                perUid.put(eb.uid, acc);
            }
            acc[0] += eb.rx;
            acc[1] += eb.tx;
        }
        return true;
    }

    private static int parseIntToken(String line, String key) {
        int i = line.indexOf(key);
        if (i < 0) return -1;
        return (int) parseLongAfter(line, i + key.length());
    }

    private static long parseLongAfter(String s, int pos) {
        int n = s.length();
        boolean neg = false;
        if (pos < n && s.charAt(pos) == '-') {
            neg = true;
            pos++;
        }
        long v = 0L;
        boolean any = false;
        while (pos < n) {
            char c = s.charAt(pos);
            if (c < '0' || c > '9') break;
            v = v * 10L + (c - '0');
            any = true;
            pos++;
        }
        return any ? (neg ? -v : v) : -1L;
    }

    private static void saveTodayQuotaToLedger(Context ctx, long todayStartMs, List<AppStat> todayApps) {
        if (ctx == null || todayApps == null || todayApps.isEmpty()) return;
        try {
            android.content.SharedPreferences sp = ctx.getApplicationContext()
                    .getSharedPreferences(QUOTA_LEDGER_PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(QUOTA_LEDGER_KEY, "{}");
            org.json.JSONObject root = new org.json.JSONObject(raw);
            String todayKey = ymdOf(todayStartMs);
            org.json.JSONObject dayObj = root.optJSONObject(todayKey);
            if (dayObj == null) dayObj = new org.json.JSONObject();
            int cap = Math.min(25, todayApps.size());
            for (int i = 0; i < cap; i++) {
                AppStat st = todayApps.get(i);
                if (st.primaryValue < 64 * 1024L || st.pkg == null || st.pkg.isEmpty()) continue;
                org.json.JSONArray prev = dayObj.optJSONArray(st.pkg);
                long prevTot = (prev != null && prev.length() >= 2) ? (prev.optLong(0) + prev.optLong(1)) : 0L;
                if (st.primaryValue > prevTot) {
                    org.json.JSONArray arr = new org.json.JSONArray();
                    arr.put(st.extra1);
                    arr.put(st.extra2);
                    dayObj.put(st.pkg, arr);
                }
            }
            root.put(todayKey, dayObj);
            String cutoffKey = ymdOf(todayStartMs - 90L * 86_400_000L);
            java.util.Iterator<String> it = root.keys();
            List<String> toDrop = new ArrayList<>();
            while (it.hasNext()) {
                String k = it.next();
                if (k.compareTo(cutoffKey) < 0) toDrop.add(k);
            }
            for (String k : toDrop) root.remove(k);
            sp.edit().putString(QUOTA_LEDGER_KEY, root.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static long collectNetworkRange(Context ctx, long startMs, long endMs,
                                            Map<Integer, String> uidToPkg, Map<String, String> appLabels,
                                            String selfPkg, List<AppStat> outList,
                                            long[] earliestOut, boolean[] includesEthOut) {
        long grandTotal = 0L;
        long now = System.currentTimeMillis();
        long minValidTs = now >= 1_704_067_200_000L ? 1_704_067_200_000L : 1_577_836_800_000L;
        long[] earliestRef = new long[]{0L};
        boolean ethIncluded = false;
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
                    if (type == ConnectivityManager.TYPE_ETHERNET) ethIncluded = true;
                    NetworkStats.Bucket b = new NetworkStats.Bucket();
                    while (ns.hasNextBucket()) {
                        ns.getNextBucket(b);
                        int uid = b.getUid();
                        if (uid <= 0) continue;
                        long bStart = b.getStartTimeStamp();
                        long bEnd = b.getEndTimeStamp();
                        // Guard against bogus pre-NTP boot buckets (e.g. 2023-12-15 on no-RTC STB)
                        if (bEnd > 0L && bEnd < minValidTs) continue;
                        long rx = Math.max(0L, b.getRxBytes());
                        long tx = Math.max(0L, b.getTxBytes());
                        if (rx + tx == 0L) continue;
                        if (bStart >= minValidTs && (earliestRef[0] == 0L || bStart < earliestRef[0])) {
                            earliestRef[0] = bStart;
                        }
                        long[] acc = perUid.get(uid);
                        if (acc == null) {
                            acc = new long[]{0L, 0L};
                            perUid.put(uid, acc);
                        }
                        acc[0] += rx;
                        acc[1] += tx;
                    }
                } catch (Throwable ignored) {
                    // Android 6-10 throws IllegalArgumentException for TYPE_ETHERNET — handled via root fallback below
                } finally {
                    if (ns != null) {
                        try { ns.close(); } catch (Throwable ignored) {}
                    }
                }
            }
            if (!ethIncluded) {
                ethIncluded = collectEthernetViaRoot(startMs, endMs, perUid, earliestRef);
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
        if (earliestOut != null && earliestOut.length > 0) earliestOut[0] = earliestRef[0];
        if (includesEthOut != null && includesEthOut.length > 0) includesEthOut[0] = ethIncluded;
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
