package com.gathin.tvhome;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-copy, read-only SQLite + preferences reader for Sparkle TV (invoked via
 * {@code su -c "CLASSPATH=<apk> app_process /system/bin com.gathin.tvhome.SparkleDbDump ..."}).
 * Never reads or prints playlist URLs, hosts, usernames, or passwords.
 */
public final class SparkleDbDump {
    private static final String SPARKLE_PKG = "se.hedekonsult.sparkle";
    private static final String BASE_DB = "/data/data/" + SPARKLE_PKG + "/databases/base.db";
    private static final String PREFS_XML = "/data/data/" + SPARKLE_PKG + "/shared_prefs/" + SPARKLE_PKG + "_preferences.xml";

    private SparkleDbDump() {}

    public static void main(String[] args) {
        JSONObject out = new JSONObject();
        SQLiteDatabase db = null;
        try {
            String cmd = args.length > 0 ? args[0] : "sources";
            File dbFile = new File(BASE_DB);
            if (!dbFile.exists() || !dbFile.canRead()) {
                out.put("ok", false).put("err", "db_unreadable");
                System.out.println(out.toString());
                return;
            }

            if ("recent".equals(cmd)) {
                db = SQLiteDatabase.openDatabase(BASE_DB, null,
                        SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                int lim = Math.max(10, Math.min(60, args.length > 1 ? parseInt(args[1], 30) : 30));
                JSONArray arr = new JSONArray();
                try (Cursor c = db.rawQuery(
                        "SELECT _id, display_name, logotype, watched_time FROM channel "
                                + "WHERE browsable != 0 AND watched_time > 0 "
                                + "ORDER BY watched_time DESC LIMIT " + lim, null)) {
                    while (c.moveToNext()) {
                        long id = c.getLong(0);
                        String nm = safe(c, 1);
                        String logo = safe(c, 2);
                        long watched = c.getLong(3);
                        if (nm.isEmpty()) continue;
                        String uri = "intent://" + SPARKLE_PKG + ".base/channel/" + id
                                + "#Intent;scheme=content;component=" + SPARKLE_PKG + "/.MainActivity;end";
                        String icon = (logo.startsWith("http://") || logo.startsWith("https://")) ? logo : "";
                        arr.put(new JSONObject()
                                .put("id", id)
                                .put("name", nm)
                                .put("iconUrl", icon)
                                .put("uri", uri)
                                .put("watchedMs", watched));
                    }
                } catch (Throwable ignored) {}
                out.put("ok", true).put("channels", arr);
                System.out.println(out.toString());
                return;
            }

            if ("find".equals(cmd)) {
                Map<Integer, SourceMeta> pref = readSourcePrefs();
                db = SQLiteDatabase.openDatabase(BASE_DB, null,
                        SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                String rawPatterns = args.length > 1 && args[1] != null ? args[1].trim() : "";
                List<String> pats = new ArrayList<>();
                for (String tok : rawPatterns.split("\\|")) {
                    String t = tok.trim().toLowerCase(Locale.ROOT);
                    if (t.length() >= 2 && !pats.contains(t)) pats.add(t);
                }
                Map<Integer, Integer> srcRank = new HashMap<>();
                int rank = 0;
                for (Map.Entry<Integer, SourceMeta> e : pref.entrySet()) {
                    if (e.getValue().enabled) srcRank.put(e.getKey(), rank++);
                }
                JSONArray matches = new JSONArray();
                if (!pats.isEmpty()) {
                    StringBuilder w = new StringBuilder("browsable != 0 AND (");
                    String[] bindArgs = new String[pats.size()];
                    for (int i = 0; i < pats.size(); i++) {
                        if (i > 0) w.append(" OR ");
                        w.append("LOWER(display_name) LIKE ?");
                        bindArgs[i] = "%" + pats.get(i) + "%";
                    }
                    w.append(")");
                    try (Cursor c = db.rawQuery(
                            "SELECT _id, display_name, source_id, watched_time FROM channel WHERE " + w
                                    + " ORDER BY CASE WHEN watched_time > 0 THEN 0 ELSE 1 END, LENGTH(display_name) ASC, _id ASC LIMIT 300",
                            bindArgs)) {
                        while (c.moveToNext()) {
                            long id = c.getLong(0);
                            String nm = safe(c, 1);
                            int sid = c.getInt(2);
                            long watched = c.getLong(3);
                            SourceMeta sm = pref.get(sid);
                            if (sm != null && !sm.enabled) continue;
                            int sRank = srcRank.containsKey(sid) ? srcRank.get(sid) : 99;
                            String uri = "intent://" + SPARKLE_PKG + ".base/channel/" + id
                                    + "#Intent;scheme=content;component=" + SPARKLE_PKG + "/.MainActivity;end";
                            matches.put(new JSONObject()
                                    .put("id", id)
                                    .put("name", nm)
                                    .put("sourceRank", sRank)
                                    .put("watchedMs", watched)
                                    .put("uri", uri));
                        }
                    } catch (Throwable ignored) {}
                }
                out.put("ok", true).put("matches", matches);
                System.out.println(out.toString());
                return;
            }

            if ("logos".equals(cmd)) {
                db = SQLiteDatabase.openDatabase(BASE_DB, null,
                        SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                JSONObject logosObj = new JSONObject();
                String rawIds = args.length > 1 && args[1] != null ? args[1].trim() : "";
                List<Long> idList = new ArrayList<>();
                for (String tok : rawIds.split(",")) {
                    try {
                        long v = Long.parseLong(tok.trim());
                        if (v > 0L) idList.add(v);
                    } catch (Throwable ignored) {}
                }
                if (!idList.isEmpty()) {
                    try (Cursor c = db.rawQuery(
                            "SELECT _id, logotype FROM channel WHERE _id IN (" + joinIds(idList) + ")", null)) {
                        while (c.moveToNext()) {
                            long id = c.getLong(0);
                            String logo = safe(c, 1);
                            if (logo.startsWith("http://") || logo.startsWith("https://")) {
                                logosObj.put(String.valueOf(id), logo);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                out.put("ok", true).put("logos", logosObj);
                System.out.println(out.toString());
                return;
            }

            Map<Integer, SourceMeta> prefSources = readSourcePrefs();
            db = SQLiteDatabase.openDatabase(BASE_DB, null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);

            // Detect enabled sources + channel counts from base.db
            Map<Integer, Integer> counts = new LinkedHashMap<>();
            int totalBrowsable = 0;
            try (Cursor c = db.rawQuery(
                    "SELECT source_id, COUNT(*) FROM channel WHERE browsable != 0 GROUP BY source_id", null)) {
                while (c.moveToNext()) {
                    int sid = c.getInt(0);
                    int cnt = c.getInt(1);
                    counts.put(sid, cnt);
                    totalBrowsable += cnt;
                }
            }

            // Detect Favorites category IDs and build fast category lookup maps (ignore NULL browsable)
            List<Long> favCatIds = new ArrayList<>();
            Map<Long, String> catNameById = new HashMap<>();
            Map<String, String> catNameByKey = new HashMap<>();
            Map<String, List<Long>> catIdsByName = new HashMap<>();
            Map<String, Integer> catOrderByName = new HashMap<>();
            Map<Integer, List<String>> catsBySource = new LinkedHashMap<>();
            int catOrderSeq = 0;
            try (Cursor c = db.rawQuery(
                    "SELECT _id, source_id, browsable, category_id, name FROM category ORDER BY sort_index ASC, _id ASC", null)) {
                while (c.moveToNext()) {
                    long cid = c.getLong(0);
                    int sid = c.getInt(1);
                    boolean hidden = !c.isNull(2) && c.getInt(2) == 0;
                    String catKey = safe(c, 3);
                    String nm = safe(c, 4);
                    if (!nm.isEmpty()) {
                        catNameById.put(cid, nm);
                        if (!catKey.isEmpty()) catNameByKey.put(catKey, nm);
                        List<Long> ids = catIdsByName.get(nm);
                        if (ids == null) {
                            ids = new ArrayList<>();
                            catIdsByName.put(nm, ids);
                        }
                        ids.add(cid);
                        if (!catOrderByName.containsKey(nm)) catOrderByName.put(nm, catOrderSeq++);
                    }
                    String lowKey = catKey.toLowerCase(Locale.ROOT);
                    String lowNm = nm.toLowerCase(Locale.ROOT);
                    if (lowKey.contains("favorit") || lowKey.equals("fav")
                            || lowNm.equals("favorites") || lowNm.equals("favourites") || lowNm.equals("favorit")) {
                        favCatIds.add(cid);
                    } else if (!hidden && !nm.isEmpty()) {
                        List<String> list = catsBySource.get(sid);
                        if (list == null) {
                            list = new ArrayList<>();
                            catsBySource.put(sid, list);
                        }
                        if (!list.contains(nm)) list.add(nm);
                    }
                }
            }

            int favCount = 0;
            if (!favCatIds.isEmpty()) {
                String inClause = joinIds(favCatIds);
                try (Cursor c = db.rawQuery(
                        "SELECT COUNT(DISTINCT c._id) FROM channel c "
                                + "INNER JOIN channel_to_category m ON m.channel_id = c._id "
                                + "WHERE c.browsable != 0 AND m.category_id IN (" + inClause + ")", null)) {
                    if (c.moveToFirst()) favCount = c.getInt(0);
                } catch (Throwable ignored) {}
            }

            // Build ordered sources list matching Sparkle TV's source_list preference
            JSONArray sourcesJson = new JSONArray();
            Set<Integer> emitted = new HashSet<>();
            for (Map.Entry<Integer, SourceMeta> e : prefSources.entrySet()) {
                int sid = e.getKey();
                SourceMeta sm = e.getValue();
                int cnt = counts.containsKey(sid) ? counts.get(sid) : 0;
                if (!sm.enabled || cnt <= 0) continue;
                emitted.add(sid);
                sourcesJson.put(new JSONObject()
                        .put("id", "sparkle:src:" + sid)
                        .put("sid", sid)
                        .put("label", sm.displayTitle())
                        .put("sub", sm.typeLabel())
                        .put("kind", "source")
                        .put("count", cnt));
            }
            for (Map.Entry<Integer, Integer> e : counts.entrySet()) {
                int sid = e.getKey();
                int cnt = e.getValue();
                if (cnt <= 0 || emitted.contains(sid)) continue;
                SourceMeta sm = prefSources.get(sid);
                if (sm != null && !sm.enabled) continue;
                sourcesJson.put(new JSONObject()
                        .put("id", "sparkle:src:" + sid)
                        .put("sid", sid)
                        .put("label", sm != null ? sm.displayTitle() : ("Source #" + sid))
                        .put("sub", sm != null ? sm.typeLabel() : "Sparkle TV")
                        .put("kind", "source")
                        .put("count", cnt));
            }

            out.put("ok", true)
                    .put("totalAll", totalBrowsable)
                    .put("totalFavorites", favCount)
                    .put("sources", sourcesJson);

            if ("sources".equals(cmd)) {
                System.out.println(out.toString());
                return;
            }

            boolean isScope = "scope".equals(cmd);
            // Query channels with SQL pagination (or single-scope bulk snapshot capped at 1500 rows)
            String mode = args.length > 1 ? args[1] : "all";
            int filterSid = -1;
            if (args.length > 2 && args[2] != null && !args[2].isEmpty()) {
                try { filterSid = Integer.parseInt(args[2].replace("sparkle:src:", "").trim()); } catch (Throwable ignored) {}
            }
            String filterCat = isScope ? "" : (args.length > 3 && args[3] != null ? args[3].trim() : "");
            String query = isScope ? "" : (args.length > 4 && args[4] != null ? args[4].trim() : "");
            int offset = isScope ? 0 : (args.length > 5 ? parseInt(args[5], 0) : 0);
            int limit = isScope ? 1500 : Math.max(10, Math.min(80, args.length > 6 ? parseInt(args[6], 50) : 50));

            StringBuilder where = new StringBuilder("c.browsable != 0");
            List<String> bind = new ArrayList<>();
            StringBuilder joins = new StringBuilder();

            if ("favorites".equals(mode)) {
                if (favCatIds.isEmpty()) {
                    out.put("matched", 0).put("categories", new JSONArray()).put("channels", new JSONArray());
                    System.out.println(out.toString());
                    return;
                }
                joins.append(" INNER JOIN channel_to_category mf ON mf.channel_id = c._id ");
                where.append(" AND mf.category_id IN (").append(joinIds(favCatIds)).append(")");
            } else if ("source".equals(mode) && filterSid >= 0) {
                where.append(" AND c.source_id = ?");
                bind.add(String.valueOf(filterSid));
            }

            if (!filterCat.isEmpty() && !"Semua".equalsIgnoreCase(filterCat)) {
                List<Long> matchIds = catIdsByName.get(filterCat);
                if (matchIds != null && !matchIds.isEmpty()) {
                    joins.append(" INNER JOIN channel_to_category mc ON mc.channel_id = c._id ");
                    where.append(" AND mc.category_id IN (").append(joinIds(matchIds)).append(")");
                } else {
                    where.append(" AND c.categories LIKE ?");
                    bind.add("%" + filterCat + "%");
                }
            }

            if (!query.isEmpty()) {
                where.append(" AND (LOWER(c.display_name) LIKE ? OR c.display_number = ? OR LOWER(IFNULL(c.categories,'')) LIKE ?)");
                String like = "%" + query.toLowerCase(Locale.ROOT) + "%";
                bind.add(like);
                bind.add(query);
                bind.add(like);
            }

            String[] bindArr = bind.toArray(new String[0]);
            int matched = 0;
            try (Cursor c = db.rawQuery("SELECT COUNT(DISTINCT c._id) FROM channel c" + joins + " WHERE " + where, bindArr)) {
                if (c.moveToFirst()) matched = c.getInt(0);
            }

            // Collect human-readable categories for current scope in <10ms (no 3-table join!)
            List<String> scopeCats = new ArrayList<>();
            Set<String> catSeen = new HashSet<>();
            Set<Long> favCatSet = new HashSet<>(favCatIds);
            if ("source".equals(mode) && filterSid >= 0) {
                List<String> direct = catsBySource.get(filterSid);
                if (direct != null) {
                    for (String nm : direct) {
                        if (catSeen.add(nm)) scopeCats.add(nm);
                    }
                }
                if (scopeCats.isEmpty()) {
                    try (Cursor c = db.rawQuery(
                            "SELECT DISTINCT categories FROM channel WHERE browsable != 0 AND source_id = ? AND IFNULL(categories,'') != '' LIMIT 120",
                            new String[]{String.valueOf(filterSid)})) {
                        while (c.moveToNext()) {
                            for (String tok : splitRawCats(safe(c, 0))) {
                                String resolved = resolveCatToken(tok, catNameById, catNameByKey, favCatSet);
                                if (!resolved.isEmpty() && catSeen.add(resolved)) scopeCats.add(resolved);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } else {
                for (List<String> sc : catsBySource.values()) {
                    for (String nm : sc) {
                        if (catSeen.add(nm)) scopeCats.add(nm);
                        if (scopeCats.size() >= 30) break;
                    }
                    if (scopeCats.size() >= 30) break;
                }
                if (scopeCats.isEmpty()) {
                    try (Cursor c = db.rawQuery(
                            "SELECT DISTINCT categories FROM channel WHERE browsable != 0 AND IFNULL(categories,'') != '' LIMIT 120", null)) {
                        while (c.moveToNext()) {
                            for (String tok : splitRawCats(safe(c, 0))) {
                                String resolved = resolveCatToken(tok, catNameById, catNameByKey, favCatSet);
                                if (!resolved.isEmpty() && catSeen.add(resolved)) scopeCats.add(resolved);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }
            java.util.Collections.sort(scopeCats, (a, b) -> Integer.compare(
                    catOrderByName.containsKey(a) ? catOrderByName.get(a) : Integer.MAX_VALUE,
                    catOrderByName.containsKey(b) ? catOrderByName.get(b) : Integer.MAX_VALUE));
            JSONArray catsJson = new JSONArray();
            for (int i = 0; i < scopeCats.size() && i < 30; i++) catsJson.put(scopeCats.get(i));

            // Load page of channels
            List<Row> page = new ArrayList<>();
            List<Long> pageIds = new ArrayList<>();
            String pageSql = "SELECT DISTINCT c._id, c.display_number, c.display_name, c.source_id, c.categories, c.logotype, c.watched_time "
                    + "FROM channel c" + joins
                    + " WHERE " + where
                    + " ORDER BY CASE WHEN c.watched_time > 0 THEN 0 ELSE 1 END, c.sort_order ASC, CAST(c.display_number AS INTEGER) ASC, c._id ASC "
                    + "LIMIT " + limit + " OFFSET " + Math.max(0, offset);
            try (Cursor c = db.rawQuery(pageSql, bindArr)) {
                while (c.moveToNext()) {
                    Row r = new Row();
                    r.id = c.getLong(0);
                    r.num = safe(c, 1);
                    r.name = safe(c, 2);
                    r.sourceId = c.getInt(3);
                    r.rawCats = safe(c, 4);
                    r.logo = safe(c, 5);
                    r.watchedMs = c.getLong(6);
                    page.add(r);
                    pageIds.add(r.id);
                }
            }

            // Enrich page with favorites flag, categories, and Sparkle's own live EPG (batched for safety!)
            Set<Long> favSet = new HashSet<>();
            Map<Long, String> firstCatForCh = new HashMap<>();
            Map<Long, StringBuilder> allCatsForCh = new HashMap<>();
            Map<Long, String> liveEpgTitle = new HashMap<>();
            Map<Long, Integer> liveEpgProg = new HashMap<>();
            if (!pageIds.isEmpty()) {
                long now = System.currentTimeMillis();
                for (int bStart = 0; bStart < pageIds.size(); bStart += 400) {
                    List<Long> sub = pageIds.subList(bStart, Math.min(pageIds.size(), bStart + 400));
                    String idList = joinIds(sub);
                    try (Cursor c = db.rawQuery(
                            "SELECT channel_id, category_id FROM channel_to_category WHERE channel_id IN (" + idList + ")", null)) {
                        while (c.moveToNext()) {
                            long chId = c.getLong(0);
                            long catId = c.getLong(1);
                            if (favCatIds.contains(catId)) {
                                favSet.add(chId);
                            } else {
                                String cn = catNameById.get(catId);
                                if (cn != null && !cn.isEmpty()) {
                                    if (!firstCatForCh.containsKey(chId)) firstCatForCh.put(chId, cn);
                                    StringBuilder sb = allCatsForCh.get(chId);
                                    if (sb == null) {
                                        sb = new StringBuilder(cn);
                                        allCatsForCh.put(chId, sb);
                                    } else if (sb.indexOf(cn) < 0) {
                                        sb.append('\u001f').append(cn);
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {}

                    try (Cursor c = db.rawQuery(
                            "SELECT channel_id, title, start_time, end_time FROM program "
                                    + "WHERE channel_id IN (" + idList + ") AND start_time <= ? AND end_time > ?",
                            new String[]{String.valueOf(now), String.valueOf(now)})) {
                        while (c.moveToNext()) {
                            long chId = c.getLong(0);
                            String title = safe(c, 1);
                            long st = c.getLong(2);
                            long en = c.getLong(3);
                            if (!title.isEmpty() && !liveEpgTitle.containsKey(chId)) {
                                liveEpgTitle.put(chId, title);
                                if (en > st) {
                                    int pct = (int) Math.round(((now - st) * 100.0) / (en - st));
                                    liveEpgProg.put(chId, Math.max(0, Math.min(100, pct)));
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }

            JSONArray chArr = new JSONArray();
            for (Row r : page) {
                SourceMeta sm = prefSources.get(r.sourceId);
                String sLbl = sm != null ? sm.displayTitle() : ("Source #" + r.sourceId);
                String grp = firstCatForCh.containsKey(r.id) ? firstCatForCh.get(r.id) : firstRawCat(r.rawCats);
                StringBuilder allGrps = allCatsForCh.get(r.id);
                String intentUri = "intent://" + SPARKLE_PKG + ".base/channel/" + r.id
                        + "#Intent;scheme=content;component=" + SPARKLE_PKG + "/.MainActivity;end";
                String icon = (r.logo.startsWith("http://") || r.logo.startsWith("https://")) ? r.logo : "";
                chArr.put(new JSONObject()
                        .put("id", r.id)
                        .put("num", r.num)
                        .put("name", r.name)
                        .put("group", grp)
                        .put("groups", allGrps != null ? allGrps.toString() : grp)
                        .put("sourceId", "sparkle:src:" + r.sourceId)
                        .put("sourceLabel", sLbl)
                        .put("iconUrl", icon)
                        .put("uri", intentUri)
                        .put("favorite", favSet.contains(r.id))
                        .put("epg", liveEpgTitle.containsKey(r.id) ? liveEpgTitle.get(r.id) : "")
                        .put("epgProgress", liveEpgProg.containsKey(r.id) ? liveEpgProg.get(r.id) : -1)
                        .put("watchedMs", r.watchedMs));
            }

            out.put("matched", matched)
                    .put("categories", catsJson)
                    .put("channels", chArr);
            System.out.println(out.toString());
        } catch (Throwable t) {
            try {
                out.put("ok", false).put("err", String.valueOf(t.getMessage()));
                System.out.println(out.toString());
            } catch (Throwable ignored) {}
        } finally {
            if (db != null) {
                try { db.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static final class Row {
        long id;
        String num;
        String name;
        int sourceId;
        String rawCats;
        String logo;
        long watchedMs;
    }

    private static final class SourceMeta {
        final int id;
        String title = "";
        int type = 0;
        boolean enabled = true;

        SourceMeta(int id) { this.id = id; }

        String displayTitle() {
            if (title != null && !title.trim().isEmpty()) return title.trim();
            String tl = typeLabel();
            return tl.isEmpty() ? ("Source #" + id) : (tl + " #" + id);
        }

        String typeLabel() {
            switch (type) {
                case 128: return "Xtream Codes";
                case 64: return "Playlist M3U";
                case 256: return "Stalker Portal";
                case 1: return "HDHomeRun";
                case 2: return "TVHeadend";
                case 4: return "Jellyfin";
                case 8: return "DVBLink";
                case 16: return "MediaPortal";
                case 32: return "Plex";
                default: return "Sparkle TV";
            }
        }
    }

    private static Map<Integer, SourceMeta> readSourcePrefs() {
        Map<Integer, SourceMeta> ordered = new LinkedHashMap<>();
        try {
            File f = new File(PREFS_XML);
            if (!f.exists() || !f.canRead()) return ordered;
            byte[] data = new byte[(int) Math.min(f.length(), 256 * 1024)];
            int off = 0;
            try (FileInputStream fis = new FileInputStream(f)) {
                while (off < data.length) {
                    int n = fis.read(data, off, data.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            }
            String xml = new String(data, 0, off, StandardCharsets.UTF_8);

            // Parse source_list order first
            Matcher mList = Pattern.compile("<string\\s+name=\"source_list\">([^<]*)</string>").matcher(xml);
            if (mList.find()) {
                for (String part : mList.group(1).split(";")) {
                    int id = parseInt(part.trim(), -1);
                    if (id >= 0 && !ordered.containsKey(id)) {
                        ordered.put(id, new SourceMeta(id));
                    }
                }
            }

            Matcher mTitle = Pattern.compile("<string\\s+name=\"(\\d+)_source_title\">([^<]*)</string>").matcher(xml);
            while (mTitle.find()) {
                int id = parseInt(mTitle.group(1), -1);
                if (id < 0) continue;
                SourceMeta sm = ordered.get(id);
                if (sm == null) { sm = new SourceMeta(id); ordered.put(id, sm); }
                sm.title = unescapeXml(mTitle.group(2)).trim();
            }

            Matcher mType = Pattern.compile("<int\\s+name=\"(\\d+)_source_type\"\\s+value=\"(\\d+)\"\\s*/?>").matcher(xml);
            while (mType.find()) {
                int id = parseInt(mType.group(1), -1);
                if (id < 0) continue;
                SourceMeta sm = ordered.get(id);
                if (sm == null) { sm = new SourceMeta(id); ordered.put(id, sm); }
                sm.type = parseInt(mType.group(2), 0);
            }

            Matcher mEn = Pattern.compile("<boolean\\s+name=\"(\\d+)_enabled\"\\s+value=\"(true|false)\"\\s*/?>").matcher(xml);
            while (mEn.find()) {
                int id = parseInt(mEn.group(1), -1);
                if (id < 0) continue;
                SourceMeta sm = ordered.get(id);
                if (sm == null) { sm = new SourceMeta(id); ordered.put(id, sm); }
                sm.enabled = "true".equalsIgnoreCase(mEn.group(2));
            }
        } catch (Throwable ignored) {}
        return ordered;
    }

    private static String unescapeXml(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'");
    }

    private static List<String> splitRawCats(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String clean = raw.replace("[", "").replace("]", "").replace("\"", "");
        for (String p : clean.split("[,;|]")) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static String resolveCatToken(String tok, Map<Long, String> byId,
                                          Map<String, String> byKey, Set<Long> favIds) {
        if (tok == null || tok.isEmpty()) return "";
        try {
            long id = Long.parseLong(tok);
            if (favIds.contains(id)) return "";
            String nm = byId.get(id);
            if (nm != null && !nm.isEmpty()) return nm;
        } catch (Throwable ignored) {}
        String nm = byKey.get(tok);
        if (nm != null && !nm.isEmpty()) {
            String low = nm.toLowerCase(Locale.ROOT);
            if (low.equals("favorites") || low.equals("favourites") || low.equals("favorit")) return "";
            return nm;
        }
        if (tok.matches("\\d+")) return "";
        return tok;
    }

    private static String firstRawCat(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.replace("[", "").replace("]", "").replace("\"", "").trim();
        int idx = s.indexOf(',');
        if (idx < 0) idx = s.indexOf(';');
        if (idx > 0) s = s.substring(0, idx).trim();
        return s;
    }

    private static String joinIds(List<Long> ids) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(ids.get(i));
        }
        return sb.toString();
    }

    private static String safe(Cursor c, int idx) {
        if (c.isNull(idx)) return "";
        String s = c.getString(idx);
        return s == null ? "" : s.trim();
    }

    private static int parseInt(String s, int def) {
        if (s == null || s.isEmpty()) return def;
        try { return Integer.parseInt(s.trim()); } catch (Throwable ignored) { return def; }
    }
}
