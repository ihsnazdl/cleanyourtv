package com.gathin.tvhome;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen Apple TV Liquid Glass Movie & Series Catalog powered by TMDB (Region ID).
 * Includes 11 Indonesian-focused & global categories, Search, Detail modal with HD Backdrop,
 * Indonesian synopsis, streaming availability (Netflix/Vidio/Disney+/Prime/Viu/Apple TV+),
 * 1-click YouTube Trailer, and direct streaming app launcher.
 */
public class MovieHubActivity extends Activity {
    static final String EXTRA_MEDIA_ID = "tmdb_id";
    static final String EXTRA_MEDIA_TYPE = "tmdb_type";
    static final String EXTRA_TITLE = "tmdb_title";
    static final String EXTRA_POSTER = "tmdb_poster";
    static final String EXTRA_BACKDROP = "tmdb_backdrop";
    static final String EXTRA_YEAR = "tmdb_year";
    static final String EXTRA_RATING = "tmdb_rating";
    static final String EXTRA_OVERVIEW = "tmdb_overview";
    static final String EXTRA_SOURCE = "tmdb_source";
    static final String EXTRA_WATCH = "tmdb_watch";

    // {DisplayName, primaryPkg, fallbackPkg1, fallbackPkg2}
    private static final String[][] STREAMING_APPS = {
            {"Netflix", "com.netflix.ninja"},
            {"Disney+ Hotstar", "in.startv.hotstar.dplus.tv", "com.disney.disneyplus"},
            {"Prime Video", "com.amazon.amazonvideo.livingroom"},
            {"HBO Max", "com.wbd.stream", "com.hbo.hbonow", "com.hbogo.androidtv"},
            {"Apple TV+", "com.apple.atve.androidtv.appletv"},
            {"Vidio", "com.vidio.android.tv"},
            {"Viu", "com.vuclip.viu.tv"},
            {"Vision+", "id.visionplus.android.atv", "com.zte.iptvclient.android.idmnc"},
            {"CATCHPLAY+", "com.catchplay.asiaplay.tv", "com.catchplay.asiaplay"},
            {"WeTV", "com.tencent.qqlivei18n.tv", "com.tencent.qqlivei18n"},
            {"iQIYI", "com.iqiyi.i18n.tv", "com.iqiyi.i18n"},
            {"Bstation", "com.bstar.intl.tv", "com.bstar.intl"},
            {"KlikFilm", "com.falcon.klikfilm"},
            {"RCTI+", "com.rctiplus.atv", "com.fta.rctitv.tv", "com.fta.rctitv"},
            {"Google TV", "com.google.android.videos"},
            {"MovieBox", "com.community.mbox.tv", "com.community.mbox.in"},
            {"TizenTube", "io.gh.reisxd.tizentube.cobalt", "com.reisxd.tizentube.cobalt"},
            {"YouTube", "com.google.android.youtube.tv"}
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "tvhome-movie-hub");
        t.setDaemon(true);
        return t;
    });

    private TmdbCatalog catalog;
    private FrameLayout root;
    private LinearLayout outer;
    private HorizontalScrollView tabScroll;
    private ObjectAnimator tabScrollAnim;
    private final DecelerateInterpolator easeOut = new DecelerateInterpolator(1.6f);
    private final List<View> tabViews = new ArrayList<>();
    private TextView statusText;
    private RecyclerView grid;
    private PosterAdapter adapter;
    private FrameLayout detailOverlay;
    private View lastGridFocus;
    private View lastTopBtn;
    private int lastGridPos = 0;
    private final int[] lastGridPosByTab = new int[TmdbCatalog.CATEGORIES.length];
    private View lastDetailActionBtn;
    private int activeTab = 0;
    private int lastStepDir = 0;
    private int loadSeq = 0;
    private int currentPage = 1;
    private boolean loadingMore = false;
    private boolean hasMorePages = true;
    private String activeSearchQuery = "";
    private Runnable pendingTabLoad;
    private List<TmdbCatalog.Item> detailList = Collections.emptyList();
    private int detailIndex = -1;
    private int detailReqSeq = 0;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }

    private String L(String idText, String enText) {
        return LauncherLocale.pick(this, idText, enText);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        catalog = TmdbCatalog.get(this);
        buildUi();

        // Start directly on Tab 0 ("Terbaru · Semua" / "Latest · All") which merges all 5 live sources (TMDB + IMDb + Apple TV + TVMaze + AniList)!
        selectTab(0, true);
        int openId = getIntent().getIntExtra(EXTRA_MEDIA_ID, 0);
        String openTitle = getIntent().getStringExtra(EXTRA_TITLE);
        if (openId > 0 || (openTitle != null && !openTitle.isEmpty())) {
            TmdbCatalog.Item direct = new TmdbCatalog.Item(
                    openId,
                    getIntent().getStringExtra(EXTRA_MEDIA_TYPE),
                    openTitle,
                    getIntent().getStringExtra(EXTRA_YEAR),
                    getIntent().getDoubleExtra(EXTRA_RATING, 0.0),
                    getIntent().getStringExtra(EXTRA_OVERVIEW),
                    getIntent().getStringExtra(EXTRA_POSTER),
                    getIntent().getStringExtra(EXTRA_BACKDROP),
                    getIntent().getStringExtra(EXTRA_WATCH),
                    L("KATALOG FILM", "MOVIE CATALOG"),
                    getIntent().getStringExtra(EXTRA_SOURCE)
            );
            main.postDelayed(() -> openDetail(direct), 120);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
    }

    @Override
    protected void onPause() {
        TvWebRemoteServer.clearActiveActivity(this);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        net.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (detailOverlay != null && detailOverlay.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                closeDetail();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                stepDetail(1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                stepDetail(-1);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setBackground(GlassTheme.hubRootDrawable(this,
                new int[]{0xFF0A1220, 0xFF06080F, 0xFF150E1D},
                new int[]{0xFF274268, 0xFF1F3554, 0xFF382C54}
        ));

        outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setPadding(dp(40), dp(20), dp(40), dp(4));

        // Top Bar: Title + Search + API Key
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);
        top.setClipToPadding(false);
        top.setPadding(dp(4), dp(4), dp(4), dp(4));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleCol.addView(label(L("KATALOG FILM & SERIES", "MOVIE & SERIES HUB"), 20f, 600, Color.WHITE));
        titleCol.addView(label(L("Multi-Sumber Live: TMDB, IMDb, Apple TV, TVMaze & AniList  ·  Film, Series & Platform Streaming",
                "Multi-Source Live: TMDB, IMDb, Apple TV, TVMaze & AniList  ·  Movies, Series & Streaming Apps"), 11f, 400, 0x99FFFFFF));
        top.addView(titleCol);

        TextView btnSearch = makeActionPill(L("Cari Film", "Search"), 0x3338BDF8, this::showSearchDialog);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        slp.setMarginEnd(dp(10));
        btnSearch.setLayoutParams(slp);
        top.addView(btnSearch);

        TextView btnKey = makeActionPill("API Key", 0x22FFFFFF, this::showApiKeyDialog);
        btnKey.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        top.addView(btnKey);

        // Deterministic top-bar navigation: DOWN always lands on activeTab (never jumps to random tab!),
        // and UP from tabs restores lastTopBtn cleanly.
        View.OnKeyListener topBtnKeys = (v, kc, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (kc == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (v == btnKey) btnSearch.requestFocus();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (v == btnSearch) btnKey.requestFocus();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                lastTopBtn = v;
                if (activeTab >= 0 && activeTab < tabViews.size()) {
                    tabViews.get(activeTab).requestFocus();
                }
                return true;
            }
            return false;
        };
        btnSearch.setOnKeyListener(topBtnKeys);
        btnKey.setOnKeyListener(topBtnKeys);
        lastTopBtn = btnSearch;

        outer.addView(top);

        // Category Horizontal Tab Bar (strictly clipped to bounds so fade never bleeds past margin)
        tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        tabScroll.setClipChildren(true);
        tabScroll.setClipToPadding(true);
        tabScroll.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        tabScroll.setClipToOutline(true);
        tabScroll.setHorizontalFadingEdgeEnabled(true);
        tabScroll.setFadingEdgeLength(dp(44));
        LinearLayout.LayoutParams tslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tslp.topMargin = dp(10);
        tslp.bottomMargin = dp(6);
        tabScroll.setLayoutParams(tslp);

        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setClipChildren(false);
        tabRow.setClipToPadding(false);
        tabRow.setPadding(dp(10), dp(10), dp(10), dp(10));

        for (int i = 0; i < TmdbCatalog.CATEGORIES.length; i++) {
            final int idx = i;
            final String catId = TmdbCatalog.CATEGORIES[i][0];
            final String catLabel = TmdbCatalog.categoryLabel(this, catId);
            final int brandColor = TmdbCatalog.appTabColor(catId);
            final int[] provLogos = providerLogoResFor(catId);
            final View tabView;

            if (provLogos.length > 0) {
                LinearLayout pill = new LinearLayout(this);
                pill.setOrientation(LinearLayout.HORIZONTAL);
                pill.setGravity(Gravity.CENTER);
                pill.setMinimumWidth(dp(72));
                pill.setPadding(dp(15), dp(6), dp(15), dp(6));
                pill.setFocusable(true);
                pill.setClickable(true);
                pill.setContentDescription(catLabel);
                pill.setTag(brandColor);

                for (int li = 0; li < provLogos.length; li++) {
                    int resId = provLogos[li];
                    if (li > 0) {
                        View div = new View(this);
                        div.setTag("logo_divider");
                        div.setBackgroundColor(0x44FFFFFF);
                        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(1), dp(14));
                        dlp.setMarginStart(dp(8));
                        dlp.setMarginEnd(dp(8));
                        pill.addView(div, dlp);
                    }
                    ImageView iv = new ImageView(this);
                    iv.setImageResource(resId);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setAdjustViewBounds(true);
                    iv.setTag(resId);
                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, dp(wordmarkHeightDp(resId)));
                    pill.addView(iv, ilp);
                }
                tabView = pill;
            } else {
                TextView tv = label(catLabel, 12.5f, 500, 0xD8FFFFFF);
                tv.setGravity(Gravity.CENTER);
                tv.setTag(brandColor);
                tv.setPadding(dp(16), dp(8), dp(16), dp(8));
                tv.setFocusable(true);
                tv.setClickable(true);
                tabView = tv;
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
            lp.setMarginEnd(dp(8));
            tabView.setLayoutParams(lp);
            styleTab(tabView, i == 0, false);

            tabView.setOnFocusChangeListener((v, hasFocus) -> {
                styleTab(tabView, idx == activeTab, hasFocus);
                if (hasFocus) {
                    smoothScrollH(tabScroll, tabView);
                    if (idx != activeTab) selectTab(idx, false);
                }
            });
            tabView.setOnClickListener(v -> selectTab(idx, true));
            tabView.setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                    if (lastTopBtn != null && lastTopBtn.isAttachedToWindow()) {
                        lastTopBtn.requestFocus();
                    }
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusLastGridItem();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (idx > 0) tabViews.get(idx - 1).requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (idx + 1 < tabViews.size()) tabViews.get(idx + 1).requestFocus();
                    return true;
                }
                return false;
            });
            tabViews.add(tabView);
            tabRow.addView(tabView);
        }
        tabScroll.addView(tabRow);
        outer.addView(tabScroll);

        // Status line
        statusText = label("Memuat katalog TMDB...", 12f, 400, 0xA8FFFFFF);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.bottomMargin = dp(8);
        statusText.setLayoutParams(stlp);
        outer.addView(statusText);

        // 5-Column Poster Grid (strictly clipped so scrolled rows NEVER overlap the header or tabs)
        grid = new RecyclerView(this);
        grid.setId(View.generateViewId());
        grid.setLayoutManager(new GridLayoutManager(this, 5));
        grid.setHasFixedSize(true);
        grid.setItemAnimator(null);
        grid.setItemViewCacheSize(24);
        grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
        grid.setClipChildren(true);
        grid.setClipToPadding(false);
        grid.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        grid.setClipToOutline(true);
        grid.setPadding(dp(12), dp(12), dp(12), dp(20));
        adapter = new PosterAdapter();
        grid.setAdapter(adapter);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(RecyclerView rv, int dx, int dy) {
                if (dy <= 0) return;
                RecyclerView.LayoutManager lm = rv.getLayoutManager();
                if (lm instanceof GridLayoutManager) {
                    int last = ((GridLayoutManager) lm).findLastVisibleItemPosition();
                    if (last >= adapter.getItemCount() - 10) {
                        loadMoreIfNeeded();
                    }
                }
            }
        });
        grid.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        for (View tv : tabViews) {
            tv.setNextFocusDownId(grid.getId());
        }
        outer.addView(grid);

        root.addView(outer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Detail Modal Overlay
        detailOverlay = new FrameLayout(this);
        detailOverlay.setVisibility(View.GONE);
        root.addView(detailOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        GlassTheme.enhanceLightReadability(root);
        if (!tabViews.isEmpty()) tabViews.get(0).requestFocus();
    }

    private void selectTab(int index, boolean immediate) {
        if (index < 0 || index >= TmdbCatalog.CATEGORIES.length) return;
        int prev = activeTab;
        if (prev >= 0 && prev < lastGridPosByTab.length) {
            lastGridPosByTab[prev] = lastGridPos;
        }
        activeTab = index;
        lastGridPos = (index >= 0 && index < lastGridPosByTab.length) ? lastGridPosByTab[index] : 0;
        if (prev >= 0 && prev < tabViews.size()) {
            styleTab(tabViews.get(prev), false, tabViews.get(prev).hasFocus());
        }
        styleTab(tabViews.get(index), true, tabViews.get(index).hasFocus());

        if (pendingTabLoad != null) main.removeCallbacks(pendingTabLoad);
        final int seq = ++loadSeq;
        activeSearchQuery = "";
        currentPage = 2;
        loadingMore = false;
        hasMorePages = true;
        final String catId = TmdbCatalog.CATEGORIES[index][0];
        final String catName = TmdbCatalog.categoryLabel(this, catId);
        statusText.setText(L("Memuat ", "Loading ") + catName + "...");

        pendingTabLoad = () -> net.execute(() -> {
            try {
                if (seq != loadSeq || isFinishing()) return;
                List<TmdbCatalog.Item> p1 = catalog.fetchCategoryPageSync(catId, 1);
                if (seq != loadSeq || isFinishing()) return;
                List<TmdbCatalog.Item> combined = new ArrayList<>(p1);
                boolean moreAvailable = !catId.startsWith("ext_") && !"latest_all".equals(catId);
                if (moreAvailable && p1.size() >= 15) {
                    try {
                        List<TmdbCatalog.Item> p2 = catalog.fetchCategoryPageSync(catId, 2);
                        if (seq != loadSeq || isFinishing()) return;
                        appendUnique(combined, p2);
                        if (p2.size() < 10) moreAvailable = false;
                    } catch (Throwable ignored) {}
                } else {
                    moreAvailable = false;
                }
                final boolean finalHasMore = moreAvailable;
                main.post(() -> {
                    if (seq != loadSeq || isFinishing()) return;
                    hasMorePages = finalHasMore;
                    loadingMore = false;
                    applyToGrid(() -> {
                        if (seq != loadSeq || isFinishing()) return;
                        grid.stopScroll();
                        adapter.setItems(combined);
                        int restorePos = Math.max(0, Math.min(lastGridPos, Math.max(0, combined.size() - 1)));
                        grid.scrollToPosition(restorePos);
                    });
                    statusText.setText(combined.isEmpty()
                            ? L("Belum ada data untuk ", "No data for ") + catName
                            : catName + "  ·  " + combined.size() + L(" judul", " titles")
                              + (finalHasMore ? L("  ·  Gulir ke bawah untuk memuat lebih banyak", "  ·  Scroll down for more") : ""));
                });
            } catch (Throwable t) {
                main.post(() -> {
                    if (seq != loadSeq || isFinishing()) return;
                    loadingMore = false;
                    statusText.setText(L("Gagal memuat ", "Failed to load ") + catName + ": " + t.getMessage());
                });
            }
        });
        main.postDelayed(pendingTabLoad, immediate ? 0L : 290L);
    }

    private void smoothScrollH(HorizontalScrollView hsv, View target) {
        if (hsv == null || target == null) return;
        hsv.post(() -> {
            int tx = Math.max(0, target.getLeft() - (hsv.getWidth() - target.getWidth()) / 2);
            if (tabScrollAnim != null) tabScrollAnim.cancel();
            tabScrollAnim = ObjectAnimator.ofInt(hsv, "scrollX", hsv.getScrollX(), tx);
            tabScrollAnim.setDuration(155L);
            tabScrollAnim.setInterpolator(easeOut);
            tabScrollAnim.start();
        });
    }

    private void focusLastGridItem() {
        if (grid == null || adapter == null || adapter.getItemCount() == 0) return;
        final int target = Math.max(0, Math.min(lastGridPos, adapter.getItemCount() - 1));
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView.requestFocus()) return;
        grid.scrollToPosition(target);
        grid.post(() -> {
            RecyclerView.ViewHolder nh = grid.findViewHolderForAdapterPosition(target);
            if (nh != null && nh.itemView.requestFocus()) return;
            grid.postOnAnimation(() -> {
                RecyclerView.ViewHolder nh2 = grid.findViewHolderForAdapterPosition(target);
                if (nh2 != null && nh2.itemView.requestFocus()) return;
                grid.requestFocus();
            });
        });
    }

    private void applyToGrid(Runnable action) {
        if (grid == null || isFinishing()) return;
        if (grid.isComputingLayout()) {
            grid.post(action);
        } else {
            action.run();
        }
    }

    private void loadMoreIfNeeded() {
        if (loadingMore || !hasMorePages || currentPage >= 25 || isFinishing()) return;
        loadingMore = true;
        final int seq = loadSeq;
        final int nextPage = currentPage + 1;
        final String searchQ = activeSearchQuery;
        final String catId = TmdbCatalog.CATEGORIES[activeTab][0];
        final String catName = TmdbCatalog.CATEGORIES[activeTab][1];

        net.execute(() -> {
            try {
                if (seq != loadSeq || isFinishing()) {
                    main.post(() -> { if (seq == loadSeq) loadingMore = false; });
                    return;
                }
                List<TmdbCatalog.Item> more = searchQ.isEmpty()
                        ? catalog.fetchCategoryPageSync(catId, nextPage)
                        : catalog.searchPageSync(searchQ, nextPage);
                main.post(() -> {
                    if (seq != loadSeq || isFinishing()) return;
                    loadingMore = false;
                    if (more == null || more.isEmpty()) {
                        hasMorePages = false;
                        return;
                    }
                    currentPage = nextPage;
                    applyToGrid(() -> {
                        if (seq != loadSeq || isFinishing()) return;
                        int added = adapter.appendItems(more);
                        if (added == 0 || more.size() < 10) hasMorePages = false;
                        String labelPrefix = searchQ.isEmpty() ? catName : ("Hasil \"" + searchQ + "\"");
                        statusText.setText(labelPrefix + "  ·  " + adapter.getItemCount()
                                + " judul" + (hasMorePages ? "  ·  Gulir terus untuk muat lagi" : ""));
                    });
                });
            } catch (Throwable ignored) {
                main.post(() -> { if (seq == loadSeq) loadingMore = false; });
            }
        });
    }

    private static void appendUnique(List<TmdbCatalog.Item> dest, List<TmdbCatalog.Item> extra) {
        if (extra == null) return;
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (TmdbCatalog.Item it : dest) {
            seen.add(it.id > 0 ? (it.mediaType + ":" + it.id) : (it.sourceName + ":" + it.title.toLowerCase(Locale.ROOT)));
        }
        for (TmdbCatalog.Item it : extra) {
            String k = it.id > 0 ? (it.mediaType + ":" + it.id) : (it.sourceName + ":" + it.title.toLowerCase(Locale.ROOT));
            if (seen.add(k)) dest.add(it);
        }
    }

    private void showSearchDialog() {
        EditText input = new EditText(this);
        input.setHint("Ketik judul film atau series (misal: Agak Laen, Dune)...");
        input.setSingleLine(true);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Cari di Katalog TMDB")
                .setView(input)
                .setPositiveButton("Cari", (d, w) -> runSearch(input.getText().toString()))
                .setNegativeButton("Batal", null)
                .show();
    }

    private void runSearch(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return;
        final int seq = ++loadSeq;
        activeSearchQuery = q;
        currentPage = 1;
        loadingMore = false;
        hasMorePages = true;
        statusText.setText("Mencari \"" + q + "\"...");
        net.execute(() -> {
            try {
                List<TmdbCatalog.Item> items = catalog.searchPageSync(q, 1);
                main.post(() -> {
                    if (seq != loadSeq || isFinishing()) return;
                    applyToGrid(() -> {
                        if (seq != loadSeq || isFinishing()) return;
                        grid.stopScroll();
                        adapter.setItems(items);
                        grid.scrollToPosition(0);
                    });
                    if (items.size() < 15) hasMorePages = false;
                    statusText.setText("Hasil pencarian \"" + q + "\"  ·  " + items.size()
                            + " judul ditemukan" + (hasMorePages ? " · Gulir ke bawah untuk muat lagi" : ""));
                    if (!items.isEmpty()) grid.post(() -> grid.requestFocus());
                });
            } catch (Throwable t) {
                main.post(() -> statusText.setText("Gagal mencari: " + t.getMessage()));
            }
        });
    }

    private void showApiKeyDialog() {
        EditText input = new EditText(this);
        input.setHint("Masukkan TMDB API Key (v3) atau Read Access Token");
        input.setSingleLine(true);
        String cur = TmdbCatalog.getApiKey(this);
        if (!cur.isEmpty()) {
            String masked = cur.length() > 8
                    ? cur.substring(0, 4) + "••••••••" + cur.substring(cur.length() - 4)
                    : "••••••••";
            input.setHint("Tersimpan lokal: " + masked + " (isi baru untuk ganti)");
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("API Key TMDB (Privat Lokal)")
                .setMessage("API key hanya disimpan secara lokal di TV ini dan tidak pernah dibagikan.")
                .setView(input)
                .setPositiveButton("Simpan", (d, w) -> {
                    String val = input.getText().toString().trim();
                    if (!val.isEmpty()) {
                        TmdbCatalog.setApiKey(this, val);
                        Toast.makeText(this, "API Key TMDB tersimpan secara privat", Toast.LENGTH_SHORT).show();
                        selectTab(activeTab, true);
                    }
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void resolveDetailQueue(TmdbCatalog.Item item) {
        List<TmdbCatalog.Item> source = null;
        if (adapter != null && adapter.items != null && !adapter.items.isEmpty()) {
            for (int i = 0; i < adapter.items.size(); i++) {
                if (adapter.items.get(i).id == item.id) {
                    source = adapter.items;
                    detailIndex = i;
                    break;
                }
            }
        }
        if (source == null) {
            List<TmdbCatalog.Item> hi = catalog.highlightsSnapshot();
            if (hi != null && !hi.isEmpty()) {
                for (int i = 0; i < hi.size(); i++) {
                    if (hi.get(i).id == item.id) {
                        source = hi;
                        detailIndex = i;
                        break;
                    }
                }
                if (source == null) {
                    List<TmdbCatalog.Item> merged = new ArrayList<>();
                    merged.add(item);
                    merged.addAll(hi);
                    source = merged;
                    detailIndex = 0;
                }
            }
        }
        if (source == null) {
            detailList = Collections.singletonList(item);
            detailIndex = 0;
        } else {
            detailList = new ArrayList<>(source);
        }
    }

    private void stepDetail(int delta) {
        if (detailList == null || detailList.size() < 2) return;
        lastStepDir = delta >= 0 ? 1 : -1;
        detailIndex = ((detailIndex + delta) % detailList.size() + detailList.size()) % detailList.size();
        openDetailInternal(detailList.get(detailIndex));
    }

    private void openDetail(TmdbCatalog.Item item) {
        if (item == null) return;
        lastStepDir = 0;
        if (detailOverlay.getVisibility() != View.VISIBLE) {
            lastGridFocus = getCurrentFocus();
        }
        resolveDetailQueue(item);
        openDetailInternal(item);
    }

    private void openDetailInternal(TmdbCatalog.Item item) {
        if (item == null || isFinishing()) return;
        final int seq = ++detailReqSeq;
        final boolean isSwitch = (lastStepDir != 0 && detailOverlay.getVisibility() == View.VISIBLE);
        final int slideDir = lastStepDir;
        lastStepDir = 0;
        if (outer != null) {
            outer.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
        detailOverlay.removeAllViews();
        detailOverlay.animate().cancel();
        if (isSwitch) {
            detailOverlay.setAlpha(1f);
            detailOverlay.setVisibility(View.VISIBLE);
        } else {
            detailOverlay.setAlpha(0f);
            detailOverlay.setVisibility(View.VISIBLE);
            detailOverlay.animate().alpha(1f).setDuration(150L).setInterpolator(easeOut).start();
        }

        // Backdrop image + dark translucent scrim
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        detailOverlay.addView(bg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (!item.backdropUrl().isEmpty()) {
            catalog.bindImage(bg, item.backdropUrl(), 960, 540, main);
        }

        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xE8060912, 0xD80A101E, 0xEE05070D}
        ));
        detailOverlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Centered Liquid Glass Card (836×486dp gives clean room for Genre pills, Pemain carousel, Synopsis & Actions)
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setPadding(dp(26), dp(20), dp(26), dp(18));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(22));
        cardBg.setColor(0xD6111827);
        cardBg.setStroke(dp(1), 0x40FFFFFF);
        card.setBackground(cardBg);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(836), dp(486));
        clp.gravity = Gravity.CENTER;
        detailOverlay.addView(card, clp);
        if (isSwitch) {
            card.setAlpha(0.28f);
            card.setTranslationX(dp(42 * slideDir));
            card.animate().alpha(1f).translationX(0f).setDuration(175L).setInterpolator(easeOut).start();
        }

        // Floating Left ‹ & Right › Movie Switch Guides when multiple movies exist
        boolean canSwitch = detailList != null && detailList.size() > 1;
        if (canSwitch) {
            TextView prevArrow = makeNavChevron("\u2039", () -> stepDetail(-1));
            FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(dp(42), dp(68));
            pl.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            pl.setMarginStart(dp(12));
            detailOverlay.addView(prevArrow, pl);

            TextView nextArrow = makeNavChevron("\u203A", () -> stepDetail(1));
            FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(dp(42), dp(68));
            nl.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
            nl.setMarginEnd(dp(12));
            detailOverlay.addView(nextArrow, nl);
        }

        // Left: Poster
        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable pBg = new GradientDrawable();
        pBg.setCornerRadius(dp(14));
        pBg.setColor(0xFF1B2436);
        poster.setBackground(pBg);
        poster.setClipToOutline(true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(236), dp(364));
        plp.gravity = Gravity.CENTER_VERTICAL;
        plp.setMarginEnd(dp(24));
        card.addView(poster, plp);
        catalog.bindImage(poster, item.posterUrl(), 342, 513, main);

        // Right: Details + Genre Pills + Cast Carousel + Synopsis + Providers + Buttons
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        String srcLbl = (item.sourceName == null || item.sourceName.isEmpty()) ? "TMDB" : item.sourceName;
        String badgeStr = ("tv".equals(item.mediaType) ? "SERIES" : L("FILM", "MOVIE"))
                + (item.ratingText().isEmpty() ? ("  ·  " + srcLbl) : ("  ·  " + item.ratingText() + " " + srcLbl));
        TextView badge = label(badgeStr, 11.5f, 600, 0xFFFBBF24);
        right.addView(badge);

        TextView titleTv = label(item.title, 22f, 700, Color.WHITE);
        titleTv.setMaxLines(2);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(2);
        right.addView(titleTv, tlp);

        TextView metaTv = label(item.year.isEmpty() ? "Memuat detail..." : item.year + "  ·  Memuat detail...",
                12f, 400, 0xB8FFFFFF);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(3);
        right.addView(metaTv, mlp);

        // Genre Pills row (rounded outlined pills like reference screenshot)
        HorizontalScrollView genreScroll = new HorizontalScrollView(this);
        genreScroll.setHorizontalScrollBarEnabled(false);
        genreScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams gslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gslp.topMargin = dp(8);
        LinearLayout genreRow = new LinearLayout(this);
        genreRow.setOrientation(LinearLayout.HORIZONTAL);
        genreRow.setGravity(Gravity.CENTER_VERTICAL);
        genreScroll.addView(genreRow);
        right.addView(genreScroll, gslp);

        // Watch providers row
        TextView provTv = label("", 11f, 600, 0xFF4ADE80);
        provTv.setSingleLine(true);
        provTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prlp.topMargin = dp(8);
        right.addView(provTv, prlp);

        // Cast / Pemain Section (circular avatars + monogram fallback + < Geser >)
        LinearLayout castSection = new LinearLayout(this);
        castSection.setOrientation(LinearLayout.VERTICAL);
        castSection.setVisibility(View.GONE);
        LinearLayout.LayoutParams cslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cslp.topMargin = dp(10);

        LinearLayout castHdr = new LinearLayout(this);
        castHdr.setOrientation(LinearLayout.HORIZONTAL);
        castHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView castTitle = label(L("Pemain", "Cast"), 12.5f, 700, 0xF5FFFFFF);
        castHdr.addView(castTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView castHint = label(L("\u2039 Geser \u203A", "\u2039 Scroll \u203A"), 10.5f, 600, 0xFF93C5FD);
        castHint.setVisibility(View.GONE);
        castHdr.addView(castHint);
        castSection.addView(castHdr);

        HorizontalScrollView castScroll = new HorizontalScrollView(this);
        castScroll.setHorizontalScrollBarEnabled(false);
        castScroll.setHorizontalFadingEdgeEnabled(true);
        castScroll.setFadingEdgeLength(dp(22));
        castScroll.setFocusable(true);
        castScroll.setClipChildren(true);
        castScroll.setClipToPadding(true);
        castScroll.setPadding(dp(4), dp(4), dp(4), dp(2));
        GradientDrawable castFocusBg = new GradientDrawable();
        castFocusBg.setCornerRadius(dp(12));
        castFocusBg.setColor(Color.TRANSPARENT);
        castScroll.setBackground(castFocusBg);
        castScroll.setOnFocusChangeListener((v, hasFocus) -> {
            GradientDrawable bgd = new GradientDrawable();
            bgd.setCornerRadius(dp(12));
            bgd.setColor(hasFocus ? 0x18FFFFFF : Color.TRANSPARENT);
            bgd.setStroke(hasFocus ? dp(1) : 0, hasFocus ? 0x6693C5FD : Color.TRANSPARENT);
            v.setBackground(bgd);
        });
        LinearLayout castRow = new LinearLayout(this);
        castRow.setOrientation(LinearLayout.HORIZONTAL);
        castRow.setGravity(Gravity.TOP);
        castRow.setPadding(dp(2), 0, dp(16), 0);
        castScroll.addView(castRow);
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = dp(2);
        castSection.addView(castScroll, crlp);
        right.addView(castSection, cslp);

        // Synopsis Header (+ Scroll hint when text overflows) + D-pad focusable Scrollable Synopsis
        LinearLayout synHdr = new LinearLayout(this);
        synHdr.setOrientation(LinearLayout.HORIZONTAL);
        synHdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView synTitle = label(L("Sinopsis", "Synopsis"), 12.5f, 700, 0xF5FFFFFF);
        synHdr.addView(synTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView synHint = label("\u25B2\u25BC Scroll", 10f, 600, 0xFF93C5FD);
        synHint.setVisibility(View.GONE);
        synHdr.addView(synHint);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.topMargin = dp(7);
        right.addView(synHdr, stlp);

        FrameLayout synWrap = new FrameLayout(this);
        ScrollView synScroll = new ScrollView(this);
        synScroll.setFocusable(true);
        synScroll.setVerticalScrollBarEnabled(false);
        synScroll.setVerticalFadingEdgeEnabled(true);
        synScroll.setFadingEdgeLength(dp(18));
        synScroll.setPadding(dp(6), dp(3), dp(12), dp(3));
        synScroll.setClipToPadding(true);
        synScroll.setOnFocusChangeListener((v, hasFocus) -> {
            GradientDrawable sbg = new GradientDrawable();
            sbg.setCornerRadius(dp(10));
            sbg.setColor(hasFocus ? 0x18FFFFFF : Color.TRANSPARENT);
            sbg.setStroke(hasFocus ? dp(1) : 0, hasFocus ? 0x6693C5FD : Color.TRANSPARENT);
            v.setBackground(sbg);
        });
        LinearLayout.LayoutParams sylp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sylp.topMargin = dp(2);
        sylp.bottomMargin = dp(8);
        TextView synTv = label(item.overview.isEmpty()
                ? L("Memuat sinopsis Bahasa Indonesia...", "Loading synopsis...") : item.overview,
                12.5f, 400, 0xE6FFFFFF);
        synTv.setLineSpacing(dp(2), 1f);
        synScroll.addView(synTv);
        synWrap.addView(synScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(synWrap, synScroll, 2, false);
        right.addView(synWrap, sylp);
        synScroll.post(() -> synHint.setVisibility(
                synScroll.canScrollVertically(1) || synScroll.canScrollVertically(-1) ? View.VISIBLE : View.GONE));

        // Action Buttons Row
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setClipChildren(false);
        actions.setClipToPadding(false);
        actions.setPadding(dp(4), dp(5), dp(4), dp(5));

        final String[] trailerKeyHolder = {""};
        final List<String> providersHolder = new ArrayList<>();
        final List<String> rentBuyHolder = new ArrayList<>();

        TextView btnTrailer = makeActionPill(L("\u25B6  Tonton Trailer", "\u25B6  Watch Trailer"), 0xCCEF4444, () ->
                openTrailer(trailerKeyHolder[0], item.title));
        LinearLayout.LayoutParams b1lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        b1lp.setMarginEnd(dp(10));
        btnTrailer.setLayoutParams(b1lp);
        actions.addView(btnTrailer);

        TextView btnWatch = makeActionPill(L("Tonton di Aplikasi", "Watch in App"), 0xCC2563EB, () ->
                openStreamingPicker(item.title, providersHolder, rentBuyHolder));
        LinearLayout.LayoutParams b2lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        b2lp.setMarginEnd(dp(10));
        btnWatch.setLayoutParams(b2lp);
        actions.addView(btnWatch);

        TextView btnClose = makeActionPill(L("Tutup", "Close"), 0x33FFFFFF, this::closeDetail);
        btnClose.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        actions.addView(btnClose);

        // Allow seamless D-pad Left/Right scrolling of Pemain row + UP/DOWN into Sinopsis & Actions
        castScroll.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                castScroll.smoothScrollBy(dp(160), 0);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                castScroll.smoothScrollBy(-dp(160), 0);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                synScroll.requestFocus();
                return true;
            }
            return false;
        });

        // Allow seamless D-pad UP/DOWN scrolling of Sinopsis + LEFT/RIGHT movie switching
        synScroll.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (synScroll.canScrollVertically(1)) {
                    synScroll.smoothScrollBy(0, dp(72));
                } else {
                    (lastDetailActionBtn != null ? lastDetailActionBtn : btnTrailer).requestFocus();
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (synScroll.canScrollVertically(-1)) {
                    synScroll.smoothScrollBy(0, -dp(72));
                } else if (castSection.getVisibility() == View.VISIBLE) {
                    castScroll.requestFocus();
                }
                return true;
            }
            if (canSwitch && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                stepDetail(-1);
                return true;
            }
            if (canSwitch && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                stepDetail(1);
                return true;
            }
            return false;
        });

        lastDetailActionBtn = btnTrailer;
        // Preserve makeActionPill's focus highlight listener while tracking last focused action button!
        for (TextView actBtn : new TextView[]{btnTrailer, btnWatch, btnClose}) {
            final View.OnFocusChangeListener baseFocus = actBtn.getOnFocusChangeListener();
            actBtn.setOnFocusChangeListener((v, f) -> {
                if (baseFocus != null) baseFocus.onFocusChange(v, f);
                if (f) lastDetailActionBtn = v;
            });
        }
        if (canSwitch) {
            btnTrailer.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    stepDetail(-1);
                    return true;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    synScroll.requestFocus();
                    return true;
                }
                return false;
            });
            btnWatch.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    synScroll.requestFocus();
                    return true;
                }
                return false;
            });
            btnClose.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    stepDetail(1);
                    return true;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    synScroll.requestFocus();
                    return true;
                }
                return false;
            });
        } else {
            View.OnKeyListener upToSyn = (v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    synScroll.requestFocus();
                    return true;
                }
                return false;
            };
            btnTrailer.setOnKeyListener(upToSyn);
            btnWatch.setOnKeyListener(upToSyn);
            btnClose.setOnKeyListener(upToSyn);
        }

        right.addView(actions);

        if (canSwitch) {
            String guideText = "\u25C0  Film Sebelumnya   \u00B7   " + (detailIndex + 1) + " / " + detailList.size()
                    + "   \u00B7   Film Berikutnya  \u25B6   (atau CH\u00B1)";
            TextView guideTv = label(guideText, 10f, 500, 0x99FFFFFF);
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            glp.topMargin = dp(8);
            right.addView(guideTv, glp);
        }

        card.addView(right);
        btnTrailer.requestFocus();

        // Load full details asynchronously
        net.execute(() -> {
            try {
                TmdbCatalog.Detail d = catalog.fetchDetailSync(item);
                main.post(() -> {
                    if (isFinishing() || seq != detailReqSeq || detailOverlay.getVisibility() != View.VISIBLE) return;
                    if (!d.base.backdropUrl().isEmpty()) {
                        catalog.bindImage(bg, d.base.backdropUrl(), 960, 540, main);
                    }
                    titleTv.setText(d.base.title);
                    String meta = d.metaLine;
                    if (!d.originalTitle.isEmpty()) meta = d.originalTitle + "  ·  " + meta;
                    metaTv.setText(meta);

                    // Populate outlined genre pills
                    genreRow.removeAllViews();
                    if (d.genres != null && !d.genres.isEmpty()) {
                        for (int gi = 0; gi < d.genres.size(); gi++) {
                            TextView gp = label(d.genres.get(gi), 10.5f, 500, 0xE6FFFFFF);
                            gp.setSingleLine(true);
                            gp.setPadding(dp(12), dp(4), dp(12), dp(4));
                            GradientDrawable gbg = new GradientDrawable();
                            gbg.setCornerRadius(dp(14));
                            gbg.setColor(0x1AFFFFFF);
                            gbg.setStroke(dp(1), 0x45FFFFFF);
                            gp.setBackground(gbg);
                            LinearLayout.LayoutParams gpl = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            if (gi < d.genres.size() - 1) gpl.setMarginEnd(dp(7));
                            genreRow.addView(gp, gpl);
                        }
                        genreScroll.setVisibility(View.VISIBLE);
                    } else {
                        genreScroll.setVisibility(View.GONE);
                    }

                    // Populate Pemain circular avatars (photo or 2-letter monogram fallback)
                    castRow.removeAllViews();
                    if (d.cast != null && !d.cast.isEmpty()) {
                        for (int ci = 0; ci < d.cast.size(); ci++) {
                            TmdbCatalog.CastMember cm = d.cast.get(ci);
                            LinearLayout cell = new LinearLayout(MovieHubActivity.this);
                            cell.setOrientation(LinearLayout.VERTICAL);
                            cell.setGravity(Gravity.CENTER_HORIZONTAL);
                            LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(
                                    dp(78), ViewGroup.LayoutParams.WRAP_CONTENT);
                            if (ci < d.cast.size() - 1) cellLp.setMarginEnd(dp(10));

                            FrameLayout avatarBox = new FrameLayout(MovieHubActivity.this);
                            GradientDrawable avBg = new GradientDrawable();
                            avBg.setShape(GradientDrawable.OVAL);
                            avBg.setColor(0xFF283244);
                            avBg.setStroke(dp(1), 0x3AFFFFFF);
                            avatarBox.setBackground(avBg);
                            avatarBox.setOutlineProvider(new ViewOutlineProvider() {
                                @Override
                                public void getOutline(View view, Outline outline) {
                                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                                }
                            });
                            avatarBox.setClipToOutline(true);

                            TextView initials = label(cm.initials(), 14f, 700, 0xE6FFFFFF);
                            initials.setGravity(Gravity.CENTER);
                            avatarBox.addView(initials, new FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                            String profUrl = cm.profileUrl();
                            if (!profUrl.isEmpty()) {
                                ImageView avIv = new ImageView(MovieHubActivity.this);
                                avIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                avatarBox.addView(avIv, new FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                                catalog.bindImage(avIv, profUrl, 185, 185, main);
                            }

                            cell.addView(avatarBox, new LinearLayout.LayoutParams(dp(46), dp(46)));

                            TextView nm = label(cm.name, 10f, 600, 0xF5FFFFFF);
                            nm.setSingleLine(true);
                            nm.setEllipsize(TextUtils.TruncateAt.END);
                            nm.setGravity(Gravity.CENTER_HORIZONTAL);
                            LinearLayout.LayoutParams nmlp = new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            nmlp.topMargin = dp(3);
                            cell.addView(nm, nmlp);

                            if (!cm.character.isEmpty()) {
                                TextView rl = label(cm.character, 9f, 400, 0xA8FFFFFF);
                                rl.setSingleLine(true);
                                rl.setEllipsize(TextUtils.TruncateAt.END);
                                rl.setGravity(Gravity.CENTER_HORIZONTAL);
                                LinearLayout.LayoutParams rllp = new LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                                rllp.topMargin = dp(1);
                                cell.addView(rl, rllp);
                            }

                            castRow.addView(cell, cellLp);
                        }
                        castHint.setVisibility(d.cast.size() > 4 ? View.VISIBLE : View.GONE);
                        castSection.setVisibility(View.VISIBLE);
                    } else {
                        castSection.setVisibility(View.GONE);
                    }

                    synTv.setText(d.synopsis);
                    synScroll.scrollTo(0, 0);
                    synScroll.post(() -> synHint.setVisibility(
                            synScroll.canScrollVertically(1) || synScroll.canScrollVertically(-1) ? View.VISIBLE : View.GONE));
                    trailerKeyHolder[0] = d.trailerYoutubeKey;
                    providersHolder.clear();
                    providersHolder.addAll(d.idProviders);
                    rentBuyHolder.clear();
                    rentBuyHolder.addAll(d.rentBuyProviders);
                    if (!d.idProviders.isEmpty() || !d.rentBuyProviders.isEmpty()) {
                        StringBuilder ps = new StringBuilder();
                        if (!d.idProviders.isEmpty()) {
                            ps.append("Streaming di ID:  ").append(TextUtils.join(" · ", d.idProviders));
                        }
                        if (!d.rentBuyProviders.isEmpty()) {
                            if (ps.length() > 0) ps.append("   |   ");
                            ps.append("Sewa/Beli:  ").append(TextUtils.join(" · ", d.rentBuyProviders));
                        }
                        provTv.setText(ps.toString());
                        provTv.setTextColor(0xFF4ADE80);
                    } else {
                        provTv.setText("Cek ketersediaan di Netflix / Prime / Disney+ / Max / Vidio");
                        provTv.setTextColor(0xA8FFFFFF);
                    }
                    btnTrailer.setText(d.trailerYoutubeKey.isEmpty() ? "\u25B6  Cari Trailer YT" : "\u25B6  Tonton Trailer");
                });
            } catch (Throwable ignored) {
            }
        });
    }

    private void closeDetail() {
        detailReqSeq++;
        if (detailOverlay != null) {
            detailOverlay.setVisibility(View.GONE);
            detailOverlay.removeAllViews();
        }
        if (outer != null) {
            outer.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        }
        if (adapter != null && adapter.getItemCount() > 0) {
            if (detailList != null && detailIndex >= 0 && detailIndex < detailList.size()) {
                TmdbCatalog.Item cur = detailList.get(detailIndex);
                for (int i = 0; i < adapter.items.size(); i++) {
                    TmdbCatalog.Item g = adapter.items.get(i);
                    if ((cur.id > 0 && g.id == cur.id) || cur.title.equals(g.title)) {
                        lastGridPos = i;
                        if (activeTab >= 0 && activeTab < lastGridPosByTab.length) {
                            lastGridPosByTab[activeTab] = i;
                        }
                        break;
                    }
                }
            }
            focusLastGridItem();
        } else if (!tabViews.isEmpty() && activeTab >= 0 && activeTab < tabViews.size()) {
            tabViews.get(activeTab).requestFocus();
        }
    }

    private void openTrailer(String ytKey, String title) {
        try {
            Uri uri = (ytKey != null && !ytKey.isEmpty())
                    ? Uri.parse("https://www.youtube.com/watch?v=" + ytKey)
                    : Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(title + " official trailer"));
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "Gagal membuka YouTube", Toast.LENGTH_SHORT).show();
        }
    }

    private String findInstalledPkg(PackageManager pm, String[] appRow) {
        for (int i = 1; i < appRow.length; i++) {
            Intent launch = pm.getLeanbackLaunchIntentForPackage(appRow[i]);
            if (launch == null) launch = pm.getLaunchIntentForPackage(appRow[i]);
            if (launch != null) return appRow[i];
        }
        return "";
    }

    private static boolean providerMatchesApp(String providerName, String appName) {
        String p = providerName.toLowerCase(Locale.ROOT);
        String a = appName.toLowerCase(Locale.ROOT);
        if (p.equals(a)) return true;
        if (a.contains("disney") && (p.contains("disney") || p.contains("hotstar"))) return true;
        if (a.contains("prime") && (p.contains("prime") || p.contains("amazon"))) return true;
        if (a.contains("hbo") && (p.contains("hbo") || p.equals("max"))) return true;
        if (a.contains("apple") && p.contains("apple")) return true;
        if (a.contains("catchplay") && p.contains("catchplay")) return true;
        if (a.contains("bstation") && (p.contains("bstation") || p.contains("bilibili"))) return true;
        return p.contains(a) || a.contains(p);
    }

    private void openStreamingPicker(String title, List<String> idProviders, List<String> rentBuyProviders) {
        PackageManager pm = getPackageManager();
        List<String> labels = new ArrayList<>();
        List<String> actionPkgs = new ArrayList<>();
        List<Boolean> isStore = new ArrayList<>();
        java.util.Set<String> addedApps = new java.util.HashSet<>();

        // 1. Confirmed streaming/rent platforms in Indonesia first (installed -> Open, not installed -> Play Store)
        for (String[] app : STREAMING_APPS) {
            String appName = app[0];
            boolean inStream = false, inRent = false;
            for (String p : idProviders) {
                if (providerMatchesApp(p, appName)) { inStream = true; break; }
            }
            if (!inStream) {
                for (String p : rentBuyProviders) {
                    if (providerMatchesApp(p, appName)) { inRent = true; break; }
                }
            }
            if (!inStream && !inRent) continue;
            String installed = findInstalledPkg(pm, app);
            addedApps.add(appName);
            String tag = inStream ? "Tersedia di ID" : "Sewa/Beli ID";
            if (!installed.isEmpty()) {
                labels.add("\u2713  " + appName + "  ·  " + tag + " (Buka)");
                actionPkgs.add(installed);
                isStore.add(false);
            } else {
                labels.add("\u2713  " + appName + "  ·  " + tag + " (Pasang di Play Store)");
                actionPkgs.add(app[1]);
                isStore.add(true);
            }
        }

        // 2. All other installed streaming/video apps on this TV
        for (String[] app : STREAMING_APPS) {
            String appName = app[0];
            if (addedApps.contains(appName)) continue;
            String installed = findInstalledPkg(pm, app);
            if (!installed.isEmpty()) {
                addedApps.add(appName);
                labels.add(appName + "  ·  Terpasang di TV");
                actionPkgs.add(installed);
                isStore.add(false);
            }
        }

        // 3. Major Indonesia OTT services not installed yet (for quick availability check / install)
        for (String major : new String[]{"Netflix", "Disney+ Hotstar", "Prime Video", "HBO Max", "Apple TV+", "Vidio", "Viu", "CATCHPLAY+", "WeTV", "iQIYI"}) {
            if (addedApps.contains(major)) continue;
            for (String[] app : STREAMING_APPS) {
                if (app[0].equals(major)) {
                    labels.add(major + "  ·  Cek / Pasang di Play Store");
                    actionPkgs.add(app[1]);
                    isStore.add(true);
                    addedApps.add(major);
                    break;
                }
            }
        }

        android.widget.ArrayAdapter<String> listAdapter = new android.widget.ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                applyGoogleSansFlex(tv, 500);
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                return tv;
            }
        };
        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Tonton \"" + title + "\" (Region Indonesia)")
                .setAdapter(listAdapter, (d, which) -> {
                    String pkg = actionPkgs.get(which);
                    boolean openStore = isStore.get(which);
                    try {
                        if (openStore) {
                            Intent st = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg));
                            st.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(st);
                            return;
                        }
                        if ("com.google.android.youtube.tv".equals(pkg)) {
                            openTrailer("", title);
                            return;
                        }
                        Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
                        if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
                        if (launch != null) {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(launch);
                        }
                    } catch (Throwable t) {
                        Toast.makeText(this, "Gagal membuka aplikasi", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Tutup", null)
                .show();
        TextView titleView = dialog.findViewById(android.R.id.title);
        if (titleView != null) applyGoogleSansFlex(titleView, 600);
    }

    private final class PosterAdapter extends RecyclerView.Adapter<PosterAdapter.VH> {
        private List<TmdbCatalog.Item> items = new ArrayList<>();

        PosterAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            if (position < 0 || position >= items.size()) return RecyclerView.NO_ID;
            TmdbCatalog.Item it = items.get(position);
            if (it.id > 0) return (((long) ("tv".equals(it.mediaType) ? 2 : 1)) << 32) | (it.id & 0xFFFFFFFFL);
            return ((long) (it.sourceName + ":" + it.title).hashCode()) & 0xFFFFFFFFL;
        }

        void setItems(List<TmdbCatalog.Item> next) {
            items = next != null ? new ArrayList<>(next) : new ArrayList<>();
            notifyDataSetChanged();
        }

        int appendItems(List<TmdbCatalog.Item> more) {
            int before = items.size();
            appendUnique(items, more);
            int added = items.size() - before;
            if (added > 0) notifyItemRangeInserted(before, added);
            return added;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup parent, int viewType) {
            LinearLayout card = new LinearLayout(parent.getContext());
            card.setOrientation(LinearLayout.VERTICAL);
            card.setFocusable(true);
            card.setClickable(true);
            card.setPadding(dp(6), dp(6), dp(6), dp(8));
            RecyclerView.LayoutParams rlp = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(dp(5), dp(5), dp(5), dp(10));
            card.setLayoutParams(rlp);

            FrameLayout posterBox = new FrameLayout(parent.getContext());
            GradientDrawable pBg = new GradientDrawable();
            pBg.setCornerRadius(dp(12));
            pBg.setColor(0xFF182233);
            posterBox.setBackground(pBg);
            posterBox.setClipToOutline(true);
            posterBox.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));

            ImageView poster = new ImageView(parent.getContext());
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            posterBox.addView(poster, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            TextView badge = label("", 10f, 700, Color.WHITE);
            badge.setPadding(dp(7), dp(3), dp(7), dp(3));
            GradientDrawable bBg = new GradientDrawable();
            bBg.setCornerRadius(dp(7));
            bBg.setColor(0xC00B1120);
            badge.setBackground(bBg);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.TOP | Gravity.END;
            blp.setMargins(dp(6), dp(6), dp(6), dp(6));
            posterBox.addView(badge, blp);

            card.addView(posterBox);

            TextView title = label("", 12.5f, 600, Color.WHITE);
            title.setSingleLine(true);
            Marquee.apply(title);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(6);
            card.addView(title, tlp);

            TextView sub = label("", 11f, 400, 0x99FFFFFF);
            sub.setSingleLine(true);
            card.addView(sub);

            final GradientDrawable idleBg = makeCardBg(false);
            final GradientDrawable focusBg = makeCardBg(true);
            card.setBackground(idleBg);
            card.setOnFocusChangeListener((v, hasFocus) -> {
                v.setBackground(hasFocus ? focusBg : idleBg);
                v.setTranslationZ(hasFocus ? dp(8) : 0f);
                v.animate().cancel();
                float sc = hasFocus ? 1.04f : 1.0f;
                v.animate().scaleX(sc).scaleY(sc).setDuration(125L).setInterpolator(easeOut).start();
            });
            return new VH(card, poster, badge, title, sub, idleBg, focusBg);
        }

        @Override
        public void onBindViewHolder(VH h, int pos) {
            TmdbCatalog.Item it = items.get(pos);
            h.itemView.animate().cancel();
            boolean focused = h.itemView.hasFocus();
            h.itemView.setScaleX(focused ? 1.04f : 1.0f);
            h.itemView.setScaleY(focused ? 1.04f : 1.0f);
            h.itemView.setTranslationZ(focused ? dp(8) : 0f);
            h.itemView.setBackground(focused ? h.focusBg : h.idleBg);
            h.title.setText(it.title);
            if (hasNonLatin(it.title)) {
                h.title.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                applyGoogleSansFlex(h.title, 600);
            }
            String typeLabel = "tv".equals(it.mediaType) ? "Series" : "Film";
            h.sub.setText(it.year.isEmpty() ? typeLabel : it.year + "  ·  " + typeLabel);
            String rt = it.ratingText();
            if (!rt.isEmpty()) {
                h.badge.setText(rt);
                h.badge.setTextColor(0xFFFBBF24);
                h.badge.setVisibility(View.VISIBLE);
            } else {
                h.badge.setVisibility(View.GONE);
            }
            catalog.bindImage(h.poster, it.posterUrl(), 260, 390, main);
            h.itemView.setOnFocusChangeListener((v, f) -> {
                if (f) {
                    lastGridFocus = v;
                    int p = h.getBindingAdapterPosition();
                    if (p >= 0) {
                        lastGridPos = p;
                        if (activeTab >= 0 && activeTab < lastGridPosByTab.length) {
                            lastGridPosByTab[activeTab] = p;
                        }
                    }
                }
                v.animate().scaleX(f ? 1.04f : 1.0f).scaleY(f ? 1.04f : 1.0f).setDuration(130L).start();
                v.setTranslationZ(f ? dp(8) : 0f);
                v.setBackground(f ? h.focusBg : h.idleBg);
            });
            h.itemView.setOnClickListener(v -> openDetail(it));
            h.itemView.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                int p = h.getBindingAdapterPosition();
                if (p < 0) return false;
                int total = items.size();
                int col = p % 5;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP && p < 5) {
                    if (activeTab >= 0 && activeTab < tabViews.size()) {
                        tabViews.get(activeTab).requestFocus();
                        return true;
                    }
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && col == 0) {
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && (col == 4 || p == total - 1)) {
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && p + 5 >= total) {
                    int lastRowStart = ((total - 1) / 5) * 5;
                    if (p < lastRowStart && total > 0) {
                        // Partial last row below: step cleanly to last item instead of jumping randomly
                        RecyclerView.ViewHolder lastVh = grid.findViewHolderForAdapterPosition(total - 1);
                        if (lastVh != null) lastVh.itemView.requestFocus();
                    }
                    return true;
                }
                return false;
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        final class VH extends RecyclerView.ViewHolder {
            final ImageView poster;
            final TextView badge, title, sub;
            final GradientDrawable idleBg, focusBg;
            VH(View v, ImageView poster, TextView badge, TextView title, TextView sub,
               GradientDrawable idleBg, GradientDrawable focusBg) {
                super(v);
                this.poster = poster;
                this.badge = badge;
                this.title = title;
                this.sub = sub;
                this.idleBg = idleBg;
                this.focusBg = focusBg;
            }
        }
    }

    private GradientDrawable makeCardBg(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(focused ? 0x33FFFFFF : 0x12FFFFFF);
        bg.setStroke(dp(focused ? 2 : 1), focused ? Color.WHITE : 0x20FFFFFF);
        return bg;
    }

    private static int[] providerLogoResFor(String catId) {
        if (catId == null) return new int[0];
        switch (catId) {
            case "app_netflix": return new int[]{R.drawable.ic_prov_netflix};
            case "app_vidio": return new int[]{R.drawable.ic_prov_vidio};
            case "app_viu": return new int[]{R.drawable.ic_prov_viu};
            case "app_max": return new int[]{R.drawable.ic_prov_hbomax};
            case "app_disney": return new int[]{R.drawable.ic_prov_disney};
            case "app_prime": return new int[]{R.drawable.ic_prov_prime};
            case "app_appletv": return new int[]{R.drawable.ic_prov_appletv};
            case "app_catchplay": return new int[]{R.drawable.ic_prov_catchplay};
            case "app_wetv_iqiyi": return new int[]{R.drawable.ic_prov_wetv, R.drawable.ic_prov_iqiyi};
            default: return new int[0];
        }
    }

    private static int wordmarkHeightDp(int resId) {
        if (resId == R.drawable.ic_prov_hbomax) return 22;
        if (resId == R.drawable.ic_prov_disney) return 23;
        if (resId == R.drawable.ic_prov_vidio) return 19;
        if (resId == R.drawable.ic_prov_viu) return 18;
        if (resId == R.drawable.ic_prov_prime) return 18;
        if (resId == R.drawable.ic_prov_appletv) return 18;
        if (resId == R.drawable.ic_prov_wetv) return 18;
        if (resId == R.drawable.ic_prov_netflix) return 15;
        if (resId == R.drawable.ic_prov_iqiyi) return 13;
        if (resId == R.drawable.ic_prov_catchplay) return 11;
        return 17;
    }

    private void styleTab(View v, boolean active, boolean focused) {
        int brand = (v.getTag() instanceof Integer) ? (Integer) v.getTag() : 0;
        TextView tv = (v instanceof TextView) ? (TextView) v : v.findViewWithTag("tab_label");
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch instanceof ImageView && ch.getTag() instanceof Integer) {
                    ImageView iv = (ImageView) ch;
                    int resId = (Integer) ch.getTag();
                    if (resId == R.drawable.ic_prov_hbomax
                            || resId == R.drawable.ic_prov_disney
                            || resId == R.drawable.ic_prov_appletv) {
                        if (focused) {
                            iv.clearColorFilter();
                        } else {
                            iv.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
                        }
                    } else if (resId == R.drawable.ic_prov_wetv) {
                        iv.setImageResource(focused ? R.drawable.ic_prov_wetv : R.drawable.ic_prov_wetv_light);
                    }
                } else if ("logo_divider".equals(ch.getTag())) {
                    ch.setBackgroundColor(focused ? 0x33000000 : 0x44FFFFFF);
                }
            }
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        if (focused) {
            bg.setColor(Color.WHITE);
            if (brand != 0) bg.setStroke(dp(2), brand);
            if (tv != null) tv.setTextColor(0xFF0A0F1A);
        } else if (active) {
            int base = brand != 0 ? brand : 0xFF38BDF8;
            bg.setColor((base & 0x00FFFFFF) | 0x44000000);
            bg.setStroke(dp(1), (base & 0x00FFFFFF) | 0xAA000000);
            if (tv != null) tv.setTextColor(Color.WHITE);
        } else if (brand != 0) {
            bg.setColor((brand & 0x00FFFFFF) | 0x22000000);
            bg.setStroke(dp(1), (brand & 0x00FFFFFF) | 0x66000000);
            if (tv != null) tv.setTextColor(0xE6FFFFFF);
        } else {
            bg.setColor(0x18FFFFFF);
            bg.setStroke(dp(1), 0x26FFFFFF);
            if (tv != null) tv.setTextColor(0xCCFFFFFF);
        }
        v.setBackground(bg);
    }

    private TextView makeActionPill(String text, int bgColor, Runnable onClick) {
        TextView tv = label(text, 12.5f, 600, Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16), 0, dp(16), 0);
        tv.setFocusable(true);
        tv.setClickable(true);
        Runnable apply = () -> {};
        stylePill(tv, bgColor, false);
        tv.setOnFocusChangeListener((v, hasFocus) -> {
            stylePill(tv, bgColor, hasFocus);
            v.animate().cancel();
            float s = hasFocus ? 1.05f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(110).start();
        });
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private void stylePill(TextView tv, int baseColor, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        if (focused) {
            bg.setColor(Color.WHITE);
            tv.setTextColor(0xFF0A0F1A);
        } else {
            bg.setColor(baseColor);
            bg.setStroke(dp(1), 0x40FFFFFF);
            tv.setTextColor(Color.WHITE);
        }
        tv.setBackground(bg);
    }

    private TextView makeNavChevron(String glyph, Runnable onClick) {
        TextView tv = label(glyph, 30f, 300, 0xD9FFFFFF);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        tv.setFocusable(false);
        tv.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(22));
        bg.setColor(0x30FFFFFF);
        bg.setStroke(dp(1), 0x45FFFFFF);
        tv.setBackground(bg);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private static boolean hasNonLatin(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > 0x024F && !(c >= 0x2000 && c <= 0x26FF)) return true;
        }
        return false;
    }

    private void applyGoogleSansFlex(TextView tv, int weight) {
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {
            tv.setTypeface(Typeface.SANS_SERIF, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        applyGoogleSansFlex(tv, weight);
        return tv;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    public void finish() {
        super.finish();
        MotionFX.finishHub(this);
    }
}
