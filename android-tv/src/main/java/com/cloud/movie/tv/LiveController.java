package com.cloud.movie.tv;

import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Live TV source/group/channel browsing, HD multi-source aggregation, udpxy multicast rewrite,
 * Emby Live TV, XMLTV EPG/Catchup, numeric keypad overlay, and remote key bindings.
 */
final class LiveController {
    private static final long CATALOG_CACHE_TTL_MS = 15L * 60L * 1000L;

    /**
     * Thread-safe versioned live catalog cache preventing late-arriving older loads from
     * overwriting fresher raw/derived entries or evicting a newer mode's cache snapshot.
     */
    static final class CatalogCache {
        private final long ttlMs;
        private final java.util.Map<String, CachedCatalog> derived =
                new java.util.LinkedHashMap<String, CachedCatalog>(8, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(
                            java.util.Map.Entry<String, CachedCatalog> eldest) {
                        return size() > 6;
                    }
                };
        private final java.util.Map<String, CachedRawCatalog> rawSingle =
                new java.util.LinkedHashMap<String, CachedRawCatalog>(2, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(
                            java.util.Map.Entry<String, CachedRawCatalog> eldest) {
                        return size() > 1;
                    }
                };
        private final java.util.Map<String, Long> sourceVersions = new java.util.HashMap<>();
        private long globalEpoch = 1L;

        CatalogCache(long ttlMs) {
            this.ttlMs = ttlMs;
        }

        static final class LoadToken {
            final long epoch;
            final String sourceKey;
            final long version;

            LoadToken(long epoch, String sourceKey, long version) {
                this.epoch = epoch;
                this.sourceKey = sourceKey == null ? "" : sourceKey;
                this.version = version;
            }
        }

        synchronized LoadToken beginLoad(String sourceKey) {
            String key = sourceKey == null ? "" : sourceKey;
            Long prev = sourceVersions.get(key);
            long next = (prev == null ? 0L : prev.longValue()) + 1L;
            sourceVersions.put(key, next);
            return new LoadToken(globalEpoch, key, next);
        }

        private boolean isTokenCurrentLocked(LoadToken token) {
            if (token == null || token.epoch != globalEpoch) return false;
            Long cur = sourceVersions.get(token.sourceKey);
            return cur != null && token.version == cur.longValue();
        }

        synchronized LiveCatalog.Catalog peekRaw(String rawKey, long nowMs) {
            CachedRawCatalog hit = rawSingle.get(rawKey);
            if (hit != null && (nowMs - hit.loadedAtMs) <= ttlMs) {
                return hit.raw;
            }
            return null;
        }

        synchronized boolean commitRaw(
                LoadToken token, String rawKey, LiveCatalog.Catalog raw, long nowMs) {
            if (!isTokenCurrentLocked(token) || rawKey == null || raw == null) return false;
            rawSingle.put(rawKey, new CachedRawCatalog(raw, nowMs));
            return true;
        }

        synchronized boolean commitDerived(
                LoadToken token,
                String key,
                LiveCatalog.Catalog catalog,
                LiveEpgService.Guide guide,
                long nowMs) {
            if (!isTokenCurrentLocked(token) || key == null || catalog == null) return false;
            String sourceKey = token.sourceKey;
            if (!sourceKey.isEmpty()) {
                java.util.Iterator<java.util.Map.Entry<String, CachedCatalog>> it =
                        derived.entrySet().iterator();
                while (it.hasNext()) {
                    java.util.Map.Entry<String, CachedCatalog> e = it.next();
                    if (!key.equals(e.getKey())
                            && e.getValue() != null
                            && sourceKey.equals(e.getValue().sourceKey)) {
                        it.remove();
                    }
                }
            }
            derived.put(key, new CachedCatalog(sourceKey, catalog, guide, nowMs));
            return true;
        }

        synchronized LiveCatalog.Catalog peekDerived(String key, long nowMs) {
            CachedCatalog entry = derived.get(key);
            if (entry != null && (nowMs - entry.loadedAtMs) <= ttlMs) {
                return entry.catalog;
            }
            return null;
        }

        synchronized LiveEpgService.Guide peekGuide(String key, long nowMs) {
            CachedCatalog entry = derived.get(key);
            if (entry != null && (nowMs - entry.loadedAtMs) <= ttlMs) {
                return entry.guide;
            }
            return null;
        }

        synchronized void updateGuideIfSameCatalog(
                String key, LiveCatalog.Catalog expectedCatalog, LiveEpgService.Guide guide) {
            CachedCatalog cached = derived.get(key);
            if (cached != null && cached.catalog == expectedCatalog) {
                derived.put(
                        key,
                        new CachedCatalog(
                                cached.sourceKey, cached.catalog, guide, cached.loadedAtMs));
            }
        }

        synchronized void clear() {
            globalEpoch++;
            sourceVersions.clear();
            derived.clear();
            rawSingle.clear();
        }
    }

    private static final CatalogCache LIVE_CACHE = new CatalogCache(CATALOG_CACHE_TTL_MS);

    private static final class CachedCatalog {
        final String sourceKey;
        final LiveCatalog.Catalog catalog;
        final LiveEpgService.Guide guide;
        final long loadedAtMs;

        CachedCatalog(
                String sourceKey,
                LiveCatalog.Catalog catalog,
                LiveEpgService.Guide guide,
                long loadedAtMs) {
            this.sourceKey = sourceKey == null ? "" : sourceKey;
            this.catalog = catalog;
            this.guide = guide;
            this.loadedAtMs = loadedAtMs;
        }
    }

    private static final class CachedRawCatalog {
        final LiveCatalog.Catalog raw;
        final long loadedAtMs;

        CachedRawCatalog(LiveCatalog.Catalog raw, long loadedAtMs) {
            this.raw = raw;
            this.loadedAtMs = loadedAtMs;
        }
    }

    static final class CatalogConfigSnapshot {
        final String sourceKey;
        final String subRevision;
        final int engineEpoch;
        final boolean mergeSameName;
        final String udpxy;
        final boolean preferHq;
        final String epg;

        CatalogConfigSnapshot(
                String sourceKey,
                String subRevision,
                int engineEpoch,
                boolean mergeSameName,
                String udpxy,
                boolean preferHq,
                String epg) {
            this.sourceKey = sourceKey == null ? "" : sourceKey;
            this.subRevision = subRevision == null ? "" : subRevision;
            this.engineEpoch = engineEpoch;
            this.mergeSameName = mergeSameName;
            this.udpxy = udpxy == null ? "" : udpxy;
            this.preferHq = preferHq;
            this.epg = epg == null ? "" : epg;
        }

        String rawKey() {
            return engineEpoch + "|" + subRevision + "|" + sourceKey;
        }

        String cacheKey() {
            return engineEpoch
                    + "|"
                    + subRevision
                    + "|"
                    + sourceKey
                    + "|m="
                    + (mergeSameName ? "1" : "0")
                    + "|"
                    + udpxy
                    + "|"
                    + preferHq
                    + "|"
                    + epg;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof CatalogConfigSnapshot)) return false;
            CatalogConfigSnapshot o = (CatalogConfigSnapshot) other;
            return engineEpoch == o.engineEpoch
                    && mergeSameName == o.mergeSameName
                    && preferHq == o.preferHq
                    && sourceKey.equals(o.sourceKey)
                    && subRevision.equals(o.subRevision)
                    && udpxy.equals(o.udpxy)
                    && epg.equals(o.epg);
        }

        @Override
        public int hashCode() {
            return cacheKey().hashCode();
        }
    }

    static final class LivePlaybackAttempt {
        final int attemptId;
        final String revision;
        final LiveSession liveSession;
        final String sourceScopeKey;
        final String groupName;
        final LiveCatalog.Channel channel;
        final List<LiveQualityPolicy.QualityLine> selectableLines;
        LiveCatalog.Stream activeStream;
        boolean manualSelection;
        final boolean autoPlayLaunch;
        final boolean mergedMode;
        final String udpxyBase;

        LivePlaybackAttempt(
                int attemptId,
                String revision,
                LiveSession liveSession,
                String sourceScopeKey,
                String groupName,
                LiveCatalog.Channel channel,
                List<LiveQualityPolicy.QualityLine> selectableLines,
                LiveCatalog.Stream activeStream,
                boolean manualSelection,
                boolean autoPlayLaunch,
                boolean mergedMode,
                String udpxyBase) {
            this.attemptId = attemptId;
            this.revision = revision;
            this.liveSession = liveSession;
            this.sourceScopeKey = sourceScopeKey == null ? "" : sourceScopeKey;
            this.groupName = groupName == null ? "" : groupName;
            this.channel = channel;
            this.selectableLines =
                    selectableLines == null ? java.util.Collections.emptyList() : selectableLines;
            this.activeStream = activeStream;
            this.manualSelection = manualSelection;
            this.autoPlayLaunch = autoPlayLaunch;
            this.mergedMode = mergedMode;
            this.udpxyBase = udpxyBase == null ? "" : udpxyBase;
        }
    }

    private LiveController() {}

    static void clearCatalogCache() {
        LiveEpgService.invalidateRequests();
        LIVE_CACHE.clear();
    }

    static void onWebsiteCatalogChanged(MainActivity a) {
        clearCatalogCache();
        TvLiveReturnFocus.clearReturnFocus();
        if (a == null || a.current == null) return;
        // The installation path has already released an invalid managed player.
        if (a.current.liveScreen || (a.current.player && a.player == null && a.liveSession != null))
            a.clearLiveTransientRefs();
        if (a.current.liveScreen) a.refresh();
    }

    static boolean activeAccount(MainActivity a, Cms.Config config) {
        if (config == null || config.liveOwner.isEmpty()) return true;
        CloudTvTvStation station = CloudTvTvStation.of(a);
        try {
            return config.liveGeneration == station.generation()
                    && config.liveOwner.equals(station.accountScope());
        } catch (Exception signedOut) {
            return false;
        }
    }

    private static boolean currentFeed(MainActivity a, LiveCatalog.Source feed) {
        if (a == null || feed == null) return false;
        Cms.Config cfg = a.config;
        if (feed.subscription == null) return cfg == null || cfg.liveOwner.isEmpty();
        return feed.subscription == cfg && activeAccount(a, cfg);
    }

    private static String subscriptionRevision(MainActivity a) {
        if (a == null) return "0";
        int cfgId = System.identityHashCode(a.config);
        String customJson = ""; // No legacy locally imported playlist.
        String customUrl = "";
        java.util.Set<String> disabled =
                a.prefs == null
                        ? java.util.Collections.emptySet()
                        : a.prefs.getStringSet(
                                Prefs.TV_DISABLED_LIVE_FEEDS, java.util.Collections.emptySet());
        int h = cfgId;
        h = 31 * h + customJson.hashCode();
        h = 31 * h + customUrl.hashCode();
        h = 31 * h + disabled.hashCode();
        return Integer.toHexString(h);
    }

    static CatalogConfigSnapshot snapshotConfig(MainActivity a, LiveCatalog.Source source) {
        String url = source != null ? source.selectionKey() : "";
        String udpxy =
                a != null && a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        boolean preferHq =
                a == null || a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true);
        String epg = a != null && a.prefs != null ? a.prefs.getString(Prefs.LIVE_EPG_URL, "") : "";
        int epoch = a != null ? a.engineEpoch : 0;
        boolean mergeSameName =
                source != null && LiveQualityPolicy.MERGED_SOURCE_URL.equals(source.url)
                        ? false
                        : (a != null && lineMemory(a).mergeSameName());
        return new CatalogConfigSnapshot(
                url, subscriptionRevision(a), epoch, mergeSameName, udpxy, preferHq, epg);
    }

    private static String catalogCacheKey(MainActivity a, LiveCatalog.Source source) {
        return snapshotConfig(a, source).cacheKey();
    }

    static LiveCatalog.Catalog peekCachedCatalog(MainActivity a, LiveCatalog.Source source) {
        if (!currentFeed(a, source)) return null;
        return peekCachedCatalog(snapshotConfig(a, source));
    }

    static LiveCatalog.Catalog peekCachedCatalog(CatalogConfigSnapshot snap) {
        if (snap == null) return null;
        return LIVE_CACHE.peekDerived(snap.cacheKey(), System.currentTimeMillis());
    }

    static LiveEpgService.Guide peekCachedGuide(MainActivity a, LiveCatalog.Source source) {
        if (!currentFeed(a, source)) return null;
        return LIVE_CACHE.peekGuide(catalogCacheKey(a, source), System.currentTimeMillis());
    }

    static void invalidateFeedCache() {
        clearCatalogCache();
    }

    static String liveFeedId(LiveCatalog.Source source) {
        if (source.selectionKey().startsWith("ct_")) return source.selectionKey();
        return legacyFeedId(source);
    }

    private static String legacyFeedId(LiveCatalog.Source source) {
        String identity = source.origin + "\n" + source.name + "\n" + source.url;
        return java.util
                .UUID
                .nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
    }

    // Translate old local switches on read. Persist the new keys only on an explicit save.
    static java.util.Set<String> disabledFeedKeys(
            List<LiveCatalog.Source> sources, java.util.Set<String> old) {
        java.util.Set<String> result = new java.util.LinkedHashSet<>(old);
        for (LiveCatalog.Source source : sources) {
            if (!source.selectionKey().startsWith("ct_")) continue;
            String legacy = legacyFeedId(source);
            if (old.contains(legacy)) {
                result.remove(legacy);
                result.add(liveFeedId(source));
            }
        }
        return result;
    }

    // Both the subscription switcher and playback must resolve relative paths from
    // the very same base; a disabled entry stays visible in the switcher.
    static List<LiveCatalog.Source> subscriptionFeeds(MainActivity a) {
        Cms.Config config = a == null ? null : a.config;
        if (config == null || !activeAccount(a, config)) return java.util.Collections.emptyList();
        String origin =
                config.origin != null && !config.origin.isEmpty() ? config.origin : a.configOrigin;
        try {
            List<LiveCatalog.Source> feeds = LiveCatalog.sources(config.raw, origin);
            if (!config.liveOwner.isEmpty()) {
                for (LiveCatalog.Source feed : feeds) {
                    feed.subscription = config;
                    feed.playlistDigest =
                            LiveQualityPolicy.sha256Hex(
                                    config.liveOwner
                                            + "\n"
                                            + feed.selectionKey()
                                            + "\n"
                                            + feed.url
                                            + "\n"
                                            + new org.json.JSONObject(feed.headers));
                }
            }
            return feeds;
        } catch (Exception invalid) {
            return java.util.Collections.emptyList();
        }
    }

    static List<LiveCatalog.Source> rawSourcesFor(MainActivity a) {
        Cms.Config config = a == null ? null : a.config;
        if (config == null || !activeAccount(a, config)) return java.util.Collections.emptyList();
        String customJson = ""; // No legacy locally imported playlist.
        String customUrl = "";
        String customName = a.prefs != null ? a.prefs.getString(Prefs.LIVE_NAME, "自定义直播源") : "";
        List<LiveCatalog.Source> out =
                new java.util.ArrayList<>(
                        LiveCatalog.sourcesFor("", "", customJson, customUrl, customName));
        java.util.Set<String> disabled =
                a.prefs == null
                        ? java.util.Collections.emptySet()
                        : a.prefs.getStringSet(
                                Prefs.TV_DISABLED_LIVE_FEEDS, java.util.Collections.emptySet());
        List<LiveCatalog.Source> feeds = subscriptionFeeds(a);
        if (!disabled.isEmpty()) disabled = disabledFeedKeys(feeds, disabled);
        for (LiveCatalog.Source feed : feeds) {
            if (disabled.isEmpty() || !disabled.contains(liveFeedId(feed))) out.add(feed);
        }
        if (config.sites != null) {
            java.util.Set<String> seenEmby = new java.util.HashSet<>();
            int insertPos = 0;
            for (Cms.Site site : config.sites) {
                if (site == null
                        || site.api == null
                        || !site.api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)) continue;
                String acct =
                        site.api.substring(com.pilipala.emby.EmbyLibrary.PREFIX.length()).trim();
                if (acct.isEmpty() || !seenEmby.add(acct)) continue;
                LiveCatalog.Source embyLive = new LiveCatalog.Source();
                embyLive.name =
                        (site.name == null || site.name.trim().isEmpty()
                                        ? "Emby"
                                        : site.name.trim())
                                + " · 直播";
                embyLive.url = com.pilipala.emby.EmbyLibrary.LIVE_CATALOG_PREFIX + acct;
                embyLive.origin = embyLive.url;
                embyLive.owner = "Emby";
                if (!config.liveOwner.isEmpty()) embyLive.subscription = config;
                out.add(insertPos++, embyLive);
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
        merged.owner = "全部订阅";
        merged.name = LiveQualityPolicy.MERGED_SOURCE_NAME;
        merged.url = LiveQualityPolicy.MERGED_SOURCE_URL;
        merged.origin = LiveQualityPolicy.MERGED_SOURCE_URL;
        merged.subscription = base.get(0).subscription;
        if (merged.subscription != null) {
            List<String> members = new ArrayList<>();
            for (LiveCatalog.Source feed : base) members.add(feed.playbackKey());
            java.util.Collections.sort(members);
            merged.playlistDigest = LiveQualityPolicy.sha256Hex(members.toString());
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
        if (a.isTvDevice()) {
            LiveAutoPlayPolicy.AutoPlayIntent entryIntent = a.consumeLiveAutoPlayIntent();
            new TvV17LiveScreen(a, entryIntent).show();
            return;
        }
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
                    a.liveSession = LivePreferences.openSession(a, source, catalog);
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
                && source.url.startsWith(com.pilipala.emby.EmbyLibrary.LIVE_CATALOG_PREFIX)) {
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
        String acct = com.pilipala.emby.EmbyLibrary.parseLiveAccount(catalogUrl);
        if (acct.isEmpty()) throw new IOException("Emby 直播账户标识无效");
        com.pilipala.emby.EmbyLibrary lib =
                com.pilipala.emby.EmbyAccounts.open(a, com.pilipala.emby.EmbyLibrary.PREFIX + acct);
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
        return loadCatalog(a, source, snapshotConfig(a, source), forceRefresh);
    }

    private static void requireCurrentSubscription(MainActivity a, CatalogConfigSnapshot snapshot)
            throws IOException {
        RequestScope.checkCurrent();
        if (!activeAccount(a, a.config)
                || a.engineEpoch != snapshot.engineEpoch
                || !snapshot.subRevision.equals(subscriptionRevision(a)))
            throw new IOException("直播来源已变更");
    }

    // The chooser may outlive its subscription. A website key identifies the selection,
    // but the administrator can replace its URL without changing that key.
    private static boolean enabledSource(
            LiveCatalog.Source requested, List<LiveCatalog.Source> enabled) {
        if (requested == null) return false;
        if (LiveQualityPolicy.MERGED_SOURCE_URL.equals(requested.url)) return enabled.size() > 1;
        for (LiveCatalog.Source current : enabled) {
            if (current.selectionKey().equals(requested.selectionKey())
                    && current.url.equals(requested.url)
                    && current.origin.equals(requested.origin)
                    && current.name.equals(requested.name)
                    && current.owner.equals(requested.owner)
                    && current.headers.equals(requested.headers)
                    && current.options.equals(requested.options)
                    && java.util.Objects.equals(
                            current.plugin == null ? null : current.plugin.key,
                            requested.plugin == null ? null : requested.plugin.key)
                    && String.valueOf(current.inline).equals(String.valueOf(requested.inline)))
                return true;
        }
        return false;
    }

    static final class CatalogRefresh {
        final LiveCatalog.Catalog catalog;
        final Exception failure;

        CatalogRefresh(LiveCatalog.Catalog catalog, Exception failure) {
            this.catalog = catalog;
            this.failure = failure;
        }
    }

    static CatalogRefresh loadCatalogKeepingSnapshot(
            MainActivity a, LiveCatalog.Source source, CatalogConfigSnapshot snap, boolean force)
            throws Exception {
        LiveCatalog.Catalog fallback = peekCachedCatalog(snap);
        try {
            return new CatalogRefresh(loadCatalog(a, source, snap, force), null);
        } catch (Exception failure) {
            RequestScope.checkCurrent();
            if (fallback == null
                    || !currentFeed(a, source)
                    || !snap.equals(snapshotConfig(a, source))
                    || !enabledSource(source, rawSourcesFor(a))) throw failure;
            // No commit: failed requests never advance the snapshot's cache lifetime.
            LiveCatalog.Diagnostics.fallback(fallback.channelCount());
            return new CatalogRefresh(fallback, failure);
        }
    }

    static LiveCatalog.Catalog loadCatalog(
            MainActivity a,
            LiveCatalog.Source source,
            CatalogConfigSnapshot snap,
            boolean forceRefresh)
            throws Exception {
        final CatalogConfigSnapshot frozen = snap != null ? snap : snapshotConfig(a, source);
        List<LiveCatalog.Source> all = rawSourcesFor(a);
        if (!currentFeed(a, source)
                || !enabledSource(source, all)
                || !source.selectionKey().equals(frozen.sourceKey))
            throw new IOException("已停用或变更的直播源");
        requireCurrentSubscription(a, frozen);
        if (!forceRefresh) {
            LiveCatalog.Catalog cached = peekCachedCatalog(frozen);
            if (cached != null) return cached;
        }
        final CatalogCache.LoadToken loadToken = LIVE_CACHE.beginLoad(frozen.sourceKey);
        String udpxy = frozen.udpxy;
        boolean preferHq = frozen.preferHq;
        boolean hasIpv6 = LiveQualityPolicy.hasGlobalIpv6Connectivity();
        java.util.Map<String, LiveQualityPolicy.Metrics> metrics =
                LiveQualityPolicy.parseMetrics(
                        a.prefs != null ? a.prefs.getString(Prefs.LIVE_STREAM_METRICS, "") : "");
        if (LiveQualityPolicy.MERGED_SOURCE_URL.equals(source.url)) {
            int concurrency = Math.min(all.size(), 6);
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(
                            concurrency,
                            task -> {
                                Thread worker = new Thread(task, "live-merge-worker");
                                worker.setDaemon(true);
                                return worker;
                            });
            List<java.util.concurrent.Callable<LiveCatalog.Catalog>> tasks = new ArrayList<>();
            for (LiveCatalog.Source item : all)
                tasks.add(
                        () -> {
                            LiveCatalog.Source bounded = item.copy();
                            bounded.timeoutMs = Math.min(bounded.timeoutMs, 8000);
                            return loadSingleCatalog(a, bounded);
                        });
            List<LiveQualityPolicy.NamedCatalog> loaded = new ArrayList<>();
            Exception firstFailure = null;
            try {
                long budget = ((all.size() + concurrency - 1L) / concurrency) * 8500L;
                List<java.util.concurrent.Future<LiveCatalog.Catalog>> completed =
                        pool.invokeAll(tasks, budget, java.util.concurrent.TimeUnit.MILLISECONDS);
                for (int i = 0; i < completed.size(); i++) {
                    if (completed.get(i).isCancelled()) continue;
                    try {
                        LiveCatalog.Catalog cat = completed.get(i).get();
                        LiveCatalog.Source feed = all.get(i);
                        if (cat != null && cat.channelCount() > 0)
                            loaded.add(
                                    new LiveQualityPolicy.NamedCatalog(
                                            feed.owner + " · " + feed.name, cat, feed.headers));
                    } catch (java.util.concurrent.ExecutionException failure) {
                        if (firstFailure == null)
                            firstFailure = new IOException("读取直播源失败", failure.getCause());
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            if (loaded.isEmpty()) {
                if (firstFailure != null) throw firstFailure;
                throw new IOException("未能从任何直播源读取到有效频道");
            }
            LiveCatalog.Catalog merged =
                    LiveQualityPolicy.mergeCatalogs(loaded, udpxy, hasIpv6, metrics, preferHq);
            requireCurrentSubscription(a, frozen);
            // A working sibling can be shown immediately, but cannot replace a complete snapshot.
            merged.missingSources = all.size() - loaded.size();
            if (merged.missingSources == 0)
                LIVE_CACHE.commitDerived(
                        loadToken, frozen.cacheKey(), merged, null, System.currentTimeMillis());
            return merged;
        }
        String rawKey = frozen.rawKey();
        LiveCatalog.Catalog raw =
                forceRefresh ? null : LIVE_CACHE.peekRaw(rawKey, System.currentTimeMillis());
        if (raw == null) {
            raw = loadSingleCatalog(a, source);
            requireCurrentSubscription(a, frozen);
            LIVE_CACHE.commitRaw(loadToken, rawKey, raw, System.currentTimeMillis());
        }
        LiveCatalog.Catalog derived =
                LiveQualityPolicy.deriveSingleSourceCatalog(
                        raw,
                        source != null ? source.name : "",
                        source.playbackKey(),
                        udpxy,
                        hasIpv6,
                        metrics,
                        preferHq,
                        frozen.mergeSameName);
        if (frozen.mergeSameName
                && android.util.Log.isLoggable("MarcoLiveMerge", android.util.Log.DEBUG)) {
            for (String auditLine :
                    LiveQualityPolicy.buildRedactedMergeAuditLines(
                            raw, derived, udpxy, frozen.sourceKey)) {
                android.util.Log.d("MarcoLiveMerge", auditLine);
            }
        }
        requireCurrentSubscription(a, frozen);
        LIVE_CACHE.commitDerived(
                loadToken, frozen.cacheKey(), derived, null, System.currentTimeMillis());
        return derived;
    }

    static void ensureEpgGuideAsync(MainActivity a, LiveSession session, Runnable onLoaded) {
        ensureEpgGuideAsync(
                a,
                session,
                false,
                onLoaded == null
                        ? null
                        : (guide, update) -> {
                            if (update != LiveSession.EpgUpdate.SUPERSEDED
                                    && !epgUrlFor(a, session).isEmpty()) onLoaded.run();
                        });
    }

    static void ensureEpgGuideAsync(
            MainActivity a, LiveSession session, boolean retry, LiveSession.EpgListener onLoaded) {
        ensureEpgGuideAsync(a, session, retry, null, onLoaded);
    }

    static void ensureEpgGuideAsync(
            MainActivity a,
            LiveSession session,
            boolean retry,
            LiveCatalog.Channel requested,
            LiveSession.EpgListener onLoaded) {
        if (a == null
                || session == null
                || session.catalog == null
                || session.source == null
                || a.liveSession != session
                || a.isFinishing()) return;
        String epgUrl = epgUrlFor(a, session);
        if (epgUrl.isEmpty()) {
            LiveCatalog.Diagnostics.guide(
                    LiveCatalog.Diagnostics.GuideState.UNCONFIGURED, 0, 0, 0, 0, 0, 0, 0);
            if (session.epgRequest != null) session.beginEpgRequest(null, null);
            if (onLoaded != null) onLoaded.receive(null, LiveSession.EpgUpdate.COMPLETE);
            return;
        }
        String sourceKey = session.source.selectionKey();
        String cacheKey = catalogCacheKey(a, session.source);
        java.util.Map<String, String> headers =
                new java.util.LinkedHashMap<>(session.source.headers);
        String catalogEpgSpec =
                LiveEpgService.joinEpgUrls(LiveCatalog.declaredEpgUrls(session.catalog));
        if (epgUrl.equals(catalogEpgSpec)) {
            headers.putAll(session.catalog.epgHeaders);
        }
        String[] candidates = LiveEpgService.splitEpgUrls(epgUrl);
        String firstUrl = candidates[0];
        LiveCatalog.Diagnostics.guide(
                LiveEpgService.isPerChannelEpgUrl(firstUrl)
                        ? LiveCatalog.Diagnostics.GuideState.TEMPLATE
                        : LiveCatalog.Diagnostics.GuideState.REQUEST,
                candidates.length,
                0,
                0,
                0,
                0,
                0,
                0);
        if (LiveEpgService.isPerChannelEpgUrl(firstUrl)) {
            LiveEpgService.Guide guide = session.epgGuide;
            if (session.epgRequest != null) session.beginEpgRequest(null, null);
            if (guide == null || !guide.isPerChannelOnDemand()) {
                guide = new LiveEpgService.Guide();
                guide.markPerChannelOnDemand();
                session.epgGuide = guide;
            }
            session.epgLoading = false;
            session.epgLoadFailed = false;
            session.epgIssue = null;
            session.epgCheckedAt = System.currentTimeMillis();
            LIVE_CACHE.updateGuideIfSameCatalog(cacheKey, session.catalog, guide);
            if (onLoaded != null) onLoaded.receive(guide, LiveSession.EpgUpdate.COMPLETE);
            return;
        }
        java.io.File cacheDir = a.privateMode ? null : a.getCacheDir();
        LiveEpgService.Request request =
                new LiveEpgService.Request(epgUrl, headers, cacheDir, cacheKey, requested);
        // An automatic lookup can follow a manual channel search, never the reverse.
        if (session.epgLoading
                && request.sameSource(session.epgRequest)
                && (!retry || request.equals(session.epgRequest))) {
            session.addEpgListener(onLoaded);
            return;
        }
        long now = System.currentTimeMillis();
        long retryDelay =
                session.epgGuide == null
                                || session.epgGuide.isEmpty()
                                || session.epgGuide.truncated()
                        ? 30_000L
                        : 30 * 60_000L;
        if (!retry && (session.epgGuide == null || session.epgGuide.isEmpty())) {
            LiveEpgService.Guide memHit = LiveEpgService.peekMemoryCached(epgUrl, headers, now);
            if (memHit != null && !memHit.isEmpty()) {
                session.epgGuide = memHit;
                session.epgLoading = false;
                session.epgLoadFailed = false;
                session.epgIssue = null;
                session.epgCheckedAt = now;
                LiveCatalog.Diagnostics.guide(
                        LiveCatalog.Diagnostics.GuideState.CACHE,
                        candidates.length,
                        0,
                        0,
                        memHit.channelCount(),
                        0,
                        0,
                        0);
                LIVE_CACHE.updateGuideIfSameCatalog(cacheKey, session.catalog, memHit);
                if (onLoaded != null) onLoaded.receive(memHit, LiveSession.EpgUpdate.COMPLETE);
                return;
            }
        }
        if (!retry
                && request.sameSource(session.epgRequest)
                && session.epgCheckedAt > 0
                && now - session.epgCheckedAt < retryDelay) {
            if (onLoaded != null)
                onLoaded.receive(session.epgGuide, LiveSession.EpgUpdate.COMPLETE);
            return;
        }
        boolean needsDiskRead = session.epgGuide == null;
        session.beginEpgRequest(request, onLoaded);
        if (!a.liveEpgFlights.join(
                request,
                (guide, complete, issue) ->
                        publishEpg(
                                a, session, sourceKey, request, cacheKey, guide, complete, issue)))
            return;
        try {
            a.pageWorker.submit(
                    () -> {
                        if (!retry
                                && needsDiskRead
                                && LiveEpgService.isDiskCacheFresh(
                                        epgUrl, headers, cacheDir, now)) {
                            LiveEpgService.Guide freshDisk =
                                    LiveEpgService.readCached(epgUrl, headers, cacheDir, now);
                            if (freshDisk != null && !freshDisk.isEmpty()) {
                                freshDisk.reportCoverage(session.catalog, now);
                                a.ui.post(
                                        () -> {
                                            if (request.current()
                                                    && session.epgRequest == request
                                                    && LiveEpgService.peekMemoryCached(
                                                                    epgUrl, headers, now)
                                                            == null)
                                                LiveEpgService.putMemoryCached(
                                                        epgUrl, headers, freshDisk, now);
                                            a.liveEpgFlights.publish(request, freshDisk, true);
                                        });
                                return;
                            }
                        }
                        LiveEpgService.loadWithOutcome(
                                needsDiskRead
                                        ? () ->
                                                LiveEpgService.readStaleCached(
                                                        epgUrl, headers, cacheDir, now)
                                        : null,
                                () -> LiveEpgService.refresh(request, now),
                                (guide, complete, issue) -> {
                                    if (guide != null) guide.reportCoverage(session.catalog, now);
                                    a.ui.post(
                                            () ->
                                                    a.liveEpgFlights.publish(
                                                            request, guide, complete, issue));
                                });
                    });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            a.liveEpgFlights.publish(request, null, true);
        }
    }

    static String perChannelEpgTemplate(MainActivity a, LiveSession session) {
        if (a == null || session == null || session.catalog == null) return "";
        String configured = a.prefs == null ? "" : a.prefs.getString(Prefs.LIVE_EPG_URL, "");
        for (String url : LiveEpgService.candidateEpgUrls(session.catalog, configured)) {
            if (LiveEpgService.isPerChannelEpgUrl(url)) return url;
        }
        return "";
    }

    static boolean ensureChannelEpgAsync(
            MainActivity a,
            LiveSession session,
            LiveCatalog.Channel channel,
            long dayMidnightMs,
            Runnable onUpdated) {
        return ensureChannelEpgResultAsync(
                a,
                session,
                channel,
                dayMidnightMs,
                false,
                result -> {
                    if (onUpdated != null) onUpdated.run();
                });
    }

    interface ChannelEpgListener {
        void receive(LiveEpgService.ChannelProgramsResult result);
    }

    static boolean ensureChannelEpgResultAsync(
            MainActivity a,
            LiveSession session,
            LiveCatalog.Channel channel,
            long dayMidnightMs,
            boolean refresh,
            ChannelEpgListener onUpdated) {
        if (a == null
                || session == null
                || channel == null
                || a.liveSession != session
                || a.isFinishing()) return false;
        String template = perChannelEpgTemplate(a, session);
        if (template.isEmpty()) return false;
        LiveEpgService.Guide existing = session.epgGuide;
        if (existing == null) {
            existing = new LiveEpgService.Guide();
            existing.markPerChannelOnDemand();
            session.epgGuide = existing;
        }
        final LiveEpgService.Guide targetGuide = existing;
        final java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
        if (session.source != null) headers.putAll(session.source.headers);
        if (session.catalog != null) headers.putAll(session.catalog.epgHeaders);
        final String revision = subscriptionRevision(a);
        final int epoch = a.engineEpoch;
        final String tvgId = channel.id;
        final String tvgName = channel.options.get("tvg-name");
        final String channelName = channel.name;
        final long targetDayMs = dayMidnightMs > 0L ? dayMidnightMs : System.currentTimeMillis();
        try {
            a.pageWorker.submit(
                    () -> {
                        LiveEpgService.ChannelProgramsResult result =
                                LiveEpgService.fetchChannelProgramsResult(
                                        template,
                                        tvgId,
                                        tvgName,
                                        channelName,
                                        targetDayMs,
                                        headers,
                                        refresh);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || epoch != a.engineEpoch
                                            || !revision.equals(subscriptionRevision(a))
                                            || !template.equals(perChannelEpgTemplate(a, session)))
                                        return;
                                    publishChannelEpgResult(
                                            session,
                                            a.liveSession,
                                            channel,
                                            targetGuide,
                                            result,
                                            onUpdated);
                                });
                    });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            return false;
        }
    }

    static boolean publishChannelEpgResult(
            LiveSession requested,
            LiveSession current,
            LiveCatalog.Channel channel,
            LiveEpgService.Guide targetGuide,
            LiveEpgService.ChannelProgramsResult result,
            ChannelEpgListener listener) {
        if (requested == null
                || requested != current
                || channel == null
                || targetGuide == null
                || requested.epgGuide != targetGuide) return false;
        if (result.success && !result.programs.isEmpty()) {
            String id = channel.id == null ? "" : channel.id.trim();
            String idKey = id.isEmpty() ? LiveQualityPolicy.canonicalChannelName(channel.name) : id;
            List<String> aliases = new ArrayList<>();
            String tvgName = channel.options.get("tvg-name");
            if (tvgName != null && !tvgName.trim().isEmpty()) aliases.add(tvgName);
            if (channel.name != null && !channel.name.trim().isEmpty()) aliases.add(channel.name);
            targetGuide.mergeChannelPrograms(idKey, aliases, result.programs);
        }
        if (listener != null) listener.receive(result);
        return true;
    }

    private static String epgUrlFor(MainActivity a, LiveSession session) {
        String configured = a.prefs == null ? "" : a.prefs.getString(Prefs.LIVE_EPG_URL, "");
        return LiveEpgService.joinEpgUrls(
                LiveEpgService.candidateEpgUrls(session.catalog, configured));
    }

    private static void publishEpg(
            MainActivity a,
            LiveSession session,
            String sourceKey,
            LiveEpgService.Request request,
            String cacheKey,
            LiveEpgService.Guide guide,
            boolean complete,
            LiveEpgService.Issue issue) {
        if (request != session.epgRequest) return;
        boolean ownsSession =
                request.current()
                        && !a.isFinishing()
                        && a.liveSession == session
                        && sourceKey.equals(session.source.selectionKey())
                        && request.url.equals(epgUrlFor(a, session))
                        && cacheKey.equals(catalogCacheKey(a, session.source));
        if (!ownsSession) {
            if (complete) session.beginEpgRequest(null, null);
            return;
        }
        if (guide != null) {
            LiveEpgService.Guide previous = session.epgGuide;
            if (!guide.unmatched
                    && !guide.truncated()
                    && (!guide.isEmpty() || guide.isPerChannelOnDemand())) {
                session.epgGuide = guide;
                LIVE_CACHE.updateGuideIfSameCatalog(cacheKey, session.catalog, guide);
            } else if (previous == null
                    || (!guide.isEmpty() && (previous.isEmpty() || previous.truncated()))) {
                // Empty XMLTV and size-limited previews describe this session only.
                // A usable preview may supersede an empty result, never a complete guide.
                session.epgGuide = guide;
            }
        }
        if (complete) {
            session.epgIssue = issue;
            session.completeEpgRequest(guide, System.currentTimeMillis());
        } else session.notifyEpgListeners(session.epgGuide, LiveSession.EpgUpdate.SNAPSHOT);
    }

    static LiveLineMemory lineMemory(MainActivity a) {
        android.content.SharedPreferences prefs = a.getSharedPreferences(LiveLineMemory.FILE, 0);
        Cms.Config config = a.config;
        android.content.SharedPreferences records =
                config == null || config.liveOwner.isEmpty()
                        ? prefs
                        : LivePreferences.channelState(a);
        LiveLineMemory memory =
                new LiveLineMemory(
                        new LiveLineMemory.Store() {
                            @Override
                            public String read(String key) {
                                if (LiveLineMemory.deviceSetting(key))
                                    return prefs.getString(key, "");
                                return activeAccount(a, config) ? records.getString(key, "") : "";
                            }

                            @Override
                            public void write(String key, String value) {
                                if (LiveLineMemory.deviceSetting(key))
                                    prefs.edit().putString(key, value).apply();
                                else if (activeAccount(a, config))
                                    records.edit().putString(key, value).apply();
                            }
                        });
        if (!memory.hasMergeSameNameSetting()) {
            memory.initMergeSameNameDefaultIfUnset(hasExistingLiveRecordsOrOrders(a, prefs));
        }
        return memory;
    }

    private static boolean hasExistingLiveRecordsOrOrders(
            MainActivity a, android.content.SharedPreferences liveStatePrefs) {
        try {
            if (liveStatePrefs != null) {
                java.util.Map<String, ?> all = liveStatePrefs.getAll();
                if (all != null) {
                    for (String k : all.keySet()) {
                        if (k == null || LiveLineMemory.MERGE_SAME_NAME.equals(k)) continue;
                        Object v = all.get(k);
                        if (v != null && !String.valueOf(v).trim().isEmpty()) {
                            return true;
                        }
                    }
                }
            }
            if (a != null) {
                if (!LivePreferences.loadGroupOrders(a, false).isEmpty()) return true;
                if (a.prefs != null) {
                    String lastSrc = a.prefs.getString(Prefs.LIVE_LAST_SOURCE_URL, "");
                    if (lastSrc != null && !lastSrc.trim().isEmpty()) return true;
                    String favs = a.prefs.getString(Prefs.LIVE_FAVORITE_CHANNELS, "[]");
                    if (!LivePreferences.readStringSet(favs).isEmpty()) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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
                                            .setNegativeButton("取消", null)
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
        if (LiveQualityPolicy.isWebLiveUrl(u)) return true;
        if (LiveQualityPolicy.isEmbyLiveUrl(u)) return true;
        return Cms.isMedia(LocalProxy.rewrite(u));
    }

    private static boolean isDirectExoLiveUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        return LiveQualityPolicy.isEmbyLiveUrl(rawUrl)
                || LiveQualityPolicy.isDirectQualityUrl(LocalProxy.rewrite(rawUrl.trim()));
    }

    private static int resolveLivePlayerType(
            LiveCatalog.Source source, LiveCatalog.Channel channel, LiveCatalog.Stream stream) {
        String eff =
                LiveQualityPolicy.effectiveStreamOption(
                        stream, channel != null ? channel.options : null, "playerType");
        if (eff.isEmpty() && source != null) {
            eff = LiveEpgService.optionIgnoreCase(source.options, "playerType");
        }
        if (!eff.isEmpty()) {
            try {
                return Integer.parseInt(eff);
            } catch (NumberFormatException ignored) {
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
        playFromCatalog(a, source, catalog, channel, stream, context, false);
    }

    static void playFromCatalog(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream,
            TvSearchContext context,
            boolean manual) {
        playFromCatalog(a, source, catalog, channel, stream, context, manual, false, "");
    }

    static boolean playFromCatalog(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream,
            TvSearchContext context,
            boolean manual,
            boolean autoPlayLaunch,
            String explicitGroupName) {
        if (!context.matches(a.config, a.privateMode, a.engineEpoch)) {
            a.notice("来源已更改，请重新打开直播。");
            return false;
        }
        if (stream == null || !channel.streams.contains(stream)) {
            a.notice("所选线路不在当前频道中。");
            return false;
        }
        try {
            if (a.liveSession == null
                    || a.liveSession.source != source
                    || a.liveSession.catalog != catalog
                    || !a.liveSession.channels.contains(channel)) {
                a.liveSession = LivePreferences.openSessionForChannel(a, source, catalog, channel);
            }
        } catch (IllegalArgumentException invalid) {
            a.notice("频道列表已失效，请返回后重试。");
            return false;
        }
        return playLive(
                a,
                source,
                channel,
                stream,
                AUTO_QUALITY,
                manual,
                autoPlayLaunch,
                explicitGroupName);
    }

    static void playLive(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream) {
        playLive(a, source, channel, stream, AUTO_QUALITY, false, false, "");
    }

    static final int AUTO_QUALITY = -1;

    private static boolean playLive(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream,
            int qualityIdx,
            boolean manual) {
        return playLive(a, source, channel, stream, qualityIdx, manual, false, null);
    }

    private static boolean playLive(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream,
            int qualityIdx,
            boolean manual,
            boolean autoPlayLaunch,
            String explicitGroupName) {
        if (channel == null
                || channel.streams.isEmpty()
                || a.liveSession == null
                || !currentFeed(a, source)
                || a.liveSession.source != source
                || !a.liveSession.channels.contains(channel)) return false;
        cancelLiveStep(a);
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        boolean preferHq = a.prefs == null || a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true);
        LiveLineMemory memory = lineMemory(a);
        String sourceScopeKey = source != null ? source.selectionKey() : "";
        String resolvedGroupName =
                resolveRealGroupNameForChannel(a.liveSession, channel, explicitGroupName);
        a.restoredLiveLine = null;
        if (a.config != null) {
            try {
                a.ensureProxy(a.config);
            } catch (Exception ignored) {
            }
        }
        List<LiveQualityPolicy.QualityLine> qualityLines =
                LiveQualityPolicy.selectableLines(channel.streams, udpxy, LocalProxy::rewrite);
        int requested = LiveQualityPolicy.qualityIndex(qualityLines, qualityIdx, stream);
        if (!manual && !autoPlayLaunch && qualityIdx < 0 && !a.privateMode) {
            LiveCatalog.Stream preferredHit =
                    memory.resolvePreferredStream(
                            source.playbackKey(), resolvedGroupName, channel, qualityLines, udpxy);
            if (preferredHit != null) {
                stream = preferredHit;
                a.restoredLiveLine = a.liveSession;
            }
        }
        LiveCatalog.Stream chosen =
                qualityIdx >= 0 && requested >= 0 ? qualityLines.get(requested).stream : stream;
        if (!manual
                && !autoPlayLaunch
                && (qualityIdx < 0 || requested < 0)
                && a.restoredLiveLine == null) {
            if (chosen == null || !isDirectExoLiveUrl(chosen.url)) {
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
        }
        if (chosen == null) return false;

        String effectiveUrl = LiveQualityPolicy.rewriteMulticastUrl(chosen.url, udpxy);
        if (LiveQualityPolicy.isMulticastUrl(effectiveUrl)) {
            LiveCatalog.Stream fallback = null;
            if (!manual && channel.streams.indexOf(chosen) == 0) {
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
                a.toast("此频道为运营商组播源，请在设置或直播管理中配置路由器 udpxy 网关地址");
                return false;
            }
        }

        // Do not mark a preview or mutate active group if validation rejected its only route.
        a.liveSession.leaveReplay();
        a.liveSession.index = a.liveSession.channels.indexOf(channel);
        if (explicitGroupName != null) a.liveSession.setActiveGroup(explicitGroupName);
        a.liveSession.syncActiveGroupForChannel(channel);
        TvV17LiveScreen.rememberLiveChannel(source, a.liveSession, channel);
        if (isTvLivePlayback(a) && a.liveSession.source == source) {
            a.liveOsd.starting(a.liveSession.index);
        }
        if (a.liveWatchdog != null) a.liveWatchdog.stop();
        a.playbackResolveSerial++;
        int attemptId = ++a.livePlaybackAttemptSeq;
        boolean mergedMode =
                a.liveSession != null
                        && a.liveSession.catalog != null
                        && a.liveSession.catalog.mergedSingleSource;
        a.pendingLiveAttempt =
                new LivePlaybackAttempt(
                        attemptId,
                        subscriptionRevision(a),
                        a.liveSession,
                        sourceScopeKey,
                        resolvedGroupName,
                        channel,
                        qualityLines,
                        chosen,
                        manual,
                        autoPlayLaunch,
                        mergedMode,
                        udpxy);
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
            ep.media.put("livePreferHighQuality", preferHq);
            ep.media.put("_liveAttemptId", attemptId);
            if (autoPlayLaunch) ep.media.put("_liveAutoPlayLaunch", true);
            if (a.restoredLiveLine != null) ep.media.put("_livePreferredStart", true);
            int playerType = resolveLivePlayerType(source, channel, chosen);
            if (playerType > 0) {
                ep.media.put("playerType", playerType);
            }
            String chosenClick =
                    LiveQualityPolicy.effectiveStreamOption(chosen, channel.options, "click");
            if (!chosenClick.isEmpty()) {
                ep.media.put("click", chosenClick);
            }
            String kodiMime = LiveQualityPolicy.effectiveMime(chosen, channel.options);
            if (!kodiMime.isEmpty()) ep.media.put("mimeType", kodiMime);
            org.json.JSONObject kodiDrm = LiveQualityPolicy.effectiveDrm(chosen, channel.options);
            if (kodiDrm != null) ep.media.put("drm", kodiDrm);
            if (!qualityLines.isEmpty()) {
                java.util.Map<String, LiveQualityPolicy.Metrics> metrics =
                        LiveQualityPolicy.parseMetrics(
                                a.prefs == null
                                        ? ""
                                        : a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""));
                org.json.JSONArray qualities = new org.json.JSONArray();
                int activeQualityIdx =
                        LiveQualityPolicy.qualityIndex(qualityLines, AUTO_QUALITY, chosen);
                for (int i = 0; i < qualityLines.size(); i++) {
                    LiveQualityPolicy.QualityLine line = qualityLines.get(i);
                    LiveCatalog.Stream cand = line.stream;
                    org.json.JSONObject qObj = new org.json.JSONObject();
                    qObj.put(
                            "name",
                            LiveQualityPolicy.formatStreamDisplayLabel(i, cand, udpxy, metrics));
                    qObj.put("url", line.url);
                    if (line.webCompatible) qObj.put("webCompatible", true);
                    if (!cand.headers.isEmpty()) {
                        qObj.put("headers", new org.json.JSONObject(cand.headers));
                    }
                    int candPlayerType = resolveLivePlayerType(source, channel, cand);
                    if (candPlayerType > 0) qObj.put("playerType", candPlayerType);
                    String candClick =
                            LiveQualityPolicy.effectiveStreamOption(cand, channel.options, "click");
                    if (!candClick.isEmpty()) qObj.put("click", candClick);
                    String cMime = LiveQualityPolicy.effectiveMime(cand, channel.options);
                    if (!cMime.isEmpty()) qObj.put("mimeType", cMime);
                    org.json.JSONObject cDrm =
                            LiveQualityPolicy.effectiveDrm(cand, channel.options);
                    if (cDrm != null) qObj.put("drm", cDrm);
                    qualities.put(qObj);
                }
                ep.media.put("qualities", qualities);
                ep.media.put("_qualityIdx", activeQualityIdx);
                int multicastUnconfigured =
                        LiveQualityPolicy.unconfiguredMulticastCount(channel.streams, udpxy);
                if (multicastUnconfigured > 0) {
                    ep.media.put("_liveUnconfiguredMulticastCount", multicastUnconfigured);
                }
            }
        } catch (Exception ignored) {
        }
        openLiveLine(a, site, video, ep, resolvedUrl);
        return true;
    }

    private static String resolveRealGroupNameForChannel(
            LiveSession session, LiveCatalog.Channel channel, String explicitGroupName) {
        if (explicitGroupName != null
                && !explicitGroupName.trim().isEmpty()
                && !LiveSession.FAVORITES_GROUP_NAME.equals(explicitGroupName.trim())
                && !LiveSession.SEARCH_GROUP_NAME.equals(explicitGroupName.trim())) {
            return explicitGroupName.trim();
        }
        if (channel != null
                && channel.sourceGroup != null
                && !channel.sourceGroup.trim().isEmpty()) {
            return channel.sourceGroup.trim();
        }
        if (session != null && session.displayGroups != null && channel != null) {
            for (LiveCatalog.Group g : session.displayGroups) {
                if (g == null
                        || LiveSession.FAVORITES_GROUP_NAME.equals(g.name)
                        || LiveSession.SEARCH_GROUP_NAME.equals(g.name)) {
                    continue;
                }
                if (g.channels != null && g.channels.contains(channel)) {
                    return g.name == null ? "" : g.name.trim();
                }
            }
        }
        return "";
    }

    static boolean ownsLiveAttempt(MainActivity a, Cms.Episode episode) {
        LivePlaybackAttempt attempt = a.pendingLiveAttempt;
        LiveSession session = a.liveSession;
        return attempt != null
                && session != null
                && session == attempt.liveSession
                && currentFeed(a, session.source)
                && session.index >= 0
                && session.index < session.channels.size()
                && session.channels.get(session.index) == attempt.channel
                && episode != null
                && episode.media.optBoolean("live")
                && !episode.media.optBoolean("catchupReplay")
                && episode.media.optInt("_liveAttemptId") == attempt.attemptId
                && attempt.revision.equals(subscriptionRevision(a));
    }

    static void onLiveFailoverAdvanced(MainActivity a, int nextQualityIdx) {
        if (a == null || a.pendingLiveAttempt == null) return;
        LivePlaybackAttempt attempt = a.pendingLiveAttempt;
        // Automatic failover must never permanently overwrite the user's manual stream preference.
        attempt.manualSelection = false;
        if (nextQualityIdx >= 0 && nextQualityIdx < attempt.selectableLines.size()) {
            attempt.activeStream = attempt.selectableLines.get(nextQualityIdx).stream;
        }
    }

    /**
     * Commits the atomic versioned {@link LiveLineMemory.LastSuccessRecord} (and manual preferred
     * stream if manually selected) ONLY after real playback success is confirmed by {@link
     * PlaybackController#maybeRecordLiveSuccess}.
     */
    static boolean commitConfirmedLiveSuccess(
            MainActivity a,
            Cms.Site s,
            Cms.Episode ep,
            int ticket,
            int sessionId,
            boolean outputShouldRecord) {
        if (a == null || s == null || ep == null) return false;
        LivePlaybackAttempt attempt = a.pendingLiveAttempt;
        int epAttemptId = ep.media != null ? ep.media.optInt("_liveAttemptId", 0) : 0;
        boolean ok =
                LiveAutoPlayPolicy.canCommitPlaybackSuccess(
                        "live".equals(s.key),
                        ep.media != null && ep.media.optBoolean("live", false),
                        ep.media != null && ep.media.optBoolean("catchupReplay", false),
                        ep.media != null && ep.media.optBoolean("preview", false),
                        a.privateMode,
                        outputShouldRecord,
                        a.generation,
                        ticket,
                        a.playbackSessionId,
                        sessionId,
                        ownsLiveAttempt(a, ep),
                        attempt != null ? attempt.attemptId : 0,
                        epAttemptId);
        if (!ok || attempt == null || attempt.activeStream == null) return false;
        try {
            ep.media.put("_liveAutoPlaySucceeded", true);
        } catch (Exception ignored) {
        }
        String playbackKey = attempt.liveSession.source.playbackKey();
        LiveLineMemory.LastSuccessRecord record =
                LiveLineMemory.buildRecord(
                        playbackKey,
                        attempt.groupName,
                        attempt.channel,
                        attempt.activeStream,
                        attempt.udpxyBase,
                        attempt.mergedMode,
                        System.currentTimeMillis());
        if (record == null || !record.isValid()) return false;
        LiveLineMemory memory = lineMemory(a);
        memory.recordLastSuccess(record);
        memory.rememberChannel(playbackKey, record.channelKey);
        if (a.prefs != null
                && attempt.sourceScopeKey != null
                && !attempt.sourceScopeKey.isEmpty()) {
            LivePreferences.channelState(a)
                    .edit()
                    .putString(Prefs.LIVE_LAST_SOURCE_URL, attempt.sourceScopeKey)
                    .apply();
        }
        if (attempt.manualSelection && !record.lineDigest.isEmpty()) {
            memory.rememberPreferredStream(
                    playbackKey, attempt.groupName, record.channelKey, record.lineDigest);
        }
        return true;
    }

    static boolean handleAutoPlayTerminalFailure(MainActivity a, Cms.Episode ep) {
        if (a == null
                || ep == null
                || ep.media == null
                || !ep.media.optBoolean("_liveAutoPlayLaunch", false)
                || ep.media.optBoolean("_liveAutoPlaySucceeded", false)) {
            return false;
        }
        ep.media.remove("_liveAutoPlayLaunch");
        a.invalidateLiveAutoPlayIntents();
        int attemptId = ep.media.optInt("_liveAttemptId", 0);
        LiveAutoPlayPolicy.PrePlayerRecovery recovery = a.activeLiveAutoPlayRecovery;
        a.activeLiveAutoPlayRecovery = null;
        if (a.current != null && a.current.player) {
            if (recovery != null) recovery.cancel();
            a.leavePlayback();
        } else if (recovery != null) {
            recovery.trigger(a.generation, attemptId);
        }
        a.toast("上次观看的频道当前无法播放，已返回频道列表");
        return true;
    }

    static void openLiveLine(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode ep, String url) {
        if (LiveQualityPolicy.isWebLiveUrl(url)) {
            ep.url = url.substring(10).trim();
            site.api = ep.url;
            PlaybackController.resolveWebPage(a, site, video, ep, "");
            return;
        }
        if (LiveQualityPolicy.isEmbyLiveUrl(url)) {
            playEmbyLiveAsync(a, site, video, ep, url);
            return;
        }
        ep.url = LocalProxy.rewrite(url);
        openLivePlayerScreen(a, site, video, ep);
    }

    static void openLivePlayerScreen(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode ep) {
        a.clearLiveAutoPlayRecovery();
        if (ep.media.optBoolean("live", false)) {
            TvLiveChannelDrawer.prepareRows(a);
            LiveSession session = a.liveSession;
            ensureEpgGuideAsync(
                    a,
                    session,
                    () -> {
                        if (a.liveOsd == null || !a.liveOsd.owns(session)) return;
                        a.liveOsd.guideUpdated();
                        if (session.epgGuide != null && session.epgGuide.truncated()) {
                            a.liveOsd.status("节目单过大，已截断");
                        }
                    });
        }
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

    static void playEmbyLiveAsync(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode ep, String embyLiveUrl) {
        final String acct = com.pilipala.emby.EmbyLibrary.parseLiveAccount(embyLiveUrl);
        if (acct.isEmpty()) {
            if (PlaybackController.tryAdvanceQualityOrLiveStream(
                    a, a.generation, site, video, ep)) {
                return;
            }
            if (handleAutoPlayTerminalFailure(a, ep)) return;
            a.toast("Emby 直播频道账户无效");
            return;
        }
        final int ticket = a.generation;
        final int resolveSerial = ++a.playbackResolveSerial;
        final boolean timedLive =
                a.isTvDevice() && a.liveSession != null && ep.media.optBoolean("live");
        final Runnable timeout =
                () -> failLiveResolve(a, ticket, resolveSerial, site, video, ep, "Emby 直播起播超时");
        if (timedLive) {
            try {
                ep.media.put("_liveResolveStarted", android.os.SystemClock.elapsedRealtime());
            } catch (org.json.JSONException ignored) {
            }
            a.ui.postDelayed(timeout, LiveQualityPolicy.liveStartupTimeout(ep.media));
        }
        if (a.playStatus != null && a.current != null && a.current.player) {
            a.playStatus.setText("正在打开 Emby 直播流…");
        } else if (!ep.media.optBoolean("_liveAutoPlayLaunch", false)) {
            a.toast("正在打开 Emby 直播流…");
        }
        a.worker.execute(
                () -> {
                    try {
                        com.pilipala.emby.EmbyLibrary lib =
                                com.pilipala.emby.EmbyAccounts.open(
                                        a, com.pilipala.emby.EmbyLibrary.PREFIX + acct);
                        org.json.JSONObject resolved = lib.resolveLiveChannel(embyLiveUrl, false);
                        String streamUrl = resolved.optString("url", "").trim();
                        if (streamUrl.isEmpty()) {
                            throw new IOException("Emby 未返回直播流地址");
                        }
                        org.json.JSONObject embySession = resolved.optJSONObject("embySession");
                        org.json.JSONObject headerObj = resolved.optJSONObject("header");
                        a.ui.post(
                                () -> {
                                    a.ui.removeCallbacks(timeout);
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
                                    site.api = com.pilipala.emby.EmbyLibrary.PREFIX + acct;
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
                                    a.ui.removeCallbacks(timeout);
                                    if (a.isFinishing()
                                            || ticket != a.generation
                                            || resolveSerial != a.playbackResolveSerial
                                            || !ownsLiveAttempt(a, ep)) return;
                                    if (timedLive) {
                                        failLiveResolve(
                                                a,
                                                ticket,
                                                resolveSerial,
                                                site,
                                                video,
                                                ep,
                                                "Emby 直播打开失败");
                                    } else if (!PlaybackController.tryAdvanceQualityOrLiveStream(
                                            a, ticket, site, video, ep)) {
                                        if (!handleAutoPlayTerminalFailure(a, ep)) {
                                            a.toast("Emby 直播打开失败：" + a.message(ex));
                                        }
                                    }
                                });
                    }
                });
    }

    static void failLiveResolve(
            MainActivity a,
            int ticket,
            int serial,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode episode,
            String reason) {
        if (a.isFinishing()
                || a.generation != ticket
                || a.playbackResolveSerial != serial
                || !ownsLiveAttempt(a, episode)) return;
        PlaybackController.stopWeb(a);
        PlaybackController.clearPlaybackLoading(a);
        if (PlaybackController.tryAdvanceQualityOrLiveStream(a, ticket, site, video, episode))
            return;
        if (handleAutoPlayTerminalFailure(a, episode)) return;
        try {
            episode.media.put("_liveResolveFailure", reason);
        } catch (org.json.JSONException ignored) {
        }
        MainActivity.Screen terminal =
                new MainActivity.Screen(
                        () -> PlaybackController.playerPage(a, site, video, episode));
        terminal.player = true;
        a.openScreenNow(terminal, a.current == null || !a.current.player);
    }

    static boolean isLive(MainActivity a) {
        return a.playbackControls != null && "live".equals(a.playbackControls.site.key);
    }

    static final String TV_LIVE_PLAY_STATUS = "正在直播 · ↑↓ 换台 · OK 频道列表 · → 线路与设置";

    static boolean isTvLivePlayback(MainActivity a) {
        return a.liveOsd != null && a.isTvDevice() && isLive(a) && a.liveOsd.owns(a.liveSession);
    }

    static void attachLiveOsd(MainActivity a, boolean live) {
        if (a.liveOsd != null && (!live || !a.liveOsd.owns(a.liveSession))) {
            a.liveOsd.dispose();
            a.liveOsd = null;
        }
        if (!live) return;
        if (a.liveOsd == null) a.liveOsd = new TvLiveOsd(a, a.liveSession);
        a.liveOsd.attach(a.root);
        a.liveOsd.onPlayerAttached(a.liveSession.index);
        if (a.restoredLiveLine == a.liveSession) a.liveOsd.status("已恢复上次线路");
        a.restoredLiveLine = null;
    }

    static boolean liveStep(MainActivity a, int direction) {
        LiveSession session = a.liveSession;
        if (session == null || !session.queueStep(direction)) return false;
        if (isTvLivePlayback(a)) a.liveOsd.preview(session.peekQueuedTarget());
        scheduleLiveStep(a, session, isTvLivePlayback(a) ? TvLiveInputPolicy.STEP_SETTLE_MS : 240L);
        return true;
    }

    private static void scheduleLiveStep(MainActivity a, LiveSession session, long delayMs) {
        removeLiveStepCallback(a);
        MainActivity.Screen screen = a.current;
        final int ticket = a.generation;
        final int playback = a.playbackSessionId;
        a.pendingLiveStep =
                new Runnable() {
                    @Override
                    public void run() {
                        if (a.pendingLiveStep != this) return;
                        a.pendingLiveStep = null;
                        a.liveStepInput.reset();
                        int target = session.takeQueuedStep();
                        if (a.liveSession != session
                                || a.current != screen
                                || a.isFinishing()
                                || a.isDestroyed()
                                || !isLive(a)
                                || a.playbackControls.dialogOpen
                                || TvLiveChannelDrawer.isShowing()
                                || ticket != a.generation
                                || playback != a.playbackSessionId
                                || target < 0) {
                            if (a.liveSession == session && isTvLivePlayback(a))
                                a.liveOsd.cancelPreview();
                            return;
                        }
                        if (target != session.index) tuneLive(a, target, AUTO_QUALITY);
                        if (isTvLivePlayback(a)) a.liveOsd.cancelPreview();
                    }
                };
        a.ui.postDelayed(a.pendingLiveStep, delayMs);
    }

    private static void removeLiveStepCallback(MainActivity a) {
        if (a.pendingLiveStep != null) a.ui.removeCallbacks(a.pendingLiveStep);
        a.pendingLiveStep = null;
    }

    static void cancelLiveStep(MainActivity a) {
        removeLiveStepCallback(a);
        a.liveStepInput.reset();
        if (a.liveSession != null && a.liveSession.takeQueuedStep() >= 0 && isTvLivePlayback(a)) {
            a.liveOsd.cancelPreview();
        }
    }

    static void tuneLive(MainActivity a, int index, int qualityIdx) {
        tuneLive(a, index, qualityIdx, null);
    }

    static void tuneLive(MainActivity a, int index, int qualityIdx, String explicitGroupName) {
        if (a.liveSession == null || index < 0 || index >= a.liveSession.channels.size()) return;
        LiveCatalog.Channel channel = a.liveSession.channels.get(index);
        if (channel.streams.isEmpty()) return;
        if (qualityIdx >= 0) PlaybackControls.markSleepTimerInPlaceSwitch();
        playLive(
                a,
                a.liveSession.source,
                channel,
                channel.streams.get(0),
                qualityIdx,
                qualityIdx >= 0,
                false,
                explicitGroupName);
    }

    static void retryLiveChannel(MainActivity a) {
        LiveSession session = a.liveSession;
        if (session == null || session.index < 0 || session.index >= session.channels.size())
            return;
        int previous =
                a.playbackControls == null
                        ? AUTO_QUALITY
                        : liveQualityIndex(
                                a.playbackControls,
                                liveQualityChoices(a.playbackControls).length());
        LiveCatalog.Channel channel = session.channels.get(session.index);
        if (channel.streams.isEmpty()) return;
        playLive(a, session.source, channel, channel.streams.get(0), previous, false);
    }

    static void chooseLiveChannel(MainActivity a) {
        if (a == null || a.liveSession == null) return;
        clearLiveNumber(a);
        cancelLiveStep(a);
        if (a.isTvDevice()) {
            if (a.liveOsd != null) a.liveOsd.dismissBanner();
            TvLiveChannelDrawer.show(a);
            return;
        }
        LiveSession owner = a.liveSession;
        PlaybackControls controls = a.playbackControls;
        if (controls == null) return;
        List<LiveCatalog.Channel> choices = new ArrayList<>(owner.channels);
        String[] labels = new String[choices.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = (i + 1) + " · " + choices.get(i).name;
        controls.choose(
                "选择频道",
                labels,
                owner.index,
                i -> {
                    if (a.playbackControls == controls
                            && a.liveSession == owner
                            && i >= 0
                            && i < choices.size())
                        tuneLive(a, owner.channels.indexOf(choices.get(i)), AUTO_QUALITY);
                });
    }

    static void chooseLiveStream(MainActivity a) {
        if (a.liveSession == null || a.liveSession.index < 0 || a.playbackControls == null) return;
        PlaybackControls owner = a.playbackControls;
        LiveSession session = a.liveSession;
        int index = session.index;
        org.json.JSONArray choices = liveQualityChoices(owner);
        if (choices.length() <= 1) {
            owner.message("此频道只有当前可播线路。");
            return;
        }
        String[] labels = new String[choices.length()];
        for (int i = 0; i < labels.length; i++) {
            org.json.JSONObject row = choices.optJSONObject(i);
            labels[i] = row == null ? "线路 " + (i + 1) : row.optString("name", "线路 " + (i + 1));
        }
        owner.choose(
                "直播线路",
                labels,
                liveQualityIndex(owner, labels.length),
                i -> {
                    if (a.playbackControls == owner
                            && a.liveSession == session
                            && session.index == index) {
                        tuneLive(a, index, i);
                    }
                });
    }

    static org.json.JSONArray liveQualityChoices(PlaybackControls owner) {
        org.json.JSONArray result =
                owner == null || owner.resolved == null
                        ? null
                        : owner.resolved.media.optJSONArray("qualities");
        return result != null ? result : new org.json.JSONArray();
    }

    static int liveQualityIndex(PlaybackControls owner, int count) {
        return LiveQualityPolicy.checkedQualityIndex(
                owner.resolved == null ? null : owner.resolved.media, count);
    }

    static void showEpgAndCatchupDialog(MainActivity a) {
        LiveSession session = a == null ? null : a.liveSession;
        if (session == null || session.index < 0 || session.index >= session.channels.size()) {
            if (a != null) a.toast("当前没有可查询节目单的直播频道");
            return;
        }
        clearLiveNumber(a);
        cancelLiveStep(a);
        if (a.liveOsd != null) a.liveOsd.dismissBanner();
        TvLiveEpgDialog.show(a, session, session.channels.get(session.index), true);
    }

    static void showEpgAndCatchupDialog(
            MainActivity a, LiveSession session, LiveCatalog.Channel channel) {
        if (session != null && channel != null) TvLiveEpgDialog.show(a, session, channel, false);
    }

    static void tuneFromGuide(MainActivity a, LiveSession session, LiveCatalog.Channel channel) {
        if (a.liveSession != session || !session.channels.contains(channel)) return;
        LiveCatalog.Stream previous = session.returnStreamFor(channel);
        int quality = AUTO_QUALITY;
        if (previous != null) {
            String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
            quality =
                    LiveQualityPolicy.qualityIndex(
                            LiveQualityPolicy.selectableLines(
                                    channel.streams, udpxy, LocalProxy::rewrite),
                            AUTO_QUALITY,
                            previous);
        }
        // Restoring a transient fallback must not create a manual preference.
        playLive(a, session.source, channel, channel.streams.get(0), quality, false);
    }

    static void playCatchupProgram(
            MainActivity a, LiveCatalog.Channel channel, LiveEpgService.Program program) {
        if (channel == null
                || channel.streams.isEmpty()
                || program == null
                || a.liveSession == null
                || !a.liveSession.channels.contains(channel)) return;
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        int preferredStreamIdx = channel.streams.indexOf(a.liveSession.returnStreamFor(channel));
        if (a.pendingLiveAttempt != null
                && a.pendingLiveAttempt.liveSession == a.liveSession
                && a.pendingLiveAttempt.channel == channel
                && a.pendingLiveAttempt.activeStream != null) {
            int exactIdx = channel.streams.indexOf(a.pendingLiveAttempt.activeStream);
            if (exactIdx >= 0) preferredStreamIdx = exactIdx;
        }
        if (preferredStreamIdx < 0
                && a.playbackControls != null
                && a.playbackControls.resolved != null) {
            org.json.JSONArray qs = a.playbackControls.resolved.media.optJSONArray("qualities");
            int qIdx =
                    LiveQualityPolicy.checkedQualityIndex(
                            a.playbackControls.resolved.media, qs == null ? 0 : qs.length());
            org.json.JSONObject activeQ = qs != null && qIdx >= 0 ? qs.optJSONObject(qIdx) : null;
            String activeUrl = activeQ == null ? "" : activeQ.optString("url", "");
            org.json.JSONObject activeHdrs =
                    activeQ == null ? null : activeQ.optJSONObject("headers");
            if (!activeUrl.isEmpty()) {
                for (int i = 0; i < channel.streams.size(); i++) {
                    LiveCatalog.Stream st = channel.streams.get(i);
                    if (st == null || st.url == null) continue;
                    String rw =
                            LocalProxy.rewrite(
                                    LiveQualityPolicy.rewriteMulticastUrl(st.url, udpxy));
                    if (activeUrl.equals(rw) || activeUrl.equals(st.url)) {
                        if (preferredStreamIdx < 0) preferredStreamIdx = i;
                        if (headersMatchJson(st.headers, activeHdrs)) {
                            preferredStreamIdx = i;
                            break;
                        }
                    }
                }
            }
        }
        LiveEpgService.CatchupCandidate matched =
                LiveEpgService.resolveCatchupStream(
                        channel, udpxy, preferredStreamIdx, program.startMs, program.stopMs, null);
        if (matched == null) {
            a.toast("当前频道没有支持该节目回看的线路");
            return;
        }
        Cms.Site site = new Cms.Site();
        site.key = "live";
        CloudTvManagedSites.rememberLive(a, site);
        a.playbackResolveSerial++;
        a.pendingLiveAttempt = null;
        a.liveSession.enterReplay(channel, preferredStreamIdx);
        site.name = "回看";
        site.api = matched.url;
        site.type = 1;
        site.headers.putAll(matched.headers);
        Cms.Video video = new Cms.Video();
        video.title = channel.name + " · 回看：" + program.title;
        Cms.Episode ep = new Cms.Episode();
        ep.name = program.title;
        ep.url = matched.url;
        ep.headers.putAll(matched.headers);
        try {
            ep.media.put("live", false);
            ep.media.put("catchupReplay", true);
        } catch (Exception ignored) {
        }
        a.resumeAt = 0;
        openLivePlayerScreen(a, site, video, ep);
    }

    private static boolean headersMatchJson(
            java.util.Map<String, String> streamHeaders, org.json.JSONObject jsonHeaders) {
        int mapCount = streamHeaders == null ? 0 : streamHeaders.size();
        int jsonCount = jsonHeaders == null ? 0 : jsonHeaders.length();
        if (mapCount == 0 && jsonCount == 0) return true;
        if (mapCount != jsonCount || streamHeaders == null || jsonHeaders == null) return false;
        for (java.util.Map.Entry<String, String> e : streamHeaders.entrySet()) {
            String v = jsonHeaders.optString(e.getKey(), null);
            if (v == null || !v.equals(e.getValue())) return false;
        }
        return true;
    }

    static void clearLiveNumber(MainActivity a) {
        TvLiveChannelDrawer.clearNumber(a);
        a.ui.removeCallbacks(a.tuneLiveNumber);
        if (a.liveSession != null) a.liveSession.clear();
        if (a.liveOsd != null) {
            a.liveOsd.clearNumber();
        }
        if (a.root != null) {
            View old = a.root.findViewWithTag("live-number");
            if (old instanceof TvLiveNumberInput) ((TvLiveNumberInput) old).clear();
            else if (old != null) a.root.removeView(old);
        }
    }

    static void commitLiveNumber(MainActivity a) {
        if (!TvLiveInputPolicy.acceptsNumber(
                a.liveSession != null,
                isLive(a),
                a.playbackControls != null && a.playbackControls.dialogOpen,
                TvLiveChannelDrawer.isShowing())) {
            clearLiveNumber(a);
            return;
        }
        cancelLiveStep(a);
        int index = a.liveSession.selectedNumber();
        clearLiveNumber(a);
        if (index >= 0) {
            tuneLive(a, index, AUTO_QUALITY, "");
        } else a.toast("没有这个频道号");
    }

    static boolean liveKey(MainActivity a, KeyEvent event) {
        if (!isLive(a)
                || a.miniMode
                || a.liveSession == null
                || a.playbackControls.dialogOpen
                || TvLiveChannelDrawer.isShowing()) return false;
        if (isTvLivePlayback(a)) return tvLiveKey(a, event);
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
                cancelLiveStep(a);
                a.liveSession.digit(digit);
                TextView label = (TextView) a.root.findViewWithTag("live-number");
                if (label == null) {
                    label = a.text("", TvLiveStyle.T_TITLE, TvLiveStyle.TEXT);
                    label.setTag("live-number");
                    label.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
                    label.setBackground(TvLiveStyle.panel(a, TvLiveStyle.PANEL_RADIUS));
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
        boolean confirm = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        boolean terminalErr =
                a.playerChrome != null
                        && (a.playerChrome.terminalError
                                || a.playerChrome.isErrorCardFocused(a.getCurrentFocus()));
        if (!terminalErr && a.liveSession.digits.isEmpty() && key == KeyEvent.KEYCODE_MENU) {
            if (MainActivity.isMenuShortPress(
                    event.getAction(), event.isCanceled(), event.getFlags())) {
                chooseLiveChannel(a);
            }
            return true;
        }
        if (!a.controlsVisible
                && !terminalErr
                && a.liveSession.digits.isEmpty()
                && (key == KeyEvent.KEYCODE_DPAD_LEFT || confirm)) {
            if (down && event.getRepeatCount() == 0) {
                chooseLiveChannel(a);
            }
            return true;
        }
        boolean up =
                key == KeyEvent.KEYCODE_CHANNEL_UP
                        || (!a.controlsVisible && !terminalErr && key == KeyEvent.KEYCODE_DPAD_UP);
        boolean lower =
                key == KeyEvent.KEYCODE_CHANNEL_DOWN
                        || (!a.controlsVisible
                                && !terminalErr
                                && key == KeyEvent.KEYCODE_DPAD_DOWN);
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

    private static boolean tvLiveKey(MainActivity a, KeyEvent event) {
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = down && event.getRepeatCount() == 0;
        boolean confirm = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        if (key == KeyEvent.KEYCODE_BACK && a.liveOsd.handlePreviewBack(event)) return true;
        if (a.liveOsd.terminalShowing()) return false;
        boolean errorFocused =
                a.playerChrome != null
                        && (a.playerChrome.terminalError
                                || a.playerChrome.isErrorCardFocused(a.getCurrentFocus()));
        if (errorFocused
                && (confirm
                        || key == KeyEvent.KEYCODE_DPAD_LEFT
                        || key == KeyEvent.KEYCODE_DPAD_UP
                        || key == KeyEvent.KEYCODE_DPAD_DOWN
                        || key == KeyEvent.KEYCODE_MENU
                        || key == KeyEvent.KEYCODE_BACK)) return false;

        if (first
                && (TvLiveNumberInput.digitForKey(key) >= 0
                        || key == KeyEvent.KEYCODE_MENU
                        || key == KeyEvent.KEYCODE_INFO
                        || key == KeyEvent.KEYCODE_GUIDE
                        || key == KeyEvent.KEYCODE_BOOKMARK
                        || key == KeyEvent.KEYCODE_PROG_YELLOW)) {
            cancelLiveStep(a);
        }
        if (a.liveOsd.handleNumber(event)) return true;

        if (key == KeyEvent.KEYCODE_MENU) {
            if (first) a.liveMenuLongDownTime = -1L;
            boolean held =
                    event.isLongPress()
                            || event.getRepeatCount() > 0
                                    && event.getEventTime() - event.getDownTime()
                                            >= android.view.ViewConfiguration.getLongPressTimeout();
            if (down && held && a.liveMenuLongDownTime != event.getDownTime()) {
                a.liveMenuLongDownTime = event.getDownTime();
                openLiveTools(a);
            }
            if (MainActivity.isMenuShortPress(
                            event.getAction(), event.isCanceled(), event.getFlags())
                    && a.liveMenuLongDownTime != event.getDownTime()) chooseLiveChannel(a);
            return true;
        }
        if (!a.controlsVisible && (key == KeyEvent.KEYCODE_DPAD_LEFT || confirm)) {
            if (first) chooseLiveChannel(a);
            return true;
        }
        if (!a.controlsVisible && key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (first) openLiveTools(a);
            return true;
        }

        boolean previous =
                key == KeyEvent.KEYCODE_CHANNEL_DOWN
                        || !a.controlsVisible && key == KeyEvent.KEYCODE_DPAD_UP;
        boolean next =
                key == KeyEvent.KEYCODE_CHANNEL_UP
                        || !a.controlsVisible && key == KeyEvent.KEYCODE_DPAD_DOWN;
        if (previous || next) {
            int direction = previous ? -1 : 1;
            if ((key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN)
                    && lineMemory(a).reverseSteps()) direction = -direction;
            stepKey(a, event, direction);
            return true;
        }
        if (key == KeyEvent.KEYCODE_INFO || key == KeyEvent.KEYCODE_GUIDE) {
            if (first) {
                if (key == KeyEvent.KEYCODE_GUIDE || a.liveOsd.openInfo())
                    showEpgAndCatchupDialog(a);
                else a.liveOsd.showBanner(a.liveSession.index, !a.prepared);
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_BOOKMARK || key == KeyEvent.KEYCODE_PROG_YELLOW) {
            if (first
                    && a.liveSession.index >= 0
                    && a.liveSession.index < a.liveSession.channels.size()) {
                boolean favorite =
                        LivePreferences.toggleFavorite(
                                a, a.liveSession.channels.get(a.liveSession.index));
                LivePreferences.refreshSession(a, a.liveSession);
                if (a.liveSession.index >= 0
                        && a.liveSession.index < a.liveSession.channels.size()) {
                    TvV17LiveScreen.rememberLiveChannel(
                            a.liveSession.source,
                            a.liveSession,
                            a.liveSession.channels.get(a.liveSession.index));
                }
                a.liveOsd.refreshActiveGroup();
                a.liveOsd.status(favorite ? "已收藏" : "已取消收藏");
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_BACK && a.liveOsd.hidesBannerOnBack()) {
            if (!down && !event.isCanceled()) {
                cancelLiveStep(a);
                a.liveOsd.dismissBanner();
            }
            return true;
        }
        return false;
    }

    private static void stepKey(MainActivity a, KeyEvent event, int direction) {
        LiveSession session = a.liveSession;
        int key = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (!a.liveStepInput.release(key)) return;
            if (!event.isCanceled()) scheduleLiveStep(a, session, TvLiveInputPolicy.STEP_SETTLE_MS);
            else {
                cancelLiveStep(a);
                a.liveOsd.showBanner(session.index, !a.prepared);
            }
            return;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return;
        boolean first = event.getRepeatCount() == 0;
        long timeout = a.liveStepInput.press(key, !first, event.getEventTime());
        if (timeout == 0L) return;
        if (first) clearLiveNumber(a);
        if (session.queueStep(direction)) a.liveOsd.preview(session.peekQueuedTarget());
        scheduleLiveStep(a, session, timeout);
    }

    private static void openLiveTools(MainActivity a) {
        clearLiveNumber(a);
        cancelLiveStep(a);
        a.liveOsd.dismissBanner();
        TvLiveQuickPanel.show(a);
    }
}
