package com.pilipala.marcomovie;

import android.content.Context;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * {@link SourceEngine} implementation for fnOS built-in media service ({@code trim.media} / 飞牛影视).
 *
 * <p>Provides full catalog browsing, poster/backdrop URLs, search, multi-season TV &amp; movie
 * detail building, direct Range / STRM playback with external subtitles, and bidirectional playback
 * progress + watched-state sync via {@link Reporter}.
 */
final class FnosEngine implements SourceEngine {
    static final String CAT_CONTINUE = "__fnos_continue__";
    static final String CAT_FAVORITE = "__fnos_favorite__";
    static final String CAT_FOLDER_PREFIX = "folder:";
    private static final int PAGE_SIZE = 48;

    private static final ExecutorService REPORT_EXECUTOR =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "fnos-progress-reporter");
                        t.setDaemon(true);
                        return t;
                    });

    private final Context appContext;
    private final String siteApi;
    private final FnosAccounts.Account overrideAccount;

    FnosEngine(MainActivity activity, Cms.Site site) {
        this.appContext = activity != null ? activity.getApplicationContext() : null;
        this.siteApi = site != null && site.api != null ? site.api : "";
        this.overrideAccount = null;
    }

    /** Pure-JVM constructor for automated tests. */
    FnosEngine(FnosAccounts.Account account) {
        this.appContext = null;
        this.siteApi = account != null ? account.apiUri() : "";
        this.overrideAccount = account;
    }

    private FnosAccounts.Account requireAccount() throws IOException {
        FnosAccounts.Account acct =
                overrideAccount != null
                        ? overrideAccount
                        : FnosAccounts.getByApi(appContext, siteApi);
        if (acct == null || acct.baseUrl.isEmpty()) {
            throw new IOException("飞牛影视账号不存在或已被移除，请重新连接");
        }
        if (acct.token.isEmpty() && !acct.username.isEmpty() && !acct.password.isEmpty()) {
            String token = FnosClient.login(acct.baseUrl, acct.username, acct.password);
            acct.token = token;
            if (appContext != null) FnosAccounts.updateToken(appContext, acct.id, token);
        }
        if (acct.token.isEmpty()) {
            throw new IOException("飞牛影视登录已失效，请重新登录");
        }
        return acct;
    }

    private interface AccountCall<T> {
        T run(FnosAccounts.Account acct) throws Exception;
    }

    private <T> T withAutoRelogin(AccountCall<T> call) throws Exception {
        FnosAccounts.Account acct = requireAccount();
        try {
            return call.run(acct);
        } catch (FnosClient.AuthExpiredException expired) {
            if (!acct.username.isEmpty() && !acct.password.isEmpty()) {
                String fresh = FnosClient.login(acct.baseUrl, acct.username, acct.password);
                acct.token = fresh;
                if (appContext != null) FnosAccounts.updateToken(appContext, acct.id, fresh);
                return call.run(acct);
            }
            throw expired;
        }
    }

    @Override
    public boolean requiresExternalRuntime() {
        return false;
    }

    @Override
    public String home() throws Exception {
        return withAutoRelogin(
                acct -> {
                    List<FnosClient.MediaDb> dbs =
                            FnosClient.listMediaDbs(acct.baseUrl, acct.token);
                    JSONArray classes = new JSONArray();
                    classes.put(
                            new JSONObject().put("type_id", CAT_CONTINUE).put("type_name", "继续观看"));
                    classes.put(
                            new JSONObject().put("type_id", CAT_FAVORITE).put("type_name", "我的收藏"));
                    for (FnosClient.MediaDb db : dbs) {
                        classes.put(
                                new JSONObject()
                                        .put("type_id", db.guid)
                                        .put("type_name", db.title));
                    }
                    JSONArray list = new JSONArray();
                    List<FnosClient.MediaItem> recent =
                            FnosClient.listContinueWatching(acct.baseUrl, acct.token);
                    for (FnosClient.MediaItem item : recent) {
                        list.put(toVodCardJson(acct, item));
                    }
                    if (list.length() == 0 && !dbs.isEmpty()) {
                        FnosClient.ItemPage first =
                                FnosClient.listItems(
                                        acct.baseUrl,
                                        acct.token,
                                        dbs.get(0).guid,
                                        null,
                                        Arrays.asList("Movie", "TV", "Directory", "Video"),
                                        true,
                                        "create_time",
                                        "DESC",
                                        1,
                                        24);
                        for (FnosClient.MediaItem item : first.items) {
                            list.put(toVodCardJson(acct, item));
                        }
                    }
                    return new JSONObject().put("class", classes).put("list", list).toString();
                });
    }

    @Override
    public String homeVideos() throws Exception {
        return withAutoRelogin(
                acct -> {
                    List<FnosClient.MediaItem> items =
                            FnosClient.listContinueWatching(acct.baseUrl, acct.token);
                    JSONArray list = new JSONArray();
                    for (FnosClient.MediaItem item : items) {
                        list.put(toVodCardJson(acct, item));
                    }
                    return new JSONObject().put("list", list).toString();
                });
    }

    @Override
    public String category(String tid, int page) throws Exception {
        final int safePage = Math.max(1, page);
        return withAutoRelogin(
                acct -> {
                    JSONArray list = new JSONArray();
                    int pageCount = 1;
                    if (CAT_CONTINUE.equals(tid)) {
                        if (safePage == 1) {
                            for (FnosClient.MediaItem item :
                                    FnosClient.listContinueWatching(acct.baseUrl, acct.token)) {
                                list.put(toVodCardJson(acct, item));
                            }
                        }
                    } else if (CAT_FAVORITE.equals(tid)) {
                        List<FnosClient.MediaItem> favs =
                                FnosClient.listFavorites(
                                        acct.baseUrl, acct.token, safePage, PAGE_SIZE);
                        for (FnosClient.MediaItem item : favs) {
                            list.put(toVodCardJson(acct, item));
                        }
                        pageCount = favs.size() >= PAGE_SIZE ? safePage + 1 : safePage;
                    } else if (tid != null && tid.startsWith(CAT_FOLDER_PREFIX)) {
                        String folderGuid = tid.substring(CAT_FOLDER_PREFIX.length()).trim();
                        FnosClient.ItemPage p =
                                FnosClient.listItems(
                                        acct.baseUrl,
                                        acct.token,
                                        null,
                                        folderGuid,
                                        Arrays.asList("Movie", "TV", "Directory", "Video"),
                                        false,
                                        "sort_title",
                                        "ASC",
                                        safePage,
                                        PAGE_SIZE);
                        for (FnosClient.MediaItem item : p.items) {
                            list.put(toVodCardJson(acct, item));
                        }
                        pageCount = Math.max(1, (p.total + PAGE_SIZE - 1) / PAGE_SIZE);
                    } else {
                        FnosClient.ItemPage p =
                                FnosClient.listItems(
                                        acct.baseUrl,
                                        acct.token,
                                        tid,
                                        null,
                                        Arrays.asList("Movie", "TV", "Directory", "Video"),
                                        true,
                                        "create_time",
                                        "DESC",
                                        safePage,
                                        PAGE_SIZE);
                        for (FnosClient.MediaItem item : p.items) {
                            list.put(toVodCardJson(acct, item));
                        }
                        pageCount = Math.max(1, (p.total + PAGE_SIZE - 1) / PAGE_SIZE);
                    }
                    return new JSONObject()
                            .put("page", safePage)
                            .put("pagecount", pageCount)
                            .put("list", list)
                            .toString();
                });
    }

    @Override
    public String search(String keyword, int page) throws Exception {
        if (page > 1) return "{\"page\":1,\"pagecount\":1,\"list\":[]}";
        return withAutoRelogin(
                acct -> {
                    List<FnosClient.MediaItem> hits =
                            FnosClient.search(acct.baseUrl, acct.token, keyword);
                    JSONArray list = new JSONArray();
                    for (FnosClient.MediaItem item : hits) {
                        list.put(toVodCardJson(acct, item));
                    }
                    return new JSONObject()
                            .put("page", 1)
                            .put("pagecount", 1)
                            .put("list", list)
                            .toString();
                });
    }

    @Override
    public String detail(String id) throws Exception {
        final String targetGuid = id == null ? "" : id.trim();
        if (targetGuid.isEmpty()) return "{\"list\":[]}";
        return withAutoRelogin(
                acct -> {
                    JSONObject item = FnosClient.getItem(acct.baseUrl, acct.token, targetGuid);
                    String type = FnosClient.safeStr(item, "type");
                    String title =
                            FnosClient.firstNonEmpty(
                                    FnosClient.safeStr(item, "tv_title"),
                                    FnosClient.safeStr(item, "title"),
                                    "飞牛影视资源");
                    String poster =
                            FnosClient.firstNonEmpty(
                                    FnosClient.safeStr(item, "poster"),
                                    FnosClient.safeStr(item, "posters"),
                                    FnosClient.safeStr(item, "still_path"));
                    String backdrop =
                            FnosClient.firstNonEmpty(
                                    FnosClient.safeStr(item, "backdrops"),
                                    FnosClient.safeStr(item, "backdrop"),
                                    poster);
                    String overview = FnosClient.safeStr(item, "overview");
                    String year =
                            extractYear(
                                    FnosClient.firstNonEmpty(
                                            FnosClient.safeStr(item, "release_date"),
                                            FnosClient.safeStr(item, "air_date")));
                    String score = FnosClient.safeStr(item, "vote_average");
                    String parentGuid = FnosClient.safeStr(item, "parent_guid");

                    // Resolve Episode -> Season -> TV hierarchy when opening from Continue Watching
                    String tvGuid = null;
                    String directSeasonGuid = null;
                    if ("TV".equalsIgnoreCase(type)) {
                        tvGuid = targetGuid;
                    } else if ("Season".equalsIgnoreCase(type)) {
                        if (!parentGuid.isEmpty()) {
                            JSONObject parent = safeGetItem(acct, parentGuid);
                            if (parent != null
                                    && "TV".equalsIgnoreCase(FnosClient.safeStr(parent, "type"))) {
                                tvGuid = parentGuid;
                                item = parent;
                                title =
                                        FnosClient.firstNonEmpty(
                                                FnosClient.safeStr(parent, "tv_title"),
                                                FnosClient.safeStr(parent, "title"),
                                                title);
                                overview =
                                        FnosClient.firstNonEmpty(
                                                FnosClient.safeStr(parent, "overview"), overview);
                                poster =
                                        FnosClient.firstNonEmpty(
                                                FnosClient.safeStr(parent, "poster"),
                                                FnosClient.safeStr(parent, "posters"),
                                                poster);
                                backdrop =
                                        FnosClient.firstNonEmpty(
                                                FnosClient.safeStr(parent, "backdrops"), backdrop);
                            } else {
                                directSeasonGuid = targetGuid;
                            }
                        } else {
                            directSeasonGuid = targetGuid;
                        }
                    } else if ("Episode".equalsIgnoreCase(type) && !parentGuid.isEmpty()) {
                        JSONObject seasonObj = safeGetItem(acct, parentGuid);
                        if (seasonObj != null) {
                            String seasonParent = FnosClient.safeStr(seasonObj, "parent_guid");
                            if (!seasonParent.isEmpty()) {
                                JSONObject tvObj = safeGetItem(acct, seasonParent);
                                if (tvObj != null
                                        && "TV"
                                                .equalsIgnoreCase(
                                                        FnosClient.safeStr(tvObj, "type"))) {
                                    tvGuid = seasonParent;
                                    item = tvObj;
                                    title =
                                            FnosClient.firstNonEmpty(
                                                    FnosClient.safeStr(tvObj, "tv_title"),
                                                    FnosClient.safeStr(tvObj, "title"),
                                                    title);
                                    overview =
                                            FnosClient.firstNonEmpty(
                                                    FnosClient.safeStr(tvObj, "overview"),
                                                    overview);
                                    poster =
                                            FnosClient.firstNonEmpty(
                                                    FnosClient.safeStr(tvObj, "poster"),
                                                    FnosClient.safeStr(tvObj, "posters"),
                                                    poster);
                                    backdrop =
                                            FnosClient.firstNonEmpty(
                                                    FnosClient.safeStr(tvObj, "backdrops"),
                                                    backdrop);
                                } else {
                                    directSeasonGuid = parentGuid;
                                }
                            } else {
                                directSeasonGuid = parentGuid;
                            }
                        }
                    }

                    List<String> lineNames = new ArrayList<>();
                    List<String> lineUrls = new ArrayList<>();
                    String remarks = buildDetailRemarks(item);

                    if (tvGuid != null) {
                        List<FnosClient.MediaItem> seasons =
                                FnosClient.listSeasons(acct.baseUrl, acct.token, tvGuid);
                        Collections.sort(
                                seasons,
                                new Comparator<FnosClient.MediaItem>() {
                                    @Override
                                    public int compare(
                                            FnosClient.MediaItem a, FnosClient.MediaItem b) {
                                        return Integer.compare(a.seasonNumber, b.seasonNumber);
                                    }
                                });
                        int totalEps = 0;
                        for (int si = 0; si < seasons.size(); si++) {
                            FnosClient.MediaItem season = seasons.get(si);
                            List<FnosClient.MediaItem> eps =
                                    FnosClient.listEpisodes(acct.baseUrl, acct.token, season.guid);
                            if (eps.isEmpty()) continue;
                            Collections.sort(
                                    eps,
                                    new Comparator<FnosClient.MediaItem>() {
                                        @Override
                                        public int compare(
                                                FnosClient.MediaItem a, FnosClient.MediaItem b) {
                                            return Integer.compare(
                                                    a.episodeNumber, b.episodeNumber);
                                        }
                                    });
                            totalEps += eps.size();
                            String seasonLabel =
                                    season.seasonNumber > 0
                                            ? ("第 " + season.seasonNumber + " 季")
                                            : FnosClient.firstNonEmpty(
                                                    season.title, "第 " + (si + 1) + " 季");
                            lineNames.add("飞牛 · " + seasonLabel);
                            lineUrls.add(encodeEpisodes(eps));
                        }
                        if (totalEps > 0) {
                            remarks = "共 " + totalEps + " 集";
                        }
                    } else if (directSeasonGuid != null) {
                        List<FnosClient.MediaItem> eps =
                                FnosClient.listEpisodes(acct.baseUrl, acct.token, directSeasonGuid);
                        if (!eps.isEmpty()) {
                            Collections.sort(
                                    eps,
                                    new Comparator<FnosClient.MediaItem>() {
                                        @Override
                                        public int compare(
                                                FnosClient.MediaItem a, FnosClient.MediaItem b) {
                                            return Integer.compare(
                                                    a.episodeNumber, b.episodeNumber);
                                        }
                                    });
                            lineNames.add("飞牛影视");
                            lineUrls.add(encodeEpisodes(eps));
                            remarks = "共 " + eps.size() + " 集";
                        }
                    } else if ("Directory".equalsIgnoreCase(type)
                            || "Folder".equalsIgnoreCase(type)) {
                        FnosClient.ItemPage children =
                                FnosClient.listItems(
                                        acct.baseUrl,
                                        acct.token,
                                        null,
                                        targetGuid,
                                        Arrays.asList("Movie", "Video", "Episode"),
                                        false,
                                        "sort_title",
                                        "ASC",
                                        1,
                                        200);
                        if (!children.items.isEmpty()) {
                            lineNames.add("飞牛文件夹");
                            lineUrls.add(encodeEpisodes(children.items));
                            remarks = "共 " + children.items.size() + " 项";
                        }
                    }

                    if (lineNames.isEmpty()) {
                        String epLabel =
                                FnosClient.firstNonEmpty(FnosClient.safeStr(item, "title"), "正片");
                        lineNames.add("飞牛直连");
                        lineUrls.add(sanitizeEpisodePart(epLabel) + "$" + targetGuid);
                    }

                    JSONObject vod = new JSONObject();
                    vod.put("vod_id", tvGuid != null ? tvGuid : targetGuid);
                    vod.put("vod_name", title);
                    vod.put(
                            "vod_pic",
                            FnosClient.buildImageUrl(acct.baseUrl, poster, 500, acct.id));
                    if (!backdrop.isEmpty()) {
                        vod.put(
                                "vod_backdrop",
                                FnosClient.buildImageUrl(acct.baseUrl, backdrop, 1280, acct.id));
                    }
                    vod.put("vod_year", year);
                    vod.put("vod_remarks", remarks);
                    vod.put("vod_content", overview);
                    vod.put("vod_play_from", joinWith(lineNames, "$$$"));
                    vod.put("vod_play_url", joinWith(lineUrls, "$$$"));
                    String area = joinJsonArray(item.optJSONArray("production_countries"), " / ");
                    if (!area.isEmpty()) vod.put("vod_area", area);
                    double parsedRating = parseDoubleSafe(score);
                    if (parsedRating >= 1.0 && parsedRating <= 10.0) {
                        vod.put("vod_douban_score", String.format(Locale.US, "%.1f", parsedRating));
                    }
                    return new JSONObject().put("list", new JSONArray().put(vod)).toString();
                });
    }

    @Override
    public String player(String flag, String episodeGuid) throws Exception {
        final String target = episodeGuid == null ? "" : episodeGuid.trim();
        if (target.isEmpty()) throw new IOException("飞牛影视播放标识为空");
        return withAutoRelogin(
                acct -> {
                    FnosClient.PlayInfo info =
                            FnosClient.getPlayInfo(acct.baseUrl, acct.token, target);
                    String mediaGuid = info.mediaGuid;
                    if (mediaGuid.isEmpty()) {
                        throw new IOException("飞牛影视未返回可播放的媒体流标识");
                    }
                    FnosClient.StreamMeta stream =
                            FnosClient.getStream(
                                    acct.baseUrl, acct.token, mediaGuid, acct.username);

                    String playUrl;
                    JSONObject headersJson = new JSONObject();
                    boolean useDirectRange = stream.directLinkUrl.isEmpty();
                    if (!useDirectRange) {
                        playUrl = stream.directLinkUrl;
                        if (!stream.cookieHeader.isEmpty()) {
                            headersJson.put("Cookie", stream.cookieHeader);
                        }
                        headersJson.put("User-Agent", Cms.USER_AGENT);
                    } else {
                        playUrl = FnosClient.buildStreamRangeUrl(acct.baseUrl, mediaGuid);
                        String rangePath = "/v/api/v1/media/range/" + mediaGuid;
                        Map<String, String> signed =
                                FnosClient.buildSignedHeaders(acct.token, rangePath, "", null);
                        for (Map.Entry<String, String> e : signed.entrySet()) {
                            headersJson.put(e.getKey(), e.getValue());
                        }
                    }

                    long durationSec =
                            stream.durationSeconds > 0L
                                    ? stream.durationSeconds
                                    : info.durationSeconds;
                    JSONObject fnosSession = new JSONObject();
                    fnosSession.put("accountId", acct.id);
                    fnosSession.put("baseUrl", acct.baseUrl);
                    fnosSession.put("token", acct.token);
                    fnosSession.put("itemGuid", info.guid.isEmpty() ? target : info.guid);
                    fnosSession.put("mediaGuid", mediaGuid);
                    fnosSession.put("videoGuid", info.videoGuid);
                    fnosSession.put("audioGuid", info.audioGuid);
                    fnosSession.put("subtitleGuid", info.subtitleGuid);
                    fnosSession.put("resolution", stream.resolution);
                    fnosSession.put("bitrate", stream.bitrate);
                    fnosSession.put("durationSec", durationSec);
                    fnosSession.put("directRange", useDirectRange);

                    JSONObject res = new JSONObject();
                    res.put("parse", 0);
                    res.put("url", playUrl);
                    res.put("header", headersJson);
                    res.put("fnosSession", fnosSession);
                    if (info.tsSeconds > 0L
                            && (durationSec <= 0L || info.tsSeconds < durationSec - 15L)) {
                        res.put(
                                "fnosResumeMs",
                                (int) Math.min(Integer.MAX_VALUE, info.tsSeconds * 1000L));
                    }
                    if (!stream.fileName.isEmpty()) {
                        res.put("_episodeName", stream.fileName);
                    }

                    if (!stream.externalSubtitles.isEmpty()) {
                        JSONArray subs = new JSONArray();
                        for (FnosClient.SubtitleTrack st : stream.externalSubtitles) {
                            String subUrl =
                                    FnosClient.buildSubtitleDownloadUrl(acct.baseUrl, st.guid);
                            if (subUrl.isEmpty()) continue;
                            String subPath = "/v/api/v1/subtitle/dl/" + st.guid;
                            JSONObject subHdr = new JSONObject();
                            for (Map.Entry<String, String> e :
                                    FnosClient.buildSignedHeaders(acct.token, subPath, "", null)
                                            .entrySet()) {
                                subHdr.put(e.getKey(), e.getValue());
                            }
                            String label =
                                    FnosClient.firstNonEmpty(
                                            st.title, st.language, st.codecName, "外挂字幕");
                            JSONObject subObj = new JSONObject();
                            subObj.put("url", subUrl);
                            subObj.put("name", label);
                            subObj.put("lang", st.language);
                            subObj.put("format", mimeForSubtitleCodec(st.codecName));
                            subObj.put("header", subHdr);
                            subs.put(subObj);
                        }
                        if (subs.length() > 0) {
                            res.put("subs", subs);
                        }
                    }

                    return res.toString();
                });
    }

    @Override
    public void close() {}

    /**
     * Bidirectional playback progress &amp; watched-state reporter for fnOS ({@code
     * /v/api/v1/play/record} and {@code /v/api/v1/item/watched}), mirroring {@code
     * EmbyLibrary.Reporter}.
     */
    static final class Reporter {
        private static final long MIN_REPORT_INTERVAL_MS = 15_000L;

        final String accountId;
        final String baseUrl;
        final String token;
        final String itemGuid;
        final String mediaGuid;
        final String videoGuid;
        final String audioGuid;
        final String subtitleGuid;
        final String resolution;
        final int bitrate;
        final long durationSec;

        private long lastReportWallMs = 0L;
        private long lastReportedTsSec = -1L;
        private boolean lastReportedPaused = false;
        private boolean markedWatched = false;
        private boolean stopped = false;

        Reporter(JSONObject session) {
            this.accountId = session.optString("accountId", "");
            this.baseUrl = FnosClient.normalizeBaseUrl(session.optString("baseUrl", ""));
            this.token = FnosClient.sanitizeHeaderValue(session.optString("token", ""));
            this.itemGuid = session.optString("itemGuid", "").trim();
            this.mediaGuid = session.optString("mediaGuid", "").trim();
            this.videoGuid = session.optString("videoGuid", "");
            this.audioGuid = session.optString("audioGuid", "");
            this.subtitleGuid = session.optString("subtitleGuid", "");
            this.resolution = session.optString("resolution", "");
            this.bitrate = Math.max(0, session.optInt("bitrate", 0));
            this.durationSec = Math.max(0L, session.optLong("durationSec", 0L));
        }

        static Reporter fromSession(JSONObject session) {
            if (session == null) return null;
            String normBase = FnosClient.normalizeBaseUrl(session.optString("baseUrl", ""));
            String item = session.optString("itemGuid", "").trim();
            String media = session.optString("mediaGuid", "").trim();
            if (normBase.isEmpty()
                    || !FnosClient.isValidGuid(item)
                    || !FnosClient.isValidGuid(media)) {
                return null;
            }
            return new Reporter(session);
        }

        boolean matches(JSONObject session) {
            if (session == null) return false;
            return itemGuid.equals(session.optString("itemGuid", "").trim())
                    && mediaGuid.equals(session.optString("mediaGuid", "").trim());
        }

        synchronized void update(int positionMs, boolean paused) {
            update(positionMs, 0, paused);
        }

        synchronized void update(int positionMs, int playerDurationMs, boolean paused) {
            if (stopped || positionMs <= 0) return;
            long now = System.currentTimeMillis();
            long tsSec = positionMs / 1000L;
            if (!paused && now - lastReportWallMs < MIN_REPORT_INTERVAL_MS) return;
            if (tsSec == lastReportedTsSec && (!paused || lastReportedPaused)) return;
            lastReportWallMs = now;
            lastReportedTsSec = tsSec;
            lastReportedPaused = paused;
            long effectiveDur =
                    durationSec > 0L ? durationSec : Math.max(0L, playerDurationMs / 1000L);
            dispatchRecord(tsSec, effectiveDur, false);
        }

        synchronized void stop(int positionMs) {
            stop(positionMs, 0);
        }

        synchronized void stop(int positionMs, int playerDurationMs) {
            if (stopped) return;
            stopped = true;
            if (positionMs <= 0) return;
            long tsSec = positionMs / 1000L;
            long effectiveDur =
                    durationSec > 0L ? durationSec : Math.max(0L, playerDurationMs / 1000L);
            dispatchRecord(tsSec, effectiveDur, true);
        }

        private void dispatchRecord(
                final long tsSec, final long effectiveDur, final boolean isStop) {
            final long safeTs = Math.max(0L, tsSec);
            final long safeDur = Math.max(0L, effectiveDur);
            final boolean shouldMarkWatched =
                    !markedWatched && safeDur >= 60L && safeTs * 100L >= safeDur * 90L;
            if (shouldMarkWatched) markedWatched = true;
            REPORT_EXECUTOR.execute(
                    () -> {
                        try {
                            FnosClient.recordPlayStatus(
                                    baseUrl,
                                    token,
                                    itemGuid,
                                    mediaGuid,
                                    videoGuid,
                                    audioGuid,
                                    subtitleGuid,
                                    resolution,
                                    bitrate,
                                    safeTs,
                                    safeDur);
                            if (shouldMarkWatched) {
                                FnosClient.setWatched(baseUrl, token, itemGuid, true);
                            }
                        } catch (Throwable ignored) {
                            if (isStop) {
                                AppLog.w("FnosEngine", "fnOS stop progress sync skipped");
                            }
                        }
                    });
        }
    }

    static JSONObject toVodCardJson(FnosAccounts.Account acct, FnosClient.MediaItem item)
            throws JSONException {
        JSONObject vod = new JSONObject();
        vod.put("vod_id", item.guid);
        vod.put("vod_name", item.displayTitle());
        vod.put("vod_pic", FnosClient.buildImageUrl(acct.baseUrl, item.poster, 400, acct.id));
        vod.put("vod_year", extractYear(item.airDate));
        vod.put("vod_remarks", formatItemBadge(item));
        vod.put("vod_content", item.overview);
        double rating = parseDoubleSafe(item.voteAverage);
        if (rating >= 1.0 && rating <= 10.0) {
            vod.put("vod_douban_score", String.format(Locale.US, "%.1f", rating));
        }
        return vod;
    }

    static String formatItemBadge(FnosClient.MediaItem item) {
        if (item == null) return "";
        if (item.tsSeconds > 0L && item.durationSeconds > 0L) {
            int pct =
                    (int)
                            Math.min(
                                    99L,
                                    Math.max(1L, (item.tsSeconds * 100L) / item.durationSeconds));
            if (item.watched == 1 || pct >= 95) return "已看";
            return "续播 " + formatDuration(item.tsSeconds) + " (" + pct + "%)";
        }
        if (item.watched == 1) return "已看";
        if (item.numberOfEpisodes > 0) return "全 " + item.numberOfEpisodes + " 集";
        if (item.episodeNumber > 0) return "第 " + item.episodeNumber + " 集";
        return item.ancestorName;
    }

    static String formatDuration(long sec) {
        if (sec < 0L) sec = 0L;
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    private static JSONObject safeGetItem(FnosAccounts.Account acct, String guid) {
        try {
            return FnosClient.getItem(acct.baseUrl, acct.token, guid);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String encodeEpisodes(List<FnosClient.MediaItem> eps) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < eps.size(); i++) {
            FnosClient.MediaItem ep = eps.get(i);
            String label;
            if (ep.episodeNumber > 0) {
                label =
                        ep.title.isEmpty() || ep.title.equals(ep.tvTitle)
                                ? ("第" + ep.episodeNumber + "集")
                                : ("第" + ep.episodeNumber + "集 " + ep.title);
            } else {
                label = FnosClient.firstNonEmpty(ep.title, "第" + (i + 1) + "集");
            }
            if (ep.watched == 1) {
                label = label + " · 已看";
            } else if (ep.tsSeconds > 10L) {
                label = label + " · " + formatDuration(ep.tsSeconds);
            }
            if (sb.length() > 0) sb.append('#');
            sb.append(sanitizeEpisodePart(label)).append('$').append(ep.guid);
        }
        return sb.toString();
    }

    private static String sanitizeEpisodePart(String s) {
        if (s == null || s.trim().isEmpty()) return "正片";
        return s.trim().replace("$", " ").replace("#", " ").replace("\r", " ").replace("\n", " ");
    }

    private static String buildDetailRemarks(JSONObject item) {
        if (item == null) return "";
        int watched = item.optInt("watched", 0);
        long ts = item.optLong("ts", 0L);
        long dur = item.optLong("duration", 0L);
        if (watched == 1) return "已观看";
        if (ts > 10L && dur > 0L) {
            return "上次观看 " + formatDuration(ts) + " / " + formatDuration(dur);
        }
        int eps = item.optInt("number_of_episodes", 0);
        if (eps > 0) return "共 " + eps + " 集";
        return FnosClient.safeStr(item, "ancestor_name");
    }

    private static String extractYear(String dateStr) {
        if (dateStr == null || dateStr.length() < 4) return "";
        String y = dateStr.substring(0, 4);
        for (int i = 0; i < 4; i++) {
            char c = y.charAt(i);
            if (c < '0' || c > '9') return "";
        }
        return y;
    }

    private static double parseDoubleSafe(String s) {
        if (s == null || s.trim().isEmpty()) return 0.0;
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    private static String joinWith(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(p);
        }
        return sb.toString();
    }

    private static String joinJsonArray(JSONArray arr, String sep) {
        if (arr == null || arr.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) {
                if (sb.length() > 0) sb.append(sep);
                sb.append(s);
            }
        }
        return sb.toString();
    }

    private static String mimeForSubtitleCodec(String codec) {
        String c = codec == null ? "" : codec.trim().toLowerCase(Locale.ROOT);
        if (c.contains("ass") || c.contains("ssa")) return "text/x-ssa";
        if (c.contains("vtt")) return "text/vtt";
        return "application/x-subrip";
    }
}
