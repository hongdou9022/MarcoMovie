package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * In-place Ceramic cascading route switcher popover (子仓 → 片源 → 线路) and live multi-source
 * streaming session for {@link MobileDetailScreen}, modeled after iOS {@code
 * CinemaCascadingRouteSheetController} + {@code streamPlayableDetailAcrossSites}.
 *
 * <p>Key guarantees:
 * <ul>
 *   <li>Opening any work (including curated home posters) streams searches concurrently across ALL
 *       searchable subscription sources (including non-{@code changeable} sites and &gt;16 sources),
 *       immediately displaying the first fetched playable source while continuing to discover
 *       alternative sources in the background.
 *   <li>Tapping route/source switch on the detail page opens a Ceramic floating popover bubble
 *       instead of jumping away to the Search page.
 *   <li>Selecting a sub-depot (子仓) or a source (片源) without choosing a specific route (线路)
 *       defaults to pulling matching resources across ALL routes within that sub-depot or source.
 * </ul>
 */
final class MobileDetailRoutePicker {
    static final int MODE_DEPOT_ALL_ROUTES = 1;
    static final int MODE_SOURCE_ALL_ROUTES = 2;
    static final int MODE_SPECIFIC_LINE = 3;

    static final int SITE_IDLE = 0;
    static final int SITE_LOADING = 1;
    static final int SITE_MATCHED = 2;
    static final int SITE_EMPTY = 3;

    private static final String CURRENT_DEPOT_ID = "__current__";
    private static final long PER_PROBE_TIMEOUT_MS = 6000L;
    private static final long DEPOT_STREAM_TIMEOUT_MS = 28_000L;

    interface SourceApplier {
        void apply(Cms.Site site, Cms.Video video, int preferredLineIndex, boolean userInitiated);
    }

    interface StatusObserver {
        void onRouteSessionChanged(DetailRouteSession session);

        void onCuratedStreamExhausted(DetailRouteSession session);
    }

    interface LineManageHandler {
        void onManageLine(Cms.Site site, Cms.Video video, Cms.Line line);
    }

    static final class DepotOption {
        final String id;
        final String name;
        final String url;
        final boolean isCurrent;
        final ConfigLibrary.Entry libraryEntry;

        DepotOption(
                String id,
                String name,
                String url,
                boolean isCurrent,
                ConfigLibrary.Entry libraryEntry) {
            this.id = id == null ? "" : id;
            this.name = (name == null || name.trim().isEmpty()) ? "当前仓库" : name.trim();
            this.url = url == null ? "" : url.trim();
            this.isCurrent = isCurrent;
            this.libraryEntry = libraryEntry;
        }
    }

    static final class DepotState {
        final DepotOption option;
        final List<Cms.Site> searchableSites = new ArrayList<>();
        final List<CuratedSourceRace.Match> matchedSources = new ArrayList<>();
        final Map<String, Integer> siteStatus = new java.util.concurrent.ConcurrentHashMap<>();
        volatile boolean configLoaded;
        volatile boolean configLoading;
        volatile boolean searching;
        volatile boolean finished;
        volatile int completedCount;
        volatile int totalCount;
        volatile CuratedSourceRace.StreamHandle activeHandle;
        volatile Runnable activeRaceCleanup;

        DepotState(DepotOption option) {
            this.option = option;
        }

        synchronized CuratedSourceRace.Match findMatchBySiteKey(String siteKey) {
            if (siteKey == null || siteKey.isEmpty()) return null;
            for (CuratedSourceRace.Match m : matchedSources) {
                if (m != null && m.site != null && siteKey.equals(m.site.key)) return m;
            }
            return null;
        }

        synchronized int matchedSourceCount() {
            return matchedSources.size();
        }

        synchronized int searchableSiteCount() {
            return searchableSites.size();
        }

        synchronized List<CuratedSourceRace.Match> snapshotMatchedSources() {
            return new ArrayList<>(matchedSources);
        }

        synchronized int totalMatchedLineCount() {
            int count = 0;
            for (CuratedSourceRace.Match m : matchedSources) {
                if (m != null && m.video != null && m.video.lines != null) {
                    count += m.video.lines.size();
                }
            }
            return count;
        }

        synchronized void cancelActiveWave() {
            CuratedSourceRace.StreamHandle h = activeHandle;
            activeHandle = null;
            Runnable cleanup = activeRaceCleanup;
            activeRaceCleanup = null;
            if (h != null) {
                h.cancel();
            }
            if (cleanup != null) {
                cleanup.run();
            }
        }
    }

    private MobileDetailRoutePicker() {}

    // =========================================================================
    // Pure-JVM Cascading Policy, Candidate Collection & Title Scoring Helpers
    // =========================================================================

    /**
     * Resolves the cascading selection mode:
     * <ul>
     *   <li>{@link #MODE_SPECIFIC_LINE}: user picked an explicit line index (&gt;= 0).
     *   <li>{@link #MODE_SOURCE_ALL_ROUTES}: user picked a specific source without a specific line
     *       -&gt; default pull ALL routes of that source.
     *   <li>{@link #MODE_DEPOT_ALL_ROUTES}: user picked a sub-depot without picking a specific
     *       source or line -&gt; default pull matching resources across ALL routes in that depot.
     * </ul>
     */
    static int resolveSelectionMode(
            String selectedDepotId, String selectedSiteKey, int selectedLineIndex) {
        if (selectedLineIndex >= 0
                && selectedSiteKey != null
                && !selectedSiteKey.trim().isEmpty()) {
            return MODE_SPECIFIC_LINE;
        }
        if (selectedSiteKey != null && !selectedSiteKey.trim().isEmpty()) {
            return MODE_SOURCE_ALL_ROUTES;
        }
        return MODE_DEPOT_ALL_ROUTES;
    }

    /**
     * Pure-JVM searchable candidate collector that fixes curated detail misses: NEVER drops
     * non-{@code changeable} searchable sites when {@code changeable} sites exist and NEVER caps
     * candidates at 16, while prioritizing preferred -&gt; warm -&gt; changeable/fast -&gt;
     * remaining searchable sites.
     */
    static List<Cms.Site> collectSearchableCandidates(
            List<Cms.Site> allSites,
            String prefSiteKey,
            Set<String> warmKeys,
            String excludeSiteKey) {
        if (allSites == null || allSites.isEmpty()) return Collections.emptyList();
        List<Cms.Site> primary = new ArrayList<>();
        List<Cms.Site> secondary = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        for (Cms.Site cand : allSites) {
            if (cand == null
                    || !cand.searchable
                    || MobileCuratedDiscovery.isCuratedSite(cand)
                    || MobileSearchPage.isNonMediaUtilitySite(cand)
                    || isNonFilmEntertainmentSite(cand)
                    || (excludeSiteKey != null && excludeSiteKey.equals(cand.key))) {
                continue;
            }
            String k = cand.key == null ? "" : cand.key;
            if (!k.isEmpty() && !seenKeys.add(k)) continue;
            if (cand.changeable) {
                primary.add(cand);
            } else {
                secondary.add(cand);
            }
        }
        Set<String> safeWarm = warmKeys == null ? Collections.<String>emptySet() : warmKeys;
        List<Cms.Site> orderedPrimary =
                MobileSearchPage.orderSitesForFastSearch(primary, prefSiteKey, safeWarm, true);
        if (orderedPrimary.isEmpty() && !primary.isEmpty()) {
            orderedPrimary =
                    MobileSearchPage.orderSitesForFastSearch(primary, prefSiteKey, safeWarm, false);
        }
        List<Cms.Site> orderedSecondary =
                MobileSearchPage.orderSitesForFastSearch(secondary, prefSiteKey, safeWarm, true);
        if (orderedSecondary.isEmpty() && !secondary.isEmpty()) {
            orderedSecondary =
                    MobileSearchPage.orderSitesForFastSearch(
                            secondary, prefSiteKey, safeWarm, false);
        }
        List<Cms.Site> combined = new ArrayList<>(orderedPrimary.size() + orderedSecondary.size());
        combined.addAll(CuratedSourceRace.prioritizeHealthy(orderedPrimary));
        combined.addAll(CuratedSourceRace.prioritizeHealthy(orderedSecondary));
        return combined;
    }

    /**
     * Pure-JVM classifier identifying cloud-drive / pan-aggregator spiders whose {@code
     * detailContent} fetches Quark/UC/Baidu/Ali share links (and frequently emits unsolicited
     * third-party Toast/Dialog prompts when no drive cookie is configured).
     */
    static boolean isLikelyNetdiskSource(Cms.Site s) {
        if (s == null) return false;
        if (s.isNetdiskSite()) return true;
        String api = s.api == null ? "" : s.api.toLowerCase(java.util.Locale.ROOT);
        String name = s.name == null ? "" : s.name.toLowerCase(java.util.Locale.ROOT);
        if (NetdiskCookieSync.isGuardCloudDriveSite(s.api)) return true;
        if (name.contains("秒播") || name.contains("直连") || name.contains("采集")) {
            return false;
        }
        String merged =
                api
                        + " "
                        + name
                        + " "
                        + (s.key == null ? "" : s.key.toLowerCase(java.util.Locale.ROOT));
        return merged.contains("wogg")
                || merged.contains("玩偶")
                || merged.contains("mogg")
                || merged.contains("muou")
                || merged.contains("木偶")
                || merged.contains("labi")
                || merged.contains("蜡笔")
                || merged.contains("duoduo")
                || merged.contains("多多")
                || merged.contains("zhizhen")
                || merged.contains("至臻")
                || merged.contains("mihdr")
                || merged.contains("小米")
                || merged.contains("erxiao")
                || merged.contains("二小")
                || merged.contains("ouge")
                || merged.contains("讴歌")
                || merged.contains("欧歌")
                || merged.contains("huban")
                || merged.contains("虎斑")
                || merged.contains("leijing")
                || merged.contains("雷鲸")
                || merged.contains("haijing")
                || merged.contains("海鲸")
                || merged.contains("panta")
                || merged.contains("pansou")
                || merged.contains("pansearch")
                || merged.contains("盘搜")
                || merged.contains("搜盘")
                || merged.contains("quark")
                || merged.contains("夸克")
                || merged.contains("夸父")
                || merged.contains("yunpan")
                || merged.contains("网盘")
                || merged.contains("云盘");
    }

    static boolean isLinePlayableWithoutUnconfiguredNetdisk(
            MainActivity a, Cms.Site site, Cms.Line line) {
        if (line == null || line.episodes == null || line.episodes.isEmpty()) return false;
        if (NetdiskStore.hasExplicitDirectMediaUrl(line)) return true;
        String drive = NetdiskStore.detectLineDriveKey(line);
        if (drive.isEmpty() && line.episodes.get(0) != null) {
            drive = NetdiskStore.detectDriveKeyFromEpisodeUrl(line.episodes.get(0).url);
        }
        if (drive.isEmpty() && NetdiskStore.isExtendedNetdiskLine(line)) {
            drive = NetdiskStore.detectExtendedLineDriveKey(line);
        }
        if (drive.isEmpty() && site != null && site.isNetdiskSite()) {
            drive = NetdiskStore.detectDriveKeyFromLineName(site.name);
        }
        if (drive.isEmpty() && !NetdiskStore.isExtendedNetdiskLine(line)) {
            return true;
        }
        return !drive.isEmpty() && isDriveReadySafe(a, drive);
    }

    static boolean isPlayableWithoutUnconfiguredNetdisk(
            MainActivity a, Cms.Site site, Cms.Video video) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return false;
        for (Cms.Line line : video.lines) {
            if (isLinePlayableWithoutUnconfiguredNetdisk(a, site, line)) {
                return true;
            }
        }
        return false;
    }

    static Cms.Video filterPlayableLinesView(MainActivity a, Cms.Site site, Cms.Video video) {
        if (video == null) return null;
        Cms.Video filtered = new Cms.Video();
        filtered.id = video.id;
        filtered.title = video.title;
        filtered.poster = video.poster;
        filtered.remarks = video.remarks;
        filtered.year = video.year;
        filtered.area = video.area;
        filtered.genre = video.genre;
        filtered.actor = video.actor;
        filtered.director = video.director;
        filtered.description = video.description;
        filtered.tag = video.tag;
        filtered.action = video.action;
        filtered.doubanScore = video.doubanScore;
        filtered.doubanId = video.doubanId;
        if (video.lines != null) {
            for (Cms.Line line : video.lines) {
                if (isLinePlayableWithoutUnconfiguredNetdisk(a, site, line)) {
                    filtered.lines.add(line);
                }
            }
        }
        return filtered;
    }

    static boolean isDriveReadySafe(MainActivity a, String drive) {
        if (a == null || drive == null || drive.isEmpty()) return false;
        try {
            return AccountPanel.isDriveLoggedIn(a, drive);
        } catch (Throwable ignored) {
            return NetdiskStore.isLoggedIn(a, drive);
        }
    }

    private static final String[] REAL_CLOUD_DRIVE_KEYS = {
        "quark", "uc", "baidu", "ali", "115", "189", "139", "123", "thunder", "pikpak", "guangya"
    };

    private static boolean hasAnyConfiguredNetdiskSafe(MainActivity a) {
        if (a == null) return false;
        try {
            if (NetdiskStore.loggedInCount(a) > 0 || NetdiskStore.hasUcTvCredential(a)) {
                return true;
            }
            for (String dk : REAL_CLOUD_DRIVE_KEYS) {
                if (AccountPanel.isDriveLoggedIn(a, dk)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final Pattern NON_FEATURE_WORD_TOKEN =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(mv|ost|ktv|reaction|amv)(?:$|[^a-z0-9])");
    private static final Pattern BRACKETED_MAD_TOKEN =
            Pattern.compile(
                    "(?i)(?:\\[|【)\\s*mad\\s*(?:\\]|】)|(?:^|[^a-z0-9])mad/amv(?:$|[^a-z0-9])");
    private static final Pattern SITE_MV_OR_LIVE_TAG =
            Pattern.compile(
                    "(?i)(?:^|[^\\u4e00-\\u9fa5a-z0-9])(mv|ktv|直播|直播间|音乐|电台|听书|戏曲|相声|评书)(?:$|[^\\u4e00-\\u9fa5a-z0-9])");
    private static final Pattern STRIP_METADATA_TAGS_WITH_YEAR =
            Pattern.compile(
                    "(?i)(?:"
                            + "[\\[（(【]\\s*(?:19\\d{2}|20[0-3]\\d|4k|8k|2160p|1080p|720p|hd|bd|tc|ts|hdr\\d*|dv|中配|国语|粤语|日语|英语|原声|中字|双语|中英双字|国粤双语|无删减|未删减|导演剪辑版|加长版|抢先版|高清|蓝光|原盘|超清|完结|全集|全\\d+集|更新至\\d+集?)\\s*[\\]）)】]"
                            + "|(?:\\s+|[._\\-·》】)\\]])(?:19\\d{2}|20[0-3]\\d)(?=$|[\\s._\\-·]|国语|粤语|中字|双语|hd|bd|全\\d+集)"
                            + "|\\.(?:mkv|mp4|avi|mov|flv|wmv|m4v|ts|m2ts|rmvb|webm|iso)(?=$|\\s)"
                            + "|(?:4k|8k|2160p|1080p|720p|480p|web-dl|webrip|bluray|blu-ray|bdrip|remux|hdr10\\+?|dovi|hevc|h\\.?265|h\\.?264|x265|x264|bd中字|hd中字|tc抢先|蓝光原盘|4k蓝光|高码率|无水印|内封简繁|国粤双语|中英双字|中配|国语中字|粤语中字|无删减|未删减|导演剪辑版|全\\d+集|更新至\\d+集?)"
                            + ")");
    private static final Pattern STRIP_METADATA_TAGS_KEEP_YEAR =
            Pattern.compile(
                    "(?i)(?:"
                            + "[\\[（(【]\\s*(?:4k|8k|2160p|1080p|720p|hd|bd|tc|ts|hdr\\d*|dv|中配|国语|粤语|日语|英语|原声|中字|双语|中英双字|国粤双语|无删减|未删减|导演剪辑版|加长版|抢先版|高清|蓝光|原盘|超清|完结|全集|全\\d+集|更新至\\d+集?)\\s*[\\]）)】]"
                            + "|\\.(?:mkv|mp4|avi|mov|flv|wmv|m4v|ts|m2ts|rmvb|webm|iso)(?=$|\\s)"
                            + "|(?:4k|8k|2160p|1080p|720p|480p|web-dl|webrip|bluray|blu-ray|bdrip|remux|hdr10\\+?|dovi|hevc|h\\.?265|h\\.?264|x265|x264|bd中字|hd中字|tc抢先|蓝光原盘|4k蓝光|高码率|无水印|内封简繁|国粤双语|中英双字|中配|国语中字|粤语中字|无删减|未删减|导演剪辑版|全\\d+集|更新至\\d+集?)"
                            + ")");
    private static final Pattern BRACKETED_YEAR_PATTERN =
            Pattern.compile("[\\[（(【]\\s*(?:19\\d{2}|20[0-3]\\d)\\s*[\\]）)】]");
    private static final Pattern ANY_FOUR_DIGIT_YEAR_PATTERN =
            Pattern.compile("(?i)(?:^|[^0-9])(19\\d{2}|20\\d{2})(?=$|[^0-9])");
    private static final Pattern TRAILING_RELEASE_YEAR_SUFFIX =
            Pattern.compile(
                    "(?i)([\\s._\\-·》】)\\]])(19\\d{2}|20[0-3]\\d)(?=$|[\\s._\\-·]|国语|粤语|中字|双语|hd|bd|全\\d+集)");
    private static final Pattern RELEASE_TAG_FOLLOWING_YEAR =
            Pattern.compile(
                    "(?i)^\\s*[._\\-\\s]*(?:2160p|1080p|720p|4k|8k|web-dl|webrip|bluray|blu-ray|bdrip|remux|hevc|h\\.?265|h\\.?264|x265|x264|mkv|mp4|hd|bd|国语|粤语|中字|双语|全\\d+集)");
    private static final Pattern MULTI_EPISODE_REMARKS_PATTERN =
            Pattern.compile("(?:更新至|全\\s*\\d+\\s*[集话期]|第\\s*\\d+\\s*[集话期]|完结)");
    private static final Pattern SENTENCE_COMMENTARY_PUNCT = Pattern.compile("[!！?？,，。]");
    private static final Pattern TRAILING_SEQUEL_NUMBER =
            Pattern.compile("^(.*?[^0-9])([2-9]|1[0-5])$");

    /**
     * Pure-JVM classifier excluding pure music/MV/KTV, game-livestream room, audiobook/radio, and
     * opera/crosstalk spiders from film/TV detail route racing so fast MV or live-room spiders
     * never hijack movie/series detail pages with unrelated songs or broadcast rooms.
     */
    static boolean isNonFilmEntertainmentSite(Cms.Site s) {
        if (s == null) return false;
        String name = s.name == null ? "" : s.name.toLowerCase(Locale.ROOT).trim();
        String key = s.key == null ? "" : s.key.toLowerCase(Locale.ROOT).trim();
        String api = s.api == null ? "" : s.api.toLowerCase(Locale.ROOT).trim();
        String merged = name + " " + key + " " + api;
        if (merged.trim().isEmpty()) return false;
        if (merged.contains("酷我")
                || merged.contains("kuwo")
                || merged.contains("酷狗")
                || merged.contains("kugou")
                || merged.contains("qq音乐")
                || merged.contains("网易云")
                || merged.contains("mv专线")
                || merged.contains("mv点播")
                || merged.contains("高清mv")
                || merged.contains("音乐mv")
                || merged.contains("音乐台")
                || merged.contains("音乐专线")
                || merged.contains("ktv点歌")
                || merged.contains("无损音乐")
                || merged.contains("dj舞曲")
                || merged.contains("斗鱼")
                || merged.contains("douyu")
                || merged.contains("虎牙")
                || merged.contains("huya")
                || merged.contains("网易cc")
                || merged.contains("企鹅电竞")
                || merged.contains("yy直播")
                || merged.contains("b站直播")
                || merged.contains("哔哩直播")
                || merged.contains("bililive")
                || merged.contains("电视直播")
                || merged.contains("体育直播")
                || merged.contains("花椒直播")
                || merged.contains("映客")
                || merged.contains("游戏直播")
                || merged.contains("直播间")
                || merged.contains("听书")
                || merged.contains("有声小说")
                || merged.contains("有声书")
                || merged.contains("评书")
                || merged.contains("相声")
                || merged.contains("戏曲")
                || merged.contains("电台")
                || merged.contains("广播剧")
                || merged.contains("播客")) {
            return true;
        }
        return SITE_MV_OR_LIVE_TAG.matcher(name).find();
    }

    private static final String[] NON_FEATURE_TITLE_KEYWORDS = {
        "超清mv", "高清mv", "主题曲", "片尾曲", "片头曲", "插曲", "推广曲", "概念曲", "原声带", "翻唱", "伴奏", "纯音乐", "直播中",
        "直播间", "解说", "速看", "一口气看完", "几分钟看完", "分钟看完", "深度解析", "剧情解析", "大结局解析", "影评", "混剪", "鬼畜",
        "二创", "发布会"
    };

    private static final String[] NON_FEATURE_EXTRA_KEYWORDS = {
        "定档预告", "终极预告", "先导预告", "预告片", "花絮", "幕后"
    };

    private static final String[] NON_FEATURE_RECAP_PHRASES = {"那个男人", "这个男人", "那个女人", "这个女人"};

    /**
     * Pure-JVM detector for MV/OST songs, game livestream rooms, trailers, commentary recaps, and
     * unknown UGC clips returned by mixed aggregators (e.g. Kuwo MV, Douyu live rooms, Acfun/Bili
     * video essays).
     */
    static boolean isLikelyNonFeatureItem(
            String targetTitle, Cms.Video candidate, String siteName) {
        if (candidate == null) return true;
        String targetLower = targetTitle == null ? "" : targetTitle.trim().toLowerCase(Locale.ROOT);
        String safeSite = siteName == null ? "" : siteName.toLowerCase(Locale.ROOT);
        if (!safeSite.isEmpty() && SITE_MV_OR_LIVE_TAG.matcher(safeSite).find()) {
            return true;
        }
        String title = candidate.title == null ? "" : candidate.title.toLowerCase(Locale.ROOT);
        String remarks =
                candidate.remarks == null ? "" : candidate.remarks.toLowerCase(Locale.ROOT);
        String genre = candidate.genre == null ? "" : candidate.genre.toLowerCase(Locale.ROOT);
        String desc =
                candidate.description == null ? "" : candidate.description.toLowerCase(Locale.ROOT);

        // Unconditional livestream / unknown-clip metadata cannot ever be a valid movie or drama.
        if (desc.contains("状态：直播中")
                || desc.contains("状态:直播中")
                || (desc.contains("分区：") && desc.contains("热度："))
                || (desc.contains("分区:") && desc.contains("热度:"))
                || title.contains("未知视频")
                || remarks.contains("未知视频")) {
            return true;
        }
        if (candidate.lines != null && !candidate.lines.isEmpty()) {
            boolean allNonFeatureLines = true;
            boolean hasUnknownSingleEp = false;
            int totalEps = 0;
            for (Cms.Line line : candidate.lines) {
                if (line == null) continue;
                String ln =
                        (line.name == null ? "" : line.name.toLowerCase(Locale.ROOT))
                                + " "
                                + line.rawName().toLowerCase(Locale.ROOT);
                boolean badLine =
                        SITE_MV_OR_LIVE_TAG.matcher(ln).find()
                                || ln.contains("酷我")
                                || ln.contains("酷狗")
                                || ln.contains("斗鱼")
                                || ln.contains("虎牙")
                                || ln.contains("mv(")
                                || ln.contains("直播");
                if (!badLine) {
                    allNonFeatureLines = false;
                }
                if (line.episodes != null) {
                    totalEps += line.episodes.size();
                    for (Cms.Episode ep : line.episodes) {
                        if (ep != null && ep.name != null && ep.name.contains("未知视频")) {
                            hasUnknownSingleEp = true;
                        }
                    }
                }
            }
            if (allNonFeatureLines) return true;
            if (hasUnknownSingleEp && totalEps <= 1) return true;
        }

        String titleAndGenre = genre + " " + title;
        String meta = remarks + " " + titleAndGenre;
        if ((NON_FEATURE_WORD_TOKEN.matcher(meta).find()
                        && !NON_FEATURE_WORD_TOKEN.matcher(targetLower).find())
                || (BRACKETED_MAD_TOKEN.matcher(meta).find()
                        && !BRACKETED_MAD_TOKEN.matcher(targetLower).find())) {
            return true;
        }
        for (String kw : NON_FEATURE_TITLE_KEYWORDS) {
            if (meta.contains(kw) && !targetLower.contains(kw)) {
                return true;
            }
        }
        boolean multiEpDramaRemarks = MULTI_EPISODE_REMARKS_PATTERN.matcher(remarks).find();
        String extraScope = multiEpDramaRemarks ? titleAndGenre : meta;
        for (String kw : NON_FEATURE_EXTRA_KEYWORDS) {
            if (extraScope.contains(kw) && !targetLower.contains(kw)) {
                return true;
            }
        }
        String targetCore = extractCoreTitleKey(targetTitle);
        String candCore = extractCoreTitleKey(candidate.title);
        boolean exactCoreMatch = !targetCore.isEmpty() && targetCore.equals(candCore);
        if (!exactCoreMatch) {
            for (String phrase : NON_FEATURE_RECAP_PHRASES) {
                if (meta.contains(phrase) && !targetLower.contains(phrase)) {
                    return true;
                }
            }
        }
        return false;
    }

    static String extractCoreTitleKey(String raw) {
        if (raw == null) return "";
        String stripped = STRIP_METADATA_TAGS_WITH_YEAR.matcher(raw.trim()).replaceAll(" ");
        String key = SearchVariants.canonicalSearchKey(stripped);
        return key.isEmpty() ? SearchVariants.canonicalSearchKey(raw) : key;
    }

    private static String extractCoreTitleKeyForTargetYear(String raw, String targetYear) {
        if (raw == null) return "";
        String stripped = STRIP_METADATA_TAGS_KEEP_YEAR.matcher(raw.trim()).replaceAll(" ");
        stripped = BRACKETED_YEAR_PATTERN.matcher(stripped).replaceAll(" ");
        Matcher m = TRAILING_RELEASE_YEAR_SUFFIX.matcher(stripped);
        StringBuffer sb = new StringBuffer(stripped.length());
        while (m.find()) {
            String yr = m.group(2);
            if (targetYear != null && !targetYear.isEmpty() && targetYear.equals(yr)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1)));
            }
        }
        m.appendTail(sb);
        String key = SearchVariants.canonicalSearchKey(sb.toString());
        return key.isEmpty() ? SearchVariants.canonicalSearchKey(raw) : key;
    }

    private static boolean isYearDelimiter(char ch) {
        return Character.isWhitespace(ch)
                || ch == '.'
                || ch == '_'
                || ch == '-'
                || ch == '·'
                || ch == '》'
                || ch == '】'
                || ch == ')'
                || ch == ']'
                || ch == '）';
    }

    private static String extractIntrinsicTitleYear(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String withoutBracketed = BRACKETED_YEAR_PATTERN.matcher(raw.trim()).replaceAll(" ").trim();
        if (withoutBracketed.matches("^(?:19\\d{2}|20\\d{2})$")) {
            return withoutBracketed;
        }
        Matcher m = ANY_FOUR_DIGIT_YEAR_PATTERN.matcher(withoutBracketed);
        while (m.find()) {
            String yr = m.group(1);
            int yrStart = m.start(1);
            int yrEnd = m.end(1);
            String after =
                    yrEnd < withoutBracketed.length() ? withoutBracketed.substring(yrEnd) : "";
            if (RELEASE_TAG_FOLLOWING_YEAR.matcher(after).find()) {
                continue;
            }
            int yearNum;
            try {
                yearNum = Integer.parseInt(yr);
            } catch (NumberFormatException ignored) {
                continue;
            }
            boolean precededBySep =
                    yrStart > 0 && isYearDelimiter(withoutBracketed.charAt(yrStart - 1));
            // Separator-preceded recent release years (2020..2039) after a title like "庆余年 2024"
            // or "沙丘2 2024" are CMS metadata tags, NOT mandatory intrinsic title years.
            if (yearNum >= 2020 && yearNum <= 2039 && precededBySep) {
                continue;
            }
            return yr;
        }
        return "";
    }

    private static String extractColonPrefixBaseKey(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        int idx = trimmed.indexOf('：');
        int asciiIdx = trimmed.indexOf(':');
        if (idx < 0 || (asciiIdx >= 0 && asciiIdx < idx)) idx = asciiIdx;
        if (idx <= 0) return "";
        String prefKey = extractCoreTitleKey(trimmed.substring(0, idx));
        Matcher m = TRAILING_SEQUEL_NUMBER.matcher(prefKey);
        return m.matches() ? m.group(1) : prefKey;
    }

    private static String extractColonSubtitleKey(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        int idx = trimmed.indexOf('：');
        int asciiIdx = trimmed.indexOf(':');
        if (idx < 0 || (asciiIdx >= 0 && asciiIdx < idx)) idx = asciiIdx;
        if (idx < 0 || idx + 1 >= trimmed.length()) return "";
        String sub = trimmed.substring(idx + 1).trim();
        return extractCoreTitleKey(sub);
    }

    private static int extractSequelNumber(String raw, String canonicalKey) {
        if (raw != null) {
            String trimmed = raw.trim();
            int idx = trimmed.indexOf('：');
            int asciiIdx = trimmed.indexOf(':');
            if (idx < 0 || (asciiIdx >= 0 && asciiIdx < idx)) idx = asciiIdx;
            if (idx > 0) {
                String prefixKey = extractCoreTitleKey(trimmed.substring(0, idx));
                int prefixSeq = extractTrailingSequelNumber(prefixKey);
                if (prefixSeq > 0) return prefixSeq;
            }
        }
        return extractTrailingSequelNumber(canonicalKey);
    }

    private static int extractTrailingSequelNumber(String canonicalKey) {
        if (canonicalKey == null || canonicalKey.isEmpty()) return 0;
        Matcher m = TRAILING_SEQUEL_NUMBER.matcher(canonicalKey);
        if (!m.matches()) return 0;
        try {
            return Integer.parseInt(m.group(2));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static boolean isBlockedDigitBoundary(
            String haystack, int matchEnd, boolean needleEndsWithDigit) {
        if (matchEnd >= haystack.length() || !Character.isDigit(haystack.charAt(matchEnd))) {
            return false;
        }
        if (needleEndsWithDigit) {
            return true;
        }
        // Allow an attached recent release year (2015..2039, e.g. "幻视任务2026" / "你好李焕英2021")
        // after a non-digit title, while blocking sequel digits (2/3) and intrinsic sequel years
        // like 1900 ("唐人街探案1900"), 1984 ("神奇女侠1984"), or 2049 ("银翼杀手2049").
        if (matchEnd + 4 <= haystack.length()) {
            boolean fourDigits =
                    Character.isDigit(haystack.charAt(matchEnd))
                            && Character.isDigit(haystack.charAt(matchEnd + 1))
                            && Character.isDigit(haystack.charAt(matchEnd + 2))
                            && Character.isDigit(haystack.charAt(matchEnd + 3));
            boolean fifthIsDigit =
                    matchEnd + 4 < haystack.length()
                            && Character.isDigit(haystack.charAt(matchEnd + 4));
            if (fourDigits && !fifthIsDigit) {
                try {
                    int yr = Integer.parseInt(haystack.substring(matchEnd, matchEnd + 4));
                    if (yr >= 2015 && yr <= 2039) {
                        return false;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return true;
    }

    private static boolean containsAtNonDigitBoundary(String haystack, String needle) {
        if (haystack == null || needle == null || needle.isEmpty()) return false;
        boolean endsDigit = Character.isDigit(needle.charAt(needle.length() - 1));
        int from = 0;
        while (from <= haystack.length() - needle.length()) {
            int pos = haystack.indexOf(needle, from);
            if (pos < 0) return false;
            if (!isBlockedDigitBoundary(haystack, pos + needle.length(), endsDigit)) {
                return true;
            }
            from = pos + 1;
        }
        return false;
    }

    private static boolean startsWithAtNonDigitBoundary(String haystack, String prefix) {
        if (haystack == null
                || prefix == null
                || prefix.isEmpty()
                || !haystack.startsWith(prefix)) {
            return false;
        }
        boolean endsDigit = Character.isDigit(prefix.charAt(prefix.length() - 1));
        return !isBlockedDigitBoundary(haystack, prefix.length(), endsDigit);
    }

    private static boolean hasSharedColonSubtitle(String rawA, String rawB) {
        String subA = extractColonSubtitleKey(rawA);
        String subB = extractColonSubtitleKey(rawB);
        if (subA.length() < 2 || !subA.equals(subB)) {
            return false;
        }
        String prefA = extractColonPrefixBaseKey(rawA);
        String prefB = extractColonPrefixBaseKey(rawB);
        return prefA.length() >= 2
                && prefB.length() >= 2
                && (prefA.equals(prefB) || prefA.startsWith(prefB) || prefB.startsWith(prefA));
    }

    private static boolean hasSequelOrYearConflict(
            String rawTarget, String rawCand, String tk, String ck) {
        String targetYear = extractIntrinsicTitleYear(rawTarget);
        if (!targetYear.isEmpty() && !ck.contains(targetYear)) {
            return true;
        }
        int targetSeq = extractSequelNumber(rawTarget, tk);
        int candSeq = extractSequelNumber(rawCand, ck);
        if (targetSeq != candSeq && (targetSeq > 0 || candSeq > 0)) {
            if (!hasSharedColonSubtitle(rawTarget, rawCand)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Pure-JVM post-detail consistency validator ensuring a spider's {@code detail(id)} payload
     * still represents the requested work (and did not substitute an unrelated song, live room, or
     * commentary clip such as {@code 天下潮}, {@code I'm Alive}, or {@code キミがいれば}).
     */
    static boolean isDetailConsistentWithTarget(
            String targetTitle, Cms.Video searchHit, Cms.Video detailed, String siteName) {
        if (detailed == null) return false;
        if (isLikelyNonFeatureItem(targetTitle, detailed, siteName)) return false;
        String t = targetTitle == null ? "" : targetTitle.trim();
        String d = detailed.title == null ? "" : detailed.title.trim();
        if (t.isEmpty() || d.isEmpty() || Cms.isPlaceholderTitle(d)) {
            return true;
        }
        if (computeDetailMatchScore(t, detailed, siteName) >= 60) {
            return true;
        }
        String targetYear = extractIntrinsicTitleYear(t);
        String coreTk =
                targetYear.isEmpty()
                        ? extractCoreTitleKey(t)
                        : extractCoreTitleKeyForTargetYear(t, targetYear);
        String coreDk =
                targetYear.isEmpty()
                        ? extractCoreTitleKey(d)
                        : extractCoreTitleKeyForTargetYear(d, targetYear);
        if (!coreTk.isEmpty() && !coreDk.isEmpty()) {
            if (hasSequelOrYearConflict(t, d, coreTk, coreDk)) {
                return false;
            }
            // Allow raw netdisk/resource filenames wrapping the exact requested title, e.g.
            // "幻视任务.2026.2160p.WEB-DL.mkv" or "【4K原盘】《你好，李焕英》全1集"
            if (coreTk.length() >= 2 && containsAtNonDigitBoundary(coreDk, coreTk)) {
                return !SENTENCE_COMMENTARY_PUNCT.matcher(d).find()
                        || SENTENCE_COMMENTARY_PUNCT.matcher(t).find();
            }
        }
        return false;
    }

    /**
     * Pure-JVM detail title matcher (0..100) combining bidirectional sequel-number &amp; intrinsic
     * title-year integrity, metadata-stripped canonical matching, and non-feature suppression so
     * valid subscription hits (Roman/Arabic sequels, year/language suffixes, franchise subtitles)
     * match reliably while MV/OST tracks, live-streaming rooms, UGC commentaries, and wrong-sequel
     * hits are rejected.
     */
    static int computeDetailMatchScore(String targetTitle, Cms.Video candidate, String siteName) {
        if (targetTitle == null || candidate == null || candidate.title == null) return 0;
        String t = targetTitle.trim();
        String c = candidate.title.trim();
        if (t.isEmpty() || c.isEmpty()) return 0;
        if (!SearchVariants.wantsComicOrShortDrama(t)
                && SearchVariants.isComicOrShortDrama(
                        candidate, siteName == null ? "" : siteName)) {
            return 0;
        }
        if (isLikelyNonFeatureItem(t, candidate, siteName)) {
            return 0;
        }
        String targetYear = extractIntrinsicTitleYear(t);
        String tk =
                targetYear.isEmpty()
                        ? extractCoreTitleKey(t)
                        : extractCoreTitleKeyForTargetYear(t, targetYear);
        String ck =
                targetYear.isEmpty()
                        ? extractCoreTitleKey(c)
                        : extractCoreTitleKeyForTargetYear(c, targetYear);
        if (tk.isEmpty() || ck.isEmpty()) return 0;

        if (hasSequelOrYearConflict(t, c, tk, ck)) {
            return 0;
        }

        int best = 0;
        if (tk.equals(ck)) {
            best = 100;
        } else {
            int rawCurated = MobileCuratedDiscovery.titleMatchScore(t, c);
            if (rawCurated >= 100 && targetYear.isEmpty()) {
                best = 100;
            }
            boolean hasSentencePunct =
                    SENTENCE_COMMENTARY_PUNCT.matcher(c).find()
                            && !SENTENCE_COMMENTARY_PUNCT.matcher(t).find();
            int extraChars = Math.abs(ck.length() - tk.length());
            int maxAllowedExtra = Math.max(4, Math.min(8, tk.length()));
            if (best < 100 && !hasSentencePunct) {
                if (startsWithAtNonDigitBoundary(ck, tk)) {
                    // Candidate extends target (e.g. language/edition suffix not in strip list).
                    if (extraChars <= maxAllowedExtra) {
                        best = Math.max(best, 84);
                    }
                } else if (startsWithAtNonDigitBoundary(tk, ck)) {
                    // Candidate is SHORTER than target: strictly forbid dropping colon subtitles,
                    // "之..." arc suffixes, or >25% of the title.
                    boolean droppedColonSub =
                            !extractColonSubtitleKey(t).isEmpty()
                                    && extractColonSubtitleKey(c).isEmpty();
                    boolean droppedArcSuffix =
                            tk.length() > ck.length() && tk.charAt(ck.length()) == '之';
                    if (!droppedColonSub
                            && !droppedArcSuffix
                            && ck.length() >= 3
                            && extraChars <= maxAllowedExtra
                            && ck.length() * 100 >= tk.length() * 75) {
                        best = Math.max(best, 84);
                    }
                } else if (containsAtNonDigitBoundary(ck, tk)) {
                    boolean quotedExact = c.contains("《" + t + "》") || c.contains("〈" + t + "〉");
                    if (extraChars <= maxAllowedExtra && (tk.length() >= 3 || quotedExact)) {
                        best = Math.max(best, 72);
                    }
                } else if (containsAtNonDigitBoundary(tk, ck)) {
                    boolean droppedColonSub =
                            !extractColonSubtitleKey(t).isEmpty()
                                    && extractColonSubtitleKey(c).isEmpty();
                    if (!droppedColonSub
                            && ck.length() >= 3
                            && extraChars <= maxAllowedExtra
                            && ck.length() * 100 >= tk.length() * 75) {
                        best = Math.max(best, 72);
                    }
                }
            }
            // Preserve franchise colon subtitle variations like "蜘蛛侠：英雄无归" vs "蜘蛛侠3：英雄无归"
            if (best < 80
                    && !hasSentencePunct
                    && (rawCurated >= 85 || hasSharedColonSubtitle(t, c))
                    && extraChars <= 6) {
                best = Math.max(best, 85);
            }
            if (best < 60
                    && !hasSentencePunct
                    && extraChars <= 4
                    && MobileSearchPage.hasAnyKeywordOverlap(c, t)) {
                int minLen = Math.min(tk.length(), ck.length());
                int maxLen = Math.max(tk.length(), ck.length());
                if (minLen >= 4) {
                    int lcs = computeLcsLength(tk, ck);
                    if (lcs * 100 >= maxLen * 75) {
                        best = Math.max(best, 64);
                    }
                }
            }
        }
        return best;
    }

    private static int computeLcsLength(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0;
        int n = a.length();
        int m = b.length();
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int i = 1; i <= n; i++) {
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                if (ca == b.charAt(j - 1)) {
                    curr[j] = prev[j - 1] + 1;
                } else {
                    curr[j] = Math.max(prev[j], curr[j - 1]);
                }
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[m];
    }

    static void sortDiscoveredMatches(
            List<CuratedSourceRace.Match> list, final String activeSiteKey) {
        if (list == null || list.size() <= 1) return;
        Collections.sort(
                list,
                new Comparator<CuratedSourceRace.Match>() {
                    @Override
                    public int compare(CuratedSourceRace.Match a, CuratedSourceRace.Match b) {
                        boolean aAct =
                                activeSiteKey != null
                                        && !activeSiteKey.isEmpty()
                                        && a.site != null
                                        && activeSiteKey.equals(a.site.key);
                        boolean bAct =
                                activeSiteKey != null
                                        && !activeSiteKey.isEmpty()
                                        && b.site != null
                                        && activeSiteKey.equals(b.site.key);
                        if (aAct != bAct) return aAct ? -1 : 1;
                        int sc = Integer.compare(b.score, a.score);
                        if (sc != 0) return sc;
                        int la =
                                a.video != null && a.video.lines != null ? a.video.lines.size() : 0;
                        int lb =
                                b.video != null && b.video.lines != null ? b.video.lines.size() : 0;
                        return Integer.compare(lb, la);
                    }
                });
    }

    // =========================================================================
    // Live Multi-Source Streaming Session for Detail Screen
    // =========================================================================

    static final class DetailRouteSession {
        final MainActivity a;
        final int ticket;
        final TvSearchContext context;
        final Cms.Video targetVideo;
        final List<String> queries;
        final SourceApplier applier;
        final StatusObserver observer;
        final List<DepotOption> depots = new ArrayList<>();
        final Map<String, DepotState> states = new LinkedHashMap<>();
        final CopyOnWriteArrayList<Runnable> uiListeners = new CopyOnWriteArrayList<>();

        private volatile boolean cancelled;
        private volatile boolean hasPresentedPlayable;
        private volatile boolean autoCascadeAttempted;
        private volatile String activeDepotId = CURRENT_DEPOT_ID;

        DetailRouteSession(
                MainActivity a,
                int ticket,
                Cms.Video targetVideo,
                SourceApplier applier,
                StatusObserver observer) {
            this.a = a;
            this.ticket = ticket;
            this.context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
            this.targetVideo = targetVideo;
            this.queries = CuratedSourceRace.buildExpandedQueries(targetVideo.title);
            this.applier = applier;
            this.observer = observer;
            buildDepotList();
        }

        private void buildDepotList() {
            String curOrigin =
                    (a.config != null
                                    && a.config.origin != null
                                    && !a.config.origin.trim().isEmpty())
                            ? a.config.origin.trim()
                            : (a.configOrigin == null ? "" : a.configOrigin.trim());
            String currentName = "当前仓库";
            Set<String> seenUrls = new LinkedHashSet<>();
            if (!curOrigin.isEmpty()) seenUrls.add(curOrigin);

            List<DepotOption> extraDepots = new ArrayList<>();
            if (a.config != null && a.config.depots != null) {
                for (int i = 0; i < a.config.depots.length(); i++) {
                    JSONObject dep = a.config.depots.optJSONObject(i);
                    if (dep == null) continue;
                    String u = dep.optString("url", "").trim();
                    String n = dep.optString("name", "").trim();
                    if (n.isEmpty()) n = "子仓 " + (i + 1);
                    if (!u.isEmpty() && u.equals(curOrigin)) {
                        currentName = n;
                    } else if (!u.isEmpty() && seenUrls.add(u)) {
                        extraDepots.add(new DepotOption("depot:" + i + ":" + u, n, u, false, null));
                    }
                }
            }

            DepotOption curOpt =
                    new DepotOption(CURRENT_DEPOT_ID, currentName, curOrigin, true, null);
            depots.add(curOpt);
            DepotState curState = new DepotState(curOpt);
            curState.configLoaded = true;
            curState.searchableSites.addAll(
                    collectAvailableCandidatesFromConfig(a, a.config, null));
            states.put(curOpt.id, curState);

            for (DepotOption opt : extraDepots) {
                depots.add(opt);
                states.put(opt.id, new DepotState(opt));
            }

            // Also expose other saved subscriptions (when not in private mode) as selectable
            // sub-depots without blocking the UI thread on disk I/O or multi-MB SHA-256 hashing.
            if (!a.privateMode && a.configStore != null) {
                final ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                final Cms.Config cfgSnap = a.config;
                final Set<String> seenSnapshot = new LinkedHashSet<>(seenUrls);
                List<ConfigLibrary.Entry> warmEntries = lib.peekCachedEntries();
                boolean digestWarm =
                        cfgSnap == null
                                || cfgSnap.raw == null
                                || (cfgSnap.cachedRawDigest != null
                                        && !cfgSnap.cachedRawDigest.isEmpty());
                if (warmEntries != null && digestWarm) {
                    appendSavedLibraryDepots(
                            warmEntries,
                            cfgSnap != null ? cfgSnap.cachedRawDigest : "",
                            seenSnapshot);
                } else if (!a.isTerminating() && a.worker != null && !a.worker.isShutdown()) {
                    pendingAsyncDepots = true;
                    a.worker.execute(
                            () -> {
                                List<ConfigLibrary.Entry> loaded = null;
                                String activeDigest = "";
                                try {
                                    loaded = lib.entries();
                                    activeDigest = cfgSnap != null ? cfgSnap.rawDigest() : "";
                                } catch (Exception ignored) {
                                }
                                final List<ConfigLibrary.Entry> finalLoaded = loaded;
                                final String finalDigest = activeDigest;
                                a.ui.post(
                                        () -> {
                                            pendingAsyncDepots = false;
                                            if (!isAlive()) return;
                                            boolean added =
                                                    appendSavedLibraryDepots(
                                                            finalLoaded, finalDigest, seenSnapshot);
                                            if (added) {
                                                notifyUi();
                                            }
                                            if (deferredCascadePending && !hasPresentedPlayable) {
                                                deferredCascadePending = false;
                                                maybeCascadeNextDepot(
                                                        null,
                                                        deferredCascadeAutoApply,
                                                        true,
                                                        deferredCascadeExcludeSiteKey);
                                            }
                                        });
                            });
                }
            }
        }

        private volatile boolean pendingAsyncDepots;
        private boolean deferredCascadePending;
        private boolean deferredCascadeAutoApply;
        private String deferredCascadeExcludeSiteKey;

        boolean hasExtraOrPendingDepots() {
            return depots.size() > 1 || pendingAsyncDepots;
        }

        private boolean appendSavedLibraryDepots(
                List<ConfigLibrary.Entry> entries, String activeDigest, Set<String> seenUrls) {
            if (entries == null || entries.isEmpty()) return false;
            boolean addedAny = false;
            for (ConfigLibrary.Entry e : entries) {
                if (e == null) continue;
                String optId = "lib:" + e.id;
                if (states.containsKey(optId)) continue;
                String o = e.origin == null ? "" : e.origin.trim();
                if (!o.isEmpty() && !seenUrls.add(o)) continue;
                if (o.isEmpty()
                        && activeDigest != null
                        && !activeDigest.isEmpty()
                        && activeDigest.equals(e.digest)) {
                    continue;
                }
                String label =
                        (e.name == null || e.name.trim().isEmpty()) ? "已保存订阅" : e.name.trim();
                DepotOption libOpt = new DepotOption(optId, label, o, false, e);
                depots.add(libOpt);
                states.put(libOpt.id, new DepotState(libOpt));
                addedAny = true;
            }
            return addedAny;
        }

        boolean isAlive() {
            return !cancelled
                    && !a.isTerminating()
                    && ticket == a.generation
                    && context.matchesSession(a.config, a.privateMode);
        }

        String activeDepotId() {
            return activeDepotId;
        }

        DepotState stateFor(String depotId) {
            DepotState st = states.get(depotId);
            return st != null ? st : states.get(CURRENT_DEPOT_ID);
        }

        int totalMatchedSourcesAllDepots() {
            int n = 0;
            for (DepotState st : states.values()) {
                n += st.matchedSourceCount();
            }
            return n;
        }

        boolean isAnySearching() {
            for (DepotState st : states.values()) {
                if (st.searching || st.configLoading) return true;
            }
            return false;
        }

        void markPresentedPlayable() {
            hasPresentedPlayable = true;
        }

        void seedCurrentSource(Cms.Site site, Cms.Video video) {
            if (site == null
                    || video == null
                    || MobileCuratedDiscovery.isCuratedSite(site)
                    || !MobileDetailScreen.hasPlayableLines(video)) {
                return;
            }
            hasPresentedPlayable = true;
            DepotState cur = stateFor(CURRENT_DEPOT_ID);
            if (cur == null) return;
            recordMatch(cur, new CuratedSourceRace.Match(site, video, 100), site.key);
            notifyUi();
        }

        private void recordMatch(
                DepotState state, CuratedSourceRace.Match match, String activeSiteKey) {
            if (state == null || match == null || match.site == null || match.video == null) return;
            synchronized (state) {
                String k = match.site.key == null ? "" : match.site.key;
                boolean replaced = false;
                for (int i = 0; i < state.matchedSources.size(); i++) {
                    CuratedSourceRace.Match ex = state.matchedSources.get(i);
                    if (ex != null && ex.site != null && k.equals(ex.site.key)) {
                        if (match.score >= ex.score) {
                            state.matchedSources.set(i, match);
                        }
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) {
                    state.matchedSources.add(match);
                }
                state.siteStatus.put(k, SITE_MATCHED);
                sortDiscoveredMatches(state.matchedSources, activeSiteKey);
            }
        }

        void hydrateCachedOnly(final String depotId) {
            if (!isAlive()) return;
            final DepotState st = stateFor(depotId);
            if (st == null) return;
            List<CuratedSourceRace.Match> cachedMatches =
                    CuratedSourceRace.getAllCached(
                            context.engineEpoch, st.option.id, targetVideo.title);
            if (cachedMatches.isEmpty()) return;
            boolean added = false;
            for (CuratedSourceRace.Match cm : cachedMatches) {
                if (cm == null
                        || cm.site == null
                        || cm.video == null
                        || !MobileDetailScreen.hasPlayableLines(cm.video)
                        || (st.option.isCurrent && !a.available(cm.site))) {
                    continue;
                }
                recordMatch(st, cm, null);
                added = true;
            }
            if (added) {
                notifyUi();
            }
        }

        void startStreamingDepot(
                final String depotId,
                final boolean autoApplyFirst,
                final boolean cascadeIfEmpty,
                final String excludeSiteKey) {
            startStreamingDepot(depotId, autoApplyFirst, false, cascadeIfEmpty, excludeSiteKey);
        }

        void startStreamingDepot(
                final String depotId,
                final boolean autoApplyFirst,
                final boolean forceReplaceExisting,
                final boolean cascadeIfEmpty,
                final String excludeSiteKey) {
            if (!isAlive()) return;
            final DepotState st = stateFor(depotId);
            if (st == null) return;
            activeDepotId = st.option.id;

            // Hydrate multi-match cache immediately for 0ms visual feedback
            List<CuratedSourceRace.Match> cachedMatches =
                    CuratedSourceRace.getAllCached(
                            context.engineEpoch, st.option.id, targetVideo.title);
            if (!cachedMatches.isEmpty()) {
                for (CuratedSourceRace.Match cm : cachedMatches) {
                    if (cm == null
                            || cm.site == null
                            || cm.video == null
                            || !MobileDetailScreen.hasPlayableLines(cm.video)
                            || (excludeSiteKey != null && excludeSiteKey.equals(cm.site.key))) {
                        continue;
                    }
                    if (st.option.isCurrent && !a.available(cm.site)) continue;
                    recordMatch(st, cm, null);
                }
                List<CuratedSourceRace.Match> cachedSnap = st.snapshotMatchedSources();
                if (autoApplyFirst && !cachedSnap.isEmpty()) {
                    CuratedSourceRace.Match chosen = null;
                    for (CuratedSourceRace.Match candMatch : cachedSnap) {
                        if (candMatch != null
                                && isPlayableWithoutUnconfiguredNetdisk(
                                        a, candMatch.site, candMatch.video)) {
                            chosen = candMatch;
                            break;
                        }
                    }
                    if (chosen == null) chosen = cachedSnap.get(0);
                    final CuratedSourceRace.Match first = chosen;
                    hasPresentedPlayable = true;
                    a.ui.post(
                            () -> {
                                if (!isAlive()) return;
                                applier.apply(first.site, first.video, -1, false);
                                notifyUi();
                            });
                }
            }

            if (st.searching || st.configLoading) {
                notifyUi();
                return;
            }

            if (!st.configLoaded) {
                if (a.isTerminating() || a.worker.isShutdown()) {
                    return;
                }
                st.configLoading = true;
                notifyUi();
                a.worker.execute(
                        () -> {
                            List<Cms.Site> loadedSites = Collections.emptyList();
                            try {
                                Cms.Config depotCfg = loadDepotOptionConfigSync(a, st.option);
                                if (depotCfg != null) {
                                    int dIdx = Math.max(0, depots.indexOf(st.option));
                                    List<Cms.Site> cloned = new ArrayList<>();
                                    for (Cms.Site raw : depotCfg.sites) {
                                        if (raw == null
                                                || !raw.searchable
                                                || !SourceController.available(a, depotCfg, raw)) {
                                            continue;
                                        }
                                        Cms.Site cs =
                                                MobileSearchPage.cloneDepotSite(
                                                        raw, dIdx, st.option.name, depotCfg);
                                        if (SourceController.available(a, a.config, cs)) {
                                            cloned.add(cs);
                                        }
                                    }
                                    loadedSites =
                                            collectSearchableCandidates(
                                                    cloned,
                                                    "",
                                                    Collections.<String>emptySet(),
                                                    excludeSiteKey);
                                }
                            } catch (Exception ignored) {
                            }
                            synchronized (st) {
                                st.searchableSites.clear();
                                st.searchableSites.addAll(loadedSites);
                                st.configLoaded = true;
                                st.configLoading = false;
                            }
                            a.ui.post(
                                    () -> {
                                        if (!isAlive()) return;
                                        launchDepotStreamOnLoadedSites(
                                                st,
                                                autoApplyFirst,
                                                forceReplaceExisting,
                                                cascadeIfEmpty,
                                                excludeSiteKey);
                                    });
                        });
                return;
            }

            launchDepotStreamOnLoadedSites(
                    st, autoApplyFirst, forceReplaceExisting, cascadeIfEmpty, excludeSiteKey);
        }

        private void launchDepotStreamOnLoadedSites(
                final DepotState st,
                final boolean autoApplyFirst,
                final boolean forceReplaceExisting,
                final boolean cascadeIfEmpty,
                final String excludeSiteKey) {
            launchDepotStreamWave(
                    st,
                    autoApplyFirst,
                    forceReplaceExisting,
                    cascadeIfEmpty,
                    excludeSiteKey,
                    false);
        }

        private void launchDepotStreamWave(
                final DepotState st,
                final boolean autoApplyFirst,
                final boolean forceReplaceExisting,
                final boolean cascadeIfEmpty,
                final String excludeSiteKey,
                final boolean includeDeferredNetdiskSites) {
            if (!isAlive()) return;
            final boolean quarkReady = isDriveReadySafe(a, NetdiskStore.DRIVE_QUARK);
            final boolean anyNetdiskReady = quarkReady || hasAnyConfiguredNetdiskSafe(a);
            List<Cms.Site> directSites = new ArrayList<>();
            List<Cms.Site> netdiskSites = new ArrayList<>();
            synchronized (st) {
                for (Cms.Site s : st.searchableSites) {
                    if (s == null || (excludeSiteKey != null && excludeSiteKey.equals(s.key))) {
                        continue;
                    }
                    if (st.findMatchBySiteKey(s.key) != null) continue;
                    Integer curStatus = st.siteStatus.get(s.key);
                    if (curStatus != null && curStatus == SITE_EMPTY) continue;
                    if (!quarkReady && isLikelyNetdiskSource(s)) {
                        netdiskSites.add(s);
                    } else {
                        directSites.add(s);
                    }
                }
            }

            final List<Cms.Site> toProbe = new ArrayList<>();
            final boolean deferNetdiskFallbackWave;
            if (includeDeferredNetdiskSites) {
                toProbe.addAll(netdiskSites);
                deferNetdiskFallbackWave = false;
            } else if (!autoApplyFirst && !anyNetdiskReady) {
                // Route popover list discovery when user has configured zero netdisks: probe
                // direct VOD sites automatically; leave netdisk spiders clickable on demand so
                // background detailContent never spams third-party cookie prompts.
                toProbe.addAll(directSites);
                deferNetdiskFallbackWave = false;
            } else if (autoApplyFirst
                    && !quarkReady
                    && !directSites.isEmpty()
                    && !netdiskSites.isEmpty()) {
                // Curated card resolution without Quark configured: race direct VOD sources first;
                // only fall back to netdisk sources if direct sources yield 0 matches.
                toProbe.addAll(directSites);
                deferNetdiskFallbackWave = true;
            } else {
                toProbe.addAll(directSites);
                toProbe.addAll(netdiskSites);
                deferNetdiskFallbackWave = false;
            }

            synchronized (st) {
                for (Cms.Site s : toProbe) {
                    st.siteStatus.put(s.key, SITE_LOADING);
                }
            }
            if (toProbe.isEmpty()) {
                st.searching = false;
                st.finished = true;
                notifyUi();
                maybeCascadeNextDepot(st, autoApplyFirst, cascadeIfEmpty, excludeSiteKey);
                return;
            }

            st.searching = true;
            st.finished = false;
            st.completedCount = 0;
            st.totalCount = toProbe.size();
            notifyUi();

            final boolean[] appliedFromThisStream = {false};
            final CuratedSourceRace.Match[] deferredUnconfiguredMatch = {null};
            final long[] lastProgressUiPostAtMs = {0L};
            st.cancelActiveWave();
            if (!isAlive() || a.raceCoord.isShutdown() || a.details.isShutdown()) {
                st.searching = false;
                return;
            }
            final java.util.concurrent.atomic.AtomicBoolean raceEnded =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            final Runnable endRaceOnce =
                    () -> {
                        if (raceEnded.compareAndSet(false, true)) {
                            a.endBackgroundRace();
                        }
                    };
            a.beginBackgroundRace();
            synchronized (st) {
                st.activeRaceCleanup = endRaceOnce;
            }
            final CuratedSourceRace.StreamHandle launchedHandle;
            try {
                launchedHandle =
                        CuratedSourceRace.streamFind(
                                toProbe,
                                a.raceCoord,
                                a.details,
                                cand ->
                                        MobileDetailScreen.probeSiteForDetail(
                                                a, context, cand, queries, targetVideo),
                                PER_PROBE_TIMEOUT_MS,
                                DEPOT_STREAM_TIMEOUT_MS,
                                new CuratedSourceRace.StreamListener() {
                                    @Override
                                    public void onMatch(
                                            CuratedSourceRace.Match match, boolean isFirst) {
                                        if (!isAlive()) return;
                                        recordMatch(st, match, null);
                                        CuratedSourceRace.putMultiCached(
                                                context.engineEpoch,
                                                st.option.id,
                                                targetVideo.title,
                                                match);
                                        boolean readyDirectOrAuth =
                                                isPlayableWithoutUnconfiguredNetdisk(
                                                        a, match.site, match.video);
                                        if (st.option.isCurrent && (isFirst || readyDirectOrAuth)) {
                                            if (readyDirectOrAuth
                                                    || CuratedSourceRace.getCached(
                                                                    context.engineEpoch,
                                                                    targetVideo.title,
                                                                    a.config)
                                                            == null) {
                                                CuratedSourceRace.putCached(
                                                        context.engineEpoch,
                                                        targetVideo.title,
                                                        match);
                                            }
                                        }
                                        boolean eligibleToApply =
                                                autoApplyFirst
                                                        && !appliedFromThisStream[0]
                                                        && (!hasPresentedPlayable
                                                                || forceReplaceExisting);
                                        if (eligibleToApply && !readyDirectOrAuth) {
                                            if (deferredUnconfiguredMatch[0] == null) {
                                                deferredUnconfiguredMatch[0] = match;
                                            }
                                            eligibleToApply = false;
                                        }
                                        if (eligibleToApply) {
                                            appliedFromThisStream[0] = true;
                                            hasPresentedPlayable = true;
                                        }
                                        final boolean doApply = eligibleToApply;
                                        a.ui.post(
                                                () -> {
                                                    if (!isAlive()) return;
                                                    if (doApply) {
                                                        applier.apply(
                                                                match.site, match.video, -1, false);
                                                    }
                                                    notifyUi();
                                                });
                                    }

                                    @Override
                                    public void onProgress(
                                            int completed, int total, int matchedCount) {
                                        st.completedCount = completed;
                                        st.totalCount = total;
                                        long now = android.os.SystemClock.uptimeMillis();
                                        if (completed < total
                                                && now - lastProgressUiPostAtMs[0] < 180L) {
                                            return;
                                        }
                                        lastProgressUiPostAtMs[0] = now;
                                        a.ui.post(
                                                () -> {
                                                    if (isAlive()) notifyUi();
                                                });
                                    }

                                    @Override
                                    public void onComplete(
                                            List<CuratedSourceRace.Match> allMatches) {
                                        endRaceOnce.run();
                                        synchronized (st) {
                                            if (st.activeRaceCleanup == endRaceOnce) {
                                                st.activeRaceCleanup = null;
                                            }
                                            for (Cms.Site s : toProbe) {
                                                if (s != null
                                                        && st.findMatchBySiteKey(s.key) == null) {
                                                    st.siteStatus.put(s.key, SITE_EMPTY);
                                                }
                                            }
                                        }
                                        if (deferNetdiskFallbackWave
                                                && !appliedFromThisStream[0]
                                                && !hasPresentedPlayable
                                                && st.matchedSourceCount() == 0) {
                                            a.ui.post(
                                                    () -> {
                                                        if (!isAlive()) return;
                                                        launchDepotStreamWave(
                                                                st,
                                                                autoApplyFirst,
                                                                forceReplaceExisting,
                                                                cascadeIfEmpty,
                                                                excludeSiteKey,
                                                                true);
                                                    });
                                            return;
                                        }
                                        synchronized (st) {
                                            st.searching = false;
                                            st.finished = true;
                                            st.completedCount = st.totalCount;
                                        }
                                        final CuratedSourceRace.Match fallbackMatch =
                                                (autoApplyFirst
                                                                && !appliedFromThisStream[0]
                                                                && (!hasPresentedPlayable
                                                                        || forceReplaceExisting))
                                                        ? deferredUnconfiguredMatch[0]
                                                        : null;
                                        if (fallbackMatch != null) {
                                            appliedFromThisStream[0] = true;
                                            hasPresentedPlayable = true;
                                        }
                                        a.ui.post(
                                                () -> {
                                                    if (!isAlive()) return;
                                                    if (fallbackMatch != null) {
                                                        applier.apply(
                                                                fallbackMatch.site,
                                                                fallbackMatch.video,
                                                                -1,
                                                                false);
                                                    }
                                                    notifyUi();
                                                    maybeCascadeNextDepot(
                                                            st,
                                                            autoApplyFirst,
                                                            cascadeIfEmpty,
                                                            excludeSiteKey);
                                                });
                                    }
                                });
            } catch (Throwable t) {
                endRaceOnce.run();
                synchronized (st) {
                    if (st.activeRaceCleanup == endRaceOnce) {
                        st.activeRaceCleanup = null;
                    }
                    st.searching = false;
                }
                if (t instanceof RuntimeException) throw (RuntimeException) t;
                return;
            }
            synchronized (st) {
                if (cancelled) {
                    launchedHandle.cancel();
                    endRaceOnce.run();
                    if (st.activeRaceCleanup == endRaceOnce) {
                        st.activeRaceCleanup = null;
                    }
                } else {
                    st.activeHandle = launchedHandle;
                }
            }
        }

        private void maybeCascadeNextDepot(
                DepotState finishedState,
                boolean autoApplyFirst,
                boolean cascadeIfEmpty,
                String excludeSiteKey) {
            if (!cascadeIfEmpty || hasPresentedPlayable || !isAlive()) return;
            // If current depot yielded 0 matches, automatically cascade to other sub-depots!
            int tried = 0;
            for (DepotOption opt : depots) {
                if (opt.isCurrent) continue;
                DepotState nextSt = states.get(opt.id);
                if (nextSt == null || nextSt.finished || nextSt.searching || nextSt.configLoading) {
                    continue;
                }
                if (++tried <= 1) {
                    autoCascadeAttempted = true;
                    startStreamingDepot(opt.id, autoApplyFirst, true, excludeSiteKey);
                    return;
                }
            }
            if (pendingAsyncDepots) {
                deferredCascadePending = true;
                deferredCascadeAutoApply = autoApplyFirst;
                deferredCascadeExcludeSiteKey = excludeSiteKey;
                return;
            }
            if (!hasPresentedPlayable && observer != null) {
                observer.onCuratedStreamExhausted(this);
            }
        }

        /** Pulls matching detail & ALL routes of a single chosen source. */
        void probeSingleSourceAllRoutes(
                final String depotId, final Cms.Site site, final boolean autoApplyOnReady) {
            if (!isAlive() || site == null) return;
            final DepotState st = stateFor(depotId);
            if (st == null) return;
            CuratedSourceRace.Match existing = st.findMatchBySiteKey(site.key);
            if (existing != null) {
                if (autoApplyOnReady) {
                    hasPresentedPlayable = true;
                    applier.apply(existing.site, existing.video, -1, true);
                }
                notifyUi();
                return;
            }
            synchronized (st) {
                Integer curSt = st.siteStatus.get(site.key);
                if (curSt != null && curSt == SITE_LOADING && !autoApplyOnReady) {
                    return;
                }
                if (a.isTerminating() || a.details.isShutdown()) {
                    return;
                }
                st.siteStatus.put(site.key, SITE_LOADING);
            }
            notifyUi();
            a.details.execute(
                    () -> {
                        if (!isAlive()) return;
                        RequestScope scope = new RequestScope();
                        scope.configureSearchBudget(8000L);
                        CuratedSourceRace.Match hit = null;
                        a.beginBackgroundRace();
                        try {
                            hit =
                                    scope.call(
                                            () ->
                                                    MobileDetailScreen.probeSiteForDetail(
                                                            a,
                                                            context,
                                                            site,
                                                            queries,
                                                            targetVideo));
                        } catch (Exception ignored) {
                        } finally {
                            a.endBackgroundRace();
                        }
                        final CuratedSourceRace.Match finalHit = hit;
                        if (finalHit != null) {
                            recordMatch(st, finalHit, site.key);
                            CuratedSourceRace.putMultiCached(
                                    context.engineEpoch, st.option.id, targetVideo.title, finalHit);
                        } else {
                            synchronized (st) {
                                st.siteStatus.put(site.key, SITE_EMPTY);
                            }
                        }
                        a.ui.post(
                                () -> {
                                    if (!isAlive()) return;
                                    if (finalHit != null && autoApplyOnReady) {
                                        hasPresentedPlayable = true;
                                        applier.apply(finalHit.site, finalHit.video, -1, true);
                                    } else if (finalHit == null && autoApplyOnReady) {
                                        a.toast(
                                                "「"
                                                        + site.name
                                                        + "」暂未找到《"
                                                        + targetVideo.title
                                                        + "》的匹配线路");
                                    }
                                    notifyUi();
                                });
                    });
        }

        void notifyUi() {
            if (observer != null) {
                observer.onRouteSessionChanged(this);
            }
            for (Runnable r : uiListeners) {
                try {
                    r.run();
                } catch (Exception ignored) {
                }
            }
        }

        void cancelAll() {
            cancelled = true;
            for (DepotState st : states.values()) {
                st.cancelActiveWave();
            }
            uiListeners.clear();
        }
    }

    static List<Cms.Site> collectAvailableCandidatesFromConfig(
            MainActivity a, Cms.Config cfg, String excludeSiteKey) {
        if (a == null || cfg == null || cfg.sites == null) return Collections.emptyList();
        List<Cms.Site> avail = new ArrayList<>();
        Set<String> warmKeys = new LinkedHashSet<>();
        MainActivity.pruneExpiredQuarantinedFinishSites();
        for (Cms.Site s : cfg.sites) {
            if (s == null
                    || !a.available(s)
                    || !s.searchable
                    || MobileCuratedDiscovery.isCuratedSite(s)
                    || MainActivity.QUARANTINED_FINISH_SITES.contains(s.key)
                    || (excludeSiteKey != null && excludeSiteKey.equals(s.key))) {
                continue;
            }
            if (SourceController.hasWarmEngine(a, s)) {
                warmKeys.add(s.key);
            }
            avail.add(s);
        }
        String prefKey = a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "";
        return collectSearchableCandidates(avail, prefKey, warmKeys, excludeSiteKey);
    }

    private static Cms.Config loadDepotOptionConfigSync(MainActivity a, DepotOption opt)
            throws Exception {
        if (a == null || opt == null) return null;
        if (opt.isCurrent) return a.config;
        if (opt.libraryEntry != null && a.configStore != null) {
            ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
            String raw = lib.raw(opt.libraryEntry);
            Cms.Config cfg = Cms.parseConfig(raw, opt.libraryEntry.origin);
            SourcePicker.applyEdits(a, cfg, opt.libraryEntry.origin);
            return cfg;
        }
        if (!opt.url.isEmpty()) {
            return MobileSearchPage.loadDepotConfigSync(a, opt.url);
        }
        return null;
    }

    // =========================================================================
    // Ceramic Cascading Popover / Bubble UI (子仓 → 片源 → 线路)
    // =========================================================================

    private static void raceFastestVodSourceAndApply(
            final MainActivity a,
            final DetailRouteSession session,
            final String depotId,
            final Dialog dialog) {
        if (a == null || session == null) return;
        DepotState st = session.stateFor(depotId);
        List<CuratedSourceRace.Match> matches =
                st != null
                        ? st.snapshotMatchedSources()
                        : Collections.<CuratedSourceRace.Match>emptyList();
        if (matches.isEmpty()) {
            a.toast("正在汇聚同源线路，请稍候再点测速优选");
            return;
        }
        int targetEpIdx = 0;
        if (a.activeLine != null && a.activeEpisode != null && a.activeLine.episodes != null) {
            int found = a.activeLine.episodes.indexOf(a.activeEpisode);
            if (found >= 0) targetEpIdx = found;
        }
        final List<CuratedSourceRace.Match> candMatches = new ArrayList<>();
        final List<Integer> candLineIndices = new ArrayList<>();
        final List<FastStreamRacer.Candidate> raceCands = new ArrayList<>();

        for (CuratedSourceRace.Match m : matches) {
            if (m == null
                    || m.site == null
                    || m.video == null
                    || m.video.lines == null
                    || !m.site.supported()) {
                continue;
            }
            for (int li = 0; li < m.video.lines.size(); li++) {
                if (raceCands.size() >= 8) break;
                Cms.Line ln = m.video.lines.get(li);
                if (ln == null || ln.episodes == null || ln.episodes.isEmpty()) continue;
                int epIdx = Math.min(targetEpIdx, ln.episodes.size() - 1);
                Cms.Episode ep = ln.episodes.get(epIdx);
                if (ep == null || ep.url == null) continue;
                String rw = LocalProxy.rewrite(ep.url);
                if (Cms.isDirectStreamUrl(rw) && !Cms.isNetdiskSharePage(rw) && Cms.isHttp(rw)) {
                    int slot = raceCands.size();
                    candMatches.add(m);
                    candLineIndices.add(li);
                    raceCands.add(new FastStreamRacer.Candidate(slot, rw, ep.headers));
                    break;
                }
            }
            if (raceCands.size() >= 8) break;
        }

        if (raceCands.isEmpty()) {
            // Fall back to lowest EMA site latency among extension/spider matches
            CuratedSourceRace.Match bestMatch = matches.get(0);
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
            session.applier.apply(bestMatch.site, bestMatch.video, 0, true);
            a.toast("已优选响应最快片源：" + cleanSiteDisplayName(bestMatch.site.name));
            return;
        }

        a.toast("正在并发测速 " + raceCands.size() + " 条同源直连线路…");
        FastStreamRacer.executeAsync(
                () -> {
                    List<FastStreamRacer.ProbeResult> results =
                            FastStreamRacer.probeAllConcurrently(raceCands, 1500L, null);
                    FastStreamRacer.ProbeResult best = null;
                    for (FastStreamRacer.ProbeResult r : results) {
                        if (r != null && r.ok && (best == null || r.latencyMs < best.latencyMs)) {
                            best = r;
                        }
                    }
                    final FastStreamRacer.ProbeResult winner = best;
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || !session.isAlive()) return;
                                if (winner == null
                                        || winner.index < 0
                                        || winner.index >= candMatches.size()) {
                                    a.toast("测速完成：直连源响应较慢，可切换其他片源尝试");
                                    return;
                                }
                                CuratedSourceRace.Match winMatch = candMatches.get(winner.index);
                                int winLineIdx = candLineIndices.get(winner.index);
                                if (dialog != null && dialog.isShowing()) dialog.dismiss();
                                session.applier.apply(
                                        winMatch.site, winMatch.video, winLineIdx, true);
                                a.toast(
                                        "已切换至最快源："
                                                + cleanSiteDisplayName(winMatch.site.name)
                                                + " ("
                                                + winner.latencyMs
                                                + "ms)");
                            });
                });
    }

    static void showPopover(
            final MainActivity a,
            final DetailRouteSession session,
            final Cms.Site activeSite,
            final Cms.Video activeVideo,
            final int activeLineIndex,
            final LineManageHandler onManageLine) {
        if (a == null || a.isFinishing() || session == null) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final Dialog dialog = new Dialog(a, android.R.style.Theme_Translucent_NoTitleBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        // Backdrop scrim overlay — dismiss on tap outside the Ceramic bubble
        FrameLayout rootBackdrop = new FrameLayout(a);
        rootBackdrop.setTag(MobileBottomSheet.DRAWER_TAG);
        rootBackdrop.setBackgroundColor(p.isDark ? 0x80000000 : 0x5C0F172A);
        rootBackdrop.setOnClickListener(v -> dialog.dismiss());

        int screenW = Math.max(a.dp(320), a.windowWidth());
        int screenH = Math.max(a.dp(500), a.windowHeight());
        int cardW = MobileBottomSheet.boundedWidth(screenW, a.dp(16), a.dp(520));
        int maxCardH = MobileBottomSheet.computeMaxSheetHeightPx(screenH);

        // Unified Bottom-Sheet Route Drawer Card (100% consistent with MobileBottomSheet chrome)
        final LinearLayout card = a.vertical();
        card.setTag("detail-route-popover");
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(p.bgSheet);
        float topR = a.dp(28f);
        sheetBg.setCornerRadii(new float[] {topR, topR, topR, topR, 0f, 0f, 0f, 0f});
        sheetBg.setStroke(MobileTheme.hairlinePx(a), p.isDark ? 0x26FFFFFF : 0x140F172A);
        card.setBackground(sheetBg);
        UiCompat.setElevation(card, a.dp(p.isDark ? 18f : 14f));
        int botPad = Math.max(a.dp(18), a.navigationBarHeight() + a.dp(14));
        card.setPadding(a.dp(18), a.dp(10), a.dp(18), botPad);
        card.setClickable(true);
        card.setOnClickListener(v -> {}); // consume taps inside sheet

        // Top sheet drag-indicator pill
        View grabber = new View(a);
        grabber.setBackground(a.bg(p.isDark ? 0x3DFFFFFF : 0x260F172A, 999));
        LinearLayout.LayoutParams grabLp = new LinearLayout.LayoutParams(a.dp(36), a.dp(4));
        grabLp.gravity = Gravity.CENTER_HORIZONTAL;
        grabLp.bottomMargin = a.dp(12);
        card.addView(grabber, grabLp);

        // Selected state inside popover
        final String[] selectedDepotId = {session.activeDepotId()};
        final String[] selectedSiteKey = {""};
        if (activeSite != null
                && !MobileCuratedDiscovery.isCuratedSite(activeSite)
                && session.stateFor(selectedDepotId[0]).findMatchBySiteKey(activeSite.key)
                        != null) {
            selectedSiteKey[0] = activeSite.key;
        }

        // --- Header Row ---
        LinearLayout header = a.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = a.vertical();
        TextView titleTv = a.text("切换片源与线路", 17f, p.textPrimary);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleCol.addView(titleTv);

        final TextView subtitleTv = a.text("", 12f, p.textSecondary);
        subtitleTv.setTag("detail-route-status");
        subtitleTv.setSingleLine(true);
        subtitleTv.setEllipsize(TextUtils.TruncateAt.END);
        subtitleTv.setPadding(0, a.dp(2), 0, 0);
        titleCol.addView(subtitleTv);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, -2, 1f));

        // 1-tap concurrent fastest-route speed probe across matched direct-URL routes & sources
        TextView speedRaceBtn = a.text("测速优选", 12f, p.accent);
        speedRaceBtn.setTag("detail-route-speed-race");
        speedRaceBtn.setTypeface(null, Typeface.BOLD);
        speedRaceBtn.setPadding(a.dp(11), a.dp(6), a.dp(11), a.dp(6));
        speedRaceBtn.setBackground(MobileTheme.ohosDetailChipBg(a, true, 999f));
        MobileMotion.bindPress(speedRaceBtn, 0.96f);
        speedRaceBtn.setOnClickListener(
                v -> raceFastestVodSourceAndApply(a, session, selectedDepotId[0], dialog));
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-2, -2);
        srLp.rightMargin = a.dp(6);
        header.addView(speedRaceBtn, srLp);

        // Compact secondary keyword-search shortcut (never auto-triggered!)
        TextView manualSearchBtn = a.text("全源搜索", 12f, p.textPrimary);
        manualSearchBtn.setTag("detail-route-manual-search");
        manualSearchBtn.setTypeface(null, Typeface.BOLD);
        manualSearchBtn.setPadding(a.dp(11), a.dp(6), a.dp(11), a.dp(6));
        manualSearchBtn.setBackground(MobileTheme.ohosDetailChipBg(a, false, 999f));
        MobileMotion.bindPress(manualSearchBtn, 0.96f);
        manualSearchBtn.setOnClickListener(
                v -> {
                    dialog.dismiss();
                    a.crossSearch(Cms.searchTitle(session.targetVideo));
                });
        LinearLayout.LayoutParams msLp = new LinearLayout.LayoutParams(-2, -2);
        msLp.rightMargin = a.dp(8);
        header.addView(manualSearchBtn, msLp);

        FrameLayout closeBtn = new FrameLayout(a);
        closeBtn.setContentDescription("关闭");
        closeBtn.setBackground(MobileTheme.ohosDetailChipBg(a, false, 999f));
        MobileIcons.IconView closeIc =
                MobileIcons.create(a, MobileIcons.IC_CLOSE, 14f, p.textSecondary);
        closeBtn.addView(closeIc, new FrameLayout.LayoutParams(a.dp(14), a.dp(14), Gravity.CENTER));
        MobileMotion.bindPress(closeBtn, 0.96f);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeBtn, new LinearLayout.LayoutParams(a.dp(32), a.dp(32)));
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 14);

        // --- Tier 1: 子仓 (Sub-depot) ---
        TextView depotHdr = a.text("仓库", 12f, p.textSecondary);
        depotHdr.setTypeface(null, Typeface.BOLD);
        card.addView(depotHdr);
        a.gap(card, 6);

        HorizontalScrollView depotScroll = new HorizontalScrollView(a);
        depotScroll.setTag("detail-route-depots");
        depotScroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout depotRow = a.row();
        depotRow.setGravity(Gravity.CENTER_VERTICAL);
        depotScroll.addView(depotRow);
        card.addView(depotScroll, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 12);

        // --- Tier 2: 片源 (Source / Site) ---
        LinearLayout siteHdrRow = a.row();
        siteHdrRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView siteHdr = a.text("片源", 12f, p.textSecondary);
        siteHdr.setTypeface(null, Typeface.BOLD);
        siteHdrRow.addView(siteHdr, new LinearLayout.LayoutParams(0, -2, 1f));
        final TextView siteHintTv = a.text("优先展示已拉取", 11f, p.textTertiary);
        siteHdrRow.addView(siteHintTv);
        card.addView(siteHdrRow, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 6);

        HorizontalScrollView siteScroll = new HorizontalScrollView(a);
        siteScroll.setTag("detail-route-sites");
        siteScroll.setHorizontalScrollBarEnabled(false);
        final LinearLayout siteRow = a.row();
        siteRow.setGravity(Gravity.CENTER_VERTICAL);
        siteScroll.addView(siteRow);
        card.addView(siteScroll, new LinearLayout.LayoutParams(-1, -2));
        a.gap(card, 12);

        // --- Tier 3: 线路 (Lines / Routes) ---
        final TextView lineHdr = a.text("可用线路", 12f, p.textSecondary);
        lineHdr.setTypeface(null, Typeface.BOLD);
        card.addView(lineHdr);
        a.gap(card, 6);

        ScrollView lineScroll = new ScrollView(a);
        lineScroll.setTag("detail-route-lines");
        lineScroll.setVerticalScrollBarEnabled(false);
        final LinearLayout lineList = a.vertical();
        lineScroll.addView(lineList, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lsLp =
                new LinearLayout.LayoutParams(
                        -1, Math.min(a.dp(260), Math.round(maxCardH * 0.42f)));
        card.addView(lineScroll, lsLp);
        a.gap(card, 12);

        // --- Bottom Primary Action CTA (Default All-Routes Pull) ---
        final TextView primaryCta = a.text("拉取全部匹配线路", 14f, p.accentOnFill);
        primaryCta.setTag("detail-route-pull-all");
        primaryCta.setTypeface(null, Typeface.BOLD);
        primaryCta.setGravity(Gravity.CENTER);
        primaryCta.setSingleLine(true);
        primaryCta.setEllipsize(TextUtils.TruncateAt.END);
        primaryCta.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(12));
        primaryCta.setBackground(MobileTheme.ohosDetailPrimaryPlayBg(a));
        MobileMotion.bindPress(primaryCta, 0.96f);
        card.addView(primaryCta, new LinearLayout.LayoutParams(-1, a.dp(46)));

        final Runnable[] renderRef = {null};
        renderRef[0] =
                () -> {
                    if (!dialog.isShowing() || a.isFinishing()) return;
                    final DepotState st = session.stateFor(selectedDepotId[0]);
                    if (st == null) return;

                    // 0. Subtitle live telemetry
                    int matchedSrc = st.matchedSourceCount();
                    int matchedLines = st.totalMatchedLineCount();
                    if (st.configLoading) {
                        subtitleTv.setText("正在加载「" + st.option.name + "」子仓配置…");
                    } else if (st.searching) {
                        subtitleTv.setText(
                                "检索中 "
                                        + st.completedCount
                                        + "/"
                                        + st.totalCount
                                        + " · 已拉取 "
                                        + matchedSrc
                                        + " 个源 / "
                                        + matchedLines
                                        + " 条线路");
                    } else if (matchedSrc > 0) {
                        subtitleTv.setText(
                                "已拉取 " + matchedSrc + " 个可用源 · 共 " + matchedLines + " 条线路");
                    } else {
                        subtitleTv.setText(
                                "「" + st.option.name + "」共 " + st.searchableSiteCount() + " 个可搜源");
                    }

                    // 1. Render Tier 1: Sub-depots
                    depotRow.removeAllViews();
                    for (int i = 0; i < session.depots.size(); i++) {
                        final DepotOption opt = session.depots.get(i);
                        final DepotState ds = session.stateFor(opt.id);
                        boolean sel = opt.id.equals(st.option.id);
                        int hitCnt = ds == null ? 0 : ds.matchedSourceCount();
                        String label = opt.name + (hitCnt > 0 ? (" · " + hitCnt) : "");
                        TextView pill = a.text(label, 12.5f, sel ? p.accent : p.textPrimary);
                        pill.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                        pill.setSingleLine(true);
                        pill.setPadding(a.dp(12), a.dp(7), a.dp(12), a.dp(7));
                        pill.setBackground(MobileTheme.ohosDetailChipBg(a, sel, 999f));
                        MobileMotion.bindPress(pill, 0.96f);
                        pill.setOnClickListener(
                                v -> {
                                    selectedDepotId[0] = opt.id;
                                    selectedSiteKey[0] = ""; // reset to "全部源" -> pull all routes!
                                    session.startStreamingDepot(opt.id, false, false, null);
                                    renderRef[0].run();
                                });
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                        if (i > 0) lp.leftMargin = a.dp(7);
                        depotRow.addView(pill, lp);
                    }

                    // 2. Render Tier 2: Sources (All + Matched First + Remaining Searchable)
                    siteRow.removeAllViews();
                    boolean allSitesSelected = selectedSiteKey[0].isEmpty();
                    TextView allChip =
                            a.text(
                                    matchedSrc > 0 ? ("全部源 (" + matchedSrc + ")") : "全部源",
                                    12f,
                                    allSitesSelected ? p.accent : p.textPrimary);
                    allChip.setTypeface(null, allSitesSelected ? Typeface.BOLD : Typeface.NORMAL);
                    allChip.setSingleLine(true);
                    allChip.setPadding(a.dp(11), a.dp(6), a.dp(11), a.dp(6));
                    allChip.setBackground(MobileTheme.ohosDetailChipBg(a, allSitesSelected, 999f));
                    MobileMotion.bindPress(allChip, 0.96f);
                    allChip.setOnClickListener(
                            v -> {
                                selectedSiteKey[0] = "";
                                if (!st.searching && !st.finished) {
                                    session.startStreamingDepot(st.option.id, false, false, null);
                                }
                                renderRef[0].run();
                            });
                    siteRow.addView(allChip, new LinearLayout.LayoutParams(-2, -2));

                    Set<String> renderedSiteKeys = new LinkedHashSet<>();
                    List<CuratedSourceRace.Match> snapMatches;
                    List<Cms.Site> snapSites;
                    synchronized (st) {
                        snapMatches = new ArrayList<>(st.matchedSources);
                        snapSites = new ArrayList<>(st.searchableSites);
                    }
                    // Matched sources first (with emerald dot + line count)
                    for (final CuratedSourceRace.Match m : snapMatches) {
                        if (m == null || m.site == null || m.video == null) continue;
                        renderedSiteKeys.add(m.site.key);
                        boolean sel = m.site.key.equals(selectedSiteKey[0]);
                        int lCnt = m.video.lines == null ? 0 : m.video.lines.size();
                        LinearLayout chip = a.row();
                        chip.setGravity(Gravity.CENTER_VERTICAL);
                        chip.setPadding(a.dp(10), a.dp(6), a.dp(11), a.dp(6));
                        chip.setBackground(MobileTheme.ohosDetailChipBg(a, sel, 999f));

                        View dot = new View(a);
                        GradientDrawable dotBg = new GradientDrawable();
                        dotBg.setShape(GradientDrawable.OVAL);
                        dotBg.setColor(sel ? p.accent : p.success);
                        dot.setBackground(dotBg);
                        LinearLayout.LayoutParams dlp =
                                new LinearLayout.LayoutParams(a.dp(6), a.dp(6));
                        dlp.rightMargin = a.dp(5);
                        chip.addView(dot, dlp);

                        TextView tv =
                                a.text(
                                        cleanSiteDisplayName(m.site.name) + " · " + lCnt,
                                        12f,
                                        sel ? p.accent : p.textPrimary);
                        tv.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                        tv.setSingleLine(true);
                        chip.addView(tv);
                        MobileMotion.bindPress(chip, 0.94f);
                        chip.setOnClickListener(
                                v -> {
                                    selectedSiteKey[0] = m.site.key;
                                    renderRef[0].run();
                                });
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                        lp.leftMargin = a.dp(7);
                        siteRow.addView(chip, lp);
                    }
                    // Remaining searchable sites in this depot (up to 36 chips for smooth scroll)
                    int extraAdded = 0;
                    for (final Cms.Site cand : snapSites) {
                        if (cand == null || renderedSiteKeys.contains(cand.key)) continue;
                        if (++extraAdded > 36) break;
                        boolean sel = cand.key.equals(selectedSiteKey[0]);
                        Integer stCode = st.siteStatus.get(cand.key);
                        boolean loading = stCode != null && stCode == SITE_LOADING;
                        boolean empty = stCode != null && stCode == SITE_EMPTY;
                        String lbl =
                                cleanSiteDisplayName(cand.name)
                                        + (loading ? "…" : (empty ? " (无)" : ""));
                        TextView tv =
                                a.text(
                                        lbl,
                                        12f,
                                        sel
                                                ? p.accent
                                                : (empty
                                                        ? p.textTertiary
                                                        : MobileTheme.ceramicControlSubInk(p)));
                        tv.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                        tv.setSingleLine(true);
                        tv.setPadding(a.dp(11), a.dp(6), a.dp(11), a.dp(6));
                        tv.setBackground(MobileTheme.ceramicChipBg(a, sel, 999f));
                        MobileMotion.bindPress(tv, 0.94f);
                        tv.setOnClickListener(
                                v -> {
                                    selectedSiteKey[0] = cand.key;
                                    // Selecting a source without a line pulls ALL its routes
                                    // immediately
                                    session.probeSingleSourceAllRoutes(st.option.id, cand, false);
                                    renderRef[0].run();
                                });
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                        lp.leftMargin = a.dp(7);
                        siteRow.addView(tv, lp);
                    }

                    // 3. Render Tier 3: Lines / Routes
                    lineList.removeAllViews();
                    if (allSitesSelected) {
                        lineHdr.setText(
                                matchedLines > 0
                                        ? ("已拉取匹配线路（" + matchedLines + " 条 · 点选直切）")
                                        : "可用线路");
                        if (snapMatches.isEmpty()) {
                            String msg =
                                    st.configLoading
                                            ? "正在加载子仓配置，随后自动拉取全部匹配线路…"
                                            : (st.searching
                                                    ? "正在并发拉取「"
                                                            + st.option.name
                                                            + "」各片源线路 ("
                                                            + st.completedCount
                                                            + "/"
                                                            + st.totalCount
                                                            + ")…"
                                                    : "当前子仓暂未匹配到《"
                                                            + session.targetVideo.title
                                                            + "》，可切换上方子仓或点击下方重新拉取");
                            TextView emptyTv =
                                    a.text(msg, 12.5f, MobileTheme.ceramicControlSubInk(p));
                            emptyTv.setGravity(Gravity.CENTER);
                            emptyTv.setPadding(a.dp(12), a.dp(24), a.dp(12), a.dp(24));
                            lineList.addView(emptyTv, new LinearLayout.LayoutParams(-1, -2));
                        } else {
                            for (final CuratedSourceRace.Match m : snapMatches) {
                                if (m == null
                                        || m.site == null
                                        || m.video == null
                                        || m.video.lines == null) continue;
                                String sLabel = cleanSiteDisplayName(m.site.name);
                                for (int li = 0; li < m.video.lines.size(); li++) {
                                    final int lineIdx = li;
                                    final Cms.Line ln = m.video.lines.get(li);
                                    boolean isCur =
                                            activeSite != null
                                                    && Objects.equals(activeSite.key, m.site.key)
                                                    && activeVideo != null
                                                    && li == activeLineIndex;
                                    addRouteOptionRow(
                                            a,
                                            p,
                                            lineList,
                                            sLabel + " · " + ln.name,
                                            ln.episodes.size() + " 集",
                                            isCur,
                                            () -> {
                                                dialog.dismiss();
                                                session.hasPresentedPlayable = true;
                                                session.applier.apply(
                                                        m.site, m.video, lineIdx, true);
                                            },
                                            onManageLine == null
                                                    ? null
                                                    : () -> {
                                                        dialog.dismiss();
                                                        onManageLine.onManageLine(
                                                                m.site, m.video, ln);
                                                    });
                                }
                            }
                        }
                    } else {
                        final CuratedSourceRace.Match chosenMatch =
                                st.findMatchBySiteKey(selectedSiteKey[0]);
                        Cms.Site chosenSite = chosenMatch != null ? chosenMatch.site : null;
                        if (chosenSite == null) {
                            for (Cms.Site c : snapSites) {
                                if (c != null && selectedSiteKey[0].equals(c.key)) {
                                    chosenSite = c;
                                    break;
                                }
                            }
                        }
                        final Cms.Site finalChosenSite = chosenSite;
                        String chosenName =
                                chosenSite != null ? cleanSiteDisplayName(chosenSite.name) : "已选源";
                        lineHdr.setText("「" + chosenName + "」的可用线路");

                        if (chosenMatch != null
                                && chosenMatch.video != null
                                && chosenMatch.video.lines != null
                                && !chosenMatch.video.lines.isEmpty()) {
                            for (int li = 0; li < chosenMatch.video.lines.size(); li++) {
                                final int lineIdx = li;
                                final Cms.Line ln = chosenMatch.video.lines.get(li);
                                boolean isCur =
                                        activeSite != null
                                                && Objects.equals(
                                                        activeSite.key, chosenMatch.site.key)
                                                && li == activeLineIndex;
                                addRouteOptionRow(
                                        a,
                                        p,
                                        lineList,
                                        ln.name,
                                        ln.episodes.size() + " 集",
                                        isCur,
                                        () -> {
                                            dialog.dismiss();
                                            session.hasPresentedPlayable = true;
                                            session.applier.apply(
                                                    chosenMatch.site,
                                                    chosenMatch.video,
                                                    lineIdx,
                                                    true);
                                        },
                                        onManageLine == null
                                                ? null
                                                : () -> {
                                                    dialog.dismiss();
                                                    onManageLine.onManageLine(
                                                            chosenMatch.site,
                                                            chosenMatch.video,
                                                            ln);
                                                });
                            }
                        } else {
                            Integer code = st.siteStatus.get(selectedSiteKey[0]);
                            boolean isLoading = code != null && code == SITE_LOADING;
                            String msg =
                                    isLoading
                                            ? "正在拉取「" + chosenName + "」的全部匹配线路…"
                                            : "「"
                                                    + chosenName
                                                    + "」暂未匹配到《"
                                                    + session.targetVideo.title
                                                    + "》的播放线路";
                            TextView statusRow =
                                    a.text(msg, 12.5f, MobileTheme.ceramicControlSubInk(p));
                            statusRow.setGravity(Gravity.CENTER);
                            statusRow.setPadding(a.dp(12), a.dp(24), a.dp(12), a.dp(24));
                            lineList.addView(statusRow, new LinearLayout.LayoutParams(-1, -2));
                        }

                        // Update bottom CTA for selected source (default pull ALL routes of this
                        // source)
                        primaryCta.setText(
                                chosenMatch != null
                                        ? ("使用「"
                                                + chosenName
                                                + "」全部 "
                                                + chosenMatch.video.lines.size()
                                                + " 条线路")
                                        : ("拉取「" + chosenName + "」全部线路"));
                        primaryCta.setOnClickListener(
                                v -> {
                                    dialog.dismiss();
                                    if (chosenMatch != null) {
                                        session.hasPresentedPlayable = true;
                                        session.applier.apply(
                                                chosenMatch.site, chosenMatch.video, -1, true);
                                    } else if (finalChosenSite != null) {
                                        a.toast("正在拉取「" + chosenName + "」全部线路…");
                                        session.probeSingleSourceAllRoutes(
                                                st.option.id, finalChosenSite, true);
                                    }
                                });
                        return;
                    }

                    // Bottom CTA when a sub-depot is selected without a specific source/line
                    if (!snapMatches.isEmpty()) {
                        CuratedSourceRace.Match preferred = null;
                        for (CuratedSourceRace.Match cand : snapMatches) {
                            if (cand != null
                                    && isPlayableWithoutUnconfiguredNetdisk(
                                            a, cand.site, cand.video)) {
                                preferred = cand;
                                break;
                            }
                        }
                        final CuratedSourceRace.Match best =
                                preferred != null ? preferred : snapMatches.get(0);
                        primaryCta.setText(
                                "应用「" + st.option.name + "」匹配线路（共 " + matchedLines + " 条）");
                        primaryCta.setOnClickListener(
                                v -> {
                                    dialog.dismiss();
                                    session.hasPresentedPlayable = true;
                                    session.applier.apply(best.site, best.video, -1, true);
                                    if (!st.finished && !st.searching) {
                                        session.startStreamingDepot(
                                                st.option.id, false, false, null);
                                    }
                                });
                    } else {
                        primaryCta.setText("拉取「" + st.option.name + "」全部匹配线路");
                        primaryCta.setOnClickListener(
                                v -> {
                                    dialog.dismiss();
                                    a.toast("正在拉取「" + st.option.name + "」全部匹配线路…");
                                    synchronized (st) {
                                        st.finished = false;
                                        st.siteStatus.clear();
                                    }
                                    session.startStreamingDepot(
                                            st.option.id, true, true, false, null);
                                });
                    }
                };

        final Runnable listener = () -> a.ui.post(renderRef[0]);
        session.uiListeners.add(listener);
        dialog.setOnDismissListener(d -> session.uiListeners.remove(listener));

        // Kick off streaming for the selected depot if it hasn't started yet
        DepotState initState = session.stateFor(selectedDepotId[0]);
        if (initState != null && !initState.searching && !initState.finished) {
            session.startStreamingDepot(initState.option.id, false, false, null);
        }

        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        rootBackdrop.addView(card, cardLp);

        dialog.setContentView(
                rootBackdrop,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT);
            w.getDecorView().setTag(MobileBottomSheet.DRAWER_TAG);
            w.getDecorView().setPadding(0, 0, 0, 0);
        }

        dialog.show();
        renderRef[0].run();

        // Unified MobileBottomSheet slide-up entrance motion (honors reduced motion)
        if (!MobileMotion.isReduced(a)) {
            rootBackdrop.setAlpha(0f);
            card.setAlpha(0f);
            card.setTranslationY(a.dp(56));
            rootBackdrop
                    .animate()
                    .alpha(1f)
                    .setDuration(200L)
                    .setInterpolator(MotionTokens.createStandardInterpolator())
                    .start();
            card.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(280L)
                    .setInterpolator(MotionTokens.createDecelerateInterpolator())
                    .start();
        }
    }

    private static void addRouteOptionRow(
            MainActivity a,
            MobileTheme.Palette p,
            LinearLayout parent,
            String title,
            String epBadge,
            boolean active,
            Runnable onSelect,
            Runnable onManage) {
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(12), a.dp(10), a.dp(10), a.dp(10));
        row.setBackground(MobileTheme.ohosDetailChipBg(a, active, 14f));
        MobileMotion.bindPress(row, 0.98f);

        View dot = new View(a);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(active ? p.accent : MobileTheme.withAlpha(p.textTertiary, 0x80));
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(a.dp(7), a.dp(7));
        dlp.rightMargin = a.dp(9);
        row.addView(dot, dlp);

        TextView nameTv = a.text(title, 13.5f, active ? p.accent : p.textPrimary);
        nameTv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(nameTv, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView epTv = a.text(epBadge, 11.5f, active ? p.accent : p.textSecondary);
        epTv.setPadding(a.dp(6), 0, a.dp(4), 0);
        row.addView(epTv);

        if (active) {
            TextView curTag = a.text("当前", 10.5f, p.accentOnFill);
            curTag.setTypeface(null, Typeface.BOLD);
            curTag.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2));
            curTag.setBackground(MobileTheme.accentPillBg(a, 999f));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
            clp.leftMargin = a.dp(4);
            row.addView(curTag, clp);
        }

        if (onManage != null) {
            TextView manageTv = a.text("管理", 11f, MobileTheme.ceramicControlSubInk(p));
            manageTv.setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4));
            manageTv.setBackground(MobileTheme.pillBg(a, false, 999));
            manageTv.setOnClickListener(v -> onManage.run());
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
            mlp.leftMargin = a.dp(6);
            row.addView(manageTv, mlp);
        }

        row.setOnClickListener(v -> onSelect.run());
        if (onManage != null) {
            row.setOnLongClickListener(
                    v -> {
                        onManage.run();
                        return true;
                    });
        }
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.bottomMargin = a.dp(7);
        parent.addView(row, rlp);
    }

    static String cleanSiteDisplayName(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("[") && s.contains("] ")) {
            int idx = s.indexOf("] ");
            if (idx > 0 && idx + 2 < s.length()) {
                return s.substring(idx + 2).trim();
            }
        }
        return s;
    }
}
