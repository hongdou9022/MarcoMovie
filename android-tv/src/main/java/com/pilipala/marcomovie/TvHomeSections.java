package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Configurable visibility state for Android TV Home screen sections.
 *
 * <p>Stored in its own dedicated SharedPreferences file ({@code tv_home_sections_v1}) so {@link
 * Prefs#KEYS} stays strictly invariant at 46 keys.
 */
final class TvHomeSections {
    private static final String PREF_FILE = "tv_home_sections_v1";
    private static final String KEY_HIDDEN = "hidden_section_ids";
    private static final String KEY_ORDER = "section_order_v1";
    private static final String KEY_POSTER_SOURCE = "home_poster_source_v1";

    static final int POSTER_SOURCE_AUTO = 0;
    static final int POSTER_SOURCE_SUBSCRIPTION = 1;

    static final String ID_HERO = "hero";
    static final String ID_CONTINUE_WATCHING = "continue_watching";
    static final String ID_HOT_DRAMAS = "hot_dramas";
    static final String ID_HOT_MOVIES = "hot_movies";
    static final String ID_HOT_ANIME = "hot_anime";
    static final String ID_HOT_VARIETY = "hot_variety";
    static final String ID_SOURCE_LIBRARY = "source_library";

    static final String SETTINGS_GROUP_TAG = "settings-tv-home-sections";
    static final String TOGGLE_TAG_PREFIX = "tv-home-section:";

    static final int COMPACT_CONTINUE_WATCHING_LIMIT = 2;
    static final int FULL_ROW_CONTINUE_WATCHING_LIMIT = 14;

    static String settingTag(String id) {
        return TOGGLE_TAG_PREFIX + (id == null ? "" : id);
    }

    static void reset(Context ctx) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit().remove(KEY_HIDDEN).remove(KEY_ORDER).remove(KEY_POSTER_SOURCE).apply();
        } catch (Throwable ignored) {
        }
    }

    static int normalizePosterSource(int raw) {
        return raw == POSTER_SOURCE_SUBSCRIPTION ? POSTER_SOURCE_SUBSCRIPTION : POSTER_SOURCE_AUTO;
    }

    static int posterSource(Context ctx) {
        if (ctx == null) return POSTER_SOURCE_AUTO;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            return normalizePosterSource(sp.getInt(KEY_POSTER_SOURCE, POSTER_SOURCE_AUTO));
        } catch (Throwable ignored) {
            return POSTER_SOURCE_AUTO;
        }
    }

    static boolean isSubscriptionPosterSource(Context ctx) {
        return posterSource(ctx) == POSTER_SOURCE_SUBSCRIPTION;
    }

    static void setPosterSource(Context ctx, int source) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit().putInt(KEY_POSTER_SOURCE, normalizePosterSource(source)).apply();
        } catch (Throwable ignored) {
        }
    }

    static String posterSourceLabel(int source) {
        return normalizePosterSource(source) == POSTER_SOURCE_SUBSCRIPTION ? "从订阅源中拉取" : "自动拉取（默认）";
    }

    static String posterSourceDescription(int source) {
        return normalizePosterSource(source) == POSTER_SOURCE_SUBSCRIPTION
                ? "直接使用当前订阅源首页片单作为顶部大海报轮播"
                : "自动拉取近期热门影视高清海报与官方简介";
    }

    static final class SectionSpec {
        final String id;
        final String title;
        final String description;

        SectionSpec(String id, String title, String description) {
            this.id = id;
            this.title = title;
            this.description = description;
        }
    }

    static final List<SectionSpec> ALL_SPECS =
            Collections.unmodifiableList(
                    Arrays.asList(
                            new SectionSpec(ID_HERO, "顶部海报推荐", "近期全球热榜电影、剧集、动漫、综艺沉浸推荐"),
                            new SectionSpec(ID_CONTINUE_WATCHING, "未完待续", "直达上次观看进度；隐藏热剧时自动铺满整行"),
                            new SectionSpec(ID_HOT_DRAMAS, "近期热剧", "华语与海外近期热播剧集榜单"),
                            new SectionSpec(ID_HOT_MOVIES, "热门电影", "院线热映与近期全球高分新片"),
                            new SectionSpec(ID_HOT_ANIME, "热门动漫", "近期热播番剧与国创动画榜单"),
                            new SectionSpec(ID_HOT_VARIETY, "热门综艺", "近期热门华语与海外综艺榜单"),
                            new SectionSpec(ID_SOURCE_LIBRARY, "片源片库", "当前订阅源的分类标签与海报墙")));

    private TvHomeSections() {}

    static boolean isKnownId(String id) {
        if (id == null || id.isEmpty()) return false;
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            if (ALL_SPECS.get(i).id.equals(id)) return true;
        }
        return false;
    }

    static Set<String> parseHiddenIds(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        String[] parts = raw.split(",");
        for (String p : parts) {
            String trimmed = p == null ? "" : p.trim();
            if (isKnownId(trimmed)) out.add(trimmed);
        }
        // Safety floor: never allow all sections to be hidden simultaneously.
        if (out.size() >= ALL_SPECS.size()) {
            out.remove(ID_SOURCE_LIBRARY);
        }
        return out;
    }

    static String encodeHiddenIds(Set<String> hidden) {
        if (hidden == null || hidden.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            String id = ALL_SPECS.get(i).id;
            if (hidden.contains(id)) {
                if (sb.length() > 0) sb.append(',');
                sb.append(id);
            }
        }
        return sb.toString();
    }

    static Set<String> hiddenIds(Context ctx) {
        if (ctx == null) return Collections.emptySet();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            return parseHiddenIds(sp.getString(KEY_HIDDEN, ""));
        } catch (Throwable ignored) {
            return Collections.emptySet();
        }
    }

    static boolean isVisible(Context ctx, String sectionId) {
        if (!isKnownId(sectionId)) return true;
        return !hiddenIds(ctx).contains(sectionId);
    }

    static boolean canHide(Set<String> currentHidden, String sectionId) {
        if (!isKnownId(sectionId)) return false;
        int visibleCount = 0;
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            String id = ALL_SPECS.get(i).id;
            if (currentHidden == null || !currentHidden.contains(id)) {
                visibleCount++;
            }
        }
        boolean currentlyVisible = currentHidden == null || !currentHidden.contains(sectionId);
        return !currentlyVisible || visibleCount > 1;
    }

    /**
     * Toggles or sets section visibility. Returns {@code true} when the change was applied, or
     * {@code false} if rejected because hiding would leave zero visible sections.
     */
    static boolean setVisible(Context ctx, String sectionId, boolean visible) {
        if (ctx == null || !isKnownId(sectionId)) return false;
        Set<String> hidden = new LinkedHashSet<>(hiddenIds(ctx));
        if (visible) {
            hidden.remove(sectionId);
        } else {
            if (!canHide(hidden, sectionId)) return false;
            hidden.add(sectionId);
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_HIDDEN, encodeHiddenIds(hidden)).apply();
        } catch (Throwable ignored) {
        }
        return true;
    }

    static List<String> defaultOrderIds() {
        List<String> out = new ArrayList<>(ALL_SPECS.size());
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            out.add(ALL_SPECS.get(i).id);
        }
        return out;
    }

    static List<String> parseOrderIds(String raw) {
        Set<String> ordered = new LinkedHashSet<>();
        if (raw != null && !raw.trim().isEmpty()) {
            for (String p : raw.split(",")) {
                String trimmed = p == null ? "" : p.trim();
                if (isKnownId(trimmed)) ordered.add(trimmed);
            }
        }
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            ordered.add(ALL_SPECS.get(i).id);
        }
        return new ArrayList<>(ordered);
    }

    static String encodeOrderIds(List<String> order) {
        List<String> normalized = normalizeOrderIds(order);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < normalized.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(normalized.get(i));
        }
        return sb.toString();
    }

    static List<String> normalizeOrderIds(List<String> requested) {
        Set<String> ordered = new LinkedHashSet<>();
        if (requested != null) {
            for (String id : requested) {
                String trimmed = id == null ? "" : id.trim();
                if (isKnownId(trimmed)) ordered.add(trimmed);
            }
        }
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            ordered.add(ALL_SPECS.get(i).id);
        }
        return new ArrayList<>(ordered);
    }

    static List<String> loadOrder(Context ctx) {
        if (ctx == null) return defaultOrderIds();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            return parseOrderIds(sp.getString(KEY_ORDER, ""));
        } catch (Throwable ignored) {
            return defaultOrderIds();
        }
    }

    static SectionSpec specById(String id) {
        if (id == null) return null;
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            if (ALL_SPECS.get(i).id.equals(id)) return ALL_SPECS.get(i);
        }
        return null;
    }

    static List<SectionSpec> orderedSpecs(Context ctx) {
        List<String> order = loadOrder(ctx);
        List<SectionSpec> out = new ArrayList<>(order.size());
        for (String id : order) {
            SectionSpec spec = specById(id);
            if (spec != null) out.add(spec);
        }
        return out;
    }

    static void saveOrder(Context ctx, List<String> order) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit().putString(KEY_ORDER, encodeOrderIds(order)).apply();
        } catch (Throwable ignored) {
        }
    }

    static boolean saveState(Context ctx, List<String> order, Set<String> hiddenRequested) {
        if (ctx == null) return false;
        Set<String> cleanHidden = new LinkedHashSet<>();
        if (hiddenRequested != null) {
            for (String id : hiddenRequested) {
                if (isKnownId(id)) cleanHidden.add(id);
            }
        }
        if (cleanHidden.size() >= ALL_SPECS.size()) {
            return false;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            sp.edit()
                    .putString(KEY_HIDDEN, encodeHiddenIds(cleanHidden))
                    .putString(KEY_ORDER, encodeOrderIds(order))
                    .apply();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static String signature(Context ctx) {
        return encodeHiddenIds(hiddenIds(ctx))
                + "|"
                + encodeOrderIds(loadOrder(ctx))
                + "|ps="
                + posterSource(ctx);
    }

    static int visibleCount(Context ctx) {
        Set<String> hidden = hiddenIds(ctx);
        int count = 0;
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            if (!hidden.contains(ALL_SPECS.get(i).id)) count++;
        }
        return count;
    }

    static String summaryLabel(Context ctx) {
        return "已开启 " + visibleCount(ctx) + "/" + ALL_SPECS.size() + " 个板块";
    }

    /**
     * When "近期热剧" is hidden (or has no items) while "未完待续" remains enabled, "未完待续"
     * expands from a 2-card split block into a full-row horizontal shelf.
     */
    static boolean shouldExpandContinueWatchingFullRow(
            boolean continueWatchingVisible, boolean hotDramasVisible, boolean hasHotDramas) {
        return continueWatchingVisible && (!hotDramasVisible || !hasHotDramas);
    }

    static int maxContinueWatchingCards(boolean fullRow) {
        return fullRow ? FULL_ROW_CONTINUE_WATCHING_LIMIT : COMPACT_CONTINUE_WATCHING_LIMIT;
    }

    static List<String> visibleSectionIds(Set<String> hidden) {
        List<String> out = new ArrayList<>(ALL_SPECS.size());
        for (int i = 0; i < ALL_SPECS.size(); i++) {
            String id = ALL_SPECS.get(i).id;
            if (hidden == null || !hidden.contains(id)) out.add(id);
        }
        return out;
    }
}
