// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Unified Pan-Search Hub ({@code 盘搜}) for Android TV:
 *
 * <ul>
 *   <li>Dual search modes: {@link #MODE_SUBSCRIPTION} ({@code 订阅源搜索}) vs {@link #MODE_PAN_SEARCH}
 *       ({@code 盘搜}).
 *   <li>Channel 1: Self-configured PanSou instances ({@code fish2018/pansou} GET/POST API +
 *       optional JWT login / Bearer token + cloud drive filter).
 *   <li>Channel 2: Custom HTTP Pan-Search APIs ({@code GET}/{@code POST}, URL & body templates with
 *       {@code {wd}}/{@code {keyword}}/{@code {q}}/{@code {page}}, custom headers, JSON import, and
 *       universal PanSou / MacCMS / YpanSo / generic JSON / HTML cloud-share response parser).
 *   <li>Channel 3: Automatic extraction and categorization of dedicated pan-search sites from all
 *       added/enabled subscriptions (with optional inclusion of 4K netdisk VOD sites and per-site
 *       enable/disable control).
 *   <li>Built-in native Quark & UC share folder listing + {@link TvCloudShareResolver} playback
 *       fallback so user-configured PanSou / Custom APIs play even with zero subscriptions or
 *       missing {@code push_agent}.
 * </ul>
 */
final class PanSearchHub {
    static final int MODE_SUBSCRIPTION = 0;
    static final int MODE_PAN_SEARCH = 1;

    static final String PANSOU_PREFIX = "pansou://";
    static final String PANAPI_PREFIX = "panapi://";

    private static final String PREFS_FILE = "pan_search_hub";
    private static final String KEY_SEARCH_MODE = "active_search_mode";
    private static final String KEY_AUTO_EXTRACT = "auto_extract_from_subs";
    private static final String KEY_INCLUDE_NETDISK_VOD = "include_netdisk_vod_in_pan";
    private static final String KEY_PANSOU_LIST = "pansou_instances_json";
    private static final String KEY_CUSTOM_API_LIST = "custom_pan_apis_json";
    private static final String KEY_DISABLED_EXTRACTED = "disabled_extracted_keys";

    private static final int MAX_HTTP_BYTES = 8 * 1024 * 1024;
    private static final int MAX_PARSED_ITEMS = 200;
    private static final int MAX_SYNTHETIC_CACHE = 600;
    private static final long HTTP_TOTAL_BUDGET_MS = 20_000L;
    private static final long JWT_TOKEN_TTL_MS = 12L * 60L * 60L * 1000L;
    private static final ConcurrentHashMap<String, CachedJwtToken> JWT_TOKEN_CACHE =
            new ConcurrentHashMap<>();

    private static final class CachedJwtToken {
        final String token;
        final long fetchedAtMs;

        CachedJwtToken(String token, long fetchedAtMs) {
            this.token = token;
            this.fetchedAtMs = fetchedAtMs;
        }
    }

    private static final Map<String, ShareItemRecord> SYNTHETIC_ITEMS =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, ShareItemRecord>(64, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                Map.Entry<String, ShareItemRecord> eldest) {
                            return size() > MAX_SYNTHETIC_CACHE;
                        }
                    });

    private static final Pattern PLACEHOLDER_PATTERN =
            Pattern.compile("\\{(?:wd|kw|keyword|q|page|pg)\\}|\\*\\*");

    private static final Pattern CLOUD_SHARE_URL_PATTERN =
            Pattern.compile(
                    "(https?://(?:pan\\.quark\\.cn/s/[A-Za-z0-9_-]+"
                            + "|(?:drive|fast)\\.uc\\.cn/s/[A-Za-z0-9_-]+"
                            + "|(?:pan|yun)\\.baidu\\.com/(?:s/[A-Za-z0-9_-]+|share/init)"
                            + "|(?:www\\.)?(?:aliyundrive|alipan)\\.com/s/[A-Za-z0-9_-]+"
                            + "|(?:115|115cdn|anxia)\\.com/s/[A-Za-z0-9_-]+"
                            + "|(?:h5\\.)?cloud\\.189\\.cn/(?:t/[A-Za-z0-9_-]+|web/share|share\\.html)"
                            + "|(?:caiyun|yun)\\.139\\.com/(?:m/i|w/i)/[A-Za-z0-9_-]+"
                            + "|pan\\.xunlei\\.com/s/[A-Za-z0-9_-]+"
                            + "|(?:www\\.)?(?:123pan\\.com|123pan\\.cn|123684\\.com|123865\\.com|123912\\.com|123592\\.com)/s/[A-Za-z0-9_-]+(?:\\.html)?"
                            + "|(?:www\\.)?guangyapan\\.com/s/[A-Za-z0-9_-]+"
                            + "|mypikpak\\.com/s/[A-Za-z0-9_-]+)"
                            + "(?:\\?[^\\s\"'<>\\]\\)]*)?)",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern NEARBY_PWD_PATTERN =
            Pattern.compile(
                    "(?:(?:提取码|密码|访问码|口令)\\s*[:：=]?\\s*"
                            + "|(?<![A-Za-z0-9_-])(?:pwd|passcode|password|code)\\s*[:：=]\\s*)"
                            + "([A-Za-z0-9]{4,8})(?![A-Za-z0-9_-])",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern PWD_BOUNDARY_PATTERN =
            Pattern.compile(
                    "<\\s*(?:/p\\b|/div\\b|/li\\b|/tr\\b|a\\b)|https?://",
                    Pattern.CASE_INSENSITIVE);

    private PanSearchHub() {}

    static final class PanSouInstance {
        String id = "";
        String name = "";
        String baseUrl = "";
        String auth = "";
        String cloudTypes = "";
        boolean enabled = true;

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("baseUrl", baseUrl);
            o.put("auth", auth);
            o.put("cloudTypes", cloudTypes);
            o.put("enabled", enabled);
            return o;
        }

        static PanSouInstance fromJson(JSONObject o) {
            if (o == null) return null;
            PanSouInstance inst = new PanSouInstance();
            inst.id = o.optString("id", "").trim();
            if (inst.id.isEmpty()) inst.id = UUID.randomUUID().toString().substring(0, 8);
            inst.baseUrl = normalizePanSouBaseUrl(o.optString("baseUrl", o.optString("url", "")));
            if (inst.baseUrl.isEmpty()) return null;
            inst.name = o.optString("name", "").trim();
            if (inst.name.isEmpty()) inst.name = deriveDisplayName("PanSou", inst.baseUrl);
            inst.auth = o.optString("auth", "").trim();
            inst.cloudTypes = o.optString("cloudTypes", "").trim();
            inst.enabled = o.optBoolean("enabled", true);
            return inst;
        }

        Cms.Site toSite() {
            Cms.Site s = new Cms.Site();
            s.key = "pansou::" + id;
            s.originalKey = s.key;
            s.name = name.startsWith("PanSou") || name.contains("盘搜") ? name : ("PanSou · " + name);
            s.api = PANSOU_PREFIX + id;
            s.originalApi = s.api;
            s.group = "自配 PanSou";
            s.type = 3;
            s.searchable = true;
            s.quickSearch = true;
            s.changeable = true;
            return s;
        }
    }

    static final class CustomPanApi {
        String id = "";
        String name = "";
        String url = "";
        String method = "GET";
        String headers = "";
        String bodyTemplate = "";
        boolean enabled = true;

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("url", url);
            o.put("method", method);
            o.put("headers", headers);
            o.put("bodyTemplate", bodyTemplate);
            o.put("enabled", enabled);
            return o;
        }

        static CustomPanApi fromJson(JSONObject o) {
            if (o == null) return null;
            CustomPanApi api = new CustomPanApi();
            api.id = o.optString("id", "").trim();
            if (api.id.isEmpty()) api.id = UUID.randomUUID().toString().substring(0, 8);
            api.url = o.optString("url", o.optString("api", "")).trim();
            if (api.url.isEmpty() || !isHttpUrlOrTemplate(api.url)) return null;
            api.name = o.optString("name", "").trim();
            if (api.name.isEmpty()) api.name = deriveDisplayName("自定义盘搜", api.url);
            String m = o.optString("method", "GET").trim().toUpperCase(Locale.ROOT);
            api.method = "POST".equals(m) ? "POST" : "GET";
            api.headers = o.optString("headers", "").trim();
            api.bodyTemplate = o.optString("bodyTemplate", o.optString("body", "")).trim();
            api.enabled = o.optBoolean("enabled", true);
            return api;
        }

        Cms.Site toSite() {
            Cms.Site s = new Cms.Site();
            s.key = "panapi::" + id;
            s.originalKey = s.key;
            s.name = name;
            s.api = PANAPI_PREFIX + id;
            s.originalApi = s.api;
            s.group = "自定义盘搜";
            s.type = 3;
            s.searchable = true;
            s.quickSearch = true;
            s.changeable = true;
            return s;
        }
    }

    private static final class ShareLinkEntry {
        final String driveType;
        final String driveLabel;
        final String shareUrl;
        final String episodeLabel;

        ShareLinkEntry(String driveType, String driveLabel, String shareUrl, String episodeLabel) {
            this.driveType = driveType;
            this.driveLabel = driveLabel;
            this.shareUrl = shareUrl;
            this.episodeLabel = episodeLabel;
        }
    }

    private static final class ShareItemRecord {
        final String id;
        final String title;
        final String poster;
        final String remarks;
        final String content;
        final String searchQuery;
        final List<ShareLinkEntry> links;

        ShareItemRecord(
                String id,
                String title,
                String poster,
                String remarks,
                String content,
                String searchQuery,
                List<ShareLinkEntry> links) {
            this.id = id;
            this.title = title;
            this.poster = poster;
            this.remarks = remarks;
            this.content = content;
            this.searchQuery = searchQuery == null ? "" : searchQuery.trim();
            this.links = links;
        }
    }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
    }

    static int getSearchMode(Context ctx) {
        if (ctx == null) return MODE_SUBSCRIPTION;
        int m = prefs(ctx).getInt(KEY_SEARCH_MODE, MODE_SUBSCRIPTION);
        return m == MODE_PAN_SEARCH ? MODE_PAN_SEARCH : MODE_SUBSCRIPTION;
    }

    static void setSearchMode(Context ctx, int mode) {
        if (ctx == null) return;
        prefs(ctx)
                .edit()
                .putInt(
                        KEY_SEARCH_MODE,
                        mode == MODE_PAN_SEARCH ? MODE_PAN_SEARCH : MODE_SUBSCRIPTION)
                .apply();
    }

    static boolean isAutoExtractEnabled(Context ctx) {
        return ctx == null || prefs(ctx).getBoolean(KEY_AUTO_EXTRACT, true);
    }

    static void setAutoExtractEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        prefs(ctx).edit().putBoolean(KEY_AUTO_EXTRACT, enabled).apply();
    }

    static boolean isIncludeNetdiskVodEnabled(Context ctx) {
        return ctx != null && prefs(ctx).getBoolean(KEY_INCLUDE_NETDISK_VOD, false);
    }

    static void setIncludeNetdiskVodEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        prefs(ctx).edit().putBoolean(KEY_INCLUDE_NETDISK_VOD, enabled).apply();
    }

    static Set<String> getDisabledExtractedKeys(Context ctx) {
        if (ctx == null) return Collections.emptySet();
        Set<String> saved = prefs(ctx).getStringSet(KEY_DISABLED_EXTRACTED, Collections.emptySet());
        return saved == null ? Collections.emptySet() : new HashSet<>(saved);
    }

    static void setExtractedSiteEnabled(Context ctx, String siteKey, boolean enabled) {
        if (ctx == null || siteKey == null || siteKey.isEmpty()) return;
        Set<String> next = new HashSet<>(getDisabledExtractedKeys(ctx));
        if (enabled) next.remove(siteKey);
        else next.add(siteKey);
        prefs(ctx).edit().putStringSet(KEY_DISABLED_EXTRACTED, next).apply();
    }

    static List<PanSouInstance> listPanSouInstances(Context ctx) {
        List<PanSouInstance> out = new ArrayList<>();
        if (ctx == null) return out;
        String raw = prefs(ctx).getString(KEY_PANSOU_LIST, "[]");
        try {
            JSONArray arr = new JSONArray(raw == null || raw.isEmpty() ? "[]" : raw);
            for (int i = 0; i < arr.length(); i++) {
                PanSouInstance inst = PanSouInstance.fromJson(arr.optJSONObject(i));
                if (inst != null) out.add(inst);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static void savePanSouInstances(Context ctx, List<PanSouInstance> list) {
        if (ctx == null) return;
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (PanSouInstance inst : list) {
                if (inst == null) continue;
                try {
                    arr.put(inst.toJson());
                } catch (JSONException ignored) {
                }
            }
        }
        prefs(ctx).edit().putString(KEY_PANSOU_LIST, arr.toString()).apply();
    }

    static List<CustomPanApi> listCustomApis(Context ctx) {
        List<CustomPanApi> out = new ArrayList<>();
        if (ctx == null) return out;
        String raw = prefs(ctx).getString(KEY_CUSTOM_API_LIST, "[]");
        try {
            JSONArray arr = new JSONArray(raw == null || raw.isEmpty() ? "[]" : raw);
            for (int i = 0; i < arr.length(); i++) {
                CustomPanApi api = CustomPanApi.fromJson(arr.optJSONObject(i));
                if (api != null) out.add(api);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static void saveCustomApis(Context ctx, List<CustomPanApi> list) {
        if (ctx == null) return;
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (CustomPanApi api : list) {
                if (api == null) continue;
                try {
                    arr.put(api.toJson());
                } catch (JSONException ignored) {
                }
            }
        }
        prefs(ctx).edit().putString(KEY_CUSTOM_API_LIST, arr.toString()).apply();
    }

    static boolean isManagedSite(Cms.Site site) {
        if (site == null) return false;
        if (site.api != null
                && (site.api.startsWith(PANSOU_PREFIX) || site.api.startsWith(PANAPI_PREFIX))) {
            return true;
        }
        return isManagedSiteKey(site.key);
    }

    static boolean isManagedSiteKey(String siteKey) {
        if (siteKey == null) return false;
        return siteKey.startsWith("pansou::") || siteKey.startsWith("panapi::");
    }

    static boolean isManagedSiteKeyEnabled(Context ctx, String siteKey) {
        if (!isManagedSiteKey(siteKey)) return false;
        if (ctx == null) return true;
        if (siteKey.startsWith("pansou::")) {
            String id = siteKey.substring("pansou::".length()).trim();
            for (PanSouInstance inst : listPanSouInstances(ctx)) {
                if (id.equals(inst.id)) return inst.enabled;
            }
            return false;
        }
        if (siteKey.startsWith("panapi::")) {
            String id = siteKey.substring("panapi::".length()).trim();
            for (CustomPanApi api : listCustomApis(ctx)) {
                if (id.equals(api.id)) return api.enabled;
            }
            return false;
        }
        return false;
    }

    /**
     * Classifies whether a subscription {@link Cms.Site} belongs in {@code 盘搜} automatic
     * extraction. Strictly excludes Config Centers, personal drive mounters, and push agents.
     */
    static boolean isSubscriptionPanSite(Cms.Site site, boolean includeNetdiskVod) {
        if (site == null || !site.searchable || isManagedSite(site)) return false;
        String lowerApi = site.api == null ? "" : site.api.trim().toLowerCase(Locale.ROOT);
        String lowerKey = site.key == null ? "" : site.key.trim().toLowerCase(Locale.ROOT);
        String lowerName = site.name == null ? "" : site.name.trim().toLowerCase(Locale.ROOT);
        if (lowerApi.startsWith(TvNetdiskDriveClient.ENGINE_PREFIX)
                || lowerApi.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                || lowerApi.startsWith(AlistEngine.PREFIX)
                || lowerApi.contains("config")
                || lowerApi.contains("mydrive")
                || lowerApi.contains("setting")
                || lowerApi.startsWith("csp_push")
                || "push_agent".equals(lowerKey)
                || "cc".equals(lowerKey)
                || "csp_pan".equals(lowerApi)
                || "csp_panguard".equals(lowerApi)
                || lowerKey.contains("config")
                || lowerKey.contains("mydrive")
                || lowerName.contains("配置")
                || lowerName.contains("设置")
                || lowerName.contains("我的网盘")
                || lowerName.contains("我的云盘")) {
            return false;
        }
        if (PanSearchSupport.isPanSearchSite(site)) {
            return true;
        }
        return includeNetdiskVod && site.isNetdiskSite();
    }

    static List<Cms.Site> extractAutoPanSitesFromSubscription(
            MainActivity a, List<Cms.Site> subscriptionSites, boolean includeNetdiskVod) {
        List<Cms.Site> out = new ArrayList<>();
        if (subscriptionSites == null) return out;
        for (Cms.Site site : subscriptionSites) {
            if (site == null) continue;
            if (a != null && !TvSourceCheck.eligible(a, site)) continue;
            if (isSubscriptionPanSite(site, includeNetdiskVod)) {
                out.add(site);
            }
        }
        return out;
    }

    static List<Cms.Site> buildConfiguredSites(Context ctx) {
        List<Cms.Site> out = new ArrayList<>();
        for (PanSouInstance inst : listPanSouInstances(ctx)) {
            if (inst.enabled) out.add(inst.toSite());
        }
        for (CustomPanApi api : listCustomApis(ctx)) {
            if (api.enabled) out.add(api.toSite());
        }
        return out;
    }

    static int totalConfiguredCount(Context ctx) {
        if (ctx == null) return 0;
        return listPanSouInstances(ctx).size() + listCustomApis(ctx).size();
    }

    /**
     * Produces the active candidate sites for the requested search mode ({@link #MODE_SUBSCRIPTION}
     * vs {@link #MODE_PAN_SEARCH}).
     */
    static List<Cms.Site> partitionSitesForMode(
            MainActivity a, List<Cms.Site> availableSubscriptionSites, int mode) {
        boolean autoExtract = isAutoExtractEnabled(a);
        boolean includeVod = isIncludeNetdiskVodEnabled(a);
        if (mode == MODE_PAN_SEARCH) {
            List<Cms.Site> panSites = new ArrayList<>();
            if (a == null || !a.privateMode) {
                panSites.addAll(buildConfiguredSites(a));
            }
            if (autoExtract && availableSubscriptionSites != null) {
                Set<String> disabled = getDisabledExtractedKeys(a);
                for (Cms.Site s : availableSubscriptionSites) {
                    if (s == null) continue;
                    if (isSubscriptionPanSite(s, includeVod) && !disabled.contains(s.key)) {
                        panSites.add(s);
                    }
                }
            }
            return a != null
                    ? TvNetdiskOrderStore.applyPanSearchOrder(
                            panSites, TvNetdiskOrderStore.loadPanSearchOrder(a))
                    : panSites;
        }
        // MODE_SUBSCRIPTION: keep regular VOD sites; move dedicated pan-search sites to 盘搜 when
        // auto-extraction is enabled so the two tabs stay cleanly separated without duplicates.
        List<Cms.Site> vodSites = new ArrayList<>();
        if (availableSubscriptionSites != null) {
            for (Cms.Site s : availableSubscriptionSites) {
                if (s == null || isManagedSite(s)) continue;
                if (autoExtract && PanSearchSupport.isPanSearchSite(s)) continue;
                vodSites.add(s);
            }
        }
        return vodSites;
    }

    static String normalizePanSouBaseUrl(String raw) {
        if (raw == null) return "";
        String u = raw.trim();
        if (u.isEmpty()) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            u = "http://" + u;
        }
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        String lower = u.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/api/search")) {
            u = u.substring(0, u.length() - "/api/search".length());
        } else if (lower.endsWith("/api")) {
            u = u.substring(0, u.length() - "/api".length());
        }
        return Cms.isHttp(u) ? u : "";
    }

    private static boolean isHttpUrlOrTemplate(String raw) {
        if (raw == null) return false;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String deriveDisplayName(String prefix, String url) {
        try {
            String cleaned =
                    url.replace("{wd}", "")
                            .replace("{keyword}", "")
                            .replace("{q}", "")
                            .replace("{page}", "")
                            .replace("{pg}", "");
            URI uri = new URI(cleaned);
            String host = uri.getHost();
            if (host != null && !host.isEmpty()) {
                return prefix + " (" + host + ")";
            }
        } catch (Throwable ignored) {
        }
        return prefix;
    }

    static SourceEngine openEngine(MainActivity a, Cms.Config snapshot, Cms.Site site)
            throws IOException {
        if (site == null || site.api == null) throw new IOException("无效盘搜配置");
        if (site.api.startsWith(PANSOU_PREFIX)) {
            String id = site.api.substring(PANSOU_PREFIX.length()).trim();
            for (PanSouInstance inst : listPanSouInstances(a)) {
                if (id.equals(inst.id)) {
                    return new Engine(a, snapshot, site, inst, null);
                }
            }
            throw new IOException("PanSou 实例不存在或已被移除");
        }
        if (site.api.startsWith(PANAPI_PREFIX)) {
            String id = site.api.substring(PANAPI_PREFIX.length()).trim();
            for (CustomPanApi api : listCustomApis(a)) {
                if (id.equals(api.id)) {
                    return new Engine(a, snapshot, site, null, api);
                }
            }
            throw new IOException("自定义盘搜接口不存在或已被移除");
        }
        throw new IOException("未知盘搜协议: " + site.api);
    }

    // ==================== Native PanSou & Custom Pan-Search SourceEngine ====================

    static final class Engine implements SourceEngine {
        private final MainActivity activity;
        private final Cms.Config config;
        private final Cms.Site site;
        private final PanSouInstance pansou;
        private final CustomPanApi customApi;

        Engine(
                MainActivity activity,
                Cms.Config config,
                Cms.Site site,
                PanSouInstance pansou,
                CustomPanApi customApi) {
            this.activity = activity;
            this.config = config;
            this.site = site;
            this.pansou = pansou;
            this.customApi = customApi;
        }

        @Override
        public String home() {
            return "{\"class\":[],\"list\":[]}";
        }

        @Override
        public String homeVideos() {
            return "{\"list\":[]}";
        }

        @Override
        public String category(String tid, int page) {
            return "{\"page\":1,\"pagecount\":1,\"list\":[]}";
        }

        @Override
        public String category(String tid, int page, Map<String, String> filters) {
            return "{\"page\":1,\"pagecount\":1,\"list\":[]}";
        }

        @Override
        public boolean requiresExternalRuntime() {
            return false;
        }

        @Override
        public String search(String keyword, int page) throws Exception {
            String kw = keyword == null ? "" : keyword.trim();
            if (kw.isEmpty()) return "{\"list\":[]}";
            List<ShareItemRecord> records =
                    pansou != null
                            ? executePanSouSearch(pansou, kw, Math.max(1, page))
                            : executeCustomApiSearch(customApi, kw, Math.max(1, page));
            JSONArray list = new JSONArray();
            for (ShareItemRecord rec : records) {
                SYNTHETIC_ITEMS.put(rec.id, rec);
                list.put(recordToVodJson(rec));
            }
            JSONObject root = new JSONObject();
            root.put("page", Math.max(1, page));
            root.put("pagecount", records.isEmpty() ? 1 : Math.max(1, page));
            root.put("list", list);
            return root.toString();
        }

        @Override
        public String detail(String id) throws Exception {
            if (id == null || id.trim().isEmpty()) return "{\"list\":[]}";
            String trimmed = id.trim();
            ShareItemRecord rec = SYNTHETIC_ITEMS.get(trimmed);
            if (rec == null && trimmed.startsWith("mmps://")) {
                rec = decodeStatelessRecordId(trimmed);
            }
            if (rec == null && isShareLink(trimmed)) {
                String drive = detectDriveType(trimmed, "");
                List<ShareLinkEntry> single =
                        Collections.singletonList(
                                new ShareLinkEntry(
                                        drive, driveDisplayName(drive), trimmed, "分享资源"));
                rec =
                        new ShareItemRecord(
                                trimmed, "网盘资源", "", driveDisplayName(drive), trimmed, "", single);
            }
            if (rec == null) {
                return "{\"list\":[]}";
            }
            JSONObject vod = recordToDetailVodJson(activity, rec);
            JSONArray list = new JSONArray();
            list.put(vod);
            JSONObject out = new JSONObject();
            out.put("list", list);
            return out.toString();
        }

        @Override
        public String player(String flag, String id) throws Exception {
            String target = id == null ? "" : id.trim();
            if (target.isEmpty()) throw new IOException("播放链接为空");
            // 1. Direct native Quark / UC episode specs (expanded when push_agent is absent)
            if (activity != null) {
                SourceController.ensureProxy(activity, config);
                Map<String, String> vault = NetdiskCookieSync.readVaultMap(activity);
                String drive = TvCloudShareResolver.detectDriveFromLineName(flag);
                if ("quark".equals(drive)
                        || target.contains("pan.quark.cn")
                        || target.contains("++")) {
                    String quarkCookie = vault.get("quark");
                    TvCloudShareResolver.QuarkShareSpec spec =
                            TvCloudShareResolver.parseQuarkShareSpec(target);
                    if (spec == null && target.contains("pan.quark.cn/s/")) {
                        spec = resolveFirstQuarkVideoSpecFromShareUrl(target, quarkCookie);
                    }
                    if (spec != null && quarkCookie != null && !quarkCookie.isEmpty()) {
                        String json =
                                TvCloudShareResolver.resolveQuarkSharePlayerJson(
                                        activity, config, site, spec, quarkCookie, flag);
                        if (json != null && !json.isEmpty()) return json;
                    }
                }
                if ("uc".equals(drive)
                        || target.contains("drive.uc.cn")
                        || target.contains("fast.uc.cn")
                        || (target.startsWith("{") && target.contains("\"share_fid_token\""))) {
                    String ucCookie = vault.get("uc");
                    String ucSpecJson = target;
                    if (!ucSpecJson.startsWith("{") && ucSpecJson.contains(".uc.cn/s/")) {
                        ucSpecJson = resolveFirstUcVideoSpecJsonFromShareUrl(ucSpecJson, ucCookie);
                    }
                    if (ucSpecJson != null
                            && ucSpecJson.startsWith("{")
                            && ucCookie != null
                            && !ucCookie.isEmpty()) {
                        String json =
                                TvCloudShareResolver.resolveUcSharePlayerJson(
                                        activity,
                                        config,
                                        site,
                                        ucSpecJson,
                                        ucCookie,
                                        vault.get("uc_tv"));
                        if (json != null && !json.isEmpty()) return json;
                    }
                }
            }
            // 2. Fallback to push:// target so PlaybackController.resolveShareOrPushTarget uses
            // push_agent if available in active subscription
            String cleanShare = PanSearchSupport.stripPushScheme(target);
            JSONObject res = new JSONObject();
            res.put("parse", 0);
            res.put("url", isShareLink(cleanShare) ? ("push://" + cleanShare) : target);
            return res.toString();
        }

        @Override
        public void close() {}
    }

    // ==================== HTTP Execution & Universal Response Parser ====================

    static List<ShareItemRecord> executePanSouSearch(PanSouInstance inst, String keyword, int page)
            throws Exception {
        String base = normalizePanSouBaseUrl(inst.baseUrl);
        if (base.isEmpty()) throw new IOException("PanSou 地址无效");
        return executePanSouSearchAttempt(inst, base, keyword, page, true);
    }

    private static List<ShareItemRecord> executePanSouSearchAttempt(
            PanSouInstance inst, String base, String keyword, int page, boolean allowAuthRetry)
            throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json, text/plain, */*");
        headers.put("User-Agent", Cms.MOBILE_USER_AGENT);
        boolean usedCachedJwt = applyPanSouAuthHeader(base, inst.auth, headers, !allowAuthRetry);

        String encodedKw = URLEncoder.encode(keyword, "UTF-8");
        String normalizedCloudTypes = normalizeCloudTypesCsv(inst.cloudTypes);
        StringBuilder getUrl =
                new StringBuilder(base)
                        .append("/api/search?kw=")
                        .append(encodedKw)
                        .append("&res=merge");
        if (page > 1) getUrl.append("&page=").append(page);
        if (!normalizedCloudTypes.isEmpty()) {
            getUrl.append("&cloud_types=").append(URLEncoder.encode(normalizedCloudTypes, "UTF-8"));
        }

        String raw = null;
        IOException firstErr = null;
        try {
            raw = httpRequest("GET", getUrl.toString(), headers, null);
        } catch (IOException e) {
            if (allowAuthRetry && isAuthFailureError(e) && usedCachedJwt) {
                evictPanSouJwtCache(base, inst.auth);
                return executePanSouSearchAttempt(inst, base, keyword, page, false);
            }
            firstErr = e;
        }
        if (raw != null) {
            PanSouErrorEnvelope envErr = inspectPanSouJsonError(raw);
            if (envErr != null) {
                if (allowAuthRetry && envErr.authError && usedCachedJwt) {
                    evictPanSouJwtCache(base, inst.auth);
                    return executePanSouSearchAttempt(inst, base, keyword, page, false);
                }
                throw new IOException(envErr.message);
            }
        }
        List<ShareItemRecord> parsed =
                raw != null
                        ? parseUniversalResponse(raw, keyword, "ps:" + inst.id)
                        : Collections.emptyList();
        if (!parsed.isEmpty()) return parsed;
        // If GET already returned a valid PanSou JSON success envelope with 0 results, do not
        // double latency by firing an identical POST /api/search.
        if (firstErr == null && isValidPanSouSuccessEnvelope(raw)) {
            return parsed;
        }

        // Fallback to PanSou POST /api/search JSON contract (for POST-only deployments / proxies)
        JSONObject postBody = new JSONObject();
        postBody.put("kw", keyword);
        postBody.put("page", page);
        postBody.put("res", "merge");
        if (!normalizedCloudTypes.isEmpty()) {
            JSONArray cts = new JSONArray();
            for (String part : normalizedCloudTypes.split(",")) {
                if (!part.trim().isEmpty()) cts.put(part.trim());
            }
            if (cts.length() > 0) postBody.put("cloud_types", cts);
        }
        Map<String, String> postHeaders = new LinkedHashMap<>(headers);
        postHeaders.put("Content-Type", "application/json; charset=utf-8");
        try {
            String postRaw =
                    httpRequest("POST", base + "/api/search", postHeaders, postBody.toString());
            PanSouErrorEnvelope postEnvErr = inspectPanSouJsonError(postRaw);
            if (postEnvErr != null) {
                if (allowAuthRetry && postEnvErr.authError && usedCachedJwt) {
                    evictPanSouJwtCache(base, inst.auth);
                    return executePanSouSearchAttempt(inst, base, keyword, page, false);
                }
                throw new IOException(postEnvErr.message);
            }
            List<ShareItemRecord> postParsed =
                    parseUniversalResponse(postRaw, keyword, "ps:" + inst.id);
            if (!postParsed.isEmpty() || firstErr == null) return postParsed;
        } catch (IOException postErr) {
            if (allowAuthRetry && isAuthFailureError(postErr) && usedCachedJwt) {
                evictPanSouJwtCache(base, inst.auth);
                return executePanSouSearchAttempt(inst, base, keyword, page, false);
            }
            if (firstErr != null) throw firstErr;
            throw postErr;
        }
        return parsed;
    }

    static String normalizeCloudTypesCsv(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String part : raw.trim().split("[,，、;；\\s]+")) {
            String clean = part.trim().toLowerCase(Locale.ROOT);
            if (clean.isEmpty()) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(clean);
        }
        return sb.toString();
    }

    private static final class PanSouErrorEnvelope {
        final boolean authError;
        final String message;

        PanSouErrorEnvelope(boolean authError, String message) {
            this.authError = authError;
            this.message = message;
        }
    }

    private static boolean isAuthFailureError(IOException e) {
        if (e == null || e.getMessage() == null) return false;
        String m = e.getMessage().toLowerCase(Locale.ROOT);
        return m.contains("http 401") || m.contains("http 403") || m.contains("unauthorized");
    }

    private static PanSouErrorEnvelope inspectPanSouJsonError(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{")) return null;
        try {
            JSONObject root = new JSONObject(trimmed);
            if (!root.has("code")) return null;
            int code = root.optInt("code", 0);
            if (code == 0 || code == 200) return null;
            String msg =
                    firstNonEmpty(
                            safeOptString(root, "message"),
                            safeOptString(root, "msg"),
                            safeOptString(root, "error"));
            boolean auth =
                    code == 401
                            || code == 403
                            || msg.toLowerCase(Locale.ROOT).contains("token")
                            || msg.toLowerCase(Locale.ROOT).contains("auth")
                            || msg.contains("登录")
                            || msg.contains("鉴权");
            if (code >= 400 || code < 0 || auth) {
                String desc =
                        auth
                                ? ("PanSou 鉴权失败" + (msg.isEmpty() ? "，请检查账号或 Token" : "：" + msg))
                                : ("PanSou 返回错误 (" + code + ")" + (msg.isEmpty() ? "" : "：" + msg));
                return new PanSouErrorEnvelope(auth, desc);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isValidPanSouSuccessEnvelope(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{")) return false;
        try {
            JSONObject root = new JSONObject(trimmed);
            int code = root.optInt("code", -1);
            if ((code == 0 || code == 200) && (root.has("data") || root.has("merged_by_type"))) {
                return true;
            }
            return root.optJSONObject("data") != null
                    && (root.optJSONObject("data").has("merged_by_type")
                            || root.optJSONObject("data").has("total")
                            || root.optJSONObject("data").has("results"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void evictPanSouJwtCache(String base, String auth) {
        if (base == null || auth == null) return;
        JWT_TOKEN_CACHE.remove(base + "|" + auth.trim());
    }

    private static boolean applyPanSouAuthHeader(
            String base, String auth, Map<String, String> headers, boolean forceRefresh)
            throws IOException {
        if (auth == null || auth.trim().isEmpty()) return false;
        String trimmed = auth.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("bearer ")) {
            headers.put("Authorization", trimmed);
            return false;
        }
        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            headers.put("Authorization", "Bearer " + trimmed);
            return false;
        }
        String cacheKey = base + "|" + trimmed;
        long now = System.currentTimeMillis();
        if (!forceRefresh) {
            CachedJwtToken cached = JWT_TOKEN_CACHE.get(cacheKey);
            if (cached != null
                    && !cached.token.isEmpty()
                    && now - cached.fetchedAtMs < JWT_TOKEN_TTL_MS) {
                headers.put("Authorization", "Bearer " + cached.token);
                return true;
            }
        } else {
            JWT_TOKEN_CACHE.remove(cacheKey);
        }
        try {
            JSONObject login = new JSONObject();
            login.put("username", trimmed.substring(0, colon));
            login.put("password", trimmed.substring(colon + 1));
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Content-Type", "application/json; charset=utf-8");
            h.put("Accept", "application/json");
            String resp = httpRequest("POST", base + "/api/auth/login", h, login.toString());
            JSONObject obj = new JSONObject(resp);
            String token = obj.optString("token", "").trim();
            if (token.isEmpty() && obj.optJSONObject("data") != null) {
                token = obj.optJSONObject("data").optString("token", "").trim();
            }
            if (!token.isEmpty()) {
                JWT_TOKEN_CACHE.put(cacheKey, new CachedJwtToken(token, now));
                headers.put("Authorization", "Bearer " + token);
                return false;
            }
        } catch (IOException io) {
            if (isAuthFailureError(io)) {
                throw new IOException("PanSou 登录鉴权失败（" + io.getMessage() + "）", io);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static List<ShareItemRecord> executeCustomApiSearch(CustomPanApi api, String keyword, int page)
            throws Exception {
        if (api == null || api.url == null || api.url.trim().isEmpty()) {
            throw new IOException("自定义接口地址为空");
        }
        Map<String, String> headers = parseCustomHeaders(api.headers);
        if (!headers.containsKey("User-Agent")) {
            headers.put("User-Agent", Cms.MOBILE_USER_AGENT);
        }
        if (!headers.containsKey("Accept")) {
            headers.put("Accept", "application/json, text/html, */*");
        }

        String encodedKw = URLEncoder.encode(keyword, "UTF-8");
        String urlStr = api.url.trim();
        boolean hasKeywordPlaceholder = containsKeywordPlaceholder(urlStr);
        boolean hasAnyPlaceholder =
                hasKeywordPlaceholder || urlStr.contains("{page}") || urlStr.contains("{pg}");
        if (hasAnyPlaceholder) {
            urlStr = applyPlaceholdersSinglePass(urlStr, encodedKw, page);
        }
        if (!hasKeywordPlaceholder && "GET".equalsIgnoreCase(api.method)) {
            int hashIdx = urlStr.indexOf('#');
            String frag = hashIdx >= 0 ? urlStr.substring(hashIdx) : "";
            String basePart = hashIdx >= 0 ? urlStr.substring(0, hashIdx) : urlStr;
            String sep = basePart.contains("?") ? "&" : "?";
            String pagePart =
                    (basePart.contains("page=") || basePart.contains("pg="))
                            ? ""
                            : ("&page=" + page);
            if (basePart.toLowerCase(Locale.ROOT).endsWith("/api/search")) {
                urlStr = basePart + sep + "kw=" + encodedKw + "&res=merge" + pagePart + frag;
            } else {
                urlStr =
                        basePart + sep + "kw=" + encodedKw + "&wd=" + encodedKw + "&q=" + encodedKw
                                + pagePart + frag;
            }
        }

        String body = null;
        if ("POST".equalsIgnoreCase(api.method)) {
            String tpl = api.bodyTemplate == null ? "" : api.bodyTemplate.trim();
            if (tpl.isEmpty()) {
                JSONObject def = new JSONObject();
                def.put("kw", keyword);
                def.put("q", keyword);
                def.put("wd", keyword);
                def.put("page", page);
                def.put("res", "merge");
                body = def.toString();
                if (!headers.containsKey("Content-Type")) {
                    headers.put("Content-Type", "application/json; charset=utf-8");
                }
            } else {
                boolean jsonLike = tpl.startsWith("{") || tpl.startsWith("[");
                String repKw = jsonLike ? escapeJsonString(keyword) : encodedKw;
                body = applyPlaceholdersSinglePass(tpl, repKw, page);
                if (!headers.containsKey("Content-Type")) {
                    headers.put(
                            "Content-Type",
                            jsonLike
                                    ? "application/json; charset=utf-8"
                                    : "application/x-www-form-urlencoded; charset=utf-8");
                }
            }
        }

        String raw = httpRequest(api.method, urlStr, headers, body);
        return parseUniversalResponse(raw, keyword, "api:" + api.id);
    }

    private static boolean containsKeywordPlaceholder(String template) {
        return template != null
                && (template.contains("{wd}")
                        || template.contains("{kw}")
                        || template.contains("{keyword}")
                        || template.contains("{q}")
                        || template.contains("**"));
    }

    private static String applyPlaceholdersSinglePass(String template, String repKw, int page) {
        if (template == null || template.isEmpty()) return "";
        Matcher m = PLACEHOLDER_PATTERN.matcher(template);
        StringBuffer sb = new StringBuffer(template.length() + 32);
        String pageStr = String.valueOf(page);
        while (m.find()) {
            String tok = m.group(0);
            String replacement = ("{page}".equals(tok) || "{pg}".equals(tok)) ? pageStr : repKw;
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean hasHeaderControlChars(String s) {
        return s != null && (s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\0') >= 0);
    }

    static Map<String, String> parseCustomHeaders(String rawHeaders) {
        Map<String, String> out = new LinkedHashMap<>();
        if (rawHeaders == null || rawHeaders.trim().isEmpty()) return out;
        String trimmed = rawHeaders.trim();
        if (trimmed.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                Iterator<String> it = obj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (k == null) continue;
                    String ck = k.trim();
                    String cv = safeOptString(obj, k);
                    if (!ck.isEmpty()
                            && !cv.isEmpty()
                            && !hasHeaderControlChars(ck)
                            && !hasHeaderControlChars(cv)) {
                        out.put(ck, cv);
                    }
                }
                return out;
            } catch (Throwable ignored) {
            }
        }
        for (String line : trimmed.split("\\r?\\n")) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                String k = line.substring(0, colon).trim();
                String v = line.substring(colon + 1).trim();
                if (!k.isEmpty()
                        && !v.isEmpty()
                        && !hasHeaderControlChars(k)
                        && !hasHeaderControlChars(v)) {
                    out.put(k, v);
                }
            }
        }
        return out;
    }

    private static String escapeJsonString(String s) {
        if (s == null || s.isEmpty()) return "";
        String quoted = JSONObject.quote(s);
        return quoted.length() >= 2 ? quoted.substring(1, quoted.length() - 1) : "";
    }

    private static int effectivePort(URL u) {
        int p = u.getPort();
        if (p > 0) return p;
        return "https".equalsIgnoreCase(u.getProtocol()) ? 443 : 80;
    }

    private static boolean isSameOrigin(URL a, URL b) {
        if (a == null || b == null) return false;
        String pa = a.getProtocol() == null ? "" : a.getProtocol().toLowerCase(Locale.ROOT);
        String pb = b.getProtocol() == null ? "" : b.getProtocol().toLowerCase(Locale.ROOT);
        String ha = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.ROOT);
        String hb = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.ROOT);
        return pa.equals(pb) && ha.equals(hb) && effectivePort(a) == effectivePort(b);
    }

    private static void validateHttpUrlProtocol(URL u) throws IOException {
        String proto =
                u == null || u.getProtocol() == null
                        ? ""
                        : u.getProtocol().toLowerCase(Locale.ROOT);
        if (!"http".equals(proto) && !"https".equals(proto)) {
            throw new IOException("不支持的协议: " + proto);
        }
        if (u.getHost() == null || u.getHost().trim().isEmpty()) {
            throw new IOException("无效的目标主机");
        }
    }

    private static String httpRequest(
            String method, String urlStr, Map<String, String> headers, String body)
            throws IOException {
        URL current = new URL(urlStr);
        validateHttpUrlProtocol(current);
        String reqMethod = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        Map<String, String> reqHeaders = new LinkedHashMap<>();
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (k != null
                        && v != null
                        && !hasHeaderControlChars(k)
                        && !hasHeaderControlChars(v)) {
                    reqHeaders.put(k, v);
                }
            }
        }
        long deadlineNano = System.nanoTime() + HTTP_TOTAL_BUDGET_MS * 1_000_000L;
        for (int redirect = 0; redirect < 6; redirect++) {
            long remMs = (deadlineNano - System.nanoTime()) / 1_000_000L;
            if (remMs <= 0L) throw new IOException("盘搜请求超时");
            int stepCap = (int) Math.max(1000L, Math.min(15000L, remMs));
            HttpURLConnection conn = ProxyAddress.openHttpConnection(current, false);
            boolean fastFail = RequestScope.isSearchFastFail();
            conn.setConnectTimeout(
                    Math.min(
                            stepCap, RequestScope.boundedTimeoutMs(fastFail ? 5000 : 10000, 1200)));
            conn.setReadTimeout(
                    Math.min(
                            stepCap, RequestScope.boundedTimeoutMs(fastFail ? 8000 : 15000, 1500)));
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(reqMethod);
            for (Map.Entry<String, String> e : reqHeaders.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            RequestScope.attach(conn);
            try {
                if ("POST".equals(reqMethod) && body != null) {
                    conn.setDoOutput(true);
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(payload.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(payload);
                    }
                }
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) throw new IOException("接口重定向无目标地址");
                    URL nextUrl = new URL(current, loc.trim());
                    validateHttpUrlProtocol(nextUrl);
                    if ("https".equalsIgnoreCase(current.getProtocol())
                            && "http".equalsIgnoreCase(nextUrl.getProtocol())) {
                        throw new IOException("拒绝从 HTTPS 降级重定向到 HTTP");
                    }
                    if (!isSameOrigin(current, nextUrl)) {
                        Iterator<Map.Entry<String, String>> hit = reqHeaders.entrySet().iterator();
                        while (hit.hasNext()) {
                            String hk = hit.next().getKey();
                            if ("authorization".equalsIgnoreCase(hk)
                                    || "cookie".equalsIgnoreCase(hk)
                                    || "proxy-authorization".equalsIgnoreCase(hk)) {
                                hit.remove();
                            }
                        }
                    }
                    if (code == 301 || code == 302 || code == 303) {
                        reqMethod = "GET";
                        body = null;
                        Iterator<Map.Entry<String, String>> hit = reqHeaders.entrySet().iterator();
                        while (hit.hasNext()) {
                            String hk = hit.next().getKey();
                            if ("content-type".equalsIgnoreCase(hk)
                                    || "content-length".equalsIgnoreCase(hk)) {
                                hit.remove();
                            }
                        }
                    }
                    current = nextUrl;
                    continue;
                }
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }
                try (InputStream in = conn.getInputStream();
                        ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) >= 0) {
                        if (System.nanoTime() > deadlineNano) {
                            throw new IOException("盘搜响应读取超时");
                        }
                        total += n;
                        if (total > MAX_HTTP_BYTES) {
                            throw new IOException("响应超过 8MB 上限");
                        }
                        bos.write(buf, 0, n);
                    }
                    return new String(bos.toByteArray(), StandardCharsets.UTF_8);
                }
            } finally {
                RequestScope.detach(conn);
                conn.disconnect();
            }
        }
        throw new IOException("接口重定向次数过多");
    }

    private static String safeOptString(JSONObject obj, String key) {
        if (obj == null || key == null || obj.isNull(key)) return "";
        Object val = obj.opt(key);
        if (val == null || val == JSONObject.NULL) return "";
        String s = String.valueOf(val).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static String safeOptArrayString(JSONArray arr, int idx) {
        if (arr == null || idx < 0 || idx >= arr.length() || arr.isNull(idx)) return "";
        Object val = arr.opt(idx);
        if (val == null || val == JSONObject.NULL) return "";
        String s = String.valueOf(val).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static final char[] B64URL_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    private static String encodeBase64UrlNoPad(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder sb = new StringBuilder(((data.length + 2) / 3) * 4);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            int b1 = i < data.length ? (data[i++] & 0xFF) : -1;
            int b2 = i < data.length ? (data[i++] & 0xFF) : -1;
            sb.append(B64URL_ALPHABET[b0 >>> 2]);
            if (b1 < 0) {
                sb.append(B64URL_ALPHABET[(b0 & 0x03) << 4]);
                break;
            }
            sb.append(B64URL_ALPHABET[((b0 & 0x03) << 4) | (b1 >>> 4)]);
            if (b2 < 0) {
                sb.append(B64URL_ALPHABET[(b1 & 0x0F) << 2]);
                break;
            }
            sb.append(B64URL_ALPHABET[((b1 & 0x0F) << 2) | (b2 >>> 6)]);
            sb.append(B64URL_ALPHABET[b2 & 0x3F]);
        }
        return sb.toString();
    }

    private static byte[] decodeBase64Url(String str) {
        if (str == null || str.isEmpty()) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream((str.length() * 3) / 4 + 2);
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            if (c == '=') break;
            int val;
            if (c >= 'A' && c <= 'Z') val = c - 'A';
            else if (c >= 'a' && c <= 'z') val = c - 'a' + 26;
            else if (c >= '0' && c <= '9') val = c - '0' + 52;
            else if (c == '-' || c == '+') val = 62;
            else if (c == '_' || c == '/') val = 63;
            else continue;
            buffer = (buffer << 6) | val;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                bos.write((buffer >>> bits) & 0xFF);
            }
        }
        return bos.toByteArray();
    }

    private static String buildStatelessRecordId(
            String title, String searchQuery, List<ShareLinkEntry> links, String fallbackId) {
        if (links == null || links.isEmpty()) return fallbackId;
        try {
            JSONObject payload = new JSONObject();
            if (title != null && !title.isEmpty()) {
                payload.put("t", title.length() > 80 ? title.substring(0, 80) : title);
            }
            if (searchQuery != null && !searchQuery.trim().isEmpty()) {
                String q = searchQuery.trim();
                payload.put("q", q.length() > 48 ? q.substring(0, 48) : q);
            }
            JSONArray arr = new JSONArray();
            int cap = Math.min(links.size(), 6);
            for (int i = 0; i < cap; i++) {
                arr.put(links.get(i).shareUrl);
            }
            payload.put("u", arr);
            return "mmps://"
                    + encodeBase64UrlNoPad(payload.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return fallbackId;
        }
    }

    private static ShareItemRecord decodeStatelessRecordId(String mmpsId) {
        if (mmpsId == null || !mmpsId.startsWith("mmps://")) return null;
        try {
            String raw =
                    new String(
                            decodeBase64Url(mmpsId.substring("mmps://".length()).trim()),
                            StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);
            String title = firstNonEmpty(safeOptString(obj, "t"), "网盘资源");
            String query = safeOptString(obj, "q");
            List<ShareLinkEntry> links = new ArrayList<>();
            Set<String> badges = new LinkedHashSet<>();
            JSONArray arr = obj.optJSONArray("u");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String u = safeOptArrayString(arr, i);
                    if (isShareLink(u)) {
                        String d = detectDriveType(u, "");
                        String dl = driveDisplayName(d);
                        links.add(new ShareLinkEntry(d, dl, u, cleanEpisodeTitle(title)));
                        badges.add(dl);
                    }
                }
            } else {
                String single = safeOptString(obj, "u");
                if (isShareLink(single)) {
                    String d = detectDriveType(single, "");
                    String dl = driveDisplayName(d);
                    links.add(new ShareLinkEntry(d, dl, single, cleanEpisodeTitle(title)));
                    badges.add(dl);
                }
            }
            if (links.isEmpty()) return null;
            return new ShareItemRecord(
                    mmpsId, title, "", TextUtils.join("/", badges), title, query, links);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Universal response parser handling PanSou {@code merged_by_type} / {@code results[]},
     * MacCMS {@code list[]}, YpanSo/BpanSo {@code disks[]}, generic JSON arrays, and raw HTML.
     */
    static List<ShareItemRecord> parseUniversalResponse(
            String raw, String fallbackTitle, String idPrefix) {
        List<ShareItemRecord> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        String trimmed = raw.trim();
        Set<String> seenShareUrls = new HashSet<>();
        int index = 0;

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                if (trimmed.startsWith("[")) {
                    JSONArray arr = new JSONArray(trimmed);
                    index =
                            parseJsonItemArray(
                                    arr, fallbackTitle, idPrefix, seenShareUrls, out, index);
                    if (!out.isEmpty()) return out;
                } else {
                    JSONObject root = new JSONObject(trimmed);
                    JSONObject dataObj = root.optJSONObject("data");

                    // 1. PanSou standard data.merged_by_type
                    JSONObject merged =
                            dataObj != null
                                    ? dataObj.optJSONObject("merged_by_type")
                                    : root.optJSONObject("merged_by_type");
                    if (merged != null) {
                        Iterator<String> driveKeys = merged.keys();
                        while (driveKeys.hasNext() && out.size() < MAX_PARSED_ITEMS) {
                            String dk = driveKeys.next();
                            JSONArray bucket = merged.optJSONArray(dk);
                            if (bucket == null) continue;
                            for (int i = 0;
                                    i < bucket.length() && out.size() < MAX_PARSED_ITEMS;
                                    i++) {
                                JSONObject row = bucket.optJSONObject(i);
                                if (row == null) continue;
                                String url = safeOptString(row, "url");
                                String pwd =
                                        firstNonEmpty(
                                                safeOptString(row, "password"),
                                                safeOptString(row, "pwd"));
                                String fullUrl = attachSharePassword(url, pwd);
                                if (!isShareLink(fullUrl) || !seenShareUrls.add(fullUrl)) continue;
                                String title =
                                        firstNonEmpty(
                                                safeOptString(row, "note"),
                                                safeOptString(row, "title"),
                                                safeOptString(row, "name"),
                                                fallbackTitle);
                                String drive = detectDriveType(fullUrl, dk);
                                String dLabel = driveDisplayName(drive);
                                String dt = safeOptString(row, "datetime");
                                if (dt.length() >= 10) dt = dt.substring(0, 10);
                                String src = safeOptString(row, "source");
                                String remarks =
                                        dLabel
                                                + (dt.isEmpty() ? "" : (" · " + dt))
                                                + (src.isEmpty() ? "" : (" · " + src));
                                String poster = "";
                                JSONArray imgs = row.optJSONArray("images");
                                if (imgs != null && imgs.length() > 0) {
                                    poster = safeOptArrayString(imgs, 0);
                                }
                                String cleanTitle = cleanVideoTitle(title, fallbackTitle);
                                List<ShareLinkEntry> links =
                                        Collections.singletonList(
                                                new ShareLinkEntry(
                                                        drive,
                                                        dLabel,
                                                        fullUrl,
                                                        cleanEpisodeTitle(title)));
                                String fallbackId =
                                        idPrefix
                                                + ":"
                                                + (++index)
                                                + ":"
                                                + Integer.toHexString(fullUrl.hashCode());
                                String recId =
                                        buildStatelessRecordId(
                                                cleanTitle, fallbackTitle, links, fallbackId);
                                out.add(
                                        new ShareItemRecord(
                                                recId,
                                                cleanTitle,
                                                poster,
                                                remarks,
                                                title,
                                                fallbackTitle,
                                                links));
                            }
                        }
                    }

                    // 2. PanSou data.results[] (with nested links[]) or generic arrays
                    String[] arrayKeys = {
                        "results", "list", "items", "rows", "records", "resources", "disks"
                    };
                    for (String ak : arrayKeys) {
                        JSONArray arr = dataObj != null ? dataObj.optJSONArray(ak) : null;
                        if (arr == null) arr = root.optJSONArray(ak);
                        if (arr != null && arr.length() > 0) {
                            index =
                                    parseJsonItemArray(
                                            arr,
                                            fallbackTitle,
                                            idPrefix,
                                            seenShareUrls,
                                            out,
                                            index);
                        }
                    }
                    if (dataObj == null && root.optJSONArray("data") != null) {
                        parseJsonItemArray(
                                root.optJSONArray("data"),
                                fallbackTitle,
                                idPrefix,
                                seenShareUrls,
                                out,
                                index);
                    }
                    if (!out.isEmpty()) return out;
                }
            } catch (Throwable ignored) {
            }
        }

        // 3. Universal HTML / plain-text cloud-share link extraction fallback
        List<ShareLinkEntry> textLinks = extractCloudShareLinksFromText(trimmed, fallbackTitle);
        for (ShareLinkEntry entry : textLinks) {
            if (out.size() >= MAX_PARSED_ITEMS) break;
            if (!seenShareUrls.add(entry.shareUrl)) continue;
            String cleanTitle = cleanVideoTitle(entry.episodeLabel, fallbackTitle);
            List<ShareLinkEntry> single = Collections.singletonList(entry);
            String fallbackId =
                    idPrefix
                            + ":"
                            + (++index)
                            + ":"
                            + Integer.toHexString(entry.shareUrl.hashCode());
            String recId = buildStatelessRecordId(cleanTitle, fallbackTitle, single, fallbackId);
            out.add(
                    new ShareItemRecord(
                            recId,
                            cleanTitle,
                            "",
                            entry.driveLabel,
                            entry.episodeLabel,
                            fallbackTitle,
                            single));
        }
        return out;
    }

    private static int parseJsonItemArray(
            JSONArray arr,
            String fallbackTitle,
            String idPrefix,
            Set<String> seenShareUrls,
            List<ShareItemRecord> out,
            int index) {
        for (int i = 0; i < arr.length() && out.size() < MAX_PARSED_ITEMS; i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String rawTitle =
                    firstNonEmpty(
                            safeOptString(item, "vod_name"),
                            safeOptString(item, "title"),
                            safeOptString(item, "disk_name"),
                            safeOptString(item, "note"),
                            safeOptString(item, "name"),
                            fallbackTitle);
            String poster =
                    firstNonEmpty(
                            safeOptString(item, "vod_pic"),
                            safeOptString(item, "pic"),
                            safeOptString(item, "cover"));
            String remarks =
                    firstNonEmpty(
                            safeOptString(item, "vod_remarks"),
                            safeOptString(item, "remarks"),
                            safeOptString(item, "datetime"));
            if (remarks.length() >= 19 && remarks.contains("T")) {
                remarks = remarks.substring(0, 10);
            }

            List<ShareLinkEntry> itemLinks = new ArrayList<>();

            // Case A: Nested links[] array (PanSou results[])
            JSONArray nestedLinks = item.optJSONArray("links");
            if (nestedLinks != null) {
                for (int j = 0; j < nestedLinks.length(); j++) {
                    JSONObject lk = nestedLinks.optJSONObject(j);
                    if (lk == null) continue;
                    String u = safeOptString(lk, "url");
                    String pwd =
                            firstNonEmpty(safeOptString(lk, "password"), safeOptString(lk, "pwd"));
                    String full = attachSharePassword(u, pwd);
                    if (!isShareLink(full)) continue;
                    String drive = detectDriveType(full, safeOptString(lk, "type"));
                    itemLinks.add(
                            new ShareLinkEntry(
                                    drive,
                                    driveDisplayName(drive),
                                    full,
                                    cleanEpisodeTitle(rawTitle)));
                }
            }

            // Case B: MacCMS vod_play_from / vod_play_url
            String playUrl = safeOptString(item, "vod_play_url");
            if (!playUrl.isEmpty()) {
                for (ShareLinkEntry lk : extractCloudShareLinksFromText(playUrl, rawTitle)) {
                    itemLinks.add(lk);
                }
            }

            // Case C: Direct url / link / disk_id + password / disk_pass
            String directUrl =
                    firstNonEmpty(
                            safeOptString(item, "url"),
                            safeOptString(item, "link"),
                            safeOptString(item, "share_url"));
            String directPwd =
                    firstNonEmpty(
                            safeOptString(item, "password"),
                            safeOptString(item, "pwd"),
                            safeOptString(item, "disk_pass"),
                            safeOptString(item, "passcode"));
            if (!directUrl.isEmpty()) {
                String full = attachSharePassword(directUrl, directPwd);
                if (isShareLink(full)) {
                    String drive =
                            detectDriveType(
                                    full,
                                    firstNonEmpty(
                                            safeOptString(item, "type"),
                                            safeOptString(item, "disk_type")));
                    itemLinks.add(
                            new ShareLinkEntry(
                                    drive,
                                    driveDisplayName(drive),
                                    full,
                                    cleanEpisodeTitle(rawTitle)));
                }
            }

            // Case D: Embedded share links inside content / vod_content / description
            if (itemLinks.isEmpty()) {
                String blob =
                        safeOptString(item, "content")
                                + "\n"
                                + safeOptString(item, "vod_content")
                                + "\n"
                                + safeOptString(item, "description")
                                + "\n"
                                + safeOptString(item, "vod_id");
                itemLinks.addAll(extractCloudShareLinksFromText(blob, rawTitle));
            }

            List<ShareLinkEntry> uniqueLinks = new ArrayList<>();
            Set<String> driveBadges = new LinkedHashSet<>();
            for (ShareLinkEntry entry : itemLinks) {
                if (seenShareUrls.add(entry.shareUrl)) {
                    uniqueLinks.add(entry);
                    driveBadges.add(entry.driveLabel);
                }
            }
            if (uniqueLinks.isEmpty()) continue;
            String badgeSummary = TextUtils.join("/", driveBadges);
            String finalRemarks =
                    remarks.isEmpty()
                            ? badgeSummary
                            : (remarks.contains("盘")
                                            || remarks.contains("夸克")
                                            || remarks.contains("UC")
                                    ? remarks
                                    : (badgeSummary + " · " + remarks));
            String cleanTitle = cleanVideoTitle(rawTitle, fallbackTitle);
            String fallbackId =
                    idPrefix
                            + ":"
                            + (++index)
                            + ":"
                            + Integer.toHexString(uniqueLinks.get(0).shareUrl.hashCode());
            String recId =
                    buildStatelessRecordId(cleanTitle, fallbackTitle, uniqueLinks, fallbackId);
            String desc = firstNonEmpty(safeOptString(item, "content"), rawTitle);
            out.add(
                    new ShareItemRecord(
                            recId,
                            cleanTitle,
                            poster,
                            finalRemarks,
                            desc,
                            fallbackTitle,
                            uniqueLinks));
        }
        return index;
    }

    static List<ShareLinkEntry> extractCloudShareLinksFromText(String text, String fallbackLabel) {
        List<ShareLinkEntry> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        Matcher m = CLOUD_SHARE_URL_PATTERN.matcher(text);
        List<int[]> spans = new ArrayList<>();
        List<String> urls = new ArrayList<>();
        while (m.find() && spans.size() < MAX_PARSED_ITEMS * 2) {
            String rawUrl = m.group(1);
            if (rawUrl == null) continue;
            spans.add(new int[] {m.start(), m.end()});
            urls.add(rawUrl);
        }
        Set<String> localSeen = new HashSet<>();
        for (int i = 0; i < urls.size() && out.size() < MAX_PARSED_ITEMS; i++) {
            String rawUrl = urls.get(i);
            int matchEnd = spans.get(i)[1];
            String pwd = "";
            if (!rawUrl.toLowerCase(Locale.ROOT).contains("pwd=")) {
                int tailEnd = Math.min(text.length(), matchEnd + 48);
                if (i + 1 < spans.size() && spans.get(i + 1)[0] < tailEnd) {
                    tailEnd = spans.get(i + 1)[0];
                }
                String tail = text.substring(matchEnd, tailEnd);
                Matcher bm = PWD_BOUNDARY_PATTERN.matcher(tail);
                if (bm.find()) {
                    tail = tail.substring(0, bm.start());
                }
                Matcher pm = NEARBY_PWD_PATTERN.matcher(tail);
                if (pm.find()) {
                    pwd = pm.group(1);
                }
            }
            String full = attachSharePassword(rawUrl, pwd);
            if (!localSeen.add(full)) continue;
            String drive = detectDriveType(full, "");
            out.add(
                    new ShareLinkEntry(
                            drive,
                            driveDisplayName(drive),
                            full,
                            cleanEpisodeTitle(fallbackLabel)));
        }
        return out;
    }

    static String attachSharePassword(String url, String pwd) {
        if (url == null) return "";
        String clean = url.trim();
        if (clean.isEmpty()) return "";
        if (pwd == null) return clean;
        String cleanPwd = pwd.trim();
        if (cleanPwd.isEmpty() || "null".equalsIgnoreCase(cleanPwd)) return clean;
        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.contains("pwd=") || lower.contains("password=") || lower.contains("passcode=")) {
            return clean;
        }
        return clean + (clean.contains("?") ? "&" : "?") + "pwd=" + cleanPwd;
    }

    static boolean isShareLink(String url) {
        if (url == null || url.isEmpty()) return false;
        return CLOUD_SHARE_URL_PATTERN.matcher(url.trim()).find();
    }

    static String detectDriveType(String url, String hint) {
        String u = (url == null ? "" : url.toLowerCase(Locale.ROOT));
        String h = (hint == null ? "" : hint.toLowerCase(Locale.ROOT));
        if (u.contains("pan.quark.cn") || h.contains("quark") || h.contains("夸克")) return "quark";
        if (u.contains(".uc.cn") || "uc".equals(h) || h.contains("优汐")) return "uc";
        if (u.contains("pan.baidu.com")
                || u.contains("yun.baidu.com")
                || h.contains("baidu")
                || h.contains("bdy")
                || h.contains("百度")) return "baidu";
        if (u.contains("aliyundrive.com")
                || u.contains("alipan.com")
                || h.contains("ali")
                || h.contains("阿里")) return "aliyun";
        if (u.contains("115.com")
                || u.contains("115cdn.com")
                || u.contains("anxia.com")
                || h.contains("115")) return "115";
        if (u.contains("cloud.189.cn")
                || h.contains("tianyi")
                || h.contains("189")
                || h.contains("天翼")) return "tianyi";
        if (u.contains("139.com")
                || h.contains("139")
                || h.contains("yidong")
                || h.contains("mobile")
                || h.contains("移动")) return "139";
        if (u.contains("pan.xunlei.com") || h.contains("xunlei") || h.contains("迅雷"))
            return "xunlei";
        if (u.contains("123pan.com")
                || u.contains("123pan.cn")
                || u.contains("123684.com")
                || u.contains("123865.com")
                || u.contains("123912.com")
                || u.contains("123592.com")
                || h.contains("123")) return "123";
        if (u.contains("guangyapan.com") || h.contains("guangya") || h.contains("光鸭"))
            return "guangya";
        if (u.contains("mypikpak.com") || h.contains("pikpak")) return "pikpak";
        return "netdisk";
    }

    static String canonicalVaultDriveKey(String panDriveType) {
        if (panDriveType == null) return "";
        String t = panDriveType.trim().toLowerCase(Locale.ROOT);
        if ("aliyun".equals(t) || "alipan".equals(t)) return "ali";
        if ("tianyi".equals(t)) return "189";
        if ("xunlei".equals(t)) return "thunder";
        if ("yidong".equals(t) || "mobile".equals(t)) return "139";
        return t;
    }

    static String driveDisplayName(String driveType) {
        if ("quark".equals(driveType)) return "夸克网盘";
        if ("uc".equals(driveType)) return "UC网盘";
        if ("baidu".equals(driveType)) return "百度网盘";
        if ("aliyun".equals(driveType)) return "阿里云盘";
        if ("115".equals(driveType)) return "115网盘";
        if ("tianyi".equals(driveType)) return "天翼云盘";
        if ("139".equals(driveType)) return "移动云盘";
        if ("xunlei".equals(driveType)) return "迅雷云盘";
        if ("123".equals(driveType)) return "123云盘";
        if ("guangya".equals(driveType)) return "光鸭盘";
        if ("pikpak".equals(driveType)) return "PikPak";
        return "网盘分享";
    }

    private static String cleanVideoTitle(String raw, String fallback) {
        String s = raw == null ? "" : raw.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) return fallback == null ? "网盘资源" : fallback;
        return s.length() > 96 ? s.substring(0, 96) : s;
    }

    private static String cleanEpisodeTitle(String raw) {
        String s =
                raw == null
                        ? "播放分享"
                        : raw.replaceAll("<[^>]+>", "")
                                .replace("$", " ")
                                .replace("#", " ")
                                .replaceAll("\\s+", " ")
                                .trim();
        if (s.isEmpty()) return "播放分享";
        return s.length() > 64 ? s.substring(0, 64) : s;
    }

    private static String firstNonEmpty(String... candidates) {
        if (candidates == null) return "";
        for (String c : candidates) {
            if (c != null && !c.trim().isEmpty() && !"null".equalsIgnoreCase(c.trim())) {
                return c.trim();
            }
        }
        return "";
    }

    private static JSONObject recordToVodJson(ShareItemRecord rec) throws JSONException {
        JSONObject vod = new JSONObject();
        vod.put("vod_id", rec.id);
        vod.put("vod_name", rec.title);
        vod.put("vod_pic", rec.poster);
        vod.put("vod_remarks", rec.remarks);
        if (rec.searchQuery != null && !rec.searchQuery.isEmpty()) {
            vod.put("_marco_search_query", rec.searchQuery);
        }
        return vod;
    }

    private static JSONObject recordToDetailVodJson(MainActivity a, ShareItemRecord rec)
            throws JSONException {
        JSONObject vod = recordToVodJson(rec);
        vod.put("vod_content", rec.content);

        boolean hasPushAgent = a != null && PanSearchSupport.findPushSite(a) != null;
        Map<String, String> vault =
                a != null ? NetdiskCookieSync.readVaultMap(a) : Collections.emptyMap();

        List<ShareLinkEntry> orderedLinks = new ArrayList<>(rec.links);
        if (a != null && orderedLinks.size() > 1) {
            final List<String> driveOrder = TvNetdiskOrderStore.loadDriveOrder(a);
            final Map<ShareLinkEntry, Integer> origPos = new HashMap<>(orderedLinks.size() * 2);
            for (int i = 0; i < orderedLinks.size(); i++) origPos.put(orderedLinks.get(i), i);
            Collections.sort(
                    orderedLinks,
                    (l1, l2) -> {
                        int r1 =
                                TvNetdiskOrderStore.priorityRank(
                                        driveOrder, l1.driveType + " " + l1.driveLabel);
                        int r2 =
                                TvNetdiskOrderStore.priorityRank(
                                        driveOrder, l2.driveType + " " + l2.driveLabel);
                        if (r1 != r2) return Integer.compare(r1, r2);
                        return Integer.compare(origPos.get(l1), origPos.get(l2));
                    });
        }
        Map<String, List<String>> groupedEpisodes = new LinkedHashMap<>();
        for (ShareLinkEntry entry : orderedLinks) {
            List<String> expanded = null;
            // Always prefer native direct Quark/UC expansion when the user ALREADY logged into
            // that drive in our vault (even when push_agent exists), avoiding spurious third-party
            // plugin QR prompts and un-synced cookies; fall back to push_agent if empty or for
            // drives resolved through push_agent (which now also receives auto-mirrored vault
            // cookies).
            String vaultKey = canonicalVaultDriveKey(entry.driveType);
            if ("quark".equals(vaultKey) && vault.containsKey("quark")) {
                expanded = tryExpandQuarkShareEpisodes(entry.shareUrl, vault.get("quark"));
            } else if ("uc".equals(vaultKey) && vault.containsKey("uc")) {
                expanded = tryExpandUcShareEpisodes(entry.shareUrl, vault.get("uc"));
            }
            List<String> bucket = groupedEpisodes.get(entry.driveLabel);
            if (bucket == null) {
                bucket = new ArrayList<>();
                groupedEpisodes.put(entry.driveLabel, bucket);
            }
            if (expanded != null && !expanded.isEmpty()) {
                bucket.addAll(expanded);
            } else {
                bucket.add(entry.episodeLabel + "$push://" + entry.shareUrl);
            }
        }

        List<String> fromNames = new ArrayList<>();
        List<String> playUrls = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : groupedEpisodes.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            fromNames.add(e.getKey());
            playUrls.add(TextUtils.join("#", e.getValue()));
        }
        vod.put("vod_play_from", TextUtils.join("$$$", fromNames));
        vod.put("vod_play_url", TextUtils.join("$$$", playUrls));
        return vod;
    }

    // ==================== Direct Quark & UC Share Folder Listing ====================

    private static String[] parseShareIdAndPwd(String shareUrl) {
        if (shareUrl == null) return null;
        Matcher m = Pattern.compile("/s/([A-Za-z0-9_-]+)").matcher(shareUrl);
        if (!m.find()) return null;
        String pwdId = m.group(1);
        String passcode = "";
        Matcher pm =
                Pattern.compile("(?:[?&#]|^)(?:pwd|password|passcode)=([A-Za-z0-9]{4,8})")
                        .matcher(shareUrl);
        if (pm.find()) {
            String candidate = pm.group(1);
            if (candidate != null && !"null".equalsIgnoreCase(candidate)) {
                passcode = candidate;
            }
        }
        return new String[] {pwdId, passcode};
    }

    private static boolean isPlayableVideoFilename(String name) {
        if (name == null) return false;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp4")
                || lower.endsWith(".mkv")
                || lower.endsWith(".avi")
                || lower.endsWith(".mov")
                || lower.endsWith(".flv")
                || lower.endsWith(".ts")
                || lower.endsWith(".m2ts")
                || lower.endsWith(".webm")
                || lower.endsWith(".wmv")
                || lower.endsWith(".m4v")
                || lower.endsWith(".rmvb")
                || lower.endsWith(".iso");
    }

    private static List<String> tryExpandQuarkShareEpisodes(String shareUrl, String cookie) {
        try {
            String[] sp = parseShareIdAndPwd(shareUrl);
            if (sp == null) return null;
            String pwdId = sp[0];
            String passcode = sp[1];
            Map<String, String> h = new LinkedHashMap<>();
            h.put(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) quark-cloud-drive/2.5.20");
            h.put("Referer", "https://pan.quark.cn/");
            h.put("Accept", "application/json");
            h.put("Content-Type", "application/json; charset=utf-8");
            if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);

            JSONObject tokenReq = new JSONObject();
            tokenReq.put("pwd_id", pwdId);
            tokenReq.put("passcode", passcode);
            String tokenRaw =
                    httpRequest(
                            "POST",
                            "https://drive-pc.quark.cn/1/clouddrive/share/sharepage/token?pr=ucpro&fr=pc",
                            h,
                            tokenReq.toString());
            JSONObject tokenData = new JSONObject(tokenRaw).optJSONObject("data");
            if (tokenData == null) return null;
            String stoken = tokenData.optString("stoken", "").trim();
            if (stoken.isEmpty()) return null;

            List<String> episodes = new ArrayList<>();
            collectQuarkShareVideosRecursive(pwdId, stoken, "0", h, episodes, 0);
            return episodes;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void collectQuarkShareVideosRecursive(
            String pwdId,
            String stoken,
            String pdirFid,
            Map<String, String> headers,
            List<String> out,
            int depth)
            throws Exception {
        if (depth > 3 || out.size() >= 120) return;
        String url =
                "https://drive-pc.quark.cn/1/clouddrive/share/sharepage/detail?pr=ucpro&fr=pc"
                        + "&pwd_id="
                        + URLEncoder.encode(pwdId, "UTF-8")
                        + "&stoken="
                        + URLEncoder.encode(stoken, "UTF-8")
                        + "&pdir_fid="
                        + URLEncoder.encode(pdirFid, "UTF-8")
                        + "&force=0&_page=1&_size=100&_sort=file_type:asc,file_name:asc";
        String raw = httpRequest("GET", url, headers, null);
        JSONObject data = new JSONObject(raw).optJSONObject("data");
        JSONArray list = data != null ? data.optJSONArray("list") : null;
        if (list == null) return;
        List<String> subDirs = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject f = list.optJSONObject(i);
            if (f == null) continue;
            String fid = f.optString("fid", "").trim();
            String name = f.optString("file_name", "").trim();
            boolean isDir = f.optBoolean("dir", false) || f.optInt("file_type", 1) == 0;
            if (isDir && !fid.isEmpty()) {
                if (subDirs.size() < 6) subDirs.add(fid);
            } else if (!fid.isEmpty() && isPlayableVideoFilename(name)) {
                String fidToken = f.optString("share_fid_token", "").trim();
                String epSpec =
                        pwdId
                                + "++"
                                + fid
                                + "++"
                                + URLEncoder.encode(stoken, "UTF-8")
                                + "++"
                                + URLEncoder.encode(fidToken, "UTF-8");
                out.add(cleanEpisodeTitle(name) + "$" + epSpec);
            }
        }
        for (String dirFid : subDirs) {
            if (out.size() >= 120) break;
            collectQuarkShareVideosRecursive(pwdId, stoken, dirFid, headers, out, depth + 1);
        }
    }

    private static TvCloudShareResolver.QuarkShareSpec resolveFirstQuarkVideoSpecFromShareUrl(
            String shareUrl, String cookie) {
        List<String> eps = tryExpandQuarkShareEpisodes(shareUrl, cookie);
        if (eps == null || eps.isEmpty()) return null;
        String first = eps.get(0);
        int dollar = first.indexOf('$');
        String specStr = dollar >= 0 ? first.substring(dollar + 1) : first;
        return TvCloudShareResolver.parseQuarkShareSpec(specStr);
    }

    private static List<String> tryExpandUcShareEpisodes(String shareUrl, String cookie) {
        try {
            String[] sp = parseShareIdAndPwd(shareUrl);
            if (sp == null) return null;
            String pwdId = sp[0];
            String passcode = sp[1];
            String effectiveCookie = TvCloudShareResolver.refreshedUcCookie(cookie);
            if (effectiveCookie == null || effectiveCookie.isEmpty()) {
                effectiveCookie = cookie == null ? "" : cookie;
            }
            Map<String, String> h = new LinkedHashMap<>();
            h.put("User-Agent", TvCloudShareResolver.UC_UA);
            h.put("Referer", "https://drive.uc.cn/");
            h.put("Origin", "https://drive.uc.cn");
            h.put("Accept", "application/json");
            h.put("Content-Type", "application/json; charset=utf-8");
            if (!effectiveCookie.isEmpty()) h.put("Cookie", effectiveCookie);

            JSONObject tokenReq = new JSONObject();
            tokenReq.put("pwd_id", pwdId);
            tokenReq.put("passcode", passcode);
            String tokenRaw =
                    httpRequest(
                            "POST",
                            "https://pc-api.uc.cn/1/clouddrive/share/sharepage/token?pr=UCBrowser&fr=pc",
                            h,
                            tokenReq.toString());
            JSONObject tokenData = new JSONObject(tokenRaw).optJSONObject("data");
            if (tokenData == null) return null;
            String stoken = tokenData.optString("stoken", "").trim();
            if (stoken.isEmpty()) return null;

            List<String> episodes = new ArrayList<>();
            collectUcShareVideosRecursive(pwdId, stoken, "0", h, episodes, 0);
            return episodes;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void collectUcShareVideosRecursive(
            String pwdId,
            String stoken,
            String pdirFid,
            Map<String, String> headers,
            List<String> out,
            int depth)
            throws Exception {
        if (depth > 3 || out.size() >= 120) return;
        String detailUrl =
                "https://pc-api.uc.cn/1/clouddrive/share/sharepage/detail?pr=UCBrowser&fr=pc"
                        + "&pwd_id="
                        + URLEncoder.encode(pwdId, "UTF-8")
                        + "&stoken="
                        + URLEncoder.encode(stoken, "UTF-8")
                        + "&pdir_fid="
                        + URLEncoder.encode(pdirFid, "UTF-8")
                        + "&force=0&_page=1&_size=100&_sort=file_type:asc,file_name:asc";
        String raw = httpRequest("GET", detailUrl, headers, null);
        JSONObject data = new JSONObject(raw).optJSONObject("data");
        JSONArray list = data != null ? data.optJSONArray("list") : null;
        if (list == null) return;
        List<String> subDirs = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject f = list.optJSONObject(i);
            if (f == null) continue;
            String fid = f.optString("fid", "").trim();
            String name = f.optString("file_name", "").trim();
            boolean isDir = f.optBoolean("dir", false) || f.optInt("file_type", 1) == 0;
            if (isDir && !fid.isEmpty()) {
                if (subDirs.size() < 6) subDirs.add(fid);
            } else if (!fid.isEmpty() && isPlayableVideoFilename(name)) {
                JSONObject spec = new JSONObject();
                spec.put("fid", fid);
                spec.put("sId", pwdId);
                spec.put("sToken", stoken);
                spec.put("pdir_fid", pdirFid);
                spec.put("share_fid_token", f.optString("share_fid_token", ""));
                spec.put("fileName", name);
                out.add(cleanEpisodeTitle(name) + "$" + spec.toString());
            }
        }
        for (String dirFid : subDirs) {
            if (out.size() >= 120) break;
            collectUcShareVideosRecursive(pwdId, stoken, dirFid, headers, out, depth + 1);
        }
    }

    private static String resolveFirstUcVideoSpecJsonFromShareUrl(String shareUrl, String cookie) {
        List<String> eps = tryExpandUcShareEpisodes(shareUrl, cookie);
        if (eps == null || eps.isEmpty()) return null;
        String first = eps.get(0);
        int dollar = first.indexOf('$');
        return dollar >= 0 ? first.substring(dollar + 1) : first;
    }

    // ==================== TV Management UI (Frosted Glass Config Dialogs) ====================

    static void showConfigDialog(final MainActivity a, final Runnable onChanged) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("隐私空间已隔离公共盘搜配置");
            return;
        }
        List<PanSouInstance> pansous = listPanSouInstances(a);
        List<CustomPanApi> customApis = listCustomApis(a);
        boolean autoExtract = isAutoExtractEnabled(a);
        boolean includeVod = isIncludeNetdiskVodEnabled(a);

        List<Cms.Site> extracted =
                a.config != null
                        ? extractAutoPanSitesFromSubscription(a, a.config.sites, includeVod)
                        : Collections.emptyList();
        Set<String> disabled = getDisabledExtractedKeys(a);
        int activeExtracted = 0;
        for (Cms.Site s : extracted) {
            if (!disabled.contains(s.key)) activeExtracted++;
        }

        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (a.isTvDevice()) {
            items.add(
                    "📱 微信扫码配置盘搜与排序（推荐 · 关码不断联 · 自配 "
                            + (pansous.size() + customApis.size())
                            + " / 提取 "
                            + activeExtracted
                            + "）");
            actions.add(() -> TvRemoteConfigDialog.show(a, "netdisk", onChanged));
        }

        items.add("➕ 添加 PanSou 服务地址（支持自建 / 公开 PanSou）");
        actions.add(() -> showEditPanSouDialog(a, null, onChanged));

        items.add("➕ 添加自定义盘搜接口（支持 GET/POST 模板与 JSON 导入）");
        actions.add(() -> showEditCustomApiDialog(a, null, onChanged));

        items.add(
                (autoExtract ? "✓ " : "○ ")
                        + "自动从订阅源提取盘搜站点（已提取 "
                        + activeExtracted
                        + "/"
                        + extracted.size()
                        + " 个）");
        actions.add(
                () -> {
                    setAutoExtractEnabled(a, !autoExtract);
                    notifyConfigUpdated(a, onChanged);
                    showConfigDialog(a, onChanged);
                });

        if (autoExtract && !extracted.isEmpty()) {
            items.add("⚙ 管理订阅源自动提取的盘搜站点 (" + extracted.size() + ")");
            actions.add(() -> showExtractedSitesDialog(a, extracted, onChanged));
        }

        items.add((includeVod ? "✓ " : "○ ") + "同时将订阅源中的 4K 网盘影视站归入盘搜（如玩偶/木偶）");
        actions.add(
                () -> {
                    setIncludeNetdiskVodEnabled(a, !includeVod);
                    notifyConfigUpdated(a, onChanged);
                    showConfigDialog(a, onChanged);
                });

        for (final PanSouInstance inst : pansous) {
            items.add(
                    (inst.enabled ? "🟢 " : "⚪ ") + "[PanSou] " + inst.name + " · " + inst.baseUrl);
            actions.add(() -> showEditPanSouDialog(a, inst, onChanged));
        }

        for (final CustomPanApi api : customApis) {
            items.add(
                    (api.enabled ? "🟢 " : "⚪ ")
                            + "[自定义 "
                            + api.method
                            + "] "
                            + api.name
                            + " · "
                            + api.url);
            actions.add(() -> showEditCustomApiDialog(a, api, onChanged));
        }

        new AppDialog.Builder(a)
                .setTitle("盘搜与 PanSou 接口配置")
                .setItems(
                        items.toArray(new String[0]),
                        (d, which) -> {
                            if (which >= 0 && which < actions.size()) {
                                actions.get(which).run();
                            }
                        })
                .setNegativeButton("完成", null)
                .show();
    }

    private static void showExtractedSitesDialog(
            final MainActivity a, final List<Cms.Site> extracted, final Runnable onChanged) {
        Set<String> disabled = getDisabledExtractedKeys(a);
        String[] labels = new String[extracted.size()];
        for (int i = 0; i < extracted.size(); i++) {
            Cms.Site s = extracted.get(i);
            boolean on = !disabled.contains(s.key);
            String grp = SourcePicker.siteGroup(s);
            labels[i] =
                    (on ? "✓ 已归入盘搜 · " : "○ 已停用 · ")
                            + s.name
                            + (grp.isEmpty() ? "" : (" [" + grp + "]"));
        }
        new AppDialog.Builder(a)
                .setTitle("订阅源已提取盘搜站点 (" + extracted.size() + ")")
                .setItems(
                        labels,
                        (d, which) -> {
                            if (which < 0 || which >= extracted.size()) return;
                            Cms.Site s = extracted.get(which);
                            boolean currentlyOn = !getDisabledExtractedKeys(a).contains(s.key);
                            setExtractedSiteEnabled(a, s.key, !currentlyOn);
                            notifyConfigUpdated(a, onChanged);
                            showExtractedSitesDialog(a, extracted, onChanged);
                        })
                .setNeutralButton(
                        "全部启用",
                        (d, w) -> {
                            prefs(a).edit()
                                    .putStringSet(KEY_DISABLED_EXTRACTED, Collections.emptySet())
                                    .apply();
                            notifyConfigUpdated(a, onChanged);
                            showConfigDialog(a, onChanged);
                        })
                .setNegativeButton("返回", (d, w) -> showConfigDialog(a, onChanged))
                .show();
    }

    private static void showEditPanSouDialog(
            final MainActivity a, final PanSouInstance existing, final Runnable onChanged) {
        LinearLayout form = a.vertical();
        form.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        final EditText nameInput =
                buildFormField(
                        a,
                        form,
                        "显示名称（可选）",
                        "例如：家里 NAS PanSou",
                        existing != null ? existing.name : "");
        final EditText urlInput =
                buildFormField(
                        a,
                        form,
                        "PanSou 服务地址",
                        "例如：http://127.0.0.1:8888 或 https://pansou.example",
                        existing != null ? existing.baseUrl : "");
        final EditText authInput =
                buildFormField(
                        a,
                        form,
                        "认证信息（可选：Token 或 用户名:密码）",
                        "无密码留空",
                        existing != null ? existing.auth : "");
        final EditText typesInput =
                buildFormField(
                        a,
                        form,
                        "限定网盘类型（可选，逗号分隔）",
                        "留空搜全盘，如 quark,uc,baidu,aliyun",
                        existing != null ? existing.cloudTypes : "");

        Button testBtn =
                a.button(
                        "测试 PanSou 搜索连接",
                        "pansou-test-btn",
                        () -> {
                            String norm = normalizePanSouBaseUrl(textOf(urlInput));
                            if (norm.isEmpty()) {
                                a.toast("请先填写有效的 HTTP/HTTPS PanSou 地址");
                                return;
                            }
                            PanSouInstance probe = new PanSouInstance();
                            probe.id = "probe";
                            probe.baseUrl = norm;
                            probe.name = textOf(nameInput);
                            probe.auth = textOf(authInput);
                            probe.cloudTypes = textOf(typesInput);
                            a.toast("正在测试连接…");
                            a.worker.execute(
                                    () -> {
                                        try {
                                            List<ShareItemRecord> hits =
                                                    executePanSouSearch(probe, "流浪地球", 1);
                                            a.ui.post(
                                                    () ->
                                                            a.toast(
                                                                    "连接成功，返回 "
                                                                            + hits.size()
                                                                            + " 条网盘分享结果"));
                                        } catch (Exception err) {
                                            a.ui.post(() -> a.notice("测试失败：" + a.message(err)));
                                        }
                                    });
                        });
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-1, a.dp(42));
        tLp.topMargin = a.dp(8);
        form.addView(testBtn, tLp);

        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .setTitle(existing == null ? "添加 PanSou 地址" : "编辑 PanSou 地址")
                        .setView(form)
                        .setPositiveButton(
                                "保存",
                                (d, w) -> {
                                    String norm = normalizePanSouBaseUrl(textOf(urlInput));
                                    if (norm.isEmpty()) {
                                        a.notice("请输入有效的 PanSou 服务地址（http:// 或 https://）");
                                        return;
                                    }
                                    List<PanSouInstance> all = listPanSouInstances(a);
                                    PanSouInstance target = null;
                                    if (existing != null) {
                                        for (PanSouInstance it : all) {
                                            if (existing.id.equals(it.id)) {
                                                target = it;
                                                break;
                                            }
                                        }
                                    }
                                    if (target == null) {
                                        target = new PanSouInstance();
                                        target.id = UUID.randomUUID().toString().substring(0, 8);
                                        target.enabled = true;
                                        all.add(target);
                                    }
                                    target.baseUrl = norm;
                                    String nm = textOf(nameInput);
                                    target.name =
                                            nm.isEmpty() ? deriveDisplayName("PanSou", norm) : nm;
                                    target.auth = textOf(authInput);
                                    target.cloudTypes = textOf(typesInput);
                                    savePanSouInstances(a, all);
                                    notifyConfigUpdated(a, onChanged);
                                    a.toast("已保存 PanSou 配置");
                                    showConfigDialog(a, onChanged);
                                })
                        .setNegativeButton("取消", (d, w) -> showConfigDialog(a, onChanged));
        if (existing != null) {
            builder.setNeutralButton(
                    existing.enabled ? "停用 / 删除" : "启用 / 删除",
                    (d, w) -> showPanSouItemActionMenu(a, existing, onChanged));
        }
        builder.show();
    }

    private static void showPanSouItemActionMenu(
            final MainActivity a, final PanSouInstance inst, final Runnable onChanged) {
        String toggleLabel = inst.enabled ? "暂停使用此 PanSou" : "重新启用此 PanSou";
        new AppDialog.Builder(a)
                .setTitle(inst.name)
                .setItems(
                        new String[] {toggleLabel, "删除此 PanSou 配置"},
                        (d, which) -> {
                            List<PanSouInstance> all = listPanSouInstances(a);
                            if (which == 0) {
                                for (PanSouInstance it : all) {
                                    if (inst.id.equals(it.id)) it.enabled = !inst.enabled;
                                }
                            } else {
                                Iterator<PanSouInstance> it = all.iterator();
                                while (it.hasNext()) {
                                    if (inst.id.equals(it.next().id)) it.remove();
                                }
                            }
                            savePanSouInstances(a, all);
                            notifyConfigUpdated(a, onChanged);
                            showConfigDialog(a, onChanged);
                        })
                .setNegativeButton("返回", (d, w) -> showConfigDialog(a, onChanged))
                .show();
    }

    private static void showEditCustomApiDialog(
            final MainActivity a, final CustomPanApi existing, final Runnable onChanged) {
        LinearLayout form = a.vertical();
        form.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        final EditText nameInput =
                buildFormField(a, form, "接口名称", "例如：自建聚合盘搜", existing != null ? existing.name : "");
        final EditText urlInput =
                buildFormField(
                        a,
                        form,
                        "接口地址 / URL 模板（支持 {wd} {page} 或直接粘贴 JSON 配置）",
                        "https://pansou.example/api/search?kw={wd}&page={page}",
                        existing != null ? existing.url : "");
        final EditText methodInput =
                buildFormField(
                        a,
                        form,
                        "请求方式（GET 或 POST）",
                        "GET",
                        existing != null ? existing.method : "GET");
        final EditText headersInput =
                buildFormField(
                        a,
                        form,
                        "自定义请求头（可选 JSON 或 Key: Value）",
                        "例如：Authorization: Bearer xxx",
                        existing != null ? existing.headers : "");
        final EditText bodyInput =
                buildFormField(
                        a,
                        form,
                        "POST 请求体模板（可选，支持 {wd} {page}）",
                        "例如：{\"kw\":\"{wd}\",\"page\":{page}}",
                        existing != null ? existing.bodyTemplate : "");

        Button testBtn =
                a.button(
                        "测试自定义接口",
                        "panapi-test-btn",
                        () -> {
                            String rawUrl = textOf(urlInput);
                            if (!isHttpUrlOrTemplate(rawUrl)) {
                                a.toast("请先填写有效的 HTTP/HTTPS 接口地址");
                                return;
                            }
                            CustomPanApi probe = new CustomPanApi();
                            probe.id = "probe";
                            probe.name = textOf(nameInput);
                            probe.url = rawUrl;
                            probe.method =
                                    "POST".equalsIgnoreCase(textOf(methodInput)) ? "POST" : "GET";
                            probe.headers = textOf(headersInput);
                            probe.bodyTemplate = textOf(bodyInput);
                            a.toast("正在测试接口…");
                            a.worker.execute(
                                    () -> {
                                        try {
                                            List<ShareItemRecord> hits =
                                                    executeCustomApiSearch(probe, "流浪地球", 1);
                                            a.ui.post(
                                                    () ->
                                                            a.toast(
                                                                    "接口正常，解析出 "
                                                                            + hits.size()
                                                                            + " 条资源"));
                                        } catch (Exception err) {
                                            a.ui.post(() -> a.notice("接口测试失败：" + a.message(err)));
                                        }
                                    });
                        });
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-1, a.dp(42));
        tLp.topMargin = a.dp(8);
        form.addView(testBtn, tLp);

        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .setTitle(existing == null ? "添加自定义盘搜接口" : "编辑自定义盘搜接口")
                        .setView(form)
                        .setPositiveButton(
                                "保存",
                                (d, w) -> {
                                    String rawUrlOrJson = textOf(urlInput);
                                    if (rawUrlOrJson.startsWith("{")
                                            || rawUrlOrJson.startsWith("[")) {
                                        int imported = importJsonConfig(a, rawUrlOrJson);
                                        if (imported > 0) {
                                            notifyConfigUpdated(a, onChanged);
                                            a.toast("已从 JSON 导入 " + imported + " 个盘搜接口");
                                            showConfigDialog(a, onChanged);
                                            return;
                                        }
                                    }
                                    if (!isHttpUrlOrTemplate(rawUrlOrJson)) {
                                        a.notice("请输入有效的 HTTP/HTTPS 接口地址，或粘贴合法的接口 JSON 配置");
                                        return;
                                    }
                                    List<CustomPanApi> all = listCustomApis(a);
                                    CustomPanApi target = null;
                                    if (existing != null) {
                                        for (CustomPanApi it : all) {
                                            if (existing.id.equals(it.id)) {
                                                target = it;
                                                break;
                                            }
                                        }
                                    }
                                    if (target == null) {
                                        target = new CustomPanApi();
                                        target.id = UUID.randomUUID().toString().substring(0, 8);
                                        target.enabled = true;
                                        all.add(target);
                                    }
                                    target.url = rawUrlOrJson;
                                    String nm = textOf(nameInput);
                                    target.name =
                                            nm.isEmpty()
                                                    ? deriveDisplayName("自定义盘搜", rawUrlOrJson)
                                                    : nm;
                                    target.method =
                                            "POST".equalsIgnoreCase(textOf(methodInput))
                                                    ? "POST"
                                                    : "GET";
                                    target.headers = textOf(headersInput);
                                    target.bodyTemplate = textOf(bodyInput);
                                    saveCustomApis(a, all);
                                    notifyConfigUpdated(a, onChanged);
                                    a.toast("已保存自定义盘搜接口");
                                    showConfigDialog(a, onChanged);
                                })
                        .setNegativeButton("取消", (d, w) -> showConfigDialog(a, onChanged));
        if (existing != null) {
            builder.setNeutralButton(
                    existing.enabled ? "停用 / 删除" : "启用 / 删除",
                    (d, w) -> showCustomApiItemActionMenu(a, existing, onChanged));
        }
        builder.show();
    }

    private static void showCustomApiItemActionMenu(
            final MainActivity a, final CustomPanApi api, final Runnable onChanged) {
        String toggleLabel = api.enabled ? "暂停使用此接口" : "重新启用此接口";
        new AppDialog.Builder(a)
                .setTitle(api.name)
                .setItems(
                        new String[] {toggleLabel, "删除此自定义接口"},
                        (d, which) -> {
                            List<CustomPanApi> all = listCustomApis(a);
                            if (which == 0) {
                                for (CustomPanApi it : all) {
                                    if (api.id.equals(it.id)) it.enabled = !it.enabled;
                                }
                            } else {
                                Iterator<CustomPanApi> it = all.iterator();
                                while (it.hasNext()) {
                                    if (api.id.equals(it.next().id)) it.remove();
                                }
                            }
                            saveCustomApis(a, all);
                            notifyConfigUpdated(a, onChanged);
                            showConfigDialog(a, onChanged);
                        })
                .setNegativeButton("返回", (d, w) -> showConfigDialog(a, onChanged))
                .show();
    }

    static int importJsonConfig(Context ctx, String rawJson) {
        if (ctx == null || rawJson == null) return 0;
        String trimmed = rawJson.trim();
        List<PanSouInstance> pansous = listPanSouInstances(ctx);
        List<CustomPanApi> apis = listCustomApis(ctx);
        int added = 0;
        try {
            JSONArray arr =
                    trimmed.startsWith("[")
                            ? new JSONArray(trimmed)
                            : new JSONArray().put(new JSONObject(trimmed));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String type = obj.optString("type", "").trim().toLowerCase(Locale.ROOT);
                if ("pansou".equals(type) || (obj.has("baseUrl") && !obj.has("method"))) {
                    PanSouInstance inst = PanSouInstance.fromJson(obj);
                    if (inst != null) {
                        inst.id = UUID.randomUUID().toString().substring(0, 8);
                        pansous.add(inst);
                        added++;
                    }
                } else {
                    CustomPanApi api = CustomPanApi.fromJson(obj);
                    if (api != null) {
                        api.id = UUID.randomUUID().toString().substring(0, 8);
                        apis.add(api);
                        added++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (added > 0) {
            savePanSouInstances(ctx, pansous);
            saveCustomApis(ctx, apis);
        }
        return added;
    }

    private static void notifyConfigUpdated(MainActivity a, Runnable onChanged) {
        if (a != null) {
            synchronized (a) {
                a.engineEpoch++;
            }
            if (a.searchScreen != null) {
                a.searchScreen.refreshSearchContextForConfigChange();
            }
        }
        if (onChanged != null) onChanged.run();
    }

    private static EditText buildFormField(
            MainActivity a, LinearLayout parent, String label, String hint, String initial) {
        TextView lbl = a.text(label, 12.5f, 0xffc7d0df);
        lbl.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-1, -2);
        lLp.topMargin = a.dp(6);
        parent.addView(lbl, lLp);

        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setTextSize(14f);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0x78ffffff);
        input.setHint(hint);
        if (initial != null && !initial.isEmpty()) {
            input.setText(initial);
            input.setSelection(initial.length());
        }
        input.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        input.setBackground(a.bg(0xff191d26, 10));
        TvQrInputHelper.adaptEditTextForTv(a, input);

        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(0, -2, 1f);
        row.addView(input, iLp);

        if (a.isTvDevice()) {
            android.view.View qrBtn =
                    TvQrInputHelper.buildQrIconButton(a, "pan-qr:" + label, "扫码输入 " + label);
            qrBtn.setOnClickListener(
                    v ->
                            TvQrInputHelper.showFieldBubble(
                                    a, qrBtn, input, label, false, false, false, null));
            LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(a.dp(38), a.dp(38));
            qLp.leftMargin = a.dp(8);
            row.addView(qrBtn, qLp);
        }

        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
        rLp.topMargin = a.dp(4);
        parent.addView(row, rLp);
        return input;
    }

    private static String textOf(EditText et) {
        return et == null || et.getText() == null ? "" : et.getText().toString().trim();
    }
}
