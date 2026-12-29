package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Launcher display language manager.
 * Reads manual user selection ("locale_override" in Config.SETTINGS_NAME) first,
 * falling back to theme/config.xml locale, then the TV system language.
 */
final class LauncherLocale {
    static final String KEY_OVERRIDE = "locale_override";
    static final String[][] CHOICES = {
            {"", "Ikuti Sistem / Theme"},
            {"in", "Bahasa Indonesia"},
            {"en", "English"},
            {"ms", "Bahasa Melayu"},
            {"ar", "العربية (Arabic)"},
            {"ja", "日本語 (Japanese)"},
            {"ko", "한국어 (Korean)"},
            {"zh-CN", "中文 (Mandarin)"},
            {"vi", "Tiếng Việt"}
    };

    private static final Pattern TAG = Pattern.compile("[a-z]{2,3}(-[A-Za-z0-9]{1,8})*");

    private LauncherLocale() {
    }

    static Locale parse(String tag) {
        if (tag == null || !TAG.matcher(tag.trim()).matches()) return null;
        return Locale.forLanguageTag(tag.trim());
    }

    static String getOverride(Context ctx) {
        if (ctx == null) return "";
        try {
            return ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_OVERRIDE, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    static void setOverride(Context ctx, String tag) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        if (tag == null || tag.trim().isEmpty()) {
            ed.remove(KEY_OVERRIDE);
        } else {
            ed.putString(KEY_OVERRIDE, tag.trim());
        }
        ed.putLong(Config.SETTINGS_REVISION_KEY, sp.getLong(Config.SETTINGS_REVISION_KEY, 0L) + 1L);
        ed.apply();
    }

    static String currentTag(Context ctx) {
        String ov = getOverride(ctx);
        if (ov != null && !ov.isEmpty()) return ov;
        try {
            Locale def = ctx.getResources().getConfiguration().locale;
            return def != null ? def.getLanguage() : "in";
        } catch (Throwable ignored) {
            return "in";
        }
    }

    static String displayName(String tag) {
        String t = tag == null ? "" : tag.trim();
        for (String[] row : CHOICES) {
            if (row[0].equalsIgnoreCase(t)) return row[1];
        }
        return t.isEmpty() ? CHOICES[0][1] : t;
    }

    static String summaryLabel(Context ctx) {
        String ov = getOverride(ctx);
        if (ov == null || ov.isEmpty()) return pick(ctx, "Otomatis", "Auto");
        return displayName(ov);
    }

    static boolean isIndonesian(Context ctx) {
        String t = currentTag(ctx).toLowerCase(Locale.ROOT);
        return t.startsWith("in") || t.startsWith("id") || t.startsWith("ms");
    }

    static String pick(Context ctx, String idText, String enText) {
        return isIndonesian(ctx) ? idText : enText;
    }

    static Context wrap(Context base) {
        String tag = getOverride(base);
        if (tag == null || tag.isEmpty()) {
            tag = Config.load(base).locale;
        }
        Locale locale = parse(tag);
        if (locale == null) return base;
        Locale.setDefault(locale);
        Configuration c = new Configuration(base.getResources().getConfiguration());
        c.setLocale(locale);
        return base.createConfigurationContext(c);
    }
}
