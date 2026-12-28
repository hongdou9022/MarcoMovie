// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Dedicated Android TV store for netdisk drive priority ordering and pan-search source ordering.
 *
 * <p>Stored in its own private SharedPreferences file ({@value #PREF_FILE}) so {@link Prefs#KEYS}
 * remains strictly invariant at 46 keys.
 */
final class TvNetdiskOrderStore {
    static final String PREF_FILE = "tv_netdisk_order_v1";
    static final String KEY_DRIVE_PRIORITY = "drive_priority_order";
    static final String KEY_PAN_SEARCH_ORDER = "pan_search_source_order";

    static final class DriveSpec {
        final String key;
        final String label;
        final String shortLabel;

        DriveSpec(String key, String label, String shortLabel) {
            this.key = key;
            this.label = label;
            this.shortLabel = shortLabel;
        }
    }

    static final List<DriveSpec> DEFAULT_DRIVES =
            Collections.unmodifiableList(
                    Arrays.asList(
                            new DriveSpec("quark", "夸克网盘", "夸克"),
                            new DriveSpec("uc", "UC 网盘", "UC"),
                            new DriveSpec("baidu", "百度网盘", "百度"),
                            new DriveSpec("ali", "阿里云盘", "阿里"),
                            new DriveSpec("115", "115 网盘", "115"),
                            new DriveSpec("189", "天翼云盘", "天翼"),
                            new DriveSpec("123", "123 云盘", "123"),
                            new DriveSpec("thunder", "迅雷云盘", "迅雷"),
                            new DriveSpec("139", "移动云盘", "移动"),
                            new DriveSpec("pikpak", "PikPak", "PikPak")));

    private static final Map<String, DriveSpec> SPEC_BY_KEY;

    static {
        Map<String, DriveSpec> m = new LinkedHashMap<>();
        for (DriveSpec spec : DEFAULT_DRIVES) {
            m.put(spec.key, spec);
        }
        SPEC_BY_KEY = Collections.unmodifiableMap(m);
    }

    private TvNetdiskOrderStore() {}

    static List<String> defaultDriveKeys() {
        List<String> out = new ArrayList<>(DEFAULT_DRIVES.size());
        for (DriveSpec spec : DEFAULT_DRIVES) out.add(spec.key);
        return out;
    }

    static DriveSpec specOf(String key) {
        if (key == null) return null;
        return SPEC_BY_KEY.get(key.trim().toLowerCase(Locale.ROOT));
    }

    /** Normalizes any arbitrary key list into a full, duplicate-free canonical drive order. */
    static List<String> normalizeDriveOrder(List<String> requested) {
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        if (requested != null) {
            for (String raw : requested) {
                if (raw == null) continue;
                String k = raw.trim().toLowerCase(Locale.ROOT);
                if (SPEC_BY_KEY.containsKey(k)) {
                    ordered.add(k);
                }
            }
        }
        for (DriveSpec spec : DEFAULT_DRIVES) {
            ordered.add(spec.key);
        }
        return new ArrayList<>(ordered);
    }

    static List<String> parseDriveOrderJson(String rawJson) {
        List<String> parsed = new ArrayList<>();
        if (rawJson != null && !rawJson.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(rawJson);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim();
                    if (!s.isEmpty()) parsed.add(s);
                }
            } catch (Throwable ignored) {
            }
        }
        return normalizeDriveOrder(parsed);
    }

    static String encodeKeyList(List<String> keys) {
        JSONArray arr = new JSONArray();
        if (keys != null) {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (String k : keys) {
                if (k == null) continue;
                String trimmed = k.trim();
                if (!trimmed.isEmpty() && seen.add(trimmed)) {
                    arr.put(trimmed);
                }
            }
        }
        return arr.toString();
    }

    static List<String> loadDriveOrder(Context ctx) {
        if (ctx == null) return defaultDriveKeys();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            return parseDriveOrderJson(sp.getString(KEY_DRIVE_PRIORITY, ""));
        } catch (Throwable ignored) {
            return defaultDriveKeys();
        }
    }

    static boolean hasCustomDriveOrder(Context ctx) {
        if (ctx == null) return false;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_DRIVE_PRIORITY, "");
            if (raw == null || raw.trim().isEmpty()) return false;
            return !parseDriveOrderJson(raw).equals(defaultDriveKeys());
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void saveDriveOrder(Context ctx, List<String> order) {
        if (ctx == null) return;
        try {
            List<String> normalized = normalizeDriveOrder(order);
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_DRIVE_PRIORITY, encodeKeyList(normalized)).apply();
        } catch (Throwable ignored) {
        }
    }

    static void resetDriveOrder(Context ctx) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit().remove(KEY_DRIVE_PRIORITY).apply();
        } catch (Throwable ignored) {
        }
    }

    static JSONArray driveOrderToJson(Context ctx) {
        return driveOrderToJson(loadDriveOrder(ctx));
    }

    static JSONArray driveOrderToJson(List<String> order) {
        JSONArray arr = new JSONArray();
        for (String key : normalizeDriveOrder(order)) {
            DriveSpec spec = SPEC_BY_KEY.get(key);
            if (spec == null) continue;
            try {
                arr.put(
                        new JSONObject()
                                .put("key", spec.key)
                                .put("label", spec.label)
                                .put("shortLabel", spec.shortLabel));
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    static String driveSummary(Context ctx, int maxShown) {
        List<String> keys = loadDriveOrder(ctx);
        int limit = maxShown <= 0 ? keys.size() : Math.min(maxShown, keys.size());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < limit; i++) {
            DriveSpec spec = SPEC_BY_KEY.get(keys.get(i));
            if (spec == null) continue;
            if (sb.length() > 0) sb.append(" > ");
            sb.append(spec.shortLabel);
        }
        if (limit < keys.size()) sb.append(" …");
        return sb.toString();
    }

    /** Detects canonical drive key from a driveType, playFrom line name, or share URL. */
    static String detectDriveKey(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("quark") || lower.contains("夸克") || lower.contains("夸父")) return "quark";
        if (lower.contains("uc.cn")
                || lower.equals("uc")
                || lower.startsWith("uc")
                || lower.contains("uc网盘")
                || lower.contains("uc盘")
                || lower.contains("优汐")
                || lower.contains("优盘")) return "uc";
        if (lower.contains("baidu") || lower.contains("百度") || lower.contains("嘟嘟")) return "baidu";
        if (lower.contains("aliyun")
                || lower.contains("alipan")
                || lower.equals("ali")
                || lower.contains("阿里")
                || lower.contains("阿狸")) return "ali";
        if (lower.contains("115") || lower.contains("anxia")) return "115";
        if (lower.contains("189") || lower.contains("天翼") || lower.contains("tianyi")) return "189";
        if (lower.contains("123pan")
                || lower.contains("123684")
                || lower.contains("123865")
                || lower.contains("123912")
                || lower.contains("123云盘")
                || lower.contains("123网盘")
                || lower.equals("123")) return "123";
        if (lower.contains("xunlei") || lower.contains("thunder") || lower.contains("迅雷"))
            return "thunder";
        if (lower.contains("139")
                || lower.contains("移动云盘")
                || lower.contains("移动网盘")
                || lower.contains("ydyun")) return "139";
        if (lower.contains("pikpak")) return "pikpak";
        return "";
    }

    /**
     * Returns priority index (0 = highest) for a drive key / label / URL, or {@link
     * Integer#MAX_VALUE} when the text does not represent a known cloud drive.
     */
    static int priorityRank(List<String> driveOrder, String raw) {
        String key = detectDriveKey(raw);
        if (key.isEmpty() || driveOrder == null) return Integer.MAX_VALUE;
        int idx = driveOrder.indexOf(key);
        return idx >= 0 ? idx : Integer.MAX_VALUE;
    }

    /**
     * Reorders netdisk play lines in-place according to the user's configured drive priority order
     * while preserving non-netdisk lines in their original positions.
     */
    static void sortVideoLinesByDrivePriority(Context ctx, List<Cms.Line> lines) {
        if (ctx == null || lines == null || lines.size() <= 1 || !hasCustomDriveOrder(ctx)) return;
        final List<String> order = loadDriveOrder(ctx);
        List<Integer> slots = new ArrayList<>();
        List<Cms.Line> netdiskLines = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Cms.Line line = lines.get(i);
            if (line == null) continue;
            String probe = line.name == null ? "" : line.name;
            if (line.episodes != null && !line.episodes.isEmpty() && line.episodes.get(0) != null) {
                probe = probe + " " + line.episodes.get(0).url;
            }
            if (priorityRank(order, probe) != Integer.MAX_VALUE) {
                slots.add(i);
                netdiskLines.add(line);
            }
        }
        if (netdiskLines.size() <= 1) return;
        final Map<Cms.Line, Integer> origPos = new HashMap<>(netdiskLines.size() * 2);
        for (int i = 0; i < netdiskLines.size(); i++) origPos.put(netdiskLines.get(i), i);
        Collections.sort(
                netdiskLines,
                (a, b) -> {
                    String pa = a.name == null ? "" : a.name;
                    if (a.episodes != null && !a.episodes.isEmpty() && a.episodes.get(0) != null) {
                        pa = pa + " " + a.episodes.get(0).url;
                    }
                    String pb = b.name == null ? "" : b.name;
                    if (b.episodes != null && !b.episodes.isEmpty() && b.episodes.get(0) != null) {
                        pb = pb + " " + b.episodes.get(0).url;
                    }
                    int ra = priorityRank(order, pa);
                    int rb = priorityRank(order, pb);
                    if (ra != rb) return Integer.compare(ra, rb);
                    return Integer.compare(origPos.get(a), origPos.get(b));
                });
        for (int i = 0; i < slots.size(); i++) {
            lines.set(slots.get(i), netdiskLines.get(i));
        }
    }

    // ==================== Pan-Search Source Order ====================

    static List<String> parseKeyListJson(String rawJson) {
        List<String> out = new ArrayList<>();
        if (rawJson == null || rawJson.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(rawJson);
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                String k = arr.optString(i, "").trim();
                if (!k.isEmpty() && seen.add(k)) out.add(k);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static List<String> loadPanSearchOrder(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            return parseKeyListJson(sp.getString(KEY_PAN_SEARCH_ORDER, ""));
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    static void savePanSearchOrder(Context ctx, List<String> siteKeys) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            if (siteKeys == null || siteKeys.isEmpty()) {
                sp.edit().remove(KEY_PAN_SEARCH_ORDER).apply();
            } else {
                sp.edit().putString(KEY_PAN_SEARCH_ORDER, encodeKeyList(siteKeys)).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    static void resetPanSearchOrder(Context ctx) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit().remove(KEY_PAN_SEARCH_ORDER).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Reorders {@code candidates} according to {@code savedOrder}, placing ordered keys first and
     * preserving the original relative order of any newly added or unlisted candidates.
     */
    static List<Cms.Site> applyPanSearchOrder(List<Cms.Site> candidates, List<String> savedOrder) {
        if (candidates == null
                || candidates.size() <= 1
                || savedOrder == null
                || savedOrder.isEmpty()) {
            return candidates == null ? Collections.emptyList() : new ArrayList<>(candidates);
        }
        final Map<String, Integer> rank = new HashMap<>(savedOrder.size() * 2);
        for (int i = 0; i < savedOrder.size(); i++) {
            rank.put(savedOrder.get(i), i);
        }
        final Map<Cms.Site, Integer> origIndex = new HashMap<>(candidates.size() * 2);
        List<Cms.Site> sorted = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            Cms.Site s = candidates.get(i);
            if (s == null) continue;
            origIndex.put(s, i);
            sorted.add(s);
        }
        Collections.sort(
                sorted,
                (a, b) -> {
                    Integer ra = a.key == null ? null : rank.get(a.key);
                    Integer rb = b.key == null ? null : rank.get(b.key);
                    int va = ra == null ? Integer.MAX_VALUE : ra;
                    int vb = rb == null ? Integer.MAX_VALUE : rb;
                    if (va != vb) return Integer.compare(va, vb);
                    return Integer.compare(origIndex.get(a), origIndex.get(b));
                });
        return sorted;
    }
}
