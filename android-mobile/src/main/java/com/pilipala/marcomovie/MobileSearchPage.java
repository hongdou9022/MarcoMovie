package com.pilipala.marcomovie;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Mobile multi-source concurrent Search Page (Day/Night {@link MobileTheme} + {@link MobileIcons} +
 * {@link MobileMotion}):
 * - Native soft-keyboard borderless search bar ({@link MobileSectionGroup#searchBar}) with
 *   auto-focus on fresh empty entry, {@link MobileMotion#shakeInvalid} on empty submit, 1-tap
 *   clipboard paste, and {@link MobileBottomSheet#showConfirm}-guarded search history
 * - Reversible site filter pills (tapping the active site filter toggles back to {@code 全部}) and
 *   helpful 0-hit recovery CTA
 * - Isolates every query inside a dedicated {@link SearchSession} verified against space, config,
 *   engine epoch, generation, and page validity before updating results or cache.
 * - Optional title purification ({@link EpisodeNameCleaner#cleanSearchTitle}).
 */
final class MobileSearchPage {
    private static final int RESULTS_PER_PAGE = 24;

    static final class Hit {
        final Cms.Site site;
        final Cms.Video video;

        Hit(Cms.Site site, Cms.Video video) {
            this.site = site;
            this.video = video;
        }
    }

    /** Per-query isolated state preventing late callbacks from mixing into newer queries. */
    static final class SearchSession {
        final long querySeq;
        long pageToken;
        // A Screen survives the poster transition, but its generation and view tree may change.
        // Never keep a discarded Activity or a hidden renderer alive through the static cache.
        private WeakReference<MainActivity.Screen> owner;
        private WeakReference<Runnable> renderer;
        final String keyword;
        final boolean privateMode;
        final Object config;
        final int engineEpoch;
        int generation;
        final int totalSites;
        final boolean exactMode;
        private final List<Hit> hits = new ArrayList<>();
        private int doneCount;
        private String status = "";
        private String selectedSiteFilter = "";
        private int resultPage;
        private final Map<String, SearchRanking.TitleRank> titleRanks = new LinkedHashMap<>();
        volatile boolean cancelled;
        volatile boolean preservedOnExit;
        volatile boolean paused;
        volatile boolean stopped;
        volatile ExecutorService pool;
        volatile SearchCoordinator coordinator;

        SearchSession(
                long querySeq,
                long pageToken,
                String keyword,
                boolean privateMode,
                Object config,
                int engineEpoch,
                int generation,
                int totalSites) {
            this(
                    querySeq,
                    pageToken,
                    keyword,
                    privateMode,
                    config,
                    engineEpoch,
                    generation,
                    totalSites,
                    false);
        }

        SearchSession(
                long querySeq,
                long pageToken,
                String keyword,
                boolean privateMode,
                Object config,
                int engineEpoch,
                int generation,
                int totalSites,
                boolean exactMode) {
            this.querySeq = querySeq;
            this.pageToken = pageToken;
            this.keyword = keyword == null ? "" : keyword;
            this.privateMode = privateMode;
            this.config = config;
            this.engineEpoch = engineEpoch;
            this.generation = generation;
            this.totalSites = Math.max(0, totalSites);
            this.exactMode = exactMode;
            this.status = (exactMode ? "精准匹配：正在并发检索 " : "正在并发检索 ") + this.totalSites + " 个片源…";
        }

        // Navigation, batch delivery and rebinding all run on the UI thread.
        boolean bind(
                MainActivity.Screen screen, long token, int currentGeneration, Runnable update) {
            if (screen == null || (owner != null && owner.get() != screen)) return false;
            owner = new WeakReference<>(screen);
            renderer = new WeakReference<>(update);
            pageToken = token;
            generation = currentGeneration;
            return true;
        }

        boolean unbind(MainActivity.Screen screen, long token) {
            if (owner == null || owner.get() != screen || pageToken != token) return false;
            renderer = null;
            return true;
        }

        synchronized boolean isComplete() {
            return stopped || doneCount >= totalSites;
        }

        synchronized boolean isActive() {
            return !cancelled && !stopped && doneCount < totalSites;
        }

        synchronized boolean pause() {
            if (cancelled || stopped || paused || doneCount >= totalSites) {
                return false;
            }
            paused = true;
            SearchCoordinator c = coordinator;
            if (c != null) c.pause();
            status = buildStatusLocked();
            return true;
        }

        synchronized boolean resume() {
            if (cancelled || stopped || !paused || doneCount >= totalSites) {
                return false;
            }
            paused = false;
            SearchCoordinator c = coordinator;
            if (c != null) c.resume();
            status = buildStatusLocked();
            return true;
        }

        synchronized boolean stop() {
            if (cancelled || stopped || doneCount >= totalSites) {
                return false;
            }
            stopped = true;
            paused = false;
            SearchCoordinator c = coordinator;
            coordinator = null;
            if (c != null) c.close();
            ExecutorService p = pool;
            pool = null;
            if (p != null) p.shutdownNow();
            status = buildStatusLocked();
            return true;
        }

        private String buildStatusLocked() {
            String prefix = exactMode ? "精准匹配 · " : "";
            if (stopped) {
                return prefix
                        + "已结束检索 · 已完成 "
                        + doneCount
                        + "/"
                        + totalSites
                        + " 个片源 · 命中 "
                        + hits.size()
                        + " 条结果";
            }
            if (paused) {
                return prefix
                        + "已暂停 · 已检索 "
                        + doneCount
                        + "/"
                        + totalSites
                        + " 个片源 · 命中 "
                        + hits.size()
                        + " 条结果";
            }
            if (doneCount >= totalSites) {
                return prefix
                        + "检索完成 "
                        + doneCount
                        + "/"
                        + totalSites
                        + " 个片源 · 共命中 "
                        + hits.size()
                        + " 条结果";
            }
            return prefix
                    + "已检索 "
                    + doneCount
                    + "/"
                    + totalSites
                    + " 个片源 · 命中 "
                    + hits.size()
                    + " 条结果";
        }

        synchronized boolean matchesContext(boolean curPrivate, Object curConfig, int curEpoch) {
            return privateMode == curPrivate && config == curConfig && engineEpoch == curEpoch;
        }

        synchronized boolean acceptSiteBatch(
                long activeSeq,
                long activePageToken,
                boolean curPrivate,
                Object curConfig,
                int curEpoch,
                int curGeneration,
                List<Hit> batch) {
            if (cancelled
                    || stopped
                    || querySeq != activeSeq
                    || pageToken != activePageToken
                    || privateMode != curPrivate
                    || config != curConfig
                    || engineEpoch != curEpoch
                    || generation != curGeneration) {
                return false;
            }
            if (batch != null && !batch.isEmpty()) {
                if (exactMode) {
                    for (int i = 0; i < batch.size(); i++) {
                        Hit h = batch.get(i);
                        if (h != null
                                && h.video != null
                                && SearchRanking.isExactTitleMatch(h.video.title, keyword)) {
                            hits.add(h);
                        }
                    }
                } else {
                    hits.addAll(batch);
                }
            }
            doneCount = Math.min(totalSites, doneCount + 1);
            if (doneCount >= totalSites) {
                coordinator = null;
                paused = false;
            }
            status = buildStatusLocked();
            return true;
        }

        synchronized List<Hit> snapshotHits() {
            return new ArrayList<>(hits);
        }

        synchronized List<Hit> filteredHits() {
            if (selectedSiteFilter.isEmpty()) {
                return new ArrayList<>(hits);
            }
            List<Hit> out = new ArrayList<>();
            for (Hit h : hits) {
                if (selectedSiteFilter.equals(h.site.key)) {
                    out.add(h);
                }
            }
            return out;
        }

        synchronized Map<String, Integer> siteCounts() {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (Hit h : hits) {
                Integer prev = counts.get(h.site.key);
                counts.put(h.site.key, (prev == null ? 0 : prev) + 1);
            }
            return counts;
        }

        synchronized String status() {
            return status;
        }

        synchronized String selectedSiteFilter() {
            return selectedSiteFilter;
        }

        synchronized void setSelectedSiteFilter(String siteKey) {
            resultPage = 0;
            this.selectedSiteFilter = siteKey == null ? "" : siteKey;
        }

        synchronized boolean canRenderResults(boolean curPrivate, Object curConfig, int curEpoch) {
            return (!cancelled || preservedOnExit)
                    && matchesContext(curPrivate, curConfig, curEpoch);
        }

        synchronized void markPreservedOnExit() {
            preservedOnExit = true;
            status =
                    (exactMode ? "精准匹配 · " : "")
                            + "已保留 "
                            + hits.size()
                            + " 条结果（已完成 "
                            + doneCount
                            + "/"
                            + totalSites
                            + " 源）";
        }

        synchronized boolean hasHits() {
            return !hits.isEmpty();
        }

        void cancelPool() {
            cancelled = true;
            renderer = null;
            ExecutorService p = pool;
            pool = null;
            if (p != null) {
                p.shutdownNow();
            }
            SearchCoordinator c = coordinator;
            coordinator = null;
            if (c != null) {
                c.close();
            }
        }
    }

    /**
     * Pure incremental-append planner used by {@link #render} to avoid tearing down the
     * {@link ScrollView} and rebuilding already-visible result cards when additional concurrent
     * sources arrive (#45). Preserves scroll position and click-target view identity across batches.
     */
    static final class IncrementalResultPlan {
        static final class Diff {
            final boolean fullRebuild;
            final int appendFromIndex;

            Diff(boolean fullRebuild, int appendFromIndex) {
                this.fullRebuild = fullRebuild;
                this.appendFromIndex = appendFromIndex;
            }
        }

        private long boundQuerySeq = -1L;
        private String boundFilter = "";
        private boolean boundSidebar;
        private boolean boundExactMode;
        private int processedHitCount;
        int fullRebuildCount;
        int incrementalUpdateCount;

        void reset() {
            boundQuerySeq = -1L;
            boundFilter = "";
            boundExactMode = false;
            processedHitCount = 0;
        }

        Diff planUpdate(long querySeq, String filter, boolean useSidebar, int totalHits) {
            return planUpdate(querySeq, filter, useSidebar, boundExactMode, totalHits);
        }

        Diff planUpdate(
                long querySeq,
                String filter,
                boolean useSidebar,
                boolean exactMode,
                int totalHits) {
            String f = filter == null ? "" : filter;
            boolean needFull =
                    boundQuerySeq != querySeq
                            || !boundFilter.equals(f)
                            || boundSidebar != useSidebar
                            || boundExactMode != exactMode
                            || totalHits < processedHitCount;
            if (needFull) {
                boundQuerySeq = querySeq;
                boundFilter = f;
                boundSidebar = useSidebar;
                boundExactMode = exactMode;
                processedHitCount = totalHits;
                fullRebuildCount++;
                return new Diff(true, 0);
            }
            int from = processedHitCount;
            processedHitCount = totalHits;
            incrementalUpdateCount++;
            return new Diff(false, from);
        }
    }

    static final boolean DEFAULT_SEARCH_SIDEBAR = true;

    private interface SiteListCallback {
        void onReady(List<Cms.Site> sites);
    }

    private static final Map<String, Cms.Config> DEPOT_CONFIG_CACHE =
            Collections.synchronizedMap(new LinkedHashMap<String, Cms.Config>());
    private static final Set<String> SELECTED_DEPOT_URLS = new LinkedHashSet<>();
    private static final Set<String> SELECTED_SITE_KEYS = new LinkedHashSet<>();
    private static final List<SearchSourceGroup> ACTIVE_SCOPE_GROUPS = new ArrayList<>();
    private static String activeSearchGroupId = "";
    private static String hydratedPinnedScopeKey = "";
    private static boolean hydratedPrivateMode = false;
    private static final int MAX_PERSISTED_PINNED_SCOPES = 12;
    static final int MAX_GROUPS_PER_SCOPE = 24;
    static final int MAX_SITES_PER_GROUP = 200;
    private static final AtomicLong GROUP_ID_SEQ = new AtomicLong(1L);

    /** Immutable named search source group scoped to a subscription configuration. */
    static final class SearchSourceGroup {
        final String id;
        final String name;
        final Set<String> siteKeys;

        SearchSourceGroup(String id, String name, Collection<String> keys) {
            this.id = sanitizeGroupId(id);
            this.name = normalizeSearchGroupName(name);
            LinkedHashSet<String> clean = new LinkedHashSet<>();
            if (keys != null) {
                for (String k : keys) {
                    if (k != null && !k.trim().isEmpty() && clean.size() < MAX_SITES_PER_GROUP) {
                        clean.add(k.trim());
                    }
                }
            }
            this.siteKeys = Collections.unmodifiableSet(clean);
        }
    }

    /** Immutable snapshot of all saved search groups + active group ID for one subscription scope. */
    static final class ScopeSearchGroupState {
        final List<SearchSourceGroup> groups;
        final String activeGroupId;

        ScopeSearchGroupState(List<SearchSourceGroup> groups, String activeGroupId) {
            List<SearchSourceGroup> copy = new ArrayList<>();
            Set<String> seenIds = new LinkedHashSet<>();
            if (groups != null) {
                for (SearchSourceGroup g : groups) {
                    if (g == null
                            || g.id.isEmpty()
                            || g.name.isEmpty()
                            || g.siteKeys.isEmpty()
                            || !seenIds.add(g.id)) {
                        continue;
                    }
                    copy.add(g);
                    if (copy.size() >= MAX_GROUPS_PER_SCOPE) break;
                }
            }
            this.groups = Collections.unmodifiableList(copy);
            String candidateActive = activeGroupId == null ? "" : activeGroupId.trim();
            this.activeGroupId = seenIds.contains(candidateActive) ? candidateActive : "";
        }

        SearchSourceGroup activeGroup() {
            if (activeGroupId.isEmpty()) return null;
            for (SearchSourceGroup g : groups) {
                if (activeGroupId.equals(g.id)) return g;
            }
            return null;
        }
    }

    private static String sanitizeGroupId(String rawId) {
        if (rawId != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < rawId.length() && sb.length() < 32; i++) {
                char c = rawId.charAt(i);
                if ((c >= 'a' && c <= 'z')
                        || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9')
                        || c == '_'
                        || c == '-') {
                    sb.append(c);
                }
            }
            if (sb.length() > 0) return sb.toString();
        }
        return "grp_"
                + Long.toHexString(System.currentTimeMillis() & 0xffffffffL)
                + "_"
                + GROUP_ID_SEQ.getAndIncrement();
    }

    static String normalizeSearchGroupName(String rawName) {
        if (rawName == null) return "";
        String collapsed =
                rawName.replace('\n', ' ').replace('\r', ' ').trim().replaceAll("\\s+", " ");
        if (collapsed.length() > 24) {
            collapsed = collapsed.substring(0, 24).trim();
        }
        return collapsed;
    }

    static ScopeSearchGroupState decodeSearchGroupsForScope(String rawJson, String scopeKey) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return new ScopeSearchGroupState(Collections.<SearchSourceGroup>emptyList(), "");
        }
        String key = (scopeKey == null || scopeKey.trim().isEmpty()) ? "default" : scopeKey.trim();
        try {
            JSONObject root = new JSONObject(rawJson.trim());
            JSONObject scopeObj = root.optJSONObject(key);
            if (scopeObj == null) {
                return new ScopeSearchGroupState(Collections.<SearchSourceGroup>emptyList(), "");
            }
            String active = scopeObj.optString("active", "").trim();
            JSONArray arr = scopeObj.optJSONArray("groups");
            List<SearchSourceGroup> list = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length() && list.size() < MAX_GROUPS_PER_SCOPE; i++) {
                    JSONObject gObj = arr.optJSONObject(i);
                    if (gObj == null) continue;
                    String id = gObj.optString("id", "").trim();
                    String name = normalizeSearchGroupName(gObj.optString("name", ""));
                    JSONArray sitesArr = gObj.optJSONArray("sites");
                    if (id.isEmpty() || name.isEmpty() || sitesArr == null) continue;
                    List<String> keys = new ArrayList<>();
                    for (int j = 0;
                            j < sitesArr.length() && keys.size() < MAX_SITES_PER_GROUP;
                            j++) {
                        String sk = sitesArr.optString(j, "").trim();
                        if (!sk.isEmpty()) keys.add(sk);
                    }
                    if (!keys.isEmpty()) {
                        list.add(new SearchSourceGroup(id, name, keys));
                    }
                }
            }
            return new ScopeSearchGroupState(list, active);
        } catch (Exception ignored) {
            return new ScopeSearchGroupState(Collections.<SearchSourceGroup>emptyList(), "");
        }
    }

    static String encodeSearchGroupsForScope(
            String existingRawJson,
            String scopeKey,
            List<SearchSourceGroup> groups,
            String activeGroupId) {
        String key = (scopeKey == null || scopeKey.trim().isEmpty()) ? "default" : scopeKey.trim();
        LinkedHashMap<String, ScopeSearchGroupState> map = new LinkedHashMap<>();
        if (existingRawJson != null && existingRawJson.trim().startsWith("{")) {
            try {
                JSONObject prev = new JSONObject(existingRawJson.trim());
                Iterator<String> it = prev.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (k == null || k.trim().isEmpty() || key.equals(k)) continue;
                    ScopeSearchGroupState st = decodeSearchGroupsForScope(existingRawJson, k);
                    if (!st.groups.isEmpty()) {
                        map.put(k, st);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        ScopeSearchGroupState updated = new ScopeSearchGroupState(groups, activeGroupId);
        if (!updated.groups.isEmpty()) {
            map.put(key, updated);
        }
        while (map.size() > MAX_PERSISTED_PINNED_SCOPES) {
            String firstKey = map.keySet().iterator().next();
            map.remove(firstKey);
        }
        if (map.isEmpty()) return "";
        JSONObject out = new JSONObject();
        try {
            for (Map.Entry<String, ScopeSearchGroupState> e : map.entrySet()) {
                ScopeSearchGroupState st = e.getValue();
                JSONObject sObj = new JSONObject();
                sObj.put("active", st.activeGroupId);
                JSONArray gArr = new JSONArray();
                for (SearchSourceGroup g : st.groups) {
                    JSONObject gObj = new JSONObject();
                    gObj.put("id", g.id);
                    gObj.put("name", g.name);
                    JSONArray skArr = new JSONArray();
                    for (String sk : g.siteKeys) skArr.put(sk);
                    gObj.put("sites", skArr);
                    gArr.put(gObj);
                }
                sObj.put("groups", gArr);
                out.put(e.getKey(), sObj);
            }
        } catch (Exception ignored) {
            return "";
        }
        return out.toString();
    }

    static ScopeSearchGroupState upsertSearchGroup(
            ScopeSearchGroupState state,
            String groupIdOrNull,
            String rawName,
            Collection<String> siteKeys,
            boolean activate) {
        ScopeSearchGroupState base =
                state != null
                        ? state
                        : new ScopeSearchGroupState(Collections.<SearchSourceGroup>emptyList(), "");
        String cleanName = normalizeSearchGroupName(rawName);
        if (cleanName.isEmpty() || siteKeys == null) return base;
        String targetId =
                (groupIdOrNull != null && !groupIdOrNull.trim().isEmpty())
                        ? sanitizeGroupId(groupIdOrNull.trim())
                        : sanitizeGroupId(null);
        SearchSourceGroup fresh = new SearchSourceGroup(targetId, cleanName, siteKeys);
        if (fresh.siteKeys.isEmpty()) return base;
        List<SearchSourceGroup> next = new ArrayList<>();
        boolean replaced = false;
        for (SearchSourceGroup g : base.groups) {
            if (g.id.equals(fresh.id)) {
                next.add(fresh);
                replaced = true;
            } else {
                next.add(g);
            }
        }
        if (!replaced) {
            if (next.size() >= MAX_GROUPS_PER_SCOPE) {
                next.remove(0);
            }
            next.add(fresh);
        }
        String nextActive = activate ? fresh.id : base.activeGroupId;
        return new ScopeSearchGroupState(next, nextActive);
    }

    static ScopeSearchGroupState renameSearchGroup(
            ScopeSearchGroupState state, String groupId, String newName) {
        if (state == null || groupId == null || groupId.trim().isEmpty()) {
            return state != null
                    ? state
                    : new ScopeSearchGroupState(Collections.<SearchSourceGroup>emptyList(), "");
        }
        String cleanName = normalizeSearchGroupName(newName);
        if (cleanName.isEmpty()) return state;
        List<SearchSourceGroup> next = new ArrayList<>(state.groups.size());
        for (SearchSourceGroup g : state.groups) {
            if (groupId.trim().equals(g.id)) {
                next.add(new SearchSourceGroup(g.id, cleanName, g.siteKeys));
            } else {
                next.add(g);
            }
        }
        return new ScopeSearchGroupState(next, state.activeGroupId);
    }

    static ScopeSearchGroupState deleteSearchGroup(ScopeSearchGroupState state, String groupId) {
        if (state == null || groupId == null || groupId.trim().isEmpty()) {
            return state != null
                    ? state
                    : new ScopeSearchGroupState(Collections.<SearchSourceGroup>emptyList(), "");
        }
        String target = groupId.trim();
        List<SearchSourceGroup> next = new ArrayList<>();
        for (SearchSourceGroup g : state.groups) {
            if (!target.equals(g.id)) {
                next.add(g);
            }
        }
        String nextActive = target.equals(state.activeGroupId) ? "" : state.activeGroupId;
        return new ScopeSearchGroupState(next, nextActive);
    }

    static ScopeSearchGroupState toggleActiveSearchGroup(
            ScopeSearchGroupState state, String tappedGroupId) {
        if (state == null) {
            return new ScopeSearchGroupState(Collections.<SearchSourceGroup>emptyList(), "");
        }
        String clean = tappedGroupId == null ? "" : tappedGroupId.trim();
        if (clean.isEmpty() || clean.equals(state.activeGroupId)) {
            return new ScopeSearchGroupState(state.groups, "");
        }
        return new ScopeSearchGroupState(state.groups, clean);
    }

    /**
     * Resolves target sites to search when either a named {@link SearchSourceGroup} is active or
     * ad-hoc pinned sites are active. Never silently falls back to searching all sites when an
     * active named group currently matches 0 available sites.
     */
    static List<Cms.Site> resolveTargetSitesForSearch(
            List<Cms.Site> availableSearchableSites,
            ScopeSearchGroupState groupState,
            Set<String> adHocPinnedKeys) {
        if (availableSearchableSites == null || availableSearchableSites.isEmpty()) {
            return Collections.emptyList();
        }
        SearchSourceGroup activeGroup = groupState != null ? groupState.activeGroup() : null;
        if (activeGroup != null) {
            List<Cms.Site> out = new ArrayList<>();
            for (Cms.Site s : availableSearchableSites) {
                if (s != null
                        && s.searchable
                        && s.key != null
                        && activeGroup.siteKeys.contains(s.key)) {
                    out.add(s);
                }
            }
            return out;
        }
        Set<String> effPinned =
                resolveEffectiveSelectedSiteKeys(adHocPinnedKeys, availableSearchableSites);
        return filterSitesByPinnedSelection(availableSearchableSites, effPinned);
    }

    static void resetScopeMemory() {
        SELECTED_SITE_KEYS.clear();
        SELECTED_DEPOT_URLS.clear();
        ACTIVE_SCOPE_GROUPS.clear();
        DEPOT_CONFIG_CACHE.clear();
        activeSearchGroupId = "";
        hydratedPinnedScopeKey = "";
    }

    static int activeSearchGroupCount(MainActivity a) {
        if (a != null) {
            syncPinnedSitesForActiveConfig(a);
        }
        if (a == null || a.config == null) return 0;
        return ACTIVE_SCOPE_GROUPS.size();
    }

    private static ScopeSearchGroupState currentInMemoryGroupState() {
        return new ScopeSearchGroupState(ACTIVE_SCOPE_GROUPS, activeSearchGroupId);
    }

    private static void applyGroupStateInMemory(ScopeSearchGroupState state) {
        ACTIVE_SCOPE_GROUPS.clear();
        if (state != null) {
            ACTIVE_SCOPE_GROUPS.addAll(state.groups);
            activeSearchGroupId = state.activeGroupId;
        } else {
            activeSearchGroupId = "";
        }
    }

    private static void persistSearchGroupsIfAllowed(MainActivity a) {
        if (a == null || a.config == null || a.privateMode) return;
        String scopeKey = configScopeKey(a.configOrigin, a.config);
        hydratedPinnedScopeKey = "pub:" + scopeKey;
        hydratedPrivateMode = false;
        String prev = a.mobilePrefs().getString(Prefs.MOBILE_SEARCH_GROUPS_JSON, "");
        String encoded =
                encodeSearchGroupsForScope(
                        prev, scopeKey, ACTIVE_SCOPE_GROUPS, activeSearchGroupId);
        if (encoded.isEmpty()) {
            a.mobilePrefs().edit().remove(Prefs.MOBILE_SEARCH_GROUPS_JSON).apply();
        } else {
            a.mobilePrefs().edit().putString(Prefs.MOBILE_SEARCH_GROUPS_JSON, encoded).apply();
        }
    }

    /** Computes a non-sensitive scope key for persisting pinned search sites per subscription. */
    static String configScopeKey(String origin, Cms.Config config) {
        String cleanOrigin = origin == null ? "" : origin.trim();
        if (!cleanOrigin.isEmpty()) {
            return "o:" + WatchHistory.sha256Hex(cleanOrigin).substring(0, 16);
        }
        if (config != null && config.sites != null && !config.sites.isEmpty()) {
            List<String> keys = new ArrayList<>(config.sites.size());
            for (Cms.Site s : config.sites) {
                if (s != null && s.key != null && !s.key.trim().isEmpty()) {
                    keys.add(s.key.trim());
                }
            }
            if (!keys.isEmpty()) {
                Collections.sort(keys);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.min(40, keys.size()); i++) {
                    if (i > 0) sb.append('|');
                    sb.append(keys.get(i));
                }
                return "s:" + WatchHistory.sha256Hex(sb.toString()).substring(0, 16);
            }
        }
        return "default";
    }

    /** Decodes persisted fixed search site keys for {@code scopeKey} (pure-JVM). */
    static Set<String> decodePinnedSiteKeysForScope(String rawJson, String scopeKey) {
        Set<String> out = new LinkedHashSet<>();
        if (rawJson == null || rawJson.trim().isEmpty()) return out;
        String trimmed = rawJson.trim();
        try {
            if (trimmed.startsWith("[")) {
                JSONArray arr = new JSONArray(trimmed);
                for (int i = 0; i < arr.length(); i++) {
                    String k = arr.optString(i, "").trim();
                    if (!k.isEmpty()) out.add(k);
                }
                return out;
            }
            if (trimmed.startsWith("{")) {
                JSONObject obj = new JSONObject(trimmed);
                String key =
                        (scopeKey == null || scopeKey.trim().isEmpty())
                                ? "default"
                                : scopeKey.trim();
                JSONArray arr = obj.optJSONArray(key);
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String k = arr.optString(i, "").trim();
                        if (!k.isEmpty()) out.add(k);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Encodes fixed search site keys for {@code scopeKey} while preserving other scopes (pure-JVM). */
    static String encodePinnedSiteKeysForScope(
            String existingRawJson, String scopeKey, Set<String> siteKeys) {
        String key = (scopeKey == null || scopeKey.trim().isEmpty()) ? "default" : scopeKey.trim();
        LinkedHashMap<String, List<String>> map = new LinkedHashMap<>();
        if (existingRawJson != null && existingRawJson.trim().startsWith("{")) {
            try {
                JSONObject prev = new JSONObject(existingRawJson.trim());
                java.util.Iterator<String> it = prev.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (k == null || k.trim().isEmpty() || key.equals(k)) continue;
                    JSONArray arr = prev.optJSONArray(k);
                    if (arr == null || arr.length() == 0) continue;
                    List<String> list = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) {
                        String v = arr.optString(i, "").trim();
                        if (!v.isEmpty()) list.add(v);
                    }
                    if (!list.isEmpty()) map.put(k, list);
                }
            } catch (Exception ignored) {
            }
        }
        List<String> cleaned = new ArrayList<>();
        if (siteKeys != null) {
            Set<String> dedup = new LinkedHashSet<>();
            for (String k : siteKeys) {
                if (k != null && !k.trim().isEmpty() && dedup.add(k.trim())) {
                    cleaned.add(k.trim());
                }
            }
        }
        if (!cleaned.isEmpty()) {
            map.put(key, cleaned);
        }
        while (map.size() > MAX_PERSISTED_PINNED_SCOPES) {
            String firstKey = map.keySet().iterator().next();
            map.remove(firstKey);
        }
        if (map.isEmpty()) return "";
        JSONObject out = new JSONObject();
        try {
            for (Map.Entry<String, List<String>> e : map.entrySet()) {
                JSONArray arr = new JSONArray();
                for (String s : e.getValue()) arr.put(s);
                out.put(e.getKey(), arr);
            }
        } catch (Exception ignored) {
            return "";
        }
        return out.toString();
    }

    /** Returns only selected site keys that still exist and are searchable in {@code sites}. */
    static Set<String> resolveEffectiveSelectedSiteKeys(
            Set<String> rawSelectedKeys, List<Cms.Site> availableSearchableSites) {
        Set<String> out = new LinkedHashSet<>();
        if (rawSelectedKeys == null
                || rawSelectedKeys.isEmpty()
                || availableSearchableSites == null
                || availableSearchableSites.isEmpty()) {
            return out;
        }
        Set<String> availableKeys = new LinkedHashSet<>();
        for (Cms.Site s : availableSearchableSites) {
            if (s != null && s.searchable && s.key != null && !s.key.isEmpty()) {
                availableKeys.add(s.key);
            }
        }
        for (String k : rawSelectedKeys) {
            if (k != null && availableKeys.contains(k)) {
                out.add(k);
            }
        }
        return out;
    }

    /** Filters {@code availableSearchableSites} strictly to {@code effectivePinnedKeys} when non-empty. */
    static List<Cms.Site> filterSitesByPinnedSelection(
            List<Cms.Site> availableSearchableSites, Set<String> effectivePinnedKeys) {
        if (availableSearchableSites == null || availableSearchableSites.isEmpty()) {
            return Collections.emptyList();
        }
        if (effectivePinnedKeys == null || effectivePinnedKeys.isEmpty()) {
            return new ArrayList<>(availableSearchableSites);
        }
        List<Cms.Site> filtered = new ArrayList<>();
        for (Cms.Site s : availableSearchableSites) {
            if (s != null && s.searchable && s.key != null && effectivePinnedKeys.contains(s.key)) {
                filtered.add(s);
            }
        }
        return filtered;
    }

    /** Pure-JVM site picker filter supporting keyword substring and selected-only review mode. */
    static List<Cms.Site> filterScopeSitesByQuery(
            List<Cms.Site> scopeSites,
            String filterQuery,
            Set<String> selectedKeys,
            boolean onlySelected) {
        if (scopeSites == null || scopeSites.isEmpty()) return Collections.emptyList();
        String q = filterQuery == null ? "" : filterQuery.trim().toLowerCase(java.util.Locale.ROOT);
        List<Cms.Site> out = new ArrayList<>(scopeSites.size());
        for (Cms.Site s : scopeSites) {
            if (s == null) continue;
            if (onlySelected && (selectedKeys == null || !selectedKeys.contains(s.key))) {
                continue;
            }
            if (!q.isEmpty()) {
                String name = s.name == null ? "" : s.name.toLowerCase(java.util.Locale.ROOT);
                String key = s.key == null ? "" : s.key.toLowerCase(java.util.Locale.ROOT);
                String group = SourcePicker.siteGroup(s).toLowerCase(java.util.Locale.ROOT);
                if (!name.contains(q) && !key.contains(q) && !group.contains(q)) {
                    continue;
                }
            }
            out.add(s);
        }
        return out;
    }

    private static List<Cms.Site> collectAvailableSearchableSites(MainActivity a, Cms.Config cfg) {
        List<Cms.Site> out = new ArrayList<>();
        if (a == null || cfg == null || cfg.sites == null) return out;
        for (Cms.Site s : cfg.sites) {
            if (s != null && SourceController.available(a, cfg, s) && s.searchable) {
                out.add(s);
            }
        }
        return out;
    }

    private static void syncPinnedSitesForActiveConfig(MainActivity a) {
        if (a == null) return;
        if (a.config == null) {
            hydratedPrivateMode = a.privateMode;
            hydratedPinnedScopeKey = "";
            SELECTED_SITE_KEYS.clear();
            SELECTED_DEPOT_URLS.clear();
            ACTIVE_SCOPE_GROUPS.clear();
            activeSearchGroupId = "";
            return;
        }
        String diskScopeKey = configScopeKey(a.configOrigin, a.config);
        String effectiveScopeKey = (a.privateMode ? "priv:" : "pub:") + diskScopeKey;
        if (a.privateMode == hydratedPrivateMode
                && effectiveScopeKey.equals(hydratedPinnedScopeKey)) {
            return;
        }
        hydratedPrivateMode = a.privateMode;
        hydratedPinnedScopeKey = effectiveScopeKey;
        SELECTED_SITE_KEYS.clear();
        SELECTED_DEPOT_URLS.clear();
        ACTIVE_SCOPE_GROUPS.clear();
        activeSearchGroupId = "";
        if (a.privateMode) return;
        String raw = a.mobilePrefs().getString(Prefs.MOBILE_SEARCH_PINNED_SITES, "");
        Set<String> loaded = decodePinnedSiteKeysForScope(raw, diskScopeKey);
        if (!loaded.isEmpty()) {
            SELECTED_SITE_KEYS.addAll(
                    resolveEffectiveSelectedSiteKeys(
                            loaded, collectAvailableSearchableSites(a, a.config)));
        }
        String rawGroups = a.mobilePrefs().getString(Prefs.MOBILE_SEARCH_GROUPS_JSON, "");
        ScopeSearchGroupState groupState = decodeSearchGroupsForScope(rawGroups, diskScopeKey);
        applyGroupStateInMemory(groupState);
    }

    private static void persistPinnedSitesIfAllowed(MainActivity a) {
        if (a == null || a.config == null || a.privateMode) return;
        String scopeKey = configScopeKey(a.configOrigin, a.config);
        hydratedPinnedScopeKey = "pub:" + scopeKey;
        hydratedPrivateMode = false;
        Set<String> effective =
                resolveEffectiveSelectedSiteKeys(
                        SELECTED_SITE_KEYS, collectAvailableSearchableSites(a, a.config));
        String prev = a.mobilePrefs().getString(Prefs.MOBILE_SEARCH_PINNED_SITES, "");
        String encoded = encodePinnedSiteKeysForScope(prev, scopeKey, effective);
        if (encoded.isEmpty()) {
            a.mobilePrefs().edit().remove(Prefs.MOBILE_SEARCH_PINNED_SITES).apply();
        } else {
            a.mobilePrefs().edit().putString(Prefs.MOBILE_SEARCH_PINNED_SITES, encoded).apply();
        }
    }

    /** Short-TTL per-site search cache so re-searching or toggling modes is instant. */
    private static final long SITE_SEARCH_CACHE_TTL_MS = 180_000L;

    private static final int SITE_SEARCH_CACHE_MAX = 256;

    private static final class CachedSiteVideos {
        final long storedAtMs;
        final List<Cms.Video> videos;

        CachedSiteVideos(long storedAtMs, List<Cms.Video> videos) {
            this.storedAtMs = storedAtMs;
            this.videos = videos;
        }
    }

    private static final Map<String, CachedSiteVideos> SITE_SEARCH_CACHE =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, CachedSiteVideos>(64, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                Map.Entry<String, CachedSiteVideos> eldest) {
                            return size() > SITE_SEARCH_CACHE_MAX;
                        }
                    });

    /** Runtime per-site speed & health tracker to schedule fast, healthy sites first. */
    static final class SiteSearchStats {
        long emaMs;
        int consecutiveFailures;
        long lastFailureAtMs;
    }

    private static final String PREF_SITE_SEARCH_STATS = "mobile_site_search_stats_v1";
    private static final int MAX_PERSISTED_SITE_STATS = 120;
    private static final AtomicBoolean SITE_STATS_HYDRATED = new AtomicBoolean(false);
    private static final AtomicLong LAST_SITE_STATS_PERSIST_MS = new AtomicLong(0L);

    private static final java.util.concurrent.ConcurrentHashMap<String, SiteSearchStats>
            SITE_STATS = new java.util.concurrent.ConcurrentHashMap<>();

    static void hydrateSiteStatsIfNeeded(SharedPreferences prefs) {
        if (prefs == null || !SITE_STATS_HYDRATED.compareAndSet(false, true)) return;
        try {
            String raw = prefs.getString(PREF_SITE_SEARCH_STATS, "");
            if (raw == null || raw.isEmpty()) return;
            JSONObject obj = new JSONObject(raw);
            java.util.Iterator<String> keys = obj.keys();
            long now = System.currentTimeMillis();
            while (keys.hasNext()) {
                String k = keys.next();
                if (k == null || k.isEmpty()) continue;
                JSONObject item = obj.optJSONObject(k);
                if (item == null) continue;
                long ema = item.optLong("e", 0L);
                int fail = item.optInt("f", 0);
                long failAt = item.optLong("t", 0L);
                if (ema <= 0L && fail <= 0) continue;
                // Expire stale failure cooldowns older than 30 minutes across cold launches.
                if (fail > 0 && failAt > 0L && (now - failAt) > 1_800_000L) {
                    fail = 0;
                    failAt = 0L;
                }
                if (ema <= 0L && fail <= 0) continue;
                SiteSearchStats st = new SiteSearchStats();
                st.emaMs = Math.max(0L, Math.min(30_000L, ema));
                st.consecutiveFailures = Math.max(0, Math.min(10, fail));
                st.lastFailureAtMs = failAt;
                SITE_STATS.putIfAbsent(k, st);
            }
        } catch (Exception ignored) {
        }
    }

    static void persistSiteStatsIfDue(SharedPreferences prefs, boolean privateMode, boolean force) {
        if (prefs == null || privateMode || SITE_STATS.isEmpty()) return;
        long now = System.currentTimeMillis();
        long prev = LAST_SITE_STATS_PERSIST_MS.get();
        if (!force && (now - prev) < 15_000L) return;
        if (!LAST_SITE_STATS_PERSIST_MS.compareAndSet(prev, now)) return;
        try {
            JSONObject obj = new JSONObject();
            int written = 0;
            for (Map.Entry<String, SiteSearchStats> entry : SITE_STATS.entrySet()) {
                if (written >= MAX_PERSISTED_SITE_STATS) break;
                String k = entry.getKey();
                SiteSearchStats st = entry.getValue();
                if (k == null || k.isEmpty() || st == null) continue;
                long ema;
                int fail;
                long failAt;
                synchronized (st) {
                    ema = st.emaMs;
                    fail = st.consecutiveFailures;
                    failAt = st.lastFailureAtMs;
                }
                if (ema <= 0L && fail <= 0) continue;
                JSONObject item = new JSONObject();
                if (ema > 0L) item.put("e", ema);
                if (fail > 0) {
                    item.put("f", fail);
                    item.put("t", failAt);
                }
                obj.put(k, item);
                written++;
            }
            prefs.edit().putString(PREF_SITE_SEARCH_STATS, obj.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    static void recordSiteSearchMetric(String siteKey, long elapsedMs, boolean succeeded) {
        if (siteKey == null || siteKey.isEmpty()) return;
        SiteSearchStats st = SITE_STATS.get(siteKey);
        if (st == null) {
            SiteSearchStats created = new SiteSearchStats();
            SiteSearchStats prev = SITE_STATS.putIfAbsent(siteKey, created);
            st = prev != null ? prev : created;
        }
        synchronized (st) {
            if (succeeded) {
                long clamped = Math.max(20L, Math.min(30_000L, elapsedMs));
                st.emaMs = st.emaMs <= 0L ? clamped : ((st.emaMs * 2L + clamped) / 3L);
                st.consecutiveFailures = 0;
            } else {
                st.consecutiveFailures = Math.min(10, st.consecutiveFailures + 1);
                st.lastFailureAtMs = System.currentTimeMillis();
            }
        }
    }

    static boolean isNonMediaUtilitySite(Cms.Site s) {
        if (s == null) return true;
        if (SourceController.isConfigOrNetdiskSite(s) || ConfigCenterBridge.isConfigCenterSite(s)) {
            return true;
        }
        String api = s.api == null ? "" : s.api.toLowerCase(java.util.Locale.ROOT);
        String name = s.name == null ? "" : s.name.toLowerCase(java.util.Locale.ROOT);
        if (api.contains("csp_config")
                || api.contains("csp_push")
                || api.contains("csp_localfile")
                || api.contains("csp_douban")
                || api.contains("csp_home")
                || api.contains("csp_market")
                || api.contains("csp_setting")) {
            return true;
        }
        return name.contains("配置中心")
                || name.contains("推送")
                || name.contains("本地文件")
                || name.contains("豆瓣推荐");
    }

    private static boolean isLightweightHttpSite(Cms.Site s) {
        if (s == null) return false;
        return PanSearchHub.isManagedSite(s)
                || s.supported()
                || HttpT4Engine.eligible(s)
                || (s.api != null
                        && (s.api.startsWith("emby://account/")
                                || s.api.startsWith("alist://mount/")
                                || s.api.startsWith("catpaw://")));
    }

    /**
     * Pure-JVM site priority ordering matching & outperforming 影视仓 / OK影视:
     * Tier 0 = preferred site; Tier 1 = healthy fast HTTP/T4 or warm engines (quickSearch=1);
     * Tier 2 = healthy quickSearch=1 plugin sites; Tier 3 = non-quickSearch sites;
     * Tier 4 = repeatedly failing/timed-out sites pushed to the tail.
     */
    static List<Cms.Site> orderSitesForFastSearch(
            List<Cms.Site> sites,
            String preferredSiteKey,
            Set<String> warmSiteKeys,
            boolean skipUtilitySites) {
        if (sites == null || sites.isEmpty()) return Collections.emptyList();
        List<Cms.Site> filtered = new ArrayList<>(sites.size());
        for (Cms.Site s : sites) {
            if (s == null || !s.searchable) continue;
            if (skipUtilitySites && isNonMediaUtilitySite(s)) continue;
            filtered.add(s);
        }
        final long now = System.currentTimeMillis();
        final Map<Cms.Site, Integer> origOrder = new java.util.IdentityHashMap<>();
        for (int i = 0; i < filtered.size(); i++) origOrder.put(filtered.get(i), i);
        Collections.sort(
                filtered,
                (a, b) -> {
                    int tierA = siteSearchTier(a, preferredSiteKey, warmSiteKeys, now);
                    int tierB = siteSearchTier(b, preferredSiteKey, warmSiteKeys, now);
                    if (tierA != tierB) return Integer.compare(tierA, tierB);
                    long emaA = siteEmaLatency(a);
                    long emaB = siteEmaLatency(b);
                    if (emaA != emaB) return Long.compare(emaA, emaB);
                    Integer ia = origOrder.get(a);
                    Integer ib = origOrder.get(b);
                    return Integer.compare(ia == null ? 0 : ia, ib == null ? 0 : ib);
                });
        return filtered;
    }

    static boolean shouldCacheSiteSearchResult(List<Cms.Video> videos) {
        return videos != null && !videos.isEmpty();
    }

    static long computePerSourceTimeoutMs(int configuredTimeoutSec, int searchableCount) {
        int clampedSec = Prefs.clampSearchTimeoutSeconds(configuredTimeoutSec);
        return clampedSec * 1000L;
    }

    private static int siteSearchTier(
            Cms.Site s, String preferredSiteKey, Set<String> warmSiteKeys, long now) {
        SiteSearchStats st = s.key == null ? null : SITE_STATS.get(s.key);
        boolean coolingDown = false;
        if (st != null) {
            synchronized (st) {
                coolingDown = st.consecutiveFailures >= 2 && (now - st.lastFailureAtMs) < 120_000L;
            }
        }
        if (coolingDown) return 4;
        if (preferredSiteKey != null
                && !preferredSiteKey.isEmpty()
                && preferredSiteKey.equals(s.key)) {
            return 0;
        }
        if (!s.quickSearch) return 3;
        boolean warm = warmSiteKeys != null && s.key != null && warmSiteKeys.contains(s.key);
        if (warm || isLightweightHttpSite(s)) return 1;
        return 2;
    }

    private static long siteEmaLatency(Cms.Site s) {
        SiteSearchStats st = s.key == null ? null : SITE_STATS.get(s.key);
        if (st == null) return 4000L;
        synchronized (st) {
            return st.emaMs > 0L ? st.emaMs : 4000L;
        }
    }

    /**
     * Ranks a single arriving site's hits locally (exact matches first) and optionally drops
     * zero-overlap spam returned by misbehaving spiders during multi-site aggregate search, while
     * never touching or reordering previously rendered results from earlier sites.
     */
    static List<Hit> prepareIncomingSiteBatch(
            List<Hit> rawBatch, String keyword, boolean exactMode, boolean filterSpam) {
        if (rawBatch == null || rawBatch.isEmpty()) return Collections.emptyList();
        if (exactMode) {
            List<Hit> exact = new ArrayList<>();
            for (Hit h : rawBatch) {
                if (h != null
                        && h.video != null
                        && SearchRanking.isExactTitleMatch(h.video.title, keyword)) {
                    exact.add(h);
                }
            }
            return exact;
        }
        List<Hit> kept = new ArrayList<>(rawBatch.size());
        for (Hit h : rawBatch) {
            if (h == null || h.video == null) continue;
            if (filterSpam && !hasAnyKeywordOverlap(h.video.title, keyword)) {
                continue;
            }
            kept.add(h);
        }
        if (kept.isEmpty()) return Collections.emptyList();
        return SearchRanking.rankAndFilter(kept, keyword, false);
    }

    /**
     * Conservative relevance guard matching 影视仓/OK影视: filters unrelated hot-list spam when a
     * spider ignores the query, while retaining all genuine fuzzy, sequel, and acronym matches.
     */
    static boolean hasAnyKeywordOverlap(String title, String keyword) {
        String q = keyword == null ? "" : keyword.trim();
        if (q.isEmpty()) return true;
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) return false;
        String nq = SearchRanking.normalizeFuzzyTitle(q);
        String nt = SearchRanking.normalizeFuzzyTitle(t);
        if (nq.isEmpty()) return true;
        if (nt.contains(nq)) return true;
        String cq = SearchVariants.canonicalSearchKey(q);
        String ct = SearchVariants.canonicalSearchKey(t);
        if (!cq.isEmpty() && ct.contains(cq)) return true;
        // Pure short ASCII/pinyin queries (e.g. "st", "qyn") may match Chinese titles via
        // server-side
        // pinyin search; never drop them locally.
        boolean hasCjk = false;
        int cjkMatched = 0;
        int cjkTotal = 0;
        for (int i = 0; i < nq.length(); i++) {
            char ch = nq.charAt(i);
            if (ch >= 0x4E00 && ch <= 0x9FFF) {
                hasCjk = true;
                cjkTotal++;
                if (nt.indexOf(ch) >= 0) cjkMatched++;
            }
        }
        if (hasCjk) {
            if (cjkTotal <= 2) return cjkMatched >= 1;
            return cjkMatched >= 2;
        }
        if (nq.length() <= 4) return true;
        for (String token : q.toLowerCase(java.util.Locale.ROOT).split("[\\s·:：\\-_]+")) {
            if (token.length() >= 2 && nt.contains(token)) return true;
        }
        return false;
    }

    private static final Object SESSION_LOCK = new Object();
    private static final AtomicLong QUERY_SEQ = new AtomicLong(0L);
    private static final AtomicLong PAGE_TOKEN = new AtomicLong(0L);
    private static SearchSession activeSession;

    private MobileSearchPage() {}

    static Map<String, Cms.Config> snapshotCachedDepotConfigs() {
        synchronized (DEPOT_CONFIG_CACHE) {
            return new LinkedHashMap<String, Cms.Config>(DEPOT_CONFIG_CACHE);
        }
    }

    static void putCachedDepotConfig(String url, Cms.Config cfg) {
        if (url == null || url.trim().isEmpty() || cfg == null) return;
        synchronized (DEPOT_CONFIG_CACHE) {
            DEPOT_CONFIG_CACHE.put(url.trim(), cfg);
        }
    }

    static int resolveSearchGridColumns(float rightPaneWidthDp) {
        return MobileLargeScreenPolicy.searchColumns(rightPaneWidthDp, 1f);
    }

    /** Pure-JVM reversible site filter toggle: tapping the active site returns {@code ""} (全部). */
    static String toggleSiteFilter(String currentFilter, String tappedSiteKey) {
        String cur = currentFilter == null ? "" : currentFilter;
        String tapped = tappedSiteKey == null ? "" : tappedSiteKey;
        if (tapped.isEmpty() || tapped.equals(cur)) {
            return "";
        }
        return tapped;
    }

    static long beginPage() {
        return PAGE_TOKEN.incrementAndGet();
    }

    static boolean shouldFreezeVisiblePageDuringStream(
            boolean sessionComplete,
            int renderedItemsOnPage,
            int pageSize,
            boolean sameQueryAndFilterAndPage) {
        return !sessionComplete
                && sameQueryAndFilterAndPage
                && renderedItemsOnPage >= Math.max(1, pageSize);
    }

    static boolean isCustomScopeSelected(
            int selectedDepotCount, int selectedSiteCount, int totalDepotCount) {
        if (selectedSiteCount > 0) return true;
        if (selectedDepotCount <= 0) return false;
        return totalDepotCount <= 1 || selectedDepotCount < totalDepotCount;
    }

    static void onPageExit() {
        PAGE_TOKEN.incrementAndGet();
        synchronized (SESSION_LOCK) {
            if (activeSession != null && !activeSession.isComplete()) {
                activeSession.cancelPool();
                if (activeSession.hasHits()) {
                    activeSession.markPreservedOnExit();
                } else {
                    activeSession = null;
                }
            }
        }
    }

    // Supersede the previous request before resolving depots, not after their network replies.
    static long beginResolution() {
        synchronized (SESSION_LOCK) {
            if (activeSession != null) activeSession.cancelPool();
            activeSession = null;
            return beginPage();
        }
    }

    static void invalidateSession() {
        PAGE_TOKEN.incrementAndGet();
        QUERY_SEQ.incrementAndGet();
        MobileOnlineSuggest.clearCache();
        synchronized (SESSION_LOCK) {
            SITE_SEARCH_CACHE.clear();
            if (activeSession != null) {
                activeSession.preservedOnExit = false;
                activeSession.cancelPool();
                activeSession = null;
            }
        }
    }

    /** Strips IME composing apostrophes and collapses spaces for phonetic/online lookup. */
    static String sanitizeSuggestInput(String raw) {
        if (raw == null) return "";
        return raw.replace("'", "").replace("’", "").trim().replaceAll("\\s+", " ");
    }

    /**
     * Returns true when explicit submit should attempt initials-to-Chinese-title resolution before
     * fanning out across all spiders (e.g. {@code lldq}, {@code qyn}, {@code scj}, {@code zl2}).
     */
    static boolean shouldResolveInitialsOnSubmit(String query, boolean literalOnly) {
        if (literalOnly) return false;
        String clean = sanitizeSuggestInput(query);
        return MobileOnlineSuggest.isAsciiInitialsToken(clean);
    }

    /** Responsive column count for the Mobile live suggestion panel (1-col phone, 2-col tablet). */
    static int suggestGridColumns(float stageWidthDp) {
        return stageWidthDp >= 560f ? 2 : 1;
    }

    /**
     * Synchronous best-effort initials resolution from the instant offline index + cached online
     * suggestions. Returns the resolved Chinese title when strongly matched, {@code ""} when
     * unresolved (allowing optional online lookup in public mode), or {@code rawQuery.trim()} when
     * explicit literal search is requested.
     */
    static String resolveExplicitSubmitSync(
            String rawQuery,
            boolean literalOnly,
            boolean privateMode,
            PhoneticSearchIndex phonetic,
            List<String> recentHistory) {
        String trimmed = rawQuery == null ? "" : rawQuery.trim();
        if (trimmed.isEmpty() || !shouldResolveInitialsOnSubmit(trimmed, literalOnly)) {
            return trimmed;
        }
        String clean = sanitizeSuggestInput(trimmed);
        boolean numeric = MobileOnlineSuggest.isNumericInitialsToken(clean);
        List<String> local =
                phonetic == null
                        ? Collections.<String>emptyList()
                        : phonetic.suggestTitles(clean, 8, true, recentHistory);
        MobileOnlineSuggest.Result cached =
                privateMode
                        ? MobileOnlineSuggest.Result.EMPTY
                        : MobileOnlineSuggest.peekCachedDetailed(clean, false);
        List<String> merged =
                cached.isEmpty()
                        ? local
                        : MobileOnlineSuggest.mergeDetailedSuggestions(
                                cached, local, clean, phonetic, 8);
        return MobileOnlineSuggest.selectAutoPrediction(
                merged, clean, phonetic, numeric, !cached.isEmpty());
    }

    static void clearCachedResults() {
        invalidateSession();
    }

    static SearchSession startSession(
            long pageToken,
            String keyword,
            boolean privateMode,
            Object config,
            int engineEpoch,
            int generation,
            int totalSites) {
        return startSession(
                pageToken,
                keyword,
                privateMode,
                config,
                engineEpoch,
                generation,
                totalSites,
                false);
    }

    static SearchSession startSession(
            long pageToken,
            String keyword,
            boolean privateMode,
            Object config,
            int engineEpoch,
            int generation,
            int totalSites,
            boolean exactMode) {
        synchronized (SESSION_LOCK) {
            if (activeSession != null) {
                activeSession.cancelPool();
            }
            long currentToken = PAGE_TOKEN.get();
            long effectivePageToken =
                    pageToken == currentToken ? pageToken : PAGE_TOKEN.incrementAndGet();
            long seq = QUERY_SEQ.incrementAndGet();
            activeSession =
                    new SearchSession(
                            seq,
                            effectivePageToken,
                            keyword,
                            privateMode,
                            config,
                            engineEpoch,
                            generation,
                            totalSites,
                            exactMode);
            return activeSession;
        }
    }

    static boolean acceptBatchIfCurrent(
            SearchSession session,
            boolean curPrivate,
            Object curConfig,
            int curEpoch,
            int curGeneration,
            List<Hit> batch) {
        synchronized (SESSION_LOCK) {
            if (session == null || session != activeSession) {
                return false;
            }
            return session.acceptSiteBatch(
                    QUERY_SEQ.get(),
                    PAGE_TOKEN.get(),
                    curPrivate,
                    curConfig,
                    curEpoch,
                    curGeneration,
                    batch);
        }
    }

    enum Route {
        VISIBLE,
        UNDER_DETAIL,
        EXIT
    }

    // A poster transition reparents the old root twice. Only a real detail pushed over this
    // specific search screen can consume results in the background, including nested playback.
    static Route route(
            MainActivity.Screen owner,
            MainActivity.Screen current,
            ArrayDeque<MainActivity.Screen> back,
            int tab) {
        if (owner == null || current == null || tab != MobileRootShell.TAB_SEARCH)
            return Route.EXIT;
        if (current == owner) return Route.VISIBLE;
        MainActivity.Screen child = current;
        for (MainActivity.Screen screen : back) {
            if (screen == owner) return child.mobileDetail ? Route.UNDER_DETAIL : Route.EXIT;
            child = screen;
        }
        return Route.EXIT;
    }

    static boolean deliverRouteBatch(
            SearchSession session,
            MainActivity.Screen screen,
            Route route,
            boolean curPrivate,
            Object curConfig,
            int curEpoch,
            int curGeneration,
            List<Hit> batch) {
        if (session.owner == null || session.owner.get() != screen || screen == null) return false;
        if (route == Route.EXIT) return false;
        boolean foreground = route == Route.VISIBLE;
        // A detail page has its own generation. While the owning screen is behind it, update
        // only this query’s model. The normal generation guard applies again after rebind.
        if (!acceptBatchIfCurrent(
                session,
                curPrivate,
                curConfig,
                curEpoch,
                foreground ? curGeneration : session.generation,
                batch)) {
            return false;
        }
        Runnable update = session.renderer != null ? session.renderer.get() : null;
        if (foreground && update != null) update.run();
        return true;
    }

    static SearchSession cachedSessionFor(boolean curPrivate, Object curConfig, int curEpoch) {
        synchronized (SESSION_LOCK) {
            if (activeSession != null
                    && activeSession.canRenderResults(curPrivate, curConfig, curEpoch)) {
                return activeSession;
            }
            return null;
        }
    }

    // Use the actual pane, including split windows and side rails. Each segment needs a
    // touch target plus room for its widest label at the current system text size.
    static boolean stackSearchModes(int width, int touch, int labelWidth, int gap) {
        return width < 4 * Math.max(touch, labelWidth + gap) + 3 * gap;
    }

    private static TextView searchChoice(MainActivity a, String label, String description) {
        TextView button = a.text(label, 13f, MobileTheme.of(a).textPrimary);
        button.setContentDescription(description);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setMinHeight(a.dp(48));
        button.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        MobileMotion.bindPress(button, 0.96f);
        return button;
    }

    // Keep the touch target at least 48dp high while drawing a compact inner capsule.
    private static void searchCapsule(MainActivity a, TextView button, Drawable fill, int insetDp) {
        int inset = a.dp(insetDp);
        button.setBackground(fill == null ? null : new InsetDrawable(fill, 0, inset, 0, inset));
        button.setPadding(a.dp(4), a.dp(9), a.dp(4), a.dp(9));
    }

    private static void selectSearchSegment(MainActivity a, TextView button, boolean selected) {
        MobileTheme.Palette p = MobileTheme.of(a);
        button.setSelected(selected);
        button.setTextColor(selected ? p.textPrimary : p.textSecondary);
        button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        button.setElevation(selected ? a.dp(1f) : 0);
        searchCapsule(a, button, selected ? MobileTheme.selectedSegment(a) : null, 9);
    }

    private static LinearLayout searchPair(MainActivity a, TextView first, TextView second) {
        LinearLayout pair = a.row();
        pair.setBackground(MobileTheme.insetControl(a, MobileTheme.controlTray(a, 12), 0, 6));
        pair.setPadding(a.dp(3), 0, a.dp(3), 0);
        pair.addView(first, new LinearLayout.LayoutParams(0, -2, 1f));
        pair.addView(second, new LinearLayout.LayoutParams(0, -2, 1f));
        return pair;
    }

    static void render(final MobileRootShell shell, final FrameLayout container) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        if (!a.privateMode) {
            hydrateSiteStatsIfNeeded(a.mobilePrefs());
            HotTitleCatalog.ensureLoadedAsync(a, null);
        }
        syncPinnedSitesForActiveConfig(a);
        final MainActivity.Screen owner = a.current;
        final SearchSession[] displayedSession = {null};
        final long[] pageTokenHolder = {beginPage()};
        final Runnable[] onReattachSync = {null};
        final Runnable[] cancelSuggestionsRef = {null};

        LinearLayout page = a.vertical();
        MobilePostureLayout.AdaptiveShellSpec adaptive = shell.currentAdaptiveSpec();
        int padH = a.dp(adaptive.horizontalPaddingDp);
        if (adaptive.contentMaxWidthDp > 0) {
            int extraSide =
                    Math.max(
                            0,
                            (shell.getContentStageWidthPx() - a.dp(adaptive.contentMaxWidthDp))
                                    / 2);
            padH = Math.max(padH, extraSide);
        }
        int topPad =
                shell.isClassicChromeStyle()
                        ? (shell.getTopDockClearancePx() + a.dp(10))
                        : (a.statusBarHeight() + a.dp(10));
        page.setPadding(padH, topPad, padH, 0);
        page.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        // The outgoing animation also attaches the old root behind detail.
                        if (route(owner, a.current, a.back, MobileRootShell.activeTab)
                                != Route.VISIBLE) {
                            return;
                        }
                        if (PAGE_TOKEN.get() != pageTokenHolder[0]) {
                            if (activeSession != null && activeSession != displayedSession[0])
                                return;
                            pageTokenHolder[0] = beginPage();
                        }
                        if (onReattachSync[0] != null) {
                            onReattachSync[0].run();
                        }
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        if (cancelSuggestionsRef[0] != null) {
                            cancelSuggestionsRef[0].run();
                        }
                        if (PAGE_TOKEN.get() != pageTokenHolder[0]) return;
                        SearchSession s = displayedSession[0];
                        if (s != null
                                && s == activeSession
                                && !a.isFinishing()
                                && !a.isDestroyed()
                                && !a.switchingPrivacy
                                && route(owner, a.current, a.back, MobileRootShell.activeTab)
                                        != Route.EXIT
                                && s.matchesContext(a.privateMode, a.config, a.engineEpoch)
                                && s.unbind(owner, pageTokenHolder[0])) {
                            return;
                        }
                        onPageExit();
                    }
                });
        container.addView(page, new FrameLayout.LayoutParams(-1, -1));

        // 1. Borderless Search Input Row (Overlay Back + Search Bar + Paste + Search CTA)
        LinearLayout searchRow = a.row();
        searchRow.setGravity(Gravity.CENTER_VERTICAL);

        if (!shell.isClassicChromeStyle()) {
            FrameLayout backChip = new FrameLayout(a);
            backChip.setTag("search-back-btn");
            backChip.setContentDescription("返回");
            MobileIcons.IconView backIc =
                    MobileIcons.create(a, MobileIcons.IC_BACK, 20f, p.textPrimary);
            backIc.setStrokeWidthUnits(2.1f);
            backChip.addView(
                    backIc, new FrameLayout.LayoutParams(a.dp(20), a.dp(20), Gravity.CENTER));
            MobileMotion.bindPress(backChip, 0.90f);
            backChip.setOnClickListener(v -> shell.returnFromOverlayTab());
            LinearLayout.LayoutParams bkLp = new LinearLayout.LayoutParams(a.dp(48), a.dp(48));
            bkLp.leftMargin = -a.dp(10);
            searchRow.addView(backChip, bkLp);
        }

        final EditText input = new EditText(a);
        final Runnable[] dismissSuggestionsRef = {null};
        LinearLayout searchBar =
                MobileSectionGroup.searchBar(
                        a,
                        input,
                        "搜索片名 / 拼音首字母 / 演员…",
                        () -> {
                            if (dismissSuggestionsRef[0] != null) {
                                dismissSuggestionsRef[0].run();
                            }
                            input.requestFocus();
                        });
        searchBar.setMinimumHeight(a.dp(48));
        searchBar.setPadding(a.dp(12), 0, 0, 0);
        searchRow.addView(searchBar, new LinearLayout.LayoutParams(0, -2, 1f));

        FrameLayout pasteChip = new FrameLayout(a);
        pasteChip.setContentDescription("粘贴剪贴板");
        MobileIcons.IconView pasteIcon =
                MobileIcons.create(a, MobileIcons.IC_CLIPBOARD, 17f, p.textSecondary);
        pasteChip.addView(
                pasteIcon, new FrameLayout.LayoutParams(a.dp(17), a.dp(17), Gravity.CENTER));
        MobileMotion.bindPress(pasteChip, 0.92f);
        // Paste replaces the decorative magnifier, so the editable area keeps its width.
        searchBar.getChildAt(0).setVisibility(View.GONE);
        searchBar.addView(pasteChip, new LinearLayout.LayoutParams(a.dp(48), a.dp(48)));

        TextView goBtn = a.text("搜索", 15f, p.accent);
        goBtn.setTypeface(null, Typeface.BOLD);
        goBtn.setGravity(Gravity.CENTER);
        goBtn.setSingleLine(true);
        goBtn.setMinWidth(a.dp(48));
        goBtn.setMinHeight(a.dp(48));
        goBtn.setPadding(a.dp(6), 0, a.dp(6), 0);
        MobileMotion.bindPress(goBtn, 0.94f);
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(-2, -2);
        goLp.leftMargin = a.dp(4);
        goLp.rightMargin = -a.dp(6);
        searchRow.addView(goBtn, goLp);

        page.addView(searchRow, new LinearLayout.LayoutParams(-1, -2));

        // 1a. Dual Search Mode Switcher: 订阅源搜索 vs 盘搜 (PanSou / 自定义接口 / 订阅源自动提取)
        final int[] searchChannelMode = {
            (a.config == null || a.config.sites == null || a.config.sites.isEmpty())
                            && !a.privateMode
                            && PanSearchHub.totalConfiguredCount(a) > 0
                    ? PanSearchHub.MODE_PAN_SEARCH
                    : PanSearchHub.getSearchMode(a)
        };
        final Runnable[] retriggerActiveQueryRef = {null};
        final Runnable[] abortModeSessionRef = {null};
        // Keep the query pinned. If the keyboard, a short window or large text crowds
        // the page, filters and history scroll without consuming the whole results area.
        ScrollView filters =
                new ScrollView(a) {
                    @Override
                    protected void onMeasure(int widthSpec, int heightSpec) {
                        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST) {
                            int available = MeasureSpec.getSize(heightSpec);
                            heightSpec =
                                    MeasureSpec.makeMeasureSpec(available / 2, MeasureSpec.AT_MOST);
                        }
                        super.onMeasure(widthSpec, heightSpec);
                    }
                };
        LinearLayout controls = a.vertical();
        filters.addView(controls, new FrameLayout.LayoutParams(-1, -2));
        page.addView(filters, new LinearLayout.LayoutParams(-1, -2));

        final TextView vodTabPill = searchChoice(a, "订阅源", "订阅源搜索");
        vodTabPill.setTag("mobile-search-tab-vod");
        final TextView panTabPill = searchChoice(a, "盘搜", "盘搜");
        panTabPill.setTag("mobile-search-tab-pan");
        final boolean[] exactMode = {
            a.mobilePrefs().getBoolean(Prefs.MOBILE_SEARCH_EXACT_MODE, false)
        };
        final TextView fuzzyPill = searchChoice(a, "模糊", "模糊聚合，精确命中优先");
        final TextView exactPill = searchChoice(a, "精准", "精准匹配，仅显示完整片名一致的结果");
        final LinearLayout channelRow = searchPair(a, vodTabPill, panTabPill);
        final LinearLayout modeRow = searchPair(a, fuzzyPill, exactPill);
        LinearLayout switches =
                new LinearLayout(a) {
                    @Override
                    protected void onMeasure(int widthSpec, int heightSpec) {
                        int gap = a.dp(8);
                        int labelWidth = (int) Math.ceil(vodTabPill.getPaint().measureText("订阅源"));
                        boolean stack =
                                stackSearchModes(
                                        MeasureSpec.getSize(widthSpec), a.dp(48), labelWidth, gap);
                        setOrientation(stack ? VERTICAL : HORIZONTAL);
                        for (int i = 0; i < getChildCount(); i++) {
                            LayoutParams lp = (LayoutParams) getChildAt(i).getLayoutParams();
                            lp.width = stack ? -1 : 0;
                            lp.weight = stack ? 0f : 1f;
                            lp.leftMargin = !stack && i > 0 ? gap : 0;
                            lp.topMargin = 0;
                        }
                        super.onMeasure(widthSpec, heightSpec);
                    }
                };
        switches.setPadding(0, a.dp(2), 0, 0);
        switches.addView(channelRow, new LinearLayout.LayoutParams(0, -2, 1f));
        switches.addView(modeRow, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout tools = a.row();
        tools.addView(switches, new LinearLayout.LayoutParams(0, -2, 1f));
        FrameLayout panConfigPill = new FrameLayout(a);
        panConfigPill.setTag("mobile-search-pan-config");
        panConfigPill.setContentDescription("盘搜配置");
        if (android.os.Build.VERSION.SDK_INT >= 26) panConfigPill.setTooltipText("盘搜配置");
        panConfigPill.addView(
                MobileIcons.create(a, MobileIcons.IC_SETTINGS, 20f, p.textSecondary),
                new FrameLayout.LayoutParams(a.dp(20), a.dp(20), Gravity.CENTER));
        MobileMotion.bindPress(panConfigPill, 0.94f);
        LinearLayout.LayoutParams settingsLp = new LinearLayout.LayoutParams(a.dp(48), a.dp(48));
        settingsLp.leftMargin = a.dp(4);
        settingsLp.rightMargin = -a.dp(6);
        settingsLp.topMargin = a.dp(2);
        settingsLp.gravity = Gravity.TOP;
        tools.addView(panConfigPill, settingsLp);
        controls.addView(tools, new LinearLayout.LayoutParams(-1, -2));

        final LinearLayout actions = a.row();
        final LinearLayout subscriptionExtras = a.vertical();
        final FrameLayout groupSlot = new FrameLayout(a);
        groupSlot.setVisibility(View.GONE);
        final boolean hasMultiDepots =
                a.config != null && a.config.depots != null && a.config.depots.length() > 1;
        final boolean hasScope = a.config != null && (!a.config.sites.isEmpty() || hasMultiDepots);
        final TextView multiScopeBtn = searchChoice(a, "指定片源", "选择片源或仓库");
        multiScopeBtn.setTag("search-multi-source-btn");
        final TextView allDepotsBtn =
                searchChoice(
                        a,
                        hasMultiDepots ? "全仓搜索" : "全部片源",
                        hasMultiDepots ? "一键搜索全部仓库" : "搜索全部片源");
        allDepotsBtn.setTag("search-all-depots-btn");
        final TextView aiDiscoverPill =
                AiBetaGate.isUnlocked(a) ? searchChoice(a, "AI 找片", "AI 找片") : null;
        for (TextView action : new TextView[] {multiScopeBtn, allDepotsBtn, aiDiscoverPill}) {
            if (action == null) continue;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (action == allDepotsBtn || action == aiDiscoverPill) lp.leftMargin = a.dp(6);
            actions.addView(action, lp);
        }
        if (aiDiscoverPill != null) {
            searchCapsule(a, aiDiscoverPill, MobileTheme.pillBg(a, false, 999), 6);
            aiDiscoverPill.setTextColor(p.accent);
        }
        actions.addView(groupSlot, new LinearLayout.LayoutParams(0, -2, 1f));
        controls.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        controls.addView(subscriptionExtras, new LinearLayout.LayoutParams(-1, -2));

        final Runnable syncChannelPills =
                () -> {
                    boolean pan = searchChannelMode[0] == PanSearchHub.MODE_PAN_SEARCH;
                    selectSearchSegment(a, vodTabPill, !pan);
                    selectSearchSegment(a, panTabPill, pan);
                    subscriptionExtras.setVisibility(!pan && hasScope ? View.VISIBLE : View.GONE);
                    groupSlot.setVisibility(
                            !pan && groupSlot.getChildCount() > 0 ? View.VISIBLE : View.GONE);
                    multiScopeBtn.setVisibility(!pan && hasScope ? View.VISIBLE : View.GONE);
                    allDepotsBtn.setVisibility(!pan && hasScope ? View.VISIBLE : View.GONE);
                    panConfigPill.setVisibility(pan && !a.privateMode ? View.VISIBLE : View.GONE);
                    input.setHint(pan ? "搜索网盘资源" : "片名、首字母或演员");
                };
        syncChannelPills.run();

        vodTabPill.setOnClickListener(
                v -> {
                    if (searchChannelMode[0] == PanSearchHub.MODE_SUBSCRIPTION) return;
                    searchChannelMode[0] = PanSearchHub.MODE_SUBSCRIPTION;
                    PanSearchHub.setSearchMode(a, PanSearchHub.MODE_SUBSCRIPTION);
                    syncChannelPills.run();
                    if (abortModeSessionRef[0] != null) abortModeSessionRef[0].run();
                    if (retriggerActiveQueryRef[0] != null) retriggerActiveQueryRef[0].run();
                });
        panTabPill.setOnClickListener(
                v -> {
                    if (searchChannelMode[0] == PanSearchHub.MODE_PAN_SEARCH) return;
                    searchChannelMode[0] = PanSearchHub.MODE_PAN_SEARCH;
                    PanSearchHub.setSearchMode(a, PanSearchHub.MODE_PAN_SEARCH);
                    syncChannelPills.run();
                    if (abortModeSessionRef[0] != null) abortModeSessionRef[0].run();
                    if (retriggerActiveQueryRef[0] != null) retriggerActiveQueryRef[0].run();
                });
        panConfigPill.setOnClickListener(
                v ->
                        PanSearchHub.showConfigDialog(
                                a,
                                () -> {
                                    if (retriggerActiveQueryRef[0] != null) {
                                        retriggerActiveQueryRef[0].run();
                                    }
                                }));
        // 1c-2. Quick-Switch Custom Search Groups Strip (多个自定义搜索分组一键切换)
        final HorizontalScrollView groupStripScroll = new HorizontalScrollView(a);
        groupStripScroll.setTag("search-group-chips-strip");
        groupStripScroll.setHorizontalScrollBarEnabled(false);
        groupStripScroll.setPadding(0, a.dp(5), 0, a.dp(2));
        final LinearLayout groupStripRow = a.row();
        groupStripRow.setGravity(Gravity.CENTER_VERTICAL);
        groupStripScroll.addView(groupStripRow);
        if (a.config != null && (!a.config.sites.isEmpty() || hasMultiDepots)) {
            subscriptionExtras.addView(groupStripScroll, new LinearLayout.LayoutParams(-1, -2));
        }

        // 1d. Active pinned-sources removable chip strip (visible whenever user pins fixed sources)
        final HorizontalScrollView pinnedStripScroll = new HorizontalScrollView(a);
        pinnedStripScroll.setTag("search-pinned-chips-strip");
        pinnedStripScroll.setHorizontalScrollBarEnabled(false);
        pinnedStripScroll.setPadding(0, a.dp(6), 0, a.dp(2));
        pinnedStripScroll.setVisibility(View.GONE);
        final LinearLayout pinnedStripRow = a.row();
        pinnedStripRow.setGravity(Gravity.CENTER_VERTICAL);
        pinnedStripScroll.addView(pinnedStripRow);
        if (a.config != null && (!a.config.sites.isEmpty() || hasMultiDepots)) {
            subscriptionExtras.addView(pinnedStripScroll, new LinearLayout.LayoutParams(-1, -2));
        }

        final Runnable[] runSearchRefForChips = new Runnable[1];
        final Runnable[] updateScopeSummaryRef = new Runnable[1];
        final Runnable updateScopeSummary =
                () -> {
                    List<Cms.Site> availSearchable = collectAvailableSearchableSites(a, a.config);
                    ScopeSearchGroupState grpState = currentInMemoryGroupState();
                    SearchSourceGroup activeGrp = grpState.activeGroup();
                    Set<String> effSelectedSites =
                            resolveEffectiveSelectedSiteKeys(SELECTED_SITE_KEYS, availSearchable);
                    int depCount = SELECTED_DEPOT_URLS.size();
                    int siteCount = activeGrp != null ? 0 : effSelectedSites.size();
                    int totalDepots =
                            a.config != null && a.config.depots != null
                                    ? a.config.depots.length()
                                    : 0;
                    int activeGrpAvailCount = 0;
                    if (activeGrp != null) {
                        for (Cms.Site s : availSearchable) {
                            if (activeGrp.siteKeys.contains(s.key)) activeGrpAvailCount++;
                        }
                    }
                    boolean customActive =
                            activeGrp != null
                                    || isCustomScopeSelected(depCount, siteCount, totalDepots);
                    if (activeGrp != null) {
                        multiScopeBtn.setText(
                                "分组 · " + activeGrp.name + " (" + activeGrpAvailCount + ")");
                        multiScopeBtn.setContentDescription(
                                "仅搜分组「" + activeGrp.name + "」的 " + activeGrpAvailCount + " 个片源");
                    } else if (depCount > 0 && siteCount > 0) {
                        multiScopeBtn.setText("已选 " + depCount + "仓+" + siteCount + "源");
                        multiScopeBtn.setContentDescription("仅搜索已勾选的仓与片源");
                    } else if (depCount > 0 && customActive) {
                        multiScopeBtn.setText("多仓 · " + depCount + " 个子仓");
                        multiScopeBtn.setContentDescription("同步搜索已勾选子仓库");
                    } else if (siteCount > 0) {
                        multiScopeBtn.setText("固定源 · " + siteCount + " 个");
                        multiScopeBtn.setContentDescription("仅搜索已固定的 " + siteCount + " 个片源");
                    } else {
                        multiScopeBtn.setText(hasMultiDepots ? "选仓 / 片源" : "指定片源");
                        multiScopeBtn.setContentDescription(
                                hasMultiDepots ? ("当前仓库 · 共" + totalDepots + "子仓") : "当前全部可用片源");
                    }
                    // Issue #214: Mutually exclusive active pill styling matching 模糊/精准模式
                    multiScopeBtn.setContentDescription(
                            multiScopeBtn.getText() + "，" + multiScopeBtn.getContentDescription());
                    multiScopeBtn.setSelected(customActive);
                    allDepotsBtn.setSelected(!customActive);
                    multiScopeBtn.setTextColor(customActive ? p.accent : p.textSecondary);
                    multiScopeBtn.setTypeface(null, customActive ? Typeface.BOLD : Typeface.NORMAL);
                    searchCapsule(
                            a,
                            multiScopeBtn,
                            customActive ? MobileTheme.pillBg(a, true, 11) : null,
                            7);

                    allDepotsBtn.setTextColor(!customActive ? p.accent : p.textSecondary);
                    allDepotsBtn.setTypeface(null, !customActive ? Typeface.BOLD : Typeface.NORMAL);
                    searchCapsule(
                            a,
                            allDepotsBtn,
                            !customActive ? MobileTheme.pillBg(a, true, 11) : null,
                            7);

                    // Render Quick-Switch Custom Search Groups Strip
                    groupStripRow.removeAllViews();
                    groupSlot.removeAllViews();
                    groupSlot.setVisibility(View.GONE);
                    if (a.config != null && !a.config.sites.isEmpty()) {
                        groupStripScroll.setVisibility(View.VISIBLE);
                        Set<String> availKeys = new LinkedHashSet<>();
                        for (Cms.Site s : availSearchable) availKeys.add(s.key);
                        for (final SearchSourceGroup grp : grpState.groups) {
                            boolean isThisActive = activeGrp != null && activeGrp.id.equals(grp.id);
                            int grpAvail = 0;
                            for (String sk : grp.siteKeys) {
                                if (availKeys.contains(sk)) grpAvail++;
                            }
                            TextView gChip =
                                    a.text(
                                            grp.name + " · " + grpAvail,
                                            11.5f,
                                            isThisActive ? p.accent : p.textSecondary);
                            gChip.setTag("search-group-chip:" + grp.id);
                            gChip.setTypeface(null, isThisActive ? Typeface.BOLD : Typeface.NORMAL);
                            gChip.setSingleLine(true);
                            gChip.setPadding(a.dp(11), a.dp(5), a.dp(11), a.dp(5));
                            gChip.setBackground(MobileTheme.pillBg(a, isThisActive, 999));
                            MobileMotion.bindPress(gChip, 0.94f);
                            gChip.setOnClickListener(
                                    v -> {
                                        ScopeSearchGroupState toggled =
                                                toggleActiveSearchGroup(
                                                        currentInMemoryGroupState(), grp.id);
                                        applyGroupStateInMemory(toggled);
                                        if (!toggled.activeGroupId.isEmpty()) {
                                            SELECTED_SITE_KEYS.clear();
                                            SELECTED_DEPOT_URLS.clear();
                                            persistPinnedSitesIfAllowed(a);
                                        }
                                        persistSearchGroupsIfAllowed(a);
                                        if (updateScopeSummaryRef[0] != null) {
                                            updateScopeSummaryRef[0].run();
                                        }
                                        String curKw = input.getText().toString().trim();
                                        if (!curKw.isEmpty() && runSearchRefForChips[0] != null) {
                                            runSearchRefForChips[0].run();
                                        }
                                    });
                            gChip.setOnLongClickListener(
                                    v -> {
                                        showSearchGroupEditorSheet(
                                                a,
                                                grp,
                                                null,
                                                () -> {
                                                    if (updateScopeSummaryRef[0] != null) {
                                                        updateScopeSummaryRef[0].run();
                                                    }
                                                    String curKw =
                                                            input.getText().toString().trim();
                                                    if (!curKw.isEmpty()
                                                            && runSearchRefForChips[0] != null) {
                                                        runSearchRefForChips[0].run();
                                                    }
                                                });
                                        return true;
                                    });
                            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(-2, -2);
                            glp.rightMargin = a.dp(6);
                            groupStripRow.addView(gChip, glp);
                        }

                        LinearLayout newGrpChip = a.row();
                        newGrpChip.setTag("search-group-create-btn");
                        newGrpChip.setGravity(Gravity.CENTER_VERTICAL);
                        newGrpChip.setPadding(a.dp(10), a.dp(5), a.dp(11), a.dp(5));
                        newGrpChip.setBackground(MobileTheme.pillBg(a, false, 999));
                        MobileIcons.IconView plusIc =
                                MobileIcons.create(a, MobileIcons.IC_PLUS, 11.5f, p.accent);
                        LinearLayout.LayoutParams picLp =
                                new LinearLayout.LayoutParams(a.dp(11.5f), a.dp(11.5f));
                        picLp.rightMargin = a.dp(4);
                        newGrpChip.addView(plusIc, picLp);
                        TextView newGrpTv =
                                a.text(
                                        grpState.groups.isEmpty() ? "新建搜索分组" : "新建分组",
                                        11.5f,
                                        p.accent);
                        newGrpTv.setTypeface(null, Typeface.BOLD);
                        newGrpTv.setSingleLine(true);
                        newGrpChip.addView(newGrpTv);
                        MobileMotion.bindPress(newGrpChip, 0.94f);
                        newGrpChip.setOnClickListener(
                                v ->
                                        showSearchGroupEditorSheet(
                                                a,
                                                null,
                                                SELECTED_SITE_KEYS,
                                                () -> {
                                                    if (updateScopeSummaryRef[0] != null) {
                                                        updateScopeSummaryRef[0].run();
                                                    }
                                                    String curKw =
                                                            input.getText().toString().trim();
                                                    if (!curKw.isEmpty()
                                                            && runSearchRefForChips[0] != null) {
                                                        runSearchRefForChips[0].run();
                                                    }
                                                }));
                        if (grpState.groups.isEmpty() && aiDiscoverPill == null) {
                            // Keep an empty group shortcut in the same toolbar as source selection.
                            groupStripScroll.setVisibility(View.GONE);
                            newGrpChip.setGravity(Gravity.CENTER);
                            newGrpChip.setBackground(null);
                            newGrpChip.setPadding(a.dp(3), 0, a.dp(3), 0);
                            newGrpChip.setMinimumHeight(a.dp(48));
                            newGrpChip.setContentDescription("新建搜索分组");
                            newGrpTv.setText("新建分组");
                            newGrpTv.setTextSize(13);
                            newGrpTv.setEllipsize(TextUtils.TruncateAt.END);
                            groupSlot.addView(newGrpChip, new FrameLayout.LayoutParams(-1, -2));
                            groupSlot.setVisibility(
                                    searchChannelMode[0] == PanSearchHub.MODE_SUBSCRIPTION
                                            ? View.VISIBLE
                                            : View.GONE);
                        } else {
                            groupStripRow.addView(
                                    newGrpChip, new LinearLayout.LayoutParams(-2, -2));
                        }
                        if (!grpState.groups.isEmpty()) {
                            TextView manageGrpChip = a.text("管理分组", 11.5f, p.textSecondary);
                            manageGrpChip.setTag("search-group-manage-btn");
                            manageGrpChip.setSingleLine(true);
                            manageGrpChip.setPadding(a.dp(10), a.dp(5), a.dp(10), a.dp(5));
                            manageGrpChip.setBackground(MobileTheme.pillBg(a, false, 999));
                            MobileMotion.bindPress(manageGrpChip, 0.94f);
                            manageGrpChip.setOnClickListener(
                                    v ->
                                            showSearchGroupManagerSheet(
                                                    a,
                                                    () -> {
                                                        if (updateScopeSummaryRef[0] != null) {
                                                            updateScopeSummaryRef[0].run();
                                                        }
                                                        String curKw =
                                                                input.getText().toString().trim();
                                                        if (!curKw.isEmpty()
                                                                && runSearchRefForChips[0]
                                                                        != null) {
                                                            runSearchRefForChips[0].run();
                                                        }
                                                    }));
                            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
                            mlp.leftMargin = a.dp(6);
                            groupStripRow.addView(manageGrpChip, mlp);
                        }
                    } else {
                        groupStripScroll.setVisibility(View.GONE);
                    }

                    // Render removable pinned-source chips when specific ad-hoc sites are pinned
                    pinnedStripRow.removeAllViews();
                    if (siteCount > 0) {
                        pinnedStripScroll.setVisibility(View.VISIBLE);
                        Map<String, String> nameByKey = new LinkedHashMap<>();
                        for (Cms.Site s : availSearchable) {
                            nameByKey.put(s.key, s.name);
                        }
                        for (final String pinnedKey : effSelectedSites) {
                            String label = nameByKey.get(pinnedKey);
                            if (label == null || label.trim().isEmpty()) label = pinnedKey;
                            TextView chip = a.text(label + " ×", 11.5f, p.accent);
                            chip.setTag("search-pinned-chip:" + pinnedKey);
                            chip.setTypeface(null, Typeface.BOLD);
                            chip.setSingleLine(true);
                            chip.setPadding(a.dp(10), a.dp(4.5f), a.dp(10), a.dp(4.5f));
                            chip.setBackground(
                                    a.bg(
                                            MobileTheme.withAlpha(p.accent, p.isDark ? 0x2A : 0x16),
                                            999));
                            MobileMotion.bindPress(chip, 0.94f);
                            chip.setOnClickListener(
                                    v -> {
                                        SELECTED_SITE_KEYS.remove(pinnedKey);
                                        persistPinnedSitesIfAllowed(a);
                                        if (updateScopeSummaryRef[0] != null) {
                                            updateScopeSummaryRef[0].run();
                                        }
                                        String curKw = input.getText().toString().trim();
                                        if (!curKw.isEmpty() && runSearchRefForChips[0] != null) {
                                            runSearchRefForChips[0].run();
                                        }
                                    });
                            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
                            clp.rightMargin = a.dp(6);
                            pinnedStripRow.addView(chip, clp);
                        }
                        TextView saveAsGrp = a.text("存为分组", 11.5f, p.accent);
                        saveAsGrp.setTag("search-pinned-save-group-btn");
                        saveAsGrp.setTypeface(null, Typeface.BOLD);
                        saveAsGrp.setSingleLine(true);
                        saveAsGrp.setPadding(a.dp(10), a.dp(4.5f), a.dp(10), a.dp(4.5f));
                        saveAsGrp.setBackground(MobileTheme.pillBg(a, false, 999));
                        MobileMotion.bindPress(saveAsGrp, 0.94f);
                        saveAsGrp.setOnClickListener(
                                v ->
                                        showSearchGroupEditorSheet(
                                                a,
                                                null,
                                                effSelectedSites,
                                                () -> {
                                                    SELECTED_SITE_KEYS.clear();
                                                    persistPinnedSitesIfAllowed(a);
                                                    if (updateScopeSummaryRef[0] != null) {
                                                        updateScopeSummaryRef[0].run();
                                                    }
                                                    String curKw =
                                                            input.getText().toString().trim();
                                                    if (!curKw.isEmpty()
                                                            && runSearchRefForChips[0] != null) {
                                                        runSearchRefForChips[0].run();
                                                    }
                                                }));
                        LinearLayout.LayoutParams sglp = new LinearLayout.LayoutParams(-2, -2);
                        sglp.rightMargin = a.dp(6);
                        pinnedStripRow.addView(saveAsGrp, sglp);

                        TextView clearPinned = a.text("恢复全源", 11.5f, p.textSecondary);
                        clearPinned.setTag("search-pinned-clear-btn");
                        clearPinned.setSingleLine(true);
                        clearPinned.setPadding(a.dp(10), a.dp(4.5f), a.dp(10), a.dp(4.5f));
                        clearPinned.setBackground(MobileTheme.pillBg(a, false, 999));
                        MobileMotion.bindPress(clearPinned, 0.94f);
                        clearPinned.setOnClickListener(
                                v -> {
                                    SELECTED_SITE_KEYS.clear();
                                    persistPinnedSitesIfAllowed(a);
                                    if (updateScopeSummaryRef[0] != null) {
                                        updateScopeSummaryRef[0].run();
                                    }
                                    String curKw = input.getText().toString().trim();
                                    if (!curKw.isEmpty() && runSearchRefForChips[0] != null) {
                                        runSearchRefForChips[0].run();
                                    }
                                });
                        pinnedStripRow.addView(clearPinned, new LinearLayout.LayoutParams(-2, -2));
                    } else {
                        pinnedStripScroll.setVisibility(View.GONE);
                    }
                };
        updateScopeSummaryRef[0] = updateScopeSummary;
        updateScopeSummary.run();

        final Runnable updateModePills =
                () -> {
                    boolean exact = exactMode[0];
                    selectSearchSegment(a, fuzzyPill, !exact);
                    selectSearchSegment(a, exactPill, exact);
                };
        updateModePills.run();

        // 2. History chips + status row
        final LinearLayout historySection = a.vertical();
        historySection.setPadding(0, 0, 0, 0);
        controls.addView(historySection, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout statusRow = a.row();
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(a.dp(2), a.dp(6), a.dp(2), a.dp(6));

        final TextView statusText = a.text("", 12.5f, p.textSecondary);
        statusText.setMaxLines(2);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView pauseResumeBtn = a.text("暂停", 11.5f, p.accent);
        pauseResumeBtn.setMinHeight(a.dp(36));
        pauseResumeBtn.setTag("search-pause-resume-btn");
        pauseResumeBtn.setTypeface(null, Typeface.BOLD);
        pauseResumeBtn.setSingleLine(true);
        pauseResumeBtn.setPadding(a.dp(11), a.dp(4.5f), a.dp(11), a.dp(4.5f));
        pauseResumeBtn.setBackground(
                a.bg(MobileTheme.withAlpha(p.accent, p.isDark ? 0x28 : 0x16), 999));
        pauseResumeBtn.setVisibility(View.GONE);
        MobileMotion.bindPress(pauseResumeBtn, 0.93f);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(-2, -2);
        prLp.leftMargin = a.dp(6);
        statusRow.addView(pauseResumeBtn, prLp);

        final TextView stopBtn = a.text("结束", 11.5f, p.danger);
        stopBtn.setMinHeight(a.dp(36));
        stopBtn.setTag("search-stop-btn");
        stopBtn.setTypeface(null, Typeface.BOLD);
        stopBtn.setSingleLine(true);
        stopBtn.setPadding(a.dp(11), a.dp(4.5f), a.dp(11), a.dp(4.5f));
        stopBtn.setBackground(a.bg(MobileTheme.withAlpha(p.danger, p.isDark ? 0x2A : 0x16), 999));
        stopBtn.setVisibility(View.GONE);
        MobileMotion.bindPress(stopBtn, 0.93f);
        LinearLayout.LayoutParams stBtnLp = new LinearLayout.LayoutParams(-2, -2);
        stBtnLp.leftMargin = a.dp(6);
        statusRow.addView(stopBtn, stBtnLp);

        page.addView(statusRow, new LinearLayout.LayoutParams(-1, -2));

        // 3. Content host: Results area + Live Initial-Letter / Title Suggestion Panel
        final FrameLayout contentHost = new FrameLayout(a);
        page.addView(contentHost, new LinearLayout.LayoutParams(-1, 0, 1f));

        final FrameLayout resultsStage = new FrameLayout(a);
        contentHost.addView(resultsStage, new FrameLayout.LayoutParams(-1, -1));

        final ScrollView suggestScroll = new ScrollView(a);
        suggestScroll.setTag("search-suggest-panel");
        suggestScroll.setVerticalScrollBarEnabled(false);
        suggestScroll.setVisibility(View.GONE);
        suggestScroll.setClickable(true);
        suggestScroll.setFocusable(false);
        final LinearLayout suggestCol = a.vertical();
        suggestCol.setPadding(0, a.dp(8), 0, a.dp(24));
        suggestScroll.addView(suggestCol, new ScrollView.LayoutParams(-1, -2));
        contentHost.addView(suggestScroll, new FrameLayout.LayoutParams(-1, -1));

        final IncrementalResultPlan renderPlan = new IncrementalResultPlan();
        final LinearLayout[] filterContainerRef = {null};
        final LinearLayout[] listContainerRef = {null};
        final ScrollView[] listScrollRef = {null};
        final LinearLayout[] pagerRowRef = {null};
        final long[] renderedQuerySeq = {-1L};
        final String[] renderedFilterKey = {""};
        final int[] renderedPageIdx = {-1};
        final int[] renderedPageItemCount = {0};
        final TextView[] allFilterChipRef = {null};
        final Map<String, TextView> siteFilterChips = new LinkedHashMap<>();
        final long[] mountedStageQuerySeq = {-1L};
        final boolean[] mountedStageSidebar = {DEFAULT_SEARCH_SIDEBAR};
        final int[] mountedStageColumns = {0};
        final int[] mountedStageWidth = {0};
        final int[] mountedSidebarWidth = {0};
        final Runnable[] runSearch = new Runnable[1];
        final int bottomPad =
                shell.isClassicChromeStyle()
                        ? (shell.getBottomDockClearancePx() + a.dp(24))
                        : (a.navigationBarHeight() + a.dp(106));

        final Runnable syncSearchControls =
                () -> {
                    SearchSession s = displayedSession[0];
                    if (s == null || s.cancelled || !s.isActive()) {
                        pauseResumeBtn.setVisibility(View.GONE);
                        stopBtn.setVisibility(View.GONE);
                        return;
                    }
                    pauseResumeBtn.setVisibility(View.VISIBLE);
                    stopBtn.setVisibility(View.VISIBLE);
                    if (s.paused) {
                        pauseResumeBtn.setText("继续");
                        pauseResumeBtn.setTextColor(p.accentOnFill);
                        pauseResumeBtn.setBackground(MobileTheme.accentPillBg(a, 999));
                    } else {
                        pauseResumeBtn.setText("暂停");
                        pauseResumeBtn.setTextColor(p.accent);
                        pauseResumeBtn.setBackground(
                                a.bg(MobileTheme.withAlpha(p.accent, p.isDark ? 0x28 : 0x16), 999));
                    }
                };

        pauseResumeBtn.setOnClickListener(
                v -> {
                    SearchSession s = displayedSession[0];
                    if (s == null || !s.isActive()) return;
                    if (s.paused) {
                        s.resume();
                    } else {
                        s.pause();
                    }
                    statusText.setText(s.status());
                    syncSearchControls.run();
                });

        final Runnable rebuildResults =
                new Runnable() {
                    @Override
                    public void run() {
                        final SearchSession session = displayedSession[0];
                        syncSearchControls.run();
                        if (session == null
                                || !session.canRenderResults(
                                        a.privateMode, a.config, a.engineEpoch)) {
                            renderPlan.reset();
                            mountedStageQuerySeq[0] = -1L;
                            filterContainerRef[0] = null;
                            listContainerRef[0] = null;
                            listScrollRef[0] = null;
                            pagerRowRef[0] = null;
                            renderedQuerySeq[0] = -1L;
                            renderedFilterKey[0] = "";
                            renderedPageIdx[0] = -1;
                            renderedPageItemCount[0] = 0;
                            allFilterChipRef[0] = null;
                            siteFilterChips.clear();
                            resultsStage.removeAllViews();
                            return;
                        }
                        statusText.setText(session.status());
                        // Append-only snapshot: preserve arrival order so already-displayed cards
                        // and scroll positions NEVER jump back to the top when new sources finish!
                        List<Hit> snapshot = session.snapshotHits();
                        if (snapshot.isEmpty()) {
                            renderPlan.reset();
                            mountedStageQuerySeq[0] = -1L;
                            filterContainerRef[0] = null;
                            listContainerRef[0] = null;
                            listScrollRef[0] = null;
                            pagerRowRef[0] = null;
                            renderedQuerySeq[0] = -1L;
                            renderedFilterKey[0] = "";
                            renderedPageIdx[0] = -1;
                            renderedPageItemCount[0] = 0;
                            allFilterChipRef[0] = null;
                            siteFilterChips.clear();
                            resultsStage.removeAllViews();
                            if (session.isComplete()) {
                                renderZeroHitsEmpty(shell, resultsStage, session.keyword);
                            }
                            return;
                        }

                        Map<String, Integer> siteCounts = new LinkedHashMap<>();
                        Map<String, String> siteNames = new LinkedHashMap<>();
                        for (Hit h : snapshot) {
                            Integer prev = siteCounts.get(h.site.key);
                            siteCounts.put(h.site.key, (prev == null ? 0 : prev) + 1);
                            siteNames.put(h.site.key, h.site.name);
                        }
                        String curFilter = session.selectedSiteFilter();
                        if (!curFilter.isEmpty() && !siteCounts.containsKey(curFilter)) {
                            session.setSelectedSiteFilter("");
                            curFilter = "";
                        }

                        float density = a.getResources().getDisplayMetrics().density;
                        int measured = resultsStage.getWidth();
                        if (measured <= 0) measured = Math.max(1, a.windowWidth() - a.dp(32));
                        int stageWidth =
                                Math.min(
                                        measured,
                                        a.dp(MobileLargeScreenPolicy.SEARCH_CONTENT_MAX_DP));
                        int sidebarWidth =
                                a.dp(
                                        MobileLargeScreenPolicy.searchSidebarDp(
                                                stageWidth / density,
                                                a.mobilePrefs()
                                                        .getBoolean(
                                                                Prefs.SEARCH_PLATFORM_SIDEBAR,
                                                                DEFAULT_SEARCH_SIDEBAR)));
                        boolean useSidebar = sidebarWidth > 0;
                        int gridCols =
                                MobileLargeScreenPolicy.searchColumns(
                                        (stageWidth - sidebarWidth - (useSidebar ? a.dp(4) : 0))
                                                / density,
                                        a.getResources().getConfiguration().fontScale);
                        IncrementalResultPlan.Diff diff =
                                renderPlan.planUpdate(
                                        session.querySeq,
                                        curFilter,
                                        useSidebar,
                                        session.exactMode,
                                        snapshot.size());
                        boolean sameVisiblePage =
                                renderedQuerySeq[0] == session.querySeq
                                        && renderedFilterKey[0].equals(curFilter)
                                        && renderedPageIdx[0] == session.resultPage;
                        boolean sameQueryAndPage = !diff.fullRebuild && sameVisiblePage;
                        boolean userScrolledCurrentFullPage =
                                sameQueryAndPage
                                        && renderedPageItemCount[0] >= RESULTS_PER_PAGE
                                        && listScrollRef[0] != null
                                        && listScrollRef[0].getScrollY() > a.dp(8);
                        boolean freezeCurrentPage =
                                listContainerRef[0] != null
                                        && (shouldFreezeVisiblePageDuringStream(
                                                        session.isComplete(),
                                                        renderedPageItemCount[0],
                                                        RESULTS_PER_PAGE,
                                                        sameQueryAndPage)
                                                || userScrolledCurrentFullPage
                                                || (sameQueryAndPage
                                                        && renderedPageItemCount[0]
                                                                >= RESULTS_PER_PAGE));

                        // Always stream incrementally in BOTH fuzzy and exact modes so scrolling
                        // either the site sidebar or the results grid NEVER snaps back to top.
                        boolean allowIncremental = !diff.fullRebuild;
                        boolean stageMountedForQuery =
                                mountedStageQuerySeq[0] == session.querySeq
                                        && mountedStageSidebar[0] == useSidebar
                                        && mountedStageColumns[0] == gridCols
                                        && mountedStageWidth[0] == stageWidth
                                        && mountedSidebarWidth[0] == sidebarWidth
                                        && filterContainerRef[0] != null
                                        && listContainerRef[0] != null;

                        if (stageMountedForQuery) {
                            // Keep BOTH ScrollViews alive: update site counts & highlights
                            // in-place,
                            // append new routes to the bottom of leftSv, and stream new hits to the
                            // bottom of rightSv without ever jumping back to top.
                            updateFilterChipsInPlace(
                                    a,
                                    allFilterChipRef[0],
                                    filterContainerRef[0],
                                    siteFilterChips,
                                    siteCounts,
                                    siteNames,
                                    snapshot.size(),
                                    curFilter,
                                    useSidebar,
                                    session,
                                    this);
                            int filteredTotal = countFilteredHits(snapshot, curFilter);
                            if (freezeCurrentPage) {
                                updatePaginationFooterInPlace(
                                        a,
                                        listContainerRef[0],
                                        pagerRowRef,
                                        filteredTotal,
                                        session,
                                        this);
                                return;
                            }
                            if (allowIncremental && sameQueryAndPage && session.resultPage == 0) {
                                int remainingRoom =
                                        Math.max(0, RESULTS_PER_PAGE - renderedPageItemCount[0]);
                                if (remainingRoom > 0) {
                                    if (pagerRowRef[0] != null) {
                                        listContainerRef[0].removeView(pagerRowRef[0]);
                                        pagerRowRef[0] = null;
                                    }
                                    int appended =
                                            populateHitRowsRange(
                                                    a,
                                                    listContainerRef[0],
                                                    snapshot,
                                                    diff.appendFromIndex,
                                                    curFilter,
                                                    gridCols,
                                                    remainingRoom);
                                    renderedPageItemCount[0] += appended;
                                }
                                if (filteredTotal > RESULTS_PER_PAGE) {
                                    updatePaginationFooterInPlace(
                                            a,
                                            listContainerRef[0],
                                            pagerRowRef,
                                            filteredTotal,
                                            session,
                                            this);
                                }
                                return;
                            }
                            // User explicitly switched site filter or pagination page: keep leftSv
                            // scroll intact and update only the right list pane.
                            listContainerRef[0].removeAllViews();
                            pagerRowRef[0] = null;
                            renderedPageItemCount[0] =
                                    populateResultPage(
                                            a,
                                            listContainerRef[0],
                                            snapshot,
                                            curFilter,
                                            gridCols,
                                            session,
                                            pagerRowRef,
                                            this);
                            renderedQuerySeq[0] = session.querySeq;
                            renderedFilterKey[0] = curFilter;
                            renderedPageIdx[0] = session.resultPage;
                            if (listScrollRef[0] != null) {
                                listScrollRef[0].scrollTo(0, 0);
                            }
                            return;
                        }

                        final int oldScrollY =
                                sameVisiblePage && listScrollRef[0] != null
                                        ? listScrollRef[0].getScrollY()
                                        : 0;
                        int firstVisibleItem = 0;
                        int rowOffset = 0;
                        LinearLayout oldRows = listContainerRef[0];
                        if (oldScrollY > 0 && oldRows != null) {
                            for (int i = 0; i < oldRows.getChildCount(); i++) {
                                View row = oldRows.getChildAt(i);
                                if (!"search-result-grid-row".equals(row.getTag())) break;
                                firstVisibleItem = i * Math.max(1, mountedStageColumns[0]);
                                rowOffset = Math.max(0, oldScrollY - row.getTop());
                                if (row.getBottom() <= oldScrollY) continue;
                                break;
                            }
                        }
                        final int anchor = firstVisibleItem;
                        final int offset = rowOffset;
                        resultsStage.removeAllViews();
                        siteFilterChips.clear();
                        pagerRowRef[0] = null;
                        mountedStageQuerySeq[0] = session.querySeq;
                        mountedStageSidebar[0] = useSidebar;
                        mountedStageColumns[0] = gridCols;
                        mountedStageWidth[0] = stageWidth;
                        mountedSidebarWidth[0] = sidebarWidth;
                        if (useSidebar) {
                            LinearLayout split = a.row();
                            resultsStage.addView(
                                    split,
                                    new FrameLayout.LayoutParams(
                                            stageWidth,
                                            -1,
                                            Gravity.TOP | Gravity.CENTER_HORIZONTAL));

                            ScrollView leftSv = new ScrollView(a);
                            leftSv.setTag("search-site-scroll");
                            leftSv.setVerticalScrollBarEnabled(false);
                            LinearLayout leftCol = a.vertical();
                            leftCol.setPadding(0, a.dp(4), a.dp(8), bottomPad);
                            allFilterChipRef[0] =
                                    addPlatformFilterItem(
                                            a,
                                            leftCol,
                                            "全部 (" + snapshot.size() + ")",
                                            curFilter.isEmpty(),
                                            true,
                                            () -> {
                                                session.setSelectedSiteFilter("");
                                                run();
                                            });
                            for (Map.Entry<String, Integer> e : siteCounts.entrySet()) {
                                final String sKey = e.getKey();
                                TextView chip =
                                        addPlatformFilterItem(
                                                a,
                                                leftCol,
                                                siteNames.get(sKey) + " (" + e.getValue() + ")",
                                                sKey.equals(curFilter),
                                                true,
                                                () -> {
                                                    session.setSelectedSiteFilter(
                                                            toggleSiteFilter(
                                                                    session.selectedSiteFilter(),
                                                                    sKey));
                                                    run();
                                                });
                                siteFilterChips.put(sKey, chip);
                            }
                            leftSv.addView(leftCol);
                            split.addView(leftSv, new LinearLayout.LayoutParams(sidebarWidth, -1));

                            ScrollView rightSv = new ScrollView(a);
                            rightSv.setTag("search-result-scroll");
                            rightSv.setVerticalScrollBarEnabled(false);
                            shell.bindScrollBehavior(rightSv);
                            LinearLayout rightCol = a.vertical();
                            rightCol.setPadding(a.dp(4), a.dp(4), 0, bottomPad);
                            renderedPageItemCount[0] =
                                    populateResultPage(
                                            a,
                                            rightCol,
                                            snapshot,
                                            curFilter,
                                            gridCols,
                                            session,
                                            pagerRowRef,
                                            this);
                            rightSv.addView(rightCol);
                            split.addView(rightSv, new LinearLayout.LayoutParams(0, -1, 1f));
                            filterContainerRef[0] = leftCol;
                            listContainerRef[0] = rightCol;
                            listScrollRef[0] = rightSv;
                        } else {
                            LinearLayout vBox = a.vertical();
                            resultsStage.addView(
                                    vBox,
                                    new FrameLayout.LayoutParams(
                                            stageWidth,
                                            -1,
                                            Gravity.TOP | Gravity.CENTER_HORIZONTAL));

                            HorizontalScrollView topHsv = new HorizontalScrollView(a);
                            topHsv.setHorizontalScrollBarEnabled(false);
                            topHsv.setPadding(0, a.dp(2), 0, a.dp(8));
                            LinearLayout chipRow = a.row();
                            allFilterChipRef[0] =
                                    addPlatformFilterItem(
                                            a,
                                            chipRow,
                                            "全部 (" + snapshot.size() + ")",
                                            curFilter.isEmpty(),
                                            false,
                                            () -> {
                                                session.setSelectedSiteFilter("");
                                                run();
                                            });
                            for (Map.Entry<String, Integer> e : siteCounts.entrySet()) {
                                final String sKey = e.getKey();
                                TextView chip =
                                        addPlatformFilterItem(
                                                a,
                                                chipRow,
                                                siteNames.get(sKey) + " · " + e.getValue(),
                                                sKey.equals(curFilter),
                                                false,
                                                () -> {
                                                    session.setSelectedSiteFilter(
                                                            toggleSiteFilter(
                                                                    session.selectedSiteFilter(),
                                                                    sKey));
                                                    run();
                                                });
                                siteFilterChips.put(sKey, chip);
                            }
                            topHsv.addView(chipRow);
                            vBox.addView(topHsv, new LinearLayout.LayoutParams(-1, -2));

                            ScrollView listSv = new ScrollView(a);
                            listSv.setTag("search-result-scroll");
                            listSv.setVerticalScrollBarEnabled(false);
                            shell.bindScrollBehavior(listSv);
                            LinearLayout listCol = a.vertical();
                            listCol.setPadding(0, a.dp(2), 0, bottomPad);
                            renderedPageItemCount[0] =
                                    populateResultPage(
                                            a,
                                            listCol,
                                            snapshot,
                                            curFilter,
                                            gridCols,
                                            session,
                                            pagerRowRef,
                                            this);
                            listSv.addView(listCol);
                            vBox.addView(listSv, new LinearLayout.LayoutParams(-1, 0, 1f));
                            filterContainerRef[0] = chipRow;
                            listContainerRef[0] = listCol;
                            listScrollRef[0] = listSv;
                        }
                        renderedQuerySeq[0] = session.querySeq;
                        renderedFilterKey[0] = curFilter;
                        renderedPageIdx[0] = session.resultPage;
                        if (oldScrollY > 0 && listScrollRef[0] != null) {
                            final ScrollView svTarget = listScrollRef[0];
                            final LinearLayout newRows = listContainerRef[0];
                            svTarget.addOnLayoutChangeListener(
                                    new View.OnLayoutChangeListener() {
                                        @Override
                                        public void onLayoutChange(
                                                View v,
                                                int l,
                                                int t,
                                                int r,
                                                int b,
                                                int ol,
                                                int ot,
                                                int or,
                                                int ob) {
                                            v.removeOnLayoutChangeListener(this);
                                            if (listScrollRef[0] != svTarget
                                                    || renderedQuerySeq[0] != session.querySeq
                                                    || renderedPageIdx[0] != session.resultPage
                                                    || !renderedFilterKey[0].equals(
                                                            session.selectedSiteFilter())) return;
                                            int index =
                                                    MobileLargeScreenPolicy.reflowResultRow(
                                                            anchor,
                                                            gridCols,
                                                            newRows.getChildCount());
                                            View row = newRows.getChildAt(index);
                                            if (row == null) return;
                                            int clamped =
                                                    Math.min(
                                                            offset,
                                                            Math.max(0, row.getHeight() - 1));
                                            svTarget.scrollTo(
                                                    0, Math.max(0, row.getTop() + clamped));
                                        }
                                    });
                        }
                    }
                };

        resultsStage.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (r - l == or - ol
                            || r <= l
                            || displayedSession[0] == null
                            || a.isInPipModeSafe()
                            || !a.foreground
                            || a.isStalePostPipBounds(r - l, b - t)) return;
                    resultsStage.post(
                            () -> {
                                if (UiCompat.isAttached(resultsStage)
                                        && a.foreground
                                        && !a.isInPipModeSafe()) {
                                    rebuildResults.run();
                                }
                            });
                });

        stopBtn.setOnClickListener(
                v -> {
                    SearchSession s = displayedSession[0];
                    if (s == null || !s.isActive()) return;
                    s.stop();
                    statusText.setText(s.status());
                    syncSearchControls.run();
                    if (s.snapshotHits().isEmpty()) {
                        rebuildResults.run();
                    }
                });

        final boolean[] suppressSuggestWatcher = {false};
        final AtomicInteger suggestSeq = new AtomicInteger(0);
        final Future<?>[] offlineSuggestFuture = {null};
        final Future<?>[] onlineSuggestFuture = {null};
        final Runnable[] pendingOnlineSuggest = {null};
        final String[] lastSuggestQuery = {""};
        final List<String>[] lastSuggestValues = new List[] {Collections.<String>emptyList()};
        final String[] lastStrongPrediction = {""};
        final Runnable[] runSearchLiteralRef = {null};

        final Runnable cancelSuggestions =
                () -> {
                    suggestSeq.incrementAndGet();
                    if (pendingOnlineSuggest[0] != null) {
                        a.ui.removeCallbacks(pendingOnlineSuggest[0]);
                        pendingOnlineSuggest[0] = null;
                    }
                    if (offlineSuggestFuture[0] != null) {
                        offlineSuggestFuture[0].cancel(true);
                        offlineSuggestFuture[0] = null;
                    }
                    if (onlineSuggestFuture[0] != null) {
                        onlineSuggestFuture[0].cancel(true);
                        onlineSuggestFuture[0] = null;
                    }
                };
        cancelSuggestionsRef[0] = cancelSuggestions;

        final Runnable dismissSuggestions =
                () -> {
                    cancelSuggestions.run();
                    if (suggestScroll.getVisibility() != View.GONE) {
                        suggestScroll.setVisibility(View.GONE);
                        historySection.setVisibility(View.VISIBLE);
                        statusRow.setVisibility(View.VISIBLE);
                        resultsStage.setVisibility(View.VISIBLE);
                    }
                };
        dismissSuggestionsRef[0] = dismissSuggestions;

        final StringAction setInputProgrammatically =
                text -> {
                    String safe = text == null ? "" : text;
                    suppressSuggestWatcher[0] = true;
                    try {
                        input.clearComposingText();
                        input.setText(safe);
                        input.setSelection(safe.length());
                    } finally {
                        suppressSuggestWatcher[0] = false;
                    }
                };

        final Runnable renderHistory =
                new Runnable() {
                    @Override
                    public void run() {
                        historySection.removeAllViews();
                        historySection.setPadding(0, 0, 0, 0);
                        if (a.privateMode) return;
                        List<String> hist = readSearchHistory(a);
                        if (hist.isEmpty()) return;
                        historySection.setPadding(0, a.dp(6), 0, a.dp(2));
                        LinearLayout hRow = a.row();
                        hRow.setGravity(Gravity.CENTER_VERTICAL);
                        TextView hTitle = a.text("最近搜索", 12.5f, p.textSecondary);
                        hTitle.setTypeface(null, Typeface.BOLD);
                        hRow.addView(hTitle);

                        TextView clear = a.text("清空", 12.5f, p.danger);
                        clear.setTypeface(null, Typeface.BOLD);
                        MobileMotion.bindPress(clear, 0.94f);
                        clear.setOnClickListener(
                                v ->
                                        MobileBottomSheet.showConfirm(
                                                a,
                                                "清空搜索历史？",
                                                "将移除全部 " + hist.size() + " 条最近搜索记录。",
                                                "清空历史",
                                                true,
                                                () -> {
                                                    if (!a.privateMode && a.prefs != null) {
                                                        a.prefs
                                                                .edit()
                                                                .remove(Prefs.GLOBAL_SEARCH_HISTORY)
                                                                .apply();
                                                    }
                                                    run();
                                                }));
                        clear.setMinHeight(a.dp(40));
                        clear.setGravity(Gravity.CENTER);
                        clear.setMinWidth(a.dp(48));

                        HorizontalScrollView hsv = new HorizontalScrollView(a);
                        hsv.setHorizontalScrollBarEnabled(false);
                        hsv.setPadding(a.dp(8), 0, 0, 0);
                        LinearLayout pills = a.row();
                        for (final String kw : hist) {
                            TextView chip = a.text(kw, 12.5f, p.textPrimary);
                            chip.setMinHeight(a.dp(40));
                            chip.setGravity(Gravity.CENTER);
                            chip.setSingleLine(true);
                            chip.setMaxWidth(a.dp(180));
                            chip.setEllipsize(TextUtils.TruncateAt.END);
                            chip.setBackground(
                                    MobileTheme.insetControl(a, MobileTheme.subtleBg(a, 10), 0, 5));
                            chip.setPadding(a.dp(11), a.dp(7), a.dp(11), a.dp(7));
                            MobileMotion.bindPress(chip, 0.94f);
                            chip.setOnClickListener(
                                    v -> {
                                        setInputProgrammatically.accept(kw);
                                        if (runSearchLiteralRef[0] != null) {
                                            runSearchLiteralRef[0].run();
                                        } else {
                                            runSearch[0].run();
                                        }
                                    });
                            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                            lp.rightMargin = a.dp(8);
                            pills.addView(chip, lp);
                        }
                        hsv.addView(pills);
                        hRow.addView(hsv, new LinearLayout.LayoutParams(0, -2, 1f));
                        hRow.addView(clear);
                        historySection.addView(hRow);
                    }
                };

        // This listener belongs to this view, not to the coordinator. A rebuilt Search tab can
        // take over delivery; a delayed paint from a hidden/superseded view must do nothing.
        final Runnable onBatchUi =
                new Runnable() {
                    private long lastPaint;
                    private long paintedSeq = -1L;
                    private boolean firstResultPainted;
                    private final Runnable paint =
                            () -> {
                                SearchSession s = displayedSession[0];
                                if (s == null
                                        || s != activeSession
                                        || s.cancelled
                                        || a.isFinishing()
                                        || a.isDestroyed()
                                        || a.switchingPrivacy
                                        || owner != a.current
                                        || s.renderer == null
                                        || s.renderer.get() != this
                                        || !s.matchesContext(
                                                a.privateMode, a.config, a.engineEpoch)) {
                                    return;
                                }
                                lastPaint = android.os.SystemClock.uptimeMillis();
                                if (s.hasHits()) firstResultPainted = true;
                                rebuildResults.run();
                            };

                    @Override
                    public void run() {
                        SearchSession s = displayedSession[0];
                        if (s == null) return;
                        if (paintedSeq != s.querySeq) {
                            paintedSeq = s.querySeq;
                            firstResultPainted = false;
                            lastPaint = 0L;
                        }
                        statusText.setText(s.status());
                        syncSearchControls.run();
                        long elapsed = android.os.SystemClock.uptimeMillis() - lastPaint;
                        a.ui.removeCallbacks(paint);
                        boolean firstHitsArrived = !firstResultPainted && s.hasHits();
                        if (firstHitsArrived || s.isComplete() || elapsed >= 80L) {
                            paint.run();
                        } else {
                            a.ui.postDelayed(paint, Math.max(16L, 80L - elapsed));
                        }
                    }
                };

        final ResolvedSearchRunner runWithSites =
                (q, activeConfig, sites) -> {
                    if (a.isFinishing()
                            || a.isDestroyed()
                            || a.switchingPrivacy
                            || a.current != owner
                            || a.config != activeConfig
                            || pageTokenHolder[0] != PAGE_TOKEN.get()) {
                        return;
                    }
                    PluginDialogStyler.clearInteractivePluginUiLeaseIfNoVisibleDialog(a);
                    final boolean isPanModeNow =
                            searchChannelMode[0] == PanSearchHub.MODE_PAN_SEARCH;
                    final List<Cms.Site> modePartitioned =
                            PanSearchHub.partitionSitesForMode(a, sites, searchChannelMode[0]);
                    SearchSourceGroup activeGroup =
                            isPanModeNow ? null : currentInMemoryGroupState().activeGroup();
                    Set<String> effectivePinned =
                            isPanModeNow
                                    ? Collections.emptySet()
                                    : resolveEffectiveSelectedSiteKeys(
                                            SELECTED_SITE_KEYS, modePartitioned);
                    final boolean skipUtility =
                            !isPanModeNow && effectivePinned.isEmpty() && activeGroup == null;
                    final Set<String> warmKeys = new LinkedHashSet<>();
                    for (Cms.Site cand : modePartitioned) {
                        if (SourceController.hasWarmEngine(a, cand)) {
                            warmKeys.add(cand.key);
                        }
                    }
                    final String prefSiteKey =
                            a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "";
                    final List<Cms.Site> searchable =
                            orderSitesForFastSearch(
                                    SourcePreferences.prioritized(a, modePartitioned),
                                    prefSiteKey,
                                    warmKeys,
                                    skipUtility);
                    if (searchable.isEmpty()) {
                        invalidateSession();
                        displayedSession[0] = null;
                        statusText.setText(
                                isPanModeNow
                                        ? "暂无可用盘搜源，请点击上方齿轮「盘搜配置」添加 PanSou 地址、自定义接口或导入含盘搜的订阅源"
                                        : (activeGroup != null
                                                ? ("当前搜索分组「" + activeGroup.name + "」中没有可用片源")
                                                : "当前勾选的仓库/片源中没有可搜索的线路"));
                        syncSearchControls.run();
                        renderZeroHitsEmpty(shell, resultsStage, q);
                        return;
                    }

                    final SearchSession session =
                            startSession(
                                    pageTokenHolder[0],
                                    q,
                                    a.privateMode,
                                    a.config,
                                    a.engineEpoch,
                                    a.generation,
                                    searchable.size(),
                                    exactMode[0]);
                    pageTokenHolder[0] = session.pageToken;
                    session.bind(owner, session.pageToken, a.generation, onBatchUi);
                    displayedSession[0] = session;
                    statusText.setText(session.status());
                    syncSearchControls.run();

                    final boolean lowHeap = SourceController.isConstrainedHeap(a);
                    final int configuredThreads =
                            Math.max(
                                    2,
                                    Math.min(
                                            lowHeap ? 6 : 14,
                                            a.prefs.getInt(Prefs.SEARCH_THREADS, 10)));
                    final int poolCap = lowHeap ? 10 : 22;
                    final WeakReference<MainActivity> host = new WeakReference<>(a);
                    SearchCoordinator.onLowMemoryHook =
                            () -> {
                                ImmersivePoster.trimMemory(
                                        android.content.ComponentCallbacks2
                                                .TRIM_MEMORY_RUNNING_CRITICAL);
                                MainActivity activity = host.get();
                                if (activity != null)
                                    SourceController.trimIdleSearchEngines(activity);
                            };
                    SearchCoordinator.configureMaxPoolThreads(poolCap);
                    SearchCoordinator.configureThreads(configuredThreads);
                    final int timeoutSec =
                            Prefs.clampSearchTimeoutSeconds(
                                    a.prefs.getInt(Prefs.SEARCH_TIMEOUT, 12));
                    final long perSourceTimeoutMs =
                            computePerSourceTimeoutMs(timeoutSec, searchable.size());
                    final long sessionTimeoutMs =
                            SearchCoordinator.computeSessionTimeoutMs(
                                    searchable.size(), perSourceTimeoutMs, poolCap);
                    final TvSearchContext searchCtx =
                            new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
                    final boolean filterSpam = searchable.size() > 1;
                    final String normalizedCacheQuery = SearchRanking.normalizeFuzzyTitle(q);

                    final SearchCoordinator coordinator =
                            new SearchCoordinator(
                                    (site, query) -> {
                                        boolean quick = site.quickSearch;
                                        String cacheKey =
                                                searchCtx.engineEpoch
                                                        + ":"
                                                        + (session.privateMode ? "1" : "0")
                                                        + ":"
                                                        + site.key
                                                        + ":"
                                                        + (quick ? "q" : "f")
                                                        + ":"
                                                        + normalizedCacheQuery;
                                        CachedSiteVideos cached = SITE_SEARCH_CACHE.get(cacheKey);
                                        long nowMs = System.currentTimeMillis();
                                        if (cached != null
                                                && (nowMs - cached.storedAtMs)
                                                        < SITE_SEARCH_CACHE_TTL_MS) {
                                            return cached.videos;
                                        }
                                        long startNs = System.nanoTime();
                                        String prevExtSite =
                                                MainActivity.ACTIVE_EXTENSION_SITE_KEY.get();
                                        MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(site.key);
                                        a.beginBackgroundRace();
                                        try {
                                            List<Cms.Video> vids =
                                                    Cms.listing(
                                                                    SourceController.engine(
                                                                                    a, site,
                                                                                    searchCtx)
                                                                            .search(
                                                                                    query, 1,
                                                                                    quick))
                                                            .videos;
                                            long elapsedMs =
                                                    TimeUnit.NANOSECONDS.toMillis(
                                                            System.nanoTime() - startNs);
                                            recordSiteSearchMetric(site.key, elapsedMs, true);
                                            List<Cms.Video> immutable =
                                                    vids == null || vids.isEmpty()
                                                            ? Collections.<Cms.Video>emptyList()
                                                            : Collections.unmodifiableList(
                                                                    new ArrayList<>(vids));
                                            if (shouldCacheSiteSearchResult(immutable)) {
                                                synchronized (SESSION_LOCK) {
                                                    if (session == activeSession
                                                            && session.isActive()) {
                                                        SITE_SEARCH_CACHE.put(
                                                                cacheKey,
                                                                new CachedSiteVideos(
                                                                        System.currentTimeMillis(),
                                                                        immutable));
                                                    }
                                                }
                                            }
                                            return immutable;
                                        } catch (Exception err) {
                                            long elapsedMs =
                                                    TimeUnit.NANOSECONDS.toMillis(
                                                            System.nanoTime() - startNs);
                                            recordSiteSearchMetric(site.key, elapsedMs, false);
                                            throw err;
                                        } finally {
                                            a.endBackgroundRace();
                                            if (prevExtSite == null) {
                                                MainActivity.ACTIVE_EXTENSION_SITE_KEY.remove();
                                            } else {
                                                MainActivity.ACTIVE_EXTENSION_SITE_KEY.set(
                                                        prevExtSite);
                                            }
                                        }
                                    },
                                    (site, videos, outcome) -> {
                                        if (outcome == SearchCoordinator.Outcome.TIMEOUT
                                                || outcome == SearchCoordinator.Outcome.FAILED) {
                                            recordSiteSearchMetric(
                                                    site.key, perSourceTimeoutMs, false);
                                        }
                                        final List<Hit> preparedHits;
                                        if (videos != null && !videos.isEmpty()) {
                                            List<Hit> rawHits = new ArrayList<>(videos.size());
                                            for (Cms.Video v : videos) {
                                                rawHits.add(new Hit(site, v));
                                            }
                                            preparedHits =
                                                    prepareIncomingSiteBatch(
                                                            rawHits,
                                                            session.keyword,
                                                            session.exactMode,
                                                            filterSpam);
                                        } else {
                                            preparedHits = Collections.emptyList();
                                        }
                                        a.ui.post(
                                                () -> {
                                                    if (a.isFinishing()
                                                            || a.isDestroyed()
                                                            || a.switchingPrivacy) {
                                                        return;
                                                    }
                                                    deliverRouteBatch(
                                                            session,
                                                            owner,
                                                            route(
                                                                    owner,
                                                                    a.current,
                                                                    a.back,
                                                                    MobileRootShell.activeTab),
                                                            a.privateMode,
                                                            a.config,
                                                            a.engineEpoch,
                                                            a.generation,
                                                            preparedHits);
                                                    if (session.isComplete()) {
                                                        persistSiteStatsIfDue(
                                                                a.mobilePrefs(),
                                                                a.privateMode,
                                                                true);
                                                    } else {
                                                        persistSiteStatsIfDue(
                                                                a.mobilePrefs(),
                                                                a.privateMode,
                                                                false);
                                                    }
                                                });
                                    },
                                    perSourceTimeoutMs,
                                    sessionTimeoutMs,
                                    32,
                                    poolCap);
                    session.coordinator = coordinator;
                    if (session.cancelled) {
                        coordinator.close();
                        return;
                    }
                    coordinator.start(searchable, q);
                };

        final StringAction launchResolvedSearch =
                resolvedQ -> {
                    final String q = resolvedQ == null ? "" : resolvedQ.trim();
                    if (q.isEmpty()) {
                        MobileMotion.shakeInvalid(input);
                        a.toast("请输入搜索关键词");
                        return;
                    }
                    boolean panModeLaunch = searchChannelMode[0] == PanSearchHub.MODE_PAN_SEARCH;
                    boolean hasSubscriptionSites =
                            a.config != null && a.config.sites != null && !a.config.sites.isEmpty();
                    if (!panModeLaunch && !hasSubscriptionSites) {
                        UiWidgets.showMobileImportDialog(a);
                        return;
                    }
                    if (panModeLaunch
                            && !hasSubscriptionSites
                            && PanSearchHub.buildConfiguredSites(a).isEmpty()) {
                        PanSearchHub.showConfigDialog(a, null);
                        return;
                    }
                    dismissSuggestions.run();
                    final long request = beginResolution();
                    pageTokenHolder[0] = request;
                    displayedSession[0] = null;
                    syncSearchControls.run();
                    hideSoftKeyboard(a, input);
                    saveSearchHistory(a, q);
                    renderHistory.run();
                    if (!a.privateMode && a.phonetic != null) {
                        final PhoneticSearchIndex idx = a.phonetic;
                        try {
                            a.phoneticWork.execute(() -> idx.prefer(q));
                        } catch (Exception ignored) {
                        }
                    }

                    renderPlan.reset();
                    mountedStageQuerySeq[0] = -1L;
                    filterContainerRef[0] = null;
                    listContainerRef[0] = null;
                    listScrollRef[0] = null;
                    pagerRowRef[0] = null;
                    renderedQuerySeq[0] = -1L;
                    renderedFilterKey[0] = "";
                    renderedPageIdx[0] = -1;
                    renderedPageItemCount[0] = 0;
                    allFilterChipRef[0] = null;
                    siteFilterChips.clear();
                    resultsStage.removeAllViews();

                    final Cms.Config activeConfig = a.config;
                    final TvSearchContext scope =
                            new TvSearchContext(activeConfig, a.privateMode, a.engineEpoch);
                    final int generation = a.generation;
                    if (!SELECTED_DEPOT_URLS.isEmpty()
                            && activeConfig != null
                            && activeConfig.depots != null) {
                        statusText.setText("正在同步加载勾选的 " + SELECTED_DEPOT_URLS.size() + " 个子仓库…");
                    } else {
                        statusText.setText("正在准备片源列表…");
                    }
                    if (!hasSubscriptionSites) {
                        runWithSites.start(q, activeConfig, Collections.emptyList());
                        return;
                    }
                    resolveSearchTargetsAsync(
                            a,
                            activeConfig,
                            sites -> {
                                if (request == PAGE_TOKEN.get()
                                        && generation == a.generation
                                        && scope.matches(a.config, a.privateMode, a.engineEpoch)) {
                                    runWithSites.start(q, activeConfig, sites);
                                }
                            });
                };

        abortModeSessionRef[0] =
                () -> {
                    dismissSuggestions.run();
                    final long aborted = beginResolution();
                    pageTokenHolder[0] = aborted;
                    displayedSession[0] = null;
                    renderPlan.reset();
                    mountedStageQuerySeq[0] = -1L;
                    filterContainerRef[0] = null;
                    listContainerRef[0] = null;
                    listScrollRef[0] = null;
                    pagerRowRef[0] = null;
                    renderedQuerySeq[0] = -1L;
                    renderedFilterKey[0] = "";
                    renderedPageIdx[0] = -1;
                    renderedPageItemCount[0] = 0;
                    allFilterChipRef[0] = null;
                    siteFilterChips.clear();
                    resultsStage.removeAllViews();
                    statusText.setText("");
                    syncSearchControls.run();
                };

        retriggerActiveQueryRef[0] =
                () -> {
                    String cur = input.getText() == null ? "" : input.getText().toString().trim();
                    if (!cur.isEmpty()) {
                        launchResolvedSearch.accept(cur);
                    }
                };

        final QuerySubmitAction submitQuery =
                (rawInput, literalOnly) -> {
                    final String q = rawInput == null ? "" : rawInput.trim();
                    if (q.isEmpty()) {
                        MobileMotion.shakeInvalid(input);
                        a.toast("请输入搜索关键词");
                        return;
                    }
                    boolean panModeLaunch = searchChannelMode[0] == PanSearchHub.MODE_PAN_SEARCH;
                    boolean hasSubscriptionSites =
                            a.config != null && a.config.sites != null && !a.config.sites.isEmpty();
                    if (!panModeLaunch && !hasSubscriptionSites) {
                        UiWidgets.showMobileImportDialog(a);
                        return;
                    }
                    if (panModeLaunch
                            && !hasSubscriptionSites
                            && PanSearchHub.buildConfiguredSites(a).isEmpty()) {
                        PanSearchHub.showConfigDialog(a, null);
                        return;
                    }
                    if (!shouldResolveInitialsOnSubmit(q, literalOnly)) {
                        launchResolvedSearch.accept(q);
                        return;
                    }
                    final String clean = sanitizeSuggestInput(q);
                    if (clean.equals(lastSuggestQuery[0]) && !lastStrongPrediction[0].isEmpty()) {
                        String picked = lastStrongPrediction[0];
                        setInputProgrammatically.accept(picked);
                        launchResolvedSearch.accept(picked);
                        return;
                    }
                    List<String> recent = readSearchHistory(a);
                    String syncResolved =
                            resolveExplicitSubmitSync(q, false, a.privateMode, a.phonetic, recent);
                    if (!syncResolved.isEmpty()) {
                        setInputProgrammatically.accept(syncResolved);
                        launchResolvedSearch.accept(syncResolved);
                        return;
                    }
                    if (a.privateMode) {
                        launchResolvedSearch.accept(q);
                        return;
                    }
                    // Pure ASCII initials not yet in local/cached suggestions: resolve quickly
                    // online before fanning out to spiders (aligned with TV explicit submit).
                    dismissSuggestions.run();
                    final long request = beginResolution();
                    pageTokenHolder[0] = request;
                    displayedSession[0] = null;
                    syncSearchControls.run();
                    hideSoftKeyboard(a, input);
                    statusText.setText("正在联想片名「" + clean + "」…");
                    final Cms.Config activeConfig = a.config;
                    final TvSearchContext scope =
                            new TvSearchContext(activeConfig, a.privateMode, a.engineEpoch);
                    final int generation = a.generation;
                    final PhoneticSearchIndex idx = a.phonetic;
                    final boolean numeric = MobileOnlineSuggest.isNumericInitialsToken(clean);
                    try {
                        onlineSuggestFuture[0] =
                                MobileOnlineSuggest.submit(
                                        () -> {
                                            if (a.privateMode
                                                    || Thread.currentThread().isInterrupted()) {
                                                return;
                                            }
                                            MobileOnlineSuggest.Result online =
                                                    MobileOnlineSuggest.fetchDetailed(
                                                            clean, false, idx, 8);
                                            List<String> local =
                                                    idx == null
                                                            ? Collections.<String>emptyList()
                                                            : idx.suggestTitles(
                                                                    clean, 8, true, recent);
                                            List<String> merged =
                                                    online.isEmpty()
                                                            ? local
                                                            : MobileOnlineSuggest
                                                                    .mergeDetailedSuggestions(
                                                                            online, local, clean,
                                                                            idx, 8);
                                            final String predicted =
                                                    MobileOnlineSuggest.selectAutoPrediction(
                                                            merged,
                                                            clean,
                                                            idx,
                                                            numeric,
                                                            !online.isEmpty());
                                            final String resolved =
                                                    predicted.isEmpty() ? q : predicted;
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing()
                                                                || a.isDestroyed()
                                                                || a.switchingPrivacy
                                                                || request != PAGE_TOKEN.get()
                                                                || generation != a.generation
                                                                || !scope.matches(
                                                                        a.config,
                                                                        a.privateMode,
                                                                        a.engineEpoch)) {
                                                            return;
                                                        }
                                                        if (!predicted.isEmpty()) {
                                                            setInputProgrammatically.accept(
                                                                    predicted);
                                                        }
                                                        launchResolvedSearch.accept(resolved);
                                                    });
                                        });
                    } catch (Exception ignored) {
                        launchResolvedSearch.accept(q);
                    }
                };

        runSearch[0] = () -> submitQuery.accept(input.getText().toString(), false);
        runSearchLiteralRef[0] = () -> submitQuery.accept(input.getText().toString(), true);

        final SuggestRenderAction renderSuggestPanel =
                (queryLabel, loadingOnline) -> {
                    final String cleanQ = queryLabel == null ? "" : queryLabel.trim();
                    if (cleanQ.isEmpty()) {
                        dismissSuggestions.run();
                        return;
                    }
                    List<String> values = lastSuggestValues[0];
                    if (values == null) values = Collections.emptyList();

                    historySection.setVisibility(View.GONE);
                    statusRow.setVisibility(View.GONE);
                    resultsStage.setVisibility(View.GONE);
                    suggestScroll.setVisibility(View.VISIBLE);
                    suggestScroll.scrollTo(0, 0);
                    suggestCol.removeAllViews();

                    LinearLayout head = a.row();
                    head.setGravity(Gravity.CENTER_VERTICAL);
                    TextView headTitle = a.text("猜你想搜", 13.5f, p.textPrimary);
                    headTitle.setTypeface(null, Typeface.BOLD);
                    head.addView(headTitle);

                    String metaLabel;
                    if (a.privateMode) {
                        metaLabel =
                                values.isEmpty() ? "离线词库联想" : ("离线词库联想 · " + values.size() + " 条");
                    } else if (!values.isEmpty()) {
                        metaLabel = "首字母/片名联想 · " + values.size() + " 条";
                    } else {
                        metaLabel = loadingOnline ? "正在联想片名…" : "首字母/片名联想";
                    }
                    TextView headMeta = a.text("  ·  " + metaLabel, 11.5f, p.textTertiary);
                    headMeta.setSingleLine(true);
                    headMeta.setEllipsize(TextUtils.TruncateAt.END);
                    head.addView(headMeta, new LinearLayout.LayoutParams(0, -2, 1f));

                    TextView collapseBtn = a.text("收起", 12f, p.textSecondary);
                    collapseBtn.setTag("search-suggest-dismiss-btn");
                    collapseBtn.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
                    collapseBtn.setBackground(MobileTheme.pillBg(a, false, 999));
                    MobileMotion.bindPress(collapseBtn, 0.94f);
                    collapseBtn.setOnClickListener(
                            v -> {
                                dismissSuggestions.run();
                                hideSoftKeyboard(a, input);
                            });
                    head.addView(collapseBtn);
                    LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(-1, -2);
                    hLp.bottomMargin = a.dp(10);
                    suggestCol.addView(head, hLp);

                    float density = a.getResources().getDisplayMetrics().density;
                    int stageW = contentHost.getWidth();
                    if (stageW <= 0) stageW = Math.max(1, a.windowWidth() - a.dp(32));
                    int cols = suggestGridColumns(stageW / Math.max(1f, density));
                    int count = Math.min(12, values.size());
                    int gap = a.dp(8);
                    LinearLayout row = null;
                    for (int i = 0; i < count; i++) {
                        final String title = values.get(i);
                        boolean rowStart = (i % cols == 0);
                        if (rowStart) {
                            row = a.row();
                            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                            rlp.bottomMargin = gap;
                            suggestCol.addView(row, rlp);
                        }
                        LinearLayout tile = a.row();
                        tile.setTag("search-suggest-item:" + title);
                        tile.setGravity(Gravity.CENTER_VERTICAL);
                        tile.setMinimumHeight(a.dp(44));
                        tile.setPadding(a.dp(13), a.dp(10), a.dp(12), a.dp(10));
                        tile.setBackground(MobileTheme.cardBg(a, 12));
                        MobileMotion.bindPress(tile, 0.97f);

                        int rankNum = i + 1;
                        int rankColor =
                                rankNum <= 3
                                        ? (p.isDark ? 0xFFF5C16C : 0xFFD97706)
                                        : p.textTertiary;
                        TextView rankTv =
                                a.text(
                                        String.format(Locale.ROOT, "%02d", rankNum),
                                        12.5f,
                                        rankColor);
                        rankTv.setTypeface(null, Typeface.BOLD);
                        LinearLayout.LayoutParams rkLp =
                                new LinearLayout.LayoutParams(a.dp(24), -2);
                        rkLp.rightMargin = a.dp(8);
                        tile.addView(rankTv, rkLp);

                        TextView nameTv = a.text(title, 14f, p.textPrimary);
                        nameTv.setTypeface(null, Typeface.BOLD);
                        nameTv.setSingleLine(true);
                        nameTv.setEllipsize(TextUtils.TruncateAt.END);
                        tile.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

                        MobileIcons.IconView goIc =
                                MobileIcons.create(a, MobileIcons.IC_SEARCH, 14f, p.textTertiary);
                        LinearLayout.LayoutParams icLp =
                                new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
                        icLp.leftMargin = a.dp(8);
                        tile.addView(goIc, icLp);

                        tile.setOnClickListener(
                                v -> {
                                    setInputProgrammatically.accept(title);
                                    submitQuery.accept(title, true);
                                });
                        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, -2, 1f);
                        if (cols > 1 && (i % cols) < cols - 1) {
                            tLp.rightMargin = gap;
                        }
                        row.addView(tile, tLp);
                    }
                    if (cols > 1 && count % cols != 0 && row != null) {
                        row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
                    }

                    TextView directBtn =
                            a.text(
                                    "直接搜索「" + cleanQ + "」",
                                    13f,
                                    count == 0 ? p.accentOnFill : p.accent);
                    directBtn.setTag("search-suggest-direct:" + cleanQ);
                    directBtn.setTypeface(null, Typeface.BOLD);
                    directBtn.setGravity(Gravity.CENTER);
                    directBtn.setSingleLine(true);
                    directBtn.setEllipsize(TextUtils.TruncateAt.END);
                    directBtn.setPadding(a.dp(16), a.dp(11), a.dp(16), a.dp(11));
                    directBtn.setBackground(
                            count == 0
                                    ? MobileTheme.accentPillBg(a, 12)
                                    : a.bg(
                                            MobileTheme.withAlpha(p.accent, p.isDark ? 0x24 : 0x14),
                                            12));
                    MobileMotion.bindPress(directBtn, 0.96f);
                    directBtn.setOnClickListener(
                            v -> {
                                setInputProgrammatically.accept(cleanQ);
                                submitQuery.accept(cleanQ, true);
                            });
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
                    dLp.topMargin = a.dp(4);
                    suggestCol.addView(directBtn, dLp);
                };

        final StringAction scheduleLiveSuggestions =
                rawText -> {
                    final String clean = sanitizeSuggestInput(rawText);
                    if (clean.isEmpty() || clean.length() > 36) {
                        lastSuggestQuery[0] = "";
                        lastSuggestValues[0] = Collections.emptyList();
                        lastStrongPrediction[0] = "";
                        dismissSuggestions.run();
                        return;
                    }
                    cancelSuggestions.run();
                    final int ticket = suggestSeq.get();
                    final boolean isPrivate = a.privateMode;
                    final boolean pinyinMode = MobileOnlineSuggest.isPinyinLikeQuery(clean);
                    final boolean numeric = MobileOnlineSuggest.isNumericInitialsToken(clean);
                    final List<String> recent = readSearchHistory(a);
                    try {
                        offlineSuggestFuture[0] =
                                a.phoneticWork.submit(
                                        () -> {
                                            if (a.phonetic == null) {
                                                try {
                                                    a.phoneticReady.await(6, TimeUnit.SECONDS);
                                                } catch (InterruptedException interrupted) {
                                                    Thread.currentThread().interrupt();
                                                    return;
                                                }
                                            }
                                            if (Thread.currentThread().isInterrupted()) return;
                                            final PhoneticSearchIndex idx = a.phonetic;
                                            final List<String> localValues =
                                                    idx == null
                                                            ? Collections.<String>emptyList()
                                                            : idx.suggestTitles(
                                                                    clean, 12, pinyinMode, recent);
                                            final MobileOnlineSuggest.Result cachedOnline =
                                                    isPrivate
                                                            ? MobileOnlineSuggest.Result.EMPTY
                                                            : MobileOnlineSuggest
                                                                    .peekCachedDetailed(
                                                                            clean, false);
                                            final boolean usedCachedOnline =
                                                    !cachedOnline.isEmpty();
                                            final List<String> initialValues =
                                                    usedCachedOnline
                                                            ? MobileOnlineSuggest
                                                                    .mergeDetailedSuggestions(
                                                                            cachedOnline,
                                                                            localValues,
                                                                            clean,
                                                                            idx,
                                                                            12)
                                                            : localValues;
                                            final String strongInitial =
                                                    MobileOnlineSuggest.selectAutoPrediction(
                                                            initialValues,
                                                            clean,
                                                            idx,
                                                            numeric,
                                                            usedCachedOnline);
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing()
                                                                || a.isDestroyed()
                                                                || a.switchingPrivacy
                                                                || ticket != suggestSeq.get()
                                                                || !clean.equals(
                                                                        sanitizeSuggestInput(
                                                                                input.getText()
                                                                                        .toString()))) {
                                                            return;
                                                        }
                                                        lastSuggestQuery[0] = clean;
                                                        lastSuggestValues[0] = initialValues;
                                                        lastStrongPrediction[0] = strongInitial;
                                                        boolean willFetchOnline =
                                                                !usedCachedOnline && !a.privateMode;
                                                        renderSuggestPanel.accept(
                                                                clean, willFetchOnline);
                                                        if (willFetchOnline) {
                                                            Runnable dispatch =
                                                                    () -> {
                                                                        pendingOnlineSuggest[0] =
                                                                                null;
                                                                        if (a.privateMode
                                                                                || a.isFinishing()
                                                                                || a.isDestroyed()
                                                                                || ticket
                                                                                        != suggestSeq
                                                                                                .get()
                                                                                || !clean.equals(
                                                                                        sanitizeSuggestInput(
                                                                                                input.getText()
                                                                                                        .toString()))) {
                                                                            return;
                                                                        }
                                                                        try {
                                                                            onlineSuggestFuture[0] =
                                                                                    MobileOnlineSuggest
                                                                                            .submit(
                                                                                                    () -> {
                                                                                                        if (a.privateMode
                                                                                                                || Thread
                                                                                                                        .currentThread()
                                                                                                                        .isInterrupted()) {
                                                                                                            return;
                                                                                                        }
                                                                                                        final
                                                                                                        MobileOnlineSuggest
                                                                                                                        .Result
                                                                                                                online =
                                                                                                                        MobileOnlineSuggest
                                                                                                                                .fetchDetailed(
                                                                                                                                        clean,
                                                                                                                                        false,
                                                                                                                                        idx,
                                                                                                                                        12);
                                                                                                        if (Thread
                                                                                                                .currentThread()
                                                                                                                .isInterrupted()) {
                                                                                                            return;
                                                                                                        }
                                                                                                        final
                                                                                                        List<
                                                                                                                        String>
                                                                                                                merged =
                                                                                                                        online
                                                                                                                                        .isEmpty()
                                                                                                                                ? localValues
                                                                                                                                : MobileOnlineSuggest
                                                                                                                                        .mergeDetailedSuggestions(
                                                                                                                                                online,
                                                                                                                                                localValues,
                                                                                                                                                clean,
                                                                                                                                                idx,
                                                                                                                                                12);
                                                                                                        final
                                                                                                        String
                                                                                                                strongMerged =
                                                                                                                        MobileOnlineSuggest
                                                                                                                                .selectAutoPrediction(
                                                                                                                                        merged,
                                                                                                                                        clean,
                                                                                                                                        idx,
                                                                                                                                        numeric,
                                                                                                                                        !online
                                                                                                                                                .isEmpty());
                                                                                                        a
                                                                                                                .ui
                                                                                                                .post(
                                                                                                                        () -> {
                                                                                                                            if (a.privateMode
                                                                                                                                    || a
                                                                                                                                            .isFinishing()
                                                                                                                                    || a
                                                                                                                                            .isDestroyed()
                                                                                                                                    || a.switchingPrivacy
                                                                                                                                    || ticket
                                                                                                                                            != suggestSeq
                                                                                                                                                    .get()
                                                                                                                                    || !clean
                                                                                                                                            .equals(
                                                                                                                                                    sanitizeSuggestInput(
                                                                                                                                                            input.getText()
                                                                                                                                                                    .toString()))) {
                                                                                                                                return;
                                                                                                                            }
                                                                                                                            lastSuggestQuery[
                                                                                                                                            0] =
                                                                                                                                    clean;
                                                                                                                            lastSuggestValues[
                                                                                                                                            0] =
                                                                                                                                    merged;
                                                                                                                            lastStrongPrediction[
                                                                                                                                            0] =
                                                                                                                                    strongMerged;
                                                                                                                            renderSuggestPanel
                                                                                                                                    .accept(
                                                                                                                                            clean,
                                                                                                                                            false);
                                                                                                                        });
                                                                                                    });
                                                                        } catch (
                                                                                Exception ignored) {
                                                                            onlineSuggestFuture[0] =
                                                                                    null;
                                                                        }
                                                                    };
                                                            pendingOnlineSuggest[0] = dispatch;
                                                            a.ui.postDelayed(dispatch, 130L);
                                                        }
                                                    });
                                        });
                    } catch (Exception ignored) {
                        offlineSuggestFuture[0] = null;
                    }
                };

        input.addTextChangedListener(
                new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(android.text.Editable s) {
                        if (suppressSuggestWatcher[0]) return;
                        scheduleLiveSuggestions.accept(s == null ? "" : s.toString());
                    }
                });

        runSearchRefForChips[0] = runSearch[0];
        View.OnClickListener switchMode =
                v -> {
                    boolean nextExact = v == exactPill;
                    if (exactMode[0] == nextExact) return;
                    exactMode[0] = nextExact;
                    a.mobilePrefs()
                            .edit()
                            .putBoolean(Prefs.MOBILE_SEARCH_EXACT_MODE, nextExact)
                            .apply();
                    updateModePills.run();
                    String curKeyword = input.getText().toString().trim();
                    if (!curKeyword.isEmpty()) {
                        // Cancel any in-flight query from the previous mode immediately so stale
                        // batches can never mix into the newly selected mode.
                        runSearch[0].run();
                    } else {
                        invalidateSession();
                        displayedSession[0] = null;
                        statusText.setText("");
                        rebuildResults.run();
                    }
                };
        fuzzyPill.setOnClickListener(switchMode);
        exactPill.setOnClickListener(switchMode);
        multiScopeBtn.setOnClickListener(
                v ->
                        showMultiSourceSelectorSheet(
                                a,
                                updateScopeSummary,
                                () -> {
                                    // Issue #214: Immediately run search after confirming selected
                                    // sources when keyword is non-empty.
                                    String curKeyword = input.getText().toString().trim();
                                    if (!curKeyword.isEmpty()) {
                                        runSearch[0].run();
                                    }
                                }));
        allDepotsBtn.setOnClickListener(
                v -> {
                    SELECTED_SITE_KEYS.clear();
                    SELECTED_DEPOT_URLS.clear();
                    activeSearchGroupId = "";
                    persistPinnedSitesIfAllowed(a);
                    persistSearchGroupsIfAllowed(a);
                    if (a.config != null
                            && a.config.depots != null
                            && a.config.depots.length() > 1) {
                        for (int i = 0; i < a.config.depots.length(); i++) {
                            JSONObject dep = a.config.depots.optJSONObject(i);
                            String u = dep == null ? "" : dep.optString("url", "").trim();
                            if (!u.isEmpty()) SELECTED_DEPOT_URLS.add(u);
                        }
                    }
                    updateScopeSummary.run();
                    String curKeyword = input.getText().toString().trim();
                    if (curKeyword.isEmpty()) {
                        a.toast(hasMultiDepots ? "已切换为全部仓库，输入关键词后立即全搜" : "已恢复搜索全部可用片源");
                        input.requestFocus();
                        showSoftKeyboard(a, input);
                    } else {
                        runSearch[0].run();
                    }
                });
        if (aiDiscoverPill != null) {
            aiDiscoverPill.setOnClickListener(
                    v ->
                            AiCinemaCopilot.showDiscoverySheet(
                                    a,
                                    pickedTitle -> {
                                        if (pickedTitle == null || pickedTitle.trim().isEmpty()) {
                                            return;
                                        }
                                        String cleanTitle = pickedTitle.trim();
                                        setInputProgrammatically.accept(cleanTitle);
                                        submitQuery.accept(cleanTitle, true);
                                    }));
        }

        goBtn.setOnClickListener(v -> runSearch[0].run());
        input.setOnEditorActionListener(
                (v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_SEARCH
                            || (event != null
                                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                        runSearch[0].run();
                        return true;
                    }
                    return false;
                });
        pasteChip.setOnClickListener(
                v -> {
                    ClipboardManager cm =
                            (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip()) {
                        ClipData clip = cm.getPrimaryClip();
                        if (clip != null
                                && clip.getItemCount() > 0
                                && clip.getItemAt(0).getText() != null) {
                            String txt = clip.getItemAt(0).getText().toString().trim();
                            if (!txt.isEmpty()) {
                                setInputProgrammatically.accept(txt);
                                submitQuery.accept(txt, false);
                                return;
                            }
                        }
                    }
                    MobileMotion.shakeInvalid(pasteChip);
                    a.toast("剪贴板为空");
                });

        renderHistory.run();
        onReattachSync[0] =
                () -> {
                    SearchSession cur = displayedSession[0];
                    if (cur == null) return;
                    if (cur != activeSession
                            || !cur.canRenderResults(a.privateMode, a.config, a.engineEpoch)) {
                        displayedSession[0] = null;
                        statusText.setText("");
                    } else if (cur.isActive()) {
                        cur.bind(owner, pageTokenHolder[0], a.generation, onBatchUi);
                    }
                    rebuildResults.run();
                };

        if (!MobileRootShell.pendingSearchKeyword.isEmpty()) {
            String kw = MobileRootShell.pendingSearchKeyword;
            MobileRootShell.pendingSearchKeyword = "";
            setInputProgrammatically.accept(kw);
            submitQuery.accept(kw, true);
        } else {
            SearchSession cached = cachedSessionFor(a.privateMode, a.config, a.engineEpoch);
            if (cached != null && !cached.keyword.isEmpty() && cached.exactMode == exactMode[0]) {
                displayedSession[0] = cached;
                setInputProgrammatically.accept(cached.keyword);
                if (cached.isActive()
                        && !cached.bind(owner, pageTokenHolder[0], a.generation, onBatchUi)) {
                    onPageExit();
                }
                statusText.setText(cached.status());
                rebuildResults.run();
            } else {
                // Fresh empty Search tab: auto-focus input so user can start typing immediately
                input.post(
                        () -> {
                            if (!a.isFinishing() && UiCompat.isAttached(input)) {
                                input.requestFocus();
                                showSoftKeyboard(a, input);
                            }
                        });
            }
        }
    }

    private static void renderZeroHitsEmpty(
            MobileRootShell shell, FrameLayout stage, String keyword) {
        MainActivity a = shell.a;
        MobileTheme.Palette p = MobileTheme.of(a);
        LinearLayout box = a.vertical();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(a.dp(24), a.dp(48), a.dp(24), a.dp(48));

        FrameLayout badge = MobileIcons.badge(a, MobileIcons.IC_SEARCH, p.textSecondary, 50, 24);
        box.addView(badge, new LinearLayout.LayoutParams(a.dp(50), a.dp(50)));
        a.gap(box, 14);

        String titleStr =
                (keyword == null || keyword.isEmpty())
                        ? "暂未找到匹配影片"
                        : ("未找到与「" + keyword + "」相关的影片");
        TextView head = a.text(titleStr, 15.5f, p.textPrimary);
        head.setTypeface(null, Typeface.BOLD);
        head.setGravity(Gravity.CENTER);
        box.addView(head);
        a.gap(box, 6);

        TextView hint = a.text("可尝试缩短关键词，或切换其他片源后再试", 13f, p.textSecondary);
        hint.setGravity(Gravity.CENTER);
        box.addView(hint);
        a.gap(box, 18);

        TextView switchBtn = a.text("切换片源", 13.5f, p.accentOnFill);
        switchBtn.setTypeface(null, Typeface.BOLD);
        switchBtn.setGravity(Gravity.CENTER);
        switchBtn.setPadding(a.dp(22), a.dp(10), a.dp(22), a.dp(10));
        switchBtn.setBackground(MobileTheme.accentPillBg(a, 999));
        MobileMotion.bindPress(switchBtn, 0.94f);
        switchBtn.setOnClickListener(v -> shell.showQuickSourceAndModeSheet());
        box.addView(switchBtn, new LinearLayout.LayoutParams(-2, -2));

        stage.addView(box, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
    }

    private static void stylePlatformFilterChip(
            MainActivity a, TextView tv, boolean active, boolean verticalSidebar) {
        if (tv == null) return;
        MobileTheme.Palette p = MobileTheme.of(a);
        tv.setTextColor(active ? p.accent : p.textSecondary);
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        tv.setBackground(active ? MobileTheme.pillBg(a, true, 11) : null);
    }

    private static TextView addPlatformFilterItem(
            MainActivity a,
            LinearLayout parent,
            String text,
            boolean active,
            boolean verticalSidebar,
            Runnable onTap) {
        MobileTheme.Palette p = MobileTheme.of(a);
        TextView tv = a.text(text, 12.5f, active ? p.accent : p.textSecondary);
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        tv.setSingleLine(!verticalSidebar);
        if (verticalSidebar) tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(
                a.dp(9), a.dp(verticalSidebar ? 8 : 6), a.dp(9), a.dp(verticalSidebar ? 8 : 6));
        tv.setMinHeight(a.dp(40));
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setBackground(active ? MobileTheme.pillBg(a, true, 11) : null);
        MobileMotion.bindPress(tv, 0.94f);
        tv.setOnClickListener(v -> onTap.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(verticalSidebar ? -1 : -2, -2);
        if (verticalSidebar) lp.bottomMargin = a.dp(3);
        else lp.rightMargin = a.dp(8);
        parent.addView(tv, lp);
        return tv;
    }

    private static int countFilteredHits(List<Hit> ranked, String filter) {
        if (filter == null || filter.isEmpty()) return ranked.size();
        int count = 0;
        for (Hit hit : ranked) {
            if (filter.equals(hit.site.key)) count++;
        }
        return count;
    }

    private static void updateFilterChipsInPlace(
            MainActivity a,
            TextView allChip,
            LinearLayout filterContainer,
            Map<String, TextView> siteFilterChips,
            Map<String, Integer> siteCounts,
            Map<String, String> siteNames,
            int totalSnapshotSize,
            String curFilter,
            boolean useSidebar,
            SearchSession session,
            Runnable redraw) {
        if (allChip != null) {
            allChip.setText("全部 (" + totalSnapshotSize + ")");
            stylePlatformFilterChip(a, allChip, curFilter.isEmpty(), useSidebar);
        }
        if (filterContainer == null) return;
        for (Map.Entry<String, Integer> e : siteCounts.entrySet()) {
            final String sKey = e.getKey();
            String label =
                    useSidebar
                            ? (siteNames.get(sKey) + " (" + e.getValue() + ")")
                            : (siteNames.get(sKey) + " · " + e.getValue());
            TextView existingChip = siteFilterChips.get(sKey);
            if (existingChip != null) {
                existingChip.setText(label);
                stylePlatformFilterChip(a, existingChip, sKey.equals(curFilter), useSidebar);
            } else {
                TextView added =
                        addPlatformFilterItem(
                                a,
                                filterContainer,
                                label,
                                sKey.equals(curFilter),
                                useSidebar,
                                () -> {
                                    session.setSelectedSiteFilter(
                                            toggleSiteFilter(session.selectedSiteFilter(), sKey));
                                    redraw.run();
                                });
                siteFilterChips.put(sKey, added);
            }
        }
    }

    private static void updatePaginationFooterInPlace(
            MainActivity a,
            LinearLayout parent,
            LinearLayout[] pagerRowRef,
            int totalFilteredHits,
            SearchSession session,
            Runnable redraw) {
        int lastPage = Math.max(0, (totalFilteredHits - 1) / RESULTS_PER_PAGE);
        int page = Math.max(0, Math.min(session.resultPage, lastPage));
        if (pagerRowRef[0] != null) {
            parent.removeView(pagerRowRef[0]);
            pagerRowRef[0] = null;
        }
        if (lastPage == 0) return;
        LinearLayout controls = buildPaginationControls(a, page, lastPage, session, redraw);
        pagerRowRef[0] = controls;
        parent.addView(controls);
    }

    private static LinearLayout buildPaginationControls(
            MainActivity a, int page, int lastPage, SearchSession session, Runnable redraw) {
        LinearLayout controls = a.row();
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, a.dp(8), 0, a.dp(8));
        if (page > 0) {
            addPlatformFilterItem(
                    a,
                    controls,
                    "上一页",
                    false,
                    false,
                    () -> {
                        session.resultPage = page - 1;
                        redraw.run();
                    });
        }
        TextView pageTv =
                a.text((page + 1) + " / " + (lastPage + 1), 13, MobileTheme.of(a).textSecondary);
        pageTv.setPadding(a.dp(10), 0, a.dp(10), 0);
        controls.addView(pageTv);
        if (page < lastPage) {
            addPlatformFilterItem(
                    a,
                    controls,
                    "下一页",
                    false,
                    false,
                    () -> {
                        session.resultPage = page + 1;
                        redraw.run();
                    });
        }
        return controls;
    }

    private static int populateResultPage(
            MainActivity a,
            LinearLayout parent,
            List<Hit> ranked,
            String filter,
            int columns,
            SearchSession session,
            LinearLayout[] pagerRowRef,
            Runnable redraw) {
        List<Hit> matches = ranked;
        if (!filter.isEmpty()) {
            matches = new ArrayList<>();
            for (Hit hit : ranked) {
                if (filter.equals(hit.site.key)) matches.add(hit);
            }
        }
        int lastPage = Math.max(0, (matches.size() - 1) / RESULTS_PER_PAGE);
        int page = Math.max(0, Math.min(session.resultPage, lastPage));
        session.resultPage = page;
        int start = page * RESULTS_PER_PAGE;
        int end = Math.min(start + RESULTS_PER_PAGE, matches.size());
        populateHitRowsRange(a, parent, matches.subList(start, end), 0, "", columns);
        if (lastPage > 0) {
            LinearLayout controls = buildPaginationControls(a, page, lastPage, session, redraw);
            if (pagerRowRef != null) pagerRowRef[0] = controls;
            parent.addView(controls);
        }
        return Math.max(0, end - start);
    }

    private static int populateHitRowsRange(
            MainActivity a,
            LinearLayout parent,
            List<Hit> hits,
            int fromIndex,
            String selectedSiteFilter,
            int columns) {
        return populateHitRowsRange(
                a, parent, hits, fromIndex, selectedSiteFilter, columns, Integer.MAX_VALUE);
    }

    private static int populateHitRowsRange(
            MainActivity a,
            LinearLayout parent,
            List<Hit> hits,
            int fromIndex,
            String selectedSiteFilter,
            int columns,
            int maxToAppend) {
        MobileTheme.Palette p = MobileTheme.of(a);
        boolean cleanTitle =
                AiBetaGate.isUnlocked(a)
                        && a.mobilePrefs().getBoolean(Prefs.AI_CLEAN_SEARCH, false);
        boolean animateBatch = fromIndex > 0 && !MobileMotion.isReduced(a);
        int cols = Math.max(1, columns);
        int gapPx = a.dp(8);

        LinearLayout currentRow = null;
        if (fromIndex > 0 && parent.getChildCount() > 0) {
            View last = parent.getChildAt(parent.getChildCount() - 1);
            if (last instanceof LinearLayout) {
                LinearLayout candidate = (LinearLayout) last;
                // Remove placeholder spacer views before appending to trailing incomplete grid row
                for (int c = candidate.getChildCount() - 1; c >= 0; c--) {
                    View ch = candidate.getChildAt(c);
                    if (!(ch instanceof LinearLayout)) {
                        candidate.removeViewAt(c);
                    }
                }
                if (candidate.getChildCount() < cols) {
                    currentRow = candidate;
                }
            }
        }

        int appended = 0;
        int start = Math.max(0, fromIndex);
        for (int i = start; i < hits.size() && appended < maxToAppend; i++) {
            final Hit h = hits.get(i);
            if (selectedSiteFilter != null
                    && !selectedSiteFilter.isEmpty()
                    && !selectedSiteFilter.equals(h.site.key)) {
                continue;
            }
            if (currentRow == null || currentRow.getChildCount() >= cols) {
                currentRow = a.row();
                currentRow.setTag("search-result-grid-row");
                currentRow.setBaselineAligned(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = gapPx;
                parent.addView(currentRow, rlp);
            }
            LinearLayout card = buildCompactHitCard(a, p, h, cleanTitle);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (currentRow.getChildCount() + 1 < cols) {
                clp.rightMargin = gapPx;
            }
            currentRow.addView(card, clp);
            appended++;

            if (animateBatch) {
                card.setAlpha(0f);
                card.animate()
                        .alpha(1f)
                        .setDuration(MotionTokens.DURATION_FAST_MS)
                        .setInterpolator(MotionTokens.createDecelerateInterpolator())
                        .start();
            }
        }
        if (currentRow != null
                && currentRow.getChildCount() > 0
                && currentRow.getChildCount() < cols) {
            int existing = currentRow.getChildCount();
            for (int pad = existing; pad < cols; pad++) {
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, 1, 1f);
                if (pad + 1 < cols) plp.rightMargin = gapPx;
                currentRow.addView(new View(a), plp);
            }
        }
        return appended;
    }

    private static LinearLayout buildCompactHitCard(
            final MainActivity a, MobileTheme.Palette p, final Hit h, boolean cleanTitle) {
        LinearLayout card = a.vertical();
        card.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(8));
        card.setBackground(MobileTheme.cardBg(a, 14));
        if (!p.isDark) UiCompat.setElevation(card, a.dp(1.2f));
        MobileMotion.bindPress(card, 0.96f);

        FrameLayout posterWrap = new FrameLayout(a);
        posterWrap.setBackground(MobileTheme.subtleBg(a, 10));
        posterWrap.setClipToOutline(true);

        final ImageView pic =
                new ImageView(a) {
                    @Override
                    protected void onMeasure(int wSpec, int hSpec) {
                        int w = MeasureSpec.getSize(wSpec);
                        int hPx = Math.max(a.dp(110), Math.round(w * 1.40f));
                        super.onMeasure(
                                wSpec, MeasureSpec.makeMeasureSpec(hPx, MeasureSpec.EXACTLY));
                    }
                };
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (h.video.poster != null && !h.video.poster.isEmpty()) {
            a.poster(h.video.poster, pic);
        }
        posterWrap.addView(pic, new FrameLayout.LayoutParams(-1, -2));

        TextView siteTag = a.text(h.site.name, 9.5f, 0xFFFFFFFF);
        siteTag.setTypeface(null, Typeface.BOLD);
        siteTag.setSingleLine(true);
        siteTag.setEllipsize(TextUtils.TruncateAt.END);
        siteTag.setMaxWidth(a.dp(92));
        siteTag.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2));
        siteTag.setBackground(a.bg(0xB80F172A, 999));
        FrameLayout.LayoutParams stLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.LEFT);
        stLp.setMargins(a.dp(5), a.dp(5), a.dp(5), 0);
        posterWrap.addView(siteTag, stLp);

        if (h.video.remarks != null && !h.video.remarks.trim().isEmpty()) {
            TextView rem = a.text(h.video.remarks.trim(), 9.5f, 0xFFF3F5F9);
            rem.setSingleLine(true);
            rem.setEllipsize(TextUtils.TruncateAt.END);
            rem.setMaxWidth(a.dp(92));
            rem.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2));
            rem.setBackground(a.bg(0xB8000000, 999));
            FrameLayout.LayoutParams rmLp =
                    new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
            rmLp.setMargins(a.dp(5), 0, a.dp(5), a.dp(5));
            posterWrap.addView(rem, rmLp);
        }

        card.addView(posterWrap, new LinearLayout.LayoutParams(-1, -2));

        String displayTitle =
                cleanTitle ? EpisodeNameCleaner.cleanSearchTitle(h.video.title) : h.video.title;
        TextView t = a.text(displayTitle, 12.5f, p.textPrimary);
        t.setTypeface(null, Typeface.BOLD);
        if (MobileMotion.isReduced(a)) {
            t.setMaxLines(3);
            t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        } else {
            // Issue #251: Long filenames (season/edition suffixes) smoothly marquee-scroll
            // horizontally when wider than the card so full titles remain readable.
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            t.setMarqueeRepeatLimit(-1);
            t.setHorizontallyScrolling(true);
            t.setSelected(true);
        }
        t.setPadding(a.dp(2), a.dp(6), a.dp(2), 0);
        card.addView(t, new LinearLayout.LayoutParams(-1, -2));

        card.setOnClickListener(
                v ->
                        MobilePosterTransition.openDetailFromCard(
                                a, h.site, h.video, pic, 10f, false));
        return card;
    }

    static void showSearchGroupManagerSheet(final MainActivity a, final Runnable onChanged) {
        if (a == null || a.config == null) {
            if (a != null) a.toast("请先导入订阅片源配置");
            return;
        }
        syncPinnedSitesForActiveConfig(a);
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        final LinearLayout content = a.vertical();
        content.setPadding(0, a.dp(2), 0, a.dp(8));

        final LinearLayout listHost = a.vertical();
        content.addView(listHost, new LinearLayout.LayoutParams(-1, -2));

        final Runnable[] renderList = new Runnable[1];
        renderList[0] =
                () -> {
                    listHost.removeAllViews();
                    List<Cms.Site> availSites = collectAvailableSearchableSites(a, a.config);
                    Map<String, String> nameByKey = new LinkedHashMap<>();
                    for (Cms.Site s : availSites) nameByKey.put(s.key, s.name);
                    ScopeSearchGroupState st = currentInMemoryGroupState();
                    if (st.groups.isEmpty()) {
                        TextView emptyTv =
                                a.text(
                                        "暂未创建搜索分组。可将常用的直连源、4K网盘源或动漫源保存为独立分组，搜索时一键切换仅搜该组片源。",
                                        12.5f,
                                        p.textSecondary);
                        emptyTv.setLineSpacing(a.dp(3f), 1f);
                        emptyTv.setPadding(a.dp(4), a.dp(12), a.dp(4), a.dp(16));
                        listHost.addView(emptyTv, new LinearLayout.LayoutParams(-1, -2));
                    } else {
                        for (int i = 0; i < st.groups.size(); i++) {
                            final SearchSourceGroup grp = st.groups.get(i);
                            final boolean isActive = grp.id.equals(st.activeGroupId);
                            int availCount = 0;
                            List<String> previewNames = new ArrayList<>();
                            for (String sk : grp.siteKeys) {
                                String sn = nameByKey.get(sk);
                                if (sn != null) {
                                    availCount++;
                                    if (previewNames.size() < 3) previewNames.add(sn);
                                }
                            }
                            String subPreview =
                                    previewNames.isEmpty()
                                            ? ("共 " + grp.siteKeys.size() + " 个记录源（当前配置 0 个可用）")
                                            : (TextUtils.join("、", previewNames)
                                                    + (availCount > previewNames.size()
                                                            ? (" 等 " + availCount + " 个可用源")
                                                            : (" · 共 " + availCount + " 个可用源")));

                            LinearLayout rowCard = a.row();
                            rowCard.setGravity(Gravity.CENTER_VERTICAL);
                            rowCard.setPadding(a.dp(12), a.dp(10), a.dp(10), a.dp(10));
                            android.graphics.drawable.GradientDrawable bg =
                                    a.bg(
                                            isActive
                                                    ? MobileTheme.withAlpha(
                                                            p.accent, p.isDark ? 0x2A : 0x16)
                                                    : p.bgSubtle,
                                            14);
                            bg.setStroke(
                                    isActive ? a.dp(1.2f) : MobileTheme.hairlinePx(a),
                                    isActive ? p.accent : p.hairline);
                            rowCard.setBackground(bg);

                            LinearLayout textCol = a.vertical();
                            TextView titleTv =
                                    a.text(
                                            grp.name + (isActive ? "（当前启用）" : ""),
                                            13.5f,
                                            isActive ? p.accent : p.textPrimary);
                            titleTv.setTypeface(null, Typeface.BOLD);
                            titleTv.setSingleLine(true);
                            titleTv.setEllipsize(TextUtils.TruncateAt.END);
                            textCol.addView(titleTv);

                            TextView subTv = a.text(subPreview, 11.5f, p.textSecondary);
                            subTv.setSingleLine(true);
                            subTv.setEllipsize(TextUtils.TruncateAt.END);
                            subTv.setPadding(0, a.dp(2), 0, 0);
                            textCol.addView(subTv);
                            rowCard.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));

                            FrameLayout editBtn = new FrameLayout(a);
                            editBtn.setContentDescription("编辑分组");
                            editBtn.setBackground(MobileTheme.pillBg(a, false, 999));
                            editBtn.addView(
                                    MobileIcons.create(a, MobileIcons.IC_EDIT, 14f, p.textPrimary),
                                    new FrameLayout.LayoutParams(
                                            a.dp(14), a.dp(14), Gravity.CENTER));
                            MobileMotion.bindPress(editBtn, 0.92f);
                            editBtn.setOnClickListener(
                                    v ->
                                            showSearchGroupEditorSheet(
                                                    a,
                                                    grp,
                                                    null,
                                                    () -> {
                                                        renderList[0].run();
                                                        if (onChanged != null) onChanged.run();
                                                    }));
                            LinearLayout.LayoutParams eLp =
                                    new LinearLayout.LayoutParams(a.dp(34), a.dp(34));
                            eLp.leftMargin = a.dp(6);
                            rowCard.addView(editBtn, eLp);

                            FrameLayout delBtn = new FrameLayout(a);
                            delBtn.setContentDescription("删除分组");
                            delBtn.setBackground(MobileTheme.pillBg(a, false, 999));
                            delBtn.addView(
                                    MobileIcons.create(a, MobileIcons.IC_TRASH, 14f, p.danger),
                                    new FrameLayout.LayoutParams(
                                            a.dp(14), a.dp(14), Gravity.CENTER));
                            MobileMotion.bindPress(delBtn, 0.92f);
                            delBtn.setOnClickListener(
                                    v ->
                                            MobileBottomSheet.showConfirm(
                                                    a,
                                                    "删除搜索分组？",
                                                    "确定删除分组「" + grp.name + "」吗？不会删除片源本身。",
                                                    "删除分组",
                                                    true,
                                                    () -> {
                                                        applyGroupStateInMemory(
                                                                deleteSearchGroup(
                                                                        currentInMemoryGroupState(),
                                                                        grp.id));
                                                        persistSearchGroupsIfAllowed(a);
                                                        renderList[0].run();
                                                        if (onChanged != null) onChanged.run();
                                                    }));
                            LinearLayout.LayoutParams dLp =
                                    new LinearLayout.LayoutParams(a.dp(34), a.dp(34));
                            dLp.leftMargin = a.dp(6);
                            rowCard.addView(delBtn, dLp);

                            MobileMotion.bindPress(rowCard, 0.97f);
                            rowCard.setOnClickListener(
                                    v -> {
                                        ScopeSearchGroupState next =
                                                toggleActiveSearchGroup(
                                                        currentInMemoryGroupState(), grp.id);
                                        applyGroupStateInMemory(next);
                                        if (!next.activeGroupId.isEmpty()) {
                                            SELECTED_SITE_KEYS.clear();
                                            SELECTED_DEPOT_URLS.clear();
                                            persistPinnedSitesIfAllowed(a);
                                        }
                                        persistSearchGroupsIfAllowed(a);
                                        renderList[0].run();
                                        if (onChanged != null) onChanged.run();
                                        if (handleRef[0] != null) handleRef[0].dismiss();
                                    });
                            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                            if (i > 0) rLp.topMargin = a.dp(8);
                            listHost.addView(rowCard, rLp);
                        }
                    }
                };
        renderList[0].run();

        LinearLayout footer = a.row();
        footer.setPadding(0, a.dp(12), 0, 0);
        TextView allBtn = a.text("恢复搜索全源", 12.5f, p.textPrimary);
        allBtn.setTypeface(null, Typeface.BOLD);
        allBtn.setGravity(Gravity.CENTER);
        allBtn.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(allBtn, 0.95f);
        allBtn.setOnClickListener(
                v -> {
                    activeSearchGroupId = "";
                    SELECTED_SITE_KEYS.clear();
                    SELECTED_DEPOT_URLS.clear();
                    persistSearchGroupsIfAllowed(a);
                    persistPinnedSitesIfAllowed(a);
                    renderList[0].run();
                    if (onChanged != null) onChanged.run();
                    if (handleRef[0] != null) handleRef[0].dismiss();
                });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, a.dp(40), 1f);
        alp.rightMargin = a.dp(8);
        footer.addView(allBtn, alp);

        TextView createBtn = a.text("新建搜索分组", 12.5f, p.accentOnFill);
        createBtn.setTypeface(null, Typeface.BOLD);
        createBtn.setGravity(Gravity.CENTER);
        createBtn.setBackground(MobileTheme.accentPillBg(a, 999));
        MobileMotion.bindPress(createBtn, 0.95f);
        createBtn.setOnClickListener(
                v ->
                        showSearchGroupEditorSheet(
                                a,
                                null,
                                SELECTED_SITE_KEYS,
                                () -> {
                                    renderList[0].run();
                                    if (onChanged != null) onChanged.run();
                                }));
        footer.addView(createBtn, new LinearLayout.LayoutParams(0, a.dp(40), 1f));
        content.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a, "自定义搜索分组", "点击分组即可启用（仅检索组内片源），再次点击恢复全部片源", null, null, content, true);
    }

    private static void showSearchGroupEditorSheet(
            final MainActivity a,
            final SearchSourceGroup existing,
            final Collection<String> seedSiteKeys,
            final Runnable onSavedOrDeleted) {
        if (a == null || a.config == null) return;
        syncPinnedSitesForActiveConfig(a);
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        final List<Cms.Site> scopeSites = collectAvailableSearchableSites(a, a.config);
        final Set<String> draftKeys = new LinkedHashSet<>();
        if (existing != null) {
            draftKeys.addAll(existing.siteKeys);
        } else if (seedSiteKeys != null) {
            draftKeys.addAll(seedSiteKeys);
        }

        LinearLayout content = a.vertical();
        content.setPadding(0, a.dp(2), 0, a.dp(8));

        final EditText nameInput = new EditText(a);
        nameInput.setTag("search-group-name-input");
        nameInput.setSingleLine(true);
        nameInput.setHint("分组名称，如：4K网盘 / 秒播直连 / 动漫");
        nameInput.setHintTextColor(p.textTertiary);
        nameInput.setTextColor(p.textPrimary);
        nameInput.setTextSize(14f);
        nameInput.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(24)});
        nameInput.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        nameInput.setBackground(MobileTheme.subtleBg(a, 12));
        if (existing != null) {
            nameInput.setText(existing.name);
            nameInput.setSelection(existing.name.length());
        }
        content.addView(nameInput, new LinearLayout.LayoutParams(-1, -2));

        if (existing == null) {
            HorizontalScrollView presetScroll = new HorizontalScrollView(a);
            presetScroll.setHorizontalScrollBarEnabled(false);
            presetScroll.setPadding(0, a.dp(6), 0, a.dp(2));
            LinearLayout presetRow = a.row();
            String[] presets = {"4K网盘", "秒播直连", "动漫番剧", "蓝光原盘", "常用主力"};
            for (int i = 0; i < presets.length; i++) {
                final String preset = presets[i];
                TextView pChip = a.text(preset, 11.5f, p.textSecondary);
                pChip.setSingleLine(true);
                pChip.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
                pChip.setBackground(MobileTheme.pillBg(a, false, 999));
                MobileMotion.bindPress(pChip, 0.94f);
                pChip.setOnClickListener(
                        v -> {
                            nameInput.setText(preset);
                            nameInput.setSelection(preset.length());
                        });
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
                if (i > 0) plp.leftMargin = a.dp(6);
                presetRow.addView(pChip, plp);
            }
            presetScroll.addView(presetRow);
            content.addView(presetScroll, new LinearLayout.LayoutParams(-1, -2));
        }
        a.gap(content, 8);

        final int[] pageIndex = {0};
        final int pageSize = 12;
        final String[] filterText = {""};
        final boolean[] onlySelected = {false};

        LinearLayout filterRow = a.row();
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText siteFilterInput = new EditText(a);
        LinearLayout siteFilterBar =
                MobileSectionGroup.searchBar(
                        a,
                        siteFilterInput,
                        "筛选片源名称或分组…",
                        () -> {
                            filterText[0] = "";
                            pageIndex[0] = 0;
                        });
        filterRow.addView(siteFilterBar, new LinearLayout.LayoutParams(0, a.dp(38), 1f));

        final TextView onlySelChip = a.text("仅看已选", 11.5f, p.textSecondary);
        onlySelChip.setSingleLine(true);
        onlySelChip.setGravity(Gravity.CENTER);
        onlySelChip.setPadding(a.dp(10), 0, a.dp(10), 0);
        onlySelChip.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(onlySelChip, 0.94f);
        LinearLayout.LayoutParams osLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        osLp.leftMargin = a.dp(8);
        filterRow.addView(onlySelChip, osLp);
        content.addView(filterRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(content, 6);

        LinearLayout batchRow = a.row();
        batchRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView countTv = a.text("", 11.5f, p.textSecondary);
        batchRow.addView(countTv, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView selAllVisBtn = a.text("全选当前", 11.5f, p.accent);
        selAllVisBtn.setTypeface(null, Typeface.BOLD);
        selAllVisBtn.setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4));
        selAllVisBtn.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(selAllVisBtn, 0.94f);
        batchRow.addView(selAllVisBtn);

        final TextView clearDraftBtn = a.text("清空已选", 11.5f, p.textSecondary);
        clearDraftBtn.setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4));
        clearDraftBtn.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(clearDraftBtn, 0.94f);
        LinearLayout.LayoutParams cdlp = new LinearLayout.LayoutParams(-2, -2);
        cdlp.leftMargin = a.dp(6);
        batchRow.addView(clearDraftBtn, cdlp);
        content.addView(batchRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(content, 6);

        final LinearLayout bodyHost = a.vertical();
        content.addView(bodyHost, new LinearLayout.LayoutParams(-1, -2));

        final Runnable[] renderDraft = new Runnable[1];
        renderDraft[0] =
                () -> {
                    bodyHost.removeAllViews();
                    int selCnt = draftKeys.size();
                    countTv.setText("已选 " + selCnt + " 个片源（共 " + scopeSites.size() + " 个可搜源）");
                    onlySelChip.setText(selCnt > 0 ? ("仅看已选 (" + selCnt + ")") : "仅看已选");
                    onlySelChip.setTextColor(onlySelected[0] ? p.accent : p.textSecondary);
                    onlySelChip.setTypeface(
                            null, onlySelected[0] ? Typeface.BOLD : Typeface.NORMAL);
                    onlySelChip.setBackground(MobileTheme.pillBg(a, onlySelected[0], 999));

                    List<Cms.Site> vis =
                            filterScopeSitesByQuery(
                                    scopeSites, filterText[0], draftKeys, onlySelected[0]);
                    int count = vis.size();
                    int pages = Math.max(1, (count + pageSize - 1) / pageSize);
                    if (pageIndex[0] >= pages) pageIndex[0] = Math.max(0, pages - 1);
                    int start = pageIndex[0] * pageSize;
                    int end = Math.min(count, start + pageSize);
                    if (pages > 1) {
                        LinearLayout pager = a.row();
                        pager.setGravity(Gravity.CENTER_VERTICAL);
                        pager.setPadding(0, 0, 0, a.dp(6));
                        TextView prevB =
                                a.text("上一页", 11.5f, pageIndex[0] > 0 ? p.accent : p.textTertiary);
                        prevB.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
                        prevB.setBackground(MobileTheme.pillBg(a, false, 999));
                        if (pageIndex[0] > 0) {
                            prevB.setOnClickListener(
                                    v -> {
                                        pageIndex[0]--;
                                        renderDraft[0].run();
                                    });
                        }
                        pager.addView(prevB);
                        TextView pgInfo =
                                a.text((pageIndex[0] + 1) + " / " + pages, 11.5f, p.textSecondary);
                        pgInfo.setGravity(Gravity.CENTER);
                        pager.addView(pgInfo, new LinearLayout.LayoutParams(0, -2, 1f));
                        TextView nextB =
                                a.text(
                                        "下一页",
                                        11.5f,
                                        pageIndex[0] + 1 < pages ? p.accent : p.textTertiary);
                        nextB.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
                        nextB.setBackground(MobileTheme.pillBg(a, false, 999));
                        if (pageIndex[0] + 1 < pages) {
                            nextB.setOnClickListener(
                                    v -> {
                                        pageIndex[0]++;
                                        renderDraft[0].run();
                                    });
                        }
                        pager.addView(nextB);
                        bodyHost.addView(pager, new LinearLayout.LayoutParams(-1, -2));
                    }
                    if (vis.isEmpty()) {
                        TextView empty = a.text("没有匹配的片源", 12.5f, p.textSecondary);
                        empty.setGravity(Gravity.CENTER);
                        empty.setPadding(0, a.dp(18), 0, a.dp(18));
                        bodyHost.addView(empty, new LinearLayout.LayoutParams(-1, -2));
                        return;
                    }
                    int gap = a.dp(8);
                    LinearLayout row = null;
                    int colIdx = 0;
                    for (int i = start; i < end; i++) {
                        final Cms.Site s = vis.get(i);
                        if (colIdx == 0) {
                            row = a.row();
                            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                            if (i > start) rlp.topMargin = gap;
                            bodyHost.addView(row, rlp);
                        }
                        boolean checked = draftKeys.contains(s.key);
                        LinearLayout card =
                                buildScopeCheckCard(
                                        a,
                                        p,
                                        s.name,
                                        SourcePicker.siteGroup(s),
                                        checked,
                                        () -> {
                                            if (draftKeys.contains(s.key)) draftKeys.remove(s.key);
                                            else draftKeys.add(s.key);
                                            renderDraft[0].run();
                                        });
                        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
                        if (colIdx == 0) clp.rightMargin = gap;
                        row.addView(card, clp);
                        colIdx = (colIdx + 1) % 2;
                    }
                    if (colIdx == 1 && row != null) {
                        row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
                    }
                };

        siteFilterInput.addTextChangedListener(
                new android.text.TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int st, int c, int af) {}

                    public void onTextChanged(CharSequence s, int st, int b, int c) {}

                    public void afterTextChanged(android.text.Editable s) {
                        filterText[0] = s == null ? "" : s.toString().trim();
                        pageIndex[0] = 0;
                        renderDraft[0].run();
                    }
                });
        onlySelChip.setOnClickListener(
                v -> {
                    onlySelected[0] = !onlySelected[0];
                    pageIndex[0] = 0;
                    renderDraft[0].run();
                });
        selAllVisBtn.setOnClickListener(
                v -> {
                    List<Cms.Site> vis =
                            filterScopeSitesByQuery(scopeSites, filterText[0], draftKeys, false);
                    for (Cms.Site s : vis) draftKeys.add(s.key);
                    renderDraft[0].run();
                });
        clearDraftBtn.setOnClickListener(
                v -> {
                    draftKeys.clear();
                    onlySelected[0] = false;
                    renderDraft[0].run();
                });
        renderDraft[0].run();

        LinearLayout footer = a.row();
        footer.setPadding(0, a.dp(10), 0, 0);
        if (existing != null) {
            TextView delBtn = a.text("删除分组", 12.5f, p.danger);
            delBtn.setTypeface(null, Typeface.BOLD);
            delBtn.setGravity(Gravity.CENTER);
            delBtn.setBackground(
                    a.bg(MobileTheme.withAlpha(p.danger, p.isDark ? 0x26 : 0x14), 999));
            MobileMotion.bindPress(delBtn, 0.95f);
            delBtn.setOnClickListener(
                    v ->
                            MobileBottomSheet.showConfirm(
                                    a,
                                    "删除搜索分组？",
                                    "确定删除分组「" + existing.name + "」吗？不会删除片源本身。",
                                    "删除分组",
                                    true,
                                    () -> {
                                        applyGroupStateInMemory(
                                                deleteSearchGroup(
                                                        currentInMemoryGroupState(), existing.id));
                                        persistSearchGroupsIfAllowed(a);
                                        if (handleRef[0] != null) handleRef[0].dismiss();
                                        if (onSavedOrDeleted != null) onSavedOrDeleted.run();
                                    }));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, a.dp(40), 1f);
            dlp.rightMargin = a.dp(8);
            footer.addView(delBtn, dlp);
        } else {
            TextView cancelBtn = a.text("取消", 12.5f, p.textPrimary);
            cancelBtn.setTypeface(null, Typeface.BOLD);
            cancelBtn.setGravity(Gravity.CENTER);
            cancelBtn.setBackground(MobileTheme.pillBg(a, false, 999));
            MobileMotion.bindPress(cancelBtn, 0.95f);
            cancelBtn.setOnClickListener(
                    v -> {
                        if (handleRef[0] != null) handleRef[0].dismiss();
                    });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, a.dp(40), 1f);
            clp.rightMargin = a.dp(8);
            footer.addView(cancelBtn, clp);
        }

        TextView saveBtn = a.text(existing != null ? "保存分组" : "保存并启用", 12.5f, p.accentOnFill);
        saveBtn.setTypeface(null, Typeface.BOLD);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setBackground(MobileTheme.accentPillBg(a, 999));
        MobileMotion.bindPress(saveBtn, 0.95f);
        saveBtn.setOnClickListener(
                v -> {
                    String gName = normalizeSearchGroupName(nameInput.getText().toString());
                    if (gName.isEmpty()) {
                        MobileMotion.shakeInvalid(nameInput);
                        a.toast("请填写分组名称");
                        return;
                    }
                    if (draftKeys.isEmpty()) {
                        a.toast("请至少勾选 1 个要加入该分组的片源");
                        return;
                    }
                    boolean activateNow =
                            existing == null || existing.id.equals(activeSearchGroupId);
                    ScopeSearchGroupState next =
                            upsertSearchGroup(
                                    currentInMemoryGroupState(),
                                    existing != null ? existing.id : null,
                                    gName,
                                    draftKeys,
                                    activateNow);
                    applyGroupStateInMemory(next);
                    if (activateNow) {
                        SELECTED_SITE_KEYS.clear();
                        SELECTED_DEPOT_URLS.clear();
                        persistPinnedSitesIfAllowed(a);
                    }
                    persistSearchGroupsIfAllowed(a);
                    if (handleRef[0] != null) handleRef[0].dismiss();
                    if (onSavedOrDeleted != null) onSavedOrDeleted.run();
                });
        footer.addView(saveBtn, new LinearLayout.LayoutParams(0, a.dp(40), 1f));
        content.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        existing != null ? ("编辑分组 · " + existing.name) : "新建搜索分组",
                        "填写分组名并勾选多个片源，搜索时可一键切换仅从这些源检索",
                        null,
                        null,
                        content,
                        true);
    }

    private static void showMultiSourceSelectorSheet(
            final MainActivity a, final Runnable onUpdated, final Runnable onConfirmed) {
        if (a == null || a.config == null) return;
        syncPinnedSitesForActiveConfig(a);
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobileBottomSheet.SheetHandle[] handleRef = new MobileBottomSheet.SheetHandle[1];
        final boolean[] selectionDirty = {false};
        final boolean[] confirmedExplicitly = {false};
        final Runnable markChanged =
                () -> {
                    selectionDirty[0] = true;
                    if (!activeSearchGroupId.isEmpty()
                            && (!SELECTED_SITE_KEYS.isEmpty() || !SELECTED_DEPOT_URLS.isEmpty())) {
                        activeSearchGroupId = "";
                        persistSearchGroupsIfAllowed(a);
                    }
                    persistPinnedSitesIfAllowed(a);
                    if (onUpdated != null) onUpdated.run();
                };
        LinearLayout content = a.vertical();
        content.setPadding(0, a.dp(2), 0, a.dp(6));

        final JSONArray depots = a.config.depots;
        final boolean hasDepots = depots != null && depots.length() > 1;
        // Default directly to individual sites multi-select tab so users can pin fixed sources in 1
        // tap.
        final int[] activeTab = {
            (hasDepots && SELECTED_SITE_KEYS.isEmpty() && !SELECTED_DEPOT_URLS.isEmpty()) ? 0 : 1
        };
        final LinearLayout bodyHost = a.vertical();

        final List<Cms.Site> scopeSites = collectAvailableSearchableSites(a, a.config);
        final int[] pageIndex = {0};
        final int pageSize = 12;
        final String[] filterText = {""};
        final boolean[] onlySelected = {false};

        // Filter row for sites tab (instant search across 100+ sites + "仅看已选" toggle)
        final LinearLayout filterRow = a.row();
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams frLp = new LinearLayout.LayoutParams(-1, -2);
        frLp.bottomMargin = a.dp(8);

        final EditText siteFilterInput = new EditText(a);
        siteFilterInput.setTag("search-scope-filter-input");
        LinearLayout siteFilterBar =
                MobileSectionGroup.searchBar(
                        a,
                        siteFilterInput,
                        "筛选片源名称或分组…",
                        () -> {
                            filterText[0] = "";
                            pageIndex[0] = 0;
                        });
        filterRow.addView(siteFilterBar, new LinearLayout.LayoutParams(0, a.dp(38), 1f));

        final TextView onlySelChip = a.text("仅看已选", 11.5f, p.textSecondary);
        onlySelChip.setTag("search-scope-only-selected-btn");
        onlySelChip.setSingleLine(true);
        onlySelChip.setGravity(Gravity.CENTER);
        onlySelChip.setPadding(a.dp(10), 0, a.dp(10), 0);
        onlySelChip.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(onlySelChip, 0.94f);
        LinearLayout.LayoutParams osLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        osLp.leftMargin = a.dp(8);
        filterRow.addView(onlySelChip, osLp);

        final TextView selectionStatusTv = a.text("", 11.5f, p.textSecondary);
        selectionStatusTv.setPadding(a.dp(2), 0, a.dp(2), a.dp(8));

        final Runnable[] renderCards = new Runnable[1];
        renderCards[0] =
                () -> {
                    bodyHost.removeAllViews();
                    boolean showDepots = activeTab[0] == 0 && hasDepots;
                    filterRow.setVisibility(showDepots ? View.GONE : View.VISIBLE);
                    Set<String> effSelected =
                            resolveEffectiveSelectedSiteKeys(SELECTED_SITE_KEYS, scopeSites);
                    int selSites = effSelected.size();
                    int selDepots = SELECTED_DEPOT_URLS.size();
                    if (selSites > 0 && selDepots > 0) {
                        selectionStatusTv.setText(
                                "已固定 " + selDepots + " 个子仓 + " + selSites + " 个片源（搜索时仅检索已选范围）");
                    } else if (selSites > 0) {
                        selectionStatusTv.setText("已固定 " + selSites + " 个片源（后续搜索将仅检索这些源，重启自动记住）");
                    } else if (selDepots > 0) {
                        selectionStatusTv.setText("已勾选 " + selDepots + " 个多仓子库");
                    } else {
                        selectionStatusTv.setText(
                                "当前未限定固定源（将检索全部 " + scopeSites.size() + " 个可用片源）");
                    }
                    onlySelChip.setText(selSites > 0 ? ("仅看已选 (" + selSites + ")") : "仅看已选");
                    onlySelChip.setTextColor(onlySelected[0] ? p.accent : p.textSecondary);
                    onlySelChip.setTypeface(
                            null, onlySelected[0] ? Typeface.BOLD : Typeface.NORMAL);
                    onlySelChip.setBackground(MobileTheme.pillBg(a, onlySelected[0], 999));

                    int cols = 2;
                    int gap = a.dp(8);
                    LinearLayout row = null;
                    int colIdx = 0;
                    final List<Cms.Site> visibleSites =
                            showDepots
                                    ? Collections.<Cms.Site>emptyList()
                                    : filterScopeSitesByQuery(
                                            scopeSites,
                                            filterText[0],
                                            effSelected,
                                            onlySelected[0]);
                    int count = showDepots ? depots.length() : visibleSites.size();
                    int pages = Math.max(1, (count + pageSize - 1) / pageSize);
                    if (pageIndex[0] >= pages) pageIndex[0] = Math.max(0, pages - 1);
                    int start = pageIndex[0] * pageSize;
                    int end = Math.min(count, start + pageSize);
                    if (pages > 1) {
                        LinearLayout pager = a.row();
                        for (int delta : new int[] {-1, 0, 1}) {
                            TextView button =
                                    a.text(
                                            delta < 0
                                                    ? "上一页"
                                                    : delta > 0
                                                            ? "下一页"
                                                            : (pageIndex[0] + 1) + " / " + pages,
                                            13,
                                            p.textPrimary);
                            button.setGravity(Gravity.CENTER);
                            pager.addView(button, new LinearLayout.LayoutParams(0, a.dp(40), 1f));
                            if (delta == 0) continue;
                            int target = pageIndex[0] + delta;
                            button.setEnabled(target >= 0 && target < pages);
                            button.setAlpha(button.isEnabled() ? 1f : 0.35f);
                            button.setOnClickListener(
                                    v -> {
                                        pageIndex[0] = target;
                                        renderCards[0].run();
                                    });
                        }
                        bodyHost.addView(pager);
                    }
                    if (!showDepots && visibleSites.isEmpty()) {
                        TextView emptyTv =
                                a.text(
                                        onlySelected[0] ? "尚未勾选任何固定片源" : "没有匹配该筛选词的可搜索片源",
                                        12.5f,
                                        p.textTertiary);
                        emptyTv.setGravity(Gravity.CENTER);
                        emptyTv.setPadding(a.dp(12), a.dp(20), a.dp(12), a.dp(20));
                        bodyHost.addView(emptyTv, new LinearLayout.LayoutParams(-1, -2));
                        return;
                    }
                    if (showDepots) {
                        for (int i = start; i < end; i++) {
                            JSONObject dep = depots.optJSONObject(i);
                            if (dep == null) continue;
                            final String dUrl = dep.optString("url", "").trim();
                            if (dUrl.isEmpty()) continue;
                            final String dName = dep.optString("name", "子仓库 " + (i + 1)).trim();
                            final boolean checked = SELECTED_DEPOT_URLS.contains(dUrl);
                            if (row == null || colIdx >= cols) {
                                row = a.row();
                                LinearLayout.LayoutParams rlp =
                                        new LinearLayout.LayoutParams(-1, -2);
                                rlp.bottomMargin = gap;
                                bodyHost.addView(row, rlp);
                                colIdx = 0;
                            }
                            LinearLayout card =
                                    buildScopeCheckCard(
                                            a,
                                            p,
                                            dName,
                                            checked ? "已加入同步搜索" : "点击勾选",
                                            checked,
                                            () -> {
                                                if (checked) SELECTED_DEPOT_URLS.remove(dUrl);
                                                else SELECTED_DEPOT_URLS.add(dUrl);
                                                renderCards[0].run();
                                                markChanged.run();
                                            });
                            LinearLayout.LayoutParams clp =
                                    new LinearLayout.LayoutParams(0, -2, 1f);
                            if (colIdx + 1 < cols) clp.rightMargin = gap;
                            row.addView(card, clp);
                            colIdx++;
                        }
                    } else {
                        for (int i = start; i < end; i++) {
                            final Cms.Site s = visibleSites.get(i);
                            final boolean checked = SELECTED_SITE_KEYS.contains(s.key);
                            if (row == null || colIdx >= cols) {
                                row = a.row();
                                LinearLayout.LayoutParams rlp =
                                        new LinearLayout.LayoutParams(-1, -2);
                                rlp.bottomMargin = gap;
                                bodyHost.addView(row, rlp);
                                colIdx = 0;
                            }
                            LinearLayout card =
                                    buildScopeCheckCard(
                                            a,
                                            p,
                                            s.name,
                                            SourcePicker.siteGroup(s),
                                            checked,
                                            () -> {
                                                if (checked) SELECTED_SITE_KEYS.remove(s.key);
                                                else SELECTED_SITE_KEYS.add(s.key);
                                                renderCards[0].run();
                                                markChanged.run();
                                            });
                            LinearLayout.LayoutParams clp =
                                    new LinearLayout.LayoutParams(0, -2, 1f);
                            if (colIdx + 1 < cols) clp.rightMargin = gap;
                            row.addView(card, clp);
                            colIdx++;
                        }
                    }
                    if (row != null && colIdx > 0 && colIdx < cols) {
                        for (int pad = colIdx; pad < cols; pad++) {
                            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, 1, 1f);
                            if (pad + 1 < cols) plp.rightMargin = gap;
                            row.addView(new View(a), plp);
                        }
                    }
                };

        siteFilterInput.addTextChangedListener(
                new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(android.text.Editable s) {
                        filterText[0] = s == null ? "" : s.toString().trim();
                        pageIndex[0] = 0;
                        renderCards[0].run();
                    }
                });
        onlySelChip.setOnClickListener(
                v -> {
                    onlySelected[0] = !onlySelected[0];
                    pageIndex[0] = 0;
                    renderCards[0].run();
                });

        if (hasDepots) {
            LinearLayout seg =
                    MobileSectionGroup.segmentedControl(
                            a,
                            new String[] {
                                "多仓子库 (" + depots.length() + ")", "指定片源 (" + scopeSites.size() + ")"
                            },
                            activeTab[0],
                            idx -> {
                                activeTab[0] = idx;
                                pageIndex[0] = 0;
                                renderCards[0].run();
                            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.bottomMargin = a.dp(10);
            content.addView(seg, slp);
        }
        content.addView(filterRow, frLp);
        content.addView(selectionStatusTv, new LinearLayout.LayoutParams(-1, -2));
        renderCards[0].run();
        content.addView(bodyHost, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout footer = a.row();
        footer.setPadding(0, a.dp(6), 0, 0);
        TextView clearBtn = a.text("恢复全源", 12.5f, p.textPrimary);
        clearBtn.setTypeface(null, Typeface.BOLD);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(clearBtn, 0.95f);
        clearBtn.setOnClickListener(
                v -> {
                    SELECTED_DEPOT_URLS.clear();
                    SELECTED_SITE_KEYS.clear();
                    activeSearchGroupId = "";
                    persistSearchGroupsIfAllowed(a);
                    onlySelected[0] = false;
                    renderCards[0].run();
                    markChanged.run();
                });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, a.dp(38), 1f);
        clp.rightMargin = a.dp(8);
        footer.addView(clearBtn, clp);

        TextView selectAllBtn = a.text("全选当前", 12.5f, p.textPrimary);
        selectAllBtn.setTypeface(null, Typeface.BOLD);
        selectAllBtn.setGravity(Gravity.CENTER);
        selectAllBtn.setBackground(MobileTheme.pillBg(a, false, 999));
        MobileMotion.bindPress(selectAllBtn, 0.95f);
        selectAllBtn.setOnClickListener(
                v -> {
                    if (activeTab[0] == 0 && hasDepots) {
                        for (int i = 0; i < depots.length(); i++) {
                            JSONObject dep = depots.optJSONObject(i);
                            String u = dep == null ? "" : dep.optString("url", "").trim();
                            if (!u.isEmpty()) SELECTED_DEPOT_URLS.add(u);
                        }
                    } else {
                        List<Cms.Site> target =
                                filterScopeSitesByQuery(
                                        scopeSites, filterText[0], SELECTED_SITE_KEYS, false);
                        for (Cms.Site s : target) SELECTED_SITE_KEYS.add(s.key);
                    }
                    renderCards[0].run();
                    markChanged.run();
                });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, a.dp(38), 1f);
        slp.rightMargin = a.dp(8);
        footer.addView(selectAllBtn, slp);

        TextView doneBtn = a.text("完成并搜索", 12.5f, p.accentOnFill);
        doneBtn.setTypeface(null, Typeface.BOLD);
        doneBtn.setGravity(Gravity.CENTER);
        doneBtn.setBackground(MobileTheme.accentPillBg(a, 999));
        MobileMotion.bindPress(doneBtn, 0.95f);
        doneBtn.setOnClickListener(
                v -> {
                    confirmedExplicitly[0] = true;
                    if (handleRef[0] != null) handleRef[0].dismiss();
                });
        footer.addView(doneBtn, new LinearLayout.LayoutParams(0, a.dp(38), 1f));
        content.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "指定搜索片源（可多选）",
                        "勾选固定要搜索的片源或子仓，未勾选时默认检索全部可用片源",
                        null,
                        null,
                        content,
                        true);
        if (handleRef[0] != null && handleRef[0].dialog != null) {
            handleRef[0].dialog.setOnDismissListener(
                    d -> {
                        if ((confirmedExplicitly[0] || selectionDirty[0]) && onConfirmed != null) {
                            onConfirmed.run();
                        }
                    });
        }
    }

    private static LinearLayout buildScopeCheckCard(
            MainActivity a,
            MobileTheme.Palette p,
            String title,
            String subtitle,
            boolean checked,
            Runnable onTap) {
        LinearLayout card = a.row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(a.dp(10), a.dp(9), a.dp(10), a.dp(9));
        android.graphics.drawable.GradientDrawable bg =
                a.bg(
                        checked
                                ? MobileTheme.withAlpha(p.accent, p.isDark ? 0x2E : 0x1A)
                                : p.bgSubtle,
                        12);
        bg.setStroke(
                checked ? a.dp(1.2f) : MobileTheme.hairlinePx(a), checked ? p.accent : p.hairline);
        card.setBackground(bg);

        LinearLayout textCol = a.vertical();
        TextView t = a.text(title, 12.5f, checked ? p.accent : p.textPrimary);
        t.setTypeface(null, Typeface.BOLD);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(t);

        TextView sub = a.text(subtitle, 10.5f, p.textSecondary);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(sub);
        card.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));

        MobileIcons.IconView chk =
                MobileIcons.create(
                        a,
                        MobileIcons.IC_CHECK,
                        14f,
                        checked ? p.accent : MobileTheme.withAlpha(p.textTertiary, 0x55));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(a.dp(14), a.dp(14));
        clp.leftMargin = a.dp(6);
        card.addView(chk, clp);

        MobileMotion.bindPress(card, 0.96f);
        card.setOnClickListener(v -> onTap.run());
        return card;
    }

    private static void resolveSearchTargetsAsync(
            final MainActivity a, final Cms.Config activeConfig, final SiteListCallback cb) {
        final List<Cms.Site> allAvailable = collectAvailableSearchableSites(a, activeConfig);
        final ScopeSearchGroupState activeGrpState = currentInMemoryGroupState();
        final SearchSourceGroup activeGroup = activeGrpState.activeGroup();
        final Set<String> effectivePinned =
                resolveEffectiveSelectedSiteKeys(SELECTED_SITE_KEYS, allAvailable);
        final List<Cms.Site> baseSites =
                resolveTargetSitesForSearch(allAvailable, activeGrpState, effectivePinned);
        if (activeGroup != null) {
            cb.onReady(baseSites);
            return;
        }
        final List<String> depotUrls = new ArrayList<>();
        final List<String> depotNames = new ArrayList<>();
        final List<Integer> depotOrigIndices = new ArrayList<>();
        if (activeConfig != null && activeConfig.depots != null && !SELECTED_DEPOT_URLS.isEmpty()) {
            for (int i = 0; i < activeConfig.depots.length(); i++) {
                JSONObject dep = activeConfig.depots.optJSONObject(i);
                if (dep == null) continue;
                String u = dep.optString("url", "").trim();
                String n = dep.optString("name", "仓库" + (i + 1)).trim();
                if (!u.isEmpty() && SELECTED_DEPOT_URLS.contains(u)) {
                    depotUrls.add(u);
                    depotNames.add(n);
                    depotOrigIndices.add(i);
                }
            }
        }
        if (depotUrls.isEmpty()) {
            cb.onReady(baseSites);
            return;
        }
        final List<Cms.Site> combined = new ArrayList<>();
        if (!effectivePinned.isEmpty()) {
            combined.addAll(baseSites);
        }
        final int total = depotUrls.size();
        final List<List<Cms.Site>> perDepot = new ArrayList<>(total);
        for (int i = 0; i < total; i++) perDepot.add(null);
        final AtomicInteger remaining = new AtomicInteger(total);
        final AtomicBoolean delivered = new AtomicBoolean(false);
        final Runnable deliverReady =
                () -> {
                    if (!delivered.compareAndSet(false, true)) return;
                    synchronized (perDepot) {
                        for (List<Cms.Site> list : perDepot) {
                            if (list != null) combined.addAll(list);
                        }
                    }
                    if (combined.isEmpty()) {
                        combined.addAll(baseSites);
                    }
                    cb.onReady(combined);
                };
        // Bound multi-depot config resolution so 1 dead sub-depot never stalls global search.
        a.ui.postDelayed(deliverReady, 7000L);
        for (int i = 0; i < total; i++) {
            final int slotIdx = i;
            final int origDepotIdx = depotOrigIndices.get(i);
            final String dUrl = depotUrls.get(i);
            final String dName = depotNames.get(i);
            a.worker.execute(
                    () -> {
                        List<Cms.Site> resolved = Collections.emptyList();
                        RequestScope scope = new RequestScope();
                        scope.configureSearchBudget(6000L);
                        try {
                            resolved =
                                    scope.call(
                                            () -> {
                                                Cms.Config depotCfg = loadDepotConfigSync(a, dUrl);
                                                if (depotCfg == null)
                                                    return Collections.emptyList();
                                                List<Cms.Site> cloned = new ArrayList<>();
                                                for (Cms.Site s : depotCfg.sites) {
                                                    if (s == null
                                                            || !s.searchable
                                                            || !SourceController.available(
                                                                    a, depotCfg, s)) {
                                                        continue;
                                                    }
                                                    Cms.Site clonedSite =
                                                            cloneDepotSite(
                                                                    s,
                                                                    origDepotIdx,
                                                                    dName,
                                                                    depotCfg);
                                                    if (SourceController.available(
                                                            a, activeConfig, clonedSite)) {
                                                        cloned.add(clonedSite);
                                                    }
                                                }
                                                return cloned;
                                            });
                        } catch (Exception ignored) {
                        }
                        synchronized (perDepot) {
                            perDepot.set(slotIdx, resolved);
                        }
                        if (remaining.decrementAndGet() == 0) {
                            a.ui.removeCallbacks(deliverReady);
                            a.ui.post(deliverReady);
                        }
                    });
        }
    }

    static Cms.Config loadDepotConfigSync(MainActivity a, String depotUrl) throws Exception {
        if (a == null || depotUrl == null || depotUrl.trim().isEmpty()) return null;
        String cleanUrl = depotUrl.trim();
        Cms.Config cached = DEPOT_CONFIG_CACHE.get(cleanUrl);
        if (cached != null) return cached;
        Cms.Config parsed = Cms.parseConfig(SourceController.fetchImport(a, cleanUrl), cleanUrl);
        SourcePicker.applyEdits(a, parsed, cleanUrl);
        DEPOT_CONFIG_CACHE.put(cleanUrl, parsed);
        return parsed;
    }

    static Cms.Site cloneDepotSite(
            Cms.Site src, int depotIdx, String depotName, Cms.Config ownerConfig) {
        Cms.Site c = new Cms.Site();
        c.key = "d" + depotIdx + ":" + src.key;
        c.name =
                (depotName != null && !depotName.isEmpty() ? ("[" + depotName + "] ") : "")
                        + src.name;
        c.api = src.api;
        c.playUrl = src.playUrl;
        c.danmakuUrl = src.danmakuUrl;
        c.jar = src.jar;
        c.originalKey = src.siteId();
        c.originalApi =
                (src.originalApi != null && !src.originalApi.isEmpty()) ? src.originalApi : src.api;
        c.group = src.group;
        c.sourceOrigin = src.sourceOrigin;
        c.type = src.type;
        c.headers.putAll(src.headers);
        c.requiresParser = src.requiresParser;
        c.searchable = src.searchable;
        c.quickSearch = src.quickSearch;
        c.changeable = src.changeable;
        c.timeout = src.timeout;
        c.ext = src.ext;
        c.extTooLarge = src.extTooLarge;
        c.ownerConfig = ownerConfig;
        return c;
    }

    static List<String> readSearchHistory(SharedPreferences prefs, boolean privateMode) {
        if (privateMode || prefs == null) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(Prefs.GLOBAL_SEARCH_HISTORY, "[]"));
            for (int i = 0; i < Math.min(12, arr.length()); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) list.add(s);
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    static void saveSearchHistory(SharedPreferences prefs, boolean privateMode, String kw) {
        if (privateMode || prefs == null || kw == null) {
            return;
        }
        String trimmed = kw.trim();
        if (trimmed.isEmpty()) return;
        try {
            List<String> cur = new ArrayList<>(readSearchHistory(prefs, false));
            cur.remove(trimmed);
            cur.add(0, trimmed);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < Math.min(15, cur.size()); i++) arr.put(cur.get(i));
            prefs.edit().putString(Prefs.GLOBAL_SEARCH_HISTORY, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private static List<String> readSearchHistory(MainActivity a) {
        if (a == null) return Collections.emptyList();
        return readSearchHistory(a.prefs, a.privateMode);
    }

    private static void saveSearchHistory(MainActivity a, String kw) {
        if (a == null) return;
        saveSearchHistory(a.prefs, a.privateMode, kw);
    }

    private interface ResolvedSearchRunner {
        void start(String q, Cms.Config activeConfig, List<Cms.Site> sites);
    }

    private interface StringAction {
        void accept(String value);
    }

    private interface QuerySubmitAction {
        void accept(String rawInput, boolean literalOnly);
    }

    private interface SuggestRenderAction {
        void accept(String queryLabel, boolean loadingOnline);
    }

    private static void showSoftKeyboard(MainActivity a, View v) {
        try {
            InputMethodManager imm =
                    (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
        } catch (Exception ignored) {
        }
    }

    private static void hideSoftKeyboard(MainActivity a, View v) {
        try {
            InputMethodManager imm =
                    (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }
}
