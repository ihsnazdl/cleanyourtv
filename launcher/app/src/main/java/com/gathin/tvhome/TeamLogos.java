package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.util.LruCache;
import android.widget.ImageView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fetches and caches transparent club / national team crests for the Game Day scoreboard widget.
 * Uses TheSportsDB + ESPN public endpoints with local disk cache and clean monogram shield fallback.
 */
final class TeamLogos {
    private static final Map<String, String> LEAGUE_LOGOS = new HashMap<>();
    static {
        LEAGUE_LOGOS.put("premier league", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/23.png");
        LEAGUE_LOGOS.put("champions league", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/2.png");
        LEAGUE_LOGOS.put("europa league", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/2310.png");
        LEAGUE_LOGOS.put("serie a", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/12.png");
        LEAGUE_LOGOS.put("la liga", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/15.png");
        LEAGUE_LOGOS.put("bundesliga", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/10.png");
        LEAGUE_LOGOS.put("ligue 1", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/9.png");
        LEAGUE_LOGOS.put("eredivisie", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/11.png");
        LEAGUE_LOGOS.put("fa cup", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/40.png");
        LEAGUE_LOGOS.put("mls", "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/19.png");
        LEAGUE_LOGOS.put("liga 2", "https://r2.thesportsdb.com/images/media/league/badge/hcox0f1794174577.png");
        LEAGUE_LOGOS.put("timnas", "https://r2.thesportsdb.com/images/media/team/badge/hkg0st1656933330.png");
        LEAGUE_LOGOS.put("nba", "https://a.espncdn.com/i/teamlogos/leagues/500/nba.png");
        LEAGUE_LOGOS.put("motogp", "https://r2.thesportsdb.com/images/media/league/badge/gg3c201768486075.png");
        LEAGUE_LOGOS.put("formula 1", "https://a.espncdn.com/i/teamlogos/leagues/500/f1.png");
        LEAGUE_LOGOS.put("f1", "https://a.espncdn.com/i/teamlogos/leagues/500/f1.png");
        LEAGUE_LOGOS.put("ufc", "https://a.espncdn.com/i/teamlogos/leagues/500/ufc.png");
        LEAGUE_LOGOS.put("mma", "https://a.espncdn.com/i/teamlogos/leagues/500/ufc.png");
    }

    private static final Map<String, String> DYNAMIC_CRESTS = new ConcurrentHashMap<>();
    static {
        DYNAMIC_CRESTS.put("malut_united", "https://assets.ileague.id/uploads/images/logo/95/h/50/1819851379.png");
        DYNAMIC_CRESTS.put("java_united", "https://assets.ileague.id/uploads/images/logo/95/h/50/1819851379.png");
    }
    private static final Map<String, String> ALIASES = new HashMap<>();
    static {
        ALIASES.put("leeds", "Leeds United");
        ALIASES.put("wolves", "Wolverhampton Wanderers");
        ALIASES.put("spurs", "Tottenham Hotspur");
        ALIASES.put("man utd", "Manchester United");
        ALIASES.put("man city", "Manchester City");
        ALIASES.put("psg", "Paris Saint-Germain");
        ALIASES.put("inter", "Inter Milan");
        ALIASES.put("atletico", "Atletico Madrid");
        ALIASES.put("atlético de madrid", "Atletico Madrid");
        ALIASES.put("1. fsv mainz 05", "Mainz 05");
        ALIASES.put("fc twente", "Twente");
        ALIASES.put("persib", "Persib Bandung");
        ALIASES.put("persija", "Persija Jakarta");
        ALIASES.put("persebaya", "Persebaya Surabaya");
        ALIASES.put("persipura", "Persipura Jayapura");
        ALIASES.put("barito putera", "PS Barito Putera");
        ALIASES.put("timnas indonesia", "Indonesia");
    }

    private final Handler main;
    private final File cacheDir;
    private final float density;
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "tvhome-team-logos");
        t.setDaemon(true);
        return t;
    });
    private final LruCache<String, Bitmap> memCache = new LruCache<String, Bitmap>(48) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };
    private final Set<String> notFound = ConcurrentHashMap.newKeySet();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    TeamLogos(Context ctx, Handler main) {
        this.main = main;
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.cacheDir = new File(ctx.getCacheDir(), "team_logos");
        //noinspection ResultOfMethodCallIgnored
        this.cacheDir.mkdirs();
    }

    void clearMemory() {
        memCache.evictAll();
    }

    void bindLeague(ImageView view, String leagueName) {
        if (view == null) return;
        view.setBackground(null);
        view.setPadding(0, 0, 0, 0);
        String lower = leagueName == null ? "" : leagueName.toLowerCase(Locale.ROOT).trim();
        boolean isILeagueCup = lower.contains("i.league cup") || lower.contains("i-league cup")
                || lower.contains("ileague cup") || lower.contains("piala liga indonesia");
        if (isILeagueCup) {
            view.setTag("res_ileague_cup");
            float d = view.getResources().getDisplayMetrics().density;
            int pad = Math.round(2.5f * d);
            view.setPadding(pad, pad, pad, pad);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(6f * d);
            bg.setColor(0xEBFFFFFF);
            view.setBackground(bg);
            view.setImageResource(R.drawable.ic_league_ileague_cup);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        boolean isPegadaian = !lower.contains("inggris") && !lower.contains("england")
                && !lower.contains("scotland") && !lower.contains("skotlandia")
                && (lower.contains("pegadaian")
                || lower.contains("liga 2 indonesia")
                || "liga 2".equals(lower)
                || (lower.contains("indonesia") && (lower.contains("liga 2") || lower.contains("championship"))));
        if (isPegadaian) {
            view.setTag("res_pegadaian");
            view.setImageResource(R.drawable.ic_league_pegadaian);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        boolean isIndoTop = !lower.contains("thai") && !lower.contains("malaysia") && !lower.contains("vietnam")
                && !lower.contains("singap") && !lower.contains("iran") && !lower.contains("iraq")
                && (lower.contains("bri super")
                || lower.contains("liga 1 indonesia")
                || "liga 1".equals(lower)
                || "super league".equals(lower)
                || (lower.contains("indonesia") && (lower.contains("liga 1") || lower.contains("super league"))));
        if (isIndoTop) {
            view.setTag("res_bri_super");
            float d = view.getResources().getDisplayMetrics().density;
            int pad = Math.round(2.5f * d);
            view.setPadding(pad, pad, pad, pad);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(6f * d);
            bg.setColor(0xEBFFFFFF);
            view.setBackground(bg);
            view.setImageResource(R.drawable.ic_league_bri_super);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        if (lower.contains("badminton") || lower.contains("bwf") || lower.contains("thomas") || lower.contains("uber") || lower.contains("sudirman")) {
            view.setTag("res_bwf_official");
            view.setImageResource(R.drawable.ic_league_bwf);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        if (lower.contains("volley") || lower.contains("vnl") || lower.contains("proliga") || lower.contains("avc") || lower.contains("fivb")) {
            view.setTag("res_volley");
            view.setImageResource(R.drawable.ic_sport_volley);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        if (lower.contains("tennis") || lower.contains("atp") || lower.contains("wta") || lower.contains("wimbledon") || lower.contains("open")) {
            view.setTag("res_tennis");
            view.setImageResource(R.drawable.ic_sport_tennis);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        String url = leagueLogoUrl(leagueName);
        if (url == null) {
            // Always show a crisp sport trophy icon fallback for any other sport/event
            view.setTag("res_trophy");
            view.setImageResource(R.drawable.ic_trophy);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        String key = "league_" + normaliseKey(leagueName);
        view.setTag(key);
        Bitmap hit = memCache.get(key);
        if (hit != null) {
            view.setImageBitmap(hit);
            view.setVisibility(android.view.View.VISIBLE);
            return;
        }
        view.setVisibility(android.view.View.GONE);
        if (notFound.contains(key) || !inFlight.add(key) || io.isShutdown()) return;
        io.execute(() -> {
            try {
                Bitmap loaded = loadFromDisk(key);
                if (loaded == null) {
                    loaded = downloadPng(url);
                    if (loaded != null) saveToDisk(key, loaded);
                }
                if (loaded != null) {
                    memCache.put(key, loaded);
                    final Bitmap bmp = loaded;
                    main.post(() -> {
                        if (key.equals(view.getTag())) {
                            view.setImageBitmap(bmp);
                            view.setVisibility(android.view.View.VISIBLE);
                        }
                    });
                } else {
                    notFound.add(key);
                }
            } finally {
                inFlight.remove(key);
            }
        });
    }

    private static String leagueLogoUrl(String leagueName) {
        if (leagueName == null) return null;
        String l = leagueName.toLowerCase(Locale.ROOT).trim();
        for (Map.Entry<String, String> e : LEAGUE_LOGOS.entrySet()) {
            if (l.contains(e.getKey())) return e.getValue();
        }
        return null;
    }

    static void registerCrestUrl(String teamName, String url) {
        if (teamName == null || url == null || teamName.trim().isEmpty() || !url.startsWith("http")) return;
        String k = normaliseKey(teamName.trim());
        if (!k.isEmpty()) {
            DYNAMIC_CRESTS.put(k, url);
        }
    }

    void bind(ImageView view, String rawTeamName) {
        if (view == null) return;
        String team = rawTeamName == null ? "" : rawTeamName.trim();
        String key = normaliseKey(team);
        view.setTag(key);
        if (key.isEmpty()) {
            view.setImageBitmap(null);
            return;
        }
        Bitmap hit = memCache.get(key);
        if (hit != null) {
            view.setImageBitmap(hit);
            return;
        }
        // Show clean monogram badge immediately so the layout is crisp while crest downloads.
        view.setImageBitmap(monogramBadge(team));
        if (DYNAMIC_CRESTS.containsKey(key)) notFound.remove(key);
        if (notFound.contains(key) || !inFlight.add(key) || io.isShutdown()) return;

        io.execute(() -> {
            try {
                Bitmap loaded = loadFromDisk(key);
                if (loaded == null) {
                    loaded = fetchRemote(team);
                    if (loaded != null) saveToDisk(key, loaded);
                }
                if (loaded != null) {
                    memCache.put(key, loaded);
                    final Bitmap finalBmp = loaded;
                    main.post(() -> {
                        if (key.equals(view.getTag())) view.setImageBitmap(finalBmp);
                    });
                } else {
                    notFound.add(key);
                }
            } finally {
                inFlight.remove(key);
            }
        });
    }

    void shutdown() {
        io.shutdownNow();
        memCache.evictAll();
    }

    private static String normaliseKey(String team) {
        return team.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
    }

    private File diskFile(String key) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.ROOT, "%02x", h[i]));
            return new File(cacheDir, sb + ".png");
        } catch (Exception e) {
            return new File(cacheDir, key + ".png");
        }
    }

    private Bitmap loadFromDisk(String key) {
        File f = diskFile(key);
        if (!f.exists() || f.length() < 64) return null;
        try {
            return BitmapFactory.decodeFile(f.getAbsolutePath());
        } catch (Exception ignored) {
            return null;
        }
    }

    private void saveToDisk(String key, Bitmap bmp) {
        File f = diskFile(key);
        try (FileOutputStream out = new FileOutputStream(f)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (Exception ignored) {
        }
    }

    private Bitmap fetchRemote(String rawTeam) {
        String key = normaliseKey(rawTeam);
        String dynUrl = DYNAMIC_CRESTS.get(key);
        if (dynUrl != null) {
            Bitmap b = downloadPng(dynUrl);
            if (b != null) return b;
        }
        String lower = rawTeam.toLowerCase(Locale.ROOT).trim();
        String query = ALIASES.containsKey(lower) ? ALIASES.get(lower) : rawTeam;

        // 1. TheSportsDB exact / alias lookup (best for Liga 1, Liga 2, EPL, Europe, NBA, Timnas)
        String badgeUrl = queryTheSportsDb(query);
        if (badgeUrl == null && !query.equals(rawTeam)) badgeUrl = queryTheSportsDb(rawTeam);
        if (badgeUrl == null && !query.toLowerCase(Locale.ROOT).endsWith(" fc")) {
            badgeUrl = queryTheSportsDb(query + " FC");
        }
        if (badgeUrl != null) {
            Bitmap b = downloadPng(badgeUrl + "/tiny");
            if (b == null) b = downloadPng(badgeUrl);
            if (b != null) return b;
        }

        // 2. ESPN public team search fallback
        String espnUrl = queryEspn(query);
        if (espnUrl == null && !query.equals(rawTeam)) espnUrl = queryEspn(rawTeam);
        if (espnUrl != null) {
            return downloadPng(espnUrl);
        }
        return null;
    }

    private static String queryTheSportsDb(String name) {
        try {
            String url = "https://www.thesportsdb.com/api/v1/json/123/searchteams.php?t="
                    + URLEncoder.encode(name, "UTF-8");
            String body = httpGetString(url);
            if (body == null || body.isEmpty()) return null;
            JSONObject root = new JSONObject(body);
            JSONArray arr = root.optJSONArray("teams");
            if (arr == null || arr.length() == 0) return null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject t = arr.optJSONObject(i);
                if (t == null) continue;
                String badge = t.optString("strBadge", "").trim();
                if (!badge.isEmpty() && badge.startsWith("http")) return badge;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String queryEspn(String name) {
        try {
            String url = "https://site.api.espn.com/apis/common/v3/search?query="
                    + URLEncoder.encode(name, "UTF-8") + "&type=team&limit=3";
            String body = httpGetString(url);
            if (body == null || body.isEmpty()) return null;
            JSONObject root = new JSONObject(body);
            JSONArray items = root.optJSONArray("items");
            if (items == null) return null;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                JSONArray logos = it.optJSONArray("logos");
                if (logos != null && logos.length() > 0) {
                    String href = logos.optJSONObject(0) != null ? logos.optJSONObject(0).optString("href", "").trim() : "";
                    if (!href.isEmpty() && href.startsWith("http")) return href;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String httpGetString(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0 (https://github.com/ihsnazdl/cleanyourtv)");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = r.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Bitmap downloadPng(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0 (https://github.com/ihsnazdl/cleanyourtv)");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int total = 0;
                for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                    total += n;
                    if (total > 1024 * 1024) return null;
                    out.write(buf, 0, n);
                }
            }
            byte[] data = out.toByteArray();
            Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (raw == null) return null;
            int max = 144;
            if (raw.getWidth() <= max && raw.getHeight() <= max) return raw;
            float scale = Math.min(max / (float) raw.getWidth(), max / (float) raw.getHeight());
            Bitmap scaled = Bitmap.createScaledBitmap(raw,
                    Math.max(1, Math.round(raw.getWidth() * scale)),
                    Math.max(1, Math.round(raw.getHeight() * scale)), true);
            if (scaled != raw) raw.recycle();
            return scaled;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private Bitmap monogramBadge(String team) {
        int size = Math.max(48, Math.round(38 * density));
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        int[] palette = {0xFF1D4ED8, 0xFFB91C1C, 0xFF047857, 0xFF6D28D9, 0xFFB45309, 0xFF0F766E};
        int bg = palette[Math.abs(team.hashCode()) % palette.length];
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(bg);
        RectF r = new RectF(2, 2, size - 2, size - 2);
        c.drawRoundRect(r, size * 0.28f, size * 0.28f, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, density));
        p.setColor(0x55FFFFFF);
        c.drawRoundRect(r, size * 0.28f, size * 0.28f, p);

        String initials = initialsOf(team);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFFFFFFFF);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(size * 0.36f);
        p.setFakeBoldText(true);
        Paint.FontMetrics fm = p.getFontMetrics();
        float cy = size * 0.5f - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(initials, size * 0.5f, cy, p);
        return bmp;
    }

    private static String initialsOf(String team) {
        String[] parts = team.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return "?";
        if (parts.length == 1) {
            return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase(Locale.ROOT);
        }
        char a = parts[0].charAt(0);
        char b = parts[parts.length - 1].charAt(0);
        return ("" + a + b).toUpperCase(Locale.ROOT);
    }
}
