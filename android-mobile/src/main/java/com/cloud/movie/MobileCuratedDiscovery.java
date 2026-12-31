package com.cloud.movie;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Zero-config curated discovery &amp; global trending billboard catalog service for Android Mobile.
 *
 * <p>Architectural boundary:
 *
 * <ul>
 *   <li>Supplies public metadata charts from Douban &amp; Bilibili trending endpoints
 *       across <b>电影 / 电视剧 / 动漫 / 综艺</b> unrestricted by country or region — requires ZERO
 *       TMDB or IMDb API keys. Studio shelves use only the bundled editorial catalog and optional verified TMDB additions.
 *   <li>Drives BOTH the top Immersive Hero billboard (decoupled from the active CMS source's
 *       default listing) and all dynamic below-hero curated topic sections so recommendations
 *       automatically stay fresh with recent trending releases.
 *   <li>NEVER ships or plays built-in stream URLs. Tapping any curated item opens {@link
 *       MobileDetailScreen} with {@link #curatedSiteSentinel()}, which searches ONLY the user's own
 *       added subscription sources to resolve playable lines &amp; episodes.
 * </ul>
 */
final class MobileCuratedDiscovery {
    static final String SENTINEL_SITE_KEY = "__curated_discovery__";
    static final String ID_CN_HOT = "cn_hot";
    static final String ID_WEEKLY_TRENDING = "weekly_trending";
    static final String ID_CN_VARIETY = "cn_variety";
    static final String ID_DOUBAN_TOP = "douban_top";
    static final String ID_ROTTEN_TOMATOES = "rotten_tomatoes";
    static final String ID_DISNEY = "disney";
    static final String ID_MARVEL = "marvel";
    static final String ID_DC = "dc";
    static final String ID_HOT_ANIME = "hot_anime";

    static final String CAT_MOVIE = "电影";
    static final String CAT_DRAMA = "电视剧";
    static final String CAT_ANIME = "动漫";
    static final String CAT_VARIETY = "综艺";

    private static final int SRC_DOUBAN = 0;
    private static final int SRC_BILIBILI_PGC = 1;

    private static final long CACHE_TTL_MS = 2L * 60L * 60L * 1000L;
    private static final String DISK_CACHE_V2 = "curated_discovery_v2.json";
    private static final String DISK_CACHE_V1 = "curated_discovery_v1.json";
    private static final String STUDIO_POSTERS_CACHE = "studio_posters_v1.json";
    private static final Map<String, String> RESOLVED_POSTERS_BY_ID = new ConcurrentHashMap<>();
    private static volatile long lastStudioPostersSavedMs = 0L;
    private static final String MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15"
                    + " (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko)"
                    + " Chrome/126.0.0.0 Safari/537.36";

    private static final Pattern TAG_NOISE =
            Pattern.compile(
                    "(?i)[\\(\\[（【].*?(?:4k|hdr|臻彩|杜比|蓝光|国语|粤语|中字|未删减|完整版|高清|hd|1080p|2160p|抢先|tc|ts).*?[\\)\\]）】]");
    private static final Pattern PUNCT_NOISE = Pattern.compile("[\\s:：·\\-—_,.，。!！?？《》「」]+");
    private static final Pattern MOTION_COMIC = Pattern.compile("(?:动态漫|动态漫画|有声漫|解说|沙雕动画)");

    static final class Endpoint {
        final String url;
        final String referer;
        final int sourceType;
        final String categoryTag;

        Endpoint(String url, String referer, int sourceType, String categoryTag) {
            this.url = url;
            this.referer = referer;
            this.sourceType = sourceType;
            this.categoryTag = categoryTag;
        }
    }

    static final class ModuleSpec {
        final String id;
        final String title;
        final String subtitle;
        final String badgeText;
        final int iconId;
        final int accentColor;
        final String liveUrl;
        final String referer;
        final String defaultCategory;
        final List<Endpoint> endpoints;
        final List<Cms.Video> seedItems;

        ModuleSpec(
                String id,
                String title,
                String subtitle,
                String badgeText,
                int iconId,
                int accentColor,
                String defaultCategory,
                List<Endpoint> endpoints,
                List<Cms.Video> seedItems) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
            this.badgeText = badgeText;
            this.iconId = iconId;
            this.accentColor = accentColor;
            this.defaultCategory = defaultCategory == null ? "" : defaultCategory;
            this.endpoints =
                    endpoints == null
                            ? Collections.<Endpoint>emptyList()
                            : Collections.unmodifiableList(endpoints);
            this.liveUrl = this.endpoints.isEmpty() ? "" : this.endpoints.get(0).url;
            this.referer =
                    this.endpoints.isEmpty()
                            ? "https://m.douban.com/"
                            : this.endpoints.get(0).referer;
            this.seedItems = Collections.unmodifiableList(seedItems);
        }
    }

    static final class CacheEntry {
        final long fetchedAtMs;
        final List<Cms.Video> items;
        // Studio titles and synopses follow website language; public charts use the empty tag.
        final String language;

        CacheEntry(long fetchedAtMs, List<Cms.Video> items) {
            this(fetchedAtMs, items, "");
        }

        CacheEntry(long fetchedAtMs, List<Cms.Video> items, String language) {
            this.fetchedAtMs = fetchedAtMs;
            this.items = items;
            this.language = language;
        }

        boolean inLanguage(String requested) {
            return language.equals(requested);
        }
    }

    private static final ConcurrentHashMap<String, CacheEntry> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> BACKDROP_BY_ID = new ConcurrentHashMap<>();
    private static final Map<String, String> GENRE_BY_ID = new ConcurrentHashMap<>();
    private static final Map<String, String> CATEGORY_BY_ID = new ConcurrentHashMap<>();
    private static final Object DISK_LOCK = new Object();
    private static final String SESSION_DOUBAN_BID = generateDoubanBid();
    private static final String SESSION_BILI_COOKIE = generateBiliSessionCookie();
    private static volatile boolean diskHydrated = false;
    private static volatile OkHttpClient sharedHttpClient;

    private static final ExecutorService COORDINATOR_POOL =
            newDaemonPool(2, "mobile-curated-coord");
    private static final ExecutorService FETCH_POOL = newDaemonPool(10, "mobile-curated-fetch");

    /** 8 canonical curated discovery modules preserved for Home &amp; parity invariants. */
    static final List<ModuleSpec> MODULES = buildModules();

    /** Dedicated global recent Anime module (Douban tv_animation + Bilibili PGC rank). */
    static final ModuleSpec ANIME_SPEC = buildAnimeModule();

    /** All live modules fetched, cached, and persisted together (8 canonical + Anime). */
    static final List<ModuleSpec> ALL_MODULES = buildAllModules();

    private MobileCuratedDiscovery() {}

    private static ExecutorService newDaemonPool(int threads, final String name) {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        threads,
                        threads,
                        25L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, name);
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static OkHttpClient httpClient() {
        OkHttpClient existing = sharedHttpClient;
        if (existing != null) return existing;
        synchronized (MobileCuratedDiscovery.class) {
            if (sharedHttpClient != null) return sharedHttpClient;
            ThreadPoolExecutor exec =
                    new ThreadPoolExecutor(
                            6,
                            20,
                            45L,
                            TimeUnit.SECONDS,
                            new LinkedBlockingQueue<Runnable>(),
                            r -> {
                                Thread t = new Thread(r, "mobile-curated-http");
                                t.setDaemon(true);
                                return t;
                            });
            exec.allowCoreThreadTimeOut(true);
            Dispatcher dispatcher = new Dispatcher(exec);
            dispatcher.setMaxRequests(32);
            dispatcher.setMaxRequestsPerHost(8);
            sharedHttpClient =
                    new OkHttpClient.Builder()
                            .connectionPool(new ConnectionPool(16, 5, TimeUnit.MINUTES))
                            .dispatcher(dispatcher)
                            .connectTimeout(3000, TimeUnit.MILLISECONDS)
                            .readTimeout(4000, TimeUnit.MILLISECONDS)
                            .callTimeout(5500, TimeUnit.MILLISECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .retryOnConnectionFailure(true)
                            .build();
            return sharedHttpClient;
        }
    }

    private static String generateDoubanBid() {
        final String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        Random rnd = new Random();
        StringBuilder sb = new StringBuilder(11);
        for (int i = 0; i < 11; i++) {
            sb.append(chars.charAt(rnd.nextInt(chars.length())));
        }
        return sb.toString();
    }

    private static String generateBiliSessionCookie() {
        String uuid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        int tail = 10000 + new Random().nextInt(90000);
        long bNut = System.currentTimeMillis() / 1000L;
        return "buvid3=" + uuid + tail + "infoc; b_nut=" + bNut;
    }

    private static List<ModuleSpec> buildAllModules() {
        List<ModuleSpec> all = new ArrayList<>(MODULES.size() + 1);
        all.addAll(MODULES);
        all.add(ANIME_SPEC);
        return Collections.unmodifiableList(all);
    }

    /**
     * Hydrates cached curated module posters &amp; items from disk once on cold start so frame 1
     * displays last session's posters immediately before background refresh completes.
     */
    static void hydrateFromDiskIfNeeded(MainActivity a) {
        if (diskHydrated || a == null || a.privateMode) return;
        diskHydrated = true;
        synchronized (DISK_LOCK) {
            hydrateStudioPostersFromDisk(a);
            try {
                File f = new File(a.getCacheDir(), DISK_CACHE_V2);
                if (!f.isFile() || f.length() <= 2) {
                    f = new File(a.getCacheDir(), DISK_CACHE_V1);
                }
                if (!f.isFile() || f.length() <= 2 || f.length() > 1536 * 1024) return;
                if (System.currentTimeMillis() - f.lastModified() > 7L * 24 * 3600 * 1000L) return;
                String raw;
                try (FileInputStream in = new FileInputStream(f)) {
                    raw = Cms.read(in, 1536 * 1024);
                }
                JSONObject root = new JSONObject(raw);
                JSONObject mods = root.optJSONObject("modules");
                if (mods == null) return;
                for (ModuleSpec spec : ALL_MODULES) {
                    // v1/v2 flatten away producer provenance. Never restore studio rows from them.
                    if (studioCompanies(spec.id) != null || CACHE.containsKey(spec.id)) continue;
                    JSONArray arr = mods.optJSONArray(spec.id);
                    if (arr == null || arr.length() == 0) continue;
                    List<Cms.Video> items = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject vj = arr.optJSONObject(i);
                        if (vj == null) continue;
                        Cms.Video v = new Cms.Video();
                        v.id = vj.optString("id", "");
                        v.title = vj.optString("title", "");
                        v.poster = normalizePosterUrl(vj.optString("poster", ""));
                        v.remarks = vj.optString("remarks", "");
                        v.year = vj.optString("year", "");
                        v.area = vj.optString("area", "");
                        v.genre = vj.optString("genre", "");
                        v.description = vj.optString("description", "");
                        String cat = vj.optString("category", spec.defaultCategory);
                        String bd = normalizePosterUrl(vj.optString("backdrop", ""));
                        if (!v.id.isEmpty() && !bd.isEmpty()) BACKDROP_BY_ID.put(v.id, bd);
                        if (!v.id.isEmpty() && !v.genre.isEmpty()) GENRE_BY_ID.put(v.id, v.genre);
                        if (!v.id.isEmpty() && cat != null && !cat.isEmpty()) {
                            CATEGORY_BY_ID.put(v.id, cat);
                        }
                        if (!v.id.isEmpty() && !v.title.isEmpty()) {
                            try {
                                ImmersivePoster.seedKnownDoubanScore(v.title, v.year, v.remarks);
                            } catch (Throwable ignored) {
                            }
                            items.add(v);
                        }
                    }
                    if (!items.isEmpty()) {
                        // Mark fetchedAtMs = 0 so fetchAllAsync silently refreshes in background.
                        CACHE.put(spec.id, new CacheEntry(0L, items));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void saveToDisk(MainActivity a) {
        if (a == null || a.privateMode || CACHE.isEmpty()) return;
        synchronized (DISK_LOCK) {
            hydrateStudioPostersFromDisk(a);
            try {
                JSONObject root = new JSONObject();
                root.put("savedAt", System.currentTimeMillis());
                JSONObject mods = new JSONObject();
                for (ModuleSpec spec : ALL_MODULES) {
                    // TMDB caches the original details separately; revalidate them on every load.
                    if (studioCompanies(spec.id) != null) continue;
                    CacheEntry entry = CACHE.get(spec.id);
                    if (entry == null || entry.items == null || entry.items.isEmpty()) continue;
                    JSONArray arr = new JSONArray();
                    int limit = Math.min(24, entry.items.size());
                    for (int i = 0; i < limit; i++) {
                        Cms.Video v = entry.items.get(i);
                        if (v == null) continue;
                        JSONObject vj = new JSONObject();
                        vj.put("id", v.id == null ? "" : v.id);
                        vj.put("title", v.title == null ? "" : v.title);
                        vj.put("poster", v.poster == null ? "" : v.poster);
                        vj.put("remarks", v.remarks == null ? "" : v.remarks);
                        vj.put("year", v.year == null ? "" : v.year);
                        vj.put("area", v.area == null ? "" : v.area);
                        vj.put("genre", v.genre == null ? "" : v.genre);
                        vj.put("description", v.description == null ? "" : v.description);
                        String cat = v.id != null ? CATEGORY_BY_ID.get(v.id) : null;
                        if (cat != null && !cat.isEmpty()) vj.put("category", cat);
                        String bd = v.id != null ? BACKDROP_BY_ID.get(v.id) : null;
                        if (bd != null && !bd.isEmpty()) vj.put("backdrop", bd);
                        arr.put(vj);
                    }
                    mods.put(spec.id, arr);
                }
                root.put("modules", mods);
                File target = new File(a.getCacheDir(), DISK_CACHE_V2);
                File tmp = new File(a.getCacheDir(), DISK_CACHE_V2 + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                if (target.exists()) target.delete();
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static Cms.Site curatedSiteSentinel() {
        Cms.Site s = new Cms.Site();
        s.key = SENTINEL_SITE_KEY;
        s.name = "近期热榜";
        s.type = 1;
        s.api = "";
        s.searchable = false;
        return s;
    }

    static boolean isCuratedSite(Cms.Site site) {
        return site != null && SENTINEL_SITE_KEY.equals(site.key);
    }

    static ModuleSpec moduleById(String id) {
        if (id != null) {
            for (ModuleSpec spec : ALL_MODULES) {
                if (id.equals(spec.id)) return spec;
            }
        }
        return MODULES.get(0);
    }

    static String backdropFor(Cms.Video video) {
        if (video == null) return "";
        String hit = video.id != null ? BACKDROP_BY_ID.get(video.id) : null;
        if (hit != null && !hit.isEmpty()) return hit;
        return video.poster == null ? "" : video.poster;
    }

    static String genreFor(Cms.Video video) {
        if (video == null || video.id == null) return "";
        String g = GENRE_BY_ID.get(video.id);
        if (g != null && !g.isEmpty()) return g;
        return video.genre == null ? "" : video.genre;
    }

    static String categoryLabelFor(Cms.Video video) {
        if (video == null) return CAT_MOVIE;
        if (video.id != null) {
            String mapped = CATEGORY_BY_ID.get(video.id);
            if (mapped != null && !mapped.isEmpty()) return mapped;
            String lid = video.id.toLowerCase(Locale.ROOT);
            if (lid.contains("hot_anime") || lid.contains(":an:") || lid.contains("bili")) {
                return CAT_ANIME;
            }
            if (lid.contains("variety") || lid.contains(":vr:")) {
                return CAT_VARIETY;
            }
            if (lid.contains("cn_hot") || lid.contains(":cn:")) {
                return CAT_DRAMA;
            }
            if (lid.contains("weekly_trending") || lid.contains(":tr:")) {
                return CAT_MOVIE;
            }
        }
        String g = genreFor(video);
        if (g.contains("动画") || g.contains("动漫") || g.contains("番剧")) return CAT_ANIME;
        if (g.contains("真人秀") || g.contains("脱口秀") || g.contains("综艺")) return CAT_VARIETY;
        return CAT_MOVIE;
    }

    /**
     * Platform-chart eyebrow badge for Mobile top Immersive Hero cards (e.g. {@code 豆瓣近期热榜 ·
     * 电影}, {@code 豆瓣近期热榜 · 电视剧}, {@code B站近期热榜 · 动漫}, {@code 豆瓣近期热榜 · 综艺}).
     */
    static String heroEyebrowFor(Cms.Video video) {
        String cat = categoryLabelFor(video);
        if (video != null && video.id != null && video.id.contains("bili")) {
            return "B站近期热榜 · " + cat;
        }
        if (CAT_ANIME.equals(cat)) {
            return "豆瓣/B站近期热榜 · 动漫";
        }
        return "豆瓣近期热榜 · " + cat;
    }

    private static final String[] CACHE_FILES = {
        DISK_CACHE_V1, DISK_CACHE_V2, STUDIO_POSTERS_CACHE
    };

    static long cacheBytes(File cacheDir) {
        long bytes = 0;
        synchronized (DISK_LOCK) {
            for (String name : CACHE_FILES) {
                File file = new File(cacheDir, name);
                if (file.isFile()) bytes += file.length();
            }
        }
        return bytes;
    }

    static void clearCache(File cacheDir) {
        // Keep disk hydration and scheduled poster writes from restoring the cleared data.
        synchronized (DISK_LOCK) {
            CACHE.clear();
            BACKDROP_BY_ID.clear();
            GENRE_BY_ID.clear();
            CATEGORY_BY_ID.clear();
            RESOLVED_POSTERS_BY_ID.clear();
            lastStudioPostersSavedMs = 0;
            for (String name : CACHE_FILES) {
                File file = new File(cacheDir, name);
                if (file.isFile()) file.delete();
            }
            diskHydrated = true;
        }
    }

    static List<Cms.Video> peekModule(ModuleSpec spec) {
        // Callers without an account snapshot may only see the bundled studio catalog.
        return displayModule(spec, spec == null ? null : CACHE.get(spec.id), false, "");
    }

    static List<Cms.Video> peekModule(MainActivity a, ModuleSpec spec) {
        MobileWebsiteMetadata metadata = TmdbService.website(a);
        boolean allowed = TmdbService.isAllowedForArtwork(a) && metadata == TmdbService.website(a);
        return peekModule(spec, allowed, metadata.language);
    }

    static List<Cms.Video> peekModule(ModuleSpec spec, boolean allowed, String language) {
        return displayModule(spec, usableModuleCache(spec, allowed, language), allowed, language);
    }

    static List<Cms.Video> displayModule(
            ModuleSpec spec, CacheEntry hit, boolean allowed, String language) {
        if (spec == null) return Collections.emptyList();
        if (isStudioModule(spec.id) && (!allowed || hit == null || !hit.inLanguage(language)))
            return spec.seedItems;
        if (hit != null && !hit.items.isEmpty()) return hit.items;
        return spec.seedItems;
    }

    private static CacheEntry usableModuleCache(ModuleSpec spec, boolean allowed, String language) {
        if (spec == null) return null;
        CacheEntry hit = CACHE.get(spec.id);
        if (hit != null && isStudioModule(spec.id) && (!allowed || !hit.inLanguage(language))) {
            CACHE.remove(spec.id, hit);
            return null;
        }
        return hit;
    }

    static List<Cms.Video> peekById(String id) {
        return peekModule(moduleById(id));
    }

    static List<Cms.Video> peekById(MainActivity a, String id) {
        return peekModule(a, moduleById(id));
    }

    static boolean moduleUpdated(CacheEntry before, CacheEntry after) {
        // Replacement and eviction both change the visible policy, even within the same ms.
        return before != after;
    }

    static String moduleFingerprint(List<Cms.Video> items) {
        StringBuilder out = new StringBuilder();
        out.append(items == null ? 0 : items.size()).append('|');
        if (items != null)
            for (Cms.Video item : items) {
                if (item == null) {
                    out.append("null|");
                    continue;
                }
                for (String field :
                        new String[] {
                            item.id,
                            item.title,
                            item.poster,
                            item.remarks,
                            item.year,
                            item.area,
                            item.genre,
                            item.description,
                            item.actor,
                            item.director,
                            item.action,
                            item.tag,
                            item.doubanScore,
                            item.doubanId,
                            item.tmdbSeriesId,
                            item.tmdbMovieId
                        }) {
                    String value = field == null ? "" : field;
                    out.append(value.length()).append(':').append(value);
                }
                out.append('|');
            }
        return out.toString();
    }

    static boolean hasLivePostersForHero() {
        String[] heroIds = {ID_WEEKLY_TRENDING, ID_CN_HOT, ID_HOT_ANIME, ID_CN_VARIETY};
        for (String id : heroIds) {
            List<Cms.Video> list = peekById(id);
            for (Cms.Video v : list) {
                if (v != null && v.poster != null && !v.poster.trim().isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Builds the top Immersive Hero billboard list across ALL 4 global categories (电影 / 电视剧 /
     * 动漫 / 综艺), unrestricted by country or region, strictly independent of the user's active CMS
     * source listing.
     */
    static List<Cms.Video> buildMultiCategoryHeroItems() {
        return buildMultiCategoryHeroItems(
                peekById(ID_WEEKLY_TRENDING),
                peekById(ID_CN_HOT),
                peekById(ID_HOT_ANIME),
                peekById(ID_CN_VARIETY),
                8);
    }

    static List<Cms.Video> buildMultiCategoryHeroItems(
            List<Cms.Video> movies,
            List<Cms.Video> dramas,
            List<Cms.Video> anime,
            List<Cms.Video> variety,
            int maxItems) {
        int cap = Math.max(4, Math.min(12, maxItems));
        List<List<Cms.Video>> pools = new ArrayList<>(4);
        pools.add(movies == null ? Collections.<Cms.Video>emptyList() : movies);
        pools.add(dramas == null ? Collections.<Cms.Video>emptyList() : dramas);
        pools.add(anime == null ? Collections.<Cms.Video>emptyList() : anime);
        pools.add(variety == null ? Collections.<Cms.Video>emptyList() : variety);

        // Pass 1: Prefer items with live HD posters, round-robin across all 4 categories
        List<Cms.Video> out = new ArrayList<>(cap);
        Set<String> seen = new LinkedHashSet<>();
        int maxPoolLen = 0;
        for (List<Cms.Video> p : pools) {
            if (p.size() > maxPoolLen) maxPoolLen = p.size();
        }
        for (int round = 0; round < maxPoolLen && out.size() < cap; round++) {
            for (List<Cms.Video> p : pools) {
                if (out.size() >= cap) break;
                if (round >= p.size()) continue;
                Cms.Video v = p.get(round);
                if (v == null || v.title == null || v.title.trim().isEmpty()) continue;
                if (v.poster == null || v.poster.trim().isEmpty()) continue;
                String key = normalizeMatchKey(v.title);
                if (!key.isEmpty() && seen.add(key)) {
                    out.add(v);
                }
            }
        }
        // Pass 2: Offline cold-start seed fallback (still balanced across all 4 categories)
        if (out.isEmpty()) {
            for (int round = 0; round < maxPoolLen && out.size() < cap; round++) {
                for (List<Cms.Video> p : pools) {
                    if (out.size() >= cap) break;
                    if (round >= p.size()) continue;
                    Cms.Video v = p.get(round);
                    if (v == null || v.title == null || v.title.trim().isEmpty()) continue;
                    String key = normalizeMatchKey(v.title);
                    if (!key.isEmpty() && seen.add(key)) {
                        out.add(v);
                    }
                }
            }
        }
        return out;
    }

    /**
     * Builds a dynamic multi-category trending mix for the widescreen spotlight shelf so below-hero
     * recommendations rotate automatically across recent trending movies, dramas, anime &amp;
     * variety.
     */
    static List<Cms.Video> buildDynamicSpotlightItems() {
        return interleaveVideoLists(
                Arrays.asList(
                        peekById(ID_WEEKLY_TRENDING),
                        peekById(ID_CN_HOT),
                        peekById(ID_HOT_ANIME),
                        peekById(ID_CN_VARIETY)),
                16);
    }

    /**
     * Builds a dynamic ranked stream combining recent global dramas and movies for the ranked
     * portrait shelf.
     */
    static List<Cms.Video> buildDynamicRankedItems() {
        return interleaveVideoLists(
                Arrays.asList(
                        peekById(ID_CN_HOT), peekById(ID_WEEKLY_TRENDING), peekById(ID_HOT_ANIME)),
                16);
    }

    static List<Cms.Video> interleaveVideoLists(List<List<Cms.Video>> lists, int maxItems) {
        if (lists == null || lists.isEmpty() || maxItems <= 0) return Collections.emptyList();
        List<Cms.Video> out = new ArrayList<>(Math.min(24, maxItems));
        Set<String> seen = new LinkedHashSet<>();
        int maxLen = 0;
        for (List<Cms.Video> l : lists) {
            if (l != null && l.size() > maxLen) maxLen = l.size();
        }
        for (int i = 0; i < maxLen && out.size() < maxItems; i++) {
            for (List<Cms.Video> l : lists) {
                if (out.size() >= maxItems) break;
                if (l == null || i >= l.size()) continue;
                Cms.Video v = l.get(i);
                if (v == null || v.title == null || v.title.trim().isEmpty()) continue;
                String key = normalizeMatchKey(v.title);
                if (!key.isEmpty() && seen.add(key)) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    private static String fetchTextPooled(Endpoint ep) {
        if (ep == null || ep.url == null || ep.url.isEmpty()) return null;
        if (Thread.currentThread().isInterrupted()) return null;
        Call call = null;
        try {
            Request.Builder rb =
                    new Request.Builder()
                            .url(ep.url)
                            .header("Accept", "application/json, text/plain, */*")
                            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            if (ep.referer != null && !ep.referer.isEmpty()) {
                rb.header("Referer", ep.referer);
            }
            if (ep.sourceType == SRC_BILIBILI_PGC || ep.url.contains("bilibili.com")) {
                rb.header("User-Agent", DESKTOP_UA);
                rb.header("Cookie", SESSION_BILI_COOKIE);
            } else {
                rb.header("User-Agent", MOBILE_UA);
                if (ep.url.contains("douban.com")) {
                    rb.header("Cookie", "bid=" + SESSION_DOUBAN_BID);
                }
            }
            call = httpClient().newCall(rb.build());
            try (Response resp = call.execute()) {
                if (!resp.isSuccessful()) return null;
                ResponseBody body = resp.body();
                if (body == null) return null;
                try (InputStream in = body.byteStream();
                        ByteArrayOutputStream out = new ByteArrayOutputStream(16384)) {
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) != -1) {
                        if (Thread.currentThread().isInterrupted()) return null;
                        total += n;
                        if (total > 2 * 1024 * 1024) break;
                        out.write(buf, 0, n);
                    }
                    return new String(out.toByteArray(), StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {
            if (call != null) {
                try {
                    call.cancel();
                } catch (Throwable ignored2) {
                }
            }
            return null;
        }
    }

    static boolean isStudioModule(String id) {
        return studioCompanies(id) != null;
    }

    static String peekResolvedPoster(String videoId) {
        if (videoId == null || videoId.isEmpty()) return "";
        String url = RESOLVED_POSTERS_BY_ID.get(videoId);
        return url == null ? "" : url;
    }

    static void onPosterResolved(MainActivity a, String videoId, String posterUrl) {
        if (videoId == null || videoId.isEmpty() || posterUrl == null || !Cms.isHttp(posterUrl)) {
            return;
        }
        String prev = RESOLVED_POSTERS_BY_ID.put(videoId, posterUrl);
        for (ModuleSpec spec : ALL_MODULES) {
            for (Cms.Video v : spec.seedItems) {
                if (v != null && videoId.equals(v.id)) {
                    v.poster = posterUrl;
                }
            }
            CacheEntry hit = CACHE.get(spec.id);
            if (hit != null && hit.items != null) {
                for (Cms.Video v : hit.items) {
                    if (v != null && videoId.equals(v.id)) {
                        v.poster = posterUrl;
                    }
                }
            }
        }
        if (a != null && !a.privateMode && !posterUrl.equals(prev)) {
            long now = System.currentTimeMillis();
            if (now - lastStudioPostersSavedMs >= 1200L) {
                lastStudioPostersSavedMs = now;
                FETCH_POOL.execute(() -> saveStudioPostersToDisk(a));
            }
        }
    }

    private static void hydrateStudioPostersFromDisk(MainActivity a) {
        if (a == null || a.privateMode) return;
        try {
            File f = new File(a.getCacheDir(), STUDIO_POSTERS_CACHE);
            if (!f.isFile() || f.length() <= 2 || f.length() > 512 * 1024) return;
            String raw;
            try (FileInputStream in = new FileInputStream(f)) {
                raw = Cms.read(in, 512 * 1024);
            }
            JSONObject obj = new JSONObject(raw);
            java.util.Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String u = normalizePosterUrl(obj.optString(k, ""));
                if (k != null && !k.isEmpty() && Cms.isHttp(u)) {
                    RESOLVED_POSTERS_BY_ID.put(k, u);
                }
            }
            for (ModuleSpec spec : ALL_MODULES) {
                for (Cms.Video v : spec.seedItems) {
                    if (v != null && (v.poster == null || v.poster.isEmpty())) {
                        String saved = RESOLVED_POSTERS_BY_ID.get(v.id);
                        if (saved != null && Cms.isHttp(saved)) v.poster = saved;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void saveStudioPostersToDisk(MainActivity a) {
        if (a == null || a.privateMode || RESOLVED_POSTERS_BY_ID.isEmpty()) return;
        synchronized (DISK_LOCK) {
            try {
                JSONObject obj = new JSONObject();
                int count = 0;
                for (Map.Entry<String, String> e : RESOLVED_POSTERS_BY_ID.entrySet()) {
                    if (e.getKey() != null && Cms.isHttp(e.getValue())) {
                        obj.put(e.getKey(), e.getValue());
                        if (++count >= 400) break;
                    }
                }
                File target = new File(a.getCacheDir(), STUDIO_POSTERS_CACHE);
                File tmp = new File(a.getCacheDir(), STUDIO_POSTERS_CACHE + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                if (target.exists()) target.delete();
                if (!tmp.renameTo(target)) tmp.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    static void fetchModuleByIdAsync(
            final MainActivity a, final String moduleId, final Runnable onUpdated) {
        if (a == null || moduleId == null || moduleId.trim().isEmpty()) return;
        final ModuleSpec spec = moduleById(moduleId);
        if (spec == null) return;
        final int ticket = a.generation;
        FETCH_POOL.execute(
                () -> {
                    if (a.isFinishing()) return;
                    List<Cms.Video> items = fetchModuleSync(a, ticket, spec, false);
                    if (items != null && !items.isEmpty() && onUpdated != null) {
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing()) {
                                        onUpdated.run();
                                    }
                                });
                    }
                });
    }

    // Company IDs are a conservative subset of iOS CuratedDiscoveryService's
    // tmdbCompanyFilterForFranchiseModule. Never infer studio from a title, distributor or tag.
    static String studioCompanies(String id) {
        if (ID_MARVEL.equals(id)) return "420";
        if (ID_DISNEY.equals(id))
            return "3"; // Pixar; Disney Animation remains in the editorial catalog.
        if (ID_DC.equals(id)) return "9993|128064|429";
        return null;
    }

    static boolean verifiedStudioFilm(String id, int expectedId, JSONObject detail) {
        String companies = studioCompanies(id);
        if (companies == null
                || expectedId <= 0
                || detail == null
                || !Integer.toString(expectedId).equals(detail.optString("id"))
                || detail.optBoolean("adult", false)
                || !"movie".equals(detail.optString("media_type", "movie"))
                || detail.isNull("title")
                || detail.optString("title").trim().isEmpty()) return false;
        JSONArray producers = detail.optJSONArray("production_companies");
        if (producers == null) return false;
        List<String> allowed = Arrays.asList(companies.split("[|]"));
        for (int i = 0; i < producers.length(); i++) {
            JSONObject company = producers.optJSONObject(i);
            if (company != null && allowed.contains(company.optString("id"))) return true;
        }
        return false;
    }

    static String studioPath(String resource, String language) {
        String selected = "zh-TW".equals(language) || "en-US".equals(language) ? language : "zh-CN";
        return resource + "?language=" + selected;
    }

    private static List<Cms.Video> studioShelf(
            MainActivity a, int ticket, ModuleSpec spec, CacheEntry hit) {
        List<Cms.Video> previous = hit != null ? hit.items : spec.seedItems;
        if (!TmdbService.isAllowedForArtwork(a)) return previous;
        final MobileWebsiteMetadata metadata = TmdbService.website(a);
        List<Cms.Video> found = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        try {
            // with_companies is only a shortlist, not the final gate (a mirror could ignore it).
            JSONObject list =
                    TmdbService.studioJson(
                            a,
                            studioPath("/discover/movie", metadata.language)
                                    + "&include_adult=false&sort_by=popularity.desc&with_companies="
                                    + studioCompanies(spec.id).replace("|", "%7C"));
            JSONArray results = list == null ? null : list.optJSONArray("results");
            if (results == null) return previous;
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(6000);
            for (int i = 0; i < Math.min(results.length(), 16); i++) {
                if (Thread.currentThread().isInterrupted()
                        || a.isFinishing()
                        || ticket != a.generation
                        || metadata != TmdbService.website(a)
                        || System.nanoTime() >= until) break;
                JSONObject candidate = results.optJSONObject(i);
                if (candidate == null
                        || candidate.optBoolean("adult", false)
                        || !"movie".equals(candidate.optString("media_type", "movie"))) continue;
                int filmId = candidate.optInt("id", 0);
                if (filmId <= 0) continue;
                JSONObject detail =
                        TmdbService.studioJson(
                                a, studioPath("/movie/" + filmId, metadata.language));
                if (!verifiedStudioFilm(spec.id, filmId, detail)) continue;
                String date = detail.optString("release_date", "");
                if (!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) continue;
                String title = detail.optString("title").trim();
                if (!seen.add(title + "|" + date.substring(0, 4))) continue;
                String areaLocalized = "";
                JSONArray originCountries = detail.optJSONArray("origin_country");
                List<String> countryCodes = new ArrayList<>();
                if (originCountries != null) {
                    for (int ci = 0; ci < originCountries.length(); ci++) {
                        String code = originCountries.optString(ci, "").trim();
                        if (!code.isEmpty()) countryCodes.add(code);
                    }
                }
                if (countryCodes.isEmpty()) {
                    JSONArray prodCountries = detail.optJSONArray("production_countries");
                    if (prodCountries != null) {
                        for (int ci = 0; ci < prodCountries.length(); ci++) {
                            JSONObject pc = prodCountries.optJSONObject(ci);
                            if (pc == null) continue;
                            String iso = pc.optString("iso_3166_1", "").trim();
                            if (!iso.isEmpty()) countryCodes.add(iso);
                        }
                    }
                }
                if (!countryCodes.isEmpty()) {
                    areaLocalized = TmdbService.localizeOriginCountries(countryCodes, 2);
                }
                StringBuilder genreSb = new StringBuilder();
                JSONArray genresArr = detail.optJSONArray("genres");
                if (genresArr != null) {
                    for (int gi = 0; gi < genresArr.length() && gi < 3; gi++) {
                        JSONObject go = genresArr.optJSONObject(gi);
                        if (go == null) continue;
                        String gn = go.optString("name", "").trim();
                        if (!gn.isEmpty()) {
                            if (genreSb.length() > 0) genreSb.append(" / ");
                            genreSb.append(gn);
                        }
                    }
                }
                Cms.Video v =
                        seed(
                                "curated:" + spec.id + ":tmdb:movie:" + filmId,
                                title,
                                date.substring(0, 4),
                                areaLocalized,
                                spec.badgeText,
                                "",
                                CAT_MOVIE);
                v.tmdbMovieId = Integer.toString(filmId);
                v.genre = genreSb.toString();
                if (!v.genre.isEmpty()) GENRE_BY_ID.put(v.id, v.genre);
                v.poster = TmdbService.imageUrl(a, detail.optString("poster_path", ""), "w500");
                v.description = detail.optString("overview", "");
                found.add(v);
            }
        } catch (Exception ignored) {
            return previous;
        }
        if (found.isEmpty()
                || a.privateMode
                || Thread.currentThread().isInterrupted()
                || ticket != a.generation
                || metadata != TmdbService.website(a)) return previous;
        // Only the bundled, hand-picked studio catalog is trusted offline. Never pad from charts.
        for (Cms.Video seed : spec.seedItems) {
            if (seen.add(seed.title + "|" + seed.year)) {
                if ((seed.poster == null || seed.poster.isEmpty()) && seed.id != null) {
                    String cachedPoster = RESOLVED_POSTERS_BY_ID.get(seed.id);
                    if (cachedPoster != null && Cms.isHttp(cachedPoster))
                        seed.poster = cachedPoster;
                }
                found.add(seed);
            }
        }
        List<Cms.Video> safe = Collections.unmodifiableList(found);
        CACHE.put(spec.id, new CacheEntry(System.currentTimeMillis(), safe, metadata.language));
        return safe;
    }

    static List<Cms.Video> fetchModuleSync(
            MainActivity a, int ticket, ModuleSpec spec, boolean forceRefresh) {
        if (spec == null) return Collections.emptyList();
        MobileWebsiteMetadata metadata = TmdbService.website(a);
        boolean allowed = TmdbService.isAllowedForArtwork(a) && metadata == TmdbService.website(a);
        CacheEntry hit = usableModuleCache(spec, allowed, metadata.language);
        boolean studio = studioCompanies(spec.id) != null;
        if (studio) {
            if (!allowed) return spec.seedItems;
        }
        if (!forceRefresh
                && hit != null
                && !hit.items.isEmpty()
                && (System.currentTimeMillis() - hit.fetchedAtMs) < CACHE_TTL_MS) {
            return hit.items;
        }
        if (studio) return studioShelf(a, ticket, spec, hit);
        if (spec.endpoints.isEmpty()) {
            return spec.seedItems;
        }
        List<Future<List<Cms.Video>>> futs = new ArrayList<>(spec.endpoints.size());
        for (final Endpoint ep : spec.endpoints) {
            futs.add(
                    FETCH_POOL.submit(
                            () -> {
                                String body = fetchTextPooled(ep);
                                if (body == null || body.isEmpty()) {
                                    return Collections.<Cms.Video>emptyList();
                                }
                                List<Cms.Video> parsed =
                                        ep.sourceType == SRC_BILIBILI_PGC
                                                ? parseBilibiliPgcRankJson(body, spec.id)
                                                : parseDoubanDiscoveryJson(body, spec.id);
                                if (!parsed.isEmpty()
                                        && ep.categoryTag != null
                                        && !ep.categoryTag.isEmpty()) {
                                    for (Cms.Video v : parsed) {
                                        if (v != null && v.id != null && !v.id.isEmpty()) {
                                            CATEGORY_BY_ID.put(v.id, ep.categoryTag);
                                        }
                                    }
                                }
                                return parsed;
                            }));
        }
        List<List<Cms.Video>> batches = new ArrayList<>(futs.size());
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5200L);
        for (Future<List<Cms.Video>> f : futs) {
            try {
                long remNs = Math.max(80_000_000L, deadlineNs - System.nanoTime());
                List<Cms.Video> batch = f.get(remNs, TimeUnit.NANOSECONDS);
                if (batch != null && !batch.isEmpty()) {
                    batches.add(batch);
                }
            } catch (Throwable ignored) {
                f.cancel(true);
            }
        }
        List<Cms.Video> merged = interleaveVideoLists(batches, 20);
        if (!merged.isEmpty()) {
            CACHE.put(spec.id, new CacheEntry(System.currentTimeMillis(), merged));
            return merged;
        }
        return hit != null && !hit.items.isEmpty() ? hit.items : spec.seedItems;
    }

    /**
     * Fetches all global trending &amp; curated topic modules on dedicated daemon pools (never
     * cancelled by unrelated tab/source switches) and notifies UI cleanly as fresh charts arrive.
     */
    static void fetchAllAsync(
            final MainActivity a, final int ticket, final Runnable onModuleUpdated) {
        if (a == null) return;
        COORDINATOR_POOL.execute(
                () -> {
                    if (a.isFinishing() || ticket != a.generation) return;
                    // Fetch the 4 Hero-driving category modules first in parallel so Hero updates
                    // fastest!
                    final List<ModuleSpec> priorityHero =
                            Arrays.asList(
                                    moduleById(ID_WEEKLY_TRENDING),
                                    moduleById(ID_CN_HOT),
                                    ANIME_SPEC,
                                    moduleById(ID_CN_VARIETY));
                    final List<ModuleSpec> secondaryTopics = new ArrayList<>();
                    for (ModuleSpec spec : ALL_MODULES) {
                        if (!priorityHero.contains(spec)) {
                            secondaryTopics.add(spec);
                        }
                    }
                    runModuleBatch(a, ticket, priorityHero, onModuleUpdated);
                    if (a.isFinishing()) return;
                    runModuleBatch(a, ticket, secondaryTopics, onModuleUpdated);
                });
    }

    private static void runModuleBatch(
            final MainActivity a,
            final int ticket,
            List<ModuleSpec> specs,
            final Runnable onModuleUpdated) {
        List<Future<?>> futs = new ArrayList<>(specs.size());
        for (final ModuleSpec spec : specs) {
            futs.add(
                    FETCH_POOL.submit(
                            () -> {
                                if (a.isFinishing()) return;
                                CacheEntry before = CACHE.get(spec.id);
                                fetchModuleSync(a, ticket, spec, false);
                                // The website policy may change while the request is in flight.
                                peekModule(a, spec);
                                CacheEntry after = CACHE.get(spec.id);
                                if (moduleUpdated(before, after)) {
                                    saveToDisk(a);
                                    a.ui.post(
                                            () -> {
                                                if (!a.isFinishing()
                                                        && ticket == a.generation
                                                        && onModuleUpdated != null) {
                                                    onModuleUpdated.run();
                                                }
                                            });
                                }
                            }));
        }
        for (Future<?> f : futs) {
            try {
                f.get(6000L, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
                f.cancel(true);
            }
        }
    }

    static String normalizePosterUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String url = raw.trim();
        if (url.startsWith("//")) url = "https:" + url;
        else if (url.startsWith("http://")) url = "https://" + url.substring(7);
        if (url.contains("img9.doubanio.com")) {
            url = url.replace("img9.doubanio.com", "img3.doubanio.com");
        }
        if (url.contains("/s_ratio_poster/")) {
            url = url.replace("/s_ratio_poster/", "/m_ratio_poster/");
        }
        return url;
    }

    /**
     * Pure-JVM parser for Douban Rexxar {@code subject_collection_items} and {@code
     * new_search_subjects} JSON payloads into {@link Cms.Video} metadata items.
     */
    static List<Cms.Video> parseDoubanDiscoveryJson(String jsonText, String moduleId) {
        if (studioCompanies(moduleId) != null) return Collections.emptyList();
        if (jsonText == null || jsonText.trim().isEmpty()) return Collections.emptyList();
        try {
            JSONObject root = new JSONObject(jsonText);
            JSONArray rawList = root.optJSONArray("subject_collection_items");
            if (rawList == null) rawList = root.optJSONArray("data");
            if (rawList == null || rawList.length() == 0) return Collections.emptyList();

            List<Cms.Video> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < rawList.length(); i++) {
                JSONObject raw = rawList.optJSONObject(i);
                if (raw == null) continue;
                String title = raw.optString("title", "").trim();
                if (title.isEmpty() || !seen.add(title)) continue;

                String id = raw.optString("id", "").trim();
                String poster = "";
                JSONObject pic = raw.optJSONObject("pic");
                if (pic != null) {
                    poster = pic.optString("large", "").trim();
                    if (poster.isEmpty()) poster = pic.optString("normal", "").trim();
                }
                if (poster.isEmpty()) {
                    JSONObject coverObj = raw.optJSONObject("cover");
                    if (coverObj != null) {
                        poster = coverObj.optString("url", "").trim();
                    } else {
                        poster = raw.optString("cover", "").trim();
                    }
                }
                poster = normalizePosterUrl(poster);

                String backdrop = "";
                JSONArray photos = raw.optJSONArray("photos");
                if (photos != null) {
                    for (int pi = 0; pi < photos.length(); pi++) {
                        Object entry = photos.opt(pi);
                        String u = "";
                        if (entry instanceof String) {
                            u = ((String) entry).trim();
                        } else if (entry instanceof JSONObject) {
                            u = ((JSONObject) entry).optString("url", "").trim();
                        }
                        if (!u.isEmpty()) {
                            backdrop = normalizePosterUrl(u);
                            break;
                        }
                    }
                }

                double score = 0.0;
                JSONObject rating = raw.optJSONObject("rating");
                if (rating != null) {
                    double v = rating.optDouble("value", 0.0);
                    if (!Double.isNaN(v) && v > 0.0) score = v;
                } else {
                    String rateStr = raw.optString("rate", "").trim();
                    if (!rateStr.isEmpty()) {
                        try {
                            double v = Double.parseDouble(rateStr);
                            if (v > 0.0) score = v;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }

                String year = raw.optString("year", "").trim();
                String cardSub = raw.optString("card_subtitle", "").trim();
                String parsedArea = "";
                String parsedGenre = "";
                if (!cardSub.isEmpty()) {
                    String[] parts = cardSub.split("/");
                    List<String> cleanParts = new ArrayList<>();
                    for (String p : parts) {
                        String t = p.trim();
                        if (!t.isEmpty()) cleanParts.add(t);
                    }
                    if (year.isEmpty()
                            && !cleanParts.isEmpty()
                            && cleanParts.get(0).matches("^(19|20)\\d{2}$")) {
                        year = cleanParts.get(0);
                    }
                    if (cleanParts.size() >= 2) parsedArea = cleanParts.get(1);
                    if (cleanParts.size() >= 3) {
                        String[] gTokens = cleanParts.get(2).split("\\s+");
                        StringBuilder gb = new StringBuilder();
                        int gCount = 0;
                        for (String gt : gTokens) {
                            if (gt.isEmpty()) continue;
                            if (gCount > 0) gb.append(" / ");
                            gb.append(gt);
                            gCount++;
                            if (gCount >= 2) break;
                        }
                        parsedGenre = gb.toString();
                    }
                }

                StringBuilder actorSb = new StringBuilder();
                JSONArray actorsRaw = raw.optJSONArray("actors");
                if (actorsRaw == null) actorsRaw = raw.optJSONArray("casts");
                if (actorsRaw != null) {
                    for (int ai = 0; ai < actorsRaw.length() && ai < 5; ai++) {
                        String act = actorsRaw.optString(ai, "").trim();
                        if (act.isEmpty()) continue;
                        if (actorSb.length() > 0) actorSb.append(", ");
                        actorSb.append(act);
                    }
                }

                String remarks;
                if (score > 0.0) {
                    remarks = String.format(Locale.US, "豆瓣 %.1f", score);
                } else if (!parsedGenre.isEmpty()) {
                    remarks = parsedGenre;
                } else {
                    remarks = year;
                }

                String videoId =
                        !id.isEmpty()
                                ? ("curated:" + moduleId + ":" + id)
                                : ("curated:" + moduleId + ":" + out.size());
                if (!backdrop.isEmpty()) {
                    BACKDROP_BY_ID.put(videoId, backdrop);
                }
                if (!parsedGenre.isEmpty()) {
                    GENRE_BY_ID.put(videoId, parsedGenre);
                }

                Cms.Video v = new Cms.Video();
                v.id = videoId;
                v.title = title;
                v.poster = poster;
                v.remarks = remarks;
                v.year = year;
                v.area = parsedArea;
                v.genre = parsedGenre;
                v.actor = actorSb.toString();
                v.description = cardSub;
                try {
                    ImmersivePoster.seedKnownDoubanScore(v.title, v.year, v.remarks);
                } catch (Throwable ignored) {
                }
                out.add(v);
                if (out.size() >= 16) break;
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    /** Pure-JVM parser for Bilibili PGC public ranking API (番剧 / 国创近期热榜). */
    static List<Cms.Video> parseBilibiliPgcRankJson(String jsonText, String moduleId) {
        if (studioCompanies(moduleId) != null) return Collections.emptyList();
        if (jsonText == null || jsonText.trim().isEmpty()) return Collections.emptyList();
        try {
            JSONObject root = new JSONObject(jsonText);
            JSONObject data = root.optJSONObject("data");
            if (data == null) data = root.optJSONObject("result");
            if (data == null) return Collections.emptyList();
            JSONArray rawList = data.optJSONArray("list");
            if (rawList == null || rawList.length() == 0) return Collections.emptyList();

            List<Cms.Video> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < rawList.length(); i++) {
                JSONObject raw = rawList.optJSONObject(i);
                if (raw == null) continue;
                String title = raw.optString("title", "").trim();
                if (title.isEmpty() || MOTION_COMIC.matcher(title).find() || !seen.add(title)) {
                    continue;
                }
                String sid = raw.optString("season_id", "").trim();
                String poster = normalizePosterUrl(raw.optString("cover", ""));
                String backdrop = normalizePosterUrl(raw.optString("horizontal_cover", ""));
                if (backdrop.isEmpty()) {
                    backdrop = normalizePosterUrl(raw.optString("ss_horizontal_cover", ""));
                }
                double score = 0.0;
                JSONObject rating = raw.optJSONObject("rating");
                if (rating != null) {
                    double v = rating.optDouble("score", 0.0);
                    if (!Double.isNaN(v) && v > 0.0) score = v;
                }
                String epShow = "";
                JSONObject newEp = raw.optJSONObject("new_ep");
                if (newEp != null) {
                    epShow = newEp.optString("index_show", "").trim();
                }
                String remarks;
                if (score > 0.0) {
                    remarks = String.format(Locale.US, "B站 %.1f", score);
                } else if (!epShow.isEmpty()) {
                    remarks = epShow;
                } else {
                    remarks = "B站热番";
                }
                String videoId =
                        !sid.isEmpty()
                                ? ("curated:" + moduleId + ":bili_" + sid)
                                : ("curated:" + moduleId + ":bili_" + out.size());
                if (!backdrop.isEmpty()) {
                    BACKDROP_BY_ID.put(videoId, backdrop);
                }
                GENRE_BY_ID.put(videoId, "动漫");
                CATEGORY_BY_ID.put(videoId, CAT_ANIME);

                Cms.Video v = new Cms.Video();
                v.id = videoId;
                v.title = title;
                v.poster = poster;
                v.remarks = remarks;
                v.genre = "动漫";
                v.description = epShow;
                out.add(v);
                if (out.size() >= 14) break;
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    /** Pure-JVM fuzzy key normalizer matching iOS {@code CuratedDiscoveryService.normalizeMatchKey}. */
    static String normalizeMatchKey(String title) {
        if (title == null) return "";
        String s = title.trim().toLowerCase(Locale.ROOT);
        s =
                s.replace("第一季", "1")
                        .replace("第二季", "2")
                        .replace("第三季", "3")
                        .replace("第四季", "4")
                        .replace("第五季", "5")
                        .replace("第一部", "1")
                        .replace("第二部", "2")
                        .replace("第三部", "3");
        s = TAG_NOISE.matcher(s).replaceAll("");
        s = PUNCT_NOISE.matcher(s).replaceAll("");
        return s;
    }

    /**
     * Pure-JVM title relevance scorer (0..100) so resolving a curated item against the user's added
     * subscription sources picks the exact movie or series first.
     */
    static int titleMatchScore(String targetTitle, String candidateTitle) {
        if (targetTitle == null || candidateTitle == null) return 0;
        boolean targetMc = MOTION_COMIC.matcher(targetTitle).find();
        boolean candMc = MOTION_COMIC.matcher(candidateTitle).find();
        if (targetMc != candMc) return 0;
        String a = normalizeMatchKey(targetTitle);
        String b = normalizeMatchKey(candidateTitle);
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 100;
        if (b.startsWith(a) || a.startsWith(b)) return 80;
        if (b.contains(a) || a.contains(b)) return 60;
        // Handle franchise subtitle variations like "蜘蛛侠：英雄无归" vs "蜘蛛侠3：英雄无归"
        // or "蝙蝠侠：黑暗骑士" vs "蝙蝠侠前传2：黑暗骑士".
        int colon = targetTitle.indexOf('：');
        if (colon < 0) colon = targetTitle.indexOf(':');
        if (colon > 0 && colon < targetTitle.length() - 1) {
            String pref = normalizeMatchKey(targetTitle.substring(0, colon));
            String suff = normalizeMatchKey(targetTitle.substring(colon + 1));
            if (pref.length() >= 2 && suff.length() >= 3 && b.contains(pref) && b.contains(suff)) {
                return 85;
            }
        }
        return 0;
    }

    private static Cms.Video seed(
            String id,
            String title,
            String year,
            String area,
            String remarks,
            String actor,
            String category) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = title;
        v.year = year;
        v.area = area;
        v.remarks = remarks;
        v.actor = actor;
        if (category != null && !category.isEmpty()) {
            CATEGORY_BY_ID.put(id, category);
        }
        return v;
    }

    private static Endpoint douban(String collection, String referer, String categoryTag) {
        return new Endpoint(
                "https://m.douban.com/rexxar/api/v2/subject_collection/"
                        + collection
                        + "/items?start=0&count=16",
                referer,
                SRC_DOUBAN,
                categoryTag);
    }

    private static Endpoint bilibiliRank(int seasonType) {
        return new Endpoint(
                "https://api.bilibili.com/pgc/web/rank/list?day=3&season_type=" + seasonType,
                "https://www.bilibili.com/anime/",
                SRC_BILIBILI_PGC,
                CAT_ANIME);
    }

    private static ModuleSpec buildAnimeModule() {
        return new ModuleSpec(
                ID_HOT_ANIME,
                "近期热门动漫",
                "豆瓣与B站近期高人气番剧国创",
                "动漫",
                MobileIcons.IC_SPARKLE,
                0xFF32ADE6,
                CAT_ANIME,
                Arrays.asList(
                        douban("tv_animation", "https://m.douban.com/tv/animation", CAT_ANIME),
                        bilibiliRank(1),
                        bilibiliRank(4)),
                Arrays.asList(
                        seed("curated:an:1", "葬送的芙莉莲", "2023", "日本", "豆瓣 9.5", "种崎敦美", CAT_ANIME),
                        seed("curated:an:2", "迷宫饭", "2024", "日本", "豆瓣 9.1", "熊谷健太郎", CAT_ANIME),
                        seed("curated:an:3", "胆大党", "2024", "日本", "豆瓣 8.7", "若山诗音", CAT_ANIME),
                        seed("curated:an:4", "凡人修仙传", "2020", "中国大陆", "豆瓣 9.5", "钱文青", CAT_ANIME),
                        seed("curated:an:5", "鬼灭之刃", "2019", "日本", "豆瓣 9.1", "花江夏树", CAT_ANIME),
                        seed("curated:an:6", "咒术回战", "2020", "日本", "豆瓣 8.7", "榎木淳弥", CAT_ANIME)));
    }

    private static List<ModuleSpec> buildModules() {
        return Collections.unmodifiableList(
                Arrays.asList(
                        new ModuleSpec(
                                ID_CN_HOT,
                                "近期热门剧集",
                                "全球热播剧集 · 华语欧美日韩同步更新",
                                "热剧",
                                MobileIcons.IC_SPARKLE,
                                0xFFFF5E3A,
                                CAT_DRAMA,
                                Arrays.asList(
                                        douban("tv_hot", "https://m.douban.com/tv/", CAT_DRAMA),
                                        douban(
                                                "tv_global_best_weekly",
                                                "https://m.douban.com/tv/",
                                                CAT_DRAMA),
                                        douban(
                                                "tv_american",
                                                "https://m.douban.com/tv/",
                                                CAT_DRAMA),
                                        douban("tv_korean", "https://m.douban.com/tv/", CAT_DRAMA),
                                        douban(
                                                "tv_japanese",
                                                "https://m.douban.com/tv/",
                                                CAT_DRAMA)),
                                Arrays.asList(
                                        seed(
                                                "curated:cn:1",
                                                "漫长的季节",
                                                "2023",
                                                "中国大陆",
                                                "豆瓣 9.4",
                                                "范伟, 秦昊",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:cn:2",
                                                "幕府将军",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.1",
                                                "真田广之",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:cn:3",
                                                "山花烂漫时",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 9.6",
                                                "宋佳",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:cn:4",
                                                "我的阿勒泰",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 8.9",
                                                "马伊琍, 于适",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:cn:5",
                                                "苦尽柑来遇见你",
                                                "2025",
                                                "韩国",
                                                "豆瓣 9.4",
                                                "IU, 朴宝剑",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:cn:6",
                                                "庆余年 第二季",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 7.3",
                                                "张若昀",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:cn:7",
                                                "企鹅人",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.7",
                                                "科林·法瑞尔",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:cn:8",
                                                "繁花",
                                                "2023",
                                                "中国大陆",
                                                "豆瓣 8.7",
                                                "胡歌, 马伊琍",
                                                CAT_DRAMA))),
                        new ModuleSpec(
                                ID_WEEKLY_TRENDING,
                                "近期热门电影",
                                "院线热映与全球近期飙升新片",
                                "电影",
                                MobileIcons.IC_PLAY,
                                0xFFFF9F0A,
                                CAT_MOVIE,
                                Arrays.asList(
                                        douban(
                                                "movie_hot_gaia",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE),
                                        douban(
                                                "movie_showing",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE),
                                        douban(
                                                "movie_weekly_best",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE),
                                        douban(
                                                "movie_real_time_hotest",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE)),
                                Arrays.asList(
                                        seed(
                                                "curated:tr:1",
                                                "沙丘2",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.2",
                                                "提莫西·查拉梅",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:tr:2",
                                                "好东西",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 9.1",
                                                "宋佳, 钟楚曦",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:tr:3",
                                                "荒野机器人",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.0",
                                                "露皮塔·尼永奥",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:tr:4",
                                                "九龙城寨之围城",
                                                "2024",
                                                "中国香港",
                                                "豆瓣 7.3",
                                                "古天乐, 林峯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:tr:5",
                                                "周处除三害",
                                                "2023",
                                                "中国台湾",
                                                "豆瓣 8.1",
                                                "阮经天",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:tr:6",
                                                "头脑特工队2",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.4",
                                                "艾米·波勒",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:tr:7",
                                                "奥本海默",
                                                "2023",
                                                "美国",
                                                "豆瓣 8.8",
                                                "基里安·墨菲",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:tr:8",
                                                "流浪地球2",
                                                "2023",
                                                "中国大陆",
                                                "豆瓣 8.3",
                                                "吴京, 刘德华",
                                                CAT_MOVIE))),
                        new ModuleSpec(
                                ID_CN_VARIETY,
                                "近期热门综艺",
                                "海内外热播真人秀与口碑综艺",
                                "综艺",
                                MobileIcons.IC_LIVE,
                                0xFFBF5AF2,
                                CAT_VARIETY,
                                Arrays.asList(
                                        douban(
                                                "show_hot",
                                                "https://m.douban.com/tv/variety",
                                                CAT_VARIETY),
                                        douban(
                                                "show_foreign",
                                                "https://m.douban.com/tv/variety",
                                                CAT_VARIETY),
                                        douban(
                                                "show_domestic",
                                                "https://m.douban.com/tv/variety",
                                                CAT_VARIETY)),
                                Arrays.asList(
                                        seed(
                                                "curated:vr:1",
                                                "现在就出发",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 8.3",
                                                "沈腾, 白敬亭",
                                                CAT_VARIETY),
                                        seed(
                                                "curated:vr:2",
                                                "花儿与少年·丝路季",
                                                "2023",
                                                "中国大陆",
                                                "豆瓣 9.2",
                                                "秦海璐, 秦岚",
                                                CAT_VARIETY),
                                        seed(
                                                "curated:vr:3",
                                                "黑白大厨",
                                                "2024",
                                                "韩国",
                                                "豆瓣 8.7",
                                                "白种元",
                                                CAT_VARIETY),
                                        seed(
                                                "curated:vr:4",
                                                "喜人奇妙夜",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 8.0",
                                                "马东, 黄渤",
                                                CAT_VARIETY),
                                        seed(
                                                "curated:vr:5",
                                                "种地吧",
                                                "2023",
                                                "中国大陆",
                                                "豆瓣 9.0",
                                                "蒋敦豪, 鹭卓",
                                                CAT_VARIETY),
                                        seed(
                                                "curated:vr:6",
                                                "大侦探",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 8.4",
                                                "何炅, 张若昀",
                                                CAT_VARIETY))),
                        new ModuleSpec(
                                ID_DOUBAN_TOP,
                                "近期口碑高分",
                                "近期高分佳片与全球热议好评榜单",
                                "高分",
                                MobileIcons.IC_STAR,
                                0xFF00B51D,
                                CAT_MOVIE,
                                Arrays.asList(
                                        douban(
                                                "movie_score",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE),
                                        douban(
                                                "movie_weekly_best",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE),
                                        douban(
                                                "tv_global_best_weekly",
                                                "https://m.douban.com/tv/",
                                                CAT_DRAMA)),
                                Arrays.asList(
                                        seed(
                                                "curated:db:1",
                                                "好东西",
                                                "2024",
                                                "中国大陆",
                                                "豆瓣 9.1",
                                                "宋佳, 钟楚曦",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:db:2",
                                                "荒野机器人",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.0",
                                                "露皮塔·尼永奥",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:db:3",
                                                "沙丘2",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.2",
                                                "提莫西·查拉梅",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:db:4",
                                                "奥本海默",
                                                "2023",
                                                "美国",
                                                "豆瓣 8.8",
                                                "基里安·墨菲",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:db:5",
                                                "蜘蛛侠：纵横宇宙",
                                                "2023",
                                                "美国",
                                                "豆瓣 8.5",
                                                "沙梅克·摩尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:db:6",
                                                "肖申克的救赎",
                                                "1994",
                                                "美国",
                                                "豆瓣 9.7",
                                                "蒂姆·罗宾斯",
                                                CAT_MOVIE))),
                        new ModuleSpec(
                                ID_ROTTEN_TOMATOES,
                                "实时热议榜单",
                                "全网实时热度飙升影视风向",
                                "实时",
                                MobileIcons.IC_HEART_FILLED,
                                0xFFFA320A,
                                CAT_MOVIE,
                                Arrays.asList(
                                        douban(
                                                "subject_real_time_hotest",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE),
                                        douban(
                                                "movie_real_time_hotest",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE),
                                        douban(
                                                "movie_showing",
                                                "https://m.douban.com/movie/",
                                                CAT_MOVIE)),
                                Arrays.asList(
                                        seed(
                                                "curated:rt:1",
                                                "沙丘2",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.2",
                                                "提莫西·查拉梅",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:rt:2",
                                                "寄生虫",
                                                "2019",
                                                "韩国",
                                                "豆瓣 8.8",
                                                "宋康昊",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:rt:3",
                                                "蜘蛛侠：纵横宇宙",
                                                "2023",
                                                "美国",
                                                "豆瓣 8.5",
                                                "沙梅克·摩尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:rt:4",
                                                "荒野机器人",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.0",
                                                "露皮塔·尼永奥",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:rt:5",
                                                "壮志凌云2：独行侠",
                                                "2022",
                                                "美国",
                                                "豆瓣 8.0",
                                                "汤姆·克鲁斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:rt:6",
                                                "瞬息全宇宙",
                                                "2022",
                                                "美国",
                                                "豆瓣 7.7",
                                                "杨紫琼",
                                                CAT_MOVIE))),
                        new ModuleSpec(
                                ID_DISNEY,
                                "迪士尼 · 皮克斯",
                                "迪士尼动画与皮克斯出品精选",
                                "Disney",
                                MobileIcons.IC_SPARKLE,
                                0xFF1D6BFF,
                                CAT_ANIME,
                                Collections.<Endpoint>emptyList(),
                                Arrays.asList(
                                        seed(
                                                "curated:ds:1",
                                                "头脑特工队2",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.4",
                                                "艾米·波勒",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:2",
                                                "疯狂动物城",
                                                "2016",
                                                "美国",
                                                "豆瓣 9.2",
                                                "金妮弗·古德温",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:3",
                                                "寻梦环游记",
                                                "2017",
                                                "美国",
                                                "豆瓣 9.1",
                                                "安东尼·冈萨雷斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:4",
                                                "心灵奇旅",
                                                "2020",
                                                "美国",
                                                "豆瓣 8.7",
                                                "杰米·福克斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:5",
                                                "机器人总动员",
                                                "2008",
                                                "美国",
                                                "豆瓣 9.3",
                                                "本·贝尔特",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:6",
                                                "冰雪奇缘",
                                                "2013",
                                                "美国",
                                                "豆瓣 8.5",
                                                "克里斯汀·贝尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:7",
                                                "飞屋环游记",
                                                "2009",
                                                "美国",
                                                "豆瓣 9.1",
                                                "爱德华·阿斯纳",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:8",
                                                "头脑特工队",
                                                "2015",
                                                "美国",
                                                "豆瓣 8.8",
                                                "艾米·波勒",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:9",
                                                "海底总动员",
                                                "2003",
                                                "美国",
                                                "豆瓣 8.4",
                                                "艾伯特·布鲁克斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:10",
                                                "玩具总动员",
                                                "1995",
                                                "美国",
                                                "豆瓣 8.5",
                                                "汤姆·汉克斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:11",
                                                "玩具总动员3",
                                                "2010",
                                                "美国",
                                                "豆瓣 8.9",
                                                "汤姆·汉克斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:12",
                                                "玩具总动员4",
                                                "2019",
                                                "美国",
                                                "豆瓣 8.6",
                                                "汤姆·汉克斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:13",
                                                "怪兽电力公司",
                                                "2001",
                                                "美国",
                                                "豆瓣 8.8",
                                                "约翰·古德曼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:14",
                                                "怪兽大学",
                                                "2013",
                                                "美国",
                                                "豆瓣 8.3",
                                                "比利·克里斯托",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:15",
                                                "美食总动员",
                                                "2007",
                                                "美国",
                                                "豆瓣 8.5",
                                                "帕顿·奥斯瓦尔特",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:16",
                                                "超人总动员",
                                                "2004",
                                                "美国",
                                                "豆瓣 8.2",
                                                "格雷格·T·尼尔森",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:17",
                                                "超人总动员2",
                                                "2018",
                                                "美国",
                                                "豆瓣 7.9",
                                                "霍利·亨特",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:18",
                                                "超能陆战队",
                                                "2014",
                                                "美国",
                                                "豆瓣 8.7",
                                                "斯科特·安第斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:19",
                                                "无敌破坏王",
                                                "2012",
                                                "美国",
                                                "豆瓣 8.7",
                                                "约翰·C·赖利",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:20",
                                                "无敌破坏王2：大闹互联网",
                                                "2018",
                                                "美国",
                                                "豆瓣 8.0",
                                                "萨拉·西尔弗曼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:21",
                                                "狮子王",
                                                "1994",
                                                "美国",
                                                "豆瓣 9.1",
                                                "马修·布罗德里克",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:22",
                                                "花木兰",
                                                "1998",
                                                "美国",
                                                "豆瓣 7.9",
                                                "温明娜",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:23",
                                                "美女与野兽",
                                                "1991",
                                                "美国",
                                                "豆瓣 8.5",
                                                "佩吉·奥哈拉",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:24",
                                                "长发公主",
                                                "2010",
                                                "美国",
                                                "豆瓣 8.2",
                                                "曼迪·摩尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:25",
                                                "海洋奇缘",
                                                "2016",
                                                "美国",
                                                "豆瓣 7.7",
                                                "奥丽伊·卡瓦洛",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:26",
                                                "海洋奇缘2",
                                                "2024",
                                                "美国",
                                                "豆瓣 6.6",
                                                "奥丽伊·卡瓦洛",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:27",
                                                "冰雪奇缘2",
                                                "2019",
                                                "美国",
                                                "豆瓣 7.1",
                                                "伊迪娜·门泽尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:28",
                                                "魔法满屋",
                                                "2021",
                                                "美国",
                                                "豆瓣 6.6",
                                                "斯蒂芬妮·比翠丝",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:29",
                                                "青春变形记",
                                                "2022",
                                                "美国",
                                                "豆瓣 8.2",
                                                "姜晋安",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:30",
                                                "夏日友晴天",
                                                "2021",
                                                "美国",
                                                "豆瓣 7.3",
                                                "雅各布·特伦布莱",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:31",
                                                "疯狂元素城",
                                                "2023",
                                                "美国",
                                                "豆瓣 7.2",
                                                "莉娅·刘易斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:32",
                                                "勇敢传说",
                                                "2012",
                                                "美国",
                                                "豆瓣 7.5",
                                                "凯莉·麦克唐纳",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:33",
                                                "赛车总动员",
                                                "2006",
                                                "美国",
                                                "豆瓣 8.0",
                                                "欧文·威尔逊",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:34",
                                                "星际宝贝",
                                                "2002",
                                                "美国",
                                                "豆瓣 8.1",
                                                "黛维·切斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:35",
                                                "阿拉丁",
                                                "1992",
                                                "美国",
                                                "豆瓣 8.2",
                                                "斯科特·维内尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:ds:36",
                                                "1/2的魔法",
                                                "2020",
                                                "美国",
                                                "豆瓣 7.7",
                                                "汤姆·赫兰德",
                                                CAT_MOVIE))),
                        new ModuleSpec(
                                ID_MARVEL,
                                "漫威宇宙",
                                "漫威出品精选",
                                "MARVEL",
                                MobileIcons.IC_STAR,
                                0xFFE62429,
                                CAT_MOVIE,
                                Collections.<Endpoint>emptyList(),
                                Arrays.asList(
                                        seed(
                                                "curated:mv:1",
                                                "死侍与金刚狼",
                                                "2024",
                                                "美国",
                                                "豆瓣 7.0",
                                                "瑞安·雷诺兹",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:2",
                                                "银河护卫队3",
                                                "2023",
                                                "美国",
                                                "豆瓣 8.4",
                                                "克里斯·帕拉特",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:3",
                                                "洛基 第一季",
                                                "2021",
                                                "美国",
                                                "豆瓣 8.5",
                                                "汤姆·希德勒斯顿",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:mv:4",
                                                "复仇者联盟4：终局之战",
                                                "2019",
                                                "美国",
                                                "豆瓣 8.5",
                                                "小罗伯特·唐尼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:5",
                                                "钢铁侠",
                                                "2008",
                                                "美国",
                                                "豆瓣 8.4",
                                                "小罗伯特·唐尼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:6",
                                                "蜘蛛侠：英雄无归",
                                                "2021",
                                                "美国",
                                                "豆瓣 6.6",
                                                "汤姆·赫兰德",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:7",
                                                "复仇者联盟3：无限战争",
                                                "2018",
                                                "美国",
                                                "豆瓣 8.1",
                                                "小罗伯特·唐尼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:8",
                                                "复仇者联盟",
                                                "2012",
                                                "美国",
                                                "豆瓣 8.2",
                                                "小罗伯特·唐尼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:9",
                                                "复仇者联盟2：奥创纪元",
                                                "2015",
                                                "美国",
                                                "豆瓣 7.5",
                                                "小罗伯特·唐尼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:10",
                                                "美国队长2",
                                                "2014",
                                                "美国",
                                                "豆瓣 8.0",
                                                "克里斯·埃文斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:11",
                                                "美国队长3",
                                                "2016",
                                                "美国",
                                                "豆瓣 7.9",
                                                "克里斯·埃文斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:12",
                                                "美国队长",
                                                "2011",
                                                "美国",
                                                "豆瓣 7.1",
                                                "克里斯·埃文斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:13",
                                                "钢铁侠2",
                                                "2010",
                                                "美国",
                                                "豆瓣 7.7",
                                                "小罗伯特·唐尼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:14",
                                                "钢铁侠3",
                                                "2013",
                                                "美国",
                                                "豆瓣 7.9",
                                                "小罗伯特·唐尼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:15",
                                                "雷神3：诸神黄昏",
                                                "2017",
                                                "美国",
                                                "豆瓣 7.4",
                                                "克里斯·海姆斯沃斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:16",
                                                "雷神",
                                                "2011",
                                                "美国",
                                                "豆瓣 7.1",
                                                "克里斯·海姆斯沃斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:17",
                                                "奇异博士",
                                                "2016",
                                                "美国",
                                                "豆瓣 7.6",
                                                "本尼迪克特·康伯巴奇",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:18",
                                                "奇异博士2：疯狂多元宇宙",
                                                "2022",
                                                "美国",
                                                "豆瓣 6.3",
                                                "本尼迪克特·康伯巴奇",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:19",
                                                "银河护卫队",
                                                "2014",
                                                "美国",
                                                "豆瓣 8.1",
                                                "克里斯·帕拉特",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:20",
                                                "银河护卫队2",
                                                "2017",
                                                "美国",
                                                "豆瓣 8.0",
                                                "克里斯·帕拉特",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:21",
                                                "蜘蛛侠：英雄归来",
                                                "2017",
                                                "美国",
                                                "豆瓣 7.3",
                                                "汤姆·赫兰德",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:22",
                                                "蜘蛛侠：英雄远征",
                                                "2019",
                                                "美国",
                                                "豆瓣 7.7",
                                                "汤姆·赫兰德",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:23",
                                                "蚁人",
                                                "2015",
                                                "美国",
                                                "豆瓣 7.7",
                                                "保罗·路德",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:24",
                                                "蚁人2：黄蜂女现身",
                                                "2018",
                                                "美国",
                                                "豆瓣 7.3",
                                                "保罗·路德",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:25",
                                                "黑豹",
                                                "2018",
                                                "美国",
                                                "豆瓣 6.5",
                                                "查德维克·博斯曼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:26",
                                                "惊奇队长",
                                                "2019",
                                                "美国",
                                                "豆瓣 6.9",
                                                "布丽·拉尔森",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:27",
                                                "黑寡妇",
                                                "2021",
                                                "美国",
                                                "豆瓣 6.3",
                                                "斯嘉丽·约翰逊",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:28",
                                                "尚气与十环传奇",
                                                "2021",
                                                "美国",
                                                "豆瓣 6.2",
                                                "刘思慕",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:29",
                                                "旺达幻视",
                                                "2021",
                                                "美国",
                                                "豆瓣 9.0",
                                                "伊丽莎白·奥尔森",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:mv:30",
                                                "洛基 第二季",
                                                "2023",
                                                "美国",
                                                "豆瓣 8.6",
                                                "汤姆·希德勒斯顿",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:mv:31",
                                                "月光骑士",
                                                "2022",
                                                "美国",
                                                "豆瓣 7.7",
                                                "奥斯卡·伊萨克",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:mv:32",
                                                "鹰眼",
                                                "2021",
                                                "美国",
                                                "豆瓣 7.3",
                                                "杰瑞米·雷纳",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:mv:33",
                                                "死侍",
                                                "2016",
                                                "美国",
                                                "豆瓣 7.9",
                                                "瑞安·雷诺兹",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:34",
                                                "死侍2：我爱我家",
                                                "2018",
                                                "美国",
                                                "豆瓣 7.3",
                                                "瑞安·雷诺兹",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:35",
                                                "金刚狼3：殊死一战",
                                                "2017",
                                                "美国",
                                                "豆瓣 8.3",
                                                "休·杰克曼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:mv:36",
                                                "X战警：逆转未来",
                                                "2014",
                                                "美国",
                                                "豆瓣 8.2",
                                                "休·杰克曼",
                                                CAT_MOVIE))),
                        new ModuleSpec(
                                ID_DC,
                                "DC 宇宙",
                                "DC 出品精选",
                                "DC",
                                MobileIcons.IC_PLAY,
                                0xFF0476F2,
                                CAT_MOVIE,
                                Collections.<Endpoint>emptyList(),
                                Arrays.asList(
                                        seed(
                                                "curated:dc:1",
                                                "企鹅人",
                                                "2024",
                                                "美国",
                                                "豆瓣 8.7",
                                                "科林·法瑞尔",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:dc:2",
                                                "新蝙蝠侠",
                                                "2022",
                                                "美国",
                                                "豆瓣 7.2",
                                                "罗伯特·帕丁森",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:3",
                                                "蝙蝠侠：黑暗骑士",
                                                "2008",
                                                "美国",
                                                "豆瓣 9.2",
                                                "克里斯蒂安·贝尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:4",
                                                "小丑",
                                                "2019",
                                                "美国",
                                                "豆瓣 8.7",
                                                "华金·菲尼克斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:5",
                                                "蝙蝠侠：侠影之谜",
                                                "2005",
                                                "美国",
                                                "豆瓣 8.6",
                                                "克里斯蒂安·贝尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:6",
                                                "蝙蝠侠：黑暗骑士崛起",
                                                "2012",
                                                "美国",
                                                "豆瓣 8.9",
                                                "克里斯蒂安·贝尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:7",
                                                "扎克·施奈德版正义联盟",
                                                "2021",
                                                "美国",
                                                "豆瓣 8.2",
                                                "本·阿弗莱克",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:8",
                                                "超人：钢铁之躯",
                                                "2013",
                                                "美国",
                                                "豆瓣 7.4",
                                                "亨利·卡维尔",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:9",
                                                "蝙蝠侠大战超人：正义黎明",
                                                "2016",
                                                "美国",
                                                "豆瓣 6.8",
                                                "本·阿弗莱克",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:10",
                                                "神奇女侠",
                                                "2017",
                                                "美国",
                                                "豆瓣 7.1",
                                                "盖尔·加朵",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:11",
                                                "海王",
                                                "2018",
                                                "美国",
                                                "豆瓣 7.6",
                                                "杰森·莫玛",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:12",
                                                "海王2：失落的王国",
                                                "2023",
                                                "美国",
                                                "豆瓣 6.4",
                                                "杰森·莫玛",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:13",
                                                "闪电侠",
                                                "2023",
                                                "美国",
                                                "豆瓣 7.6",
                                                "埃兹拉·米勒",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:14",
                                                "X特遣队：全员集结",
                                                "2021",
                                                "美国",
                                                "豆瓣 8.0",
                                                "玛格特·罗比",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:15",
                                                "和平使者 第一季",
                                                "2022",
                                                "美国",
                                                "豆瓣 8.7",
                                                "约翰·塞纳",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:dc:16",
                                                "守望者",
                                                "2009",
                                                "美国",
                                                "豆瓣 8.6",
                                                "帕特里克·威尔森",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:17",
                                                "V字仇杀队",
                                                "2005",
                                                "美国",
                                                "豆瓣 8.9",
                                                "娜塔莉·波特曼",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:18",
                                                "康斯坦丁",
                                                "2005",
                                                "美国",
                                                "豆瓣 8.0",
                                                "基努·里维斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:19",
                                                "雷霆沙赞！",
                                                "2019",
                                                "美国",
                                                "豆瓣 6.2",
                                                "扎克瑞·莱维",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:20",
                                                "猛禽小队和哈莉·奎茵",
                                                "2020",
                                                "美国",
                                                "豆瓣 5.9",
                                                "玛格特·罗比",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:21",
                                                "黑亚当",
                                                "2022",
                                                "美国",
                                                "豆瓣 5.8",
                                                "道恩·强森",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:22",
                                                "蓝甲虫",
                                                "2023",
                                                "美国",
                                                "豆瓣 5.4",
                                                "索洛·马里多纳",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:23",
                                                "蝙蝠侠",
                                                "1989",
                                                "美国",
                                                "豆瓣 7.6",
                                                "迈克尔·基顿",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:24",
                                                "蝙蝠侠归来",
                                                "1992",
                                                "美国",
                                                "豆瓣 7.7",
                                                "迈克尔·基顿",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:25",
                                                "超人",
                                                "1978",
                                                "美国",
                                                "豆瓣 7.7",
                                                "克里斯托弗·里夫",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:26",
                                                "正义联盟：闪点悖论",
                                                "2013",
                                                "美国",
                                                "豆瓣 8.6",
                                                "贾斯汀·钱伯斯",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:27",
                                                "蝙蝠侠：红头罩之下",
                                                "2010",
                                                "美国",
                                                "豆瓣 8.5",
                                                "布鲁斯·格林伍德",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:28",
                                                "蝙蝠侠：黑暗骑士归来(上)",
                                                "2012",
                                                "美国",
                                                "豆瓣 8.7",
                                                "彼得·威勒",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:29",
                                                "蝙蝠侠：黑暗骑士归来(下)",
                                                "2013",
                                                "美国",
                                                "豆瓣 8.8",
                                                "彼得·威勒",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:30",
                                                "乐高蝙蝠侠大电影",
                                                "2017",
                                                "美国",
                                                "豆瓣 8.0",
                                                "威尔·阿奈特",
                                                CAT_MOVIE),
                                        seed(
                                                "curated:dc:31",
                                                "睡魔 第一季",
                                                "2022",
                                                "美国",
                                                "豆瓣 8.1",
                                                "汤姆·斯图里奇",
                                                CAT_DRAMA),
                                        seed(
                                                "curated:dc:32",
                                                "超人前传 第一季",
                                                "2001",
                                                "美国",
                                                "豆瓣 8.0",
                                                "汤姆·威灵",
                                                CAT_DRAMA)))));
    }
}
