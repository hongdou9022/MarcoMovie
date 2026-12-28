package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-JVM helpers for pan-search / cloud-drive search sites (盘搜 / 剧搜 / 聚搜 / 网盘搜索) on
 * Android Mobile: site detection, search-only placeholder classification, ranked {@code push_agent}
 * discovery, bounded share-link expansion in detail & playback, Guard class-name fallback, and
 * folder cycle protection.
 */
final class PanSearchSupport {
    static final int MAX_SHARE_TARGETS_PER_DETAIL = 3;
    static final int MAX_PUSH_HOPS = 2;
    static final int MAX_FOLDER_DEPTH = 8;

    private static final String[] HOT_SEARCH_SUGGESTIONS = {
        "庆余年", "流浪地球", "沙丘", "三体", "唐朝诡事录", "繁花"
    };

    private static final String[] PAN_SEARCH_API_TOKENS = {
        "pansou",
        "pansearch",
        "panyq",
        "ypanso",
        "bpanso",
        "kkss",
        "uuss",
        "s_zps",
        "soai",
        "psfish",
        "psdju",
        "mipan",
        "misou",
        "qupanso",
        "funletu",
        "quarkpanso",
        "hunhepan",
        "eighteight",
        "miaosou",
        "pikaso",
        "qianfan",
        "yunso",
        "yunpanone",
        "tianyisou",
        "tianyiso",
        "yingso",
        "yiso",
        "upyun",
        "xiaozhitiao",
        "zhitiao",
        "csp_paper",
        "gitcafe",
        "tgyunpan",
        "tgsou",
        "dapanso",
        "jiansou",
        "csp_jso",
        "tiu6",
        "wanpan.php",
        "aipanso",
        "qimiao",
        "cilixiong",
        "seedhub",
        "juju"
    };

    private static final String[] PAN_SEARCH_NAME_TOKENS = {
        "盘搜", "盤搜", "搜盘", "聚剧", "四盘", "三盘", "双盘", "剧搜", "劇搜", "聚搜", "聚盘搜", "云搜", "雲搜", "易搜", "抠搜",
        "优汐搜", "夸搜", "米搜", "秒搜", "影搜", "趣盘搜", "趣盤搜", "爱盘搜", "愛盤搜", "大盘搜", "皮卡搜", "简搜", "觅盘", "盘友圈",
        "纸条", "小纸条", "网盘搜索", "網盤搜索", "夸克搜索", "阿里搜索", "迅雷搜索", "全盘┃综合", "全盘|综合", "盘搜┃综合", "爱盘┃综合",
        "九七┃综合", "盘她┃夸父", "盘他┃嘟嘟", "抠抠┃搜搜", "优汐┃搜搜", "tg搜索", "tg频道搜索", "tg群组搜索"
    };

    private static final String[] PLACEHOLDER_FAILURE_MARKERS = {
        "网盘解析失败", "網盤解析失敗", "未解析到可播放媒体文件", "未解析到可播放媒體文件", "无效线路", "無效線路", "解析失败", "分享已失效"
    };

    interface SiteAvailabilityChecker {
        boolean isAvailable(Cms.Config config, Cms.Site site);
    }

    interface DetailFetcher {
        String fetchDetail(Cms.Site pushSite, String target) throws Exception;
    }

    static final class PushExpansionResult {
        final boolean expanded;
        final Cms.Site pushSite;
        final List<Cms.Line> lines;
        final Cms.Video firstPushVideo;

        PushExpansionResult(
                boolean expanded,
                Cms.Site pushSite,
                List<Cms.Line> lines,
                Cms.Video firstPushVideo) {
            this.expanded = expanded;
            this.pushSite = pushSite;
            this.lines = lines == null ? Collections.emptyList() : lines;
            this.firstPushVideo = firstPushVideo;
        }
    }

    static final class PushLineCandidate {
        final Cms.Line line;
        final Cms.Episode episode;
        final String flag;

        PushLineCandidate(Cms.Line line, Cms.Episode episode) {
            this.line = line;
            this.episode = episode;
            this.flag = line != null ? line.rawName() : "";
        }
    }

    private PanSearchSupport() {}

    static String[] defaultSearchSuggestions() {
        return HOT_SEARCH_SUGGESTIONS.clone();
    }

    /**
     * Recognizes dedicated cloud-drive / pan-search sources (盘搜 / 剧搜 / 聚搜 / 网盘搜索) without
     * ever matching Config Center sites.
     */
    static boolean isPanSearchSite(Cms.Site site) {
        if (site == null) return false;
        String api = site.api == null ? "" : site.api.trim().toLowerCase(Locale.ROOT);
        String key = site.key == null ? "" : site.key.trim().toLowerCase(Locale.ROOT);
        String name = site.name == null ? "" : site.name.trim().toLowerCase(Locale.ROOT);
        String normName = name.replaceAll("[\\s┃|丨｜·•\\-_/\\\\]+", "");
        if (api.contains("config")
                || api.contains("mydrive")
                || api.contains("setting")
                || key.contains("config")
                || key.contains("mydrive")
                || normName.contains("配置中心")
                || normName.contains("设置中心")
                || normName.contains("网盘配置")
                || normName.contains("云盘配置")) {
            return false;
        }
        for (String tok : PAN_SEARCH_API_TOKENS) {
            if (api.contains(tok) || key.contains(tok)) return true;
        }
        if (key.equals("jso")
                || key.endsWith("_jso")
                || key.equals("paper")
                || key.endsWith("_paper")) {
            return true;
        }
        for (String tok : PAN_SEARCH_NAME_TOKENS) {
            if (name.contains(tok) || normName.contains(tok.replaceAll("[\\s┃|丨｜]+", ""))) {
                return true;
            }
        }
        return false;
    }

    static boolean isSearchOnlyPlaceholderCategory(Cms.Category cat) {
        if (cat == null) return false;
        String id = cat.id == null ? "" : cat.id.trim().toLowerCase(Locale.ROOT);
        String name = cat.name == null ? "" : cat.name.trim().toLowerCase(Locale.ROOT);
        if (id.equals("jarsearch") || id.equals("cat:hot") || id.equals("search")) return true;
        return name.contains("仅支持搜索")
                || name.contains("僅支持搜索")
                || name.contains("网盘搜索源")
                || name.contains("網盤搜索源")
                || name.contains("盘搜自定义")
                || name.contains("盤搜自定義")
                || name.equals("搜索")
                || name.equals("热门搜索")
                || name.equals("熱門搜索");
    }

    static boolean areAllPlaceholderCategories(List<Cms.Category> categories) {
        if (categories == null || categories.isEmpty()) return true;
        for (Cms.Category c : categories) {
            if (!isSearchOnlyPlaceholderCategory(c)) return false;
        }
        return true;
    }

    /**
     * Returns true when a site loaded zero home videos and should present an interactive in-site
     * search workbench instead of a dead "暂无内容" message.
     */
    static boolean isSearchOnlyEmptyState(
            Cms.Site site, List<Cms.Category> categories, List<Cms.Video> videos) {
        if (site == null || !site.searchable) return false;
        if (SourceController.isConfigOrNetdiskSite(site)) return false;
        if (videos != null && !videos.isEmpty()) return false;
        if (isPanSearchSite(site)) return true;
        return categories != null
                && !categories.isEmpty()
                && areAllPlaceholderCategories(categories);
    }

    /**
     * Ordered spider class candidates handling repos whose site {@code api} omits or adds the
     * {@code Guard} suffix relative to the bundled DEX (e.g. {@code csp_KkSs} vs {@code KkSsGuard}).
     */
    static List<String> resolveSpiderClassNameCandidates(String api) {
        if (api == null) return Collections.emptyList();
        String trimmed = api.trim();
        if (!trimmed.startsWith("csp_") || trimmed.length() <= 4) {
            return Collections.emptyList();
        }
        String suffix = trimmed.substring(4);
        String primary = "com.github.catvod.spider." + suffix;
        List<String> out = new ArrayList<>(2);
        out.add(primary);
        if (suffix.endsWith("Guard") && suffix.length() > 5) {
            out.add("com.github.catvod.spider." + suffix.substring(0, suffix.length() - 5));
        } else if (!suffix.endsWith("Guard")) {
            out.add(primary + "Guard");
        }
        return out;
    }

    /**
     * Scores a candidate site for {@code push_agent} resolution. Higher score wins; {@code <= 0}
     * means not a push resolver (explicitly excludes {@code csp_PushShare} / share-only sites).
     */
    static int scorePushSite(Cms.Site site) {
        if (site == null) return 0;
        String key = site.key == null ? "" : site.key.trim().toLowerCase(Locale.ROOT);
        String api = site.api == null ? "" : site.api.trim().toLowerCase(Locale.ROOT);
        if (api.isEmpty() && key.isEmpty()) return 0;
        if (api.contains("pushshare")
                || api.contains("pushbox")
                || api.contains("pushlive")
                || key.contains("pushshare")) {
            return 0;
        }
        if ("push_agent".equals(key)) return 100;
        if ("csp_push".equals(api)
                || "csp_pushguard".equals(api)
                || "csp_pushamns".equals(api)
                || "csp_pushagent".equals(api)
                || "push_agent".equals(api)) {
            return 90;
        }
        if (api.startsWith("csp_push") && !api.contains("share") && !api.contains("live")) {
            return 75;
        }
        if (api.contains("push")
                && !api.contains("share")
                && !api.contains("live")
                && !key.contains("share")) {
            return 50;
        }
        return 0;
    }

    static Cms.Site findBestPushSiteInList(
            Cms.Config cfg, List<Cms.Site> sites, SiteAvailabilityChecker checker) {
        if (sites == null || sites.isEmpty()) return null;
        Cms.Site best = null;
        int bestScore = 0;
        for (Cms.Site site : sites) {
            int score = scorePushSite(site);
            if (score <= bestScore) continue;
            if (checker != null && !checker.isAvailable(cfg, site)) continue;
            best = site;
            bestScore = score;
            if (bestScore >= 100) break;
        }
        return best;
    }

    static Cms.Site findPushSite(MainActivity a, Cms.Site contextSite) {
        if (a == null) return null;
        SiteAvailabilityChecker checker = (cfg, site) -> SourceController.available(a, cfg, site);
        if (a.config != null && a.config.sites != null) {
            Cms.Site primary = findBestPushSiteInList(a.config, a.config.sites, checker);
            if (primary != null) return primary;
        }
        if (contextSite != null
                && contextSite.ownerConfig != null
                && contextSite.ownerConfig != a.config
                && contextSite.ownerConfig.sites != null) {
            int depotIdx = 0;
            if (contextSite.key != null
                    && contextSite.key.length() > 3
                    && contextSite.key.charAt(0) == 'd') {
                int colon = contextSite.key.indexOf(':');
                if (colon > 1) {
                    try {
                        depotIdx =
                                Math.max(0, Integer.parseInt(contextSite.key.substring(1, colon)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            Cms.Site raw =
                    findBestPushSiteInList(
                            contextSite.ownerConfig, contextSite.ownerConfig.sites, checker);
            if (raw != null) {
                Cms.Site cloned =
                        MobileSearchPage.cloneDepotSite(raw, depotIdx, "", contextSite.ownerConfig);
                if (SourceController.available(a, a.config, cloned)) {
                    return cloned;
                }
            }
        }
        return null;
    }

    static String stripPushScheme(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.regionMatches(true, 0, "push://", 0, 7)) {
            return t.substring(7).trim();
        }
        return t;
    }

    static boolean isPushUrl(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        return t.regionMatches(true, 0, "push://", 0, 7) && t.length() > 7;
    }

    static boolean isShareOrPushTarget(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        if (t.isEmpty()) return false;
        if (isPushUrl(t)) return !stripPushScheme(t).isEmpty();
        return Cms.isNetdiskSharePage(t);
    }

    static boolean isPlaceholderFailureEpisode(Cms.Line line, Cms.Episode ep) {
        if (ep == null) return true;
        String url = ep.url == null ? "" : ep.url.trim().toLowerCase(Locale.ROOT);
        String epName = ep.name == null ? "" : ep.name.trim().toLowerCase(Locale.ROOT);
        String lineName =
                line == null || line.name == null ? "" : line.name.trim().toLowerCase(Locale.ROOT);
        if (url.isEmpty()
                || url.equals("https://127.0.0.1/")
                || url.equals("http://127.0.0.1/")
                || url.equals("https://127.0.0.1")
                || url.equals("http://127.0.0.1")) {
            return true;
        }
        for (String marker : PLACEHOLDER_FAILURE_MARKERS) {
            if (lineName.contains(marker) || epName.contains(marker)) return true;
        }
        return false;
    }

    static boolean isPlaceholderFailureDetail(Cms.Video video) {
        if (video == null || video.lines.isEmpty()) return true;
        boolean sawEpisode = false;
        for (Cms.Line line : video.lines) {
            if (line == null || line.episodes.isEmpty()) continue;
            for (Cms.Episode ep : line.episodes) {
                sawEpisode = true;
                if (!isPlaceholderFailureEpisode(line, ep)) return false;
            }
        }
        return !sawEpisode || true;
    }

    /**
     * Extracts bounded deduplicated cloud-share / {@code push://} targets that should be expanded
     * via {@code push_agent} during detail loading so multi-episode shares present real lines and
     * full episode lists.
     */
    static List<String> extractExpandableShareTargets(Cms.Video video, String requestedVodId) {
        LinkedHashSet<String> targets = new LinkedHashSet<>();
        if (video != null && !video.lines.isEmpty()) {
            boolean hasNonSharePlayable = false;
            boolean hasAnyEpisode = false;
            for (Cms.Line line : video.lines) {
                if (line == null || line.episodes.isEmpty()) continue;
                for (Cms.Episode ep : line.episodes) {
                    if (ep == null) continue;
                    if (isPlaceholderFailureEpisode(line, ep)) continue;
                    hasAnyEpisode = true;
                    String url = ep.url == null ? "" : ep.url.trim();
                    if (isShareOrPushTarget(url)) {
                        String clean = stripPushScheme(url);
                        if (!clean.isEmpty() && targets.size() < MAX_SHARE_TARGETS_PER_DETAIL) {
                            targets.add(clean);
                        }
                    } else if (!url.startsWith(MobileShareReader.PREFIX)) {
                        hasNonSharePlayable = true;
                    }
                }
            }
            if (hasAnyEpisode && !hasNonSharePlayable && !targets.isEmpty()) {
                return new ArrayList<>(targets);
            }
        }
        if (isPlaceholderFailureDetail(video) && isShareOrPushTarget(requestedVodId)) {
            String clean = stripPushScheme(requestedVodId);
            if (!clean.isEmpty()) {
                targets.add(clean);
                return new ArrayList<>(targets);
            }
        }
        return Collections.emptyList();
    }

    static boolean isSameSite(Cms.Site a, Cms.Site b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.key != null && !a.key.isEmpty() && a.key.equals(b.key);
    }

    /**
     * Expands cloud-share / {@code push://} targets through {@code pushSite} with cycle detection
     * and bounded recursion depth, stamping {@link Cms.Line#playbackSite} on expanded lines.
     */
    static PushExpansionResult expandTargetsViaPush(
            Cms.Site sourceSite, Cms.Site pushSite, List<String> targets, DetailFetcher fetcher) {
        if (pushSite == null
                || fetcher == null
                || targets == null
                || targets.isEmpty()
                || isSameSite(sourceSite, pushSite)) {
            return new PushExpansionResult(false, pushSite, Collections.emptyList(), null);
        }
        List<Cms.Line> merged = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>();
        Cms.Video firstVideo = null;
        for (String target : targets) {
            if (merged.size() >= 16) break;
            firstVideo =
                    expandSingleTargetRecursive(
                            pushSite, target, 0, visited, fetcher, merged, firstVideo);
        }
        return new PushExpansionResult(!merged.isEmpty(), pushSite, merged, firstVideo);
    }

    private static Cms.Video expandSingleTargetRecursive(
            Cms.Site pushSite,
            String rawTarget,
            int depth,
            Set<String> visited,
            DetailFetcher fetcher,
            List<Cms.Line> outLines,
            Cms.Video firstVideo) {
        if (depth >= MAX_PUSH_HOPS || rawTarget == null) return firstVideo;
        String cleanTarget = stripPushScheme(rawTarget);
        if (cleanTarget.isEmpty() || !visited.add(cleanTarget)) return firstVideo;
        try {
            String raw = fetcher.fetchDetail(pushSite, cleanTarget);
            if (raw == null || raw.trim().isEmpty()) return firstVideo;
            Cms.Listing listing = Cms.listing(raw);
            if (listing.videos.isEmpty()) return firstVideo;
            Cms.Video pv = listing.videos.get(0);
            if (pv == null || pv.lines.isEmpty()) return firstVideo;
            if (firstVideo == null) firstVideo = pv;
            for (Cms.Line line : pv.lines) {
                if (line == null || line.episodes.isEmpty()) continue;
                List<Cms.Episode> usableEps = new ArrayList<>();
                List<String> nestedTargets = new ArrayList<>();
                for (Cms.Episode ep : line.episodes) {
                    if (isPlaceholderFailureEpisode(line, ep)) continue;
                    String u = ep.url == null ? "" : ep.url.trim();
                    if (isShareOrPushTarget(u)) {
                        if (depth + 1 < MAX_PUSH_HOPS) {
                            String nested = stripPushScheme(u);
                            if (!nested.isEmpty() && !visited.contains(nested)) {
                                nestedTargets.add(nested);
                            }
                        }
                    } else if (!u.isEmpty()) {
                        usableEps.add(ep);
                    }
                }
                if (!usableEps.isEmpty()) {
                    Cms.Line copy = new Cms.Line();
                    copy.name = line.name;
                    copy.rawName = line.rawName();
                    copy.lineId = line.lineId();
                    copy.playbackSite = pushSite;
                    copy.episodes.addAll(usableEps);
                    outLines.add(copy);
                } else if (!nestedTargets.isEmpty()) {
                    for (String nested : nestedTargets) {
                        if (outLines.size() >= 16) break;
                        firstVideo =
                                expandSingleTargetRecursive(
                                        pushSite,
                                        nested,
                                        depth + 1,
                                        visited,
                                        fetcher,
                                        outLines,
                                        firstVideo);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return firstVideo;
    }

    /**
     * Merges expanded push lines into {@code video} while preserving source metadata. When
     * {@code video} was null (source detail failed for a raw share {@code vod_id}), synthesizes a
     * playable {@link Cms.Video} from {@code expansion.firstPushVideo}.
     */
    static Cms.Video applyPushExpansion(
            Cms.Video original, String requestedVodId, PushExpansionResult expansion) {
        if (expansion == null || !expansion.expanded || expansion.lines.isEmpty()) {
            return original;
        }
        Cms.Video out = original;
        if (out == null) {
            out = expansion.firstPushVideo != null ? expansion.firstPushVideo : new Cms.Video();
            if (out.id == null || out.id.trim().isEmpty()) {
                out.id = requestedVodId == null ? "" : requestedVodId.trim();
            }
            if (out.title == null || out.title.trim().isEmpty()) {
                out.title = Cms.PLACEHOLDER_TITLE;
            }
        } else if (expansion.firstPushVideo != null) {
            Cms.Video pv = expansion.firstPushVideo;
            if ((out.title == null
                            || out.title.trim().isEmpty()
                            || Cms.PLACEHOLDER_TITLE.equals(out.title))
                    && pv.title != null
                    && !pv.title.trim().isEmpty()) {
                out.title = pv.title;
            }
            if ((out.poster == null || out.poster.trim().isEmpty())
                    && pv.poster != null
                    && !pv.poster.trim().isEmpty()) {
                out.poster = pv.poster;
            }
            if ((out.description == null || out.description.trim().isEmpty())
                    && pv.description != null
                    && !pv.description.trim().isEmpty()) {
                out.description = pv.description;
            }
        }
        // The managed hub can already have expanded one or more native shares.
        List<Cms.Line> nativeLines = new ArrayList<>();
        if (original != null) {
            for (Cms.Line line : original.lines) {
                if (line == null || line.episodes.isEmpty()) continue;
                boolean nativeOnly = true;
                for (Cms.Episode episode : line.episodes) {
                    if (episode == null
                            || episode.url == null
                            || !episode.url.startsWith(MobileShareReader.PREFIX)) {
                        nativeOnly = false;
                        break;
                    }
                }
                if (nativeOnly) nativeLines.add(line);
            }
        }
        out.lines.clear();
        out.lines.addAll(nativeLines);
        out.lines.addAll(expansion.lines);
        return out;
    }

    /**
     * Builds ordered playback candidates from a {@code push_agent} detail listing, skipping broken
     * placeholder lines and matching the requested episode index when present.
     */
    static List<PushLineCandidate> selectPushLineCandidates(
            List<Cms.Line> lines, int preferredEpisodeIndex) {
        if (lines == null || lines.isEmpty()) return Collections.emptyList();
        List<PushLineCandidate> out = new ArrayList<>();
        for (Cms.Line line : lines) {
            if (line == null || line.episodes.isEmpty()) continue;
            Cms.Episode chosen = null;
            if (preferredEpisodeIndex >= 0 && preferredEpisodeIndex < line.episodes.size()) {
                Cms.Episode indexed = line.episodes.get(preferredEpisodeIndex);
                if (!isPlaceholderFailureEpisode(line, indexed)) {
                    chosen = indexed;
                }
            }
            if (chosen == null) {
                for (Cms.Episode ep : line.episodes) {
                    if (!isPlaceholderFailureEpisode(line, ep)) {
                        chosen = ep;
                        break;
                    }
                }
            }
            if (chosen != null) {
                out.add(new PushLineCandidate(line, chosen));
            }
        }
        return out;
    }

    static boolean shouldGuardFolderCycle(
            String currentFolderId, String nextFolderId, int currentDepth) {
        if (currentDepth >= MAX_FOLDER_DEPTH) return true;
        if (currentFolderId == null || nextFolderId == null) return false;
        String a = currentFolderId.trim();
        String b = nextFolderId.trim();
        return !a.isEmpty() && a.equals(b);
    }
}
