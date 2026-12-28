// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/**
 * Multi-style media specification badge pack engine, vector plaque renderer, and compatible
 * external pack importer (JSON manifest, ZIP archive, or static HTML badge gallery) for Android
 * Mobile.
 */
final class MobileMediaBadgePacks {
    static final String PACK_MONO_PURE = "builtin:mono_pure";
    static final String PACK_CINEMA_PRISM = "builtin:cinema_prism";
    static final String PACK_IMAX_CELLULOID = "builtin:imax_celluloid";
    static final String PACK_AURORA_GLASS = "builtin:aurora_glass";
    static final String PACK_TITANIUM_BLADE = "builtin:titanium_blade";
    static final String DEFAULT_PACK_ID = PACK_MONO_PURE;
    static final String BUNDLED_MONO_ASSET_ROOT = "media_badges/mono_160";

    static final int MAX_ZIP_ENTRIES = 2000;
    static final long MAX_ZIP_TOTAL_BYTES = 24L * 1024L * 1024L;
    static final long MAX_ICON_BYTES = 2L * 1024L * 1024L;
    static final int MAX_REMOTE_ICON_DOWNLOADS = 180;
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 15000;

    static final int GLYPH_NONE = 0;
    static final int GLYPH_DUAL_LENS = 1;
    static final int GLYPH_STARBURST = 2;
    static final int GLYPH_OPTICAL_DISC = 3;
    static final int GLYPH_WAVE_BARS = 4;
    static final int GLYPH_CHIP_BOX = 5;
    static final int GLYPH_ATMOS_ARC = 6;
    static final int GLYPH_PLAY_DOT = 7;

    static final class BuiltinPackMeta {
        final String id;
        final String name;
        final String subtitle;
        final String tag;

        BuiltinPackMeta(String id, String name, String subtitle, String tag) {
            this.id = id;
            this.name = name;
            this.subtitle = subtitle;
            this.tag = tag;
        }
    }

    static final class BadgeSpec {
        final String id;
        final String group;
        final String primaryText;
        final String secondaryText;
        final int glyph;
        final int accentArgb;
        final boolean framedBox;
        final boolean secondaryPriority;

        BadgeSpec(
                String id,
                String group,
                String primaryText,
                String secondaryText,
                int glyph,
                int accentArgb,
                boolean framedBox,
                boolean secondaryPriority) {
            this.id = id;
            this.group = group;
            this.primaryText = primaryText;
            this.secondaryText = secondaryText;
            this.glyph = glyph;
            this.accentArgb = accentArgb;
            this.framedBox = framedBox;
            this.secondaryPriority = secondaryPriority;
        }
    }

    static final class ParsedBadgeAsset {
        final String key;
        final String canonicalId;
        final String group;
        final String label;
        final String sourceRef; // remote URL, data URI, or relative file path

        ParsedBadgeAsset(
                String key, String canonicalId, String group, String label, String sourceRef) {
            this.key = key;
            this.canonicalId = canonicalId;
            this.group = group;
            this.label = label;
            this.sourceRef = sourceRef;
        }
    }

    static final class ParsedManifest {
        final String name;
        final String linkedPackUrl;
        final List<ParsedBadgeAsset> items;

        ParsedManifest(String name, String linkedPackUrl, List<ParsedBadgeAsset> items) {
            this.name = name;
            this.linkedPackUrl = linkedPackUrl;
            this.items = items == null ? Collections.<ParsedBadgeAsset>emptyList() : items;
        }

        int groupCount() {
            Set<String> groups = new LinkedHashSet<>();
            for (ParsedBadgeAsset item : items) {
                if (item != null && item.group != null && !item.group.isEmpty()) {
                    groups.add(item.group);
                }
            }
            return Math.max(items.isEmpty() ? 0 : 1, groups.size());
        }
    }

    static final class ImportedPack {
        final String id;
        final String name;
        final String sourceUrl;
        final int badgeCount;
        final int groupCount;
        final long updatedAtMs;
        final String localDirName;

        ImportedPack(
                String id,
                String name,
                String sourceUrl,
                int badgeCount,
                int groupCount,
                long updatedAtMs,
                String localDirName) {
            this.id = id;
            this.name = name;
            this.sourceUrl = sourceUrl == null ? "" : sourceUrl;
            this.badgeCount = badgeCount;
            this.groupCount = groupCount;
            this.updatedAtMs = updatedAtMs;
            this.localDirName = localDirName;
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("sourceUrl", sourceUrl);
            o.put("badgeCount", badgeCount);
            o.put("groupCount", groupCount);
            o.put("updatedAtMs", updatedAtMs);
            o.put("localDirName", localDirName);
            return o;
        }

        static ImportedPack fromJson(JSONObject o) {
            if (o == null) return null;
            String id = o.optString("id", "").trim();
            if (id.isEmpty()) return null;
            return new ImportedPack(
                    id,
                    o.optString("name", id).trim(),
                    o.optString("sourceUrl", "").trim(),
                    Math.max(0, o.optInt("badgeCount", 0)),
                    Math.max(0, o.optInt("groupCount", 0)),
                    o.optLong("updatedAtMs", 0L),
                    o.optString("localDirName", id).trim());
        }
    }

    static final class PackIndex {
        final String packId;
        final Map<String, String> badgeToRelPath; // canonicalId or normalized key -> relative path
        final Map<String, List<String>> groupToKeys;

        PackIndex(
                String packId,
                Map<String, String> badgeToRelPath,
                Map<String, List<String>> groupToKeys) {
            this.packId = packId;
            this.badgeToRelPath = badgeToRelPath;
            this.groupToKeys = groupToKeys;
        }
    }

    private static final List<BuiltinPackMeta> BUILTIN_PACKS =
            Collections.unmodifiableList(
                    Arrays.asList(
                            new BuiltinPackMeta(
                                    PACK_MONO_PURE,
                                    "极简纯白 · Marco Movie",
                                    "默认内置 · 46 枚 160px 透明纯白影院徽章（深浅自适应）",
                                    "默认内置"),
                            new BuiltinPackMeta(
                                    PACK_CINEMA_PRISM, "影院棱镜精工", "分体金属箔块 + 芯片针脚 + 彩虹光盘微雕", "精工矢量"),
                            new BuiltinPackMeta(
                                    PACK_IMAX_CELLULOID,
                                    "70mm 胶片典藏",
                                    "影院票根半圆齿口 + 胶片齿孔 + 复古黄铜双线框",
                                    "胶片典藏"),
                            new BuiltinPackMeta(
                                    PACK_AURORA_GLASS,
                                    "流光液态玻璃",
                                    "极光全彩流光描边 + 镜面弯月高光 + 霓虹棱镜徽标",
                                    "液态流光"),
                            new BuiltinPackMeta(
                                    PACK_TITANIUM_BLADE,
                                    "钛金机械刻度",
                                    "45° 切角八边形拉丝钛金 + 四角微铆钉 + 监视器指示灯条",
                                    "精密硬件")));

    private static final List<BadgeSpec> CATALOG = buildCatalog();
    private static final Map<String, BadgeSpec> CATALOG_BY_ID = buildCatalogIndex(CATALOG);
    private static final Map<String, String> ALIAS_MAP = buildAliasMap();
    private static final Set<String> SECONDARY_IDS = buildSecondaryIds();
    private static final Map<String, PackIndex> PACK_INDEX_CACHE = new HashMap<>();
    private static volatile LruCache<String, Bitmap> ICON_BITMAP_CACHE;

    private static final Pattern CONTAINER_MKV =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(?:mkv|matroska)(?![a-z0-9])");
    private static final Pattern CONTAINER_MP4 =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(?:mp4|m4v)(?![a-z0-9])");
    private static final Pattern CONTAINER_TS =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(?:m2ts|ts)(?![a-z0-9])");
    private static final Pattern CONTAINER_ISO =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(?:bdmv|bdiso|iso)(?![a-z0-9])");
    private static final Pattern EXPLICIT_SDR =
            Pattern.compile("(?i)(?:^|[^a-z0-9])sdr(?![a-z0-9])");

    private MobileMediaBadgePacks() {}

    static List<BuiltinPackMeta> listBuiltinPacks() {
        return BUILTIN_PACKS;
    }

    static List<BadgeSpec> builtinCatalog() {
        return CATALOG;
    }

    static int builtinGroupCount() {
        Set<String> g = new LinkedHashSet<>();
        for (BadgeSpec spec : CATALOG) {
            g.add(spec.group);
        }
        return g.size();
    }

    static BadgeSpec specForId(String id) {
        if (id == null) return null;
        BadgeSpec direct = CATALOG_BY_ID.get(id);
        if (direct != null) return direct;
        String canonical = resolveCanonicalBadgeId(id);
        return canonical != null ? CATALOG_BY_ID.get(canonical) : null;
    }

    static String normalizeBuiltinPackId(String packId) {
        if (packId == null || packId.trim().isEmpty()) return DEFAULT_PACK_ID;
        String id = packId.trim();
        if ("builtin:cinema_obsidian".equals(id)) return PACK_CINEMA_PRISM;
        if ("builtin:studio_gold".equals(id)) return PACK_IMAX_CELLULOID;
        if ("builtin:liquid_glass".equals(id)) return PACK_AURORA_GLASS;
        if ("builtin:minimal_mono".equals(id)) return PACK_TITANIUM_BLADE;
        return id;
    }

    static boolean isBuiltinPack(String packId) {
        if (packId == null) return true;
        String norm = normalizeBuiltinPackId(packId);
        for (BuiltinPackMeta meta : BUILTIN_PACKS) {
            if (meta.id.equals(norm)) return true;
        }
        return false;
    }

    static boolean isEnabled(MainActivity a) {
        return a == null || a.mobilePrefs().getBoolean(Prefs.MEDIA_BADGE_ENABLED, true);
    }

    static boolean isHidePartial(MainActivity a) {
        return a != null && a.mobilePrefs().getBoolean(Prefs.MEDIA_BADGE_HIDE_PARTIAL, false);
    }

    static boolean showInPlayer(MainActivity a) {
        return isEnabled(a)
                && (a == null
                        || a.mobilePrefs().getBoolean(Prefs.MEDIA_BADGE_SHOW_IN_PLAYER, true));
    }

    static boolean followPlayerControls(MainActivity a) {
        return a == null
                || a.mobilePrefs().getBoolean(Prefs.MEDIA_BADGE_FOLLOW_PLAYER_CONTROLS, true);
    }

    static boolean showInCards(MainActivity a) {
        return isEnabled(a)
                && (a == null || a.mobilePrefs().getBoolean(Prefs.MEDIA_BADGE_SHOW_IN_CARDS, true));
    }

    static String activePackId(MainActivity a) {
        if (a == null) return DEFAULT_PACK_ID;
        String saved = a.mobilePrefs().getString(Prefs.MEDIA_BADGE_ACTIVE_PACK, DEFAULT_PACK_ID);
        if (saved == null || saved.trim().isEmpty()) return DEFAULT_PACK_ID;
        String norm = normalizeBuiltinPackId(saved);
        if (isBuiltinPack(norm)) return norm;
        for (ImportedPack pack : loadImportedPacks(a)) {
            if (saved.equals(pack.id)) return saved;
        }
        return DEFAULT_PACK_ID;
    }

    static void setActivePackId(MainActivity a, String packId) {
        if (a == null) return;
        String target =
                (packId == null || packId.trim().isEmpty())
                        ? DEFAULT_PACK_ID
                        : normalizeBuiltinPackId(packId);
        a.mobilePrefs().edit().putString(Prefs.MEDIA_BADGE_ACTIVE_PACK, target).apply();
    }

    static String settingsSummary(MainActivity a) {
        if (!isEnabled(a)) return "已关闭";
        String active = activePackId(a);
        for (BuiltinPackMeta m : BUILTIN_PACKS) {
            if (m.id.equals(active)) return m.name;
        }
        for (ImportedPack p : loadImportedPacks(a)) {
            if (p.id.equals(active)) return p.name;
        }
        return "极简纯白 · Marco Movie";
    }

    static List<ImportedPack> loadImportedPacks(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        SharedPreferences sp = ctx.getSharedPreferences(Prefs.MOBILE_FILE, Context.MODE_PRIVATE);
        return parseImportedPacksJson(sp.getString(Prefs.MEDIA_BADGE_IMPORTED_PACKS, "[]"));
    }

    static List<ImportedPack> parseImportedPacksJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new ArrayList<>();
        List<ImportedPack> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                ImportedPack p = ImportedPack.fromJson(arr.optJSONObject(i));
                if (p != null) out.add(p);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static void saveImportedPacks(Context ctx, List<ImportedPack> packs) {
        if (ctx == null) return;
        JSONArray arr = new JSONArray();
        if (packs != null) {
            for (ImportedPack p : packs) {
                try {
                    arr.put(p.toJson());
                } catch (JSONException ignored) {
                }
            }
        }
        ctx.getSharedPreferences(Prefs.MOBILE_FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(Prefs.MEDIA_BADGE_IMPORTED_PACKS, arr.toString())
                .apply();
    }

    static File packsRootDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "media_badge_packs");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static void upsertImportedPack(Context ctx, ImportedPack pack) {
        if (ctx == null || pack == null) return;
        List<ImportedPack> packs = new ArrayList<>(loadImportedPacks(ctx));
        boolean replaced = false;
        for (int i = 0; i < packs.size(); i++) {
            if (packs.get(i).id.equals(pack.id)) {
                packs.set(i, pack);
                replaced = true;
                break;
            }
        }
        if (!replaced) packs.add(pack);
        saveImportedPacks(ctx, packs);
        synchronized (PACK_INDEX_CACHE) {
            PACK_INDEX_CACHE.remove(pack.id);
        }
        clearIconCache();
    }

    static void deleteImportedPack(Context ctx, String packId) {
        if (ctx == null || packId == null || packId.trim().isEmpty()) return;
        List<ImportedPack> packs = new ArrayList<>(loadImportedPacks(ctx));
        ImportedPack removed = null;
        Iterator<ImportedPack> it = packs.iterator();
        while (it.hasNext()) {
            ImportedPack p = it.next();
            if (packId.equals(p.id)) {
                removed = p;
                it.remove();
            }
        }
        saveImportedPacks(ctx, packs);
        SharedPreferences sp = ctx.getSharedPreferences(Prefs.MOBILE_FILE, Context.MODE_PRIVATE);
        if (packId.equals(sp.getString(Prefs.MEDIA_BADGE_ACTIVE_PACK, DEFAULT_PACK_ID))) {
            sp.edit().putString(Prefs.MEDIA_BADGE_ACTIVE_PACK, DEFAULT_PACK_ID).apply();
        }
        if (removed != null && removed.localDirName != null && !removed.localDirName.isEmpty()) {
            deleteRecursive(new File(packsRootDir(ctx), removed.localDirName));
        }
        synchronized (PACK_INDEX_CACHE) {
            PACK_INDEX_CACHE.remove(packId);
        }
        clearIconCache();
    }

    /**
     * Filters badges according to the user's "部分媒体徽章隐藏" switch. When enabled, secondary
     * container/SDR/2.0/platform tags are suppressed so headline quality specs stand out cleanly.
     */
    static List<MediaBadges.Badge> filterBadges(
            List<MediaBadges.Badge> badges, boolean hidePartial) {
        if (badges == null || badges.isEmpty()) return Collections.emptyList();
        if (!hidePartial) return new ArrayList<>(badges);
        List<MediaBadges.Badge> kept = new ArrayList<>(badges.size());
        for (MediaBadges.Badge b : badges) {
            if (b == null) continue;
            if (SECONDARY_IDS.contains(b.id) || "release_platform".equals(b.group)) {
                continue;
            }
            kept.add(b);
        }
        return kept;
    }

    /**
     * Extracts canonical badges plus container & explicit SDR cues from line/episode/url metadata.
     */
    static List<MediaBadges.Badge> extractRichBadges(String... sources) {
        List<MediaBadges.Badge> base =
                new ArrayList<>(MediaBadges.extractBadgesFromSources(sources));
        StringBuilder joined = new StringBuilder();
        if (sources != null) {
            for (String s : sources) {
                if (s != null && !s.trim().isEmpty()) {
                    if (joined.length() > 0) joined.append(' ');
                    joined.append(s.trim());
                }
            }
        }
        String text = joined.toString();
        boolean hasHdr = false;
        for (MediaBadges.Badge b : base) {
            if ("dynamic_range".equals(b.group)) {
                hasHdr = true;
                break;
            }
        }
        if (!hasHdr && EXPLICIT_SDR.matcher(text).find()) {
            base.add(new MediaBadges.Badge("dr_sdr", "dynamic_range", "SDR", 260, "sdNeutral"));
        }
        if (CONTAINER_MKV.matcher(text).find()) {
            base.add(new MediaBadges.Badge("ctr_mkv", "container", "MKV", 680, "codecSlate"));
        } else if (CONTAINER_MP4.matcher(text).find()) {
            base.add(new MediaBadges.Badge("ctr_mp4", "container", "MP4", 682, "codecSlate"));
        } else if (CONTAINER_ISO.matcher(text).find()) {
            base.add(new MediaBadges.Badge("ctr_iso", "container", "ISO", 684, "codecSlate"));
        } else if (CONTAINER_TS.matcher(text).find()) {
            base.add(new MediaBadges.Badge("ctr_ts", "container", "TS", 686, "codecSlate"));
        }
        return base;
    }

    static List<MediaBadges.Badge> expandComboBadges(List<MediaBadges.Badge> badges) {
        if (badges == null || badges.isEmpty()) return Collections.emptyList();
        List<MediaBadges.Badge> out = new ArrayList<>(badges.size() + 2);
        for (MediaBadges.Badge b : badges) {
            if (b == null) continue;
            if ("combo_dv_atmos".equals(b.id)) {
                out.add(new MediaBadges.Badge("dr_dv", "dynamic_range", "DV", 210, "visionPurple"));
                out.add(
                        new MediaBadges.Badge(
                                "aud_atmos", "audio_codec", "ATMOS", 410, "spatialAudio"));
            } else if ("combo_dv_truehd".equals(b.id)) {
                out.add(new MediaBadges.Badge("dr_dv", "dynamic_range", "DV", 210, "visionPurple"));
                out.add(
                        new MediaBadges.Badge(
                                "aud_truehd", "audio_codec", "TrueHD", 430, "spatialAudio"));
            } else if ("combo_dv_ddp".equals(b.id)) {
                out.add(new MediaBadges.Badge("dr_dv", "dynamic_range", "DV", 210, "visionPurple"));
                out.add(
                        new MediaBadges.Badge(
                                "aud_ddp", "audio_codec", "DD+", 470, "standardAudio"));
            } else {
                out.add(b);
            }
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Canonical alias mapping & compatible external pack parsing (Pure-JVM)
    // -------------------------------------------------------------------------

    static String normalizeBadgeKey(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int hash = s.indexOf('#');
        if (hash >= 0) s = s.substring(0, hash);
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < s.length()) {
            s = s.substring(slash + 1);
        }
        s = s.replaceAll("\\.(png|webp|jpe?g|svg|gif|avif)$", "");
        s = s.replace("+", "plus");
        s = s.replaceAll("[^a-z0-9._-]+", "_");
        s = s.replaceAll("^[_.-]+|[_.-]+$", "");
        return s;
    }

    static String resolveCanonicalBadgeId(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (CATALOG_BY_ID.containsKey(trimmed)) return trimmed;
        String norm = normalizeBadgeKey(trimmed);
        if (norm.isEmpty()) return null;
        if (CATALOG_BY_ID.containsKey(norm)) return norm;
        String compact = norm.replace("_", "").replace("-", "").replace(".", "");
        String mapped = ALIAS_MAP.get(norm);
        if (mapped != null) return mapped;
        mapped = ALIAS_MAP.get(compact);
        if (mapped != null) return mapped;
        // Fallback to MediaBadges regex extractor for composite names like "4K Ultra HD"
        List<MediaBadges.Badge> extracted = MediaBadges.extractBadges(trimmed);
        if (!extracted.isEmpty()) {
            return extracted.get(0).id;
        }
        if (EXPLICIT_SDR.matcher(trimmed).find()) return "dr_sdr";
        if (CONTAINER_MKV.matcher(trimmed).find()) return "ctr_mkv";
        if (CONTAINER_MP4.matcher(trimmed).find()) return "ctr_mp4";
        if (CONTAINER_ISO.matcher(trimmed).find()) return "ctr_iso";
        return null;
    }

    static ParsedManifest parseJsonManifest(String jsonText, String baseUrl, String fallbackName)
            throws JSONException {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            throw new JSONException("Empty badge pack manifest");
        }
        String trimmed = jsonText.trim();
        List<ParsedBadgeAsset> items = new ArrayList<>();
        String packName = fallbackName == null ? "" : fallbackName.trim();
        String effectiveBase = baseUrl == null ? "" : baseUrl.trim();

        if (trimmed.startsWith("[")) {
            parseBadgeArray(new JSONArray(trimmed), "General", effectiveBase, items);
        } else {
            JSONObject root = new JSONObject(trimmed);
            String explicitName =
                    firstNonEmpty(
                            root.optString("name", ""),
                            root.optString("title", ""),
                            root.optString("packName", ""));
            if (!explicitName.isEmpty()) packName = explicitName;
            String rootBase =
                    firstNonEmpty(
                            root.optString("baseUrl", ""),
                            root.optString("base_url", ""),
                            root.optString("assetBaseUrl", ""),
                            root.optString("cdn", ""));
            if (!rootBase.isEmpty()) {
                effectiveBase = resolveUrl(effectiveBase, rootBase);
            }

            JSONArray badgesArr = firstArray(root, "badges", "items", "entries", "list", "icons");
            if (badgesArr != null) {
                parseBadgeArray(badgesArr, "General", effectiveBase, items);
            }

            Object groupsObj = root.opt("groups");
            if (groupsObj instanceof JSONObject) {
                JSONObject groups = (JSONObject) groupsObj;
                Iterator<String> git = groups.keys();
                while (git.hasNext()) {
                    String gName = git.next();
                    Object val = groups.opt(gName);
                    if (val instanceof JSONArray) {
                        parseBadgeArray((JSONArray) val, gName, effectiveBase, items);
                    } else if (val instanceof JSONObject) {
                        parseBadgeMap((JSONObject) val, gName, effectiveBase, items);
                    }
                }
            } else if (groupsObj instanceof JSONArray) {
                JSONArray gArr = (JSONArray) groupsObj;
                for (int i = 0; i < gArr.length(); i++) {
                    JSONObject g = gArr.optJSONObject(i);
                    if (g == null) continue;
                    String gName =
                            firstNonEmpty(
                                    g.optString("name", ""),
                                    g.optString("title", ""),
                                    g.optString("group", ""),
                                    "Group " + (i + 1));
                    JSONArray sub = firstArray(g, "badges", "items", "icons", "entries");
                    if (sub != null) {
                        parseBadgeArray(sub, gName, effectiveBase, items);
                    } else if (g.optJSONObject("icons") != null) {
                        parseBadgeMap(g.optJSONObject("icons"), gName, effectiveBase, items);
                    }
                }
            }

            JSONObject iconsMap = root.optJSONObject("icons");
            if (iconsMap != null) {
                parseBadgeMap(iconsMap, "General", effectiveBase, items);
            }
            JSONObject badgesMap = root.optJSONObject("badges");
            if (badgesMap != null) {
                parseBadgeMap(badgesMap, "General", effectiveBase, items);
            }

            if (items.isEmpty()) {
                parseBadgeMap(root, "General", effectiveBase, items);
            }
        }

        if (packName.isEmpty()) {
            packName = derivePackNameFromUrl(baseUrl, "自定义徽章包");
        }
        return new ParsedManifest(packName, "", deduplicateAssets(items));
    }

    static ParsedManifest parseHtmlGallery(String html, String pageUrl) {
        Document doc = Jsoup.parse(html == null ? "" : html, pageUrl == null ? "" : pageUrl);
        String pageTitle = doc.title() == null ? "" : doc.title().trim();
        Element h1 = doc.selectFirst("h1");
        if (pageTitle.isEmpty() && h1 != null) {
            pageTitle = h1.text().trim();
        }
        String packName = pageTitle.isEmpty() ? derivePackNameFromUrl(pageUrl, "网页徽章包") : pageTitle;

        // 1. Check for direct JSON / ZIP pack links advertised on the page
        String linkedUrl = "";
        Element altJson = doc.selectFirst("link[rel=alternate][type*=json][href]");
        if (altJson != null) {
            linkedUrl = resolveUrl(pageUrl, altJson.attr("href"));
        }
        if (linkedUrl.isEmpty()) {
            for (Element a : doc.select("a[href]")) {
                String href = a.attr("href").trim();
                String low = href.toLowerCase(Locale.ROOT);
                if (low.endsWith(".zip")
                        || low.endsWith(".json")
                        || low.contains("manifest.json")
                        || low.contains("badges.json")) {
                    linkedUrl = resolveUrl(pageUrl, href);
                    break;
                }
            }
        }

        // 2. Check embedded JSON manifest blocks (<script type="application/json"> / __NEXT_DATA__)
        List<ParsedBadgeAsset> items = new ArrayList<>();
        for (Element script : doc.select("script")) {
            String type = script.attr("type").toLowerCase(Locale.ROOT);
            String id = script.id();
            String body = script.data().trim();
            if (body.isEmpty()) continue;
            if (type.contains("json") || "__NEXT_DATA__".equals(id)) {
                try {
                    ParsedManifest embedded = parseJsonManifest(body, pageUrl, packName);
                    if (!embedded.items.isEmpty()) {
                        items.addAll(embedded.items);
                        if (!embedded.name.isEmpty()) packName = embedded.name;
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // 3. Scan <img> elements across sections/groups (handles static web badge showcases)
        if (items.isEmpty()) {
            String currentGroup = "General";
            Elements nodes = doc.select("h1, h2, h3, h4, [data-group], img");
            for (Element el : nodes) {
                String tag = el.tagName().toLowerCase(Locale.ROOT);
                if (tag.equals("h1") || tag.equals("h2") || tag.equals("h3") || tag.equals("h4")) {
                    String heading = el.text().trim();
                    if (!heading.isEmpty() && heading.length() <= 48) {
                        currentGroup = heading.replaceAll("\\s*\\(\\d+\\)\\s*$", "").trim();
                    }
                    continue;
                }
                if (!tag.equals("img")) {
                    String dg = el.attr("data-group").trim();
                    if (!dg.isEmpty()) currentGroup = dg;
                    continue;
                }
                String src =
                        firstNonEmpty(
                                el.attr("src"),
                                el.attr("data-src"),
                                el.attr("data-original"),
                                el.attr("data-url"));
                if (src.isEmpty()) continue;
                String resolved = src.startsWith("data:") ? src : resolveUrl(pageUrl, src);
                if (!isSupportedAssetRef(resolved)) continue;
                String rawKey =
                        firstNonEmpty(
                                el.attr("data-badge"),
                                el.attr("data-id"),
                                el.attr("data-key"),
                                el.attr("alt"),
                                el.attr("title"),
                                extractFilenameStem(resolved));
                String normKey = normalizeBadgeKey(rawKey);
                if (normKey.isEmpty()) continue;
                String group = firstNonEmpty(el.attr("data-group"), currentGroup, "General");
                String canonical = resolveCanonicalBadgeId(rawKey);
                if (canonical == null)
                    canonical = resolveCanonicalBadgeId(extractFilenameStem(resolved));
                String effectiveKey = canonical != null ? canonical : normKey;
                String label = firstNonEmpty(el.attr("alt"), el.attr("title"), rawKey);
                items.add(new ParsedBadgeAsset(effectiveKey, canonical, group, label, resolved));
            }
        }

        return new ParsedManifest(packName, linkedUrl, deduplicateAssets(items));
    }

    static ImportedPack importFromZipBytes(
            byte[] zipBytes,
            File packsRootDir,
            String packId,
            String fallbackName,
            String sourceUrl)
            throws IOException {
        if (zipBytes == null || !isZipMagic(zipBytes)) {
            throw new IOException("不是有效的 ZIP 徽章包文件");
        }
        String safePackId = sanitizePackId(packId);
        File targetDir = new File(packsRootDir, safePackId);
        File stagingDir = new File(packsRootDir, safePackId + ".tmp");
        deleteRecursive(stagingDir);
        if (!stagingDir.mkdirs()) {
            throw new IOException("无法创建徽章包临时目录");
        }
        String canonicalRoot = stagingDir.getCanonicalPath() + File.separator;
        File iconsDir = new File(stagingDir, "icons");
        iconsDir.mkdirs();

        String manifestJson = null;
        List<File> extractedImages = new ArrayList<>();
        Map<String, String> relPathToGroup = new HashMap<>();
        int entryCount = 0;
        long totalBytes = 0L;

        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new IOException("徽章包内文件数量超过上限 (" + MAX_ZIP_ENTRIES + ")");
                }
                String name = entry.getName();
                if (name == null || name.isEmpty() || entry.isDirectory()) continue;
                String normalizedEntry = name.replace('\\', '/');
                if (normalizedEntry.contains("__MACOSX/") || normalizedEntry.startsWith("/")) {
                    continue;
                }
                File outFile = new File(stagingDir, normalizedEntry);
                String canonicalOut = outFile.getCanonicalPath();
                if (!canonicalOut.startsWith(canonicalRoot)) {
                    throw new IOException("检测到非法压缩包路径，已拒绝导入: " + name);
                }

                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = zis.read(chunk)) > 0) {
                    totalBytes += n;
                    if (totalBytes > MAX_ZIP_TOTAL_BYTES) {
                        throw new IOException("徽章包解压体积超过 24 MB 上限");
                    }
                    buf.write(chunk, 0, n);
                }
                byte[] data = buf.toByteArray();
                String lower = normalizedEntry.toLowerCase(Locale.ROOT);
                String baseName =
                        lower.contains("/") ? lower.substring(lower.lastIndexOf('/') + 1) : lower;
                if (manifestJson == null
                        && ("manifest.json".equals(baseName)
                                || "badges.json".equals(baseName)
                                || "pack.json".equals(baseName))) {
                    manifestJson = new String(data, StandardCharsets.UTF_8);
                    continue;
                }
                if (isSupportedImageExtension(lower)
                        && data.length > 0
                        && data.length <= MAX_ICON_BYTES) {
                    File parent = outFile.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(data);
                    }
                    extractedImages.add(outFile);
                    relPathToGroup.put(normalizedEntry, deriveGroupFromZipPath(normalizedEntry));
                }
            }
        } catch (IOException err) {
            deleteRecursive(stagingDir);
            throw err;
        }

        String packName =
                (fallbackName != null && !fallbackName.trim().isEmpty())
                        ? fallbackName.trim()
                        : derivePackNameFromUrl(sourceUrl, "本地徽章包");
        Map<String, String> badgeToRel = new LinkedHashMap<>();
        Map<String, List<String>> groupToKeys = new LinkedHashMap<>();

        if (manifestJson != null) {
            try {
                ParsedManifest manifest = parseJsonManifest(manifestJson, "", packName);
                if (!manifest.name.isEmpty()) packName = manifest.name;
                for (ParsedBadgeAsset item : manifest.items) {
                    String ref = item.sourceRef.replace('\\', '/').replaceFirst("^\\./", "");
                    File found = findFileInStaging(stagingDir, ref);
                    if (found != null && found.isFile()) {
                        String rel = stagingDir.toURI().relativize(found.toURI()).getPath();
                        registerBadgeMapping(
                                badgeToRel,
                                groupToKeys,
                                item.key,
                                item.canonicalId,
                                item.group,
                                rel);
                    } else if (ref.startsWith("data:")) {
                        String saved = writeDataUriToDir(ref, iconsDir, item.key);
                        if (saved != null) {
                            registerBadgeMapping(
                                    badgeToRel,
                                    groupToKeys,
                                    item.key,
                                    item.canonicalId,
                                    item.group,
                                    "icons/" + saved);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        for (File img : extractedImages) {
            String rel = stagingDir.toURI().relativize(img.toURI()).getPath();
            String stem = extractFilenameStem(img.getName());
            String canonical = resolveCanonicalBadgeId(stem);
            String key = canonical != null ? canonical : normalizeBadgeKey(stem);
            if (key.isEmpty()) continue;
            if (!badgeToRel.containsKey(key)) {
                String group = relPathToGroup.get(rel);
                if (group == null || group.isEmpty()) {
                    BadgeSpec spec = specForId(key);
                    group = spec != null ? spec.group : "General";
                }
                registerBadgeMapping(badgeToRel, groupToKeys, key, canonical, group, rel);
            }
        }

        if (badgeToRel.isEmpty()) {
            deleteRecursive(stagingDir);
            throw new IOException("徽章包内未解析到可用徽章图标（支持 PNG / WebP / JPG）");
        }

        writePackIndex(new File(stagingDir, "pack-index.json"), packName, badgeToRel, groupToKeys);
        promoteStagingDir(stagingDir, targetDir);
        return new ImportedPack(
                safePackId,
                packName,
                sourceUrl == null ? "" : sourceUrl.trim(),
                badgeToRel.size(),
                Math.max(1, groupToKeys.size()),
                System.currentTimeMillis(),
                safePackId);
    }

    /**
     * Downloads and imports a compatible badge pack from a URL (JSON manifest, ZIP archive, or
     * static HTML badge gallery page). Blocking call; invoke off the UI thread.
     */
    static ImportedPack importFromUrl(String rawUrl, File packsRootDir, String existingPackId)
            throws IOException {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (!isSafeHttpUrl(url)) {
            throw new IOException("请输入有效的 HTTP 或 HTTPS 徽章包链接");
        }
        HttpPayload payload = fetchUrlBytes(url, MAX_ZIP_TOTAL_BYTES);
        if (payload.statusCode < 200 || payload.statusCode >= 300) {
            throw new IOException("无法下载徽章包（HTTP " + payload.statusCode + "）");
        }
        String packId =
                (existingPackId != null && !existingPackId.trim().isEmpty())
                        ? sanitizePackId(existingPackId)
                        : ("url_" + shortStableHash(url));
        String fallbackName = derivePackNameFromUrl(url, "在线徽章包");

        if (isZipMagic(payload.bytes)
                || payload.contentType.contains("zip")
                || url.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return importFromZipBytes(payload.bytes, packsRootDir, packId, fallbackName, url);
        }

        String text = new String(payload.bytes, StandardCharsets.UTF_8).trim();
        ParsedManifest manifest;
        if (text.startsWith("{") || text.startsWith("[") || payload.contentType.contains("json")) {
            try {
                manifest = parseJsonManifest(text, payload.finalUrl, fallbackName);
            } catch (JSONException err) {
                throw new IOException("JSON 徽章包格式无效: " + err.getMessage(), err);
            }
        } else {
            manifest = parseHtmlGallery(text, payload.finalUrl);
            if (manifest.items.isEmpty()
                    && manifest.linkedPackUrl != null
                    && !manifest.linkedPackUrl.isEmpty()
                    && !manifest.linkedPackUrl.equals(url)) {
                return importFromUrl(manifest.linkedPackUrl, packsRootDir, packId);
            }
        }

        if (manifest.items.isEmpty()) {
            throw new IOException("未在该链接解析到符合格式的徽章图标或清单");
        }

        File targetDir = new File(packsRootDir, packId);
        File stagingDir = new File(packsRootDir, packId + ".tmp");
        deleteRecursive(stagingDir);
        File iconsDir = new File(stagingDir, "icons");
        if (!iconsDir.mkdirs()) {
            throw new IOException("无法创建徽章缓存目录");
        }

        Map<String, String> badgeToRel = new LinkedHashMap<>();
        Map<String, List<String>> groupToKeys = new LinkedHashMap<>();
        int downloaded = 0;

        try {
            for (ParsedBadgeAsset item : manifest.items) {
                if (item == null || item.sourceRef == null || item.sourceRef.isEmpty()) continue;
                String savedFile = null;
                if (item.sourceRef.startsWith("data:")) {
                    savedFile = writeDataUriToDir(item.sourceRef, iconsDir, item.key);
                } else if (isSafeHttpUrl(item.sourceRef)
                        && downloaded < MAX_REMOTE_ICON_DOWNLOADS) {
                    try {
                        HttpPayload iconRes = fetchUrlBytes(item.sourceRef, MAX_ICON_BYTES);
                        if (iconRes.statusCode >= 200
                                && iconRes.statusCode < 300
                                && iconRes.bytes.length > 0) {
                            String ext =
                                    inferImageExt(
                                            item.sourceRef, iconRes.contentType, iconRes.bytes);
                            if (ext != null) {
                                String fileName = sanitizeFileStem(item.key) + "." + ext;
                                File dst = new File(iconsDir, fileName);
                                try (FileOutputStream fos = new FileOutputStream(dst)) {
                                    fos.write(iconRes.bytes);
                                }
                                savedFile = fileName;
                                downloaded++;
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
                if (savedFile != null) {
                    registerBadgeMapping(
                            badgeToRel,
                            groupToKeys,
                            item.key,
                            item.canonicalId,
                            item.group,
                            "icons/" + savedFile);
                }
            }
            if (badgeToRel.isEmpty()) {
                deleteRecursive(stagingDir);
                throw new IOException("已识别清单但未能成功下载可用徽章图标");
            }
            writePackIndex(
                    new File(stagingDir, "pack-index.json"),
                    manifest.name,
                    badgeToRel,
                    groupToKeys);
            promoteStagingDir(stagingDir, targetDir);
        } catch (IOException err) {
            deleteRecursive(stagingDir);
            throw err;
        }

        return new ImportedPack(
                packId,
                manifest.name,
                url,
                badgeToRel.size(),
                Math.max(1, groupToKeys.size()),
                System.currentTimeMillis(),
                packId);
    }

    static ImportedPack importFromLocalBytes(byte[] rawBytes, String displayName, File packsRootDir)
            throws IOException {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IOException("所选文件为空");
        }
        String cleanName =
                (displayName == null || displayName.trim().isEmpty())
                        ? "本地徽章包"
                        : displayName.trim().replaceAll("\\.(zip|json)$", "");
        String packId = "local_" + shortStableHash(cleanName + "_" + System.currentTimeMillis());
        if (isZipMagic(rawBytes)) {
            return importFromZipBytes(rawBytes, packsRootDir, packId, cleanName, "");
        }
        String text = new String(rawBytes, StandardCharsets.UTF_8).trim();
        ParsedManifest manifest;
        try {
            manifest = parseJsonManifest(text, "", cleanName);
        } catch (JSONException err) {
            throw new IOException("仅支持标准 ZIP 或 JSON 格式的本地徽章包", err);
        }
        if (manifest.items.isEmpty()) {
            throw new IOException("JSON 徽章包中未找到有效徽章条目");
        }
        File targetDir = new File(packsRootDir, packId);
        File stagingDir = new File(packsRootDir, packId + ".tmp");
        deleteRecursive(stagingDir);
        File iconsDir = new File(stagingDir, "icons");
        iconsDir.mkdirs();
        Map<String, String> badgeToRel = new LinkedHashMap<>();
        Map<String, List<String>> groupToKeys = new LinkedHashMap<>();
        int downloaded = 0;
        try {
            for (ParsedBadgeAsset item : manifest.items) {
                String savedFile = null;
                if (item.sourceRef.startsWith("data:")) {
                    savedFile = writeDataUriToDir(item.sourceRef, iconsDir, item.key);
                } else if (isSafeHttpUrl(item.sourceRef)
                        && downloaded < MAX_REMOTE_ICON_DOWNLOADS) {
                    try {
                        HttpPayload iconRes = fetchUrlBytes(item.sourceRef, MAX_ICON_BYTES);
                        if (iconRes.statusCode >= 200 && iconRes.statusCode < 300) {
                            String ext =
                                    inferImageExt(
                                            item.sourceRef, iconRes.contentType, iconRes.bytes);
                            if (ext != null) {
                                String fileName = sanitizeFileStem(item.key) + "." + ext;
                                try (FileOutputStream fos =
                                        new FileOutputStream(new File(iconsDir, fileName))) {
                                    fos.write(iconRes.bytes);
                                }
                                savedFile = fileName;
                                downloaded++;
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
                if (savedFile != null) {
                    registerBadgeMapping(
                            badgeToRel,
                            groupToKeys,
                            item.key,
                            item.canonicalId,
                            item.group,
                            "icons/" + savedFile);
                }
            }
            if (badgeToRel.isEmpty()) {
                deleteRecursive(stagingDir);
                throw new IOException("未能从本地 JSON 导入任何可用图标（支持 data URI 或 http/https 图标链接）");
            }
            writePackIndex(
                    new File(stagingDir, "pack-index.json"),
                    manifest.name,
                    badgeToRel,
                    groupToKeys);
            promoteStagingDir(stagingDir, targetDir);
        } catch (IOException err) {
            deleteRecursive(stagingDir);
            throw err;
        }
        return new ImportedPack(
                packId,
                manifest.name,
                "",
                badgeToRel.size(),
                Math.max(1, groupToKeys.size()),
                System.currentTimeMillis(),
                packId);
    }

    static PackIndex loadPackIndex(Context ctx, String packId) {
        if (ctx == null || packId == null || isBuiltinPack(packId)) return null;
        synchronized (PACK_INDEX_CACHE) {
            PackIndex cached = PACK_INDEX_CACHE.get(packId);
            if (cached != null) return cached;
        }
        File indexFile =
                new File(new File(packsRootDir(ctx), sanitizePackId(packId)), "pack-index.json");
        if (!indexFile.isFile()) return null;
        try {
            String raw = readFileUtf8(indexFile);
            JSONObject root = new JSONObject(raw);
            Map<String, String> map = new LinkedHashMap<>();
            JSONObject entries = root.optJSONObject("entries");
            if (entries != null) {
                Iterator<String> it = entries.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = entries.optString(k, "");
                    if (!v.isEmpty()) map.put(k, v);
                }
            }
            Map<String, List<String>> groups = new LinkedHashMap<>();
            JSONObject gObj = root.optJSONObject("groups");
            if (gObj != null) {
                Iterator<String> git = gObj.keys();
                while (git.hasNext()) {
                    String g = git.next();
                    JSONArray arr = gObj.optJSONArray(g);
                    List<String> list = new ArrayList<>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String item = arr.optString(i, "");
                            if (!item.isEmpty()) list.add(item);
                        }
                    }
                    if (!list.isEmpty()) groups.put(g, list);
                }
            }
            PackIndex index = new PackIndex(packId, map, groups);
            synchronized (PACK_INDEX_CACHE) {
                PACK_INDEX_CACHE.put(packId, index);
            }
            return index;
        } catch (Exception ignored) {
            return null;
        }
    }

    static String bundledMonoAssetPath(String badgeId) {
        BadgeSpec spec = specForId(badgeId);
        if (spec == null || spec.group == null || spec.id == null) return null;
        return BUNDLED_MONO_ASSET_ROOT + "/" + spec.group + "/" + spec.id + ".png";
    }

    private static Bitmap loadBundledMonoBitmap(Context ctx, String badgeId) {
        if (ctx == null || badgeId == null) return null;
        String assetPath = bundledMonoAssetPath(badgeId);
        if (assetPath == null) return null;
        String cacheKey = "asset:mono_pure:" + assetPath;
        LruCache<String, Bitmap> cache = getIconCache();
        Bitmap hit = cache.get(cacheKey);
        if (hit != null && !hit.isRecycled()) return hit;
        try (InputStream in = ctx.getAssets().open(assetPath)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            opts.inScaled = false;
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            if (bmp != null) {
                cache.put(cacheKey, bmp);
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap loadExternalBadgeBitmap(Context ctx, String packId, String badgeId) {
        if (ctx == null || packId == null || badgeId == null || isBuiltinPack(packId)) return null;
        String cacheKey = packId + ":" + badgeId;
        LruCache<String, Bitmap> cache = getIconCache();
        Bitmap hit = cache.get(cacheKey);
        if (hit != null && !hit.isRecycled()) return hit;
        PackIndex idx = loadPackIndex(ctx, packId);
        if (idx == null) return null;
        String rel = idx.badgeToRelPath.get(badgeId);
        if (rel == null) {
            String canonical = resolveCanonicalBadgeId(badgeId);
            if (canonical != null) rel = idx.badgeToRelPath.get(canonical);
        }
        if (rel == null) return null;
        File iconFile = new File(new File(packsRootDir(ctx), sanitizePackId(packId)), rel);
        if (!iconFile.isFile()) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeFile(iconFile.getAbsolutePath(), opts);
            if (bmp != null) {
                cache.put(cacheKey, bmp);
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final int ICON_CACHE_MAX_BYTES = 4 * 1024 * 1024;

    private static LruCache<String, Bitmap> getIconCache() {
        if (ICON_BITMAP_CACHE == null) {
            synchronized (MobileMediaBadgePacks.class) {
                if (ICON_BITMAP_CACHE == null) {
                    ICON_BITMAP_CACHE =
                            new LruCache<String, Bitmap>(ICON_CACHE_MAX_BYTES) {
                                @Override
                                protected int sizeOf(String key, Bitmap value) {
                                    if (value == null) return 0;
                                    int bytes =
                                            android.os.Build.VERSION.SDK_INT >= 19
                                                    ? value.getAllocationByteCount()
                                                    : value.getByteCount();
                                    return Math.max(1024, bytes);
                                }
                            };
                }
            }
        }
        return ICON_BITMAP_CACHE;
    }

    static void trimMemory(int level) {
        if (level >= 15) {
            clearIconCache();
        } else if (level >= 10 && ICON_BITMAP_CACHE != null) {
            try {
                ICON_BITMAP_CACHE.trimToSize(ICON_CACHE_MAX_BYTES / 2);
            } catch (Throwable ignored) {
            }
        }
    }

    static void clearIconCache() {
        if (ICON_BITMAP_CACHE != null) {
            try {
                ICON_BITMAP_CACHE.evictAll();
            } catch (Throwable ignored) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // Vector & Imported Badge Plaque Renderer
    // -------------------------------------------------------------------------

    static View createBadgePlaque(
            MainActivity a,
            String badgeId,
            String fallbackLabel,
            String packId,
            int heightDp,
            boolean onDarkSurface) {
        String effectivePack =
                (packId == null || packId.trim().isEmpty()) ? activePackId(a) : packId;
        BadgeSpec spec = specForId(badgeId);
        if (spec == null) {
            spec =
                    new BadgeSpec(
                            badgeId == null ? "custom" : badgeId,
                            "General",
                            fallbackLabel == null ? "" : fallbackLabel,
                            "",
                            GLYPH_NONE,
                            0xFF7DD3FC,
                            false,
                            false);
        }
        String normPack = normalizeBuiltinPackId(effectivePack);
        boolean isBundledMono = PACK_MONO_PURE.equals(normPack);
        Bitmap externalBmp =
                isBundledMono
                        ? loadBundledMonoBitmap(a, badgeId)
                        : (isBuiltinPack(normPack)
                                ? null
                                : loadExternalBadgeBitmap(a, effectivePack, badgeId));
        return new MediaBadgePlaqueView(
                a, spec, normPack, externalBmp, isBundledMono, heightDp, onDarkSurface);
    }

    static LinearLayout createBadgeStrip(
            MainActivity a,
            List<MediaBadges.Badge> badges,
            String packId,
            int heightDp,
            int maxCount,
            boolean onDarkSurface) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (badges == null || badges.isEmpty()) return row;
        List<MediaBadges.Badge> expanded = expandComboBadges(badges);
        List<MediaBadges.Badge> filtered = filterBadges(expanded, isHidePartial(a));
        int limit = maxCount > 0 ? Math.min(maxCount, filtered.size()) : filtered.size();
        for (int i = 0; i < limit; i++) {
            MediaBadges.Badge b = filtered.get(i);
            View plaque = createBadgePlaque(a, b.id, b.label, packId, heightDp, onDarkSurface);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(heightDp));
            if (i > 0) lp.leftMargin = a.dp(5);
            row.addView(plaque, lp);
        }
        return row;
    }

    static final class MediaBadgePlaqueView extends View {
        private final BadgeSpec spec;
        private final String packId;
        private final Bitmap externalBmp;
        private final boolean isBundledMono;
        private final int heightDp;
        private final boolean onDarkSurface;
        private final float density;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint primaryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint secondaryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bitmapPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final RectF boxRect = new RectF();
        private final RectF imgDst = new RectF();
        private final Rect imgSrc = new Rect();
        private final Path shapePath = new Path();

        MediaBadgePlaqueView(
                Context ctx,
                BadgeSpec spec,
                String packId,
                Bitmap externalBmp,
                boolean isBundledMono,
                int heightDp,
                boolean onDarkSurface) {
            super(ctx);
            this.spec = spec;
            this.packId = normalizeBuiltinPackId(packId == null ? DEFAULT_PACK_ID : packId);
            this.externalBmp = externalBmp;
            this.isBundledMono = isBundledMono;
            this.heightDp = Math.max(16, heightDp);
            this.onDarkSurface = onDarkSurface;
            this.density =
                    ctx != null && ctx.getResources() != null
                            ? Math.max(1f, ctx.getResources().getDisplayMetrics().density)
                            : 2.5f;

            boolean hasSub = spec.secondaryText != null && !spec.secondaryText.isEmpty();
            float primarySp = hasSub ? heightDp * 0.42f : heightDp * 0.45f;
            float secondarySp = heightDp * 0.22f;

            primaryPaint.setTypeface(condensedBoldTypeface());
            primaryPaint.setTextSize(primarySp * density);
            secondaryPaint.setTypeface(mediumBoldTypeface());
            secondaryPaint.setTextSize(secondarySp * density);
            strokePaint.setStyle(Paint.Style.STROKE);
            if (isBundledMono && !onDarkSurface) {
                bitmapPaint.setColorFilter(
                        new PorterDuffColorFilter(0xFF161B26, PorterDuff.Mode.SRC_IN));
            }
        }

        private static volatile Typeface cachedCondensedBold;
        private static volatile Typeface cachedMediumBold;

        private static Typeface condensedBoldTypeface() {
            Typeface tf = cachedCondensedBold;
            if (tf == null) {
                tf = Typeface.create("sans-serif-condensed", Typeface.BOLD);
                cachedCondensedBold = tf;
            }
            return tf;
        }

        private static Typeface mediumBoldTypeface() {
            Typeface tf = cachedMediumBold;
            if (tf == null) {
                tf = Typeface.create("sans-serif-medium", Typeface.BOLD);
                cachedMediumBold = tf;
            }
            return tf;
        }

        private float dp(float v) {
            return v * density;
        }

        private boolean isSplitFoilBadge() {
            return PACK_CINEMA_PRISM.equals(packId)
                    && spec.secondaryText != null
                    && !spec.secondaryText.isEmpty()
                    && (spec.id.startsWith("res_") || spec.id.startsWith("ctr_"));
        }

        private boolean isMicrochipBadge() {
            return PACK_CINEMA_PRISM.equals(packId) && spec.framedBox;
        }

        private boolean hasGlyph() {
            return spec.glyph != GLYPH_NONE && !isSplitFoilBadge();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int h = Math.round(dp(heightDp));
            int w;
            if (externalBmp != null && !externalBmp.isRecycled() && externalBmp.getHeight() > 0) {
                float ratio = (float) externalBmp.getWidth() / (float) externalBmp.getHeight();
                float clampedRatio = Math.max(0.85f, Math.min(4.2f, ratio));
                if (isBundledMono || onDarkSurface) {
                    int innerH = Math.max(1, h - Math.round(dp(1f)));
                    w = Math.round(innerH * clampedRatio + dp(3f));
                } else {
                    int innerH = Math.max(1, h - Math.round(dp(4f)));
                    w = Math.round(innerH * clampedRatio + dp(9f));
                }
            } else if (isSplitFoilBadge()) {
                float leftW =
                        Math.max(
                                dp(heightDp * 1.05f),
                                primaryPaint.measureText(spec.primaryText) + dp(10));
                float rightW =
                        Math.max(
                                dp(heightDp * 1.15f),
                                secondaryPaint.measureText(spec.secondaryText) + dp(11));
                w = Math.round(leftW + rightW + dp(4));
            } else {
                float extraSide =
                        PACK_IMAX_CELLULOID.equals(packId)
                                ? dp(heightDp * 0.34f)
                                : (PACK_TITANIUM_BLADE.equals(packId)
                                        ? dp(heightDp * 0.28f)
                                        : dp(heightDp >= 24 ? 9f : 7f));
                float glyphW = hasGlyph() ? dp(heightDp * 0.62f) : 0f;
                float textW = primaryPaint.measureText(spec.primaryText);
                if (spec.secondaryText != null && !spec.secondaryText.isEmpty()) {
                    textW = Math.max(textW, secondaryPaint.measureText(spec.secondaryText));
                }
                w =
                        Math.max(
                                Math.round(dp(heightDp * 1.55f)),
                                Math.round(extraSide * 2f + glyphW + textW));
            }
            setMeasuredDimension(
                    resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 2f || h <= 2f) return;

            float inset = dp(0.8f);
            boxRect.set(inset, inset, w - inset, h - inset);

            if (externalBmp != null && !externalBmp.isRecycled()) {
                imgSrc.set(0, 0, externalBmp.getWidth(), externalBmp.getHeight());
                if (isBundledMono || onDarkSurface) {
                    float padX = dp(1.5f);
                    float padY = dp(0.5f);
                    imgDst.set(padX, padY, w - padX, h - padY);
                    canvas.drawBitmap(externalBmp, imgSrc, imgDst, bitmapPaint);
                } else {
                    fillPaint.setShader(null);
                    fillPaint.setColor(0xEB151822);
                    canvas.drawRoundRect(boxRect, dp(6f), dp(6f), fillPaint);
                    strokePaint.setShader(null);
                    strokePaint.setStrokeWidth(dp(0.75f));
                    strokePaint.setColor(0x26000000);
                    canvas.drawRoundRect(boxRect, dp(6f), dp(6f), strokePaint);
                    float padX = dp(4.5f);
                    float padY = dp(2.0f);
                    imgDst.set(padX, padY, w - padX, h - padY);
                    canvas.drawBitmap(externalBmp, imgSrc, imgDst, bitmapPaint);
                }
                return;
            }

            if (PACK_IMAX_CELLULOID.equals(packId)) {
                drawImaxCelluloidBadge(canvas, w, h);
            } else if (PACK_AURORA_GLASS.equals(packId)) {
                drawAuroraGlassBadge(canvas, w, h);
            } else if (PACK_TITANIUM_BLADE.equals(packId)) {
                drawTitaniumBladeBadge(canvas, w, h);
            } else {
                drawCinemaPrismBadge(canvas, w, h);
            }
        }

        /** Style 1 (Default): Cinema Prism Studio — Split metallic foil blocks, silicon chips & prism bays. */
        private void drawCinemaPrismBadge(Canvas canvas, float w, float h) {
            float r = dp(5.5f);
            if (isSplitFoilBadge()) {
                float splitX =
                        Math.max(
                                dp(heightDp * 1.05f),
                                primaryPaint.measureText(spec.primaryText) + dp(10));
                splitX = Math.min(w - dp(16), splitX);
                // Full dark obsidian shell
                fillPaint.setShader(
                        new LinearGradient(
                                0, 0, 0, h, 0xFF212633, 0xFF12151D, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(boxRect, r, r, fillPaint);

                // Left metallic foil block clipped to rounded left edge
                canvas.save();
                shapePath.reset();
                shapePath.addRoundRect(boxRect, r, r, Path.Direction.CW);
                canvas.clipPath(shapePath);
                int cTop = blendWithWhite(spec.accentArgb, 0.34f);
                int cBot = darkenColor(spec.accentArgb, 0.68f);
                fillPaint.setShader(
                        new LinearGradient(0, 0, splitX, h, cTop, cBot, Shader.TileMode.CLAMP));
                canvas.drawRect(boxRect.left, boxRect.top, splitX, boxRect.bottom, fillPaint);
                // Diagonal metallic sheen highlight across foil block
                fillPaint.setShader(null);
                fillPaint.setColor(0x38FFFFFF);
                Path sheen = new Path();
                sheen.moveTo(splitX * 0.15f, 0);
                sheen.lineTo(splitX * 0.52f, 0);
                sheen.lineTo(splitX * 0.22f, h);
                sheen.lineTo(0, h);
                sheen.close();
                canvas.drawPath(sheen, fillPaint);
                // Crisp vertical bevel seam
                fillPaint.setColor(0x55FFFFFF);
                canvas.drawRect(
                        splitX - dp(0.6f),
                        boxRect.top,
                        splitX + dp(0.4f),
                        boxRect.bottom,
                        fillPaint);
                canvas.restore();

                // Outer precision border
                strokePaint.setShader(null);
                strokePaint.setStrokeWidth(dp(1.0f));
                strokePaint.setColor(blendAlpha(spec.accentArgb, 0xCC));
                canvas.drawRoundRect(boxRect, r, r, strokePaint);

                // Dark-etched bold primary on left foil block
                primaryPaint.setShader(null);
                primaryPaint.setColor(0xFF101217);
                drawCenteredText(
                        canvas,
                        spec.primaryText,
                        primaryPaint,
                        (boxRect.left + splitX) * 0.5f,
                        h * 0.5f);

                // Crisp wide-tracked secondary on right obsidian bay + subtle accent underline
                secondaryPaint.setColor(blendWithWhite(spec.accentArgb, 0.45f));
                drawCenteredText(
                        canvas,
                        spec.secondaryText,
                        secondaryPaint,
                        (splitX + boxRect.right) * 0.5f,
                        h * 0.48f);
                fillPaint.setShader(null);
                fillPaint.setColor(blendAlpha(spec.accentArgb, 0x88));
                canvas.drawRoundRect(
                        new RectF(
                                splitX + dp(5), h - dp(4.2f), boxRect.right - dp(5), h - dp(2.8f)),
                        dp(1),
                        dp(1),
                        fillPaint);
                return;
            }

            if (isMicrochipBadge()) {
                // Silicon microchip with precision metallic pins along top & bottom edges
                float pinH = dp(1.8f);
                RectF die = new RectF(dp(1.2f), pinH + dp(0.8f), w - dp(1.2f), h - pinH - dp(0.8f));
                fillPaint.setShader(null);
                fillPaint.setColor(blendAlpha(spec.accentArgb, 0xCC));
                int pinCount = 5;
                float pinSpan = (die.width() - dp(8)) / Math.max(1, pinCount - 1);
                for (int i = 0; i < pinCount; i++) {
                    float px = die.left + dp(4) + i * pinSpan;
                    canvas.drawRect(px - dp(0.9f), dp(0.4f), px + dp(0.9f), die.top, fillPaint);
                    canvas.drawRect(
                            px - dp(0.9f), die.bottom, px + dp(0.9f), h - dp(0.4f), fillPaint);
                }
                fillPaint.setShader(
                        new LinearGradient(
                                die.left,
                                die.top,
                                die.right,
                                die.bottom,
                                0xFF1D2434,
                                0xFF0E121A,
                                Shader.TileMode.CLAMP));
                canvas.drawRoundRect(die, dp(4f), dp(4f), fillPaint);
                strokePaint.setShader(null);
                strokePaint.setStrokeWidth(dp(1.25f));
                strokePaint.setColor(blendAlpha(spec.accentArgb, 0xEE));
                canvas.drawRoundRect(die, dp(4f), dp(4f), strokePaint);
                drawStackedTypography(
                        canvas,
                        die.left + dp(4),
                        die.right - dp(4),
                        die.top,
                        die.bottom,
                        0xFFF8FAFC,
                        blendWithWhite(spec.accentArgb, 0.35f));
                return;
            }

            // Split Prism Chamber (left tinted emblem bay + right studio plate)
            fillPaint.setShader(
                    new LinearGradient(0, 0, 0, h, 0xFF232836, 0xFF12151E, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(boxRect, r, r, fillPaint);

            float padH = dp(heightDp >= 24 ? 8f : 6f);
            float contentLeft = padH;
            if (hasGlyph()) {
                float bayW = dp(heightDp * 0.72f);
                canvas.save();
                shapePath.reset();
                shapePath.addRoundRect(boxRect, r, r, Path.Direction.CW);
                canvas.clipPath(shapePath);
                fillPaint.setShader(
                        new LinearGradient(
                                0,
                                0,
                                bayW,
                                h,
                                blendAlpha(spec.accentArgb, 0x52),
                                blendAlpha(spec.accentArgb, 0x16),
                                Shader.TileMode.CLAMP));
                canvas.drawRect(boxRect.left, boxRect.top, bayW, boxRect.bottom, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setColor(blendAlpha(spec.accentArgb, 0x45));
                canvas.drawRect(
                        bayW - dp(0.6f),
                        boxRect.top + dp(3),
                        bayW,
                        boxRect.bottom - dp(3),
                        fillPaint);
                canvas.restore();
                drawRichGlyph(canvas, spec.glyph, bayW * 0.52f, h * 0.5f, h * 0.30f, false, true);
                contentLeft = bayW + dp(5f);
            } else {
                // Left vertical accent tab for WEB-DL / SDR / channels
                canvas.save();
                shapePath.reset();
                shapePath.addRoundRect(boxRect, r, r, Path.Direction.CW);
                canvas.clipPath(shapePath);
                fillPaint.setShader(null);
                fillPaint.setColor(spec.accentArgb);
                canvas.drawRect(
                        boxRect.left,
                        boxRect.top,
                        boxRect.left + dp(3.0f),
                        boxRect.bottom,
                        fillPaint);
                canvas.restore();
                contentLeft = padH + dp(2f);
            }

            strokePaint.setShader(null);
            strokePaint.setStrokeWidth(dp(0.95f));
            strokePaint.setColor(blendAlpha(spec.accentArgb, 0x66));
            canvas.drawRoundRect(boxRect, r, r, strokePaint);
            drawStackedTypography(
                    canvas,
                    contentLeft,
                    w - padH,
                    boxRect.top,
                    boxRect.bottom,
                    0xFFF8FAFC,
                    blendWithWhite(spec.accentArgb, 0.25f));
        }

        /** Style 2: 70mm Celluloid Film Ticket — Side concave ticket notches + film sprocket holes + brass frame. */
        private void drawImaxCelluloidBadge(Canvas canvas, float w, float h) {
            float notchR = h * 0.19f;
            float r = dp(4f);
            shapePath.reset();
            shapePath.moveTo(r, dp(0.8f));
            shapePath.lineTo(w - r, dp(0.8f));
            shapePath.quadTo(w - dp(0.8f), dp(0.8f), w - dp(0.8f), r);
            shapePath.lineTo(w - dp(0.8f), h * 0.5f - notchR);
            shapePath.arcTo(
                    new RectF(
                            w - dp(0.8f) - notchR,
                            h * 0.5f - notchR,
                            w - dp(0.8f) + notchR,
                            h * 0.5f + notchR),
                    -90f,
                    -180f,
                    false);
            shapePath.lineTo(w - dp(0.8f), h - r);
            shapePath.quadTo(w - dp(0.8f), h - dp(0.8f), w - r, h - dp(0.8f));
            shapePath.lineTo(r, h - dp(0.8f));
            shapePath.quadTo(dp(0.8f), h - dp(0.8f), dp(0.8f), h - r);
            shapePath.lineTo(dp(0.8f), h * 0.5f + notchR);
            shapePath.arcTo(
                    new RectF(
                            dp(0.8f) - notchR,
                            h * 0.5f - notchR,
                            dp(0.8f) + notchR,
                            h * 0.5f + notchR),
                    90f,
                    -180f,
                    false);
            shapePath.lineTo(dp(0.8f), r);
            shapePath.quadTo(dp(0.8f), dp(0.8f), r, dp(0.8f));
            shapePath.close();

            fillPaint.setShader(
                    new LinearGradient(0, 0, w, h, 0xFF1F1B15, 0xFF0E0C0A, Shader.TileMode.CLAMP));
            canvas.drawPath(shapePath, fillPaint);

            // Vintage brass outer frame
            strokePaint.setShader(
                    new LinearGradient(0, 0, w, 0, 0xFFF3D486, 0xFFC5963E, Shader.TileMode.CLAMP));
            strokePaint.setStrokeWidth(dp(1.1f));
            canvas.drawPath(shapePath, strokePaint);

            // Miniature 70mm sprocket perforations along top & bottom rails
            fillPaint.setShader(null);
            fillPaint.setColor(0x55E8C168);
            float perfW = dp(2.4f);
            float perfH = dp(1.3f);
            float startX = notchR + dp(4f);
            float endX = w - notchR - dp(4f);
            for (float px = startX; px < endX - perfW; px += dp(5.5f)) {
                canvas.drawRoundRect(
                        new RectF(px, dp(2.3f), px + perfW, dp(2.3f) + perfH),
                        dp(0.5f),
                        dp(0.5f),
                        fillPaint);
                canvas.drawRoundRect(
                        new RectF(px, h - dp(2.3f) - perfH, px + perfW, h - dp(2.3f)),
                        dp(0.5f),
                        dp(0.5f),
                        fillPaint);
            }

            float padSide = notchR + dp(4.5f);
            float contentLeft = padSide;
            if (hasGlyph()) {
                float gw = dp(heightDp * 0.54f);
                drawRichGlyph(
                        canvas,
                        spec.glyph,
                        contentLeft + gw * 0.42f,
                        h * 0.5f,
                        h * 0.25f,
                        true,
                        true);
                contentLeft += gw;
            }
            drawStackedTypography(
                    canvas,
                    contentLeft,
                    w - padSide,
                    dp(3.8f),
                    h - dp(3.8f),
                    0xFFF7DF9C,
                    0xFFD0A854);
        }

        /** Style 3: Aurora Liquid Glass — Multi-stop iridescent rim + glossy meniscus highlight. */
        private void drawAuroraGlassBadge(Canvas canvas, float w, float h) {
            float rad = h * 0.48f;
            int[] rimColors = auroraRimColors(spec.accentArgb);
            fillPaint.setShader(
                    new LinearGradient(
                            0,
                            0,
                            w,
                            h,
                            blendAlpha(rimColors[0], 0x58),
                            blendAlpha(rimColors[2], 0x3A),
                            Shader.TileMode.CLAMP));
            canvas.drawRoundRect(boxRect, rad, rad, fillPaint);

            // Dark translucent glass depth core
            fillPaint.setShader(
                    new LinearGradient(0, 0, 0, h, 0x550F1422, 0xCC0D111C, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(boxRect, rad, rad, fillPaint);

            // Curved upper glass specular meniscus arc
            fillPaint.setShader(
                    new LinearGradient(
                            0,
                            dp(1.5f),
                            0,
                            h * 0.44f,
                            0x52FFFFFF,
                            0x00FFFFFF,
                            Shader.TileMode.CLAMP));
            canvas.drawRoundRect(
                    new RectF(dp(4.5f), dp(1.8f), w - dp(4.5f), h * 0.46f),
                    rad * 0.85f,
                    rad * 0.85f,
                    fillPaint);

            // Full diagonal iridescent rim stroke
            strokePaint.setShader(
                    new LinearGradient(0, 0, w, h, rimColors, null, Shader.TileMode.CLAMP));
            strokePaint.setStrokeWidth(dp(1.25f));
            canvas.drawRoundRect(boxRect, rad, rad, strokePaint);
            strokePaint.setShader(null);

            float padH = dp(heightDp >= 24 ? 10f : 7.5f);
            float contentLeft = padH;
            if (hasGlyph()) {
                float gw = dp(heightDp * 0.58f);
                drawRichGlyph(
                        canvas,
                        spec.glyph,
                        contentLeft + gw * 0.42f,
                        h * 0.5f,
                        h * 0.28f,
                        false,
                        true);
                contentLeft += gw;
            }
            drawStackedTypography(
                    canvas,
                    contentLeft,
                    w - padH,
                    boxRect.top + dp(1),
                    boxRect.bottom - dp(1),
                    0xFFFFFFFF,
                    blendWithWhite(spec.accentArgb, 0.45f));
        }

        /** Style 4: Titanium Blade — 45° chamfered octagonal brushed titanium + micro-rivets + status LED. */
        private void drawTitaniumBladeBadge(Canvas canvas, float w, float h) {
            float cut = dp(Math.max(4.5f, heightDp * 0.20f));
            float ins = dp(0.9f);
            shapePath.reset();
            shapePath.moveTo(ins + cut, ins);
            shapePath.lineTo(w - ins - cut, ins);
            shapePath.lineTo(w - ins, ins + cut);
            shapePath.lineTo(w - ins, h - ins - cut);
            shapePath.lineTo(w - ins - cut, h - ins);
            shapePath.lineTo(ins + cut, h - ins);
            shapePath.lineTo(ins, h - ins - cut);
            shapePath.lineTo(ins, ins + cut);
            shapePath.close();

            int bgTop = onDarkSurface ? 0xFF2B313D : 0xFFE8ECF3;
            int bgBot = onDarkSurface ? 0xFF151820 : 0xFFD4DBE7;
            fillPaint.setShader(
                    new LinearGradient(0, 0, w, h, bgTop, bgBot, Shader.TileMode.CLAMP));
            canvas.drawPath(shapePath, fillPaint);

            strokePaint.setShader(
                    new LinearGradient(
                            0,
                            0,
                            w,
                            h,
                            onDarkSurface ? 0x99CBD5E1 : 0xAA475569,
                            onDarkSurface ? 0x44475569 : 0x6694A3B8,
                            Shader.TileMode.CLAMP));
            strokePaint.setStrokeWidth(dp(1.1f));
            canvas.drawPath(shapePath, strokePaint);
            strokePaint.setShader(null);

            // Pro-monitor glowing vertical status LED pill near left chamfer
            fillPaint.setShader(null);
            fillPaint.setColor(spec.accentArgb);
            float ledX = cut * 0.92f + dp(2.0f);
            canvas.drawRoundRect(
                    new RectF(ledX, h * 0.25f, ledX + dp(2.4f), h * 0.75f),
                    dp(1.2f),
                    dp(1.2f),
                    fillPaint);

            // Tiny precision corner micro-rivets on right chamfers
            fillPaint.setColor(onDarkSurface ? 0x66CBD5E1 : 0x66475569);
            canvas.drawCircle(w - cut * 0.85f - dp(2.2f), dp(4.0f), dp(1.0f), fillPaint);
            canvas.drawCircle(w - cut * 0.85f - dp(2.2f), h - dp(4.0f), dp(1.0f), fillPaint);

            float contentLeft = ledX + dp(5.5f);
            if (hasGlyph()) {
                float gw = dp(heightDp * 0.54f);
                drawRichGlyph(
                        canvas,
                        spec.glyph,
                        contentLeft + gw * 0.42f,
                        h * 0.5f,
                        h * 0.26f,
                        false,
                        onDarkSurface);
                contentLeft += gw;
            }
            int pCol = onDarkSurface ? 0xFFF1F5F9 : 0xFF0F172A;
            int sCol =
                    onDarkSurface
                            ? blendWithWhite(spec.accentArgb, 0.20f)
                            : darkenColor(spec.accentArgb, 0.65f);
            drawStackedTypography(
                    canvas,
                    contentLeft,
                    w - cut - dp(4.5f),
                    ins + dp(1),
                    h - ins - dp(1),
                    pCol,
                    sCol);
        }

        private void drawStackedTypography(
                Canvas canvas,
                float left,
                float right,
                float top,
                float bottom,
                int primaryCol,
                int secondaryCol) {
            float cx = (left + right) * 0.5f;
            float h = bottom - top;
            boolean hasSub = spec.secondaryText != null && !spec.secondaryText.isEmpty();
            primaryPaint.setShader(null);
            primaryPaint.setColor(primaryCol);
            if (hasSub) {
                drawCenteredText(canvas, spec.primaryText, primaryPaint, cx, top + h * 0.37f);
                secondaryPaint.setColor(secondaryCol);
                drawCenteredText(canvas, spec.secondaryText, secondaryPaint, cx, top + h * 0.77f);
            } else {
                drawCenteredText(canvas, spec.primaryText, primaryPaint, cx, top + h * 0.50f);
            }
        }

        private void drawCenteredText(Canvas canvas, String text, Paint paint, float cx, float cy) {
            if (text == null || text.isEmpty()) return;
            float tw = paint.measureText(text);
            Paint.FontMetrics fm = paint.getFontMetrics();
            canvas.drawText(text, cx - tw * 0.5f, cy - (fm.ascent + fm.descent) * 0.5f, paint);
        }

        private void drawRichGlyph(
                Canvas c,
                int glyph,
                float cx,
                float cy,
                float r,
                boolean monoGold,
                boolean darkSurface) {
            glyphPaint.setShader(null);
            glyphPaint.setStyle(Paint.Style.FILL);
            glyphPaint.setStrokeCap(Paint.Cap.ROUND);
            int color = monoGold ? 0xFFE8C168 : spec.accentArgb;
            switch (glyph) {
                case GLYPH_DUAL_LENS:
                case GLYPH_ATMOS_ARC:
                    {
                        glyphPaint.setColor(
                                monoGold ? 0xFFF3D486 : (darkSurface ? 0xFFF8FAFC : 0xFF1E293B));
                        float boxW = r * 1.85f;
                        float boxH = r * 1.48f;
                        RectF leftHalf =
                                new RectF(
                                        cx - boxW * 0.52f,
                                        cy - boxH * 0.5f,
                                        cx - dp(0.7f),
                                        cy + boxH * 0.5f);
                        RectF rightHalf =
                                new RectF(
                                        cx + dp(0.7f),
                                        cy - boxH * 0.5f,
                                        cx + boxW * 0.52f,
                                        cy + boxH * 0.5f);
                        c.drawRoundRect(leftHalf, dp(1.3f), dp(1.3f), glyphPaint);
                        c.drawRoundRect(rightHalf, dp(1.3f), dp(1.3f), glyphPaint);
                        glyphPaint.setColor(
                                monoGold ? 0xFF15120E : (darkSurface ? 0xFF151924 : 0xFFE2E8F0));
                        c.drawCircle(leftHalf.right, cy, boxH * 0.30f, glyphPaint);
                        c.drawCircle(rightHalf.left, cy, boxH * 0.30f, glyphPaint);
                        break;
                    }
                case GLYPH_STARBURST:
                    {
                        int[] rays = {
                            0xFFFF4D6D, 0xFFFF9F1C, 0xFFFFEA00, 0xFF34D399,
                            0xFF22D3EE, 0xFF60A5FA, 0xFFA78BFA, 0xFFF472B6,
                            0xFFFF6B6B, 0xFFFBBF24, 0xFF38BDF8, 0xFFC084FC
                        };
                        glyphPaint.setStyle(Paint.Style.STROKE);
                        glyphPaint.setStrokeWidth(dp(1.35f));
                        for (int i = 0; i < 12; i++) {
                            double ang = Math.PI * 2.0 * i / 12.0;
                            float inner = (i % 2 == 0) ? r * 0.28f : r * 0.42f;
                            float outer = (i % 2 == 0) ? r * 1.08f : r * 0.84f;
                            glyphPaint.setColor(monoGold ? 0xFFE8C168 : rays[i]);
                            c.drawLine(
                                    (float) (cx + Math.cos(ang) * inner),
                                    (float) (cy + Math.sin(ang) * inner),
                                    (float) (cx + Math.cos(ang) * outer),
                                    (float) (cy + Math.sin(ang) * outer),
                                    glyphPaint);
                        }
                        glyphPaint.setStyle(Paint.Style.FILL);
                        glyphPaint.setColor(monoGold ? 0xFFFFF3C4 : 0xFFFFFFFF);
                        c.drawCircle(cx, cy, dp(1.6f), glyphPaint);
                        break;
                    }
                case GLYPH_OPTICAL_DISC:
                    {
                        // Iridescent concentric optical disc
                        glyphPaint.setStyle(Paint.Style.STROKE);
                        glyphPaint.setStrokeWidth(dp(1.8f));
                        glyphPaint.setColor(color);
                        c.drawCircle(cx, cy, r * 0.86f, glyphPaint);
                        glyphPaint.setStrokeWidth(dp(1.1f));
                        glyphPaint.setColor(monoGold ? 0x99F3D486 : 0xCCA78BFA);
                        c.drawArc(
                                new RectF(
                                        cx - r * 0.62f,
                                        cy - r * 0.62f,
                                        cx + r * 0.62f,
                                        cy + r * 0.62f),
                                -55f,
                                110f,
                                false,
                                glyphPaint);
                        glyphPaint.setColor(monoGold ? 0x88E8C168 : 0xCC34D399);
                        c.drawArc(
                                new RectF(
                                        cx - r * 0.62f,
                                        cy - r * 0.62f,
                                        cx + r * 0.62f,
                                        cy + r * 0.62f),
                                125f,
                                110f,
                                false,
                                glyphPaint);
                        glyphPaint.setStyle(Paint.Style.FILL);
                        glyphPaint.setColor(monoGold ? 0xFFF3D486 : 0xFFF8FAFC);
                        c.drawCircle(cx, cy, dp(1.6f), glyphPaint);
                        break;
                    }
                case GLYPH_WAVE_BARS:
                    {
                        // Multi-band studio VU equalizer with glowing peak dots
                        glyphPaint.setStyle(Paint.Style.STROKE);
                        glyphPaint.setStrokeWidth(dp(1.45f));
                        float[] heights = {0.38f, 0.78f, 1.04f, 0.86f, 0.48f};
                        float step = r * 0.42f;
                        float startX = cx - step * 2f;
                        for (int i = 0; i < heights.length; i++) {
                            float bx = startX + i * step;
                            float bh = r * heights[i];
                            glyphPaint.setColor(color);
                            c.drawLine(bx, cy - bh * 0.72f, bx, cy + bh * 0.72f, glyphPaint);
                            glyphPaint.setStyle(Paint.Style.FILL);
                            glyphPaint.setColor(monoGold ? 0xFFFFF3C4 : 0xFFFFFFFF);
                            c.drawCircle(bx, cy - bh * 0.88f, dp(0.85f), glyphPaint);
                            glyphPaint.setStyle(Paint.Style.STROKE);
                        }
                        break;
                    }
                case GLYPH_PLAY_DOT:
                    {
                        glyphPaint.setColor(color);
                        Path tri = new Path();
                        tri.moveTo(cx - r * 0.45f, cy - r * 0.55f);
                        tri.lineTo(cx + r * 0.68f, cy);
                        tri.lineTo(cx - r * 0.45f, cy + r * 0.55f);
                        tri.close();
                        c.drawPath(tri, glyphPaint);
                        break;
                    }
                default:
                    break;
            }
        }

        private int[] auroraRimColors(int accent) {
            if ("res_4k".equals(spec.id) || "res_8k".equals(spec.id) || "ctr_mkv".equals(spec.id)) {
                return new int[] {0xFFFDE047, 0xFFFB7185, 0xFFC084FC};
            }
            if ("dr_dv".equals(spec.id) || "dr_hdr10plus".equals(spec.id)) {
                return new int[] {0xFF38BDF8, 0xFFA855F7, 0xFFF472B6};
            }
            if ("aud_flac".equals(spec.id)
                    || "src_remux".equals(spec.id)
                    || "vid_av1".equals(spec.id)) {
                return new int[] {0xFF34D399, 0xFF22D3EE, 0xFF818CF8};
            }
            return new int[] {blendWithWhite(accent, 0.30f), 0xFF818CF8, 0xFF38BDF8};
        }

        private int blendWithWhite(int argb, float amount) {
            int r = Color.red(argb);
            int g = Color.green(argb);
            int b = Color.blue(argb);
            int nr = Math.min(255, Math.round(r + (255 - r) * amount));
            int ng = Math.min(255, Math.round(g + (255 - g) * amount));
            int nb = Math.min(255, Math.round(b + (255 - b) * amount));
            return Color.argb(255, nr, ng, nb);
        }

        private int darkenColor(int argb, float factor) {
            int nr = Math.max(0, Math.round(Color.red(argb) * factor));
            int ng = Math.max(0, Math.round(Color.green(argb) * factor));
            int nb = Math.max(0, Math.round(Color.blue(argb) * factor));
            return Color.argb(255, nr, ng, nb);
        }
    }

    // -------------------------------------------------------------------------
    // Settings Bottom Sheet & Live Showcase Preview Sheet
    // -------------------------------------------------------------------------

    static void showMediaBadgeSettingsSheet(final MainActivity a, final Runnable onChanged) {
        if (a == null) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final LinearLayout box = a.vertical();
        box.setPadding(0, a.dp(4), 0, a.dp(12));

        final MobileBottomSheet.SheetHandle[] handleRef = {null};
        final Runnable notifyChanged =
                () -> {
                    if (onChanged != null) onChanged.run();
                };

        // 1. 5 Core Visibility Toggles matching user screenshots
        LinearLayout togglesCard = a.vertical();
        togglesCard.setBackground(MobileTheme.cardBg(a, 16));
        togglesCard.setPadding(a.dp(14), a.dp(4), a.dp(14), a.dp(4));
        togglesCard.addView(
                buildToggleRow(
                        a,
                        p,
                        "部分媒体徽章隐藏",
                        "隐藏 SDR / 容器格式 / 2.0 声道等次要标签",
                        Prefs.MEDIA_BADGE_HIDE_PARTIAL,
                        false,
                        notifyChanged));
        addHairlineDivider(a, p, togglesCard);
        togglesCard.addView(
                buildToggleRow(
                        a,
                        p,
                        "启用媒体徽章",
                        "总开关，开启后按所选徽章包渲染规格标志",
                        Prefs.MEDIA_BADGE_ENABLED,
                        true,
                        notifyChanged));
        addHairlineDivider(a, p, togglesCard);
        togglesCard.addView(
                buildToggleRow(
                        a,
                        p,
                        "在播放器中显示",
                        "在视频播放界面展示分辨率 / HDR / 音轨徽章",
                        Prefs.MEDIA_BADGE_SHOW_IN_PLAYER,
                        true,
                        notifyChanged));
        addHairlineDivider(a, p, togglesCard);
        togglesCard.addView(
                buildToggleRow(
                        a,
                        p,
                        "随播放控件显示或隐藏",
                        "关闭后控件收起时仍保留轻量化徽章条",
                        Prefs.MEDIA_BADGE_FOLLOW_PLAYER_CONTROLS,
                        true,
                        notifyChanged));
        addHairlineDivider(a, p, togglesCard);
        togglesCard.addView(
                buildToggleRow(
                        a,
                        p,
                        "在资源卡片中显示",
                        "在详情页与选集资源卡片上展示媒体徽章",
                        Prefs.MEDIA_BADGE_SHOW_IN_CARDS,
                        true,
                        notifyChanged));
        box.addView(togglesCard, new LinearLayout.LayoutParams(-1, -2));

        a.gap(box, 14);

        // 2. External Badge Pack Import Card (URL + Local ZIP/JSON)
        LinearLayout importCard = a.vertical();
        importCard.setBackground(MobileTheme.cardBg(a, 16));
        importCard.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));

        TextView importHdr = a.text("导入外部徽章包", 13.5f, p.textPrimary);
        importHdr.setTypeface(null, Typeface.BOLD);
        importCard.addView(importHdr);
        TextView importSub = a.text("兼容标准 JSON 清单、ZIP 图标包，以及静态徽章展示网页链接", 11.5f, p.textSecondary);
        importSub.setPadding(0, a.dp(3), 0, a.dp(10));
        importCard.addView(importSub);

        final EditText urlInput = new EditText(a);
        urlInput.setTag("media-badge-url-input");
        urlInput.setHint("粘贴徽章包链接（支持 JSON / ZIP / 网页）");
        urlInput.setTextColor(p.textPrimary);
        urlInput.setHintTextColor(p.textTertiary);
        urlInput.setTextSize(13.5f);
        urlInput.setMinLines(2);
        urlInput.setMaxLines(3);
        urlInput.setGravity(Gravity.TOP | Gravity.START);
        urlInput.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_URI
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        urlInput.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        GradientDrawable inputBg = a.bg(p.isDark ? 0xFF1A1E28 : 0xFFF3F5F8, 12);
        inputBg.setStroke(MobileTheme.hairlinePx(a), p.hairline);
        urlInput.setBackground(inputBg);
        importCard.addView(urlInput, new LinearLayout.LayoutParams(-1, -2));

        final TextView importStatus = a.text("", 12f, p.textSecondary);
        importStatus.setPadding(a.dp(2), a.dp(7), a.dp(2), 0);
        importStatus.setVisibility(View.GONE);
        importCard.addView(importStatus);

        a.gap(importCard, 10);
        LinearLayout importBtnRow = a.row();
        importBtnRow.setGravity(Gravity.CENTER_VERTICAL);

        final TextView urlImportBtn = a.text("链接导入", 13.5f, p.accentOnFill);
        urlImportBtn.setTag("media-badge-url-import-btn");
        urlImportBtn.setTypeface(null, Typeface.BOLD);
        urlImportBtn.setGravity(Gravity.CENTER);
        urlImportBtn.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10));
        urlImportBtn.setBackground(MobileTheme.accentPillBg(a, 12));
        MobileMotion.bindPress(urlImportBtn, 0.96f);

        final TextView localImportBtn = a.text("本地文件 (.zip/.json)", 13f, p.textPrimary);
        localImportBtn.setTag("media-badge-local-import-btn");
        localImportBtn.setTypeface(null, Typeface.BOLD);
        localImportBtn.setGravity(Gravity.CENTER);
        localImportBtn.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        localImportBtn.setBackground(MobileTheme.subtleBg(a, 12));
        MobileMotion.bindPress(localImportBtn, 0.96f);

        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(0, -2, 1f);
        uLp.rightMargin = a.dp(8);
        importBtnRow.addView(urlImportBtn, uLp);
        importBtnRow.addView(localImportBtn, new LinearLayout.LayoutParams(0, -2, 1.15f));
        importCard.addView(importBtnRow, new LinearLayout.LayoutParams(-1, -2));
        box.addView(importCard, new LinearLayout.LayoutParams(-1, -2));

        a.gap(box, 14);

        // 3. Built-in 4 Styles + Imported External Packs List
        final LinearLayout packListHost = a.vertical();
        box.addView(packListHost, new LinearLayout.LayoutParams(-1, -2));

        final Runnable[] rebuildPackListRef = {null};
        rebuildPackListRef[0] =
                () -> {
                    packListHost.removeAllViews();
                    String curActive = activePackId(a);

                    TextView builtinTitle =
                            a.text(
                                    "内置徽章方案（" + BUILTIN_PACKS.size() + " 套精选风格）",
                                    12.5f,
                                    p.textSecondary);
                    builtinTitle.setTypeface(null, Typeface.BOLD);
                    builtinTitle.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
                    packListHost.addView(builtinTitle);

                    LinearLayout builtinCard = a.vertical();
                    builtinCard.setBackground(MobileTheme.cardBg(a, 16));
                    builtinCard.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
                    for (int i = 0; i < BUILTIN_PACKS.size(); i++) {
                        final BuiltinPackMeta meta = BUILTIN_PACKS.get(i);
                        boolean selected = meta.id.equals(curActive);
                        builtinCard.addView(
                                buildBuiltinPackRow(
                                        a,
                                        p,
                                        meta,
                                        selected,
                                        () -> {
                                            setActivePackId(a, meta.id);
                                            rebuildPackListRef[0].run();
                                            notifyChanged.run();
                                        }));
                        if (i + 1 < BUILTIN_PACKS.size()) {
                            addHairlineDivider(a, p, builtinCard);
                        }
                    }
                    packListHost.addView(builtinCard, new LinearLayout.LayoutParams(-1, -2));

                    List<ImportedPack> imported = loadImportedPacks(a);
                    if (!imported.isEmpty()) {
                        a.gap(packListHost, 12);
                        TextView extTitle =
                                a.text("已导入徽章包（" + imported.size() + "）", 12.5f, p.textSecondary);
                        extTitle.setTypeface(null, Typeface.BOLD);
                        extTitle.setPadding(a.dp(4), 0, a.dp(4), a.dp(8));
                        packListHost.addView(extTitle);

                        LinearLayout extCard = a.vertical();
                        extCard.setBackground(MobileTheme.cardBg(a, 16));
                        extCard.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
                        for (int i = 0; i < imported.size(); i++) {
                            final ImportedPack pack = imported.get(i);
                            boolean selected = pack.id.equals(curActive);
                            extCard.addView(
                                    buildImportedPackRow(
                                            a,
                                            p,
                                            pack,
                                            selected,
                                            () -> {
                                                setActivePackId(a, pack.id);
                                                rebuildPackListRef[0].run();
                                                notifyChanged.run();
                                            },
                                            () -> {
                                                if (pack.sourceUrl.isEmpty()) return;
                                                importStatus.setVisibility(View.VISIBLE);
                                                importStatus.setTextColor(p.textSecondary);
                                                importStatus.setText("正在更新「" + pack.name + "」…");
                                                a.worker.execute(
                                                        () -> {
                                                            try {
                                                                ImportedPack updated =
                                                                        importFromUrl(
                                                                                pack.sourceUrl,
                                                                                packsRootDir(a),
                                                                                pack.id);
                                                                upsertImportedPack(a, updated);
                                                                a.runOnUiThread(
                                                                        () -> {
                                                                            importStatus
                                                                                    .setTextColor(
                                                                                            0xFF22C55E);
                                                                            importStatus.setText(
                                                                                    "✓ 已更新「"
                                                                                            + updated.name
                                                                                            + "」（"
                                                                                            + updated.badgeCount
                                                                                            + " 个徽章）");
                                                                            rebuildPackListRef[0]
                                                                                    .run();
                                                                            notifyChanged.run();
                                                                        });
                                                            } catch (Exception err) {
                                                                final String msg =
                                                                        err.getMessage() == null
                                                                                ? "更新失败"
                                                                                : err.getMessage();
                                                                a.runOnUiThread(
                                                                        () -> {
                                                                            importStatus
                                                                                    .setTextColor(
                                                                                            0xFFEF4444);
                                                                            importStatus.setText(
                                                                                    "× " + msg);
                                                                        });
                                                            }
                                                        });
                                            },
                                            () ->
                                                    MobileBottomSheet.showConfirm(
                                                            a,
                                                            "删除徽章包？",
                                                            "将移除「" + pack.name + "」及其本地缓存图标。",
                                                            "确认删除",
                                                            true,
                                                            () -> {
                                                                deleteImportedPack(a, pack.id);
                                                                rebuildPackListRef[0].run();
                                                                notifyChanged.run();
                                                            })));
                            if (i + 1 < imported.size()) {
                                addHairlineDivider(a, p, extCard);
                            }
                        }
                        packListHost.addView(extCard, new LinearLayout.LayoutParams(-1, -2));
                    }
                };
        rebuildPackListRef[0].run();

        urlImportBtn.setOnClickListener(
                v -> {
                    final String raw =
                            urlInput.getText() == null ? "" : urlInput.getText().toString().trim();
                    if (raw.isEmpty()) {
                        importStatus.setVisibility(View.VISIBLE);
                        importStatus.setTextColor(0xFFEF4444);
                        importStatus.setText("× 请先粘贴徽章包或徽章网站链接");
                        return;
                    }
                    urlImportBtn.setEnabled(false);
                    importStatus.setVisibility(View.VISIBLE);
                    importStatus.setTextColor(p.textSecondary);
                    importStatus.setText("正在解析并缓存徽章包…");
                    a.worker.execute(
                            () -> {
                                try {
                                    ImportedPack imported =
                                            importFromUrl(raw, packsRootDir(a), null);
                                    upsertImportedPack(a, imported);
                                    setActivePackId(a, imported.id);
                                    a.runOnUiThread(
                                            () -> {
                                                urlImportBtn.setEnabled(true);
                                                urlInput.setText("");
                                                importStatus.setTextColor(0xFF22C55E);
                                                importStatus.setText(
                                                        "✓ 已导入并启用「"
                                                                + imported.name
                                                                + "」（"
                                                                + imported.badgeCount
                                                                + " 个徽章 · "
                                                                + imported.groupCount
                                                                + " 个分组）");
                                                rebuildPackListRef[0].run();
                                                notifyChanged.run();
                                            });
                                } catch (Exception err) {
                                    final String msg =
                                            err.getMessage() == null ? "导入失败" : err.getMessage();
                                    a.runOnUiThread(
                                            () -> {
                                                urlImportBtn.setEnabled(true);
                                                importStatus.setTextColor(0xFFEF4444);
                                                importStatus.setText("× " + msg);
                                            });
                                }
                            });
                });

        localImportBtn.setOnClickListener(
                v ->
                        a.pickBadgePackFile(
                                uri -> {
                                    if (uri == null) return;
                                    importStatus.setVisibility(View.VISIBLE);
                                    importStatus.setTextColor(p.textSecondary);
                                    importStatus.setText("正在解析本地徽章包…");
                                    a.worker.execute(
                                            () -> {
                                                try {
                                                    byte[] bytes = readUriBytes(a, uri);
                                                    String name = queryUriDisplayName(a, uri);
                                                    ImportedPack imported =
                                                            importFromLocalBytes(
                                                                    bytes, name, packsRootDir(a));
                                                    upsertImportedPack(a, imported);
                                                    setActivePackId(a, imported.id);
                                                    a.runOnUiThread(
                                                            () -> {
                                                                importStatus.setTextColor(
                                                                        0xFF22C55E);
                                                                importStatus.setText(
                                                                        "✓ 已导入「"
                                                                                + imported.name
                                                                                + "」（"
                                                                                + imported.badgeCount
                                                                                + " 个徽章）");
                                                                rebuildPackListRef[0].run();
                                                                notifyChanged.run();
                                                            });
                                                } catch (Exception err) {
                                                    final String msg =
                                                            err.getMessage() == null
                                                                    ? "本地导入失败"
                                                                    : err.getMessage();
                                                    a.runOnUiThread(
                                                            () -> {
                                                                importStatus.setTextColor(
                                                                        0xFFEF4444);
                                                                importStatus.setText("× " + msg);
                                                            });
                                                }
                                            });
                                }));

        a.gap(box, 14);

        // 4. Live Showcase Preview Button ("效果预览")
        LinearLayout previewRow = a.row();
        previewRow.setTag("media-badge-preview-row");
        previewRow.setGravity(Gravity.CENTER_VERTICAL);
        previewRow.setPadding(a.dp(14), a.dp(13), a.dp(14), a.dp(13));
        previewRow.setBackground(MobileTheme.cardBg(a, 16));
        TextView previewLbl = a.text("效果预览", 14.5f, p.textPrimary);
        previewLbl.setTypeface(null, Typeface.BOLD);
        previewRow.addView(previewLbl, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView previewSub = a.text("查看全部徽章与场景组合", 12f, p.textSecondary);
        previewSub.setPadding(0, 0, a.dp(6), 0);
        previewRow.addView(previewSub);
        previewRow.addView(
                MobileIcons.create(a, MobileIcons.IC_CHEVRON_RIGHT, 14f, p.textTertiary),
                new LinearLayout.LayoutParams(a.dp(14), a.dp(14)));
        MobileMotion.bindPress(previewRow, 0.98f);
        previewRow.setOnClickListener(v -> showMediaBadgePreviewSheet(a, activePackId(a)));
        box.addView(previewRow, new LinearLayout.LayoutParams(-1, -2));

        handleRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "媒体徽章",
                        "切换内置风格，或通过链接 / 本地包导入外部徽章",
                        "完成",
                        () -> {
                            if (handleRef[0] != null) handleRef[0].dismiss();
                        },
                        box,
                        true);
    }

    static void showMediaBadgePreviewSheet(final MainActivity a, final String packId) {
        if (a == null) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final String effectivePack =
                (packId == null || packId.trim().isEmpty()) ? activePackId(a) : packId;
        final LinearLayout box = a.vertical();
        box.setPadding(0, a.dp(2), 0, a.dp(14));

        int totalBadges = CATALOG.size();
        int totalGroups = builtinGroupCount();
        String packTitle = "极简纯白 · Marco Movie";
        if (isBuiltinPack(effectivePack)) {
            for (BuiltinPackMeta m : BUILTIN_PACKS) {
                if (m.id.equals(effectivePack)) {
                    packTitle = m.name;
                    break;
                }
            }
        } else {
            for (ImportedPack ip : loadImportedPacks(a)) {
                if (ip.id.equals(effectivePack)) {
                    packTitle = ip.name;
                    totalBadges = Math.max(ip.badgeCount, totalBadges);
                    totalGroups = Math.max(ip.groupCount, totalGroups);
                    break;
                }
            }
        }

        TextView countTv =
                a.text(
                        totalBadges + " 个徽章 · " + totalGroups + " 个分组 · 当前：" + packTitle,
                        13f,
                        p.textSecondary);
        countTv.setPadding(a.dp(2), 0, a.dp(2), a.dp(12));
        box.addView(countTv);

        // 5 Canonical Showcase Trays matching the reference sheet
        addShowcaseTray(
                a,
                p,
                box,
                "WEB-DL",
                effectivePack,
                Arrays.asList("res_4k", "src_webdl", "dr_dv", "vid_hevc", "aud_atmos"));
        addShowcaseTray(
                a,
                p,
                box,
                "720P WEB-DL",
                effectivePack,
                Arrays.asList("res_720p", "src_webdl", "dr_sdr", "vid_avc", "ctr_mkv"));
        addShowcaseTray(
                a,
                p,
                box,
                "4K HDR",
                effectivePack,
                Arrays.asList("res_4k", "src_webdl", "dr_hdr10", "aud_atmos"));
        addShowcaseTray(
                a,
                p,
                box,
                "BluRay Remux",
                effectivePack,
                Arrays.asList("res_1080p", "src_bluray", "dr_sdr", "aud_flac", "ctr_mkv"));
        addShowcaseTray(
                a,
                p,
                box,
                "BluRay",
                effectivePack,
                Arrays.asList("res_4k", "src_bluray", "dr_hdr10", "aud_truehd", "ctr_mkv"));

        a.gap(box, 10);
        TextView allTitle = a.text("全部徽章", 15f, p.textPrimary);
        allTitle.setTypeface(null, Typeface.BOLD);
        allTitle.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(8));
        box.addView(allTitle);

        Map<String, List<BadgeSpec>> grouped = new LinkedHashMap<>();
        for (BadgeSpec spec : CATALOG) {
            List<BadgeSpec> bucket = grouped.get(spec.group);
            if (bucket == null) {
                bucket = new ArrayList<>();
                grouped.put(spec.group, bucket);
            }
            bucket.add(spec);
        }
        for (Map.Entry<String, List<BadgeSpec>> entry : grouped.entrySet()) {
            TextView gHdr =
                    a.text(
                            entry.getKey() + " (" + entry.getValue().size() + ")",
                            12.5f,
                            p.textSecondary);
            gHdr.setTypeface(null, Typeface.BOLD);
            gHdr.setPadding(a.dp(2), a.dp(8), a.dp(2), a.dp(6));
            box.addView(gHdr);

            FrameLayout tray = new FrameLayout(a);
            tray.setBackground(a.bg(0xFF12141A, 16));
            tray.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));
            MediaBadgeView.BadgeFlowLayout flow =
                    new MediaBadgeView.BadgeFlowLayout(a, a.dp(6), false);
            for (BadgeSpec spec : entry.getValue()) {
                View plaque =
                        createBadgePlaque(a, spec.id, spec.primaryText, effectivePack, 26, true);
                flow.addView(plaque, new LinearLayout.LayoutParams(-2, a.dp(26)));
            }
            tray.addView(flow, new FrameLayout.LayoutParams(-1, -2));
            box.addView(tray, new LinearLayout.LayoutParams(-1, -2));
        }

        final MobileBottomSheet.SheetHandle[] hRef = {null};
        hRef[0] =
                MobileBottomSheet.showHandle(
                        a,
                        "媒体徽章 · 效果预览",
                        null,
                        "关闭",
                        () -> {
                            if (hRef[0] != null) hRef[0].dismiss();
                        },
                        box,
                        true);
    }

    private static void addShowcaseTray(
            MainActivity a,
            MobileTheme.Palette p,
            LinearLayout parent,
            String title,
            String packId,
            List<String> badgeIds) {
        TextView hdr = a.text(title, 13.5f, p.textPrimary);
        hdr.setTypeface(null, Typeface.BOLD);
        hdr.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(6));
        parent.addView(hdr);

        FrameLayout tray = new FrameLayout(a);
        tray.setBackground(a.bg(0xFF12141A, 18));
        tray.setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11));
        MediaBadgeView.BadgeFlowLayout flow = new MediaBadgeView.BadgeFlowLayout(a, a.dp(6), false);
        for (String id : badgeIds) {
            View plaque = createBadgePlaque(a, id, id, packId, 28, true);
            flow.addView(plaque, new LinearLayout.LayoutParams(-2, a.dp(28)));
        }
        tray.addView(flow, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = a.dp(10);
        parent.addView(tray, lp);
    }

    private static View buildToggleRow(
            final MainActivity a,
            final MobileTheme.Palette p,
            String title,
            String subtitle,
            final String prefKey,
            boolean defaultVal,
            final Runnable onChange) {
        final boolean[] checked = {a.mobilePrefs().getBoolean(prefKey, defaultVal)};
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, a.dp(11), 0, a.dp(11));

        LinearLayout info = a.vertical();
        TextView tTv = a.text(title, 14.5f, p.textPrimary);
        tTv.setTypeface(null, Typeface.BOLD);
        info.addView(tTv);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sTv = a.text(subtitle, 11.5f, p.textSecondary);
            sTv.setPadding(0, a.dp(2), 0, 0);
            info.addView(sTv);
        }
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        final UiWidgets.IosSwitchView sw = new UiWidgets.IosSwitchView(a, checked[0]);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(a.dp(46), a.dp(28));
        swLp.leftMargin = a.dp(10);
        row.addView(sw, swLp);

        MobileMotion.bindPress(row, 0.99f);
        row.setOnClickListener(
                v -> {
                    checked[0] = !checked[0];
                    a.mobilePrefs().edit().putBoolean(prefKey, checked[0]).apply();
                    sw.setChecked(checked[0], true);
                    if (onChange != null) onChange.run();
                });
        return row;
    }

    private static View buildBuiltinPackRow(
            MainActivity a,
            MobileTheme.Palette p,
            BuiltinPackMeta meta,
            boolean selected,
            Runnable onSelect) {
        LinearLayout wrap = a.vertical();
        wrap.setTag("media-badge-pack-" + meta.id);
        wrap.setPadding(a.dp(2), a.dp(10), a.dp(2), a.dp(10));

        LinearLayout top = a.row();
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = a.vertical();
        LinearLayout nameLine = a.row();
        nameLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView nameTv = a.text(meta.name, 14.5f, p.textPrimary);
        nameTv.setTypeface(null, Typeface.BOLD);
        nameLine.addView(nameTv);
        if (DEFAULT_PACK_ID.equals(meta.id)) {
            TextView defPill = a.text("默认", 10f, p.accentOnFill);
            defPill.setTypeface(null, Typeface.BOLD);
            defPill.setPadding(a.dp(6), a.dp(1.5f), a.dp(6), a.dp(1.5f));
            defPill.setBackground(a.bg(p.accent, 999));
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-2, -2);
            dLp.leftMargin = a.dp(6);
            nameLine.addView(defPill, dLp);
        }
        titleCol.addView(nameLine);
        TextView subTv = a.text(meta.subtitle, 11.5f, p.textSecondary);
        subTv.setPadding(0, a.dp(2), 0, 0);
        titleCol.addView(subTv);
        top.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView checkTv = a.text(selected ? "✓" : "", 16f, p.accent);
        checkTv.setTypeface(null, Typeface.BOLD);
        checkTv.setPadding(a.dp(8), 0, a.dp(2), 0);
        top.addView(checkTv);
        wrap.addView(top, new LinearLayout.LayoutParams(-1, -2));

        // Live miniature preview strip on dark tray
        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout tray = a.row();
        tray.setGravity(Gravity.CENTER_VERTICAL);
        tray.setBackground(a.bg(0xFF12141A, 12));
        tray.setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6));
        String[] sampleIds = {"res_4k", "src_webdl", "dr_dv", "dr_hdr10", "vid_hevc", "aud_atmos"};
        for (int i = 0; i < sampleIds.length; i++) {
            View plaque = createBadgePlaque(a, sampleIds[i], sampleIds[i], meta.id, 22, true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, a.dp(22));
            if (i > 0) lp.leftMargin = a.dp(5);
            tray.addView(plaque, lp);
        }
        hsv.addView(tray);
        LinearLayout.LayoutParams hsvLp = new LinearLayout.LayoutParams(-1, -2);
        hsvLp.topMargin = a.dp(8);
        wrap.addView(hsv, hsvLp);

        MobileMotion.bindPress(wrap, 0.985f);
        wrap.setOnClickListener(v -> onSelect.run());
        return wrap;
    }

    private static View buildImportedPackRow(
            MainActivity a,
            MobileTheme.Palette p,
            ImportedPack pack,
            boolean selected,
            Runnable onSelect,
            Runnable onUpdate,
            Runnable onDelete) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(2), a.dp(10), a.dp(2), a.dp(10));

        LinearLayout info = a.vertical();
        TextView nameTv = a.text(pack.name, 14f, p.textPrimary);
        nameTv.setTypeface(null, Typeface.BOLD);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(nameTv);

        String subText =
                pack.badgeCount
                        + " 个徽章 · "
                        + pack.groupCount
                        + " 个分组"
                        + (pack.sourceUrl.isEmpty() ? " · 本地导入" : " · " + pack.sourceUrl);
        TextView subTv = a.text(subText, 11f, p.textSecondary);
        subTv.setMaxLines(2);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        subTv.setPadding(0, a.dp(2), 0, 0);
        info.addView(subTv);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

        if (!pack.sourceUrl.isEmpty()) {
            TextView updBtn = a.text("更新", 12.5f, p.accent);
            updBtn.setTypeface(null, Typeface.BOLD);
            updBtn.setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(6));
            MobileMotion.bindPress(updBtn, 0.94f);
            updBtn.setOnClickListener(v -> onUpdate.run());
            row.addView(updBtn);
        }

        TextView delBtn = a.text("删除", 12.5f, 0xFFEF4444);
        delBtn.setTypeface(null, Typeface.BOLD);
        delBtn.setPadding(a.dp(8), a.dp(6), a.dp(6), a.dp(6));
        MobileMotion.bindPress(delBtn, 0.94f);
        delBtn.setOnClickListener(v -> onDelete.run());
        row.addView(delBtn);

        if (selected) {
            TextView chk = a.text("✓", 15f, p.accent);
            chk.setTypeface(null, Typeface.BOLD);
            chk.setPadding(a.dp(4), 0, a.dp(2), 0);
            row.addView(chk);
        }

        MobileMotion.bindPress(row, 0.985f);
        row.setOnClickListener(v -> onSelect.run());
        return row;
    }

    private static void addHairlineDivider(
            MainActivity a, MobileTheme.Palette p, LinearLayout parent) {
        View div = new View(a);
        div.setBackgroundColor(p.hairline);
        parent.addView(div, new LinearLayout.LayoutParams(-1, MobileTheme.hairlinePx(a)));
    }

    // -------------------------------------------------------------------------
    // Internal Catalog, Parsing, File & HTTP Helpers
    // -------------------------------------------------------------------------

    private static List<BadgeSpec> buildCatalog() {
        List<BadgeSpec> list = new ArrayList<>();
        // Resolution
        list.add(
                new BadgeSpec(
                        "res_8k",
                        "Resolution",
                        "8K",
                        "ULTRA HD",
                        GLYPH_NONE,
                        0xFFF4C553,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "res_4k",
                        "Resolution",
                        "4K",
                        "ULTRA HD",
                        GLYPH_NONE,
                        0xFFF4C553,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "res_2k",
                        "Resolution",
                        "2K",
                        "QUAD HD",
                        GLYPH_NONE,
                        0xFF38BDF8,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "res_1080p",
                        "Resolution",
                        "1080",
                        "FULL HD",
                        GLYPH_NONE,
                        0xFF38BDF8,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "res_720p",
                        "Resolution",
                        "720P",
                        "HD",
                        GLYPH_NONE,
                        0xFF94A3B8,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "res_sd", "Resolution", "SD", "480P", GLYPH_NONE, 0xFF94A3B8, false, true));

        // Source
        list.add(
                new BadgeSpec(
                        "src_remux",
                        "Source",
                        "REMUX",
                        "LOSSLESS",
                        GLYPH_OPTICAL_DISC,
                        0xFF34D399,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "src_bluray",
                        "Source",
                        "Blu-ray",
                        "DISC",
                        GLYPH_OPTICAL_DISC,
                        0xFF38BDF8,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "src_webdl", "Source", "WEB-DL", "", GLYPH_NONE, 0xFFE2E8F0, false, false));
        list.add(
                new BadgeSpec(
                        "src_webrip",
                        "Source",
                        "WEBRip",
                        "",
                        GLYPH_NONE,
                        0xFF2DD4BF,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "src_hdtv", "Source", "HDTV", "", GLYPH_NONE, 0xFF60A5FA, false, true));

        // Dynamic Range
        list.add(
                new BadgeSpec(
                        "dr_dv",
                        "Dynamic Range",
                        "DOLBY",
                        "VISION",
                        GLYPH_DUAL_LENS,
                        0xFFA78BFA,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hdr10plus",
                        "Dynamic Range",
                        "HDR10+",
                        "DYNAMIC",
                        GLYPH_STARBURST,
                        0xFFC084FC,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hdr10",
                        "Dynamic Range",
                        "HDR10",
                        "",
                        GLYPH_STARBURST,
                        0xFF60A5FA,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hlg",
                        "Dynamic Range",
                        "HLG",
                        "HDR",
                        GLYPH_STARBURST,
                        0xFF38BDF8,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hdr",
                        "Dynamic Range",
                        "HDR",
                        "VIVID",
                        GLYPH_STARBURST,
                        0xFF60A5FA,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_sdr",
                        "Dynamic Range",
                        "SDR",
                        "STANDARD",
                        GLYPH_NONE,
                        0xFF94A3B8,
                        false,
                        true));

        // Video Codec
        list.add(
                new BadgeSpec(
                        "vid_av1",
                        "Video Codec",
                        "AV1",
                        "NEXT-GEN",
                        GLYPH_NONE,
                        0xFF34D399,
                        true,
                        false));
        list.add(
                new BadgeSpec(
                        "vid_hevc",
                        "Video Codec",
                        "H.265",
                        "HEVC",
                        GLYPH_NONE,
                        0xFF3B82F6,
                        true,
                        false));
        list.add(
                new BadgeSpec(
                        "vid_vp9",
                        "Video Codec",
                        "VP9",
                        "VIDEO",
                        GLYPH_NONE,
                        0xFF818CF8,
                        true,
                        true));
        list.add(
                new BadgeSpec(
                        "vid_avc",
                        "Video Codec",
                        "H.264",
                        "AVC",
                        GLYPH_NONE,
                        0xFF64748B,
                        true,
                        false));

        // Audio Codec
        list.add(
                new BadgeSpec(
                        "aud_atmos",
                        "Audio Codec",
                        "DOLBY",
                        "ATMOS",
                        GLYPH_ATMOS_ARC,
                        0xFF38BDF8,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dtsx",
                        "Audio Codec",
                        "DTS:X",
                        "SPATIAL",
                        GLYPH_WAVE_BARS,
                        0xFFF59E0B,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_truehd",
                        "Audio Codec",
                        "TrueHD",
                        "",
                        GLYPH_WAVE_BARS,
                        0xFF3B82F6,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dtshd_ma",
                        "Audio Codec",
                        "DTS-HD",
                        "MASTER",
                        GLYPH_WAVE_BARS,
                        0xFFF97316,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dtshd",
                        "Audio Codec",
                        "DTS-HD",
                        "",
                        GLYPH_WAVE_BARS,
                        0xFFFB923C,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dts",
                        "Audio Codec",
                        "DTS",
                        "DIGITAL",
                        GLYPH_WAVE_BARS,
                        0xFFFBBF24,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_ddp",
                        "Audio Codec",
                        "DD+",
                        "E-AC3",
                        GLYPH_DUAL_LENS,
                        0xFF60A5FA,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dd",
                        "Audio Codec",
                        "DD",
                        "AC3",
                        GLYPH_DUAL_LENS,
                        0xFF94A3B8,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "aud_flac",
                        "Audio Codec",
                        "FLAC",
                        "LOSSLESS",
                        GLYPH_WAVE_BARS,
                        0xFF22C55E,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_lpcm",
                        "Audio Codec",
                        "LPCM",
                        "UNCOMP",
                        GLYPH_WAVE_BARS,
                        0xFF2DD4BF,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_opus",
                        "Audio Codec",
                        "OPUS",
                        "AUDIO",
                        GLYPH_WAVE_BARS,
                        0xFF818CF8,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "aud_aac", "Audio Codec", "AAC", "", GLYPH_NONE, 0xFF94A3B8, false, true));

        // Audio Channels
        list.add(
                new BadgeSpec(
                        "ch_7_1",
                        "Audio Channels",
                        "7.1",
                        "CH",
                        GLYPH_NONE,
                        0xFF38BDF8,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "ch_5_1",
                        "Audio Channels",
                        "5.1",
                        "CH",
                        GLYPH_NONE,
                        0xFF60A5FA,
                        false,
                        false));
        list.add(
                new BadgeSpec(
                        "ch_2_0",
                        "Audio Channels",
                        "2.0",
                        "STEREO",
                        GLYPH_NONE,
                        0xFF94A3B8,
                        false,
                        true));

        // Container
        list.add(
                new BadgeSpec(
                        "ctr_mkv",
                        "Container",
                        "MKV",
                        "MATROSKA",
                        GLYPH_NONE,
                        0xFFF59E0B,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "ctr_mp4",
                        "Container",
                        "MP4",
                        "MPEG-4",
                        GLYPH_NONE,
                        0xFF60A5FA,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "ctr_ts",
                        "Container",
                        "TS",
                        "STREAM",
                        GLYPH_NONE,
                        0xFF94A3B8,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "ctr_iso",
                        "Container",
                        "ISO",
                        "BDMV",
                        GLYPH_OPTICAL_DISC,
                        0xFF34D399,
                        false,
                        true));

        // Streaming Platform
        list.add(
                new BadgeSpec(
                        "plt_nf",
                        "Platform",
                        "NF",
                        "NETFLIX",
                        GLYPH_PLAY_DOT,
                        0xFFEF4444,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "plt_amzn",
                        "Platform",
                        "AMZN",
                        "PRIME",
                        GLYPH_PLAY_DOT,
                        0xFF38BDF8,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "plt_atvp",
                        "Platform",
                        "ATVP",
                        "APPLE TV+",
                        GLYPH_PLAY_DOT,
                        0xFFE2E8F0,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "plt_dsnp",
                        "Platform",
                        "DSNP",
                        "DISNEY+",
                        GLYPH_PLAY_DOT,
                        0xFF60A5FA,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "plt_max",
                        "Platform",
                        "MAX",
                        "HBO",
                        GLYPH_PLAY_DOT,
                        0xFFA855F7,
                        false,
                        true));
        list.add(
                new BadgeSpec(
                        "plt_bili",
                        "Platform",
                        "BILI",
                        "BILIBILI",
                        GLYPH_PLAY_DOT,
                        0xFFF472B6,
                        false,
                        true));
        return Collections.unmodifiableList(list);
    }

    private static Map<String, BadgeSpec> buildCatalogIndex(List<BadgeSpec> catalog) {
        Map<String, BadgeSpec> m = new HashMap<>();
        for (BadgeSpec s : catalog) m.put(s.id, s);
        return Collections.unmodifiableMap(m);
    }

    private static Set<String> buildSecondaryIds() {
        Set<String> s = new HashSet<>();
        for (BadgeSpec spec : CATALOG) {
            if (spec.secondaryPriority) s.add(spec.id);
        }
        return Collections.unmodifiableSet(s);
    }

    private static Map<String, String> buildAliasMap() {
        Map<String, String> m = new HashMap<>();
        putAliases(m, "res_8k", "8k", "4320p", "uhd8k", "8kuhd");
        putAliases(m, "res_4k", "4k", "2160p", "uhd", "ultrahd", "4kultrahd", "4kuhd");
        putAliases(m, "res_2k", "2k", "1440p", "qhd", "wqhd");
        putAliases(m, "res_1080p", "1080p", "1080", "1080i", "fhd", "fullhd", "1080fullhd");
        putAliases(m, "res_720p", "720p", "720", "hd720", "720phd");
        putAliases(m, "res_sd", "sd", "480p", "576p");
        putAliases(m, "src_remux", "remux", "bdremux", "uhdremux", "blurayremux");
        putAliases(m, "src_bluray", "bluray", "bd", "bdrip", "brrip", "bluraydisc", "uhdbluray");
        putAliases(m, "src_webdl", "webdl", "web", "web_dl");
        putAliases(m, "src_webrip", "webrip", "web_rip");
        putAliases(m, "src_hdtv", "hdtv", "hdtvrip");
        putAliases(m, "dr_dv", "dv", "dovi", "dolbyvision", "dolby_vision");
        putAliases(m, "dr_hdr10plus", "hdr10plus", "hdr10_plus", "hdr10p");
        putAliases(m, "dr_hdr10", "hdr10", "hdr_10");
        putAliases(m, "dr_hlg", "hlg");
        putAliases(m, "dr_hdr", "hdr", "hdrvivid");
        putAliases(m, "dr_sdr", "sdr", "standarddynamicrange");
        putAliases(m, "vid_av1", "av1", "av01");
        putAliases(m, "vid_hevc", "hevc", "h265", "x265", "h265hevc", "h_265");
        putAliases(m, "vid_vp9", "vp9", "vp09");
        putAliases(m, "vid_avc", "avc", "h264", "x264", "h264avc", "h_264");
        putAliases(m, "aud_atmos", "atmos", "dolbyatmos", "dolby_atmos", "ddpatmos");
        putAliases(m, "aud_dtsx", "dtsx", "dts_x");
        putAliases(m, "aud_truehd", "truehd", "dolbytruehd", "true_hd");
        putAliases(m, "aud_dtshd_ma", "dtshdma", "dtsma", "dtshdmaster", "dts_hd_ma");
        putAliases(m, "aud_dtshd", "dtshd", "dts_hd");
        putAliases(m, "aud_dts", "dts");
        putAliases(m, "aud_ddp", "ddplus", "ddp", "eac3", "ec3", "dolbydigitalplus");
        putAliases(m, "aud_dd", "dd", "ac3", "dolbydigital");
        putAliases(m, "aud_flac", "flac", "flaclossless");
        putAliases(m, "aud_lpcm", "lpcm", "pcm");
        putAliases(m, "aud_opus", "opus");
        putAliases(m, "aud_aac", "aac", "heaac");
        putAliases(m, "ch_7_1", "71", "7_1", "71ch", "8ch");
        putAliases(m, "ch_5_1", "51", "5_1", "51ch", "6ch");
        putAliases(m, "ch_2_0", "20", "2_0", "stereo", "2ch");
        putAliases(m, "ctr_mkv", "mkv", "matroska", "mkvmatroska");
        putAliases(m, "ctr_mp4", "mp4", "mpeg4", "m4v");
        putAliases(m, "ctr_ts", "ts", "m2ts");
        putAliases(m, "ctr_iso", "iso", "bdmv", "bdiso");
        putAliases(m, "plt_nf", "nf", "netflix");
        putAliases(m, "plt_amzn", "amzn", "amazon", "primevideo");
        putAliases(m, "plt_atvp", "atvp", "appletv", "appletvplus");
        putAliases(m, "plt_dsnp", "dsnp", "disney", "disneyplus");
        putAliases(m, "plt_max", "max", "hbomax");
        putAliases(m, "plt_bili", "bili", "bilibili");
        return Collections.unmodifiableMap(m);
    }

    private static void putAliases(Map<String, String> m, String id, String... aliases) {
        m.put(id, id);
        for (String a : aliases) {
            m.put(a, id);
        }
    }

    private static void parseBadgeArray(
            JSONArray arr, String defaultGroup, String baseUrl, List<ParsedBadgeAsset> out) {
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String rawKey =
                    firstNonEmpty(
                            obj.optString("id", ""),
                            obj.optString("key", ""),
                            obj.optString("slug", ""),
                            obj.optString("name", ""),
                            obj.optString("label", ""),
                            obj.optString("tag", ""));
            String ref =
                    firstNonEmpty(
                            obj.optString("url", ""),
                            obj.optString("icon", ""),
                            obj.optString("src", ""),
                            obj.optString("image", ""),
                            obj.optString("file", ""),
                            obj.optString("path", ""));
            if (ref.isEmpty()) continue;
            String resolved = ref.startsWith("data:") ? ref : resolveUrl(baseUrl, ref);
            if (!isSupportedAssetRef(resolved)) continue;
            String canonical = resolveCanonicalBadgeId(rawKey);
            if (canonical == null)
                canonical = resolveCanonicalBadgeId(extractFilenameStem(resolved));
            String key =
                    canonical != null
                            ? canonical
                            : normalizeBadgeKey(
                                    firstNonEmpty(rawKey, extractFilenameStem(resolved)));
            if (key.isEmpty()) continue;
            String group =
                    firstNonEmpty(
                            obj.optString("group", ""),
                            obj.optString("category", ""),
                            defaultGroup,
                            "General");
            String label =
                    firstNonEmpty(obj.optString("label", ""), obj.optString("name", ""), rawKey);
            out.add(new ParsedBadgeAsset(key, canonical, group, label, resolved));
        }
    }

    private static void parseBadgeMap(
            JSONObject map, String defaultGroup, String baseUrl, List<ParsedBadgeAsset> out) {
        Iterator<String> it = map.keys();
        while (it.hasNext()) {
            String k = it.next();
            if ("name".equals(k)
                    || "title".equals(k)
                    || "version".equals(k)
                    || "description".equals(k)
                    || "baseUrl".equals(k)
                    || "base_url".equals(k)
                    || "author".equals(k)) {
                continue;
            }
            Object v = map.opt(k);
            if (v instanceof String) {
                String ref = ((String) v).trim();
                String resolved = ref.startsWith("data:") ? ref : resolveUrl(baseUrl, ref);
                if (!isSupportedAssetRef(resolved)) continue;
                String canonical = resolveCanonicalBadgeId(k);
                String key = canonical != null ? canonical : normalizeBadgeKey(k);
                if (key.isEmpty()) continue;
                out.add(new ParsedBadgeAsset(key, canonical, defaultGroup, k, resolved));
            } else if (v instanceof JSONObject) {
                JSONObject o = (JSONObject) v;
                String ref =
                        firstNonEmpty(
                                o.optString("url", ""),
                                o.optString("icon", ""),
                                o.optString("src", ""),
                                o.optString("image", ""),
                                o.optString("file", ""));
                if (ref.isEmpty()) continue;
                String resolved = ref.startsWith("data:") ? ref : resolveUrl(baseUrl, ref);
                if (!isSupportedAssetRef(resolved)) continue;
                String canonical = resolveCanonicalBadgeId(k);
                String key = canonical != null ? canonical : normalizeBadgeKey(k);
                if (key.isEmpty()) continue;
                String grp = firstNonEmpty(o.optString("group", ""), defaultGroup, "General");
                String lbl = firstNonEmpty(o.optString("label", ""), o.optString("name", ""), k);
                out.add(new ParsedBadgeAsset(key, canonical, grp, lbl, resolved));
            }
        }
    }

    private static List<ParsedBadgeAsset> deduplicateAssets(List<ParsedBadgeAsset> raw) {
        Map<String, ParsedBadgeAsset> byKey = new LinkedHashMap<>();
        for (ParsedBadgeAsset a : raw) {
            if (a == null || a.key == null || a.key.isEmpty()) continue;
            if (!byKey.containsKey(a.key)) {
                byKey.put(a.key, a);
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private static void registerBadgeMapping(
            Map<String, String> badgeToRel,
            Map<String, List<String>> groupToKeys,
            String key,
            String canonicalId,
            String group,
            String relPath) {
        String primaryKey = (canonicalId != null && !canonicalId.isEmpty()) ? canonicalId : key;
        if (primaryKey == null || primaryKey.isEmpty()) return;
        badgeToRel.put(primaryKey, relPath);
        if (key != null && !key.isEmpty() && !key.equals(primaryKey)) {
            badgeToRel.put(key, relPath);
        }
        String safeGroup = (group == null || group.trim().isEmpty()) ? "General" : group.trim();
        List<String> list = groupToKeys.get(safeGroup);
        if (list == null) {
            list = new ArrayList<>();
            groupToKeys.put(safeGroup, list);
        }
        if (!list.contains(primaryKey)) list.add(primaryKey);
    }

    private static void writePackIndex(
            File outFile,
            String packName,
            Map<String, String> badgeToRel,
            Map<String, List<String>> groupToKeys)
            throws IOException {
        try {
            JSONObject root = new JSONObject();
            root.put("name", packName);
            JSONObject entries = new JSONObject();
            for (Map.Entry<String, String> e : badgeToRel.entrySet()) {
                entries.put(e.getKey(), e.getValue());
            }
            root.put("entries", entries);
            JSONObject groups = new JSONObject();
            for (Map.Entry<String, List<String>> g : groupToKeys.entrySet()) {
                JSONArray arr = new JSONArray();
                for (String k : g.getValue()) arr.put(k);
                groups.put(g.getKey(), arr);
            }
            root.put("groups", groups);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (JSONException err) {
            throw new IOException("无法写入徽章包索引", err);
        }
    }

    private static void promoteStagingDir(File stagingDir, File targetDir) throws IOException {
        deleteRecursive(targetDir);
        if (!stagingDir.renameTo(targetDir)) {
            copyRecursive(stagingDir, targetDir);
            deleteRecursive(stagingDir);
        }
    }

    private static File findFileInStaging(File stagingDir, String rel) {
        if (rel == null || rel.isEmpty()) return null;
        File direct = new File(stagingDir, rel);
        if (direct.isFile()) return direct;
        // Also search one level deep for ZIPs that wrap everything in a root folder
        File[] children = stagingDir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    File nested = new File(child, rel);
                    if (nested.isFile()) return nested;
                }
            }
        }
        return null;
    }

    private static String writeDataUriToDir(String dataUri, File dir, String key) {
        if (dataUri == null || !dataUri.startsWith("data:")) return null;
        int comma = dataUri.indexOf(',');
        if (comma < 0) return null;
        String header = dataUri.substring(5, comma).toLowerCase(Locale.ROOT);
        if (!header.contains(";base64")) return null;
        String ext;
        if (header.contains("image/png")) ext = "png";
        else if (header.contains("image/webp")) ext = "webp";
        else if (header.contains("image/jpeg") || header.contains("image/jpg")) ext = "jpg";
        else return null;
        byte[] decoded = decodeBase64(dataUri.substring(comma + 1));
        if (decoded.length == 0 || decoded.length > MAX_ICON_BYTES) return null;
        String fileName = sanitizeFileStem(key) + "." + ext;
        try (FileOutputStream fos = new FileOutputStream(new File(dir, fileName))) {
            fos.write(decoded);
            return fileName;
        } catch (IOException ignored) {
            return null;
        }
    }

    /** Pure-Java Base64 decoder compatible with Android API 23+ and standard JVM tests. */
    static byte[] decodeBase64(String b64) {
        if (b64 == null || b64.isEmpty()) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream((b64.length() * 3) / 4);
        int buf = 0;
        int bits = 0;
        for (int i = 0; i < b64.length(); i++) {
            char c = b64.charAt(i);
            int val;
            if (c >= 'A' && c <= 'Z') val = c - 'A';
            else if (c >= 'a' && c <= 'z') val = c - 'a' + 26;
            else if (c >= '0' && c <= '9') val = c - '0' + 52;
            else if (c == '+' || c == '-') val = 62;
            else if (c == '/' || c == '_') val = 63;
            else if (c == '=') break;
            else continue;
            buf = (buf << 6) | val;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buf >> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    private static final class HttpPayload {
        final int statusCode;
        final String contentType;
        final String finalUrl;
        final byte[] bytes;

        HttpPayload(int statusCode, String contentType, String finalUrl, byte[] bytes) {
            this.statusCode = statusCode;
            this.contentType = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
            this.finalUrl = finalUrl;
            this.bytes = bytes;
        }
    }

    private static HttpPayload fetchUrlBytes(String rawUrl, long maxBytes) throws IOException {
        String curUrl = rawUrl;
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(curUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "MarcoMovie-Android/1.0 (+MediaBadgeImporter)");
            conn.setRequestProperty("Accept", "*/*");
            try {
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) {
                        return new HttpPayload(code, "", curUrl, new byte[0]);
                    }
                    String next = resolveUrl(curUrl, loc.trim());
                    if (!isSafeHttpUrl(next)) {
                        throw new IOException("重定向目标协议不受支持");
                    }
                    curUrl = next;
                    continue;
                }
                String ct = conn.getContentType();
                InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                byte[] body = readStreamBounded(in, maxBytes);
                return new HttpPayload(code, ct, curUrl, body);
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("链接重定向次数过多");
    }

    private static byte[] readStreamBounded(InputStream in, long maxBytes) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0L;
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("文件体积超出限制");
                }
                out.write(buf, 0, n);
            }
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
        }
        return out.toByteArray();
    }

    private static byte[] readUriBytes(Context ctx, Uri uri) throws IOException {
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法读取所选文件");
            return readStreamBounded(in, MAX_ZIP_TOTAL_BYTES);
        }
    }

    private static String queryUriDisplayName(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return "";
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = c.getString(idx);
                    if (name != null && !name.trim().isEmpty()) return name.trim();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        return last == null ? "" : last;
    }

    static boolean isSafeHttpUrl(String raw) {
        if (raw == null) return false;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    static boolean isZipMagic(byte[] data) {
        return data != null
                && data.length >= 4
                && data[0] == 'P'
                && data[1] == 'K'
                && (data[2] == 3 || data[2] == 5 || data[2] == 7);
    }

    private static boolean isSupportedImageExtension(String lowerPath) {
        return lowerPath.endsWith(".png")
                || lowerPath.endsWith(".webp")
                || lowerPath.endsWith(".jpg")
                || lowerPath.endsWith(".jpeg");
    }

    private static boolean isSupportedAssetRef(String ref) {
        if (ref == null || ref.isEmpty()) return false;
        if (ref.startsWith("data:image/")) return true;
        if (isSafeHttpUrl(ref)) return true;
        return isSupportedImageExtension(ref.toLowerCase(Locale.ROOT));
    }

    private static String inferImageExt(String url, String contentType, byte[] bytes) {
        if (bytes != null && bytes.length >= 4) {
            if ((bytes[0] & 0xFF) == 0x89
                    && bytes[1] == 'P'
                    && bytes[2] == 'N'
                    && bytes[3] == 'G') {
                return "png";
            }
            if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
                return "jpg";
            }
            if (bytes.length >= 12
                    && bytes[0] == 'R'
                    && bytes[1] == 'I'
                    && bytes[2] == 'F'
                    && bytes[3] == 'F'
                    && bytes[8] == 'W'
                    && bytes[9] == 'E'
                    && bytes[10] == 'B'
                    && bytes[11] == 'P') {
                return "webp";
            }
        }
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("image/png")) return "png";
        if (ct.contains("image/webp")) return "webp";
        if (ct.contains("image/jpeg") || ct.contains("image/jpg")) return "jpg";
        String low = url == null ? "" : url.toLowerCase(Locale.ROOT);
        int q = low.indexOf('?');
        if (q >= 0) low = low.substring(0, q);
        if (low.endsWith(".png")) return "png";
        if (low.endsWith(".webp")) return "webp";
        if (low.endsWith(".jpg") || low.endsWith(".jpeg")) return "jpg";
        return null;
    }

    private static String resolveUrl(String baseUrl, String ref) {
        if (ref == null) return "";
        String trimmed = ref.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("data:") || isSafeHttpUrl(trimmed)) {
            return trimmed;
        }
        if (baseUrl == null || baseUrl.trim().isEmpty()) return trimmed;
        try {
            return URI.create(baseUrl.trim()).resolve(trimmed).toString();
        } catch (Exception ignored) {
            return trimmed;
        }
    }

    private static String extractFilenameStem(String pathOrUrl) {
        if (pathOrUrl == null || pathOrUrl.isEmpty() || pathOrUrl.startsWith("data:")) return "";
        String s = pathOrUrl;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < s.length()) s = s.substring(slash + 1);
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }

    private static String deriveGroupFromZipPath(String relPath) {
        String[] parts = relPath.split("/");
        if (parts.length >= 2) {
            String candidate = parts[parts.length - 2].trim();
            if (!candidate.isEmpty()
                    && !"icons".equalsIgnoreCase(candidate)
                    && !"badges".equalsIgnoreCase(candidate)) {
                return candidate;
            }
        }
        return "";
    }

    private static String derivePackNameFromUrl(String url, String fallback) {
        if (url == null || url.trim().isEmpty()) return fallback;
        try {
            URI uri = URI.create(url.trim());
            String path = uri.getPath();
            if (path != null) {
                String[] parts = path.split("/");
                for (int i = parts.length - 1; i >= 0; i--) {
                    String seg = parts[i].trim();
                    if (!seg.isEmpty()
                            && !"manifest.json".equalsIgnoreCase(seg)
                            && !"badges.json".equalsIgnoreCase(seg)
                            && !"index.html".equalsIgnoreCase(seg)) {
                        return seg.replaceAll("\\.(zip|json|html?)$", "");
                    }
                }
            }
            if (uri.getHost() != null && !uri.getHost().isEmpty()) return uri.getHost();
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static String sanitizePackId(String id) {
        String cleaned = (id == null ? "" : id.trim()).replaceAll("[^a-zA-Z0-9_-]+", "_");
        return cleaned.isEmpty() ? "pack_custom" : cleaned;
    }

    private static String sanitizeFileStem(String key) {
        String cleaned =
                (key == null ? "" : key.trim().toLowerCase(Locale.ROOT))
                        .replaceAll("[^a-z0-9_-]+", "_");
        return cleaned.isEmpty() ? "badge" : cleaned;
    }

    private static String shortStableHash(String text) {
        int h = 0x811c9dc5;
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            h ^= (b & 0xFF);
            h *= 0x01000193;
        }
        return String.format(Locale.US, "%08x", h);
    }

    private static JSONArray firstArray(JSONObject o, String... keys) {
        for (String k : keys) {
            JSONArray a = o.optJSONArray(k);
            if (a != null) return a;
        }
        return null;
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) return "";
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private static int blendAlpha(int argb, int alpha) {
        return ((alpha & 0xFF) << 24) | (argb & 0x00FFFFFF);
    }

    private static String readFileUtf8(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            return new String(readStreamBounded(fis, 4L * 1024L * 1024L), StandardCharsets.UTF_8);
        }
    }

    private static void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists()) dst.mkdirs();
            File[] files = src.listFiles();
            if (files != null) {
                for (File f : files) {
                    copyRecursive(f, new File(dst, f.getName()));
                }
            }
        } else {
            File p = dst.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            try (FileInputStream fis = new FileInputStream(src);
                    FileOutputStream fos = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            }
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        f.delete();
    }
}
