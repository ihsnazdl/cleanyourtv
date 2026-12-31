package com.gathin.tvhome;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Lightweight 1-click RAM & cache cleaner tailored for 2 GB Android TV boxes (HG680FJ).
 * Preserves CleanYourTV, Sparkle TV, Prayer Times, Game Day, Weather, and Sleep Timer.
 */
final class TvBooster {
    private static final Set<String> KEEP_PKGS = new HashSet<>(Arrays.asList(
            "com.gathin.tvhome",
            "zank.remote",
            "se.hedekonsult.sparkle",
            "com.majnioui.tv.prayer",
            "io.github.justinnewman.gameday",
            "io.github.sumyabazar1.weather",
            "io.github.luyzfernando08.sleeptimer",
            "com.google.android.katniss"
    ));

    private static final Set<String> NEVER_FORCE_STOP = new HashSet<>(Arrays.asList(
            "com.gathin.tvhome",
            "zank.remote",
            "com.android.systemui",
            "com.google.android.katniss",
            "com.google.android.inputmethod.latin",
            "com.android.inputmethod.latin",
            "com.google.android.gms",
            "com.android.tv.settings"
    ));

    static final class Result {
        final long freedRamMb;
        final long availRamMb;
        final long clearedCacheKb;
        final int killedApps;

        Result(long freedRamMb, long availRamMb, long clearedCacheKb, int killedApps) {
            this.freedRamMb = freedRamMb;
            this.availRamMb = availRamMb;
            this.clearedCacheKb = clearedCacheKb;
            this.killedApps = killedApps;
        }

        String summary() {
            StringBuilder sb = new StringBuilder("RAM tersedia ").append(availRamMb).append(" MB");
            if (freedRamMb > 0) sb.append(" (+").append(freedRamMb).append(" MB lega)");
            if (killedApps > 0) sb.append(" · ").append(killedApps).append(" app latar dibersihkan");
            if (clearedCacheKb > 0) sb.append(" · ").append(clearedCacheKb).append(" KB cache");
            return sb.toString();
        }
    }

    private TvBooster() {}

    static Result boost(Context ctx) {
        Context app = ctx.getApplicationContext();
        ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        long beforeMb = availMb(am);

        int killed = 0;
        if (am != null) {
            try {
                PackageManager pm = app.getPackageManager();
                List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                for (ApplicationInfo ai : apps) {
                    if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                    if (KEEP_PKGS.contains(ai.packageName)) continue;
                    try {
                        am.killBackgroundProcesses(ai.packageName);
                        killed++;
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        ChannelAutoTuner.clearLiveCache();
        long freedBytes = cleanStaleCache(app.getCacheDir());
        System.gc();
        try {
            Thread.sleep(160L);
        } catch (InterruptedException ignored) {
        }
        long afterMb = availMb(am);
        return new Result(Math.max(0L, afterMb - beforeMb), afterMb, freedBytes / 1024L, killed);
    }

    static long availMb(Context ctx) {
        ActivityManager am = (ActivityManager) ctx.getApplicationContext().getSystemService(Context.ACTIVITY_SERVICE);
        return availMb(am);
    }

    /**
     * Uses Magisk / system root (`su -c "am force-stop ..."`) when granted on rooted TV boxes
     * so background & foreground-service apps in Recent Apps are completely stopped.
     * Always protects core launcher, accessibility, and Zank Remote packages.
     * Returns count of stopped packages (>=0), or -1 if root is unavailable or denied.
     */
    static int forceStopRoot(List<String> pkgs) {
        if (pkgs == null || pkgs.isEmpty()) return 0;
        StringBuilder cmd = new StringBuilder();
        int count = 0;
        for (String pkg : pkgs) {
            if (pkg == null) continue;
            String p = pkg.trim();
            if (p.isEmpty() || NEVER_FORCE_STOP.contains(p)) continue;
            if (!p.matches("[a-zA-Z0-9._]+")) continue;
            if (count > 0) cmd.append("; ");
            cmd.append("am force-stop ").append(p);
            count++;
        }
        if (count == 0) return 0;
        Process proc = null;
        try {
            proc = new ProcessBuilder("su", "-c", cmd.toString())
                    .redirectErrorStream(true)
                    .start();
            boolean finished = proc.waitFor(3500L, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return -1;
            }
            return proc.exitValue() == 0 ? count : -1;
        } catch (Throwable ignored) {
            return -1;
        } finally {
            if (proc != null) {
                try { proc.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private static long availMb(ActivityManager am) {
        if (am == null) return 0L;
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem / (1024L * 1024L);
    }

    private static long cleanStaleCache(File dir) {
        if (dir == null || !dir.exists()) return 0L;
        long cutoff = System.currentTimeMillis() - 6 * 3_600_000L;
        long freed = 0L;
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        for (File f : files) {
            String n = f.getName();
            // Keep active EPG & team logos intact so Home stays instant
            if (n.startsWith("epg_") || "team_logos".equals(n)) continue;
            if (f.isFile() && f.lastModified() < cutoff) {
                long len = f.length();
                if (f.delete()) freed += len;
            }
        }
        return freed;
    }
}
