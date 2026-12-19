// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Multi-style media specification badge pack engine for Android TV.
 *
 * <p>Provides 6 selectable built-in cinema badge styles (matching Android Mobile's 5 signature
 * styles plus TV's classic frameless luminous vector style), backed by bundled 160px pure-white
 * monochrome cinema assets ({@code assets/media_badges/mono_160/}) and custom hardware-safe Canvas
 * vector plaques with zero GPU shadow-layer blur artifacts.
 */
final class TvMediaBadgePacks {
    static final String PACK_MONO_PURE = "builtin:mono_pure";
    static final String PACK_CINEMA_PRISM = "builtin:cinema_prism";
    static final String PACK_IMAX_CELLULOID = "builtin:imax_celluloid";
    static final String PACK_AURORA_GLASS = "builtin:aurora_glass";
    static final String PACK_TITANIUM_BLADE = "builtin:titanium_blade";
    static final String PACK_TV_FRAMELESS = "builtin:tv_frameless";
    static final String DEFAULT_PACK_ID = PACK_MONO_PURE;
    static final String BUNDLED_MONO_ASSET_ROOT = "media_badges/mono_160";

    static final int GLYPH_NONE = 0;
    static final int GLYPH_DUAL_LENS = 1;
    static final int GLYPH_STARBURST = 2;
    static final int GLYPH_OPTICAL_DISC = 3;
    static final int GLYPH_WAVE_BARS = 4;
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

        BadgeSpec(
                String id,
                String group,
                String primaryText,
                String secondaryText,
                int glyph,
                int accentArgb,
                boolean framedBox) {
            this.id = id;
            this.group = group;
            this.primaryText = primaryText;
            this.secondaryText = secondaryText;
            this.glyph = glyph;
            this.accentArgb = accentArgb;
            this.framedBox = framedBox;
        }
    }

    private static final List<BuiltinPackMeta> BUILTIN_PACKS =
            Collections.unmodifiableList(
                    Arrays.asList(
                            new BuiltinPackMeta(
                                    PACK_MONO_PURE,
                                    "极简纯白 · Marco Movie",
                                    "46 枚 160px 透明纯白影院徽章，Apple TV 级极简通透质感",
                                    "默认内置"),
                            new BuiltinPackMeta(
                                    PACK_CINEMA_PRISM,
                                    "影院棱镜精工",
                                    "分体金属箔块 + 芯片针脚 + 彩虹光盘与棱镜仓微雕",
                                    "精工矢量"),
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
                                    "精密硬件"),
                            new BuiltinPackMeta(
                                    PACK_TV_FRAMELESS,
                                    "浮雕霓虹矢量",
                                    "电视端经典无框立体金属渐变徽标与环绕声道星阵",
                                    "TV 经典")));

    private static final List<BadgeSpec> CATALOG = buildCatalog();
    private static final Map<String, BadgeSpec> CATALOG_BY_ID = buildCatalogIndex(CATALOG);
    private static final Map<String, String> ALIAS_MAP = buildAliasMap();

    private static volatile String cachedActivePackId = DEFAULT_PACK_ID;
    private static volatile Map<String, String> bundledMonoIndex;
    private static volatile LruCache<String, Bitmap> iconBitmapCache;
    private static volatile Typeface cachedCondensedBold;
    private static volatile Typeface cachedMediumBold;

    private TvMediaBadgePacks() {}

    static List<BuiltinPackMeta> listBuiltinPacks() {
        return BUILTIN_PACKS;
    }

    static List<BadgeSpec> builtinCatalog() {
        return CATALOG;
    }

    static String normalizePackId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return DEFAULT_PACK_ID;
        String trimmed = raw.trim();
        for (BuiltinPackMeta meta : BUILTIN_PACKS) {
            if (meta.id.equals(trimmed)) return meta.id;
        }
        return DEFAULT_PACK_ID;
    }

    static BuiltinPackMeta metaForPack(String packId) {
        String normalized = normalizePackId(packId);
        for (BuiltinPackMeta meta : BUILTIN_PACKS) {
            if (meta.id.equals(normalized)) return meta;
        }
        return BUILTIN_PACKS.get(0);
    }

    static String activePackId(SharedPreferences prefs) {
        if (prefs == null) return cachedActivePackId;
        String id = normalizePackId(prefs.getString(Prefs.TV_MEDIA_BADGE_PACK, DEFAULT_PACK_ID));
        cachedActivePackId = id;
        return id;
    }

    static String activePackId(Context context) {
        if (context instanceof MainActivity) {
            MainActivity a = (MainActivity) context;
            if (a.prefs != null) return activePackId(a.prefs);
        }
        return cachedActivePackId;
    }

    static void setActivePackId(MainActivity a, String packId) {
        String normalized = normalizePackId(packId);
        cachedActivePackId = normalized;
        if (a != null && a.prefs != null) {
            a.prefs.edit().putString(Prefs.TV_MEDIA_BADGE_PACK, normalized).apply();
        }
    }

    static String activePackDisplayName(MainActivity a) {
        return metaForPack(activePackId(a)).name;
    }

    static String resolveCanonicalBadgeId(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (CATALOG_BY_ID.containsKey(trimmed)) return trimmed;
        String upper = trimmed.toUpperCase(Locale.ROOT);
        // Handle compound labels like "DV · Atmos", "TrueHD 7.1", "DD+ 5.1", "AAC 2.0"
        if (upper.contains("DOLBY VISION")
                || upper.startsWith("DOLBY P")
                || upper.contains("DV ·")
                || upper.contains("DV·")
                || "DV".equals(upper)) {
            return "dr_dv";
        }
        if (upper.contains("HDR10+")) return "dr_hdr10plus";
        if (upper.contains("HDR10")) return "dr_hdr10";
        if (upper.contains("HLG")) return "dr_hlg";
        if (upper.contains("HDR")) return "dr_hdr";
        if (upper.contains("ATMOS")) return "aud_atmos";
        if (upper.contains("DTS:X") || upper.contains("DTSX")) return "aud_dtsx";
        if (upper.contains("DTS-HD MA") || upper.contains("DTSHD MA")) return "aud_dtshd_ma";
        if (upper.contains("DTS-HD") || upper.contains("DTSHD")) return "aud_dtshd";
        if (upper.startsWith("DTS")) return "aud_dts";
        if (upper.contains("TRUEHD") || upper.contains("TRUE-HD")) return "aud_truehd";
        if (upper.contains("DD+") || upper.contains("EAC3") || upper.contains("E-AC3")) {
            return "aud_ddp";
        }
        if ("DD".equals(upper)
                || upper.startsWith("DD ")
                || upper.startsWith("DD5")
                || upper.contains("AC3")
                || upper.contains("DOLBY AUDIO")) {
            return "aud_dd";
        }
        if (upper.contains("FLAC")) return "aud_flac";
        if (upper.contains("LPCM") || upper.contains("PCM")) return "aud_lpcm";
        if (upper.contains("OPUS")) return "aud_opus";
        if (upper.contains("AAC")) return "aud_aac";
        if (upper.startsWith("8K") || upper.contains("4320")) return "res_8k";
        if (upper.startsWith("4K") || upper.contains("2160") || "UHD".equals(upper)) {
            return "res_4k";
        }
        if (upper.startsWith("2K") || upper.contains("1440") || "QHD".equals(upper)) {
            return "res_2k";
        }
        if (upper.startsWith("1080") || "FHD".equals(upper)) return "res_1080p";
        if (upper.startsWith("720")) return "res_720p";
        if ("SD".equals(upper) || upper.startsWith("480") || upper.startsWith("576")) {
            return "res_sd";
        }
        if (upper.contains("HEVC") || upper.contains("H.265") || upper.contains("H265")) {
            return "vid_hevc";
        }
        if (upper.contains("H.264") || upper.contains("H264") || upper.contains("AVC")) {
            return "vid_avc";
        }
        if (upper.contains("AV1") || upper.contains("AV01")) return "vid_av1";
        if (upper.contains("VP9") || upper.contains("VP09")) return "vid_vp9";
        if (upper.contains("REMUX")) return "src_remux";
        if (upper.contains("BLURAY") || upper.contains("BLU-RAY") || upper.contains("原盘")) {
            return "src_bluray";
        }
        if (upper.contains("WEB-DL") || upper.contains("WEBDL")) return "src_webdl";
        if (upper.contains("WEBRIP")) return "src_webrip";
        if (upper.contains("HDTV")) return "src_hdtv";
        if (upper.contains("ISO") || upper.contains("BDMV")) return "ctr_iso";
        if (upper.contains("MKV") || upper.contains("MATROSKA")) return "ctr_mkv";
        if (upper.contains("MP4") || upper.contains("M4V")) return "ctr_mp4";

        String key = normalizeBadgeKey(trimmed);
        return ALIAS_MAP.get(key);
    }

    static List<String> resolveBundledMonoIdsForLabel(String rawLabel) {
        if (rawLabel == null || rawLabel.trim().isEmpty()) return Collections.emptyList();
        String trimmed = rawLabel.trim();
        String upper = trimmed.toUpperCase(Locale.ROOT);
        List<String> ids = new ArrayList<>(2);
        String primary = resolveCanonicalBadgeId(trimmed);
        if (primary != null) {
            ids.add(primary);
            // Compound TV HUD badges such as "DV · ATMOS" or "TrueHD 7.1" render both monochrome
            // icons side-by-side cleanly when using the bundled pure-white pack.
            if ("dr_dv".equals(primary) && upper.contains("ATMOS")) {
                ids.add("aud_atmos");
            } else {
                String ch = TvSpecBadgeView.extractChannelLayout(trimmed);
                if ("7.1".equals(ch) && !"ch_7_1".equals(primary)) ids.add("ch_7_1");
                else if ("5.1".equals(ch) && !"ch_5_1".equals(primary)) ids.add("ch_5_1");
                else if ("2.0".equals(ch) && !"ch_2_0".equals(primary)) ids.add("ch_2_0");
            }
        }
        return ids;
    }

    static BadgeSpec resolveSpecForLabel(String rawLabel) {
        String trimmed = rawLabel == null ? "" : rawLabel.trim();
        String upper = trimmed.toUpperCase(Locale.ROOT);
        String id = resolveCanonicalBadgeId(trimmed);
        if (id != null) {
            BadgeSpec base = CATALOG_BY_ID.get(id);
            if (base != null) {
                if ("dr_dv".equals(id) && upper.contains("ATMOS")) {
                    return new BadgeSpec(
                            "dr_dv",
                            "Dynamic Range",
                            "DOLBY",
                            "VISION · ATMOS",
                            GLYPH_DUAL_LENS,
                            0xFFA78BFA,
                            false);
                }
                String ch = TvSpecBadgeView.extractChannelLayout(trimmed);
                if (!ch.isEmpty() && id.startsWith("aud_")) {
                    return new BadgeSpec(
                            base.id,
                            base.group,
                            base.primaryText,
                            ch,
                            base.glyph,
                            base.accentArgb,
                            base.framedBox);
                }
                return base;
            }
        }
        int kind = TvSpecBadgeView.classifyKind(trimmed);
        String formatted = TvSpecBadgeView.formatDisplayText(trimmed, kind);
        if (formatted.isEmpty()) formatted = trimmed;
        int accent = 0xFF94A3B8;
        int glyph = GLYPH_NONE;
        if (kind == TvSpecBadgeView.KIND_LIVE) {
            accent = 0xFFF87171;
            glyph = GLYPH_PLAY_DOT;
        } else if (kind == TvSpecBadgeView.KIND_ENGINE) {
            accent = 0xFF38BDF8;
        }
        return new BadgeSpec("custom", "General", formatted, "", glyph, accent, false);
    }

    private static String normalizeBadgeKey(String raw) {
        if (raw == null) return "";
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        lower = lower.replace("+", "plus").replace(":", "").replace("-", "").replace(".", "");
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static LruCache<String, Bitmap> bitmapCache() {
        LruCache<String, Bitmap> cache = iconBitmapCache;
        if (cache == null) {
            synchronized (TvMediaBadgePacks.class) {
                cache = iconBitmapCache;
                if (cache == null) {
                    int maxKb =
                            (int)
                                    Math.min(
                                            4096,
                                            Math.max(
                                                    1024,
                                                    Runtime.getRuntime().maxMemory() / 1024 / 64));
                    cache =
                            new LruCache<String, Bitmap>(maxKb) {
                                @Override
                                protected int sizeOf(String key, Bitmap value) {
                                    return value == null
                                            ? 1
                                            : Math.max(1, value.getByteCount() / 1024);
                                }
                            };
                    iconBitmapCache = cache;
                }
            }
        }
        return cache;
    }

    static void clearCache() {
        LruCache<String, Bitmap> cache = iconBitmapCache;
        if (cache != null) {
            cache.evictAll();
        }
    }

    private static Map<String, String> loadBundledMonoIndex(Context context) {
        Map<String, String> cached = bundledMonoIndex;
        if (cached != null) return cached;
        synchronized (TvMediaBadgePacks.class) {
            if (bundledMonoIndex != null) return bundledMonoIndex;
            Map<String, String> map = new LinkedHashMap<>();
            if (context != null) {
                try (InputStream in =
                                context.getAssets()
                                        .open(BUNDLED_MONO_ASSET_ROOT + "/manifest.json");
                        ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                    JSONObject root =
                            new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                    JSONArray badges = root.optJSONArray("badges");
                    if (badges != null) {
                        for (int i = 0; i < badges.length(); i++) {
                            JSONObject o = badges.optJSONObject(i);
                            if (o == null) continue;
                            String id = o.optString("id", "").trim();
                            String icon = o.optString("icon", "").trim();
                            if (!id.isEmpty() && !icon.isEmpty()) {
                                map.put(id, BUNDLED_MONO_ASSET_ROOT + "/" + icon);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            bundledMonoIndex = Collections.unmodifiableMap(map);
            return bundledMonoIndex;
        }
    }

    static Bitmap loadBundledMonoIcon(Context context, String canonicalId) {
        if (context == null || canonicalId == null || canonicalId.isEmpty()) return null;
        String cacheKey = "mono:" + canonicalId;
        LruCache<String, Bitmap> cache = bitmapCache();
        Bitmap hit = cache.get(cacheKey);
        if (hit != null && !hit.isRecycled()) return hit;
        Map<String, String> index = loadBundledMonoIndex(context);
        String assetPath = index.get(canonicalId);
        if (assetPath == null || assetPath.isEmpty()) return null;
        try (InputStream in = context.getAssets().open(assetPath)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            if (bmp != null) {
                cache.put(cacheKey, bmp);
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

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

    /**
     * Reusable hardware-safe Canvas plaque renderer used by {@link TvSpecBadgeView} for all 5
     * mobile-aligned cinema packs ({@code mono_pure}, {@code cinema_prism}, {@code imax_celluloid},
     * {@code aurora_glass}, {@code titanium_blade}).
     */
    static final class PlaqueRenderer {
        private final String packId;
        private final BadgeSpec spec;
        private final List<Bitmap> monoBitmaps;
        private final float unitPx;
        private final float badgeH;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint primaryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint secondaryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bitmapPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF boxRect = new RectF();
        private final Rect imgSrc = new Rect();
        private final RectF imgDst = new RectF();
        private final RectF scratchRect = new RectF();
        private final RectF scratchRect2 = new RectF();
        private final Path shapePath = new Path();
        private final Path scratchPath = new Path();

        private float cachedShaderW = -1f;
        private float cachedShaderH = -1f;
        private LinearGradient shaderPrimaryFill;
        private LinearGradient shaderSecondaryFill;
        private LinearGradient shaderTertiaryFill;
        private LinearGradient shaderStroke;

        PlaqueRenderer(Context context, String rawLabel, String packId, float unitPx) {
            this.packId = normalizePackId(packId);
            this.spec = resolveSpecForLabel(rawLabel);
            this.unitPx = Math.max(1f, unitPx);
            this.badgeH = Math.round(this.unitPx * 25.5f);

            List<Bitmap> bmps = Collections.emptyList();
            if (PACK_MONO_PURE.equals(this.packId) && context != null) {
                List<String> ids = resolveBundledMonoIdsForLabel(rawLabel);
                if (!ids.isEmpty()) {
                    List<Bitmap> loaded = new ArrayList<>(ids.size());
                    for (String id : ids) {
                        Bitmap b = loadBundledMonoIcon(context, id);
                        if (b != null && !b.isRecycled()) loaded.add(b);
                    }
                    bmps = loaded;
                }
            }
            this.monoBitmaps = bmps;

            boolean hasSub = spec.secondaryText != null && !spec.secondaryText.isEmpty();
            float primaryPx =
                    isSplitFoilBadge()
                            ? this.unitPx * 11.4f
                            : (hasSub ? this.unitPx * 9.8f : this.unitPx * 11.0f);
            float secondaryPx = isSplitFoilBadge() ? this.unitPx * 7.8f : this.unitPx * 6.9f;

            primaryPaint.setTypeface(condensedBoldTypeface());
            primaryPaint.setTextSize(primaryPx);
            secondaryPaint.setTypeface(mediumBoldTypeface());
            secondaryPaint.setTextSize(secondaryPx);
            strokePaint.setStyle(Paint.Style.STROKE);
        }

        private float u(float v) {
            return v * unitPx;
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

        int measureWidthPx() {
            float h = badgeH;
            if (!monoBitmaps.isEmpty()) {
                float innerH = Math.max(1f, h - u(2f));
                float totalW = u(2f);
                for (int i = 0; i < monoBitmaps.size(); i++) {
                    Bitmap b = monoBitmaps.get(i);
                    float ratio = b.getHeight() > 0 ? (float) b.getWidth() / b.getHeight() : 1.8f;
                    float clamped = Math.max(0.85f, Math.min(4.2f, ratio));
                    totalW += innerH * clamped;
                    if (i > 0) totalW += u(6f);
                }
                return Math.max(Math.round(u(24f)), Math.round(totalW + u(2f)));
            }
            if (PACK_MONO_PURE.equals(packId)) {
                float textW = primaryPaint.measureText(spec.primaryText);
                if (spec.secondaryText != null && !spec.secondaryText.isEmpty()) {
                    textW = Math.max(textW, secondaryPaint.measureText(spec.secondaryText));
                }
                return Math.max(Math.round(u(34f)), Math.round(textW + u(16f)));
            }
            if (isSplitFoilBadge()) {
                float leftW =
                        Math.max(h * 1.02f, primaryPaint.measureText(spec.primaryText) + u(11f));
                float rightW =
                        Math.max(
                                h * 1.12f, secondaryPaint.measureText(spec.secondaryText) + u(12f));
                return Math.round(leftW + rightW + u(4f));
            }
            float extraSide =
                    PACK_IMAX_CELLULOID.equals(packId)
                            ? h * 0.34f
                            : (PACK_TITANIUM_BLADE.equals(packId) ? h * 0.28f : u(9f));
            float glyphW = hasGlyph() ? h * 0.62f : 0f;
            float textW = primaryPaint.measureText(spec.primaryText);
            if (spec.secondaryText != null && !spec.secondaryText.isEmpty()) {
                textW = Math.max(textW, secondaryPaint.measureText(spec.secondaryText));
            }
            return Math.max(Math.round(h * 1.55f), Math.round(extraSide * 2f + glyphW + textW));
        }

        int measureHeightPx() {
            return Math.round(badgeH);
        }

        private void ensureShaders(float w, float h) {
            if (cachedShaderW == w && cachedShaderH == h) return;
            cachedShaderW = w;
            cachedShaderH = h;
            shaderPrimaryFill = null;
            shaderSecondaryFill = null;
            shaderTertiaryFill = null;
            shaderStroke = null;
            if (PACK_MONO_PURE.equals(packId)) {
                return;
            }
            if (PACK_IMAX_CELLULOID.equals(packId)) {
                shaderPrimaryFill =
                        new LinearGradient(
                                0, 0, w, h, 0xFF1F1B15, 0xFF0E0C0A, Shader.TileMode.CLAMP);
                shaderStroke =
                        new LinearGradient(
                                0, 0, w, 0, 0xFFF3D486, 0xFFC5963E, Shader.TileMode.CLAMP);
            } else if (PACK_AURORA_GLASS.equals(packId)) {
                int[] rimColors = auroraRimColors(spec.accentArgb);
                shaderPrimaryFill =
                        new LinearGradient(
                                0,
                                0,
                                w,
                                h,
                                blendAlpha(rimColors[0], 0x58),
                                blendAlpha(rimColors[2], 0x3A),
                                Shader.TileMode.CLAMP);
                shaderSecondaryFill =
                        new LinearGradient(
                                0, 0, 0, h, 0x550F1422, 0xCC0D111C, Shader.TileMode.CLAMP);
                shaderTertiaryFill =
                        new LinearGradient(
                                0,
                                u(1.5f),
                                0,
                                h * 0.44f,
                                0x52FFFFFF,
                                0x00FFFFFF,
                                Shader.TileMode.CLAMP);
                shaderStroke =
                        new LinearGradient(0, 0, w, h, rimColors, null, Shader.TileMode.CLAMP);
            } else if (PACK_TITANIUM_BLADE.equals(packId)) {
                shaderPrimaryFill =
                        new LinearGradient(
                                0, 0, w, h, 0xFF2B313D, 0xFF151820, Shader.TileMode.CLAMP);
                shaderStroke =
                        new LinearGradient(
                                0, 0, w, h, 0x99CBD5E1, 0x44475569, Shader.TileMode.CLAMP);
            } else if (isSplitFoilBadge()) {
                float splitX =
                        Math.min(
                                w - u(16f),
                                Math.max(
                                        h * 1.02f,
                                        primaryPaint.measureText(spec.primaryText) + u(11f)));
                shaderPrimaryFill =
                        new LinearGradient(
                                0, 0, 0, h, 0xFF212633, 0xFF12151D, Shader.TileMode.CLAMP);
                shaderSecondaryFill =
                        new LinearGradient(
                                0,
                                0,
                                splitX,
                                h,
                                blendWithWhite(spec.accentArgb, 0.34f),
                                darkenColor(spec.accentArgb, 0.68f),
                                Shader.TileMode.CLAMP);
            } else if (isMicrochipBadge()) {
                float pinH = u(1.8f);
                shaderPrimaryFill =
                        new LinearGradient(
                                u(1.2f),
                                pinH + u(0.8f),
                                w - u(1.2f),
                                h - pinH - u(0.8f),
                                0xFF1D2434,
                                0xFF0E121A,
                                Shader.TileMode.CLAMP);
            } else {
                shaderPrimaryFill =
                        new LinearGradient(
                                0, 0, 0, h, 0xFF232836, 0xFF12151E, Shader.TileMode.CLAMP);
                if (hasGlyph()) {
                    float bayW = h * 0.72f;
                    shaderSecondaryFill =
                            new LinearGradient(
                                    0,
                                    0,
                                    bayW,
                                    h,
                                    blendAlpha(spec.accentArgb, 0x52),
                                    blendAlpha(spec.accentArgb, 0x16),
                                    Shader.TileMode.CLAMP);
                }
            }
        }

        void draw(Canvas canvas, float w, float h) {
            if (w <= 2f || h <= 2f) return;
            float inset = u(0.9f);
            boxRect.set(inset, inset, w - inset, h - inset);
            ensureShaders(w, h);

            if (!monoBitmaps.isEmpty()) {
                float padY = u(1f);
                float innerH = Math.max(1f, h - padY * 2f);
                float x = u(2f);
                for (int i = 0; i < monoBitmaps.size(); i++) {
                    Bitmap bmp = monoBitmaps.get(i);
                    if (bmp == null || bmp.isRecycled() || bmp.getHeight() <= 0) continue;
                    if (i > 0) x += u(6f);
                    float ratio =
                            Math.max(
                                    0.85f,
                                    Math.min(4.2f, (float) bmp.getWidth() / bmp.getHeight()));
                    float bw = innerH * ratio;
                    imgSrc.set(0, 0, bmp.getWidth(), bmp.getHeight());
                    imgDst.set(x, padY, Math.min(w - u(1f), x + bw), h - padY);
                    canvas.drawBitmap(bmp, imgSrc, imgDst, bitmapPaint);
                    x += bw;
                }
                return;
            }

            if (PACK_MONO_PURE.equals(packId)) {
                drawMonoFallbackBadge(canvas, w, h);
            } else if (PACK_IMAX_CELLULOID.equals(packId)) {
                drawImaxCelluloidBadge(canvas, w, h);
            } else if (PACK_AURORA_GLASS.equals(packId)) {
                drawAuroraGlassBadge(canvas, w, h);
            } else if (PACK_TITANIUM_BLADE.equals(packId)) {
                drawTitaniumBladeBadge(canvas, w, h);
            } else {
                drawCinemaPrismBadge(canvas, w, h);
            }
        }

        private void drawMonoFallbackBadge(Canvas canvas, float w, float h) {
            float r = u(5.5f);
            fillPaint.setShader(null);
            fillPaint.setColor(0x28FFFFFF);
            canvas.drawRoundRect(boxRect, r, r, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setStrokeWidth(u(1.05f));
            strokePaint.setColor(0xD8FFFFFF);
            canvas.drawRoundRect(boxRect, r, r, strokePaint);
            drawStackedTypography(
                    canvas, u(6f), w - u(6f), boxRect.top, boxRect.bottom, 0xFFFFFFFF, 0xD8FFFFFF);
        }

        private void drawCinemaPrismBadge(Canvas canvas, float w, float h) {
            float r = u(5.5f);
            if (isSplitFoilBadge()) {
                float splitX =
                        Math.max(h * 1.02f, primaryPaint.measureText(spec.primaryText) + u(11f));
                splitX = Math.min(w - u(16f), splitX);
                fillPaint.setShader(shaderPrimaryFill);
                canvas.drawRoundRect(boxRect, r, r, fillPaint);

                canvas.save();
                shapePath.reset();
                shapePath.addRoundRect(boxRect, r, r, Path.Direction.CW);
                canvas.clipPath(shapePath);
                fillPaint.setShader(shaderSecondaryFill);
                canvas.drawRect(boxRect.left, boxRect.top, splitX, boxRect.bottom, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setColor(0x38FFFFFF);
                scratchPath.reset();
                scratchPath.moveTo(splitX * 0.15f, 0);
                scratchPath.lineTo(splitX * 0.52f, 0);
                scratchPath.lineTo(splitX * 0.22f, h);
                scratchPath.lineTo(0, h);
                scratchPath.close();
                canvas.drawPath(scratchPath, fillPaint);
                fillPaint.setColor(0x55FFFFFF);
                canvas.drawRect(
                        splitX - u(0.6f), boxRect.top, splitX + u(0.4f), boxRect.bottom, fillPaint);
                canvas.restore();

                strokePaint.setShader(null);
                strokePaint.setStrokeWidth(u(1.0f));
                strokePaint.setColor(blendAlpha(spec.accentArgb, 0xCC));
                canvas.drawRoundRect(boxRect, r, r, strokePaint);

                primaryPaint.setShader(null);
                primaryPaint.setColor(0xFF101217);
                drawCenteredText(
                        canvas,
                        spec.primaryText,
                        primaryPaint,
                        (boxRect.left + splitX) * 0.5f,
                        h * 0.5f);

                secondaryPaint.setColor(blendWithWhite(spec.accentArgb, 0.45f));
                drawCenteredText(
                        canvas,
                        spec.secondaryText,
                        secondaryPaint,
                        (splitX + boxRect.right) * 0.5f,
                        h * 0.48f);
                fillPaint.setShader(null);
                fillPaint.setColor(blendAlpha(spec.accentArgb, 0x88));
                scratchRect.set(splitX + u(5f), h - u(4.2f), boxRect.right - u(5f), h - u(2.8f));
                canvas.drawRoundRect(scratchRect, u(1f), u(1f), fillPaint);
                return;
            }

            if (isMicrochipBadge()) {
                float pinH = u(1.8f);
                scratchRect.set(u(1.2f), pinH + u(0.8f), w - u(1.2f), h - pinH - u(0.8f));
                fillPaint.setShader(null);
                fillPaint.setColor(blendAlpha(spec.accentArgb, 0xCC));
                int pinCount = 5;
                float pinSpan = (scratchRect.width() - u(8f)) / Math.max(1, pinCount - 1);
                for (int i = 0; i < pinCount; i++) {
                    float px = scratchRect.left + u(4f) + i * pinSpan;
                    canvas.drawRect(
                            px - u(0.9f), u(0.4f), px + u(0.9f), scratchRect.top, fillPaint);
                    canvas.drawRect(
                            px - u(0.9f), scratchRect.bottom, px + u(0.9f), h - u(0.4f), fillPaint);
                }
                fillPaint.setShader(shaderPrimaryFill);
                canvas.drawRoundRect(scratchRect, u(4f), u(4f), fillPaint);
                strokePaint.setShader(null);
                strokePaint.setStrokeWidth(u(1.25f));
                strokePaint.setColor(blendAlpha(spec.accentArgb, 0xEE));
                canvas.drawRoundRect(scratchRect, u(4f), u(4f), strokePaint);
                drawStackedTypography(
                        canvas,
                        scratchRect.left + u(4f),
                        scratchRect.right - u(4f),
                        scratchRect.top,
                        scratchRect.bottom,
                        0xFFF8FAFC,
                        blendWithWhite(spec.accentArgb, 0.35f));
                return;
            }

            fillPaint.setShader(shaderPrimaryFill);
            canvas.drawRoundRect(boxRect, r, r, fillPaint);

            float padH = u(7.5f);
            float contentLeft = padH;
            if (hasGlyph()) {
                float bayW = h * 0.72f;
                canvas.save();
                shapePath.reset();
                shapePath.addRoundRect(boxRect, r, r, Path.Direction.CW);
                canvas.clipPath(shapePath);
                fillPaint.setShader(shaderSecondaryFill);
                canvas.drawRect(boxRect.left, boxRect.top, bayW, boxRect.bottom, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setColor(blendAlpha(spec.accentArgb, 0x45));
                canvas.drawRect(
                        bayW - u(0.6f),
                        boxRect.top + u(3f),
                        bayW,
                        boxRect.bottom - u(3f),
                        fillPaint);
                canvas.restore();
                drawRichGlyph(canvas, spec.glyph, bayW * 0.52f, h * 0.5f, h * 0.30f, false);
                contentLeft = bayW + u(5f);
            } else {
                canvas.save();
                shapePath.reset();
                shapePath.addRoundRect(boxRect, r, r, Path.Direction.CW);
                canvas.clipPath(shapePath);
                fillPaint.setShader(null);
                fillPaint.setColor(spec.accentArgb);
                canvas.drawRect(
                        boxRect.left,
                        boxRect.top,
                        boxRect.left + u(3.0f),
                        boxRect.bottom,
                        fillPaint);
                canvas.restore();
                contentLeft = padH + u(2f);
            }

            strokePaint.setShader(null);
            strokePaint.setStrokeWidth(u(0.95f));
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

        private void drawImaxCelluloidBadge(Canvas canvas, float w, float h) {
            float notchR = h * 0.19f;
            float r = u(4f);
            float ins = u(0.8f);
            shapePath.reset();
            shapePath.moveTo(r, ins);
            shapePath.lineTo(w - r, ins);
            shapePath.quadTo(w - ins, ins, w - ins, r);
            shapePath.lineTo(w - ins, h * 0.5f - notchR);
            scratchRect.set(
                    w - ins - notchR, h * 0.5f - notchR, w - ins + notchR, h * 0.5f + notchR);
            shapePath.arcTo(scratchRect, -90f, -180f, false);
            shapePath.lineTo(w - ins, h - r);
            shapePath.quadTo(w - ins, h - ins, w - r, h - ins);
            shapePath.lineTo(r, h - ins);
            shapePath.quadTo(ins, h - ins, ins, h - r);
            shapePath.lineTo(ins, h * 0.5f + notchR);
            scratchRect.set(ins - notchR, h * 0.5f - notchR, ins + notchR, h * 0.5f + notchR);
            shapePath.arcTo(scratchRect, 90f, -180f, false);
            shapePath.lineTo(ins, r);
            shapePath.quadTo(ins, ins, r, ins);
            shapePath.close();

            fillPaint.setShader(shaderPrimaryFill);
            canvas.drawPath(shapePath, fillPaint);

            strokePaint.setShader(shaderStroke);
            strokePaint.setStrokeWidth(u(1.1f));
            canvas.drawPath(shapePath, strokePaint);
            strokePaint.setShader(null);

            fillPaint.setShader(null);
            fillPaint.setColor(0x55E8C168);
            float perfW = u(2.4f);
            float perfH = u(1.3f);
            float startX = notchR + u(4f);
            float endX = w - notchR - u(4f);
            for (float px = startX; px < endX - perfW; px += u(5.5f)) {
                scratchRect.set(px, u(2.3f), px + perfW, u(2.3f) + perfH);
                canvas.drawRoundRect(scratchRect, u(0.5f), u(0.5f), fillPaint);
                scratchRect.set(px, h - u(2.3f) - perfH, px + perfW, h - u(2.3f));
                canvas.drawRoundRect(scratchRect, u(0.5f), u(0.5f), fillPaint);
            }

            float padSide = notchR + u(4.5f);
            float contentLeft = padSide;
            if (hasGlyph()) {
                float gw = h * 0.54f;
                drawRichGlyph(
                        canvas, spec.glyph, contentLeft + gw * 0.42f, h * 0.5f, h * 0.25f, true);
                contentLeft += gw;
            }
            drawStackedTypography(
                    canvas, contentLeft, w - padSide, u(3.8f), h - u(3.8f), 0xFFF7DF9C, 0xFFD0A854);
        }

        private void drawAuroraGlassBadge(Canvas canvas, float w, float h) {
            float rad = h * 0.48f;
            fillPaint.setShader(shaderPrimaryFill);
            canvas.drawRoundRect(boxRect, rad, rad, fillPaint);

            fillPaint.setShader(shaderSecondaryFill);
            canvas.drawRoundRect(boxRect, rad, rad, fillPaint);

            fillPaint.setShader(shaderTertiaryFill);
            scratchRect.set(u(4.5f), u(1.8f), w - u(4.5f), h * 0.46f);
            canvas.drawRoundRect(scratchRect, rad * 0.85f, rad * 0.85f, fillPaint);

            strokePaint.setShader(shaderStroke);
            strokePaint.setStrokeWidth(u(1.25f));
            canvas.drawRoundRect(boxRect, rad, rad, strokePaint);
            strokePaint.setShader(null);

            float padH = u(9.5f);
            float contentLeft = padH;
            if (hasGlyph()) {
                float gw = h * 0.58f;
                drawRichGlyph(
                        canvas, spec.glyph, contentLeft + gw * 0.42f, h * 0.5f, h * 0.28f, false);
                contentLeft += gw;
            }
            drawStackedTypography(
                    canvas,
                    contentLeft,
                    w - padH,
                    boxRect.top + u(1f),
                    boxRect.bottom - u(1f),
                    0xFFFFFFFF,
                    blendWithWhite(spec.accentArgb, 0.45f));
        }

        private void drawTitaniumBladeBadge(Canvas canvas, float w, float h) {
            float cut = Math.max(u(4.5f), h * 0.20f);
            float ins = u(0.9f);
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

            fillPaint.setShader(shaderPrimaryFill);
            canvas.drawPath(shapePath, fillPaint);

            strokePaint.setShader(shaderStroke);
            strokePaint.setStrokeWidth(u(1.1f));
            canvas.drawPath(shapePath, strokePaint);
            strokePaint.setShader(null);

            fillPaint.setShader(null);
            fillPaint.setColor(spec.accentArgb);
            float ledX = cut * 0.92f + u(2.0f);
            scratchRect.set(ledX, h * 0.25f, ledX + u(2.4f), h * 0.75f);
            canvas.drawRoundRect(scratchRect, u(1.2f), u(1.2f), fillPaint);

            fillPaint.setColor(0x66CBD5E1);
            canvas.drawCircle(w - cut * 0.85f - u(2.2f), u(4.0f), u(1.0f), fillPaint);
            canvas.drawCircle(w - cut * 0.85f - u(2.2f), h - u(4.0f), u(1.0f), fillPaint);

            float contentLeft = ledX + u(5.5f);
            if (hasGlyph()) {
                float gw = h * 0.54f;
                drawRichGlyph(
                        canvas, spec.glyph, contentLeft + gw * 0.42f, h * 0.5f, h * 0.26f, false);
                contentLeft += gw;
            }
            drawStackedTypography(
                    canvas,
                    contentLeft,
                    w - cut - u(4.5f),
                    ins + u(1f),
                    h - ins - u(1f),
                    0xFFF1F5F9,
                    blendWithWhite(spec.accentArgb, 0.20f));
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
                Canvas c, int glyph, float cx, float cy, float r, boolean monoGold) {
            glyphPaint.setShader(null);
            glyphPaint.setStyle(Paint.Style.FILL);
            glyphPaint.setStrokeCap(Paint.Cap.ROUND);
            int color = monoGold ? 0xFFE8C168 : spec.accentArgb;
            switch (glyph) {
                case GLYPH_DUAL_LENS:
                case GLYPH_ATMOS_ARC:
                    {
                        glyphPaint.setColor(monoGold ? 0xFFF3D486 : 0xFFF8FAFC);
                        float boxW = r * 1.85f;
                        float boxH = r * 1.48f;
                        scratchRect.set(
                                cx - boxW * 0.52f,
                                cy - boxH * 0.5f,
                                cx - u(0.7f),
                                cy + boxH * 0.5f);
                        scratchRect2.set(
                                cx + u(0.7f),
                                cy - boxH * 0.5f,
                                cx + boxW * 0.52f,
                                cy + boxH * 0.5f);
                        c.drawRoundRect(scratchRect, u(1.3f), u(1.3f), glyphPaint);
                        c.drawRoundRect(scratchRect2, u(1.3f), u(1.3f), glyphPaint);
                        glyphPaint.setColor(monoGold ? 0xFF15120E : 0xFF151924);
                        c.drawCircle(scratchRect.right, cy, boxH * 0.30f, glyphPaint);
                        c.drawCircle(scratchRect2.left, cy, boxH * 0.30f, glyphPaint);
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
                        glyphPaint.setStrokeWidth(u(1.35f));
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
                        c.drawCircle(cx, cy, u(1.6f), glyphPaint);
                        break;
                    }
                case GLYPH_OPTICAL_DISC:
                    {
                        glyphPaint.setStyle(Paint.Style.STROKE);
                        glyphPaint.setStrokeWidth(u(1.8f));
                        glyphPaint.setColor(color);
                        c.drawCircle(cx, cy, r * 0.86f, glyphPaint);
                        glyphPaint.setStrokeWidth(u(1.1f));
                        scratchRect.set(
                                cx - r * 0.62f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.62f);
                        glyphPaint.setColor(monoGold ? 0x99F3D486 : 0xCCA78BFA);
                        c.drawArc(scratchRect, -55f, 110f, false, glyphPaint);
                        glyphPaint.setColor(monoGold ? 0x88E8C168 : 0xCC34D399);
                        c.drawArc(scratchRect, 125f, 110f, false, glyphPaint);
                        glyphPaint.setStyle(Paint.Style.FILL);
                        glyphPaint.setColor(monoGold ? 0xFFF3D486 : 0xFFF8FAFC);
                        c.drawCircle(cx, cy, u(1.6f), glyphPaint);
                        break;
                    }
                case GLYPH_WAVE_BARS:
                    {
                        glyphPaint.setStyle(Paint.Style.STROKE);
                        glyphPaint.setStrokeWidth(u(1.45f));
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
                            c.drawCircle(bx, cy - bh * 0.88f, u(0.85f), glyphPaint);
                            glyphPaint.setStyle(Paint.Style.STROKE);
                        }
                        break;
                    }
                case GLYPH_PLAY_DOT:
                    {
                        glyphPaint.setColor(color);
                        scratchPath.reset();
                        scratchPath.moveTo(cx - r * 0.45f, cy - r * 0.55f);
                        scratchPath.lineTo(cx + r * 0.68f, cy);
                        scratchPath.lineTo(cx - r * 0.45f, cy + r * 0.55f);
                        scratchPath.close();
                        c.drawPath(scratchPath, glyphPaint);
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

        private static int blendAlpha(int argb, int alpha) {
            return (argb & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
        }

        private static int blendWithWhite(int argb, float amount) {
            int r = Color.red(argb);
            int g = Color.green(argb);
            int b = Color.blue(argb);
            int nr = Math.min(255, Math.round(r + (255 - r) * amount));
            int ng = Math.min(255, Math.round(g + (255 - g) * amount));
            int nb = Math.min(255, Math.round(b + (255 - b) * amount));
            return Color.argb(255, nr, ng, nb);
        }

        private static int darkenColor(int argb, float factor) {
            int nr = Math.max(0, Math.round(Color.red(argb) * factor));
            int ng = Math.max(0, Math.round(Color.green(argb) * factor));
            int nb = Math.max(0, Math.round(Color.blue(argb) * factor));
            return Color.argb(255, nr, ng, nb);
        }
    }

    /**
     * Apple TV / Liquid Glass live preview picker dialog displaying all 6 built-in cinema badge
     * packs in a D-pad-friendly 2-column grid with real live-rendered sample badges inside every
     * card.
     */
    static TvRemoteDialog showPackPickerDialog(
            final MainActivity a, final Runnable onChanged, final Runnable onDismissBack) {
        if (a == null || a.isFinishing()) return null;
        final TvRemoteDialog dialog = new TvRemoteDialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        final String currentPackId = activePackId(a);
        final float unit = Math.max(0.85f, PlayerChrome.modernUnit(a));

        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setTag("tv-badge-pack-picker");
        panel.setPadding(a.dp(26), a.dp(22), a.dp(26), a.dp(20));
        panel.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(24), TvGlassTier.currentTier(a)));
        panel.setClipToOutline(true);

        // Header row
        LinearLayout header = new LinearLayout(a);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(a);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = new TextView(a);
        titleView.setText("媒体徽章样式");
        titleView.setTextColor(0xFFF5F7FA);
        titleView.setTextSize(21f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        titleView.setIncludeFontPadding(false);
        titleCol.addView(titleView);

        TextView subView = new TextView(a);
        subView.setText("内置 6 套影院级媒体规格徽章 · 播放页 HUD 与详情页实时同步");
        subView.setTextColor(0xA6D0DAE8);
        subView.setTextSize(12.5f);
        subView.setPadding(0, a.dp(4), 0, 0);
        subView.setIncludeFontPadding(false);
        titleCol.addView(subView);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView hintPill = new TextView(a);
        hintPill.setText("方向键对比 · 确认切换 · 返回退出");
        hintPill.setTextColor(0xB8D6E0EE);
        hintPill.setTextSize(11.5f);
        hintPill.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setColor(0x1CFFFFFF);
        hintBg.setCornerRadius(a.dp(14));
        hintBg.setStroke(Math.max(1, a.dp(0.8f)), 0x26FFFFFF);
        hintPill.setBackground(hintBg);
        header.addView(hintPill, new LinearLayout.LayoutParams(-2, -2));

        panel.addView(header, new LinearLayout.LayoutParams(-1, -2));

        // 2-column grid of all 6 built-in packs
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(a.dp(4), a.dp(14), a.dp(4), a.dp(6));
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        final View[] initialFocusRef = {null};
        final String[] sampleLabels = {"4K", "Dolby Vision", "HDR10+", "HEVC", "Atmos"};

        for (int rowIdx = 0; rowIdx < BUILTIN_PACKS.size(); rowIdx += 2) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            for (int col = 0; col < 2; col++) {
                int idx = rowIdx + col;
                if (idx >= BUILTIN_PACKS.size()) {
                    row.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
                    continue;
                }
                final BuiltinPackMeta pack = BUILTIN_PACKS.get(idx);
                final boolean selected = pack.id.equals(currentPackId);

                final LinearLayout card = new LinearLayout(a);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setTag("tv-badge-pack-card:" + pack.id);
                card.setPadding(a.dp(16), a.dp(13), a.dp(16), a.dp(13));
                card.setFocusable(true);
                card.setFocusableInTouchMode(true);
                card.setClickable(true);
                UiCompat.setDefaultFocusHighlightEnabled(card, false);

                final GradientDrawable cardBg = new GradientDrawable();
                cardBg.setCornerRadius(a.dp(16));
                cardBg.setColor(selected ? 0x2838BDF8 : 0x16FFFFFF);
                cardBg.setStroke(
                        Math.max(1, a.dp(selected ? 1.5f : 0.9f)),
                        selected ? 0xCC38BDF8 : 0x22FFFFFF);
                card.setBackground(cardBg);

                // Top title + tags row
                LinearLayout cardTop = new LinearLayout(a);
                cardTop.setOrientation(LinearLayout.HORIZONTAL);
                cardTop.setGravity(Gravity.CENTER_VERTICAL);

                final TextView nameTv = new TextView(a);
                nameTv.setText(pack.name);
                nameTv.setTextColor(0xFFF5F7FA);
                nameTv.setTextSize(15f);
                nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                nameTv.setIncludeFontPadding(false);
                cardTop.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

                final TextView tagTv = new TextView(a);
                tagTv.setText(selected ? "✓ 当前使用" : pack.tag);
                tagTv.setTextColor(selected ? 0xFF0A1420 : 0xCCE2E8F0);
                tagTv.setTextSize(10.5f);
                tagTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                tagTv.setPadding(a.dp(8), a.dp(3), a.dp(8), a.dp(3));
                tagTv.setIncludeFontPadding(false);
                final GradientDrawable tagBg = new GradientDrawable();
                tagBg.setCornerRadius(a.dp(10));
                tagBg.setColor(selected ? 0xFF38BDF8 : 0x22FFFFFF);
                tagTv.setBackground(tagBg);
                cardTop.addView(tagTv, new LinearLayout.LayoutParams(-2, -2));
                card.addView(cardTop, new LinearLayout.LayoutParams(-1, -2));

                // Live dark cinema preview tray so pure-white and luminous badges always pop
                LinearLayout previewTray = new LinearLayout(a);
                previewTray.setOrientation(LinearLayout.HORIZONTAL);
                previewTray.setGravity(Gravity.CENTER_VERTICAL);
                previewTray.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
                GradientDrawable trayBg = new GradientDrawable();
                trayBg.setCornerRadius(a.dp(11));
                trayBg.setColor(0xCC0D1018);
                trayBg.setStroke(Math.max(1, a.dp(0.75f)), 0x1EFFFFFF);
                previewTray.setBackground(trayBg);
                float sampleUnit = unit * 0.88f;
                for (int s = 0; s < sampleLabels.length; s++) {
                    TvSpecBadgeView sampleView =
                            new TvSpecBadgeView(a, sampleLabels[s], sampleUnit, pack.id);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
                    if (s > 0) slp.leftMargin = a.dp(7);
                    previewTray.addView(sampleView, slp);
                }
                LinearLayout.LayoutParams trayLp = new LinearLayout.LayoutParams(-1, -2);
                trayLp.topMargin = a.dp(9);
                card.addView(previewTray, trayLp);

                final TextView descTv = new TextView(a);
                descTv.setText(pack.subtitle);
                descTv.setTextColor(0xA8C8D4E4);
                descTv.setTextSize(11.5f);
                descTv.setSingleLine(true);
                descTv.setEllipsize(TextUtils.TruncateAt.END);
                descTv.setIncludeFontPadding(false);
                LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
                descLp.topMargin = a.dp(7);
                card.addView(descTv, descLp);

                final int baseFill = selected ? 0x2838BDF8 : 0x16FFFFFF;
                final int baseStroke = selected ? 0xCC38BDF8 : 0x22FFFFFF;
                final int focusStrokePx = Math.max(2, a.dp(2.2f));
                final int idleStrokePx = Math.max(1, a.dp(selected ? 1.5f : 0.9f));
                final FocusMotion.SpringHandle spring =
                        FocusMotion.bindCustomSpring(
                                a,
                                card,
                                1.03f,
                                p -> {
                                    cardBg.setColor(FocusMotion.lerpColor(baseFill, 0xFFF2F4F8, p));
                                    cardBg.setStroke(
                                            p > 0.35f ? focusStrokePx : idleStrokePx,
                                            FocusMotion.lerpColor(baseStroke, 0xFFFFFFFF, p));
                                    nameTv.setTextColor(
                                            FocusMotion.lerpColor(0xFFF5F7FA, 0xFF0D0F14, p));
                                    descTv.setTextColor(
                                            FocusMotion.lerpColor(0xA8C8D4E4, 0xCC334155, p));
                                    if (!selected) {
                                        tagBg.setColor(
                                                FocusMotion.lerpColor(0x22FFFFFF, 0x1E0F172A, p));
                                        tagTv.setTextColor(
                                                FocusMotion.lerpColor(0xCCE2E8F0, 0xFF1E293B, p));
                                    }
                                });
                card.setOnFocusChangeListener((v, hasFocus) -> spring.setFocused(hasFocus));
                card.setOnClickListener(
                        v -> {
                            setActivePackId(a, pack.id);
                            if (a.playerChrome != null) {
                                a.playerChrome.refreshBadgeStyle();
                            }
                            if (onChanged != null) onChanged.run();
                            dialog.dismiss();
                        });

                LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(0, -2, 1f);
                if (col == 0) cardLp.rightMargin = a.dp(12);
                row.addView(card, cardLp);
                if (selected || initialFocusRef[0] == null) {
                    initialFocusRef[0] = card;
                }
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (rowIdx > 0) rowLp.topMargin = a.dp(12);
            grid.addView(row, rowLp);
        }
        scroll.addView(grid, new ViewGroup.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnKeyListener(
                (d, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_BACK
                            && event.getAction() == KeyEvent.ACTION_UP) {
                        d.dismiss();
                        return true;
                    }
                    return false;
                });
        if (onDismissBack != null) {
            dialog.setOnDismissListener(d -> onDismissBack.run());
        }

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = win.getAttributes();
            int screenW = a.getResources().getDisplayMetrics().widthPixels;
            int screenH = a.getResources().getDisplayMetrics().heightPixels;
            lp.width = Math.min(a.dp(920), Math.round(screenW * 0.86f));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.dimAmount = 0.42f;
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
            if (screenH > 0) {
                scroll.setLayoutParams(
                        new LinearLayout.LayoutParams(
                                -1, Math.min(Math.round(screenH * 0.72f), a.dp(460))));
            }
        }

        dialog.show();
        if (initialFocusRef[0] != null) {
            initialFocusRef[0].post(initialFocusRef[0]::requestFocus);
        }
        return dialog;
    }

    private static List<BadgeSpec> buildCatalog() {
        List<BadgeSpec> list = new ArrayList<>();
        // Resolution
        list.add(
                new BadgeSpec(
                        "res_8k", "Resolution", "8K", "ULTRA HD", GLYPH_NONE, 0xFFF4C553, false));
        list.add(
                new BadgeSpec(
                        "res_4k", "Resolution", "4K", "ULTRA HD", GLYPH_NONE, 0xFFF4C553, false));
        list.add(
                new BadgeSpec(
                        "res_2k", "Resolution", "2K", "QUAD HD", GLYPH_NONE, 0xFF38BDF8, false));
        list.add(
                new BadgeSpec(
                        "res_1080p",
                        "Resolution",
                        "1080",
                        "FULL HD",
                        GLYPH_NONE,
                        0xFF38BDF8,
                        false));
        list.add(
                new BadgeSpec(
                        "res_720p", "Resolution", "720P", "HD", GLYPH_NONE, 0xFF94A3B8, false));
        list.add(
                new BadgeSpec("res_sd", "Resolution", "SD", "480P", GLYPH_NONE, 0xFF94A3B8, false));

        // Source
        list.add(
                new BadgeSpec(
                        "src_remux",
                        "Source",
                        "REMUX",
                        "LOSSLESS",
                        GLYPH_OPTICAL_DISC,
                        0xFF34D399,
                        false));
        list.add(
                new BadgeSpec(
                        "src_bluray",
                        "Source",
                        "Blu-ray",
                        "DISC",
                        GLYPH_OPTICAL_DISC,
                        0xFF38BDF8,
                        false));
        list.add(new BadgeSpec("src_webdl", "Source", "WEB-DL", "", GLYPH_NONE, 0xFFE2E8F0, false));
        list.add(
                new BadgeSpec("src_webrip", "Source", "WEBRip", "", GLYPH_NONE, 0xFF2DD4BF, false));
        list.add(new BadgeSpec("src_hdtv", "Source", "HDTV", "", GLYPH_NONE, 0xFF60A5FA, false));

        // Dynamic Range
        list.add(
                new BadgeSpec(
                        "dr_dv",
                        "Dynamic Range",
                        "DOLBY",
                        "VISION",
                        GLYPH_DUAL_LENS,
                        0xFFA78BFA,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hdr10plus",
                        "Dynamic Range",
                        "HDR10+",
                        "DYNAMIC",
                        GLYPH_STARBURST,
                        0xFFC084FC,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hdr10",
                        "Dynamic Range",
                        "HDR10",
                        "",
                        GLYPH_STARBURST,
                        0xFF60A5FA,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hlg",
                        "Dynamic Range",
                        "HLG",
                        "HDR",
                        GLYPH_STARBURST,
                        0xFF38BDF8,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_hdr",
                        "Dynamic Range",
                        "HDR",
                        "VIVID",
                        GLYPH_STARBURST,
                        0xFF60A5FA,
                        false));
        list.add(
                new BadgeSpec(
                        "dr_sdr",
                        "Dynamic Range",
                        "SDR",
                        "STANDARD",
                        GLYPH_NONE,
                        0xFF94A3B8,
                        false));

        // Video Codec
        list.add(
                new BadgeSpec(
                        "vid_av1", "Video Codec", "AV1", "NEXT-GEN", GLYPH_NONE, 0xFF34D399, true));
        list.add(
                new BadgeSpec(
                        "vid_hevc", "Video Codec", "H.265", "HEVC", GLYPH_NONE, 0xFF3B82F6, true));
        list.add(
                new BadgeSpec(
                        "vid_vp9", "Video Codec", "VP9", "VIDEO", GLYPH_NONE, 0xFF818CF8, true));
        list.add(
                new BadgeSpec(
                        "vid_avc", "Video Codec", "H.264", "AVC", GLYPH_NONE, 0xFF64748B, true));

        // Audio Codec
        list.add(
                new BadgeSpec(
                        "aud_atmos",
                        "Audio Codec",
                        "DOLBY",
                        "ATMOS",
                        GLYPH_ATMOS_ARC,
                        0xFF38BDF8,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dtsx",
                        "Audio Codec",
                        "DTS:X",
                        "SPATIAL",
                        GLYPH_WAVE_BARS,
                        0xFFF59E0B,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_truehd",
                        "Audio Codec",
                        "TrueHD",
                        "",
                        GLYPH_WAVE_BARS,
                        0xFF3B82F6,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dtshd_ma",
                        "Audio Codec",
                        "DTS-HD",
                        "MASTER",
                        GLYPH_WAVE_BARS,
                        0xFFF97316,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dtshd",
                        "Audio Codec",
                        "DTS-HD",
                        "",
                        GLYPH_WAVE_BARS,
                        0xFFFB923C,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dts",
                        "Audio Codec",
                        "DTS",
                        "DIGITAL",
                        GLYPH_WAVE_BARS,
                        0xFFFBBF24,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_ddp",
                        "Audio Codec",
                        "DD+",
                        "E-AC3",
                        GLYPH_DUAL_LENS,
                        0xFF60A5FA,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_dd", "Audio Codec", "DD", "AC3", GLYPH_DUAL_LENS, 0xFF94A3B8, false));
        list.add(
                new BadgeSpec(
                        "aud_flac",
                        "Audio Codec",
                        "FLAC",
                        "LOSSLESS",
                        GLYPH_WAVE_BARS,
                        0xFF22C55E,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_lpcm",
                        "Audio Codec",
                        "LPCM",
                        "UNCOMP",
                        GLYPH_WAVE_BARS,
                        0xFF2DD4BF,
                        false));
        list.add(
                new BadgeSpec(
                        "aud_opus",
                        "Audio Codec",
                        "OPUS",
                        "AUDIO",
                        GLYPH_WAVE_BARS,
                        0xFF818CF8,
                        false));
        list.add(new BadgeSpec("aud_aac", "Audio Codec", "AAC", "", GLYPH_NONE, 0xFF94A3B8, false));

        // Audio Channels
        list.add(
                new BadgeSpec(
                        "ch_7_1", "Audio Channels", "7.1", "CH", GLYPH_NONE, 0xFF38BDF8, false));
        list.add(
                new BadgeSpec(
                        "ch_5_1", "Audio Channels", "5.1", "CH", GLYPH_NONE, 0xFF60A5FA, false));
        list.add(
                new BadgeSpec(
                        "ch_2_0",
                        "Audio Channels",
                        "2.0",
                        "STEREO",
                        GLYPH_NONE,
                        0xFF94A3B8,
                        false));

        // Container
        list.add(
                new BadgeSpec(
                        "ctr_mkv", "Container", "MKV", "MATROSKA", GLYPH_NONE, 0xFFF59E0B, false));
        list.add(
                new BadgeSpec(
                        "ctr_mp4", "Container", "MP4", "MPEG-4", GLYPH_NONE, 0xFF60A5FA, false));
        list.add(
                new BadgeSpec(
                        "ctr_ts", "Container", "TS", "STREAM", GLYPH_NONE, 0xFF94A3B8, false));
        list.add(
                new BadgeSpec(
                        "ctr_iso",
                        "Container",
                        "ISO",
                        "BDMV",
                        GLYPH_OPTICAL_DISC,
                        0xFF34D399,
                        false));

        // Streaming Platform
        list.add(
                new BadgeSpec(
                        "plt_nf", "Platform", "NF", "NETFLIX", GLYPH_PLAY_DOT, 0xFFEF4444, false));
        list.add(
                new BadgeSpec(
                        "plt_amzn",
                        "Platform",
                        "AMZN",
                        "PRIME",
                        GLYPH_PLAY_DOT,
                        0xFF38BDF8,
                        false));
        list.add(
                new BadgeSpec(
                        "plt_atvp",
                        "Platform",
                        "ATVP",
                        "APPLE TV+",
                        GLYPH_PLAY_DOT,
                        0xFFE2E8F0,
                        false));
        list.add(
                new BadgeSpec(
                        "plt_dsnp",
                        "Platform",
                        "DSNP",
                        "DISNEY+",
                        GLYPH_PLAY_DOT,
                        0xFF60A5FA,
                        false));
        list.add(
                new BadgeSpec(
                        "plt_max", "Platform", "MAX", "HBO", GLYPH_PLAY_DOT, 0xFFA855F7, false));
        list.add(
                new BadgeSpec(
                        "plt_bili",
                        "Platform",
                        "BILI",
                        "BILIBILI",
                        GLYPH_PLAY_DOT,
                        0xFFF472B6,
                        false));
        return Collections.unmodifiableList(list);
    }

    private static Map<String, BadgeSpec> buildCatalogIndex(List<BadgeSpec> catalog) {
        Map<String, BadgeSpec> m = new HashMap<>();
        for (BadgeSpec s : catalog) m.put(s.id, s);
        return Collections.unmodifiableMap(m);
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
        for (String a : aliases) m.put(a, id);
    }
}
