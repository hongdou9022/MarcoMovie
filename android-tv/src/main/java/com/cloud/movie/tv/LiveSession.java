package com.cloud.movie.tv;

import java.util.*;

/**
 * Pure-Java stable catalogue order for cross-group channel stepping and numeric tuning, aligned 1:1
 * with favorite ordering, custom per-group ordering, and blocked-group filters.
 */
final class LiveSession {
    static final String FAVORITES_GROUP_NAME = "★ 收藏频道";
    static final String SEARCH_GROUP_NAME = "搜索结果";

    final LiveCatalog.Source source;
    final LiveCatalog.Catalog catalog;
    final List<LiveCatalog.Group> groups = new ArrayList<>();
    final List<LiveCatalog.Channel> channels = new ArrayList<>();
    List<LiveCatalog.Group> displayGroups = Collections.emptyList();
    final Map<String, LiveCatalog.Channel> channelByScopedRawKey = new HashMap<>();
    final IdentityHashMap<LiveCatalog.Channel, List<String>> rawKeysByChannel =
            new IdentityHashMap<>();
    volatile LiveEpgService.Guide epgGuide;

    enum EpgUpdate {
        SNAPSHOT,
        COMPLETE,
        SUPERSEDED
    }

    interface EpgListener {
        void receive(LiveEpgService.Guide guide, EpgUpdate update);
    }

    private final List<EpgListener> epgListeners = new ArrayList<>();
    boolean epgLoading;
    boolean epgLoadFailed;
    LiveEpgService.Issue epgIssue;

    String missingProgramme() {
        if (epgLoading) return "正在获取节目单…";
        if (epgLoadFailed && epgIssue != null) {
            if (epgIssue == LiveEpgService.Issue.REFUSED) return "节目单源拒绝访问，请更换授权源";
            if (epgIssue == LiveEpgService.Issue.PARTIAL) return "部分节目单源拒绝访问";
            if (epgIssue == LiveEpgService.Issue.FORMAT) return "节目单格式错误";
            return "节目单加载失败";
        }
        return "暂无节目单";
    }

    LiveEpgService.Request epgRequest;
    long epgCheckedAt;
    int index = -1;
    private String activeGroupName = "";
    private LiveCatalog.Channel pendingStep;
    private LiveCatalog.Stream returnStream;

    // A replay can start on the guide screen, before any live channel has been tuned.
    void enterReplay(LiveCatalog.Channel channel, int liveLine) {
        int target = channels.indexOf(channel);
        if (target < 0) return;
        pendingStep = null;
        if (index != target) returnStream = null;
        index = target;
        syncActiveGroupForChannel(channel);
        if (liveLine >= 0 && liveLine < channel.streams.size())
            returnStream = channel.streams.get(liveLine);
    }

    LiveCatalog.Stream returnStreamFor(LiveCatalog.Channel channel) {
        return index >= 0
                        && index < channels.size()
                        && channel == channels.get(index)
                        && channel.streams.contains(returnStream)
                ? returnStream
                : null;
    }

    void leaveReplay() {
        returnStream = null;
    }

    String digits = "";

    void addEpgListener(EpgListener listener) {
        if (listener != null) epgListeners.add(listener);
    }

    void beginEpgRequest(LiveEpgService.Request request, EpgListener listener) {
        epgRequest = request;
        epgLoading = request != null;
        epgLoadFailed = false;
        epgIssue = null;
        notifyEpgListeners(null, EpgUpdate.SUPERSEDED);
        addEpgListener(listener);
    }

    void notifyEpgListeners(LiveEpgService.Guide guide, EpgUpdate update) {
        List<EpgListener> listeners = new ArrayList<>(epgListeners);
        if (update != EpgUpdate.SNAPSHOT) epgListeners.clear();
        for (EpgListener listener : listeners) listener.receive(guide, update);
    }

    void completeEpgRequest(LiveEpgService.Guide fresh, long checkedAt) {
        epgLoading = false;
        epgCheckedAt = checkedAt;
        boolean usableGuide =
                epgGuide != null && (!epgGuide.isEmpty() || epgGuide.isPerChannelOnDemand());
        epgLoadFailed = fresh == null && !usableGuide;
        notifyEpgListeners(epgGuide, EpgUpdate.COMPLETE);
    }

    LiveSession(LiveCatalog.Source selected, LiveCatalog.Catalog catalog) {
        this(selected, catalog, null, null, null);
    }

    LiveSession(
            LiveCatalog.Source selected,
            LiveCatalog.Catalog catalog,
            Set<String> favorites,
            Set<String> blockedGroups,
            Map<String, List<String>> groupOrders) {
        source = selected;
        this.catalog = catalog;
        rebuild(favorites, blockedGroups, groupOrders);
    }

    static LiveSession forChannel(
            LiveCatalog.Source source, LiveCatalog.Catalog catalog, LiveCatalog.Channel channel) {
        return forChannel(source, catalog, channel, null, null, null);
    }

    static LiveSession forChannel(
            LiveCatalog.Source source,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Channel channel,
            Set<String> favorites,
            Set<String> blockedGroups,
            Map<String, List<String>> groupOrders) {
        if (source == null || catalog == null || channel == null)
            throw new IllegalArgumentException("直播目录已失效");
        LiveSession session =
                new LiveSession(source, catalog, favorites, blockedGroups, groupOrders);
        session.index = session.channels.indexOf(channel);
        if (session.index < 0) throw new IllegalArgumentException("频道不在当前直播目录中");
        return session;
    }

    static String channelFavoriteKey(LiveCatalog.Channel channel) {
        if (channel == null) return "";
        return channelExactFavoriteKey(channel);
    }

    static String channelExactFavoriteKey(LiveCatalog.Channel channel) {
        if (channel == null) return "";
        return LiveQualityPolicy.exactRowFavoriteKey(
                channel, channel.sourceGroup, channel.hasIdConflict, channel.hasDuplicateRawRow);
    }

    static String channelFavoriteKey(String channelName) {
        return LiveQualityPolicy.channelFavoriteBaseKey(channelName);
    }

    static boolean isFavorite(Set<String> favorites, LiveCatalog.Channel channel) {
        return !matchedFavoriteKey(favorites, channel).isEmpty();
    }

    static String matchedFavoriteKey(Set<String> favorites, LiveCatalog.Channel channel) {
        if (favorites == null || favorites.isEmpty() || channel == null) return "";
        String exact = channelExactFavoriteKey(channel);
        if (!exact.isEmpty() && favorites.contains(exact)) return exact;
        for (String rawFav : channel.mergedRawFavoriteKeys) {
            if (rawFav != null && !rawFav.isEmpty() && favorites.contains(rawFav)) {
                return rawFav;
            }
        }
        // Merged -> unmerged continuity within the exact same source + group (+ stable ID)
        String scopedMerged = LiveQualityPolicy.scopedMergedFavoriteKey(channel);
        if (!scopedMerged.isEmpty() && favorites.contains(scopedMerged)) {
            return scopedMerged;
        }
        // Historical single-first-stream key for multi-stream rows (only retained on channels
        // whose catalog-wide ownership of that single stream key is strictly unique).
        for (String legacyLineFav : channel.legacySingleLineFavoriteKeys) {
            if (legacyLineFav != null
                    && !legacyLineFav.isEmpty()
                    && favorites.contains(legacyLineFav)) {
                return legacyLineFav;
            }
        }
        // Prior-candidate (5b82d6c3: base|id:<sid> and base|g:<grp>) and older bare-name legacy
        // favorites: match ONLY when uniquely identified inside the catalog (never cross-attaching
        // ambiguous entries or guessing across feeds).
        String base = channelFavoriteKey(channel.name);
        if (!base.isEmpty()) {
            String sid = LiveQualityPolicy.extractStableChannelIdForMerge(channel);
            if (!sid.isEmpty() && !channel.hasLegacyIdAmbiguity) {
                String legacyIdKey = base + "|id:" + sid;
                if (favorites.contains(legacyIdKey)) return legacyIdKey;
            }
            if (!channel.hasIdConflict) {
                String grp =
                        channel.sourceGroup == null
                                ? ""
                                : channel.sourceGroup.trim().toLowerCase(Locale.ROOT);
                if (sid.isEmpty() && !grp.isEmpty() && !channel.hasLegacyGroupAmbiguity) {
                    String legacyGroupKey = base + "|g:" + grp;
                    if (favorites.contains(legacyGroupKey)) return legacyGroupKey;
                }
                if (!channel.hasLegacyNameAmbiguity && favorites.contains(base)) {
                    return base;
                }
            }
        }
        return "";
    }

    static String channelOrderBaseKey(LiveCatalog.Channel channel) {
        return LiveQualityPolicy.channelOrderBaseKey(channel);
    }

    static List<String> assignGroupChannelKeys(List<LiveCatalog.Channel> channels) {
        return LiveQualityPolicy.assignGroupChannelKeys(channels);
    }

    /**
     * Maps a legacy raw-mode group order onto a merged group using each merged channel's
     * {@code mergedRawOrderKeys} (taking only unambiguous matches).
     */
    static List<String> mapLegacyOrderKeysToMerged(
            List<LiveCatalog.Channel> mergedChannels, List<String> legacyRawOrder) {
        if (mergedChannels == null
                || mergedChannels.isEmpty()
                || legacyRawOrder == null
                || legacyRawOrder.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> mergedKeys = assignGroupChannelKeys(mergedChannels);
        Map<String, String> rawToMergedUnique = new HashMap<>();
        Set<String> ambiguousRaw = new HashSet<>();
        for (int i = 0; i < mergedChannels.size(); i++) {
            LiveCatalog.Channel ch = mergedChannels.get(i);
            String mKey = i < mergedKeys.size() ? mergedKeys.get(i) : "";
            if (ch == null || mKey.isEmpty()) continue;
            List<String> rawKeys = ch.mergedRawOrderKeys;
            if (rawKeys.isEmpty()) {
                rawKeys = Collections.singletonList(mKey);
            }
            for (String rk : rawKeys) {
                if (rk == null || rk.isEmpty()) continue;
                String prev = rawToMergedUnique.get(rk);
                if (prev == null) {
                    rawToMergedUnique.put(rk, mKey);
                } else if (!prev.equals(mKey)) {
                    ambiguousRaw.add(rk);
                }
            }
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String legacyKey : legacyRawOrder) {
            if (legacyKey == null || legacyKey.isEmpty() || ambiguousRaw.contains(legacyKey)) {
                continue;
            }
            String mapped = rawToMergedUnique.get(legacyKey);
            if (mapped != null && seen.add(mapped)) {
                out.add(mapped);
            }
        }
        return out;
    }

    static List<LiveCatalog.Channel> applyGroupChannelOrder(
            List<LiveCatalog.Channel> channels, List<String> customOrder) {
        if (channels == null || channels.isEmpty()) return new ArrayList<LiveCatalog.Channel>();
        if (customOrder == null || customOrder.isEmpty()) {
            return new ArrayList<LiveCatalog.Channel>(channels);
        }
        List<String> keys = assignGroupChannelKeys(channels);
        Map<String, LiveCatalog.Channel> byKey = new LinkedHashMap<String, LiveCatalog.Channel>();
        for (int i = 0; i < channels.size(); i++) {
            byKey.put(keys.get(i), channels.get(i));
        }
        List<LiveCatalog.Channel> ordered = new ArrayList<LiveCatalog.Channel>(channels.size());
        for (String key : customOrder) {
            if (key == null) continue;
            LiveCatalog.Channel hit = byKey.remove(key);
            if (hit != null) ordered.add(hit);
        }
        ordered.addAll(byKey.values());
        return ordered;
    }

    static List<LiveCatalog.Group> buildDisplayGroups(
            LiveCatalog.Catalog raw,
            Set<String> favorites,
            Set<String> blockedGroups,
            String searchQuery,
            Map<String, List<String>> groupOrders) {
        return buildDisplayGroups(raw, favorites, blockedGroups, searchQuery, groupOrders, null);
    }

    static List<LiveCatalog.Group> buildDisplayGroups(
            LiveCatalog.Catalog raw,
            Set<String> favorites,
            Set<String> blockedGroups,
            String searchQuery,
            Map<String, List<String>> groupOrders,
            LiveEpgService.Guide guide) {
        List<LiveCatalog.Group> out = new ArrayList<LiveCatalog.Group>();
        if (raw == null || raw.groups == null || raw.groups.isEmpty()) return out;
        String q = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        Set<String> favSet = favorites == null ? Collections.<String>emptySet() : favorites;
        Set<String> blockedSet =
                blockedGroups == null ? Collections.<String>emptySet() : blockedGroups;
        Map<String, List<String>> orders =
                groupOrders == null ? Collections.<String, List<String>>emptyMap() : groupOrders;

        if (!q.isEmpty()) {
            LiveCatalog.Group searchGroup = new LiveCatalog.Group();
            searchGroup.name = SEARCH_GROUP_NAME;
            IdentityHashMap<LiveCatalog.Channel, Boolean> seenObj = new IdentityHashMap<>();
            Set<String> seen = new LinkedHashSet<String>();
            long now = System.currentTimeMillis();
            for (LiveCatalog.Group g : raw.groups) {
                if (g == null || g.channels == null) continue;
                String gName = g.name == null ? "" : g.name.trim();
                if (!gName.isEmpty() && blockedSet.contains(gName)) continue;
                List<String> orderKeys = assignGroupChannelKeys(g.channels);
                for (int i = 0; i < g.channels.size(); i++) {
                    LiveCatalog.Channel ch = g.channels.get(i);
                    if (ch == null || ch.name == null) continue;
                    LiveEpgService.Program programme =
                            guide == null
                                    ? null
                                    : guide.currentProgram(
                                            ch.id, ch.options.get("tvg-name"), ch.name, now);
                    String epg = programme == null ? ch.options.get("epg") : programme.title;
                    boolean matchName = ch.name.toLowerCase(Locale.ROOT).contains(q);
                    if (!matchName && !ch.streams.isEmpty()) {
                        for (LiveCatalog.Stream s : ch.streams) {
                            if (s != null
                                    && s.rawChannelName != null
                                    && s.rawChannelName.toLowerCase(Locale.ROOT).contains(q)) {
                                matchName = true;
                                break;
                            }
                        }
                    }
                    boolean matchEpg = epg != null && epg.toLowerCase(Locale.ROOT).contains(q);
                    if (matchName || matchEpg) {
                        if (seenObj.containsKey(ch)) continue;
                        String orderKey =
                                i < orderKeys.size() ? orderKeys.get(i) : Integer.toString(i);
                        String key =
                                gName
                                        + "\u0000"
                                        + orderKey
                                        + "\u0000"
                                        + channelExactFavoriteKey(ch);
                        if (seen.add(key)) {
                            seenObj.put(ch, Boolean.TRUE);
                            searchGroup.channels.add(ch);
                        }
                    }
                }
            }
            out.add(searchGroup);
            return out;
        }

        Map<String, LiveCatalog.Channel> favByKey =
                new LinkedHashMap<String, LiveCatalog.Channel>();
        List<LiveCatalog.Group> visible = new ArrayList<LiveCatalog.Group>(raw.groups.size());

        for (LiveCatalog.Group g : raw.groups) {
            if (g == null || g.channels == null || g.channels.isEmpty()) continue;
            String gName = g.name == null ? "" : g.name.trim();
            if (!gName.isEmpty() && blockedSet.contains(gName)) continue;

            LiveCatalog.Group orderedGroup = new LiveCatalog.Group();
            orderedGroup.name = g.name;
            orderedGroup.channels.addAll(applyGroupChannelOrder(g.channels, orders.get(gName)));
            visible.add(orderedGroup);

            if (!favSet.isEmpty()) {
                for (LiveCatalog.Channel ch : orderedGroup.channels) {
                    if (ch == null) continue;
                    String matchedKey = matchedFavoriteKey(favSet, ch);
                    if (!matchedKey.isEmpty()) {
                        LiveCatalog.Channel prev = favByKey.get(matchedKey);
                        boolean prevEmpty =
                                prev == null || prev.streams == null || prev.streams.isEmpty();
                        boolean curPlayable = ch.streams != null && !ch.streams.isEmpty();
                        if (prev == null || (prevEmpty && curPlayable)) {
                            favByKey.put(matchedKey, ch);
                        }
                    }
                }
            }
        }
        if (!favSet.isEmpty() && !favByKey.isEmpty()) {
            LiveCatalog.Group favGroup = new LiveCatalog.Group();
            favGroup.name = FAVORITES_GROUP_NAME;
            for (String favKey : favSet) {
                LiveCatalog.Channel hit = favByKey.get(favKey);
                if (hit == null) hit = favByKey.get(channelFavoriteKey(favKey));
                if (hit != null && !favGroup.channels.contains(hit)) {
                    favGroup.channels.add(hit);
                }
            }
            if (!favGroup.channels.isEmpty()) {
                List<LiveCatalog.Channel> orderedFavs =
                        applyGroupChannelOrder(favGroup.channels, orders.get(FAVORITES_GROUP_NAME));
                favGroup.channels.clear();
                favGroup.channels.addAll(orderedFavs);
                out.add(favGroup);
            }
        }
        out.addAll(visible);
        return out;
    }

    void rebuild(
            Set<String> favorites,
            Set<String> blockedGroups,
            Map<String, List<String>> groupOrders) {
        groups.clear();
        channels.clear();
        channelByScopedRawKey.clear();
        rawKeysByChannel.clear();
        displayGroups = buildDisplayGroups(catalog, favorites, blockedGroups, "", groupOrders);
        for (LiveCatalog.Group g : displayGroups) {
            if (g == null || g.channels == null) continue;
            LiveCatalog.Group playable = new LiveCatalog.Group();
            playable.name = g.name;
            List<String> keys = assignGroupChannelKeys(g.channels);
            String gScope = g.name == null ? "" : g.name.trim();
            for (int i = 0; i < g.channels.size(); i++) {
                LiveCatalog.Channel ch = g.channels.get(i);
                if (ch != null && !ch.streams.isEmpty()) {
                    playable.channels.add(ch);
                    String dispKey = i < keys.size() ? keys.get(i) : "";
                    if (!dispKey.isEmpty() && !FAVORITES_GROUP_NAME.equals(gScope)) {
                        channelByScopedRawKey.put(gScope + "\u0000" + dispKey, ch);
                    }
                    if (!ch.mergedRawOrderKeys.isEmpty() && !FAVORITES_GROUP_NAME.equals(gScope)) {
                        rawKeysByChannel.put(ch, ch.mergedRawOrderKeys);
                        for (String rawKey : ch.mergedRawOrderKeys) {
                            if (rawKey != null && !rawKey.isEmpty()) {
                                channelByScopedRawKey.put(gScope + "\u0000" + rawKey, ch);
                            }
                        }
                    }
                }
            }
            if (!playable.channels.isEmpty()) {
                groups.add(playable);
            }
        }
        // Build the flat playback & numbering table from real visible groups first so favoriting a
        // channel (e.g. CCTV6 between CCTV5 and CCTV7) never pulls it out of its natural position
        // or causes UP/DOWN stepping to skip it.
        IdentityHashMap<LiveCatalog.Channel, Boolean> seen = new IdentityHashMap<>();
        for (LiveCatalog.Group g : groups) {
            if (g == null || FAVORITES_GROUP_NAME.equals(g.name)) continue;
            for (LiveCatalog.Channel ch : g.channels) {
                if (seen.put(ch, Boolean.TRUE) == null) {
                    channels.add(ch);
                }
            }
        }
        for (LiveCatalog.Group g : groups) {
            if (g == null || !FAVORITES_GROUP_NAME.equals(g.name)) continue;
            for (LiveCatalog.Channel ch : g.channels) {
                if (seen.put(ch, Boolean.TRUE) == null) {
                    channels.add(ch);
                }
            }
        }
    }

    /** Resolves a channel in this session by either a merged order key or an original raw row order key. */
    LiveCatalog.Channel resolveByAnyOrderKey(String groupName, String orderKey) {
        if (orderKey == null || orderKey.trim().isEmpty()) return null;
        String gScope = groupName == null ? "" : groupName.trim();
        String key = orderKey.trim();
        if (!gScope.isEmpty()) {
            LiveCatalog.Channel direct = channelByScopedRawKey.get(gScope + "\u0000" + key);
            if (direct != null) return direct;
        }
        for (LiveCatalog.Group g : displayGroups) {
            if (g == null || g.channels == null) continue;
            if (!gScope.isEmpty() && !gScope.equals(g.name == null ? "" : g.name.trim())) continue;
            List<String> keys = assignGroupChannelKeys(g.channels);
            for (int i = 0; i < g.channels.size(); i++) {
                LiveCatalog.Channel ch = g.channels.get(i);
                if (ch == null) continue;
                if (i < keys.size() && key.equals(keys.get(i))) return ch;
                if (ch.mergedRawOrderKeys.contains(key)) return ch;
            }
        }
        return null;
    }

    private static String normalizedGroupName(LiveCatalog.Group group) {
        return group == null || group.name == null ? "" : group.name.trim();
    }

    String activeGroupName() {
        return activeGroupName;
    }

    void setActiveGroup(String groupName) {
        String clean = groupName == null ? "" : groupName.trim();
        if (SEARCH_GROUP_NAME.equals(clean)) clean = "";
        activeGroupName = clean;
    }

    void syncActiveGroupForChannel(LiveCatalog.Channel channel) {
        if (channel == null) return;
        if (FAVORITES_GROUP_NAME.equals(activeGroupName)) {
            LiveCatalog.Group fav = favoritesGroup();
            if (fav == null || !fav.channels.contains(channel)) {
                activeGroupName = "";
            }
            return;
        }
        if (!activeGroupName.isEmpty()) {
            for (LiveCatalog.Group g : groups) {
                if (g != null
                        && activeGroupName.equals(normalizedGroupName(g))
                        && g.channels.contains(channel)) {
                    return;
                }
            }
            activeGroupName = "";
        }
    }

    LiveCatalog.Group favoritesGroup() {
        if (groups.isEmpty() || !FAVORITES_GROUP_NAME.equals(normalizedGroupName(groups.get(0)))) {
            return null;
        }
        return groups.get(0);
    }

    LiveCatalog.Group realGroupFor(
            List<LiveCatalog.Group> candidates, LiveCatalog.Channel channel) {
        if (candidates == null || candidates.isEmpty() || channel == null) return null;
        for (LiveCatalog.Group g : candidates) {
            String name = normalizedGroupName(g);
            if (g != null
                    && !FAVORITES_GROUP_NAME.equals(name)
                    && !SEARCH_GROUP_NAME.equals(name)
                    && g.channels.contains(channel)) {
                return g;
            }
        }
        return null;
    }

    LiveCatalog.Group preferredGroupFor(
            List<LiveCatalog.Group> candidates, LiveCatalog.Channel channel) {
        if (candidates == null || candidates.isEmpty()) return null;
        if (channel != null) {
            if (!activeGroupName.isEmpty()) {
                for (LiveCatalog.Group g : candidates) {
                    if (g != null
                            && activeGroupName.equals(normalizedGroupName(g))
                            && g.channels.contains(channel)) {
                        return g;
                    }
                }
            }
            LiveCatalog.Group real = realGroupFor(candidates, channel);
            if (real != null) return real;
            for (LiveCatalog.Group g : candidates) {
                if (g != null && g.channels.contains(channel)) return g;
            }
        }
        return candidates.get(0);
    }

    Set<LiveCatalog.Channel> numbersAssignedInFavorites() {
        return Collections.emptySet();
    }

    Set<LiveCatalog.Channel> fixedNumbersForGroup(String groupName) {
        String target = groupName == null ? "" : groupName.trim();
        if (target.isEmpty() || groups.isEmpty()) return Collections.emptySet();
        if (FAVORITES_GROUP_NAME.equals(target)) {
            LiveCatalog.Group fav = favoritesGroup();
            return fav == null ? Collections.emptySet() : new HashSet<>(fav.channels);
        }
        Set<LiveCatalog.Channel> earlier = new HashSet<>();
        for (LiveCatalog.Group g : groups) {
            String name = normalizedGroupName(g);
            if (g == null || FAVORITES_GROUP_NAME.equals(name)) continue;
            if (target.equals(name)) {
                return earlier;
            }
            earlier.addAll(g.channels);
        }
        return Collections.emptySet();
    }

    private void sanitizePendingStep() {
        if (pendingStep == null) return;
        if (!channels.contains(pendingStep)) {
            pendingStep = null;
            return;
        }
        if (FAVORITES_GROUP_NAME.equals(activeGroupName)) {
            LiveCatalog.Group fav = favoritesGroup();
            if (fav == null || !fav.channels.contains(pendingStep)) {
                pendingStep = null;
            }
        }
    }

    void refresh(
            Set<String> favorites,
            Set<String> blockedGroups,
            Map<String, List<String>> groupOrders) {
        LiveCatalog.Channel current =
                (index >= 0 && index < channels.size()) ? channels.get(index) : null;
        rebuild(favorites, blockedGroups, groupOrders);
        if (current != null) {
            int exact = channels.indexOf(current);
            if (exact >= 0) {
                index = exact;
                syncActiveGroupForChannel(current);
                sanitizePendingStep();
                return;
            }
            String curKey = channelFavoriteKey(current);
            if (!curKey.isEmpty()) {
                for (int i = 0; i < channels.size(); i++) {
                    if (curKey.equals(channelFavoriteKey(channels.get(i)))) {
                        index = i;
                        syncActiveGroupForChannel(channels.get(i));
                        sanitizePendingStep();
                        return;
                    }
                }
            }
        }
        index = channels.isEmpty() ? -1 : Math.max(0, Math.min(index, channels.size() - 1));
        syncActiveGroupForChannel(index >= 0 ? channels.get(index) : null);
        sanitizePendingStep();
    }

    int step(int direction) {
        return stepFrom(index, direction);
    }

    boolean queueStep(int direction) {
        int pendingIndex = pendingStep == null ? -1 : channels.indexOf(pendingStep);
        int next = stepFrom(pendingIndex < 0 ? index : pendingIndex, direction);
        pendingStep = next < 0 ? null : channels.get(next);
        return pendingStep != null;
    }

    int takeQueuedStep() {
        int target = peekQueuedTarget();
        pendingStep = null;
        return target;
    }

    int peekQueuedTarget() {
        return pendingStep == null ? -1 : channels.indexOf(pendingStep);
    }

    private int stepFrom(int current, int direction) {
        if (channels.isEmpty()) return -1;
        if (current < 0) return direction < 0 ? channels.size() - 1 : 0;
        if (FAVORITES_GROUP_NAME.equals(activeGroupName) && current < channels.size()) {
            LiveCatalog.Group favGroup = favoritesGroup();
            if (favGroup != null && favGroup.channels.size() >= 2) {
                LiveCatalog.Channel curCh = channels.get(current);
                int favIdx = favGroup.channels.indexOf(curCh);
                if (favIdx >= 0) {
                    int favSize = favGroup.channels.size();
                    int nextFavIdx = ((favIdx + direction) % favSize + favSize) % favSize;
                    int globalTarget = channels.indexOf(favGroup.channels.get(nextFavIdx));
                    if (globalTarget >= 0) return globalTarget;
                }
            }
        }
        int n = channels.size();
        return ((current + direction) % n + n) % n;
    }

    boolean digit(int digit) {
        if (digit < 0 || digit > 9) return false;
        int max = Integer.toString(Math.max(1, channels.size())).length();
        if (digits.length() >= max) digits = "";
        digits += digit;
        return true;
    }

    int selectedNumber() {
        try {
            int n = Integer.parseInt(digits);
            return n > 0 && n <= channels.size() ? n - 1 : -1;
        } catch (Exception ignored) {
            return -1;
        }
    }

    void clear() {
        digits = "";
    }
}
