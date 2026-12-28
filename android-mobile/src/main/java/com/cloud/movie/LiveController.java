package com.cloud.movie;

import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Live TV source/group/channel browsing, HD multi-source aggregation, udpxy multicast rewrite,
 * Emby Live TV, XMLTV EPG/Catchup, numeric keypad overlay, and remote key bindings.
 */
final class LiveController {
    private static final long CATALOG_CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final long CATALOG_SOFT_REVALIDATE_MS = 10L * 60L * 1000L;
    private static final long DISK_SNAPSHOT_MAX_AGE_MS = 7L * 24L * 3600L * 1000L;
    private static final long PREWARM_DISK_FRESH_MS = 2L * 3600L * 1000L;
    private static final int SNAPSHOT_MAX_CHANNELS = 4000;
    private static final String SNAPSHOT_DIR_NAME = "live_catalog_snapshots_v1";

    private static final AtomicInteger LIVE_THREAD_SEQ = new AtomicInteger(1);
    static final ThreadPoolExecutor LIVE_EXECUTOR = buildDaemonPool(2, 3, "live-catalog-");
    private static final ThreadPoolExecutor EPG_EXECUTOR = buildDaemonPool(1, 1, "live-epg-");
    private static final AtomicInteger CATALOG_REVISION = new AtomicInteger(1);
    private static final AtomicBoolean PREWARM_IN_FLIGHT = new AtomicBoolean(false);
    private static volatile File lastSnapshotDir;

    private static ThreadPoolExecutor buildDaemonPool(int core, int max, final String prefix) {
        ThreadPoolExecutor exec =
                new ThreadPoolExecutor(
                        core,
                        max,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(),
                        new ThreadFactory() {
                            @Override
                            public Thread newThread(Runnable r) {
                                Thread t =
                                        new Thread(r, prefix + LIVE_THREAD_SEQ.getAndIncrement());
                                t.setDaemon(true);
                                return t;
                            }
                        });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    interface CatalogWaveListener {
        void onCatalogWave(LiveCatalog.Catalog catalog, boolean isFinal);

        default void onRefreshFailed(Exception error) {}
    }

    static final class PreviewTarget {
        final LiveCatalog.Stream stream;
        final String resolvedUrl;
        final boolean blockedByMissingUdpxy;

        PreviewTarget(
                LiveCatalog.Stream stream, String resolvedUrl, boolean blockedByMissingUdpxy) {
            this.stream = stream;
            this.resolvedUrl = resolvedUrl;
            this.blockedByMissingUdpxy = blockedByMissingUdpxy;
        }
    }

    private static final java.util.Map<String, CachedCatalog> CATALOG_CACHE =
            new java.util.LinkedHashMap<String, CachedCatalog>(12, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        java.util.Map.Entry<String, CachedCatalog> eldest) {
                    return size() > 8;
                }
            };

    // Protected by CATALOG_CACHE. A slow prewarm must not commit over a later refresh.
    private static final java.util.Map<String, Object> catalogLoads = new java.util.HashMap<>();

    private static final class CachedCatalog {
        final LiveCatalog.Catalog catalog;
        volatile LiveEpgService.Guide guide;
        final long loadedAtMs;

        CachedCatalog(LiveCatalog.Catalog catalog, LiveEpgService.Guide guide, long loadedAtMs) {
            this.catalog = catalog;
            this.guide = guide;
            this.loadedAtMs = loadedAtMs;
        }
    }

    private LiveController() {}

    static int catalogRevision() {
        return CATALOG_REVISION.get();
    }

    static void clearCatalogCache() {
        synchronized (CATALOG_CACHE) {
            CATALOG_CACHE.clear();
            catalogLoads.clear();
        }
        LiveEpgService.clearCache();
        LiveQualityPolicy.clearCanonicalNameCache();
        CATALOG_REVISION.incrementAndGet();
        final File dir = lastSnapshotDir;
        if (dir != null) {
            LIVE_EXECUTOR.execute(() -> deleteSnapshotFiles(dir));
        }
    }

    static void clearPrivateMemoryCaches() {
        synchronized (CATALOG_CACHE) {
            java.util.Iterator<String> it = CATALOG_CACHE.keySet().iterator();
            while (it.hasNext()) {
                String k = it.next();
                if (k != null && k.startsWith("priv|")) {
                    it.remove();
                }
            }
        }
        LiveEpgService.clearCache();
        LiveQualityPolicy.clearCanonicalNameCache();
    }

    private static void deleteSnapshotFiles(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            try {
                if (f != null && f.isFile()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String singleSourceFingerprint(LiveCatalog.Source s) {
        if (s == null) return "";
        String url = s.url != null ? s.url : "";
        String pluginKey = s.plugin != null && s.plugin.key != null ? s.plugin.key : "";
        String name = s.name != null ? s.name : "";
        String origin = s.origin != null ? s.origin : "";
        String inlineSig = "";
        if (s.inline != null) {
            String h = sha256Hex(s.inline.toString());
            inlineSig = h.length() > 16 ? h.substring(0, 16) : h;
        }
        String legacy = url + "@" + pluginKey + "@" + name + "@" + origin + "@" + inlineSig;
        String guideSpec = LiveCatalog.guideSpec(s.options, origin);
        if (!guideSpec.isEmpty()) legacy += "@" + sha256Hex(guideSpec);
        if (s.headers.isEmpty() && url.equals(s.selectionKey())) return legacy;
        String request = sha256Hex(new org.json.JSONObject(s.headers).toString());
        return s.selectionKey() + "@" + request + "@" + legacy;
    }

    private static String sourceFingerprint(
            LiveCatalog.Source source, List<LiveCatalog.Source> raw) {
        if (source == null) return "";
        String url = source.url != null ? source.url : "";
        if (LiveQualityPolicy.MERGED_SOURCE_URL.equals(url)) {
            StringBuilder sb = new StringBuilder(url);
            int cap = raw.size();
            for (int i = 0; i < cap; i++) {
                LiveCatalog.Source item = raw.get(i);
                if (item == null) continue;
                sb.append('|').append(singleSourceFingerprint(item));
            }
            return sb.toString();
        }
        return singleSourceFingerprint(source);
    }

    private static String catalogCacheKey(MainActivity a, LiveCatalog.Source source) {
        List<LiveCatalog.Source> raw =
                source != null && LiveQualityPolicy.MERGED_SOURCE_URL.equals(source.url)
                        ? rawSourcesFor(a)
                        : java.util.Collections.emptyList();
        return catalogCacheKey(a, source, raw);
    }

    private static String catalogCacheKey(
            MainActivity a, LiveCatalog.Source source, List<LiveCatalog.Source> raw) {
        String mode = a != null && a.privateMode ? "priv" : "pub";
        String fp = sourceFingerprint(source, raw);
        String udpxy =
                a != null && a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        boolean preferHq =
                a == null || a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true);
        boolean mergeSameName =
                a == null || a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_MERGE_SOURCES, true);
        if (source.subscription != null) mode += "|" + source.subscription.liveOwner;
        return mode + "|" + fp + "|" + udpxy + "|" + preferHq + "|" + mergeSameName;
    }

    private static boolean activeSubscription(MainActivity a, Cms.Config cfg) {
        return cfg == null
                || cfg.liveOwner.isEmpty()
                || cfg.liveOwner.equals(CloudTvSession.get(a).ownerAt(cfg.liveGeneration));
    }

    // Picker objects can outlive a publication, even with the same ct_ key and URL.
    static boolean currentChoice(MainActivity a, LiveCatalog.Source source) {
        if (source == null || a == null) return false;
        Cms.Config cfg = a.config;
        if (source.subscription == null) return cfg == null || cfg.liveOwner.isEmpty();
        return source.subscription == cfg && activeSubscription(a, cfg);
    }

    static android.content.SharedPreferences channelPreferences(MainActivity a) {
        Cms.Config cfg = a.config;
        return cfg == null || cfg.liveOwner.isEmpty()
                ? a.prefs
                : a.getSharedPreferences("cloudtv_mobile_live_" + cfg.liveOwner, 0);
    }

    static LiveCatalog.Catalog peekCachedCatalog(MainActivity a, LiveCatalog.Source source) {
        return currentChoice(a, source) ? peekCachedCatalog(catalogCacheKey(a, source)) : null;
    }

    private static LiveCatalog.Catalog peekCachedCatalog(String key) {
        synchronized (CATALOG_CACHE) {
            CachedCatalog entry = CATALOG_CACHE.get(key);
            if (entry != null
                    && (System.currentTimeMillis() - entry.loadedAtMs) <= CATALOG_CACHE_TTL_MS) {
                return entry.catalog;
            }
        }
        return null;
    }

    static boolean isCachedCatalogSoftFresh(MainActivity a, LiveCatalog.Source source) {
        if (!currentChoice(a, source)) return false;
        String key = catalogCacheKey(a, source);
        synchronized (CATALOG_CACHE) {
            CachedCatalog entry = CATALOG_CACHE.get(key);
            return entry != null
                    && (System.currentTimeMillis() - entry.loadedAtMs)
                            <= CATALOG_SOFT_REVALIDATE_MS;
        }
    }

    static LiveEpgService.Guide peekCachedGuide(MainActivity a, LiveCatalog.Source source) {
        if (!currentChoice(a, source)) return null;
        String key = catalogCacheKey(a, source);
        synchronized (CATALOG_CACHE) {
            CachedCatalog entry = CATALOG_CACHE.get(key);
            if (entry != null
                    && (System.currentTimeMillis() - entry.loadedAtMs) <= CATALOG_CACHE_TTL_MS) {
                return entry.guide;
            }
        }
        return null;
    }

    private static File snapshotDir(MainActivity a) {
        if (a == null || a.privateMode) return null;
        try {
            File base = a.getCacheDir();
            if (base == null) return null;
            File dir = new File(base, SNAPSHOT_DIR_NAME);
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            lastSnapshotDir = dir;
            return dir;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    static LiveCatalog.Catalog readDiskSnapshot(MainActivity a, LiveCatalog.Source source) {
        if (a == null) return null;
        final Cms.Config config = a.config;
        if (!currentChoice(a, source)) return null;
        final String key = catalogCacheKey(a, source);
        return readDiskSnapshot(a, config, key);
    }

    private static LiveCatalog.Catalog readDiskSnapshot(
            MainActivity a, Cms.Config requestedConfig, String requestedKey) {
        File file = snapshotFileFor(a, requestedKey);
        if (file == null || !file.isFile()) return null;
        long modified = file.lastModified();
        long now = System.currentTimeMillis();
        if (modified > 0 && (now - modified) > DISK_SNAPSHOT_MAX_AGE_MS) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(file);
                GZIPInputStream gis = new GZIPInputStream(fis);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = gis.read(buf)) != -1) {
                if (out.size() + n > LiveCatalog.MAX_BYTES) return null;
                out.write(buf, 0, n);
            }
            String json = new String(out.toByteArray(), StandardCharsets.UTF_8);
            LiveCatalog.Catalog cat = LiveCatalog.fromSnapshotJson(json);
            if (cat != null && cat.channelCount() > 0) {
                if (a.config != requestedConfig || !activeSubscription(a, requestedConfig))
                    return null;
                LiveEpgService.Guide warmGuide = applyCachedEpgIfPresent(a, cat);
                synchronized (CATALOG_CACHE) {
                    if (!CATALOG_CACHE.containsKey(requestedKey)) {
                        CATALOG_CACHE.put(
                                requestedKey,
                                new CachedCatalog(cat, warmGuide, modified > 0 ? modified : now));
                    }
                }
                return cat;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static File snapshotFileFor(MainActivity a, String key) {
        if (a == null || a.privateMode) return null;
        File dir = snapshotDir(a);
        if (dir == null) return null;
        return new File(dir, sha256Hex(key) + ".json.gz");
    }

    private static synchronized void writeDiskSnapshotJson(
            File target, String json, String key, CachedCatalog owner, int revision) {
        if (target == null || json == null || json.isEmpty()) return;
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        if (payload.length > LiveCatalog.MAX_BYTES) return;
        File dir = target.getParentFile();
        File tmp = new File(dir, target.getName() + ".tmp");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp);
                    GZIPOutputStream gos = new GZIPOutputStream(fos)) {
                gos.write(payload);
                gos.finish();
            }
            // Same-directory rename replaces atomically on Android. Keep the prior snapshot
            // even when storage is full or the filesystem rejects the replacement.
            synchronized (CATALOG_CACHE) {
                if (revision != catalogRevision()
                        || CATALOG_CACHE.get(key) != owner
                        || !tmp.renameTo(target)) throw new IOException("直播目录快照未替换");
            }
            pruneSnapshotDir(dir);
        } catch (Throwable ignored) {
            try {
                if (tmp.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            } catch (Throwable ignored2) {
            }
        }
    }

    private static void pruneSnapshotDir(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null || files.length <= 8) return;
        java.util.Arrays.sort(
                files, (f1, f2) -> Long.compare(f2.lastModified(), f1.lastModified()));
        for (int i = 8; i < files.length; i++) {
            try {
                //noinspection ResultOfMethodCallIgnored
                files[i].delete();
            } catch (Throwable ignored) {
            }
        }
    }

    static List<LiveCatalog.Source> rawSourcesFor(MainActivity a) {
        if (a == null) return java.util.Collections.emptyList();
        final Cms.Config config = a.config;
        if (!activeSubscription(a, config)) return java.util.Collections.emptyList();
        String raw = config != null ? config.raw : "";
        String origin =
                config != null && config.origin != null && !config.origin.isEmpty()
                        ? config.origin
                        : a.configOrigin;
        String customJson = ""; // No legacy locally imported playlist.
        String customUrl = "";
        String customName = a.prefs != null ? a.prefs.getString(Prefs.LIVE_NAME, "自定义直播源") : "";
        List<LiveCatalog.Source> out =
                new java.util.ArrayList<>(
                        LiveCatalog.sourcesFor(raw, origin, customJson, customUrl, customName));
        if (config != null && config.sites != null) {
            java.util.Set<String> seenEmby = new java.util.HashSet<>();
            int insertPos = 0;
            for (Cms.Site site : config.sites) {
                if (site == null
                        || site.api == null
                        || !site.api.startsWith(MobileEmbyLibrary.PREFIX)) continue;
                String acct = site.api.substring(MobileEmbyLibrary.PREFIX.length()).trim();
                if (acct.isEmpty() || !seenEmby.add(acct)) continue;
                LiveCatalog.Source embyLive = new LiveCatalog.Source();
                embyLive.name =
                        (site.name == null || site.name.trim().isEmpty()
                                        ? "Emby"
                                        : site.name.trim())
                                + " · 直播";
                embyLive.url = MobileEmbyLibrary.LIVE_CATALOG_PREFIX + acct;
                embyLive.origin = embyLive.url;
                out.add(insertPos++, embyLive);
            }
        }
        if (config != null && !config.liveOwner.isEmpty()) {
            for (LiveCatalog.Source feed : out) {
                feed.subscription = config;
                // Keep renames/reordering, but a new URL or request context is a different
                // playlist.
                feed.channelMemoryKey =
                        sha256Hex(
                                feed.selectionKey()
                                        + "\n"
                                        + feed.url
                                        + "\n"
                                        + new org.json.JSONObject(feed.headers));
            }
        }
        return out;
    }

    static List<LiveCatalog.Source> sourcesFor(MainActivity a) {
        List<LiveCatalog.Source> base = rawSourcesFor(a);
        if (base.size() <= 1
                || a.prefs == null
                || !a.prefs.getBoolean(Prefs.LIVE_MERGE_SOURCES, true)) {
            return base;
        }
        List<LiveCatalog.Source> out = new java.util.ArrayList<>(base.size() + 1);
        LiveCatalog.Source merged = new LiveCatalog.Source();
        merged.name = LiveQualityPolicy.MERGED_SOURCE_NAME;
        merged.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        merged.origin = LiveQualityPolicy.MERGED_SOURCE_URL;
        merged.subscription = base.get(0).subscription;
        if (merged.subscription != null) {
            List<String> bindings = new java.util.ArrayList<>();
            for (LiveCatalog.Source feed : base) bindings.add(feed.channelMemoryKey);
            java.util.Collections.sort(bindings);
            merged.channelMemoryKey = sha256Hex(bindings.toString());
        }
        out.add(merged);
        out.addAll(base);
        return out;
    }

    static String[] streamLabelsFor(MainActivity a, LiveCatalog.Channel channel) {
        if (channel == null || channel.streams.isEmpty()) return new String[0];
        String udpxy =
                a != null && a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        java.util.Map<String, LiveQualityPolicy.Metrics> metrics =
                LiveQualityPolicy.parseMetrics(
                        a != null && a.prefs != null
                                ? a.prefs.getString(Prefs.LIVE_STREAM_METRICS, "")
                                : "");
        String[] names = new String[channel.streams.size()];
        for (int n = 0; n < names.length; n++) {
            names[n] =
                    LiveQualityPolicy.formatStreamDisplayLabel(
                            n, channel.streams.get(n), udpxy, metrics);
        }
        return names;
    }

    static void liveSources(MainActivity a) {
        a.renderPage("直播", "LIVE TV");
        LinearLayout actions = a.row();
        a.addButton(
                actions,
                a.button(
                        "＋ 导入直播源 (M3U / TXT / JSON)",
                        "live-import",
                        () -> SourceController.showLiveImportDialog(a)));
        a.body.addView(actions);
        a.gap(a.body, 10);
        try {
            List<LiveCatalog.Source> sources = sourcesFor(a);
            if (sources.isEmpty()) {
                a.paragraph("当前没有直播频道列表。可点击上方「＋ 导入直播源」导入 M3U、TXT 或 JSON 直播源。");
                return;
            }
            int cols = 3;
            LinearLayout row = null;
            for (int i = 0; i < sources.size(); i++) {
                if (i % cols == 0) {
                    row = a.row();
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                    rlp.bottomMargin = a.dp(10);
                    a.body.addView(row, rlp);
                }
                LiveCatalog.Source source = sources.get(i);
                TextView btn =
                        a.button(
                                source.name,
                                "live-source:" + source.name,
                                () ->
                                        a.open(
                                                new MainActivity.Screen(
                                                        () -> liveGroups(a, source)),
                                                true));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (i % cols != cols - 1) blp.rightMargin = a.dp(10);
                row.addView(btn, blp);
            }
        } catch (Exception e) {
            AppLog.w("LiveController", "parse live sources failed", e);
            a.paragraph("无法读取直播配置。");
        }
    }

    static void liveGroups(MainActivity a, LiveCatalog.Source source) {
        a.renderPage(source.name, "LIVE CHANNELS");
        a.load(
                "读取频道分组…",
                () -> loadCatalog(a, source),
                catalog -> {
                    a.liveSession = new LiveSession(source, catalog);
                    a.paragraph(catalog.channelCount() + " 个频道 · 选择分组");
                    int cols = 4;
                    LinearLayout row = null;
                    for (int i = 0; i < catalog.groups.size(); i++) {
                        if (i % cols == 0) {
                            row = a.row();
                            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                            rlp.bottomMargin = a.dp(10);
                            a.body.addView(row, rlp);
                        }
                        LiveCatalog.Group group = catalog.groups.get(i);
                        TextView btn =
                                a.button(
                                        group.name + "  ·  " + group.channels.size(),
                                        "group:" + group.name,
                                        () ->
                                                a.open(
                                                        new MainActivity.Screen(
                                                                () ->
                                                                        liveChannels(
                                                                                a, source, group,
                                                                                0)),
                                                        true));
                        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -2, 1f);
                        if (i % cols != cols - 1) blp.rightMargin = a.dp(10);
                        row.addView(btn, blp);
                    }
                });
    }

    private static LiveCatalog.Catalog loadSingleCatalog(MainActivity a, LiveCatalog.Source source)
            throws Exception {
        if (source != null
                && source.url != null
                && source.url.startsWith(MobileEmbyLibrary.LIVE_CATALOG_PREFIX)) {
            return loadEmbyLiveCatalog(a, source.url);
        }
        LiveCatalog.Source effective = source.copy();
        if (effective.plugin != null || effective.isLocalProxy()) {
            if (!a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true))
                throw new IOException("请先启用来源扩展");
            a.ensureProxy(a.config);
            if (effective.plugin == null) effective.url = LocalProxy.rewrite(effective.url);
        }
        return LiveCatalog.load(effective, (site, url) -> a.engine(site).liveContent(url));
    }

    private static LiveCatalog.Catalog loadEmbyLiveCatalog(MainActivity a, String catalogUrl)
            throws Exception {
        String acct = MobileEmbyLibrary.parseLiveAccount(catalogUrl);
        if (acct.isEmpty()) throw new IOException("Emby 直播账户标识无效");
        MobileEmbyLibrary lib = MobileEmbyAccounts.open(a, MobileEmbyLibrary.PREFIX + acct);
        org.json.JSONArray rows = lib.liveChannels();
        if (rows.length() == 0) throw new IOException("该 Emby 服务器未配置电视直播频道");
        LiveCatalog.Catalog cat = new LiveCatalog.Catalog();
        cat.origin = catalogUrl;
        java.util.Map<String, LiveCatalog.Group> groupMap = new java.util.LinkedHashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            org.json.JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            LiveCatalog.Channel ch = new LiveCatalog.Channel();
            ch.id = row.optString("id", "");
            ch.name = row.optString("name", "频道 " + (i + 1));
            ch.logo = row.optString("logo", "");
            String epg = row.optString("epg", "").trim();
            if (!epg.isEmpty()) ch.options.put("epg", epg);
            String num = row.optString("number", "").trim();
            if (!num.isEmpty()) ch.options.put("number", num);
            LiveCatalog.Stream s = new LiveCatalog.Stream();
            s.url = row.optString("url", "");
            s.label = "Emby直连";
            if (s.url.isEmpty()) continue;
            ch.streams.add(s);
            String rawGroup = row.optString("group", "").trim();
            String canon = LiveQualityPolicy.canonicalChannelName(ch.name);
            String grpName =
                    LiveQualityPolicy.standardGroupForChannel(
                            canon, rawGroup.isEmpty() ? "Emby 直播" : rawGroup);
            LiveCatalog.Group grp = groupMap.get(grpName);
            if (grp == null) {
                grp = new LiveCatalog.Group();
                grp.name = grpName;
                groupMap.put(grpName, grp);
            }
            grp.channels.add(ch);
        }
        cat.groups.addAll(groupMap.values());
        if (cat.channelCount() == 0) throw new IOException("未能读取到有效的 Emby 直播频道");
        return cat;
    }

    static LiveCatalog.Catalog loadCatalog(MainActivity a, LiveCatalog.Source source)
            throws Exception {
        return loadCatalog(a, source, false);
    }

    static LiveCatalog.Catalog loadCatalog(
            MainActivity a, LiveCatalog.Source source, boolean forceRefresh) throws Exception {
        return loadCatalogProgressive(a, source, forceRefresh, null);
    }

    /**
     * Progressive two-wave Live TV catalog loader:
     *
     * <ol>
     *   <li>Returns immediately from RAM cache (0 ms) or hydrates GZIP disk snapshot (&lt;40 ms) as
     *       an instant first wave before revalidating over the network.
     *   <li>For merged multi-source lists, delivers Wave 1 as soon as the fastest live source(s)
     *       finish (+650 ms sibling-coalesce window) so one slow/dead subscription never blocks
     *       entry for 8.5 s, and cancels stragglers cleanly at 4.5 s via per-worker {@link
     *       RequestScope}.
     *   <li>Decouples XMLTV EPG downloads completely from interactive channel-list display (applying
     *       warm cached EPG in &lt;1 ms and enriching asynchronously on {@link #EPG_EXECUTOR}).
     * </ol>
     */
    static LiveCatalog.Catalog loadCatalogProgressive(
            final MainActivity a,
            final LiveCatalog.Source source,
            final boolean forceRefresh,
            final CatalogWaveListener waveListener)
            throws Exception {
        if (source == null) throw new IOException("未选择直播源");
        final Cms.Config requestedConfig = a.config;
        final int revision = catalogRevision();
        final List<LiveCatalog.Source> all = rawSourcesFor(a);
        if (!currentChoice(a, source) || !isCurrentCatalogSource(all, source))
            throw new IOException("直播源已更新或停用，请重新选择");
        final String requestedKey = catalogCacheKey(a, source, all);
        requireCurrentCatalogRequest(a, requestedConfig, revision);
        LiveCatalog.Catalog cached = peekCachedCatalog(requestedKey);
        if (!forceRefresh && cached != null) {
            if (waveListener != null) waveListener.onCatalogWave(cached, true);
            return cached;
        }
        Object load = new Object();
        synchronized (CATALOG_CACHE) {
            catalogLoads.put(requestedKey, load);
        }
        try {
            return fetchCatalog(
                    a,
                    source,
                    forceRefresh,
                    waveListener,
                    requestedConfig,
                    revision,
                    all,
                    requestedKey,
                    cached,
                    load);
        } finally {
            synchronized (CATALOG_CACHE) {
                if (catalogLoads.get(requestedKey) == load) catalogLoads.remove(requestedKey);
            }
        }
    }

    private static LiveCatalog.Catalog fetchCatalog(
            MainActivity a,
            LiveCatalog.Source source,
            boolean forceRefresh,
            CatalogWaveListener waveListener,
            Cms.Config requestedConfig,
            int revision,
            List<LiveCatalog.Source> all,
            String requestedKey,
            LiveCatalog.Catalog cached,
            Object load)
            throws Exception {
        // A forced refresh still retains a valid fallback; failure never renews its age.
        LiveCatalog.Catalog diskWave =
                cached != null ? cached : readDiskSnapshot(a, requestedConfig, requestedKey);
        requireCurrentCatalogRequest(a, requestedConfig, revision);
        if (diskWave != null && waveListener != null) {
            waveListener.onCatalogWave(diskWave, false);
            requireCurrentCatalogRequest(a, requestedConfig, revision);
        }
        final String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        final boolean preferHq =
                a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true);
        final boolean hasIpv6 = LiveQualityPolicy.hasGlobalIpv6Connectivity();
        final java.util.Map<String, LiveQualityPolicy.Metrics> metrics =
                LiveQualityPolicy.parseMetrics(
                        a.prefs != null ? a.prefs.getString(Prefs.LIVE_STREAM_METRICS, "") : "");
        try {
            if (LiveQualityPolicy.MERGED_SOURCE_URL.equals(source.url)) {
                final int cap = Math.min(all.size(), 6);
                if (cap == 0) throw new IOException("当前没有可用的直播源");
                final LiveCatalog.Catalog[] results = new LiveCatalog.Catalog[cap];
                final Exception[] firstError = {null};
                final RequestScope[] scopes = new RequestScope[cap];
                final Object monitor = new Object();
                final int[] finishedCount = {0};
                final int[] successCount = {0};
                final long[] firstSuccessAtMs = {0L};

                for (int i = 0; i < cap; i++) {
                    final int idx = i;
                    final LiveCatalog.Source item = all.get(i);
                    final RequestScope workerScope = new RequestScope();
                    scopes[i] = workerScope;
                    Thread worker =
                            new Thread(
                                    () -> {
                                        LiveCatalog.Catalog cat = null;
                                        Exception err = null;
                                        try {
                                            cat =
                                                    workerScope.call(
                                                            () -> {
                                                                LiveCatalog.Source bounded =
                                                                        item.copy();
                                                                bounded.timeoutMs =
                                                                        Math.min(
                                                                                bounded.timeoutMs,
                                                                                4500);
                                                                return loadSingleCatalog(
                                                                        a, bounded);
                                                            });
                                        } catch (Exception ex) {
                                            err = ex;
                                        }
                                        synchronized (monitor) {
                                            if (cat != null && cat.channelCount() > 0) {
                                                results[idx] = cat;
                                                successCount[0]++;
                                                if (firstSuccessAtMs[0] == 0L) {
                                                    firstSuccessAtMs[0] =
                                                            System.nanoTime() / 1000000L;
                                                }
                                            } else if (err != null && firstError[0] == null) {
                                                firstError[0] = err;
                                            }
                                            finishedCount[0]++;
                                            monitor.notifyAll();
                                        }
                                    },
                                    "live-merge-" + i);
                    worker.setDaemon(true);
                    worker.start();
                }

                final long hardDeadlineMs = System.nanoTime() / 1000000L + 4600L;
                boolean emittedFirstWave = false;
                try {
                    while (true) {
                        requireCurrentCatalogRequest(a, requestedConfig, revision);
                        boolean emitWaveNow = false;
                        boolean allDone;
                        synchronized (monitor) {
                            long now = System.nanoTime() / 1000000L;
                            allDone = finishedCount[0] >= cap || now >= hardDeadlineMs;
                            if (!allDone) {
                                if (!emittedFirstWave
                                        && waveListener != null
                                        && diskWave == null
                                        && successCount[0] > 0) {
                                    long sinceFirst = now - firstSuccessAtMs[0];
                                    if (sinceFirst >= 650L) {
                                        emitWaveNow = true;
                                    } else {
                                        long waitMs =
                                                Math.min(650L - sinceFirst, hardDeadlineMs - now);
                                        if (waitMs > 0) {
                                            monitor.wait(waitMs);
                                        }
                                        continue;
                                    }
                                } else {
                                    long waitMs = hardDeadlineMs - now;
                                    if (waitMs > 0) {
                                        monitor.wait(Math.min(waitMs, 400L));
                                    }
                                    continue;
                                }
                            }
                        }
                        if (emitWaveNow && !allDone) {
                            emittedFirstWave = true;
                            List<LiveQualityPolicy.NamedCatalog> partial =
                                    collectNamedCatalogs(all, results, cap, monitor);
                            if (!partial.isEmpty()) {
                                LiveCatalog.Catalog waveCat =
                                        LiveQualityPolicy.mergeCatalogs(
                                                partial, udpxy, hasIpv6, metrics, preferHq);
                                requireCurrentCatalogRequest(a, requestedConfig, revision);
                                waveCat.missingSources = cap - partial.size();
                                applyCachedEpgIfPresent(a, waveCat);
                                waveListener.onCatalogWave(waveCat, false);
                            }
                            continue;
                        }
                        break;
                    }
                } finally {
                    for (RequestScope sc : scopes) {
                        if (sc != null) sc.cancel();
                    }
                }

                List<LiveQualityPolicy.NamedCatalog> loaded =
                        collectNamedCatalogs(all, results, cap, monitor);
                requireCurrentCatalogRequest(a, requestedConfig, revision);
                if (loaded.isEmpty()) {
                    if (firstError[0] != null) throw firstError[0];
                    throw new IOException("未能从任何直播源读取到有效频道");
                }
                LiveCatalog.Catalog merged =
                        LiveQualityPolicy.mergeCatalogs(loaded, udpxy, hasIpv6, metrics, preferHq);
                requireCurrentCatalogRequest(a, requestedConfig, revision);
                LiveEpgService.Guide warmGuide = applyCachedEpgIfPresent(a, merged);
                // A partial merge is usable in this session, never a complete replacement.
                merged.missingSources = cap - loaded.size();
                if (merged.missingSources == 0)
                    storeCatalogCacheAndSnapshot(
                            a, requestedKey, merged, warmGuide, revision, load);
                if (waveListener != null) waveListener.onCatalogWave(merged, true);
                return merged;
            }

            LiveCatalog.Source boundedSingle = source.copy();
            // An explicitly selected list has its own bounded timeout. The shorter
            // parallel merge budget should not interrupt a valid single listing.
            if (!boundedSingle.selectionKey().startsWith("ct_"))
                boundedSingle.timeoutMs = Math.min(boundedSingle.timeoutMs, 6500);
            LiveCatalog.Catalog single = loadSingleCatalog(a, boundedSingle);
            boolean mergeSameName =
                    a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_MERGE_SOURCES, true);
            if (mergeSameName) {
                single =
                        LiveQualityPolicy.mergeChannelsInCatalog(
                                single, udpxy, hasIpv6, metrics, preferHq);
            } else {
                LiveQualityPolicy.rankCatalogInPlace(single, udpxy, hasIpv6, metrics, preferHq);
            }
            requireCurrentCatalogRequest(a, requestedConfig, revision);
            LiveEpgService.Guide warmGuide = applyCachedEpgIfPresent(a, single);
            storeCatalogCacheAndSnapshot(a, requestedKey, single, warmGuide, revision, load);
            if (waveListener != null) waveListener.onCatalogWave(single, true);
            return single;
        } catch (Exception netErr) {
            requireCurrentCatalogRequest(a, requestedConfig, revision);
            if (diskWave != null) {
                LiveCatalog.Trace.fallback(diskWave.channelCount());
                if (waveListener != null) {
                    waveListener.onCatalogWave(diskWave, true);
                    if (forceRefresh) waveListener.onRefreshFailed(netErr);
                }
                return diskWave;
            }
            throw netErr;
        }
    }

    static void onWebsiteSourcesChanged(MainActivity a) {
        CATALOG_REVISION.incrementAndGet();
        if (a.liveSession != null) {
            if (a.liveSession.liveAttempt != 0) a.playbackResolveSerial++;
            a.liveSession.epgRequestToken.incrementAndGet();
            a.liveSession = null;
        }
        LiveEpgService.clearCache();
        MobileLivePage.onWebsiteSourcesChanged(a);
    }

    private static boolean isCurrentCatalogSource(
            List<LiveCatalog.Source> current, LiveCatalog.Source source) {
        if (LiveQualityPolicy.MERGED_SOURCE_URL.equals(source.url)) return current.size() > 1;
        String requested = singleSourceFingerprint(source);
        for (LiveCatalog.Source candidate : current)
            if (requested.equals(singleSourceFingerprint(candidate))
                    && source.options.equals(candidate.options)) return true;
        return false;
    }

    private static void requireCurrentCatalogRequest(
            MainActivity a, Cms.Config config, int revision) throws IOException {
        RequestScope.checkCurrent();
        if (catalogRevision() != revision || a.config != config || !activeSubscription(a, config))
            throw new IOException("直播源已更新或停用，请重新选择");
    }

    private static List<LiveQualityPolicy.NamedCatalog> collectNamedCatalogs(
            List<LiveCatalog.Source> all, LiveCatalog.Catalog[] results, int cap, Object monitor) {
        List<LiveQualityPolicy.NamedCatalog> out = new java.util.ArrayList<>(cap);
        synchronized (monitor) {
            for (int i = 0; i < cap; i++) {
                if (results[i] != null && results[i].channelCount() > 0) {
                    out.add(new LiveQualityPolicy.NamedCatalog(all.get(i).name, results[i]));
                }
            }
        }
        return out;
    }

    private static void storeCatalogCacheAndSnapshot(
            final MainActivity a,
            final String key,
            final LiveCatalog.Catalog catalog,
            final LiveEpgService.Guide guide,
            int revision,
            Object load) {
        final String snapshotJson =
                (a != null && !a.privateMode && catalog != null && catalog.channelCount() > 0)
                        ? LiveCatalog.toSnapshotJson(catalog, SNAPSHOT_MAX_CHANNELS)
                        : "";
        CachedCatalog entry = new CachedCatalog(catalog, guide, System.currentTimeMillis());
        synchronized (CATALOG_CACHE) {
            if (revision != catalogRevision() || catalogLoads.get(key) != load) return;
            CATALOG_CACHE.put(key, entry);
        }
        if (!snapshotJson.isEmpty()) {
            final File target = snapshotFileFor(a, key);
            LIVE_EXECUTOR.execute(
                    () -> writeDiskSnapshotJson(target, snapshotJson, key, entry, revision));
        }
    }

    private static LiveEpgService.Guide applyCachedEpgIfPresent(
            MainActivity a, LiveCatalog.Catalog catalog) {
        if (catalog == null || catalog.channelCount() == 0) return null;
        String userEpg =
                a != null && a.prefs != null ? a.prefs.getString(Prefs.LIVE_EPG_URL, "") : "";
        long now = System.currentTimeMillis();
        for (String url : LiveEpgService.guideUrls(catalog, userEpg)) {
            LiveEpgService.Guide cached = LiveEpgService.peekCached(url, now);
            if (cached == null || cached.isEmpty()) continue;
            LiveEpgService.applyGuideToCatalog(catalog, cached, now);
            if (a != null && a.liveSession != null && a.liveSession.catalog == catalog) {
                a.liveSession.epgGuide = cached;
            }
            return cached;
        }
        return null;
    }

    /**
     * Asynchronously downloads &amp; applies XMLTV EPG metadata on a dedicated single-thread
     * background worker so channel browsing and preview startup are NEVER blocked by EPG servers.
     */
    static void enrichCatalogWithEpgAsync(
            final MainActivity a,
            final LiveCatalog.Source source,
            final LiveCatalog.Catalog catalog,
            final Runnable onUiUpdated) {
        enrichCatalogWithEpgAsync(a, source, catalog, false, onUiUpdated);
    }

    static void enrichCatalogWithEpgAsync(
            final MainActivity a,
            final LiveCatalog.Source source,
            final LiveCatalog.Catalog catalog,
            final boolean explicitRefresh,
            final Runnable onUiUpdated) {
        if (a == null || catalog == null || catalog.channelCount() == 0) return;
        final int revision = catalogRevision();
        final LiveSession current = a.liveSession;
        final LiveSession owner = current != null && current.catalog == catalog ? current : null;
        final long token =
                owner == null
                        ? 0
                        : explicitRefresh
                                ? owner.epgRequestToken.incrementAndGet()
                                : owner.epgRequestToken.get();
        final String userEpg = a.prefs != null ? a.prefs.getString(Prefs.LIVE_EPG_URL, "") : "";
        final List<String> guideUrls = LiveEpgService.guideUrls(catalog, userEpg);
        if (guideUrls.isEmpty()) {
            LiveEpgService.reportMissing(catalog, userEpg);
            return;
        }
        final String epgUrl = guideUrls.get(0);
        long now = System.currentTimeMillis();
        final LiveEpgService.Guide warmGuide =
                explicitRefresh ? null : LiveEpgService.peekCached(epgUrl, now);
        if (warmGuide != null && (!warmGuide.isEmpty() || guideUrls.size() == 1)) {
            LiveCatalog.Trace.guide(
                    LiveCatalog.Trace.GuideState.CACHE,
                    guideUrls.size(),
                    0,
                    0,
                    warmGuide.channelCount(),
                    0,
                    0,
                    0);
            if (!warmGuide.isEmpty()) {
                Runnable applyWarm =
                        () ->
                                publishCatalogGuide(
                                        a,
                                        source,
                                        catalog,
                                        warmGuide,
                                        revision,
                                        owner,
                                        token,
                                        onUiUpdated);
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                    applyWarm.run();
                else a.ui.post(applyWarm);
            }
            return;
        }
        if (!explicitRefresh
                && guideUrls.size() == 1
                && LiveEpgService.isRecentlyFailed(epgUrl, now)) {
            return;
        }
        EPG_EXECUTOR.execute(
                () -> {
                    try {
                        if (revision != catalogRevision()) return;
                        long fetchNow = System.currentTimeMillis();
                        final LiveEpgService.Guide guide =
                                LiveEpgService.loadGuide(
                                        guideUrls, null, explicitRefresh, true, fetchNow);
                        if (guide == null
                                || guide.isEmpty()
                                || a.isFinishing()
                                || revision != catalogRevision()) return;
                        a.ui.post(
                                () ->
                                        publishCatalogGuide(
                                                a,
                                                source,
                                                catalog,
                                                guide,
                                                revision,
                                                owner,
                                                token,
                                                onUiUpdated));
                    } catch (Exception failure) {
                        // A silent prewarm must not show a toast for a different screen or source.
                        if (!explicitRefresh || revision != catalogRevision()) return;
                        String notice = LiveEpgService.failureMessage(failure);
                        a.ui.post(
                                () -> {
                                    if (!a.isFinishing()
                                            && revision == catalogRevision()
                                            && owner != null
                                            && a.liveSession == owner
                                            && owner.catalog == catalog
                                            && token == owner.epgRequestToken.get())
                                        a.toast(notice);
                                });
                    }
                });
    }

    // Check ownership before updating the shared channel rows as well as the session guide.
    static void publishCatalogGuide(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Catalog catalog,
            LiveEpgService.Guide guide,
            int revision,
            LiveSession owner,
            long token,
            Runnable onUiUpdated) {
        if (a.isFinishing() || revision != catalogRevision()) return;
        if (owner != null) {
            if (a.liveSession != owner
                    || owner.catalog != catalog
                    || token != owner.epgRequestToken.get()) return;
            owner.epgGuide = guide;
        } else if (a.liveSession != null && a.liveSession.catalog == catalog) {
            // The screen has taken over a startup prewarm and owns its own lookup.
            return;
        }
        if (source != null) {
            String key = catalogCacheKey(a, source);
            synchronized (CATALOG_CACHE) {
                CachedCatalog hit = CATALOG_CACHE.get(key);
                if (hit != null && hit.catalog == catalog) hit.guide = guide;
            }
        }
        LiveEpgService.applyGuideToCatalog(catalog, guide, System.currentTimeMillis());
        if (onUiUpdated != null) onUiUpdated.run();
    }

    /**
     * Quietly pre-warms the default/remembered Live TV catalog on idle after startup so tapping the
     * {@code 直播} tab renders channels in 0 ms from warm RAM.
     */
    static void prewarmDefaultCatalogAsync(final MainActivity a) {
        if (a == null || a.privateMode || a.isFinishing()) return;
        final List<LiveCatalog.Source> sources = sourcesFor(a);
        if (sources.isEmpty()) return;
        String lastUrl =
                a.prefs != null
                        ? channelPreferences(a).getString(Prefs.LIVE_LAST_SOURCE_URL, "")
                        : "";
        int index = LiveCatalog.findSourceIndex(sources, lastUrl);
        LiveCatalog.Source chosen = sources.get(Math.max(index, 0));
        if (peekCachedCatalog(a, chosen) != null) return;
        if (!PREWARM_IN_FLIGHT.compareAndSet(false, true)) return;
        final LiveCatalog.Source target = chosen;
        LIVE_EXECUTOR.execute(
                () -> {
                    try {
                        if (a.isFinishing() || a.privateMode) return;
                        File snap = snapshotFileFor(a, catalogCacheKey(a, target));
                        long now = System.currentTimeMillis();
                        if (snap != null
                                && snap.isFile()
                                && (now - snap.lastModified()) <= PREWARM_DISK_FRESH_MS) {
                            LiveCatalog.Catalog fromDisk = readDiskSnapshot(a, target);
                            if (fromDisk != null) return;
                        }
                        LiveCatalog.Catalog loaded = loadCatalogProgressive(a, target, false, null);
                        enrichCatalogWithEpgAsync(a, target, loaded, null);
                    } catch (Exception ignored) {
                    } finally {
                        PREWARM_IN_FLIGHT.set(false);
                    }
                });
    }

    /**
     * Resolves an inline preview-playable stream for {@link MobileLivePage}, rewriting {@code
     * rtp://}/{@code udp://} multicast URLs through {@code udpxy} when configured or falling back
     * to a unicast HTTP sibling stream instead of stalling ExoPlayer on raw multicast.
     */
    static PreviewTarget resolvePreviewStream(
            MainActivity a, LiveCatalog.Channel channel, LiveCatalog.Stream preferred) {
        if (channel == null || channel.streams == null || channel.streams.isEmpty()) {
            return null;
        }
        String udpxy =
                a != null && a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        if (a != null && a.config != null) {
            try {
                a.ensureProxy(a.config);
            } catch (Exception ignored) {
            }
        }
        LiveCatalog.Stream chosen = preferred != null ? preferred : channel.streams.get(0);
        if (!isDirectExoLiveUrl(chosen.url)) {
            for (LiveCatalog.Stream candidate : channel.streams) {
                if (candidate != null && isDirectExoLiveUrl(candidate.url)) {
                    chosen = candidate;
                    break;
                }
            }
        }
        String effectiveUrl = LiveQualityPolicy.rewriteMulticastUrl(chosen.url, udpxy);
        if (LiveQualityPolicy.isMulticastUrl(effectiveUrl)) {
            LiveCatalog.Stream embyFallback = null;
            for (LiveCatalog.Stream cand : channel.streams) {
                if (cand == null) continue;
                String rw = LiveQualityPolicy.rewriteMulticastUrl(cand.url, udpxy);
                if (!rw.isEmpty()
                        && !LiveQualityPolicy.isMulticastUrl(rw)
                        && isDirectExoLiveUrl(rw)) {
                    if (LiveQualityPolicy.isEmbyLiveUrl(rw)) {
                        if (embyFallback == null) embyFallback = cand;
                        continue;
                    }
                    return new PreviewTarget(cand, LocalProxy.rewrite(rw), false);
                }
            }
            if (embyFallback != null) {
                return new PreviewTarget(embyFallback, "", false);
            }
            return new PreviewTarget(chosen, "", true);
        }
        if (LiveQualityPolicy.isEmbyLiveUrl(effectiveUrl)) {
            // Emby Live TV requires openStream POST handshake in fullscreen PlaybackController;
            // skip raw mmemby:// scheme in lightweight inline MoviePlayer preview.
            return new PreviewTarget(chosen, "", false);
        }
        return new PreviewTarget(chosen, LocalProxy.rewrite(effectiveUrl), false);
    }

    static void liveChannels(
            MainActivity a, LiveCatalog.Source source, LiveCatalog.Group group, int page) {
        a.renderPage(group.name, "LIVE CHANNELS");
        int pageSize = 40;
        int start = page * pageSize, end = Math.min(group.channels.size(), start + pageSize);
        int cols = 4;
        LinearLayout row = null;
        for (int i = start; i < end; i++) {
            int offset = i - start;
            if (offset % cols == 0) {
                row = a.row();
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = a.dp(10);
                a.body.addView(row, rlp);
            }
            LiveCatalog.Channel channel = group.channels.get(i);
            String epg = channel.options.get("epg");
            String label =
                    channel.streams.size() > 1
                            ? channel.name + "  ·  " + channel.streams.size() + "源"
                            : channel.name;
            if (epg != null && !epg.trim().isEmpty()) {
                String shortEpg = epg.trim();
                if (shortEpg.length() > 14) shortEpg = shortEpg.substring(0, 14) + "…";
                label = label + "\n" + shortEpg;
            }
            TextView btn =
                    a.button(
                            label,
                            "channel:" + i,
                            () -> {
                                if (channel.streams.size() == 1)
                                    playLive(a, source, channel, channel.streams.get(0));
                                else {
                                    String[] names = streamLabelsFor(a, channel);
                                    new AppDialog.Builder(a)
                                            .setTitle(channel.name)
                                            .setItems(
                                                    names,
                                                    (dialog, n) ->
                                                            playLive(
                                                                    a,
                                                                    source,
                                                                    channel,
                                                                    channel.streams.get(n)))
                                            .show();
                                }
                            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (offset % cols != cols - 1) blp.rightMargin = a.dp(10);
            row.addView(btn, blp);
        }
        LinearLayout pages = a.row();
        if (page > 0)
            a.addButton(
                    pages,
                    a.button(
                            "上一页",
                            "previous",
                            () ->
                                    a.open(
                                            new MainActivity.Screen(
                                                    () -> liveChannels(a, source, group, page - 1)),
                                            true)));
        if (end < group.channels.size())
            a.addButton(
                    pages,
                    a.button(
                            "下一页",
                            "next",
                            () ->
                                    a.open(
                                            new MainActivity.Screen(
                                                    () -> liveChannels(a, source, group, page + 1)),
                                            true)));
        a.body.addView(pages);
    }

    private static boolean isPlayableLiveUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        String u = rawUrl.trim();
        if (u.regionMatches(true, 0, "webview://", 0, 10)) return true;
        if (LiveQualityPolicy.isEmbyLiveUrl(u)) return true;
        return Cms.isMedia(LocalProxy.rewrite(u));
    }

    private static boolean isDirectExoLiveUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        if (LiveQualityPolicy.isEmbyLiveUrl(rawUrl)) return true;
        String rewritten = LocalProxy.rewrite(rawUrl.trim());
        if (rewritten == null) return false;
        String lower = rewritten.trim().toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("rtsp://")
                || lower.startsWith("rtsps://")
                || lower.startsWith("udp://")
                || lower.startsWith("rtp://");
    }

    private static int resolveLivePlayerType(
            LiveCatalog.Source source, LiveCatalog.Channel channel, LiveCatalog.Stream stream) {
        String[] candidates =
                new String[] {
                    stream != null ? stream.options.get("playerType") : null,
                    channel != null ? channel.options.get("playerType") : null,
                    source != null ? source.options.get("playerType") : null
                };
        for (String val : candidates) {
            if (val != null && !val.trim().isEmpty()) {
                try {
                    return Integer.parseInt(val.trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return 0;
    }

    static void playFromCatalog(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream,
            TvSearchContext context) {
        if (!context.matches(a.config, a.privateMode, a.engineEpoch)) {
            a.notice("来源已更改，请重新打开直播。");
            return;
        }
        if (stream == null || !channel.streams.contains(stream)) {
            a.notice("所选线路不在当前频道中。");
            return;
        }
        try {
            a.liveSession = LiveSession.forChannel(source, catalog, channel);
        } catch (IllegalArgumentException invalid) {
            a.notice("频道列表已失效，请返回后重试。");
            return;
        }
        playLive(a, source, channel, stream);
    }

    static void playLive(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream) {
        LiveSession session = a.liveSession;
        if (session == null
                || session.source != source
                || channel == null
                || !currentChoice(a, source)
                || !session.channels.contains(channel)
                || !channel.streams.contains(stream)) {
            releaseUnusedPendingLiveHandoff(a);
            return;
        }
        MobileFloatingMiniPlayer.closeIfActive(a, true);
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        boolean preferHq = a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true);
        if (a.config != null) {
            try {
                a.ensureProxy(a.config);
            } catch (Exception ignored) {
            }
        }
        LiveCatalog.Stream chosen = stream;
        if (!isDirectExoLiveUrl(chosen.url)) {
            for (LiveCatalog.Stream candidate : channel.streams) {
                if (isDirectExoLiveUrl(candidate.url)) {
                    chosen = candidate;
                    break;
                }
            }
            if (chosen == null || !isPlayableLiveUrl(chosen.url)) {
                for (LiveCatalog.Stream candidate : channel.streams) {
                    if (isPlayableLiveUrl(candidate.url)) {
                        chosen = candidate;
                        break;
                    }
                }
            }
            if (chosen == null) chosen = channel.streams.get(0);
        }

        String effectiveUrl = LiveQualityPolicy.rewriteMulticastUrl(chosen.url, udpxy);
        if (LiveQualityPolicy.isMulticastUrl(effectiveUrl)) {
            LiveCatalog.Stream fallback = null;
            if (channel.streams.indexOf(chosen) == 0) {
                for (LiveCatalog.Stream cand : channel.streams) {
                    String rw = LiveQualityPolicy.rewriteMulticastUrl(cand.url, udpxy);
                    if (!rw.isEmpty() && !LiveQualityPolicy.isMulticastUrl(rw)) {
                        fallback = cand;
                        effectiveUrl = rw;
                        break;
                    }
                }
            }
            if (fallback != null) {
                chosen = fallback;
            } else {
                releaseUnusedPendingLiveHandoff(a);
                a.toast("此频道为运营商组播源，请在设置或直播管理中配置路由器 udpxy 网关地址");
                return;
            }
        }

        // Do not change the active channel or durable memory when no line passed validation.
        session.beginTune(++a.playbackResolveSerial, channel, chosen);
        a.activeLine = null;
        a.activeEpisode = null;
        a.resumeAt = 0;
        String resolvedUrl =
                LiveQualityPolicy.isEmbyLiveUrl(effectiveUrl)
                        ? effectiveUrl
                        : LocalProxy.rewrite(effectiveUrl);
        Cms.Site site = new Cms.Site();
        site.key = "live";
        CloudTvManagedSites.rememberLive(a, site);
        site.name = source.name;
        site.api = resolvedUrl;
        site.type = 1;
        site.playUrl = "";
        site.headers.putAll(chosen.headers);
        Cms.Video video = new Cms.Video();
        video.title = channel.name;
        Cms.Episode ep = new Cms.Episode();
        ep.name =
                chosen.label != null && !chosen.label.trim().isEmpty() ? chosen.label.trim() : "直播";
        ep.url = resolvedUrl;
        ep.headers.putAll(chosen.headers);
        try {
            ep.media.put("live", true);
            ep.media.put("_liveAttemptId", session.liveAttempt);
            ep.media.put("livePreferHighQuality", preferHq);
            int playerType = resolveLivePlayerType(source, channel, chosen);
            if (playerType > 0) {
                ep.media.put("playerType", playerType);
            }
            String kodiMime = LiveQualityPolicy.mimeFromKodiProps(chosen.options);
            if (!kodiMime.isEmpty()) ep.media.put("mimeType", kodiMime);
            org.json.JSONObject kodiDrm = LiveQualityPolicy.buildDrmFromKodiProps(chosen.options);
            if (kodiDrm != null) ep.media.put("drm", kodiDrm);
            if (channel.streams.size() > 1) {
                String[] displayLabels = streamLabelsFor(a, channel);
                org.json.JSONArray qualities = new org.json.JSONArray();
                int activeQualityIdx = 0;
                for (int i = 0; i < channel.streams.size(); i++) {
                    LiveCatalog.Stream cand = channel.streams.get(i);
                    String candUrl = LiveQualityPolicy.rewriteMulticastUrl(cand.url, udpxy);
                    if (candUrl.isEmpty()
                            || LiveQualityPolicy.isMulticastUrl(candUrl)
                            || candUrl.regionMatches(true, 0, "webview://", 0, 10)) continue;
                    if (!isDirectExoLiveUrl(candUrl)) continue;
                    if (cand == chosen) activeQualityIdx = qualities.length();
                    org.json.JSONObject qObj = new org.json.JSONObject();
                    qObj.put("_liveStreamIndex", i);
                    qObj.put("name", i < displayLabels.length ? displayLabels[i] : "线路 " + (i + 1));
                    qObj.put(
                            "url",
                            LiveQualityPolicy.isEmbyLiveUrl(candUrl)
                                    ? candUrl
                                    : LocalProxy.rewrite(candUrl));
                    if (!cand.headers.isEmpty()) {
                        qObj.put("headers", new org.json.JSONObject(cand.headers));
                    }
                    String cMime = LiveQualityPolicy.mimeFromKodiProps(cand.options);
                    if (!cMime.isEmpty()) qObj.put("mimeType", cMime);
                    org.json.JSONObject cDrm =
                            LiveQualityPolicy.buildDrmFromKodiProps(cand.options);
                    if (cDrm != null) qObj.put("drm", cDrm);
                    qualities.put(qObj);
                }
                if (qualities.length() > 1) {
                    ep.media.put("qualities", qualities);
                    ep.media.put("_qualityIdx", activeQualityIdx);
                }
            }
        } catch (Exception ignored) {
        }
        if (resolvedUrl != null && resolvedUrl.regionMatches(true, 0, "webview://", 0, 10)) {
            releaseUnusedPendingLiveHandoff(a);
            ep.url = resolvedUrl.substring(10).trim();
            site.api = ep.url;
            PlaybackController.resolveWebPage(a, site, video, ep, "");
            return;
        }
        if (LiveQualityPolicy.isEmbyLiveUrl(resolvedUrl)) {
            releaseUnusedPendingLiveHandoff(a);
            playEmbyLiveAsync(a, site, video, ep, resolvedUrl);
            return;
        }
        openLivePlayerScreen(a, site, video, ep);
    }

    private static void releaseUnusedPendingLiveHandoff(MainActivity a) {
        if (a == null || a.pendingLiveHandoff == null) return;
        PlaybackController.LivePlayerHandoff stale = a.pendingLiveHandoff;
        a.pendingLiveHandoff = null;
        try {
            if (stale.player != null) stale.player.release();
        } catch (Throwable ignored) {
        }
        if (stale.retainedSurface != null) {
            stale.retainedSurface.releaseIfUnconsumed();
        }
    }

    static void openLivePlayerScreen(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode ep) {
        if (a.current != null && a.current.player) {
            if (!Cms.isMedia(ep.url)) {
                PlaybackController.openPlayer(a, site, video, ep);
                return;
            }
            MainActivity.Screen next =
                    new MainActivity.Screen(
                            () -> PlaybackController.playerPage(a, site, video, ep));
            next.player = true;
            a.current = next;
            next.render.run();
        } else a.openPlayer(site, video, ep);
    }

    static boolean ownsLiveAttempt(MainActivity a, Cms.Episode episode) {
        LiveSession session = a.liveSession;
        return session != null
                && currentChoice(a, session.source)
                && session.liveAttempt != 0
                && session.activeChannel() != null
                && episode != null
                && episode.media.optBoolean("live")
                && !episode.media.optBoolean("catchupReplay")
                && episode.media.optInt("_liveAttemptId") == session.liveAttempt;
    }

    static boolean rememberPreparedLive(MainActivity a, Cms.Episode episode, int preparedLine) {
        if (!ownsLiveAttempt(a, episode) || a.privateMode || a.prefs == null) return false;
        LiveSession session = a.liveSession;
        LiveCatalog.Channel channel = session.activeChannel();
        if (preparedLine != session.currentStreamIndex
                || preparedLine < 0
                || preparedLine >= channel.streams.size()) return false;
        LiveCatalog.Stream stream = channel.streams.get(preparedLine);
        if (!session.currentStreamUrl.equals(stream.url)) return false;
        int group = session.findGroupIndexForChannel(channel);
        if (group < 0) return false;
        MobileLivePage.saveLastChannel(
                a, session.source, session.catalog.groups.get(group), group, channel, stream);
        return true;
    }

    static void playEmbyLiveAsync(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode ep, String embyLiveUrl) {
        final String acct = MobileEmbyLibrary.parseLiveAccount(embyLiveUrl);
        if (acct.isEmpty()) {
            if (PlaybackController.tryAdvanceQualityOrLiveStream(
                    a, a.generation, a.fullscreenPlaybackSession, site, video, ep)) {
                return;
            }
            a.toast("Emby 直播频道账户无效");
            return;
        }
        final int ticket = a.generation;
        final int resolveSerial = ++a.playbackResolveSerial;
        if (a.playStatus != null && a.current != null && a.current.player) {
            a.playStatus.setText("正在打开 Emby 直播流…");
        } else {
            a.toast("正在打开 Emby 直播流…");
        }
        a.worker.execute(
                () -> {
                    try {
                        MobileEmbyLibrary lib =
                                MobileEmbyAccounts.open(a, MobileEmbyLibrary.PREFIX + acct);
                        org.json.JSONObject resolved = lib.resolveLiveChannel(embyLiveUrl, false);
                        String streamUrl = resolved.optString("url", "").trim();
                        if (streamUrl.isEmpty()) {
                            throw new IOException("Emby 未返回直播流地址");
                        }
                        org.json.JSONObject embySession = resolved.optJSONObject("embySession");
                        org.json.JSONObject headerObj = resolved.optJSONObject("header");
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || ticket != a.generation
                                            || resolveSerial != a.playbackResolveSerial
                                            || !ownsLiveAttempt(a, ep)) {
                                        if (embySession != null) {
                                            try {
                                                lib.track(embySession).stop(0);
                                            } catch (Exception ignored) {
                                            }
                                        }
                                        return;
                                    }
                                    site.api = MobileEmbyLibrary.PREFIX + acct;
                                    ep.url = streamUrl;
                                    ep.headers.clear();
                                    if (headerObj != null) {
                                        java.util.Iterator<String> keys = headerObj.keys();
                                        while (keys.hasNext()) {
                                            String k = keys.next();
                                            String val = headerObj.optString(k, "");
                                            if (!val.isEmpty()) ep.headers.put(k, val);
                                        }
                                    }
                                    site.headers.clear();
                                    site.headers.putAll(ep.headers);
                                    try {
                                        if (embySession != null) {
                                            ep.media.put("embySession", embySession);
                                        } else {
                                            ep.media.remove("embySession");
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    openLivePlayerScreen(a, site, video, ep);
                                });
                    } catch (Exception ex) {
                        AppLog.w("LiveController", "resolve Emby live failed", ex);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || ticket != a.generation
                                            || resolveSerial != a.playbackResolveSerial
                                            || !ownsLiveAttempt(a, ep)) return;
                                    if (!PlaybackController.tryAdvanceQualityOrLiveStream(
                                            a, ticket, site, video, ep)) {
                                        a.toast("Emby 直播打开失败：" + a.message(ex));
                                    }
                                });
                    }
                });
    }

    static boolean isLive(MainActivity a) {
        return a.playbackControls != null && "live".equals(a.playbackControls.site.key);
    }

    static boolean liveStep(MainActivity a, int direction) {
        if (a.liveSession == null || a.liveSession.channels.isEmpty()) return false;
        tuneLive(a, a.liveSession.step(direction), 0);
        return true;
    }

    static void tuneLive(MainActivity a, int index, int stream) {
        if (a.liveSession == null || index < 0 || index >= a.liveSession.channels.size()) return;
        LiveCatalog.Channel channel = a.liveSession.channels.get(index);
        if (stream < 0 || stream >= channel.streams.size()) return;
        playLive(a, a.liveSession.source, channel, channel.streams.get(stream));
    }

    static boolean isCurrentLiveChoice(
            LiveSession owner, LiveCatalog.Channel selected, LiveSession current) {
        return owner != null
                && owner == current
                && selected != null
                && owner.activeChannel() == selected;
    }

    static void chooseLiveChannel(MainActivity a) {
        LiveSession session = a.liveSession;
        PlaybackControls controls = a.playbackControls;
        if (session == null || controls == null) return;
        LiveCatalog.Channel current = session.activeChannel();
        String[] labels = new String[session.channels.size()];
        for (int i = 0; i < labels.length; i++)
            labels[i] = (i + 1) + " · " + session.channels.get(i).name;
        controls.choose(
                "选择频道",
                labels,
                session.index,
                i -> {
                    if (a.playbackControls == controls
                            && isCurrentLiveChoice(session, current, a.liveSession))
                        tuneLive(a, i, 0);
                });
    }

    static void chooseLiveStream(MainActivity a) {
        LiveSession session = a.liveSession;
        PlaybackControls controls = a.playbackControls;
        if (session == null || session.activeChannel() == null || controls == null) return;
        LiveCatalog.Channel channel = session.activeChannel();
        String[] streams = streamLabelsFor(a, channel);
        String[] labels = java.util.Arrays.copyOf(streams, streams.length + 1);
        labels[streams.length] = "节目单与回看";
        controls.choose(
                "直播线路与节目单",
                labels,
                -1,
                i -> {
                    if (a.playbackControls != controls
                            || !isCurrentLiveChoice(session, channel, a.liveSession)) return;
                    if (i == streams.length) showEpgAndCatchupDialog(a);
                    else tuneLive(a, session.index, i);
                });
    }

    static boolean isCurrentEpgRequest(
            LiveSession requestedSession,
            LiveCatalog.Channel requestedChannel,
            int requestedGeneration,
            long requestedToken,
            LiveSession currentSession,
            int currentGeneration) {
        return isCurrentLiveChoice(requestedSession, requestedChannel, currentSession)
                && requestedGeneration == currentGeneration
                && requestedToken == currentSession.epgRequestToken.get();
    }

    static void showEpgAndCatchupDialog(MainActivity a) {
        showEpgAndCatchupDialog(a, false);
    }

    private static void showEpgAndCatchupDialog(MainActivity a, boolean refresh) {
        if (a == null) return;
        final LiveSession session = a.liveSession;
        // Every new action supersedes earlier downloads, including synchronous cache/empty cases.
        final long requestToken = session != null ? session.epgRequestToken.incrementAndGet() : 0L;
        if (session == null || session.activeChannel() == null) {
            a.toast("当前没有可查询节目单的直播频道");
            return;
        }
        final LiveCatalog.Channel channel = session.activeChannel();
        final int ticket = a.generation;
        final int revision = catalogRevision();
        final PlaybackControls controls = a.playbackControls;
        final String userEpg = a.prefs != null ? a.prefs.getString(Prefs.LIVE_EPG_URL, "") : "";
        final List<String> guideUrls = LiveEpgService.guideUrls(session.catalog, userEpg);
        if (!refresh && LiveEpgService.covers(session.epgGuide, channel)) {
            presentEpgDialog(a, channel, session.epgGuide, "");
            return;
        }
        if (guideUrls.isEmpty()) {
            LiveEpgService.reportMissing(session.catalog, userEpg);
            String inlineEpg = channel.options.get("epg");
            if (inlineEpg != null && !inlineEpg.trim().isEmpty()) {
                a.toast("当前正在播出：" + inlineEpg.trim());
            } else {
                a.toast("当前直播源未提供可用的 XMLTV 节目单，可在设置中配置");
            }
            return;
        }
        a.toast("正在加载节目单…");
        a.worker.execute(
                () -> {
                    try {
                        if (revision != catalogRevision()
                                || !isCurrentEpgRequest(
                                        session,
                                        channel,
                                        ticket,
                                        requestToken,
                                        a.liveSession,
                                        a.generation)) return;
                        final LiveEpgService.Guide guide =
                                LiveEpgService.loadGuide(
                                        guideUrls,
                                        channel,
                                        refresh,
                                        false,
                                        System.currentTimeMillis());
                        if (!isCurrentEpgRequest(
                                session,
                                channel,
                                ticket,
                                requestToken,
                                a.liveSession,
                                a.generation)) return;
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || revision != catalogRevision()
                                            || !isCurrentEpgRequest(
                                                    session,
                                                    channel,
                                                    ticket,
                                                    requestToken,
                                                    a.liveSession,
                                                    a.generation)
                                            || controls == null
                                            || a.playbackControls != controls
                                            || controls.dialogOpen) return;
                                    // Only commit on the UI thread after rechecking the target.
                                    // A source/channel switch may happen while this callback waits.
                                    if (LiveEpgService.covers(guide, channel))
                                        session.epgGuide = guide;
                                    if (guide != session.epgGuide
                                            && LiveEpgService.covers(session.epgGuide, channel)) {
                                        presentEpgDialog(
                                                a, channel, session.epgGuide, "未获取到本台节目，已保留原节目单");
                                    } else presentEpgDialog(a, channel, guide, "");
                                });
                    } catch (Exception ex) {
                        if (!isCurrentEpgRequest(
                                session,
                                channel,
                                ticket,
                                requestToken,
                                a.liveSession,
                                a.generation)) return;
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || revision != catalogRevision()
                                            || !isCurrentEpgRequest(
                                                    session,
                                                    channel,
                                                    ticket,
                                                    requestToken,
                                                    a.liveSession,
                                                    a.generation)
                                            || controls == null
                                            || a.playbackControls != controls
                                            || controls.dialogOpen) return;
                                    String label = LiveEpgService.failureMessage(ex);
                                    if (LiveEpgService.covers(session.epgGuide, channel)) {
                                        presentEpgDialog(
                                                a, channel, session.epgGuide, label + "。已保留原节目单");
                                        return;
                                    }
                                    controls.showBubble(
                                            "节目单",
                                            new String[] {"刷新节目单"},
                                            -1,
                                            idx -> {
                                                if (idx == 0
                                                        && a.playbackControls == controls
                                                        && revision == catalogRevision()
                                                        && isCurrentEpgRequest(
                                                                session,
                                                                channel,
                                                                ticket,
                                                                requestToken,
                                                                a.liveSession,
                                                                a.generation))
                                                    showEpgAndCatchupDialog(a, true);
                                            },
                                            label);
                                });
                    }
                });
    }

    private static void presentEpgDialog(
            MainActivity a,
            LiveCatalog.Channel channel,
            LiveEpgService.Guide guide,
            String notice) {
        if (a.isFinishing() || a.playbackControls == null || a.liveSession == null) return;
        long nowMs = System.currentTimeMillis();
        String tvgName = channel.options.get("tvg-name");
        LiveEpgService.Program current =
                guide.currentProgram(channel.id, tvgName, channel.name, nowMs);
        List<LiveEpgService.Program> upcoming =
                guide.upcomingPrograms(channel.id, tvgName, channel.name, nowMs, 6);
        boolean canCatchup = LiveEpgService.supportsCatchup(channel);
        int days = LiveEpgService.catchupDays(channel);
        List<LiveEpgService.Program> past =
                guide.pastPrograms(channel.id, tvgName, channel.name, nowMs, days);
        if (past.size() > 24) past = past.subList(0, 24);

        List<String> labels = new java.util.ArrayList<>();
        final List<LiveEpgService.Program> actionPrograms = new java.util.ArrayList<>();
        labels.add("返回实时直播 · " + channel.name);
        actionPrograms.add(null);
        if (current != null) {
            labels.add("正在播出 · " + current.timeRangeLabel() + "  " + current.title);
            actionPrograms.add(null);
        }
        for (LiveEpgService.Program p : upcoming) {
            labels.add("预告 · " + p.timeRangeLabel() + "  " + p.title);
            actionPrograms.add(null);
        }
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        for (LiveEpgService.Program p : past) {
            boolean available =
                    canCatchup
                            && LiveEpgService.resolveReplay(
                                            channel,
                                            a.liveSession.currentStreamIndex,
                                            udpxy,
                                            p,
                                            nowMs)
                                    != null;
            labels.add((available ? "回看 · " : "已播 · ") + p.dayAndTimeLabel() + "  " + p.title);
            actionPrograms.add(available ? p : null);
        }
        if (labels.size() == 1) {
            labels.add(guide.isEmpty() ? guide.emptyNotice() : "节目单中没有匹配的频道或时段");
            actionPrograms.add(null);
        }
        final int refreshIndex = notice.isEmpty() ? labels.size() : 1;
        labels.add(refreshIndex, "刷新节目单");
        actionPrograms.add(refreshIndex, null);
        LiveSession session = a.liveSession;
        PlaybackControls controls = a.playbackControls;
        int revision = catalogRevision();
        long token = session.epgRequestToken.get();
        controls.showBubble(
                channel.name + (canCatchup ? " · 节目单与回看" : " · 节目单"),
                labels.toArray(new String[0]),
                !notice.isEmpty() ? refreshIndex : current != null ? 1 : 0,
                idx -> {
                    if (a.playbackControls != controls
                            || revision != catalogRevision()
                            || token != session.epgRequestToken.get()
                            || !isCurrentLiveChoice(session, channel, a.liveSession)) return;
                    if (idx == refreshIndex) {
                        showEpgAndCatchupDialog(a, true);
                        return;
                    }
                    if (idx == 0) {
                        tuneLive(a, session.index, session.currentStreamIndex);
                        return;
                    }
                    LiveEpgService.Program chosen =
                            idx >= 0 && idx < actionPrograms.size()
                                    ? actionPrograms.get(idx)
                                    : null;
                    if (chosen == null) return;
                    playCatchupProgram(a, channel, chosen);
                },
                notice);
    }

    private static void playCatchupProgram(
            MainActivity a, LiveCatalog.Channel channel, LiveEpgService.Program program) {
        LiveSession session = a.liveSession;
        if (session == null || session.activeChannel() != channel) return;
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        LiveEpgService.Replay replay =
                LiveEpgService.resolveReplay(
                        channel,
                        session.currentStreamIndex,
                        udpxy,
                        program,
                        System.currentTimeMillis());
        if (replay == null) {
            a.toast("当前频道没有支持该节目回看的线路");
            return;
        }
        String catchupUrl = replay.url;
        LiveCatalog.Stream stream = replay.stream;
        a.playbackResolveSerial++;
        session.liveAttempt = 0;
        session.epgRequestToken.incrementAndGet();
        Cms.Site site = new Cms.Site();
        site.key = "live";
        CloudTvManagedSites.rememberLive(a, site);
        site.name = "回看";
        site.api = catchupUrl;
        site.type = 1;
        site.headers.putAll(stream.headers);
        Cms.Video video = new Cms.Video();
        video.title = channel.name + " · 回看：" + program.title;
        Cms.Episode ep = new Cms.Episode();
        ep.name = program.title;
        ep.url = catchupUrl;
        ep.headers.putAll(stream.headers);
        try {
            ep.media.put("live", false);
            ep.media.put("catchupReplay", true);
        } catch (Exception ignored) {
        }
        a.resumeAt = 0;
        openLivePlayerScreen(a, site, video, ep);
    }

    static void clearLiveNumber(MainActivity a) {
        a.ui.removeCallbacks(a.tuneLiveNumber);
        if (a.liveSession != null) a.liveSession.clear();
        if (a.root != null) {
            View old = a.root.findViewWithTag("live-number");
            if (old != null) a.root.removeView(old);
        }
    }

    static void commitLiveNumber(MainActivity a) {
        if (!isLive(a) || a.liveSession == null) {
            clearLiveNumber(a);
            return;
        }
        int index = a.liveSession.selectedNumber();
        clearLiveNumber(a);
        if (index >= 0) tuneLive(a, index, 0);
        else a.toast("没有这个频道号");
    }

    static boolean liveKey(MainActivity a, KeyEvent event) {
        if (!isLive(a) || a.miniMode || a.liveSession == null || a.playbackControls.dialogOpen)
            return false;
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        int digit =
                key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9
                        ? key - KeyEvent.KEYCODE_0
                        : key >= KeyEvent.KEYCODE_NUMPAD_0 && key <= KeyEvent.KEYCODE_NUMPAD_9
                                ? key - KeyEvent.KEYCODE_NUMPAD_0
                                : -1;
        if (digit >= 0) {
            if (down && event.getRepeatCount() == 0) {
                a.liveSession.digit(digit);
                TextView label = (TextView) a.root.findViewWithTag("live-number");
                if (label == null) {
                    label = a.text("", 30, MainActivity.WHITE);
                    label.setTag("live-number");
                    label.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
                    label.setBackground(a.bg(0xee25252b, 18));
                    FrameLayout.LayoutParams size =
                            new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
                    size.setMargins(0, a.dp(30), a.dp(40), 0);
                    a.root.addView(label, size);
                }
                label.setText(a.liveSession.digits);
                a.ui.removeCallbacks(a.tuneLiveNumber);
                a.ui.postDelayed(a.tuneLiveNumber, 1200);
            }
            return true;
        }
        if (!a.liveSession.digits.isEmpty()
                && (key == KeyEvent.KEYCODE_DPAD_CENTER
                        || key == KeyEvent.KEYCODE_ENTER
                        || key == KeyEvent.KEYCODE_BACK)) {
            if (down && event.getRepeatCount() == 0) {
                if (key == KeyEvent.KEYCODE_BACK) clearLiveNumber(a);
                else commitLiveNumber(a);
            }
            return true;
        }
        boolean up =
                key == KeyEvent.KEYCODE_CHANNEL_UP
                        || !a.controlsVisible && key == KeyEvent.KEYCODE_DPAD_UP;
        boolean lower =
                key == KeyEvent.KEYCODE_CHANNEL_DOWN
                        || !a.controlsVisible && key == KeyEvent.KEYCODE_DPAD_DOWN;
        if (up || lower) {
            if (down && event.getRepeatCount() == 0) {
                clearLiveNumber(a);
                liveStep(
                        a,
                        key == KeyEvent.KEYCODE_CHANNEL_UP
                                ? 1
                                : key == KeyEvent.KEYCODE_CHANNEL_DOWN ? -1 : up ? -1 : 1);
            }
            return true;
        }
        return false;
    }
}
