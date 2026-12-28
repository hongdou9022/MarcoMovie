package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-Java user preferences for Live TV (favorite channels, hidden/blocked groups, custom channel
 * ordering, channel filtering, and virtual group synthesis). Stored in dedicated {@link
 * SharedPreferences} ({@value #ORDER_PREF_FILE}) for ordering so {@link Prefs#KEYS} stays invariant.
 */
final class LivePreferences {
    static final String FAVORITES_GROUP_NAME = "★ 收藏频道";
    static final String SEARCH_GROUP_NAME = "搜索结果";
    static final String ORDER_PREF_FILE = "live_channel_order";
    static final String KEY_GROUP_ORDERS_JSON = "group_orders_v1";
    static final String KEY_MERGED_GROUP_ORDERS_JSON = "group_orders_merged_v1";
    static final String KEY_MERGED_RESET_GROUPS_JSON = "group_orders_merged_reset_v1";

    static final String ORDER_UP = "up";
    static final String ORDER_DOWN = "down";
    static final String ORDER_TOP = "top";
    static final String ORDER_BOTTOM = "bottom";
    static final String ORDER_RESET = "reset";

    private LivePreferences() {}

    static String channelFavoriteKey(LiveCatalog.Channel channel) {
        return LiveSession.channelFavoriteKey(channel);
    }

    static String channelFavoriteKey(String channelName) {
        return LiveSession.channelFavoriteKey(channelName);
    }

    static String channelOrderBaseKey(LiveCatalog.Channel channel) {
        return LiveSession.channelOrderBaseKey(channel);
    }

    static List<String> assignGroupChannelKeys(List<LiveCatalog.Channel> channels) {
        return LiveSession.assignGroupChannelKeys(channels);
    }

    static String channelOrderKeyAt(List<LiveCatalog.Channel> channels, int index) {
        if (channels == null || index < 0 || index >= channels.size()) return "";
        List<String> keys = assignGroupChannelKeys(channels);
        return index < keys.size() ? keys.get(index) : "";
    }

    static Map<String, List<String>> readGroupOrders(String rawJson) {
        Map<String, List<String>> out = new LinkedHashMap<String, List<String>>();
        if (rawJson == null || rawJson.trim().isEmpty()) return out;
        try {
            JSONObject obj = new JSONObject(rawJson);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String gName = it.next();
                if (gName == null) continue;
                String cleanGroup = gName.trim();
                if (cleanGroup.isEmpty() || SEARCH_GROUP_NAME.equals(cleanGroup)) continue;
                JSONArray arr = obj.optJSONArray(gName);
                if (arr == null || arr.length() == 0) continue;
                List<String> keys = new ArrayList<String>(arr.length());
                Set<String> seen = new LinkedHashSet<String>();
                for (int i = 0; i < arr.length(); i++) {
                    String k = arr.optString(i, "").trim();
                    if (!k.isEmpty() && seen.add(k)) {
                        keys.add(k);
                    }
                }
                if (!keys.isEmpty()) {
                    out.put(cleanGroup, keys);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static String serializeGroupOrders(Map<String, List<String>> orders) {
        JSONObject obj = new JSONObject();
        if (orders != null) {
            for (Map.Entry<String, List<String>> entry : orders.entrySet()) {
                String gName = entry.getKey() == null ? "" : entry.getKey().trim();
                List<String> keys = entry.getValue();
                if (gName.isEmpty()
                        || SEARCH_GROUP_NAME.equals(gName)
                        || keys == null
                        || keys.isEmpty()) {
                    continue;
                }
                JSONArray arr = new JSONArray();
                Set<String> seen = new LinkedHashSet<String>();
                for (String k : keys) {
                    if (k != null) {
                        String clean = k.trim();
                        if (!clean.isEmpty() && seen.add(clean)) {
                            arr.put(clean);
                        }
                    }
                }
                if (arr.length() > 0) {
                    try {
                        obj.put(gName, arr);
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return obj.toString();
    }

    static Map<String, List<String>> loadGroupOrders(Context ctx) {
        return loadGroupOrders(ctx, false);
    }

    static Map<String, List<String>> loadGroupOrders(Context ctx, boolean mergedMode) {
        if (ctx == null) return Collections.emptyMap();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE);
            String key = mergedMode ? KEY_MERGED_GROUP_ORDERS_JSON : KEY_GROUP_ORDERS_JSON;
            return readGroupOrders(sp.getString(key, "{}"));
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
    }

    static Set<String> loadMergedResetGroups(Context ctx) {
        if (ctx == null) return Collections.emptySet();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE);
            return readStringSet(sp.getString(KEY_MERGED_RESET_GROUPS_JSON, "[]"));
        } catch (Exception ignored) {
            return Collections.emptySet();
        }
    }

    static void saveMergedResetGroups(Context ctx, Set<String> groups) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE);
            if (groups == null || groups.isEmpty()) {
                sp.edit().remove(KEY_MERGED_RESET_GROUPS_JSON).apply();
            } else {
                sp.edit()
                        .putString(KEY_MERGED_RESET_GROUPS_JSON, serializeStringSet(groups))
                        .apply();
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Resolves effective per-group custom ordering for {@code catalog}. In unmerged mode, reads
     * {@value #KEY_GROUP_ORDERS_JSON} directly. In single-source merged mode, reads dedicated
     * {@value #KEY_MERGED_GROUP_ORDERS_JSON} and transparently maps any legacy raw-mode order for
     * groups that have neither merged-mode customization nor an explicit reset — preserving raw
     * custom ordering intact when merge is later disabled.
     */
    static Map<String, List<String>> resolveEffectiveGroupOrders(
            LiveCatalog.Catalog catalog,
            Map<String, List<String>> rawOrders,
            Map<String, List<String>> mergedOrders,
            Set<String> mergedResetGroups) {
        boolean merged = catalog != null && catalog.mergedSingleSource;
        if (!merged) {
            return rawOrders == null ? Collections.emptyMap() : rawOrders;
        }
        Map<String, List<String>> effective = new LinkedHashMap<>();
        if (mergedOrders != null) {
            effective.putAll(mergedOrders);
        }
        if (rawOrders == null || rawOrders.isEmpty() || catalog.groups == null) {
            return effective;
        }
        Set<String> resets =
                mergedResetGroups == null ? Collections.<String>emptySet() : mergedResetGroups;
        for (LiveCatalog.Group g : catalog.groups) {
            if (g == null || g.name == null || g.channels == null || g.channels.isEmpty()) continue;
            String gName = g.name.trim();
            if (gName.isEmpty() || effective.containsKey(gName) || resets.contains(gName)) {
                continue;
            }
            List<String> legacy = rawOrders.get(gName);
            if (legacy != null && !legacy.isEmpty()) {
                List<String> mapped = LiveSession.mapLegacyOrderKeysToMerged(g.channels, legacy);
                if (!mapped.isEmpty()) effective.put(gName, mapped);
            }
        }
        if (!effective.containsKey(FAVORITES_GROUP_NAME)
                && !resets.contains(FAVORITES_GROUP_NAME)
                && rawOrders.containsKey(FAVORITES_GROUP_NAME)) {
            effective.put(FAVORITES_GROUP_NAME, rawOrders.get(FAVORITES_GROUP_NAME));
        }
        return effective;
    }

    static Map<String, List<String>> loadGroupOrdersForCatalog(
            Context ctx, LiveCatalog.Catalog catalog) {
        boolean merged = catalog != null && catalog.mergedSingleSource;
        if (!merged) return loadGroupOrders(ctx, false);
        return resolveEffectiveGroupOrders(
                catalog,
                loadGroupOrders(ctx, false),
                loadGroupOrders(ctx, true),
                loadMergedResetGroups(ctx));
    }

    static void saveGroupOrders(Context ctx, Map<String, List<String>> orders) {
        saveGroupOrders(ctx, orders, false);
    }

    static void saveGroupOrders(Context ctx, Map<String, List<String>> orders, boolean mergedMode) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE);
            String key = mergedMode ? KEY_MERGED_GROUP_ORDERS_JSON : KEY_GROUP_ORDERS_JSON;
            if (orders == null || orders.isEmpty()) {
                sp.edit().remove(key).apply();
            } else {
                sp.edit().putString(key, serializeGroupOrders(orders)).apply();
            }
        } catch (Exception ignored) {
        }
    }

    static List<LiveCatalog.Channel> applyGroupChannelOrder(
            List<LiveCatalog.Channel> channels, List<String> customOrder) {
        return LiveSession.applyGroupChannelOrder(channels, customOrder);
    }

    static Map<String, List<String>> reorderChannelInGroup(
            Map<String, List<String>> currentOrders,
            String groupName,
            List<LiveCatalog.Channel> displayedChannels,
            int index,
            String op) {
        Map<String, List<String>> next = new LinkedHashMap<String, List<String>>();
        if (currentOrders != null) {
            for (Map.Entry<String, List<String>> entry : currentOrders.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    next.put(entry.getKey(), new ArrayList<String>(entry.getValue()));
                }
            }
        }
        String gKey = groupName == null ? "" : groupName.trim();
        if (gKey.isEmpty() || SEARCH_GROUP_NAME.equals(gKey)) return next;
        if (ORDER_RESET.equals(op)) {
            next.remove(gKey);
            return next;
        }
        if (displayedChannels == null
                || displayedChannels.isEmpty()
                || index < 0
                || index >= displayedChannels.size()) {
            return next;
        }
        List<String> keys = new ArrayList<String>(assignGroupChannelKeys(displayedChannels));
        if (ORDER_UP.equals(op)) {
            if (index > 0) {
                Collections.swap(keys, index, index - 1);
            }
        } else if (ORDER_DOWN.equals(op)) {
            if (index + 1 < keys.size()) {
                Collections.swap(keys, index, index + 1);
            }
        } else if (ORDER_TOP.equals(op)) {
            if (index > 0) {
                String moved = keys.remove(index);
                keys.add(0, moved);
            }
        } else if (ORDER_BOTTOM.equals(op)) {
            if (index + 1 < keys.size()) {
                String moved = keys.remove(index);
                keys.add(moved);
            }
        }
        next.put(gKey, keys);
        return next;
    }

    static int reorderChannel(
            Context ctx,
            String groupName,
            List<LiveCatalog.Channel> displayedChannels,
            int index,
            String op) {
        return reorderChannel(ctx, groupName, displayedChannels, index, op, false);
    }

    static int reorderChannel(
            Context ctx,
            String groupName,
            List<LiveCatalog.Channel> displayedChannels,
            int index,
            String op,
            boolean mergedMode) {
        Map<String, List<String>> current = loadGroupOrders(ctx, mergedMode);
        Map<String, List<String>> updated =
                reorderChannelInGroup(current, groupName, displayedChannels, index, op);
        saveGroupOrders(ctx, updated, mergedMode);
        if (mergedMode && groupName != null && !groupName.trim().isEmpty()) {
            Set<String> resets = new LinkedHashSet<>(loadMergedResetGroups(ctx));
            if (ORDER_RESET.equals(op)) resets.add(groupName.trim());
            else resets.remove(groupName.trim());
            saveMergedResetGroups(ctx, resets);
        }
        if (displayedChannels == null || displayedChannels.isEmpty()) return 0;
        int last = displayedChannels.size() - 1;
        if (ORDER_UP.equals(op)) return Math.max(0, index - 1);
        if (ORDER_DOWN.equals(op)) return Math.min(last, index + 1);
        if (ORDER_TOP.equals(op)) return 0;
        if (ORDER_BOTTOM.equals(op)) return last;
        return Math.max(0, Math.min(last, index));
    }

    static boolean setGroupCustomOrderKeys(
            Context ctx, String groupName, List<String> orderedKeys) {
        return setGroupCustomOrderKeys(ctx, groupName, orderedKeys, false);
    }

    static boolean setGroupCustomOrderKeys(
            Context ctx, String groupName, List<String> orderedKeys, boolean mergedMode) {
        String gKey = groupName == null ? "" : groupName.trim();
        if (ctx == null || gKey.isEmpty() || SEARCH_GROUP_NAME.equals(gKey)) return false;
        Map<String, List<String>> current =
                new LinkedHashMap<String, List<String>>(loadGroupOrders(ctx, mergedMode));
        if (orderedKeys == null || orderedKeys.isEmpty()) {
            current.remove(gKey);
        } else {
            List<String> clean = new ArrayList<String>(orderedKeys.size());
            Set<String> seen = new LinkedHashSet<String>();
            for (String k : orderedKeys) {
                if (k != null) {
                    String t = k.trim();
                    if (!t.isEmpty() && seen.add(t)) clean.add(t);
                }
            }
            if (clean.isEmpty()) current.remove(gKey);
            else current.put(gKey, clean);
        }
        saveGroupOrders(ctx, current, mergedMode);
        if (mergedMode) {
            Set<String> resets = new LinkedHashSet<>(loadMergedResetGroups(ctx));
            if (current.containsKey(gKey)) resets.remove(gKey);
            else resets.add(gKey);
            saveMergedResetGroups(ctx, resets);
        }
        return true;
    }

    static Set<String> readStringSet(String rawJson) {
        Set<String> out = new LinkedHashSet<String>();
        if (rawJson == null || rawJson.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(rawJson);
            for (int i = 0; i < arr.length(); i++) {
                String v = arr.optString(i, "").trim();
                if (!v.isEmpty()) out.add(v);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static String serializeStringSet(Set<String> items) {
        JSONArray arr = new JSONArray();
        if (items != null) {
            for (String item : items) {
                if (item != null && !item.trim().isEmpty()) arr.put(item.trim());
            }
        }
        return arr.toString();
    }

    static boolean isFavorite(Set<String> favorites, LiveCatalog.Channel channel) {
        return LiveSession.isFavorite(favorites, channel);
    }

    static Set<String> toggleFavorite(Set<String> current, String channelName) {
        Set<String> next = new LinkedHashSet<String>();
        if (current != null) next.addAll(current);
        String key = channelFavoriteKey(channelName);
        if (!key.isEmpty()) {
            if (!next.remove(key)) next.add(key);
        }
        return next;
    }

    static Set<String> toggleFavoriteChannel(Set<String> current, LiveCatalog.Channel channel) {
        Set<String> next = new LinkedHashSet<String>();
        if (current != null) next.addAll(current);
        if (channel == null) return next;
        String exact = LiveSession.channelExactFavoriteKey(channel);
        if (LiveSession.isFavorite(next, channel)) {
            if (!exact.isEmpty()) next.remove(exact);
            for (String rawFav : channel.mergedRawFavoriteKeys) {
                if (rawFav != null && !rawFav.isEmpty()) next.remove(rawFav);
            }
            for (String legacyLineFav : channel.legacySingleLineFavoriteKeys) {
                if (legacyLineFav != null && !legacyLineFav.isEmpty()) next.remove(legacyLineFav);
            }
            String scopedMerged = LiveQualityPolicy.scopedMergedFavoriteKey(channel);
            if (!scopedMerged.isEmpty()) next.remove(scopedMerged);
            for (int guard = 0; guard < 8; guard++) {
                String matched = LiveSession.matchedFavoriteKey(next, channel);
                if (matched.isEmpty() || !next.remove(matched)) break;
            }
        } else if (!exact.isEmpty()) {
            next.add(exact);
        }
        return next;
    }

    static Set<String> toggleBlockedGroup(Set<String> current, String groupName) {
        Set<String> next = new LinkedHashSet<String>();
        if (current != null) next.addAll(current);
        String key = groupName == null ? "" : groupName.trim();
        if (!key.isEmpty() && !FAVORITES_GROUP_NAME.equals(key) && !SEARCH_GROUP_NAME.equals(key)) {
            if (!next.remove(key)) next.add(key);
        }
        return next;
    }

    static SharedPreferences channelState(MainActivity a) {
        Cms.Config cfg = a.config;
        return cfg == null || cfg.liveOwner.isEmpty()
                ? a.prefs
                : a.getSharedPreferences("cloudtv_tv_live_" + cfg.liveOwner, Context.MODE_PRIVATE);
    }

    static Set<String> loadFavorites(MainActivity a) {
        if (a == null || a.prefs == null || !LiveController.activeAccount(a, a.config))
            return Collections.emptySet();
        return readStringSet(channelState(a).getString(Prefs.LIVE_FAVORITE_CHANNELS, "[]"));
    }

    static boolean toggleFavorite(MainActivity a, LiveCatalog.Channel channel) {
        if (a == null
                || a.prefs == null
                || channel == null
                || !LiveController.activeAccount(a, a.config)) return false;
        Set<String> cur = loadFavorites(a);
        Set<String> next = toggleFavoriteChannel(cur, channel);
        channelState(a)
                .edit()
                .putString(Prefs.LIVE_FAVORITE_CHANNELS, serializeStringSet(next))
                .apply();
        return isFavorite(next, channel);
    }

    static Set<String> loadBlockedGroups(MainActivity a) {
        if (a == null || a.prefs == null) return Collections.emptySet();
        return readStringSet(a.prefs.getString(Prefs.LIVE_BLOCKED_GROUPS, "[]"));
    }

    static boolean toggleBlockedGroup(MainActivity a, String groupName) {
        if (a == null || a.prefs == null || groupName == null) return false;
        Set<String> cur = loadBlockedGroups(a);
        Set<String> next = toggleBlockedGroup(cur, groupName);
        a.prefs.edit().putString(Prefs.LIVE_BLOCKED_GROUPS, serializeStringSet(next)).apply();
        return next.contains(groupName.trim());
    }

    static void clearBlockedGroups(MainActivity a) {
        if (a == null || a.prefs == null) return;
        a.prefs.edit().putString(Prefs.LIVE_BLOCKED_GROUPS, "[]").apply();
    }

    /**
     * Applies blocked-group filtering, search filtering, custom per-group ordering, and
     * favorite-group synthesis (preserving user insertion/custom order) without mutating the
     * original cached {@link LiveCatalog.Catalog}.
     */
    static List<LiveCatalog.Group> buildDisplayGroups(
            LiveCatalog.Catalog raw,
            Set<String> favorites,
            Set<String> blockedGroups,
            String searchQuery) {
        return buildDisplayGroups(raw, favorites, blockedGroups, searchQuery, null);
    }

    static List<LiveCatalog.Group> buildDisplayGroups(
            LiveCatalog.Catalog raw,
            Set<String> favorites,
            Set<String> blockedGroups,
            String searchQuery,
            Map<String, List<String>> groupOrders) {
        return LiveSession.buildDisplayGroups(
                raw, favorites, blockedGroups, searchQuery, groupOrders);
    }

    static List<LiveCatalog.Group> buildDisplayGroups(
            LiveCatalog.Catalog raw,
            Set<String> favorites,
            Set<String> blockedGroups,
            String searchQuery,
            Map<String, List<String>> groupOrders,
            LiveEpgService.Guide guide) {
        return LiveSession.buildDisplayGroups(
                raw, favorites, blockedGroups, searchQuery, groupOrders, guide);
    }

    static LiveSession openSession(
            MainActivity a, LiveCatalog.Source source, LiveCatalog.Catalog catalog) {
        return new LiveSession(
                source,
                catalog,
                loadFavorites(a),
                loadBlockedGroups(a),
                loadGroupOrdersForCatalog(a, catalog));
    }

    static LiveSession openSessionForChannel(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Channel channel) {
        return LiveSession.forChannel(
                source,
                catalog,
                channel,
                loadFavorites(a),
                loadBlockedGroups(a),
                loadGroupOrdersForCatalog(a, catalog));
    }

    static void refreshSession(MainActivity a, LiveSession session) {
        if (a == null || session == null) return;
        session.refresh(
                loadFavorites(a),
                loadBlockedGroups(a),
                loadGroupOrdersForCatalog(a, session.catalog));
    }

    /** Resolves preferred initial live source index honoring the user's last selected source. */
    static int resolveInitialSourceIndex(List<LiveCatalog.Source> sources, String lastSourceUrl) {
        return Math.max(0, LiveCatalog.findSourceIndex(sources, lastSourceUrl));
    }

    /** Computes EPG current programme progress in [0f, 1f], or -1f when unavailable. */
    static float computeEpgProgress(long startMs, long stopMs, long nowMs) {
        if (startMs <= 0L || stopMs <= startMs || nowMs < startMs) return -1f;
        float ratio = (float) (nowMs - startMs) / (float) (stopMs - startMs);
        return Math.max(0f, Math.min(1f, ratio));
    }

    /** Extracts crisp 2–4 char channel badge monogram when a channel has no tvg-logo. */
    static String channelMonogram(String channelName) {
        if (channelName == null) return "TV";
        String clean = channelName.trim();
        if (clean.isEmpty()) return "TV";
        String upper = clean.toUpperCase(Locale.ROOT);
        if (upper.startsWith("CCTV")) {
            StringBuilder digits = new StringBuilder();
            for (int i = 4; i < upper.length() && digits.length() < 2; i++) {
                char c = upper.charAt(i);
                if (c >= '0' && c <= '9') digits.append(c);
                else if (c == '+') {
                    digits.append('+');
                    break;
                } else if (digits.length() > 0) {
                    break;
                }
            }
            return digits.length() > 0 ? "C" + digits : "CCTV";
        }
        StringBuilder compact = new StringBuilder();
        for (int i = 0; i < clean.length() && compact.length() < 2; i++) {
            char c = clean.charAt(i);
            if (!Character.isWhitespace(c) && c != '-' && c != '_' && c != '[' && c != '【') {
                compact.append(c);
            }
        }
        return compact.length() > 0 ? compact.toString().toUpperCase(Locale.ROOT) : "TV";
    }
}
