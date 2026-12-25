package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stores, parses (Indonesian voice/text natural language), and schedules exact TV show reminders.
 * Examples supported:
 *  - "jam 7.30 malam ada sinetron terikat janji di RCTI"
 *  - "19:30 Terikat Janji di RCTI"
 *  - "pukul 20.00 Persib vs Persija di Indosiar"
 *  - "10 menit lagi mulai film di Netflix"
 */
final class ShowReminders {
    private static final String TAG = "ShowReminders";
    private static final String PREFS = "tv_show_reminders";
    private static final String KEY_LIST = "items";
    static final String ACTION_FIRE = "com.gathin.tvhome.ACTION_SHOW_REMINDER";
    static final String EXTRA_ID = "rem_id";
    static final String EXTRA_TITLE = "rem_title";
    static final String EXTRA_CHANNEL = "rem_channel";
    static final String EXTRA_TIME = "rem_time";
    static final String EXTRA_SILENT = "rem_silent";

    static final class Item {
        final int id;
        final String title;
        final String channel;
        final long triggerMs;
        final String timeLabel;

        Item(int id, String title, String channel, long triggerMs, String timeLabel) {
            this.id = id;
            this.title = title;
            this.channel = channel;
            this.triggerMs = triggerMs;
            this.timeLabel = timeLabel;
        }
    }

    private static final Pattern REL_MIN = Pattern.compile(
            "(?:(\\d{1,3})\\s*(?:menit|mnt)\\s*(?:lagi)?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern REL_HOUR = Pattern.compile(
            "(?:(\\d{1,2})\\s*jam\\s*(?:lagi))", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOCK_PAT = Pattern.compile(
            "(?:(?:jam|pukul|pkl\\.?)\\s*)?(\\d{1,2})(?:[:.](\\d{2}))?\\s*(pagi|siang|sore|petang|malam|mlm|wib|wita|wit)?\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CHANNEL_PAT = Pattern.compile(
            "\\b(?:di|pada|channel|chanel|saluran|tv)\\s+([A-Za-z0-9+\\-\\s]{2,24})$",
            Pattern.CASE_INSENSITIVE);

    private ShowReminders() {}

    static List<Item> loadAll(Context ctx) {
        List<Item> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LIST, "");
        if (raw == null || raw.isEmpty()) return out;
        boolean pruned = false;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                long trig = o.optLong("triggerMs", 0L);
                if (trig < now - 120_000L) {
                    pruned = true;
                    continue;
                }
                out.add(new Item(
                        o.optInt("id", i + 1),
                        o.optString("title", "Tayangan TV"),
                        o.optString("channel", ""),
                        trig,
                        o.optString("timeLabel", "")
                ));
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(out, Comparator.comparingLong(a -> a.triggerMs));
        if (pruned) saveList(ctx, out);
        return out;
    }

    static Item addFromText(Context ctx, String rawInput) {
        Item parsed = parseNatural(rawInput);
        if (parsed == null) return null;
        List<Item> list = loadAll(ctx);
        list.add(parsed);
        Collections.sort(list, Comparator.comparingLong(a -> a.triggerMs));
        saveList(ctx, list);
        scheduleAlarm(ctx, parsed);
        return parsed;
    }

    static Item addExact(Context ctx, String title, String channel, long triggerMs) {
        if (title == null || title.trim().isEmpty()) return null;
        String hm = new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(triggerMs));
        int id = (int) (System.currentTimeMillis() & 0x7fffffff);
        Item it = new Item(id, title.trim(), channel == null ? "" : channel.trim(), triggerMs, hm);
        List<Item> list = loadAll(ctx);
        list.add(it);
        Collections.sort(list, Comparator.comparingLong(a -> a.triggerMs));
        saveList(ctx, list);
        scheduleAlarm(ctx, it);
        return it;
    }

    static void remove(Context ctx, int id) {
        List<Item> list = loadAll(ctx);
        List<Item> kept = new ArrayList<>();
        for (Item it : list) {
            if (it.id != id) kept.add(it);
        }
        saveList(ctx, kept);
        cancelAlarm(ctx, id);
    }

    static void rescheduleAll(Context ctx) {
        long now = System.currentTimeMillis();
        for (Item it : loadAll(ctx)) {
            if (it.triggerMs > now) scheduleAlarm(ctx, it);
        }
    }

    private static void saveList(Context ctx, List<Item> list) {
        JSONArray arr = new JSONArray();
        try {
            for (Item it : list) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("title", it.title);
                o.put("channel", it.channel);
                o.put("triggerMs", it.triggerMs);
                o.put("timeLabel", it.timeLabel);
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LIST, arr.toString())
                .apply();
    }

    static void scheduleAlarm(Context ctx, Item it) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ctx, ShowReminderReceiver.class);
        i.setAction(ACTION_FIRE);
        i.putExtra(EXTRA_ID, it.id);
        i.putExtra(EXTRA_TITLE, it.title);
        i.putExtra(EXTRA_CHANNEL, it.channel);
        i.putExtra(EXTRA_TIME, it.timeLabel);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 2000 + (it.id % 5000), i, flags);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, it.triggerMs, pi);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, it.triggerMs, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, it.triggerMs, pi);
            }
            Log.i(TAG, "Scheduled reminder #" + it.id + " '" + it.title + "' (" + it.channel + ") at " + new Date(it.triggerMs));
        } catch (Throwable t) {
            Log.w(TAG, "scheduleAlarm error: " + t);
        }
    }

    private static void cancelAlarm(Context ctx, int id) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ctx, ShowReminderReceiver.class);
        i.setAction(ACTION_FIRE);
        int flags = PendingIntent.FLAG_NO_CREATE
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 2000 + (id % 5000), i, flags);
        if (pi != null) {
            am.cancel(pi);
            pi.cancel();
        }
    }

    /** Natural-language parser for Indonesian TV reminder phrases. */
    static Item parseNatural(String raw) {
        if (raw == null) return null;
        String text = raw.trim().replaceAll("\\s+", " ");
        if (text.isEmpty()) return null;

        Calendar now = Calendar.getInstance();
        Calendar target = (Calendar) now.clone();
        String remaining = text;
        boolean hasTime = false;

        // 1. Relative minutes ("10 menit lagi") or hours ("1 jam lagi")
        Matcher mRelMin = REL_MIN.matcher(remaining);
        if (mRelMin.find() && remaining.toLowerCase(Locale.ROOT).contains("lagi")) {
            int mins = Integer.parseInt(mRelMin.group(1));
            target.add(Calendar.MINUTE, Math.max(1, mins));
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);
            remaining = (remaining.substring(0, mRelMin.start()) + " " + remaining.substring(mRelMin.end())).trim();
            hasTime = true;
        } else {
            Matcher mRelHr = REL_HOUR.matcher(remaining);
            if (mRelHr.find()) {
                int hrs = Integer.parseInt(mRelHr.group(1));
                target.add(Calendar.HOUR_OF_DAY, Math.max(1, hrs));
                target.set(Calendar.SECOND, 0);
                target.set(Calendar.MILLISECOND, 0);
                remaining = (remaining.substring(0, mRelHr.start()) + " " + remaining.substring(mRelHr.end())).trim();
                hasTime = true;
            }
        }

        // 2. Clock expression ("jam 7.30 malam", "19:30", "pukul 20.00", "jam 7.30")
        if (!hasTime) {
            Matcher mc = CLOCK_PAT.matcher(remaining);
            while (mc.find()) {
                String full = mc.group(0);
                String hStr = mc.group(1);
                String mStr = mc.group(2);
                String period = mc.group(3);
                boolean hasPrefix = full.toLowerCase(Locale.ROOT).startsWith("jam")
                        || full.toLowerCase(Locale.ROOT).startsWith("pukul")
                        || full.toLowerCase(Locale.ROOT).startsWith("pkl");
                // Avoid mistaking plain numbers inside show titles (e.g. "Liga 1") for clock hours
                if (!hasPrefix && mStr == null && period == null) continue;

                int hour = Integer.parseInt(hStr);
                int min = mStr != null ? Integer.parseInt(mStr) : 0;
                if (hour > 23 || min > 59) continue;

                String p = period == null ? "" : period.toLowerCase(Locale.ROOT);
                boolean forceTomorrow = remaining.toLowerCase(Locale.ROOT).contains("besok");
                if (p.equals("malam") || p.equals("mlm") || p.equals("sore") || p.equals("petang")) {
                    if (hour >= 1 && hour <= 11) hour += 12;
                } else if (p.equals("siang")) {
                    if (hour >= 1 && hour <= 5) hour += 12;
                } else if (p.equals("pagi")) {
                    if (hour == 12) hour = 0;
                } else if (hour >= 1 && hour <= 11 && !forceTomorrow) {
                    // Ambiguous 1..11 without pagi/malam: pick whichever next occurrence is upcoming today
                    Calendar amOpt = (Calendar) now.clone();
                    amOpt.set(Calendar.HOUR_OF_DAY, hour);
                    amOpt.set(Calendar.MINUTE, min);
                    amOpt.set(Calendar.SECOND, 0);
                    amOpt.set(Calendar.MILLISECOND, 0);
                    if (amOpt.getTimeInMillis() <= now.getTimeInMillis() + 30_000L) {
                        Calendar pmOpt = (Calendar) now.clone();
                        pmOpt.set(Calendar.HOUR_OF_DAY, hour + 12);
                        pmOpt.set(Calendar.MINUTE, min);
                        pmOpt.set(Calendar.SECOND, 0);
                        pmOpt.set(Calendar.MILLISECOND, 0);
                        if (pmOpt.getTimeInMillis() > now.getTimeInMillis() + 30_000L) {
                            hour += 12;
                        }
                    }
                }

                target.set(Calendar.HOUR_OF_DAY, hour);
                target.set(Calendar.MINUTE, min);
                target.set(Calendar.SECOND, 0);
                target.set(Calendar.MILLISECOND, 0);
                if (forceTomorrow || target.getTimeInMillis() <= now.getTimeInMillis() + 15_000L) {
                    target.add(Calendar.DAY_OF_YEAR, 1);
                }
                remaining = (remaining.substring(0, mc.start()) + " " + remaining.substring(mc.end())).trim();
                hasTime = true;
                break;
            }
        }

        if (!hasTime) return null;

        // 3. Extract channel/app ("di RCTI", "di Indosiar", "di Vidio", etc.)
        String channel = "";
        Matcher chm = CHANNEL_PAT.matcher(remaining);
        if (chm.find()) {
            channel = chm.group(1).trim();
            remaining = remaining.substring(0, chm.start()).trim();
        }

        // 4. Clean leading filler phrases ("ingatkan saya", "tolong ingatkan", "besok", "nanti", "ada", "tayang")
        String title = remaining
                .replaceAll("(?i)\\b(tolong|coba|buatkan|buat|pasang|setel|ingatkan|ingat|pengingat|saya|aku|nanti|besok|hari\\s+ini|untuk|mulai|akan\\s+tayang|tayang|ada)\\b", " ")
                .replaceAll("^[,\\-:.\\s]+|[,\\-:.\\s]+$", "")
                .replaceAll("\\s+", " ")
                .trim();

        if (title.isEmpty()) {
            title = channel.isEmpty() ? "Tayangan TV" : "Acara di " + channel;
        } else {
            title = Character.toUpperCase(title.charAt(0)) + title.substring(1);
        }
        if (!channel.isEmpty()) {
            // Keep short TV names uppercase (RCTI, SCTV, GTV, RTV, TVRI) and title-case others
            if (channel.length() <= 5 && channel.matches("[A-Za-z0-9]+")) {
                channel = channel.toUpperCase(Locale.ROOT);
            } else {
                channel = Character.toUpperCase(channel.charAt(0)) + channel.substring(1);
            }
        }

        String timeLabel = new SimpleDateFormat("HH:mm", Locale.ROOT).format(target.getTime());
        int id = (int) ((System.currentTimeMillis() / 100L) & 0x7FFFFF);
        return new Item(id, title, channel, target.getTimeInMillis(), timeLabel);
    }

    static String dayLabel(long triggerMs) {
        Calendar now = Calendar.getInstance();
        Calendar t = Calendar.getInstance();
        t.setTimeInMillis(triggerMs);
        if (now.get(Calendar.YEAR) == t.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR)) {
            return "Hari ini";
        }
        now.add(Calendar.DAY_OF_YEAR, 1);
        if (now.get(Calendar.YEAR) == t.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR)) {
            return "Besok";
        }
        return new SimpleDateFormat("EEE, d MMM", new Locale("id", "ID")).format(t.getTime());
    }
}
