package com.pilipala.marcomovie;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Persistent TV custom search-group store. Allows users to pick arbitrary site lines from all
 * configured subscriptions into named groups (stored by deterministic stable site keys so
 * subscription edits/reorders never break membership) and scope TV search strictly to a selected
 * group.
 *
 * <p>Persisted inside {@code <configStore.directory>/subscriptions/tv_search_groups_v1.json} so
 * privacy spaces stay isolated and {@link Prefs#KEYS} stays untouched.
 */
final class TvSearchGroupStore {
    static final int SCHEMA_VERSION = 1;
    static final String STATE_FILENAME = "tv_search_groups_v1.json";
    static final String CUSTOM_GROUP_PREFIX = "custom:";
    static final int MAX_GROUPS = 32;
    static final int MAX_NAME_LEN = 24;

    private static final Object LOCK = new Object();

    static final class SearchGroup {
        final String id;
        String name;
        final LinkedHashSet<String> siteKeys = new LinkedHashSet<>();
        long updatedAt;

        SearchGroup(String id, String name, Collection<String> keys, long updatedAt) {
            this.id = id == null ? "" : id.trim();
            this.name = sanitizeName(name);
            if (keys != null) {
                for (String k : keys) {
                    if (k != null && !k.trim().isEmpty()) {
                        this.siteKeys.add(k.trim());
                    }
                }
            }
            this.updatedAt = updatedAt;
        }

        String scopeToken() {
            return CUSTOM_GROUP_PREFIX + id;
        }

        SearchGroup copy() {
            return new SearchGroup(id, name, siteKeys, updatedAt);
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("id", id);
            obj.put("name", name);
            obj.put("updatedAt", updatedAt);
            JSONArray arr = new JSONArray();
            for (String k : siteKeys) arr.put(k);
            obj.put("siteKeys", arr);
            return obj;
        }

        static SearchGroup fromJson(JSONObject obj) {
            if (obj == null) return null;
            String id = obj.optString("id", "").trim();
            String name = sanitizeName(obj.optString("name", ""));
            if (id.isEmpty() || name.isEmpty()) return null;
            List<String> keys = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("siteKeys");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String k = arr.optString(i, "").trim();
                    if (!k.isEmpty()) keys.add(k);
                }
            }
            long ts = obj.optLong("updatedAt", 0L);
            return new SearchGroup(id, name, keys, ts);
        }
    }

    static final class State {
        int version = SCHEMA_VERSION;
        String activeScope = "";
        final List<SearchGroup> groups = new ArrayList<>();

        State copy() {
            State out = new State();
            out.version = this.version;
            out.activeScope = this.activeScope == null ? "" : this.activeScope;
            for (SearchGroup g : this.groups) {
                if (g != null) out.groups.add(g.copy());
            }
            return out;
        }

        SearchGroup findById(String id) {
            if (id == null || id.trim().isEmpty()) return null;
            String target = id.trim();
            for (SearchGroup g : groups) {
                if (g != null && target.equals(g.id)) return g;
            }
            return null;
        }

        SearchGroup findByScope(String scope) {
            if (!isCustomGroupScope(scope)) return null;
            return findById(extractCustomGroupId(scope));
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("version", SCHEMA_VERSION);
            obj.put("activeScope", activeScope == null ? "" : activeScope);
            JSONArray arr = new JSONArray();
            for (SearchGroup g : groups) {
                if (g != null && !g.id.isEmpty() && !g.name.isEmpty()) {
                    arr.put(g.toJson());
                }
            }
            obj.put("groups", arr);
            return obj;
        }

        static State fromJson(JSONObject obj) {
            State s = new State();
            if (obj == null) return s;
            s.version = obj.optInt("version", SCHEMA_VERSION);
            s.activeScope = obj.optString("activeScope", "").trim();
            JSONArray arr = obj.optJSONArray("groups");
            Set<String> seenIds = new LinkedHashSet<>();
            if (arr != null) {
                for (int i = 0; i < arr.length() && s.groups.size() < MAX_GROUPS; i++) {
                    SearchGroup g = SearchGroup.fromJson(arr.optJSONObject(i));
                    if (g != null && seenIds.add(g.id)) {
                        s.groups.add(g);
                    }
                }
            }
            if (isCustomGroupScope(s.activeScope) && s.findByScope(s.activeScope) == null) {
                s.activeScope = "";
            }
            return s;
        }
    }

    private TvSearchGroupStore() {}

    static boolean isCustomGroupScope(String scope) {
        return scope != null
                && scope.startsWith(CUSTOM_GROUP_PREFIX)
                && scope.length() > CUSTOM_GROUP_PREFIX.length();
    }

    static String extractCustomGroupId(String scope) {
        return isCustomGroupScope(scope)
                ? scope.substring(CUSTOM_GROUP_PREFIX.length()).trim()
                : "";
    }

    static String scopeTokenForGroupId(String groupId) {
        if (groupId == null || groupId.trim().isEmpty()) return "";
        return CUSTOM_GROUP_PREFIX + groupId.trim();
    }

    static String sanitizeName(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s{2,}", " ").trim();
        if (s.length() > MAX_NAME_LEN) {
            s = s.substring(0, MAX_NAME_LEN).trim();
        }
        return s;
    }

    static File stateDirForActivity(MainActivity a) {
        if (a == null) return null;
        if (a.configStore != null && a.configStore.directory != null) {
            return a.configStore.directory;
        }
        return a.getFilesDir();
    }

    static File stateFile(File configDir) {
        if (configDir == null) return null;
        return new File(new File(configDir, "subscriptions"), STATE_FILENAME);
    }

    static State load(MainActivity a) {
        return load(stateDirForActivity(a));
    }

    static State load(File configDir) {
        synchronized (LOCK) {
            File f = stateFile(configDir);
            if (f == null || !f.isFile() || f.length() <= 0L || f.length() > 2 * 1024 * 1024L) {
                return new State();
            }
            try (FileInputStream fis = new FileInputStream(f);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = fis.read(buf)) >= 0) {
                    if (n > 0) bos.write(buf, 0, n);
                }
                String raw = new String(bos.toByteArray(), StandardCharsets.UTF_8).trim();
                if (!raw.startsWith("{")) return new State();
                return State.fromJson(new JSONObject(raw));
            } catch (Throwable err) {
                AppLog.w("TvSearchGroupStore", "Failed to load search groups", err);
                return new State();
            }
        }
    }

    static boolean save(MainActivity a, State state) {
        return save(stateDirForActivity(a), state);
    }

    static boolean save(File configDir, State state) {
        if (configDir == null || state == null) return false;
        synchronized (LOCK) {
            File target = stateFile(configDir);
            if (target == null) return false;
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return false;
            }
            File tmp = new File(parent, STATE_FILENAME + ".tmp");
            try {
                byte[] bytes = state.toJson().toString().getBytes(StandardCharsets.UTF_8);
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(bytes);
                    fos.flush();
                    try {
                        fos.getFD().sync();
                    } catch (Throwable ignored) {
                    }
                }
                if (target.exists() && !target.delete()) {
                    // On Windows / locked files fallback to direct overwrite
                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        fos.write(bytes);
                        fos.flush();
                    }
                    tmp.delete();
                    return true;
                }
                if (!tmp.renameTo(target)) {
                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        fos.write(bytes);
                        fos.flush();
                    }
                    tmp.delete();
                }
                return true;
            } catch (Throwable err) {
                tmp.delete();
                AppLog.w("TvSearchGroupStore", "Failed to save search groups", err);
                return false;
            }
        }
    }

    static String activeScope(MainActivity a) {
        return activeScope(stateDirForActivity(a));
    }

    static String activeScope(File configDir) {
        State s = load(configDir);
        return s.activeScope == null ? "" : s.activeScope;
    }

    static boolean setActiveScope(MainActivity a, String scope) {
        return setActiveScope(stateDirForActivity(a), scope);
    }

    static boolean setActiveScope(File configDir, String scope) {
        synchronized (LOCK) {
            State s = load(configDir);
            String clean = scope == null ? "" : scope.trim();
            if (isCustomGroupScope(clean) && s.findByScope(clean) == null) {
                clean = "";
            }
            if (clean.equals(s.activeScope)) return true;
            s.activeScope = clean;
            return save(configDir, s);
        }
    }

    static SearchGroup createGroup(MainActivity a, String name, Collection<String> siteKeys) {
        return createGroup(stateDirForActivity(a), name, siteKeys);
    }

    static SearchGroup createGroup(File configDir, String name, Collection<String> siteKeys) {
        String cleanName = sanitizeName(name);
        if (cleanName.isEmpty()) return null;
        synchronized (LOCK) {
            State s = load(configDir);
            if (s.groups.size() >= MAX_GROUPS) return null;
            for (SearchGroup g : s.groups) {
                if (g.name.equalsIgnoreCase(cleanName)) {
                    return null;
                }
            }
            String id = "grp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            SearchGroup created =
                    new SearchGroup(id, cleanName, siteKeys, System.currentTimeMillis());
            s.groups.add(created);
            return save(configDir, s) ? created.copy() : null;
        }
    }

    static boolean renameGroup(MainActivity a, String groupId, String newName) {
        return renameGroup(stateDirForActivity(a), groupId, newName);
    }

    static boolean renameGroup(File configDir, String groupId, String newName) {
        String cleanName = sanitizeName(newName);
        if (groupId == null || groupId.trim().isEmpty() || cleanName.isEmpty()) return false;
        synchronized (LOCK) {
            State s = load(configDir);
            SearchGroup target = s.findById(groupId);
            if (target == null) return false;
            for (SearchGroup g : s.groups) {
                if (g != target && g.name.equalsIgnoreCase(cleanName)) {
                    return false;
                }
            }
            target.name = cleanName;
            target.updatedAt = System.currentTimeMillis();
            return save(configDir, s);
        }
    }

    static boolean deleteGroup(MainActivity a, String groupId) {
        return deleteGroup(stateDirForActivity(a), groupId);
    }

    static boolean deleteGroup(File configDir, String groupId) {
        if (groupId == null || groupId.trim().isEmpty()) return false;
        synchronized (LOCK) {
            State s = load(configDir);
            SearchGroup target = s.findById(groupId);
            if (target == null) return false;
            s.groups.remove(target);
            if (target.scopeToken().equals(s.activeScope)) {
                s.activeScope = "";
            }
            return save(configDir, s);
        }
    }

    static boolean setGroupMembers(MainActivity a, String groupId, Collection<String> siteKeys) {
        return setGroupMembers(stateDirForActivity(a), groupId, siteKeys);
    }

    static boolean setGroupMembers(File configDir, String groupId, Collection<String> siteKeys) {
        if (groupId == null || groupId.trim().isEmpty()) return false;
        synchronized (LOCK) {
            State s = load(configDir);
            SearchGroup target = s.findById(groupId);
            if (target == null) return false;
            target.siteKeys.clear();
            if (siteKeys != null) {
                for (String k : siteKeys) {
                    if (k != null && !k.trim().isEmpty()) {
                        target.siteKeys.add(k.trim());
                    }
                }
            }
            target.updatedAt = System.currentTimeMillis();
            return save(configDir, s);
        }
    }

    static boolean reorderGroups(MainActivity a, List<String> orderedIds) {
        return reorderGroups(stateDirForActivity(a), orderedIds);
    }

    static boolean reorderGroups(File configDir, List<String> orderedIds) {
        if (orderedIds == null || orderedIds.isEmpty()) return false;
        synchronized (LOCK) {
            State s = load(configDir);
            if (s.groups.size() <= 1) return true;
            Map<String, SearchGroup> byId = new LinkedHashMap<>();
            for (SearchGroup g : s.groups) byId.put(g.id, g);
            List<SearchGroup> reordered = new ArrayList<>(s.groups.size());
            Set<String> placed = new LinkedHashSet<>();
            for (String id : orderedIds) {
                if (id == null) continue;
                SearchGroup g = byId.get(id.trim());
                if (g != null && placed.add(g.id)) {
                    reordered.add(g);
                }
            }
            for (SearchGroup g : s.groups) {
                if (placed.add(g.id)) reordered.add(g);
            }
            s.groups.clear();
            s.groups.addAll(reordered);
            return save(configDir, s);
        }
    }

    static boolean moveGroup(MainActivity a, String groupId, int delta) {
        return moveGroup(stateDirForActivity(a), groupId, delta);
    }

    static boolean moveGroup(File configDir, String groupId, int delta) {
        if (groupId == null || delta == 0) return false;
        synchronized (LOCK) {
            State s = load(configDir);
            int idx = -1;
            for (int i = 0; i < s.groups.size(); i++) {
                if (groupId.trim().equals(s.groups.get(i).id)) {
                    idx = i;
                    break;
                }
            }
            int next = idx + delta;
            if (idx < 0 || next < 0 || next >= s.groups.size()) return false;
            SearchGroup item = s.groups.remove(idx);
            s.groups.add(next, item);
            return save(configDir, s);
        }
    }

    static String stripStableSuffix(String key) {
        if (key == null) return "";
        String t = key.trim();
        int sep = t.lastIndexOf("::");
        if (sep > 0 && sep + 10 == t.length()) {
            boolean hex = true;
            for (int i = sep + 2; i < t.length(); i++) {
                char c = t.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                    hex = false;
                    break;
                }
            }
            if (hex) return t.substring(0, sep);
        }
        return t;
    }

    static boolean siteMatchesGroup(Cms.Site site, SearchGroup group) {
        if (site == null || group == null || group.siteKeys.isEmpty()) return false;
        String key = site.key == null ? "" : site.key.trim();
        String sid = site.siteId() == null ? "" : site.siteId().trim();
        if (!key.isEmpty() && group.siteKeys.contains(key)) return true;
        if (!sid.isEmpty() && group.siteKeys.contains(sid)) return true;
        return false;
    }

    /**
     * Strictly filters {@code availableSites} to members of {@code group}. First matches exact
     * stable keys ({@code rawKey::shortSubId}) or exact raw keys; for any stored stable key whose
     * subscription ID changed after re-import, falls back to matching its raw key prefix if no
     * exact match for that key existed. NEVER falls back to all sites when empty.
     */
    static List<Cms.Site> filterSitesForCustomGroup(
            List<Cms.Site> availableSites, SearchGroup group) {
        if (availableSites == null
                || availableSites.isEmpty()
                || group == null
                || group.siteKeys.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> matchedKeys = new LinkedHashSet<>();
        List<Cms.Site> out = new ArrayList<>();
        Set<String> exactHitStoredKeys = new LinkedHashSet<>();
        for (Cms.Site site : availableSites) {
            if (site == null) continue;
            String key = site.key == null ? "" : site.key.trim();
            String sid = site.siteId() == null ? "" : site.siteId().trim();
            boolean hit = false;
            if (!key.isEmpty() && group.siteKeys.contains(key)) {
                exactHitStoredKeys.add(key);
                hit = true;
            } else if (!sid.isEmpty() && group.siteKeys.contains(sid)) {
                exactHitStoredKeys.add(sid);
                hit = true;
            }
            if (hit && matchedKeys.add(key.isEmpty() ? sid : key)) {
                out.add(site);
            }
        }
        // Fallback match by stripped raw key ONLY for stored keys that had no exact match
        // (e.g., user deleted & re-imported the same subscription under a new subId).
        Set<String> unmatchedRawPrefixes = new LinkedHashSet<>();
        for (String stored : group.siteKeys) {
            if (!exactHitStoredKeys.contains(stored)) {
                String raw = stripStableSuffix(stored);
                if (!raw.isEmpty()) unmatchedRawPrefixes.add(raw);
            }
        }
        if (!unmatchedRawPrefixes.isEmpty()) {
            for (Cms.Site site : availableSites) {
                if (site == null) continue;
                String key = site.key == null ? "" : site.key.trim();
                String sid = site.siteId() == null ? "" : site.siteId().trim();
                String dedupe = key.isEmpty() ? sid : key;
                if (matchedKeys.contains(dedupe)) continue;
                String rawOfSite = stripStableSuffix(!sid.isEmpty() ? sid : key);
                if (!rawOfSite.isEmpty() && unmatchedRawPrefixes.contains(rawOfSite)) {
                    matchedKeys.add(dedupe);
                    out.add(site);
                }
            }
        }
        return out;
    }

    /**
     * Unified scope filter supporting:
     *
     * <ul>
     *   <li>{@code ""} -> all available sites
     *   <li>{@code "custom:<id>"} -> STRICT custom search group membership (never falls back to all
     *       sites if 0 members are currently active)
     *   <li>plain group name -> STRICT {@link SourcePicker#siteGroup(Cms.Site)} match (never falls
     *       back to all sites if 0 members match)
     * </ul>
     */
    static List<Cms.Site> filterSitesByScope(
            State state, List<Cms.Site> availableSites, String scope) {
        if (availableSites == null || availableSites.isEmpty()) return Collections.emptyList();
        if (scope == null || scope.trim().isEmpty()) return new ArrayList<>(availableSites);
        String target = scope.trim();
        if (GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(target)) {
            return new ArrayList<>(availableSites);
        }
        if (isCustomGroupScope(target)) {
            SearchGroup group = state == null ? null : state.findByScope(target);
            if (group == null) return Collections.emptyList();
            return filterSitesForCustomGroup(availableSites, group);
        }
        List<Cms.Site> filtered = new ArrayList<>();
        for (Cms.Site site : availableSites) {
            if (site == null) continue;
            if (target.equals(SourcePicker.siteGroup(site))) filtered.add(site);
        }
        return filtered;
    }

    /**
     * Authoritative app-wide search-group isolation filter applied across every multi-source search
     * entry point (Home curated recommendation matching, Detail background aggregation, In-Player
     * route/source switching, Watch History cross-source failover, and mobile/TV global search).
     */
    static List<Cms.Site> isolateSitesForActiveScope(
            MainActivity a, List<Cms.Site> availableSites) {
        if (availableSites == null || availableSites.isEmpty()) return Collections.emptyList();
        if (a == null) return new ArrayList<>(availableSites);
        State state = load(a);
        String scope = state != null && state.activeScope != null ? state.activeScope.trim() : "";
        if (scope.isEmpty() || GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(scope)) {
            return new ArrayList<>(availableSites);
        }
        if (isCustomGroupScope(scope) && (state == null || state.findByScope(scope) == null)) {
            // Deleted custom group: auto-heal persisted scope back to all sites.
            setActiveScope(a, "");
            return new ArrayList<>(availableSites);
        }
        return filterSitesByScope(state, availableSites, scope);
    }

    static String formatActiveScopeBadge(MainActivity a) {
        if (a == null) return "";
        State state = load(a);
        String scope = state != null && state.activeScope != null ? state.activeScope.trim() : "";
        if (scope.isEmpty() || GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(scope)) {
            return "";
        }
        return formatScopeLabel(state, scope);
    }

    static int countActiveMembers(List<Cms.Site> availableSites, SearchGroup group) {
        return filterSitesForCustomGroup(availableSites, group).size();
    }

    static String formatScopeLabel(State state, String scope) {
        if (scope == null || scope.trim().isEmpty()) return "全部分组";
        String target = scope.trim();
        if (GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(target)) {
            return "全部子仓";
        }
        if (isCustomGroupScope(target)) {
            SearchGroup g = state == null ? null : state.findByScope(target);
            return g != null ? ("分组：" + g.name) : "全部分组";
        }
        return "分组：" + target;
    }

    static String summaryText(MainActivity a) {
        State s = load(a);
        int count = s.groups.size();
        String scopeDesc = "全部分组";
        if (isCustomGroupScope(s.activeScope)) {
            SearchGroup g = s.findByScope(s.activeScope);
            if (g != null) scopeDesc = "分组「" + g.name + "」";
        } else if (s.activeScope != null
                && !s.activeScope.isEmpty()
                && !GlobalSearchScreen.SEARCH_SCOPE_ALL_DEPOTS.equals(s.activeScope)) {
            scopeDesc = "源分组「" + s.activeScope + "」";
        }
        if (count == 0) {
            return "未建自定义分组 · 可把常用线路归组，搜索时仅在该分组拉取资源";
        }
        return "已建 " + count + " 个分组 · 当前搜索：" + scopeDesc;
    }

    static JSONObject exportJson(File configDir) {
        try {
            State s = load(configDir);
            if (s.groups.isEmpty() && (s.activeScope == null || s.activeScope.isEmpty())) {
                return null;
            }
            return s.toJson();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean importJson(File configDir, JSONObject obj) {
        if (configDir == null || obj == null) return false;
        try {
            State parsed = State.fromJson(obj);
            return save(configDir, parsed);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static JSONObject buildAdminStateJson(MainActivity a, List<Cms.Site> availableSites)
            throws JSONException {
        State state = load(a);
        JSONObject out = new JSONObject();
        out.put("activeScope", state.activeScope == null ? "" : state.activeScope);
        JSONArray arr = new JSONArray();
        for (SearchGroup g : state.groups) {
            JSONObject item = g.toJson();
            item.put("scopeToken", g.scopeToken());
            item.put("activeCount", countActiveMembers(availableSites, g));
            item.put("totalCount", g.siteKeys.size());
            item.put("active", g.scopeToken().equals(state.activeScope));
            arr.put(item);
        }
        out.put("groups", arr);
        return out;
    }
}
