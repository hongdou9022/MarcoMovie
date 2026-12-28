package com.cloud.movie.tv;

import android.graphics.Color;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.cloud.movie.tv.hud.EpisodeHoldSwitchOverlay;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Playback resolution (direct, plugin/JS player, web resolver, magnet stream), player page
 * lifecycle, mini-player transitions, remote seek gesture, control overlay auto-hide, and watch
 * history bookmark persistence extracted from {@link MainActivity}.
 */
final class PlaybackController {
    private static final ExecutorService PLAYER_RESOLVE =
            createBoundedDaemonPool(6, "player-resolve");
    private static final ThreadPoolExecutor PLAYER_INIT = createBoundedDaemonPool(1, "player-init");

    private static ThreadPoolExecutor createBoundedDaemonPool(int maxThreads, final String name) {
        java.util.concurrent.ThreadPoolExecutor pool =
                new java.util.concurrent.ThreadPoolExecutor(
                        maxThreads,
                        maxThreads,
                        25L,
                        java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, name);
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static void cancelPlayerInit(MainActivity a) {
        if (a.playerInit == null) return;
        // Let any in-flight native work finish and use the existing session/lease checks.
        a.playerInit.cancel(false);
        PLAYER_INIT.remove(a.playerInit);
        a.playerInit = null;
    }

    private static void submitPlayerInit(MainActivity a, Runnable work) {
        cancelPlayerInit(a);
        a.playerInit = new FutureTask<>(work, null);
        PLAYER_INIT.execute(a.playerInit);
    }

    private static void postPlayerHandoff(Runnable task) {
        // This callback owns a native player until it either attaches or releases it.
        // MainActivity.onDestroy clears a.ui, so delivery must survive that purge.
        if (!new android.os.Handler(android.os.Looper.getMainLooper()).post(task)) {
            throw new IllegalStateException("Player handoff rejected");
        }
    }

    static final ExecutorService STORAGE_EXECUTOR = WatchHistory.STORAGE_EXECUTOR;
    private static final long DISK_SAVE_INTERVAL_MS = 15000L;

    private PlaybackController() {}

    static WatchHistory.Entry cloneBookmark(WatchHistory.Entry src) {
        return WatchHistory.cloneEntry(src);
    }

    static void updateInMemoryBookmark(MainActivity a) {
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        if (a.seekBatch.belongsTo(a.player, a.playbackSessionId)) return;
        try {
            int rawPos = a.player.getCurrentPosition();
            int position =
                    a.playbackControls != null
                            ? a.playbackControls.displayPosition(rawPos)
                            : rawPos;
            if (a.playbackControls != null
                    && a.playbackControls.pendingResumeMs > 0
                    && position < 2000) {
                position = a.playbackControls.pendingResumeMs;
            }
            if (position < 1000 && a.playingBookmark.position >= 1000) {
                position = a.playingBookmark.position;
            }
            if (position >= a.playingBookmark.prerollEnd) a.playingBookmark.prerollEnd = 0;
            a.playingBookmark.position = Math.max(a.playingBookmark.prerollEnd, position);
            int dur = a.player.getDuration();
            if (dur > 0) {
                a.playingBookmark.duration = dur;
            }
            a.playingBookmark.updated = System.currentTimeMillis();
        } catch (Exception ignored) {
        }
    }

    static String formatTime(int ms) {
        int sec = Math.max(0, ms / 1000);
        int h = sec / 3600;
        int m = (sec / 60) % 60;
        int s = sec % 60;
        StringBuilder sb = new StringBuilder(8);
        if (h > 0) {
            sb.append(h).append(':');
        }
        if (m < 10) sb.append('0');
        sb.append(m).append(':');
        if (s < 10) sb.append('0');
        sb.append(s);
        return sb.toString();
    }

    static void stopMagnet(MainActivity a) {
        if (a.magnetStream != null) {
            a.magnetStream.close();
            a.magnetStream = null;
        }
    }

    static void stopWeb(MainActivity a) {
        if (a.webResolver != null) {
            a.webResolver.stop();
            a.webResolver = null;
        }
    }

    static void resolveWebPage(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, String prefix) {
        String address = (prefix == null ? "" : prefix) + ep.url;
        final boolean timedLive =
                a.isTvDevice()
                        && a.liveSession != null
                        && "live".equals(s.key)
                        && ep.media != null
                        && ep.media.optBoolean("live");
        final int ticket = a.generation;
        final int serial = timedLive ? ++a.playbackResolveSerial : a.playbackResolveSerial;
        final Runnable timeout =
                () -> LiveController.failLiveResolve(a, ticket, serial, s, v, ep, "直播网页解析超时");
        if (!Cms.isHttp(address)) {
            if (timedLive) {
                LiveController.failLiveResolve(a, ticket, serial, s, v, ep, "解析页面地址不受支持。");
                return;
            }
            a.changingMiniEpisode = false;
            clearPlaybackLoading(a);
            failInPlaceSwitch(a, "解析页面地址不受支持。");
            return;
        }
        try {
            if (timedLive) {
                stopWeb(a);
                ep.media.put("_liveResolveStarted", SystemClock.elapsedRealtime());
                a.ui.postDelayed(timeout, LiveQualityPolicy.liveStartupTimeout(ep.media));
            }
            List<Cms.SniffRule> sniffRules =
                    a.config != null ? a.config.rules : java.util.Collections.emptyList();
            List<String> adHosts =
                    a.config != null ? a.config.ads : java.util.Collections.emptyList();
            String clickJs = ep.media != null ? ep.media.optString("click", "") : "";
            a.webResolver =
                    new WebResolver(
                            a,
                            address,
                            ep.headers,
                            sniffRules,
                            adHosts,
                            clickJs,
                            new WebResolver.Listener() {
                                public void media(String url, Map<String, String> headers) {
                                    if (ticket != a.generation
                                            || serial != a.playbackResolveSerial
                                            || (timedLive
                                                    && !LiveController.ownsLiveAttempt(a, ep)))
                                        return;
                                    a.ui.removeCallbacks(timeout);
                                    a.webResolver = null;
                                    clearPlaybackLoading(a);
                                    Cms.Episode resolved = new Cms.Episode();
                                    resolved.name = ep.name;
                                    resolved.url = url;
                                    resolved.headers.putAll(headers);
                                    resolved.media = ep.media;
                                    if (timedLive)
                                        LiveController.openLivePlayerScreen(a, s, v, resolved);
                                    else openPlayer(a, s, v, resolved);
                                }

                                public void failed(String reason) {
                                    if (ticket == a.generation
                                            && serial == a.playbackResolveSerial) {
                                        a.ui.removeCallbacks(timeout);
                                        if (timedLive) {
                                            LiveController.failLiveResolve(
                                                    a, ticket, serial, s, v, ep, reason);
                                            return;
                                        }
                                        a.changingMiniEpisode = false;
                                        clearPlaybackLoading(a);
                                        stopWeb(a);
                                        if (ep.media != null
                                                && ep.media.optBoolean("_watchDecoderFailed")
                                                && ep.media.optInt("_lineHopCount") > 0) {
                                            FreshOriginalTarget next =
                                                    nextLineAfterPlaybackFailure(
                                                            a,
                                                            s,
                                                            v,
                                                            a.activeLine,
                                                            a.activeEpisode,
                                                            ep);
                                            if (next != null) {
                                                rememberEpisodeOnBackStack(
                                                        a, next.line, next.episode);
                                                resolveWithinPlayRequest(
                                                        a, s, v, next.line, next.episode);
                                                return;
                                            }
                                            failInPlaceSwitch(
                                                    a, "当前设备无法解码原线路，备用线路未返回播放地址。请换线或切换解码。");
                                            return;
                                        }
                                        failInPlaceSwitch(
                                                a,
                                                reason != null && reason.contains("下方网页")
                                                        ? "此线路未返回可播放地址，请重试或切换线路。"
                                                        : reason);
                                    }
                                }
                            });
            ViewGroup host = a.playbackLoading != null ? a.playbackLoading : a.root;
            if (host != null && a.webResolver.view() != null) {
                host.addView(a.webResolver.view(), new FrameLayout.LayoutParams(1, 1));
            }
        } catch (Exception error) {
            AppLog.w("PlaybackController", "WebResolver init failed", error);
            a.ui.removeCallbacks(timeout);
            if (timedLive) {
                LiveController.failLiveResolve(a, ticket, serial, s, v, ep, "这台设备无法打开网页播放组件。");
                return;
            }
            a.changingMiniEpisode = false;
            clearPlaybackLoading(a);
            failInPlaceSwitch(a, "这台设备无法打开网页播放组件。");
        }
    }

    static void failInPlaceSwitch(MainActivity a, String message) {
        a.quietResolveGeneration = -1;
        if (a.player == null && !a.isLive() && !a.isCast()) a.tvDanmu.stop();
        clearPendingHistoryMigration(a);
        if (a.current != null
                && !a.current.player
                && a.current.directWatch
                && a.current.watchStage != null) {
            a.current.watchStage.setSourceFailure(message);
            return;
        }
        if (a.playerChrome != null) a.playerChrome.setLoading(false);
        if (a.current != null && a.current.player) {
            if (a.playerChrome != null && (!a.prepared || a.player == null)) {
                a.playerChrome.setTerminalError(message);
            }
            if (a.playStatus != null) a.playStatus.setText(message);
            showControls(a, true);
        }
        a.toast(message);
    }

    static void clearPendingHistoryMigration(MainActivity a) {
        if (a != null) {
            a.pendingHistoryMigration = null;
        }
    }

    static void clearMismatchedHistoryMigration(MainActivity a, Cms.Site site, Cms.Video video) {
        if (a == null || a.pendingHistoryMigration == null) return;
        String siteKey = site == null ? null : site.key;
        String videoId = video == null ? null : video.id;
        if (!a.pendingHistoryMigration.matchesTarget(siteKey, videoId)) {
            a.pendingHistoryMigration = null;
        }
    }

    static boolean matchesHistoryFallbackBookmark(
            WatchHistory.Entry bm, Cms.Site failedSite, Cms.Video video) {
        return matchesHistoryFallbackBookmark(null, bm, failedSite, video);
    }

    static boolean matchesHistoryFallbackBookmark(
            MainActivity a, WatchHistory.Entry bm, Cms.Site failedSite, Cms.Video video) {
        if (bm == null || bm.title == null || bm.title.trim().isEmpty()) return false;
        if (failedSite == null
                || failedSite.key == null
                || failedSite.key.isEmpty()
                || "live".equals(failedSite.key)) {
            return false;
        }
        if (video == null || video.id == null || video.id.isEmpty()) {
            return false;
        }
        boolean siteMatch =
                a != null
                        ? TvMultiSourceStore.siteMatchesHistoryKey(a, failedSite, bm.site)
                        : TvMultiSourceStore.siteMatchesHistoryKey(failedSite, bm.site);
        return siteMatch && video.id.equals(bm.id);
    }

    private static boolean matchesHistorySelection(
            Cms.Video video, Cms.Line line, Cms.Episode episode, WatchHistory.Entry bm) {
        Cms.Video selected = new Cms.Video();
        selected.id = video.id;
        selected.title = video.title;
        selected.lines.add(line);
        HistoryResumeMatcher.EpisodeMatch target =
                HistoryResumeMatcher.matchHistoryEpisode(selected, bm);
        return target != null && target.episode == episode;
    }

    private static boolean tryHistoryCrossSourceFailover(
            MainActivity a,
            Cms.Site failedSite,
            Cms.Video video,
            int currentPositionMs,
            String reason) {
        if (a == null
                || failedSite == null
                || "live".equals(failedSite.key)
                || a.historyFallbackInFlight) {
            return false;
        }
        if (CatalogScreen.retryHistoryResumeStartup(a, failedSite, video)) return true;
        WatchHistory.Entry bm = a.historyFallbackBookmark;
        if (bm == null) {
            return false;
        }
        if (!matchesHistoryFallbackBookmark(a, bm, failedSite, video)) {
            a.historyFallbackBookmark = null;
            return false;
        }
        if (a.activeEpisode == null || a.activeLine == null) return false;
        if (!matchesHistorySelection(video, a.activeLine, a.activeEpisode, bm)) {
            a.historyFallbackBookmark = null;
            return false;
        }
        if (!CatalogScreen.hasAlternativeHistorySources(a, failedSite.key)) {
            return false;
        }
        WatchHistory.Entry updated = WatchHistory.cloneEntry(bm);
        if (a.prepared && currentPositionMs > 0) { // Decoder startup is not a user seek.
            updated.position = currentPositionMs;
        }
        a.historyFallbackBookmark = null;
        CatalogScreen.resumeHistoryFromAlternativeSources(
                a, updated, failedSite.key, reason, false);
        return true;
    }

    static TvCrossSourceHistoryMerger.EpisodeResumeMatch lookupSavedBookmarkResult(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        if (a == null
                || s == null
                || s.key == null
                || "live".equals(s.key)
                || v == null
                || ep == null) {
            return null;
        }
        // Do not revive a completed or unverified managed episode from a similar local title.
        if (ViewingLibrary.identityReady(a, s.key)) return null;
        int epIdx = line != null && line.episodes != null ? line.episodes.indexOf(ep) : -1;
        String tmdbKey = TvCrossSourceHistoryMerger.resolveTmdbKey(a, s, v);
        String doubanId = TvCrossSourceHistoryMerger.resolveDoubanId(a, s, v);
        String year = WatchHistory.sanitizeMediaYear(v.year);
        return TvCrossSourceHistoryMerger.findBestBookmarkForEpisode(
                a.watchHistory(),
                s,
                v,
                line,
                ep,
                epIdx,
                tmdbKey,
                doubanId,
                year,
                TvCrossSourceHistoryMerger.isEnabled(a));
    }

    static WatchHistory.Entry lookupSavedBookmark(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        TvCrossSourceHistoryMerger.EpisodeResumeMatch res =
                lookupSavedBookmarkResult(a, s, v, line, ep);
        return res != null ? res.bookmark : null;
    }

    private static Cms.Site findPushSite(MainActivity a) {
        if (a == null || a.config == null) return null;
        for (Cms.Site site : a.config.sites) {
            if (site.api != null
                    && site.api.toLowerCase(Locale.ROOT).contains("push")
                    && a.available(site)) {
                return site;
            }
        }
        return null;
    }

    static boolean looksLikeNetdiskLine(Cms.Site s, Cms.Line line, String url) {
        String combined =
                ((s != null && s.name != null ? s.name : "")
                                + " "
                                + (s != null && s.api != null ? s.api : "")
                                + " "
                                + (line != null && line.name != null ? line.name : "")
                                + " "
                                + (url != null ? url : ""))
                        .toLowerCase(Locale.ROOT);
        return combined.contains("原画")
                || combined.contains("原畫")
                || combined.contains("网盘")
                || combined.contains("云盘")
                || combined.contains("百度")
                || combined.contains("摆渡")
                || combined.contains("夸克")
                || combined.contains("夸父")
                || combined.contains("阿里")
                || combined.contains("天翼")
                || combined.contains("移动")
                || combined.contains("优汐")
                || combined.contains("嘟嘟")
                || combined.contains("迅雷")
                || combined.contains("雷鲸")
                || combined.contains("玩偶")
                || combined.contains("盘他")
                || combined.contains("扫码")
                || combined.contains("115")
                || combined.contains("123")
                || combined.contains("uc")
                || combined.contains("pan")
                || combined.contains("quark")
                || combined.contains("baidu")
                || combined.contains("wogg")
                || combined.contains("bpanso")
                || combined.contains("dudu")
                || combined.contains("youxi")
                || combined.contains("qr")
                || combined.contains("/proxy/play");
    }

    private static final long LOOPBACK_PROBE_TTL_MS = 8_000L;
    private static final java.util.concurrent.ConcurrentHashMap<Integer, long[]>
            LOOPBACK_PORT_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    static void clearLoopbackPortCache() {
        LOOPBACK_PORT_CACHE.clear();
    }

    static void markLoopbackPortUnreachable(int port) {
        if (port > 0 && port <= 65535 && port != ProxyAddress.port) {
            LOOPBACK_PORT_CACHE.put(port, new long[] {0L, System.currentTimeMillis()});
        }
    }

    private static boolean isOnAndroidMainThread() {
        try {
            android.os.Looper main = android.os.Looper.getMainLooper();
            return main != null && main == android.os.Looper.myLooper();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static int extractExternalLoopbackPort(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return -1;
        try {
            java.net.URI uri = new java.net.URI(ProxyAddress.sanitizePathAndQuery(rawUrl.trim()));
            if (!"http".equalsIgnoreCase(uri.getScheme())) return -1;
            if (!ProxyAddress.isLoopbackHost(uri.getHost())) return -1;
            int port = uri.getPort();
            if (port <= 0 || port == ProxyAddress.port) return -1;
            return port;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    static boolean isLoopbackPortReachable(int port) {
        if (port <= 0 || port > 65535) return false;
        if (port == ProxyAddress.port) return true;
        long now = System.currentTimeMillis();
        long[] cached = LOOPBACK_PORT_CACHE.get(port);
        if (cached != null && now - cached[1] >= 0 && now - cached[1] < LOOPBACK_PROBE_TTL_MS) {
            return cached[0] == 1L;
        }
        if (isOnAndroidMainThread()) {
            return cached == null || cached[0] == 1L;
        }
        boolean reachable = false;
        java.net.Socket sock = new java.net.Socket();
        try {
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", port), 120);
            reachable = true;
        } catch (Throwable ignored) {
            reachable = false;
        } finally {
            try {
                sock.close();
            } catch (Throwable ignored) {
            }
        }
        LOOPBACK_PORT_CACHE.put(port, new long[] {reachable ? 1L : 0L, now});
        return reachable;
    }

    static boolean isUnreachableExternalLoopbackUrl(String rawUrl) {
        int port = extractExternalLoopbackPort(rawUrl);
        return port > 0 && !isLoopbackPortReachable(port);
    }

    static String unwrapUnreachableLoopbackProxyUrl(String rawUrl, Map<String, String> headersOut) {
        int deadPort = extractExternalLoopbackPort(rawUrl);
        if (deadPort <= 0) return "";
        try {
            java.net.URI uri = new java.net.URI(ProxyAddress.sanitizePathAndQuery(rawUrl.trim()));
            String rawQuery = uri.getRawQuery();
            String path = uri.getPath() == null ? "" : uri.getPath();
            String nestedUrl = "";
            String headerParam = "";
            boolean hasDoParam = false;
            if (rawQuery != null && !rawQuery.isEmpty()) {
                for (String pair : rawQuery.split("&")) {
                    if (pair.isEmpty()) continue;
                    int eq = pair.indexOf('=');
                    String k =
                            eq >= 0
                                    ? java.net.URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                                    : java.net.URLDecoder.decode(pair, "UTF-8");
                    String v =
                            eq >= 0
                                    ? java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                                    : "";
                    String kl = k.trim().toLowerCase(Locale.ROOT);
                    if ("do".equals(kl) && !v.trim().isEmpty()) {
                        hasDoParam = true;
                    } else if (("header".equals(kl) || "headers".equals(kl))
                            && !v.trim().isEmpty()
                            && headerParam.isEmpty()) {
                        headerParam = v.trim();
                    } else if (("url".equals(kl)
                                    || "u".equals(kl)
                                    || "target".equals(kl)
                                    || "src".equals(kl)
                                    || "link".equals(kl)
                                    || "playurl".equals(kl))
                            && !v.trim().isEmpty()
                            && nestedUrl.isEmpty()) {
                        String cand = v.trim();
                        if (cand.startsWith("http%3A")
                                || cand.startsWith("https%3A")
                                || cand.startsWith("http%3a")
                                || cand.startsWith("https%3a")) {
                            try {
                                cand = java.net.URLDecoder.decode(cand, "UTF-8").trim();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (cand.regionMatches(true, 0, "http://", 0, 7)
                                || cand.regionMatches(true, 0, "https://", 0, 8)
                                || cand.regionMatches(true, 0, "proxy://", 0, 8)) {
                            nestedUrl = cand;
                        }
                    }
                }
            }
            if (!headerParam.isEmpty() && headersOut != null && headerParam.startsWith("{")) {
                try {
                    JSONObject hj = new JSONObject(headerParam);
                    java.util.Iterator<String> it = hj.keys();
                    while (it.hasNext()) {
                        String hk = it.next();
                        String hv = hj.optString(hk, "").trim();
                        if (!hv.isEmpty()) {
                            putHeaderIfAbsentIgnoreCase(headersOut, hk, hv);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!nestedUrl.isEmpty()) {
                String rewritten = LocalProxy.rewrite(nestedUrl);
                int nestedPort = extractExternalLoopbackPort(rewritten);
                if (nestedPort != deadPort
                        && Cms.isMedia(rewritten)
                        && !isUnreachableExternalLoopbackUrl(rewritten)) {
                    return rewritten;
                }
            }
            if (hasDoParam
                    && ProxyAddress.port > 0
                    && ("/proxy".equals(path) || path.startsWith("/proxy/"))
                    && rawQuery != null
                    && !rawQuery.isEmpty()) {
                String rerouted =
                        LocalProxy.rewrite(
                                "http://127.0.0.1:" + ProxyAddress.port + "/proxy?" + rawQuery);
                if (Cms.isMedia(rerouted)) {
                    return rerouted;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void putHeaderIfAbsentIgnoreCase(
            Map<String, String> target, String key, String value) {
        if (target == null || key == null || key.trim().isEmpty() || value == null) return;
        for (String existing : target.keySet()) {
            if (existing != null && existing.equalsIgnoreCase(key)) return;
        }
        target.put(key, value);
    }

    static boolean ensureReachablePlayableUrl(Cms.Site s, Cms.Episode ep) {
        if (ep == null || ep.url == null || ep.url.trim().isEmpty()) return false;
        String current = ep.url.trim();
        if (!isUnreachableExternalLoopbackUrl(current)) {
            return true;
        }
        String unwrapped = unwrapUnreachableLoopbackProxyUrl(current, ep.headers);
        if (!unwrapped.isEmpty()) {
            ep.url = unwrapped;
            return true;
        }
        JSONArray qualities = ep.media != null ? ep.media.optJSONArray("qualities") : null;
        if (qualities != null && qualities.length() > 0) {
            for (int i = 0; i < qualities.length(); i++) {
                JSONObject q = qualities.optJSONObject(i);
                if (q == null) continue;
                String qUrl = q.optString("url", "").trim();
                if (qUrl.isEmpty()) continue;
                if (isUnreachableExternalLoopbackUrl(qUrl)) {
                    Map<String, String> extraH = new java.util.LinkedHashMap<>();
                    String qUnwrapped = unwrapUnreachableLoopbackProxyUrl(qUrl, extraH);
                    if (qUnwrapped.isEmpty()) continue;
                    applyCandidateHeaders(s, ep, q);
                    for (Map.Entry<String, String> entry : extraH.entrySet()) {
                        putHeaderIfAbsentIgnoreCase(ep.headers, entry.getKey(), entry.getValue());
                    }
                    ep.url = qUnwrapped;
                    try {
                        ep.media.put("_qualityIdx", i);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
                String rewritten = LocalProxy.rewrite(qUrl);
                if (Cms.isMedia(rewritten) || rewritten.startsWith("magnet:?")) {
                    applyCandidateHeaders(s, ep, q);
                    ep.url = rewritten;
                    try {
                        ep.media.put("_qualityIdx", i);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isQrOrAuthPromptLine(Cms.Line line, Cms.Episode ep) {
        String combined =
                ((line != null && line.name != null ? line.name : "")
                                + " "
                                + (ep != null && ep.name != null ? ep.name : "")
                                + " "
                                + (ep != null && ep.url != null ? ep.url : ""))
                        .toLowerCase(Locale.ROOT);
        return combined.contains("扫码")
                || combined.contains("二维码")
                || combined.contains("qr-required")
                || combined.contains("qrcode")
                || combined.contains("登录")
                || combined.contains("登入")
                || combined.contains("授权");
    }

    static boolean isGoProxyLineName(String lineName) {
        if (lineName == null || lineName.trim().isEmpty()) return false;
        String upper = lineName.trim().toUpperCase(Locale.ROOT);
        return upper.contains("GO原画")
                || upper.contains("GO原畫")
                || upper.contains("GOPROXY")
                || upper.contains("ALIPROXY")
                || upper.matches(".*(?:夸克|夸父|UC|优汐|阿里|百度|嘟嘟|115|123|天翼|移动|迅雷)\\s*GO.*");
    }

    static String extractCloudDriveFamily(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String lower = text.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("夸克") || lower.contains("夸父") || lower.contains("quark")) {
            return "quark";
        }
        if (lower.contains("uc") || lower.contains("优汐") || lower.contains("youxi")) {
            return "uc";
        }
        if (lower.contains("百度")
                || lower.contains("摆渡")
                || lower.contains("嘟嘟")
                || lower.contains("baidu")
                || lower.contains("dudu")) {
            return "baidu";
        }
        if (lower.contains("阿里") || lower.contains("阿狸") || lower.contains("ali")) {
            return "ali";
        }
        if (lower.contains("115")) return "115";
        if (lower.contains("123")) return "123";
        if (lower.contains("天翼") || lower.contains("189")) return "189";
        if (lower.contains("移动") || lower.contains("139")) return "139";
        if (lower.contains("迅雷") || lower.contains("雷鲸") || lower.contains("thunder")) {
            return "thunder";
        }
        return "";
    }

    static boolean shouldFreshReResolveOriginalLine(
            Cms.Site s,
            Cms.Line line,
            Cms.Episode ep,
            boolean prepared,
            int currentPos,
            WatchHistory.Entry historyFallback) {
        if (s == null || "live".equals(s.key) || line == null || ep == null) return false;
        if (ep.media != null && ep.media.optBoolean("_freshReResolve", false)) return false;
        String u = ep.url == null ? "" : ep.url.trim();
        boolean startupFailure = !prepared || currentPos <= 0;
        if (!startupFailure) return false;
        return !s.supported()
                || historyFallback != null
                || looksLikeNetdiskLine(s, line, u)
                || ProxyAddress.isSourceProxy(u)
                || u.contains("/proxy/");
    }

    // Renew only an established stream that failed on its own media segment.
    // Manifest, key and login errors stay on their original paths.
    private static boolean renewSegment(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode resolved,
            MoviePlayer player,
            int position) {
        Cms.Line line = a.activeLine;
        Cms.Episode original = a.activeEpisode;
        int status = player.libraryHttpStatus();
        if ((status != 403 && status != 404)
                || position <= 0
                || !a.foreground
                || !a.prepared
                || !a.playing
                || a.privateMode
                || a.isLive()
                || a.isCast()
                || a.isFinishing()
                || a.isDestroyed()
                || a.seekGesture.active
                || a.seekBatch.belongsTo(player, a.playbackSessionId)
                || player.isSeekInFlight()
                || site == null
                || site.key == null
                || !site.key.startsWith("ct@")
                || line == null
                || original == null
                || original.media == null
                || (a.playbackLoading != null && !site.supported())
                || resolved == null
                || resolved.media == null
                || !TvPlaybackRecovery.allowBackup(a, site)
                || looksLikeNetdiskLine(site, line, original.url)
                || !player.takeSegmentRenewal()) return false;
        CloudTvTvStation account = CloudTvTvStation.of(a);
        long epoch = account.generation();
        try {
            if (!site.key.startsWith("ct@" + account.accountScope() + "@ct_")) return false;
            original.media.put("_segmentRenewed", true);
            resolved.media.put("_segmentRenewed", true);
        } catch (Exception changed) {
            return false;
        }
        int screen = a.generation, serial = a.playbackResolveSerial, session = a.playbackSessionId;
        a.resumeAt = position;
        a.playStatus.setText("正在刷新当前集播放链接…");
        a.ui.post(
                () -> {
                    if (screen != a.generation
                            || serial != a.playbackResolveSerial
                            || session != a.playbackSessionId
                            || account.generation() != epoch
                            || a.player != player
                            || line != a.activeLine
                            || original != a.activeEpisode
                            || a.isFinishing()
                            || a.isDestroyed()) return;
                    if (!a.foreground
                            || !a.playing
                            || a.privateMode
                            || a.seekGesture.active
                            || a.seekBatch.belongsTo(player, session)
                            || player.isSeekInFlight()) {
                        releaseFailedVod(a, player);
                        String message = "播放链接已失效，返回后可重试";
                        if (a.playerChrome != null) a.playerChrome.setTerminalError(message);
                        a.playStatus.setText(message);
                        return;
                    }
                    // This is a same-line reload. resolveWithinPlayRequest only detaches
                    // on line/episode changes. Leave the error UI usable if parsing fails.
                    releaseFailedVod(a, player);
                    a.resumeAt = position;
                    AppLog.i(
                            "PlaybackController",
                            "Renewing established VOD segment after HTTP " + status);
                    resolveWithinPlayRequest(a, site, video, line, original);
                });
        return true;
    }

    static boolean canAutoHopToLine(Cms.Site s, Cms.Line candidateLine, Cms.Episode candidateEp) {
        if (candidateLine == null || candidateEp == null) return false;
        return !looksLikeNetdiskLine(s, candidateLine, candidateEp.url);
    }

    /**
     * Context-aware auto-hop policy: preserves R10.2 refusal to hop onto unrelated netdisk/QR
     * backup lines, while permitting safe same-drive fallback when a GO-proxy line (e.g.
     * {@code 夸克GO原画} / {@code UCGO原画}) fails on an unreachable local Go proxy port.
     */
    static boolean canAutoHopToLine(
            Cms.Site s, Cms.Line failedLine, Cms.Line candidateLine, Cms.Episode candidateEp) {
        if (candidateLine == null || candidateEp == null) return false;
        if (isQrOrAuthPromptLine(candidateLine, candidateEp)) return false;
        if (canAutoHopToLine(s, candidateLine, candidateEp)) return true;
        if (failedLine == null || candidateLine == failedLine) return false;
        String failedFam = extractCloudDriveFamily(failedLine.name);
        String candFam = extractCloudDriveFamily(candidateLine.name);
        if (!failedFam.isEmpty()
                && failedFam.equals(candFam)
                && !isGoProxyLineName(candidateLine.name)) {
            return true;
        }
        return false;
    }

    static boolean isDeadGoProxyLine(Cms.Line line) {
        if (line == null || !isGoProxyLineName(line.name)) return false;
        if (isOnAndroidMainThread()) return false;
        return !isLoopbackPortReachable(10078);
    }

    /**
     * Tier-2 sibling auto-hop policy: used ONLY after all same-drive / direct candidates fail on
     * the current video. Permits hopping from a failed cloud-drive line (e.g. {@code UCGO原画} +
     * {@code UC预覧画质} both expired) to another non-GO, non-QR cloud-drive line on the SAME video
     * (e.g. {@code 夸克预覧画质} / {@code 夸克原画}), while still refusing QR/login lines and keeping
     * non-netdisk direct lines strictly isolated (R10.2).
     */
    static boolean canAutoHopCrossDriveFallback(
            Cms.Site s, Cms.Line failedLine, Cms.Line candidateLine, Cms.Episode candidateEp) {
        if (failedLine == null
                || candidateLine == null
                || candidateLine == failedLine
                || candidateEp == null) {
            return false;
        }
        if (isQrOrAuthPromptLine(candidateLine, candidateEp)) return false;
        if (isGoProxyLineName(candidateLine.name)) return false;
        String failedFam = extractCloudDriveFamily(failedLine.name);
        String candFam = extractCloudDriveFamily(candidateLine.name);
        return !failedFam.isEmpty() && !candFam.isEmpty() && !failedFam.equals(candFam);
    }

    private static java.util.Set<String> readTriedLineNames(Cms.Episode ep, Cms.Line activeLine) {
        java.util.Set<String> tried = new java.util.LinkedHashSet<>();
        if (activeLine != null && activeLine.name != null && !activeLine.name.trim().isEmpty()) {
            tried.add(activeLine.name.trim());
        }
        if (ep != null && ep.media != null) {
            org.json.JSONArray arr = ep.media.optJSONArray("_triedLines");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String n = arr.optString(i, "").trim();
                    if (!n.isEmpty()) tried.add(n);
                }
            }
        }
        return tried;
    }

    private static void recordTriedLineNames(Cms.Episode nextEp, java.util.Set<String> tried) {
        if (nextEp == null || nextEp.media == null || tried == null || tried.isEmpty()) return;
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String n : tried) {
                if (n != null && !n.trim().isEmpty()) arr.put(n.trim());
            }
            nextEp.media.put("_triedLines", arr);
        } catch (Exception ignored) {
        }
    }

    private static final int MAX_BACKUP_LINES = 3;

    static final class PlayerProbeBudget {
        private final java.util.Set<List<String>> tried = new java.util.HashSet<>();
        private int backups;

        PlayerProbeBudget() {}

        PlayerProbeBudget(int consumed) {
            backups = Math.max(0, consumed);
        }

        boolean remember(Cms.Site site, String flag, String id) {
            if (id == null || id.trim().isEmpty()) return false;
            return tried.add(
                    java.util.Arrays.asList(site.key, flag == null ? "" : flag.trim(), id.trim()));
        }

        boolean hasBackup(boolean reserveSearch) {
            return backups < MAX_BACKUP_LINES - (reserveSearch ? 1 : 0);
        }

        boolean takeBackup(Cms.Site site, String flag, String id, boolean reserveSearch) {
            if (!hasBackup(reserveSearch) || !remember(site, flag, id)) return false;
            backups++;
            return true;
        }
    }

    static FreshOriginalTarget nextLineAfterPlaybackFailure(
            Cms.Site site,
            Cms.Video video,
            Cms.Line activeLine,
            Cms.Episode original,
            Cms.Episode resolved) {
        return nextLineAfterPlaybackFailure(null, site, video, activeLine, original, resolved);
    }

    static FreshOriginalTarget nextLineAfterPlaybackFailure(
            MainActivity host,
            Cms.Site site,
            Cms.Video video,
            Cms.Line activeLine,
            Cms.Episode original,
            Cms.Episode resolved) {
        if (!TvPlaybackRecovery.allowBackup(host, site)
                || resolved == null
                || resolved.media == null
                || video == null
                || activeLine == null
                || !video.lines.contains(activeLine)) return null;
        int hops = resolved.media.optInt("_lineHopCount", 0);
        if (hops >= Math.min(MAX_BACKUP_LINES, video.lines.size() - 1)) return null;
        java.util.Set<String> tried = readTriedLineNames(resolved, activeLine);
        List<Cms.Line> candidates =
                PlaybackLineSelection.decoderOrder(
                        TvRouteHistory.prioritize(
                                host,
                                site,
                                video,
                                original,
                                rankSiblingFallbackLines(site, activeLine, video.lines)),
                        resolved.media.optBoolean("_watchDecoderFailed"));
        for (int tier = 0; tier < 2; tier++) {
            for (Cms.Line candidate : candidates) {
                if (candidate.name != null && tried.contains(candidate.name.trim())) continue;
                Cms.Episode next =
                        PlaybackLineSelection.matchBackup(
                                video,
                                activeLine,
                                original != null ? original : resolved,
                                candidate);
                boolean eligible =
                        tier == 0
                                ? canAutoHopToLine(site, activeLine, candidate, next)
                                : canAutoHopCrossDriveFallback(site, activeLine, candidate, next);
                if (!eligible) continue;
                if (next.media == null) next.media = new JSONObject();
                MediaOptions.copyRecoveryState(resolved, next);
                try {
                    next.media.put("_lineHopCount", hops + 1);
                } catch (org.json.JSONException ignored) {
                    return null;
                }
                recordTriedLineNames(next, tried);
                TvPlaybackRecovery.mark(next);
                return new FreshOriginalTarget(candidate, next);
            }
        }
        return null;
    }

    static List<Cms.Line> rankSiblingFallbackLines(
            Cms.Site s, Cms.Line failedLine, List<Cms.Line> allLines) {
        List<Cms.Line> out = new ArrayList<>();
        if (allLines == null || allLines.isEmpty()) return out;
        String failedFam = failedLine != null ? extractCloudDriveFamily(failedLine.name) : "";
        List<Cms.Line> sameDriveNonGo = new ArrayList<>();
        List<Cms.Line> otherDirect = new ArrayList<>();
        List<Cms.Line> rest = new ArrayList<>();
        int startIdx = failedLine != null ? allLines.indexOf(failedLine) : -1;
        int n = allLines.size();
        for (int off = 0; off < n; off++) {
            int idx = startIdx >= 0 ? (startIdx + 1 + off) % n : off;
            Cms.Line cand = allLines.get(idx);
            if (cand == null
                    || cand == failedLine
                    || cand.episodes == null
                    || cand.episodes.isEmpty()) {
                continue;
            }
            String candFam = extractCloudDriveFamily(cand.name);
            if (!failedFam.isEmpty()
                    && failedFam.equals(candFam)
                    && !isGoProxyLineName(cand.name)) {
                sameDriveNonGo.add(cand);
            } else if (!looksLikeNetdiskLine(s, cand, "")) {
                otherDirect.add(cand);
            } else {
                rest.add(cand);
            }
        }
        out.addAll(sameDriveNonGo);
        out.addAll(otherDirect);
        out.addAll(rest);
        return out;
    }

    static Cms.Video searchFreshVideoOnSameSite(
            MainActivity a, Cms.Site s, String title, String oldVodId) {
        if (a == null || s == null || !s.searchable || title == null || title.trim().isEmpty()) {
            return null;
        }
        try {
            String cleanKw = HistoryResumeMatcher.cleanSearchTitle(title);
            if (cleanKw.isEmpty()) return null;
            WatchHistory.Entry probe = new WatchHistory.Entry();
            probe.title = title.trim();
            probe.id = oldVodId == null ? "" : oldVodId.trim();
            TvSearchContext scope = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
            List<Cms.Video> cands = TvNativeCheckClient.fetchPage(a, scope, s, cleanKw, 1).videos;
            if (cands == null || cands.isEmpty()) return null;
            Cms.Video bestDifferent = null;
            int bestDiffScore = 54;
            Cms.Video bestAny = null;
            int bestAnyScore = 54;
            for (Cms.Video cand : cands) {
                if (cand == null) continue;
                int sc = HistoryResumeMatcher.scoreTitleMatch(probe, cand);
                boolean sameOldId =
                        oldVodId != null
                                && !oldVodId.trim().isEmpty()
                                && oldVodId.trim().equals(cand.id);
                if (!sameOldId && sc > bestDiffScore) {
                    bestDiffScore = sc;
                    bestDifferent = cand;
                }
                if (sc > bestAnyScore) {
                    bestAnyScore = sc;
                    bestAny = cand;
                }
            }
            Cms.Video picked = bestDifferent != null ? bestDifferent : bestAny;
            if (picked == null) return null;
            Cms.Video loaded = null;
            if (picked.lines != null && !picked.lines.isEmpty()) {
                loaded = picked;
            } else if (picked.id != null && !picked.id.trim().isEmpty()) {
                String cacheKey =
                        a.engineEpoch + ":" + s.key.length() + ":" + s.key + picked.id.trim();
                a.detailCache.remove(cacheKey);
                SourceController.invalidateDetailDiskCache(a, s, picked.id.trim());
                String rawDet = SourceController.engine(a, s, scope).detail(picked.id.trim());
                Cms.Listing detList = Cms.listing(rawDet);
                if (!detList.videos.isEmpty()) {
                    loaded = detList.videos.get(0);
                    if (loaded.id == null || loaded.id.trim().isEmpty()) {
                        loaded.id = picked.id.trim();
                    }
                }
            }
            if (loaded != null) {
                if (loaded.title == null || loaded.title.trim().isEmpty()) {
                    loaded.title =
                            picked.title != null && !picked.title.isEmpty()
                                    ? picked.title
                                    : title.trim();
                }
                if (loaded.poster == null || loaded.poster.trim().isEmpty()) {
                    loaded.poster = picked.poster;
                }
            }
            return loaded;
        } catch (Throwable err) {
            AppLog.w("PlaybackController", "same-site search recovery failed", err);
            return null;
        }
    }

    static FreshOriginalTarget resolveFallbackNonGoSameDriveTarget(
            Cms.Video freshVideo,
            Cms.Line origLine,
            Cms.Episode origEp,
            String origLineName,
            String origEpName,
            String originalTitle) {
        if (freshVideo == null || freshVideo.lines == null || freshVideo.lines.isEmpty()) {
            return new FreshOriginalTarget(null, null);
        }
        String failedFam = extractCloudDriveFamily(origLineName);
        if (failedFam.isEmpty()) return new FreshOriginalTarget(null, null);
        for (Cms.Line candLine : freshVideo.lines) {
            if (candLine == null || candLine.episodes == null || candLine.episodes.isEmpty()) {
                continue;
            }
            if (isQrOrAuthPromptLine(candLine, null)) continue;
            if (isGoProxyLineName(candLine.name)) continue;
            if (!failedFam.equals(extractCloudDriveFamily(candLine.name))) continue;
            FreshOriginalTarget sub =
                    resolveFreshOriginalTarget(
                            freshVideo, origLine, origEp, candLine.name, origEpName, originalTitle);
            if (sub != null && sub.line != null && sub.episode != null) {
                return sub;
            }
        }
        return new FreshOriginalTarget(null, null);
    }

    static final String FRESH_RE_RESOLVE_STATUS_TEXT = "正在刷新播放地址…";

    /**
     * Determines whether an opening-stage playback failure on a plugin/netdisk/proxy source can
     * attempt a fast {@code engine.player(flag, id)} refresh BEFORE invalidating detail cache and
     * performing a multi-second {@code detail()} + same-site {@code search()} roundtrip.
     */
    static boolean shouldAttemptFastPlayerReResolve(
            Cms.Site s, Cms.Line origLine, Cms.Episode origEp, String failedResolvedUrl) {
        if (s == null || "live".equals(s.key) || s.supported()) return false;
        if (origLine == null || origEp == null) return false;
        if (isGoProxyLineName(origLine.name)) return false;
        String origUrl = origEp.url == null ? "" : origEp.url.trim();
        if (origUrl.isEmpty()) return false;
        if (isUnreachableExternalLoopbackUrl(origUrl)) return false;
        if (origUrl.regionMatches(true, 0, "push://", 0, 7)) return false;
        return !Cms.isNetdiskSharePage(origUrl);
    }

    /**
     * Checks whether a fast {@code player()} retry yielded a usable stream URL without duplicating
     * an already-failed static direct URL.
     */
    static boolean isUsableFastPlayerReResolveResult(
            Cms.Episode candidate, String failedResolvedUrl) {
        if (candidate == null || candidate.url == null) return false;
        String url = candidate.url.trim();
        if (url.isEmpty()) return false;
        if (url.regionMatches(true, 0, "push://", 0, 7)) return false;
        if (candidate.media != null
                && (candidate.media.optInt("parse", 0) != 0
                        || candidate.media.optInt("jx", 0) != 0)) {
            return false;
        }
        String rewritten = LocalProxy.rewrite(url);
        if (rewritten == null || rewritten.trim().isEmpty()) return false;
        if (isUnreachableExternalLoopbackUrl(rewritten)) return false;
        if (!rewritten.regionMatches(true, 0, "http://", 0, 7)
                && !rewritten.regionMatches(true, 0, "https://", 0, 8)) {
            return false;
        }
        if (Cms.isNetdiskSharePage(rewritten)) return false;
        String failed = failedResolvedUrl == null ? "" : failedResolvedUrl.trim();
        if (!failed.isEmpty()
                && (url.equals(failed) || rewritten.equals(LocalProxy.rewrite(failed)))) {
            // Same static URL is likely genuinely expired; only reuse if it is a dynamic loopback
            // proxy route that regenerates tokens per HTTP request.
            return ProxyAddress.isSourceProxy(rewritten) || rewritten.contains("/proxy/");
        }
        return true;
    }

    private static boolean directCmsStream(Cms.Site site, String url) {
        if (Cms.isNetdiskSharePage(url)) return false;
        if (Cms.isDirectStreamUrl(url)) return true;
        if (site.requiresParser || !Cms.isMedia(url)) return false;
        String path = url.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
        return !path.endsWith(".html")
                && !path.endsWith(".htm")
                && !path.endsWith(".shtml")
                && !path.contains("/share/");
    }

    private static Cms.Line uniqueCmsLine(Cms.Video video, String name) {
        Cms.Line found = null;
        for (Cms.Line line : video.lines) {
            if (line == null || !name.equals(line.name)) continue;
            if (found != null) return null;
            found = line;
        }
        return found;
    }

    // A CMS direct link has no plugin player() to refresh it. Request the same detail once.
    // This runs before ordinary line failover, outside the cross-site search queue.
    private static boolean refreshRejectedCms(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode failed,
            int code,
            int status,
            int resume,
            Runnable fallback) {
        WatchHistory.Entry bookmark = a.historyFallbackBookmark;
        Cms.Line line = a.activeLine;
        if (status != 403
                || !PlaybackFailure.rejectedAtStart(code, status, a.prepared)
                || !site.supported()
                || !site.key.startsWith("ct@")
                || site.isNetdiskSite()
                || a.historyResumeRecovery != null
                || a.historyFallbackInFlight
                || video == null
                || video.id == null
                || video.id.trim().isEmpty()
                || bookmark != null && !matchesHistoryFallbackBookmark(a, bookmark, site, video)
                || failed != a.activeEpisode
                || failed == null
                || failed.media == null
                || !Cms.isHttp(failed.url)
                || !directCmsStream(site, failed.url)
                || line == null
                || line.name == null
                || line.name.trim().isEmpty()
                || uniqueCmsLine(video, line.name) != line
                || !PlaybackLineSelection.regularLine(line)
                || failed.media.optBoolean("_freshReResolve")) return false;
        // A first play or a manual episode change may have no history. Scope the refresh
        // to the explicit selection without creating a bookmark or starting a new search.
        WatchHistory.Entry selected = bookmark != null ? bookmark : new WatchHistory.Entry();
        if (bookmark == null) {
            selected.title = video.title;
            selected.line = line.name;
            selected.episode = failed.name;
            selected.index = line.episodes.indexOf(failed);
        }
        if (!matchesHistorySelection(video, line, failed, selected)
                || HistoryResumeMatcher.matchSelectedLine(video.title, line, failed, line)
                        != failed) return false;
        try {
            failed.media.put("_freshReResolve", true);
        } catch (org.json.JSONException invalid) {
            return false;
        }
        int screen = a.generation, serial = a.playbackResolveSerial, session = a.playbackSessionId;
        MoviePlayer player = a.player;
        TvSearchContext context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        long account = CloudTvTvStation.of(a).generation();
        long deadline = SystemClock.elapsedRealtime() + TvHistoryResumeRecovery.DETAIL_MS;
        class Refresh implements Runnable {
            Future<?> request;
            boolean finished;

            @Override
            public void run() {
                if (finished) return;
                if (request != null) request.cancel(true);
                finish(null);
            }

            void finish(Cms.Video fresh) {
                if (finished) return;
                finished = true;
                a.ui.removeCallbacks(this);
                if (screen != a.generation
                        || serial != a.playbackResolveSerial
                        || session != a.playbackSessionId
                        || player != a.player
                        || a.prepared
                        || a.isFinishing()
                        || a.isDestroyed()
                        || a.historyFallbackBookmark != bookmark
                        || a.activeLine != line
                        || a.activeEpisode != failed
                        || a.historyResumeRecovery != null
                        || a.historyFallbackInFlight
                        || !context.matches(a.config, a.privateMode, a.engineEpoch)
                        || account != CloudTvTvStation.of(a).generation()) return;
                FreshOriginalTarget target =
                        SystemClock.elapsedRealtime() < deadline
                                ? refreshedCmsTarget(site, video, fresh, line, failed, selected)
                                : null;
                if (target == null) {
                    fallback.run();
                    return;
                }
                MediaOptions.copyRecoveryState(failed, target.episode);
                a.resumeAt = Math.max(0, resume);
                rememberEpisodeOnBackStack(a, target.line, target.episode);
                resolveWithinPlayRequest(a, site, fresh, target.line, target.episode);
            }
        }
        Refresh refresh = new Refresh();
        if (a.playStatus != null) a.playStatus.setText(FRESH_RE_RESOLVE_STATUS_TEXT);
        a.ui.postDelayed(refresh, TvHistoryResumeRecovery.DETAIL_MS);
        try {
            refresh.request =
                    SourceController.loadDetail(
                            a,
                            site,
                            video.id,
                            refresh::finish,
                            error -> refresh.finish(null),
                            true,
                            true);
        } catch (java.util.concurrent.RejectedExecutionException unavailable) {
            refresh.finish(null);
        }
        return true;
    }

    static FreshOriginalTarget refreshedCmsTarget(
            Cms.Site site,
            Cms.Video video,
            Cms.Video fresh,
            Cms.Line line,
            Cms.Episode failed,
            WatchHistory.Entry bookmark) {
        if (fresh == null
                || !video.id.equals(fresh.id)
                || !TvHistoryResumeRecovery.sameWork(video, fresh)
                || !TvHistoryResumeRecovery.sameWork(
                        TvHistoryResumeRecovery.workFor(bookmark), fresh)) return null;
        if (uniqueCmsLine(video, line.name) != line
                || uniqueCmsLine(fresh, line.name) == null
                || HistoryResumeMatcher.matchSelectedLine(video.title, line, failed, line)
                        != failed) return null;
        FreshOriginalTarget target =
                resolveFreshOriginalTarget(
                        fresh, line, failed, line.name, failed.name, video.title);
        if (target.episode == null
                || isQrOrAuthPromptLine(target.line, target.episode)
                || conflictingEpisodeId(failed, target.episode)
                || !matchesHistorySelection(fresh, target.line, target.episode, bookmark))
            return null;
        String url = LocalProxy.rewrite(target.episode.url.trim());
        if (!Cms.isHttp(url) || !directCmsStream(site, url)) return null;
        // Fragments never reach HTTP. A changed query may carry a renewed signature.
        try {
            java.net.URI old = java.net.URI.create(failed.url.trim().split("#", 2)[0]).normalize();
            java.net.URI next = java.net.URI.create(url.split("#", 2)[0]).normalize();
            return old.equals(next) ? null : target;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static void triggerFreshOriginalLineReResolve(
            final MainActivity a,
            final int ticket,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Line origLine,
            final Cms.Episode origEp,
            final String failedResolvedUrl,
            final int resumePos) {
        final int serial = a.playbackResolveSerial;
        final String origLineName = origLine != null && origLine.name != null ? origLine.name : "";
        final String origEpName = origEp != null && origEp.name != null ? origEp.name : "";
        final int origEpIdx =
                (origLine != null && origLine.episodes != null && origEp != null)
                        ? origLine.episodes.indexOf(origEp)
                        : -1;
        a.resumeAt = Math.max(0, resumePos);
        if (a.playStatus != null) {
            a.playStatus.setText(FRESH_RE_RESOLVE_STATUS_TEXT);
        }
        final boolean tryFastPlayer =
                (origEp == null
                                || origEp.media == null
                                || !origEp.media.optBoolean("_fastPlayerReResolve", false))
                        && shouldAttemptFastPlayerReResolve(s, origLine, origEp, failedResolvedUrl);
        final DanmuOwnership.RequestContext fastDanmuCtx =
                tryFastPlayer ? beginDanmuContext(a, s, v, origLine, origEp, false) : null;
        Future<?> req =
                RequestScope.submit(
                        PLAYER_RESOLVE,
                        () -> {
                            // Fast path: for plugin/netdisk/proxy sources whose vod_id is still
                            // valid and only the short-lived stream URL expired or had a first-hit
                            // hiccup, re-call engine.player() directly (<1s) before clearing detail
                            // caches and doing a full detail()+search() roundtrip.
                            if (tryFastPlayer) {
                                try {
                                    String rawPlayer;
                                    DanmuOwnership.RequestContext prevScope =
                                            DanmuOwnership.GLOBAL.bindThreadScope(fastDanmuCtx);
                                    try {
                                        rawPlayer =
                                                TvWebsiteDriveAccess.player(
                                                        a, s, origLineName, origEp.url);
                                    } finally {
                                        DanmuOwnership.GLOBAL.restoreThreadScope(prevScope);
                                    }
                                    if (rawPlayer != null && !rawPlayer.trim().isEmpty()) {
                                        JSONObject fastJson = new JSONObject(rawPlayer);
                                        Cms.Episode fastCandidate =
                                                pluginEpisode(s, origEp, fastJson);
                                        if (isUsableFastPlayerReResolveResult(
                                                fastCandidate, failedResolvedUrl)) {
                                            MediaOptions.copyRecoveryState(origEp, fastCandidate);
                                            try {
                                                fastCandidate.media.put(
                                                        "_fastPlayerReResolve", true);
                                                fastCandidate.media.remove("_freshReResolve");
                                            } catch (Exception ignored) {
                                            }
                                            final Cms.Episode readyFastEp = fastCandidate;
                                            a.ui.post(
                                                    () -> {
                                                        if (ticket != a.generation
                                                                || serial != a.playbackResolveSerial
                                                                || a.isFinishing()) return;
                                                        if (origEp != null
                                                                && origEp.media != null) {
                                                            try {
                                                                origEp.media.put(
                                                                        "_fastPlayerReResolve",
                                                                        true);
                                                                origEp.media.remove(
                                                                        "_freshReResolve");
                                                            } catch (Exception ignored) {
                                                            }
                                                        }
                                                        a.resumeAt = Math.max(0, resumePos);
                                                        a.activeLine = origLine;
                                                        a.activeEpisode = origEp;
                                                        rememberEpisodeOnBackStack(
                                                                a, origLine, origEp);
                                                        openPlayer(a, s, v, readyFastEp);
                                                    });
                                            return;
                                        }
                                    }
                                } catch (Throwable fastErr) {
                                    boolean loginErr =
                                            fastErr instanceof LoginRequired
                                                    || PlaybackFailure.requiresNetdiskLogin(
                                                            fastErr.getMessage());
                                    if (loginErr) {
                                        final String loginMsg =
                                                fastErr.getMessage() == null
                                                        ? "网盘登录已过期，请重新扫码登录"
                                                        : fastErr.getMessage();
                                        a.ui.post(
                                                () -> {
                                                    if (ticket != a.generation
                                                            || serial != a.playbackResolveSerial
                                                            || a.isFinishing()) return;
                                                    clearPlaybackLoading(a);
                                                    failInPlaceSwitch(a, loginMsg);
                                                });
                                        return;
                                    }
                                    AppLog.w(
                                            "PlaybackController",
                                            "fast player() re-resolve fell back to fresh detail()",
                                            fastErr);
                                }
                            }
                            if (origEp != null && origEp.media != null) {
                                final Cms.Episode markOrig = origEp;
                                a.ui.post(
                                        () -> {
                                            if (ticket != a.generation
                                                    || serial != a.playbackResolveSerial
                                                    || a.isFinishing()) return;
                                            try {
                                                markOrig.media.put("_freshReResolve", true);
                                            } catch (Exception ignored) {
                                            }
                                        });
                            }
                            Cms.Video freshVideo = null;
                            Cms.Line freshLine = null;
                            Cms.Episode freshEp = null;
                            try {
                                if (v != null && v.id != null && !v.id.trim().isEmpty()) {
                                    String cacheKey =
                                            a.engineEpoch
                                                    + ":"
                                                    + s.key.length()
                                                    + ":"
                                                    + s.key
                                                    + v.id;
                                    a.detailCache.remove(cacheKey);
                                    SourceController.invalidateDetailDiskCache(a, s, v.id);
                                    String rawDetail = a.engine(s).detail(v.id);
                                    Cms.Listing listing = Cms.listing(rawDetail);
                                    if (!listing.videos.isEmpty()) {
                                        freshVideo = listing.videos.get(0);
                                        if (freshVideo.id == null || freshVideo.id.isEmpty()) {
                                            freshVideo.id = v.id;
                                        }
                                        if (freshVideo.title == null
                                                || freshVideo.title.isEmpty()) {
                                            freshVideo.title = v.title;
                                        }
                                        if (freshVideo.poster == null
                                                || freshVideo.poster.isEmpty()) {
                                            freshVideo.poster = v.poster;
                                        }
                                        if (!TvHistoryResumeRecovery.sameWork(v, freshVideo)) {
                                            freshVideo = null;
                                            throw new java.io.IOException("刷新的详情与当前作品不一致");
                                        }
                                        if (isGoProxyLineName(origLineName)
                                                && !isLoopbackPortReachable(10078)) {
                                            FreshOriginalTarget nonGo =
                                                    resolveFallbackNonGoSameDriveTarget(
                                                            freshVideo,
                                                            origLine,
                                                            origEp,
                                                            origLineName,
                                                            origEpName,
                                                            v.title);
                                            if (nonGo.line != null && nonGo.episode != null) {
                                                freshLine = nonGo.line;
                                                freshEp = nonGo.episode;
                                            }
                                        }
                                        if (freshLine == null || freshEp == null) {
                                            FreshOriginalTarget matched =
                                                    resolveFreshOriginalTarget(
                                                            freshVideo,
                                                            origLine,
                                                            origEp,
                                                            origLineName,
                                                            origEpName,
                                                            v.title);
                                            freshLine = matched.line;
                                            freshEp = matched.episode;
                                        }
                                        if ((freshLine == null || freshEp == null)
                                                && isGoProxyLineName(origLineName)) {
                                            FreshOriginalTarget nonGo =
                                                    resolveFallbackNonGoSameDriveTarget(
                                                            freshVideo,
                                                            origLine,
                                                            origEp,
                                                            origLineName,
                                                            origEpName,
                                                            v.title);
                                            if (nonGo.line != null && nonGo.episode != null) {
                                                freshLine = nonGo.line;
                                                freshEp = nonGo.episode;
                                            }
                                        }
                                        if (freshLine != null
                                                && freshEp != null
                                                && !freshVideo.lines.isEmpty()) {
                                            a.detailCache.put(cacheKey, rawDetail);
                                            SourceController.updateDetailDiskCache(
                                                    a, s, v.id, rawDetail);
                                        }
                                    }
                                }
                            } catch (Throwable err) {
                                AppLog.w(
                                        "PlaybackController",
                                        "fresh detail re-resolve failed, falling back to search/player()",
                                        err);
                            }
                            // If old vod_id failed, vanished, or returned the exact same expired
                            // episode URL, re-search the EXACT SAME site by title to obtain fresh
                            // vod_id & play URLs (fixing history stale-ID failures where searching
                            // the same site works!).
                            String origUrlNorm =
                                    origEp != null && origEp.url != null ? origEp.url.trim() : "";
                            boolean sameStaleDirectUrl =
                                    freshEp != null
                                            && freshEp.url != null
                                            && !origUrlNorm.isEmpty()
                                            && origUrlNorm.equals(freshEp.url.trim())
                                            && (s.supported()
                                                    || isUnreachableExternalLoopbackUrl(
                                                            origUrlNorm));
                            if ((freshVideo == null
                                            || freshLine == null
                                            || freshEp == null
                                            || sameStaleDirectUrl)
                                    && s != null
                                    && s.searchable
                                    && v != null
                                    && v.title != null
                                    && !v.title.trim().isEmpty()) {
                                Cms.Video searchedVideo =
                                        searchFreshVideoOnSameSite(a, s, v.title, v.id);
                                if (TvHistoryResumeRecovery.sameWork(v, searchedVideo)
                                        && searchedVideo.lines != null
                                        && !searchedVideo.lines.isEmpty()) {
                                    FreshOriginalTarget sMatch =
                                            resolveFreshOriginalTarget(
                                                    searchedVideo,
                                                    origLine,
                                                    origEp,
                                                    origLineName,
                                                    origEpName,
                                                    v.title);
                                    Cms.Line sLine = sMatch.line;
                                    Cms.Episode sEp = sMatch.episode;
                                    if ((sLine == null || sEp == null)
                                            && isGoProxyLineName(origLineName)) {
                                        FreshOriginalTarget nonGo =
                                                resolveFallbackNonGoSameDriveTarget(
                                                        searchedVideo,
                                                        origLine,
                                                        origEp,
                                                        origLineName,
                                                        origEpName,
                                                        v.title);
                                        if (nonGo.line != null && nonGo.episode != null) {
                                            sLine = nonGo.line;
                                            sEp = nonGo.episode;
                                        }
                                    }
                                    if (sLine == null || sEp == null) {
                                        WatchHistory.Entry synth = new WatchHistory.Entry();
                                        synth.title = v.title;
                                        synth.line = origLineName;
                                        synth.episode = origEpName;
                                        synth.index = Math.max(0, origEpIdx);
                                        HistoryResumeMatcher.EpisodeMatch hm =
                                                HistoryResumeMatcher.matchAlternativeEpisode(
                                                        searchedVideo, synth);
                                        if (hm != null
                                                && hm.line != null
                                                && hm.episode != null
                                                && !conflictingEpisodeId(origEp, hm.episode)
                                                && !isQrOrAuthPromptLine(hm.line, hm.episode)) {
                                            int origSeason =
                                                    TvSeriesScraper.extractSeasonNumber(origEpName);
                                            int candSeason =
                                                    TvSeriesScraper.extractSeasonNumber(
                                                            hm.episode.name);
                                            boolean seasonSafe =
                                                    origSeason <= 0
                                                            ? candSeason <= 1
                                                            : (candSeason == origSeason);
                                            if (seasonSafe) {
                                                sLine = hm.line;
                                                sEp = hm.episode;
                                            }
                                        }
                                    }
                                    if (sLine != null && sEp != null) {
                                        freshVideo = searchedVideo;
                                        freshLine = sLine;
                                        freshEp = sEp;
                                    }
                                }
                            }
                            final boolean refreshedDetailReturned = freshVideo != null;
                            if (refreshedDetailReturned && (freshLine == null || freshEp == null)) {
                                // Original line or episode vanished / could not be uniquely
                                // confirmed (e.g. wrong season or QR/netdisk backup occupying the
                                // old index); preserve saved progress and let the user retry or
                                // pick manually.
                                final String msg;
                                if (freshLine == null) {
                                    String missingLabel =
                                            origLineName.isEmpty()
                                                    ? "原线路"
                                                    : "原线路「" + origLineName + "」";
                                    msg = missingLabel + "已下线或更换，已保留观看进度，请重试或手动切换其他线路";
                                } else {
                                    String epLabel =
                                            origEpName.isEmpty()
                                                    ? "原剧集"
                                                    : "原剧集「" + origEpName + "」";
                                    msg = epLabel + "未能唯一确认或已下线，已保留观看进度，请重试或手动选集";
                                }
                                a.ui.post(
                                        () -> {
                                            if (ticket != a.generation
                                                    || serial != a.playbackResolveSerial
                                                    || a.isFinishing()) return;
                                            a.resumeAt = Math.max(0, resumePos);
                                            clearPlaybackLoading(a);
                                            if (tryHistoryCrossSourceFailover(
                                                    a, s, v, resumePos, "刷新后未能确认原剧集")) {
                                                releaseFailedVod(a, a.player);
                                                return;
                                            }
                                            if (a.playStatus != null) {
                                                a.playStatus.setText(msg);
                                            }
                                            if (a.playerChrome != null) {
                                                a.playerChrome.setTerminalError(msg);
                                            }
                                            if (a.playbackControls != null) {
                                                showControls(a, true);
                                            }
                                        });
                                return;
                            }
                            final Cms.Video targetVideo = freshVideo != null ? freshVideo : v;
                            final Cms.Line targetLine = freshLine != null ? freshLine : origLine;
                            final Cms.Episode targetEp = freshEp != null ? freshEp : origEp;
                            a.ui.post(
                                    () -> {
                                        if (ticket != a.generation
                                                || serial != a.playbackResolveSerial
                                                || a.isFinishing()) return;
                                        a.resumeAt = Math.max(0, resumePos);
                                        if (targetVideo != null
                                                && targetLine != null
                                                && targetEp != null) {
                                            MediaOptions.copyRecoveryState(origEp, targetEp);
                                            rememberEpisodeOnBackStack(a, targetLine, targetEp);
                                            resolveWithinPlayRequest(
                                                    a, s, targetVideo, targetLine, targetEp);
                                        }
                                    });
                        });
        a.pageRequests.add(req);
    }

    static final class FreshOriginalTarget {
        final Cms.Line line;
        final Cms.Episode episode;

        FreshOriginalTarget(Cms.Line line, Cms.Episode episode) {
            this.line = line;
            this.episode = episode;
        }
    }

    static FreshOriginalTarget resolveFreshOriginalTarget(
            Cms.Video freshVideo,
            Cms.Line origLine,
            Cms.Episode origEp,
            String origLineName,
            String origEpName,
            String originalTitle) {
        if (freshVideo == null || freshVideo.lines == null || freshVideo.lines.isEmpty()) {
            return new FreshOriginalTarget(null, null);
        }
        String cleanLineName = origLineName == null ? "" : origLineName.trim();
        String normOrigLine = normalizeLineIdentity(cleanLineName);
        Cms.Line freshLine = null;
        if (!cleanLineName.isEmpty()) {
            for (Cms.Line candLine : freshVideo.lines) {
                if (candLine != null
                        && cleanLineName.equals(candLine.name)
                        && !candLine.episodes.isEmpty()) {
                    freshLine = candLine;
                    break;
                }
            }
        }
        if (freshLine == null && !normOrigLine.isEmpty()) {
            for (Cms.Line candLine : freshVideo.lines) {
                if (candLine != null
                        && normOrigLine.equals(normalizeLineIdentity(candLine.name))
                        && !candLine.episodes.isEmpty()) {
                    freshLine = candLine;
                    break;
                }
            }
        }
        // NEVER fall back by old list index when origLineName vanished:
        // another line (e.g. QR/netdisk backup "优汐扫码") may now occupy the old index.
        if (freshLine == null || freshLine.episodes.isEmpty()) {
            return new FreshOriginalTarget(null, null);
        }
        String cleanEpName = origEpName == null ? "" : origEpName.trim();
        if (HistoryResumeMatcher.extractEpisodeNumber(cleanEpName) > 0) {
            // A rotated detail can reuse a file ID or index for another part/season.
            // Apply the same uniqueness and label rules as a fresh history open.
            Cms.Video scoped = new Cms.Video();
            scoped.title = freshVideo.title;
            scoped.lines.add(freshLine);
            WatchHistory.Entry bookmark = new WatchHistory.Entry();
            bookmark.title = originalTitle;
            bookmark.line = origLine != null ? origLine.name : cleanLineName;
            bookmark.episode = cleanEpName;
            HistoryResumeMatcher.EpisodeMatch match =
                    HistoryResumeMatcher.matchAlternativeEpisode(scoped, bookmark);
            return new FreshOriginalTarget(
                    freshLine,
                    match == null || conflictingEpisodeId(origEp, match.episode)
                            ? null
                            : match.episode);
        }
        Cms.Episode freshEp = null;
        String origStableId = extractStableEpisodeId(origEp);
        if (!origStableId.isEmpty()) {
            List<Cms.Episode> byId = new ArrayList<>();
            for (Cms.Episode candEp : freshLine.episodes) {
                if (candEp != null && origStableId.equals(extractStableEpisodeId(candEp))) {
                    byId.add(candEp);
                }
            }
            if (byId.size() == 1) {
                freshEp = byId.get(0);
            }
        }
        String normOrigEp = normalizeLineIdentity(cleanEpName);
        if (freshEp == null && !cleanEpName.isEmpty()) {
            List<Cms.Episode> exactMatches = new ArrayList<>();
            for (Cms.Episode candEp : freshLine.episodes) {
                if (candEp != null && cleanEpName.equals(candEp.name)) {
                    exactMatches.add(candEp);
                }
            }
            if (exactMatches.size() == 1) {
                freshEp = exactMatches.get(0);
            }
        }
        if (freshEp == null && !normOrigEp.isEmpty()) {
            List<Cms.Episode> normMatches = new ArrayList<>();
            for (Cms.Episode candEp : freshLine.episodes) {
                if (candEp != null && normOrigEp.equals(normalizeLineIdentity(candEp.name))) {
                    normMatches.add(candEp);
                }
            }
            if (normMatches.size() == 1) {
                freshEp = normMatches.get(0);
            }
        }
        if (freshEp != null && !Cms.hasEpisodeTarget(freshEp.url)) freshEp = null;
        return new FreshOriginalTarget(freshLine, freshEp);
    }

    private static boolean conflictingEpisodeId(Cms.Episode original, Cms.Episode candidate) {
        String prior = extractStableEpisodeId(original);
        String current = extractStableEpisodeId(candidate);
        if (prior.isEmpty() || current.isEmpty()) return false;
        if (!prior.equals(current)) return true;
        // Check secondary file metadata too. An episode can keep its ID across different cuts.
        for (String[] aliases : EPISODE_ID_FIELDS) {
            String known = "";
            for (Cms.Episode item : new Cms.Episode[] {original, candidate}) {
                for (String key : aliases) {
                    String value = Cms.optSafeString(item.media, key, "").trim();
                    if (value.isEmpty()) continue;
                    if (!known.isEmpty() && !value.equals(known)) return true;
                    known = value;
                }
            }
        }
        return false;
    }

    private static final String[][] EPISODE_ID_FIELDS = {
        {"episode_id", "episodeId"}, {"file_id", "fileId"}, {"fid"}, {"share_file_id"}
    };

    static String extractStableEpisodeId(Cms.Episode ep) {
        if (ep == null || ep.media == null) return "";
        for (String[] aliases : EPISODE_ID_FIELDS) {
            for (String key : aliases) {
                String val = Cms.optSafeString(ep.media, key, "").trim();
                if (!val.isEmpty()) return aliases[0].replace("_", "") + ":" + val;
            }
        }
        return "";
    }

    static String normalizeLineIdentity(String name) {
        if (name == null) return "";
        return name.trim().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static Cms.Episode findMatchingEpisode(
            Cms.Line targetLine, Cms.Line fromLine, Cms.Episode ep) {
        if (fromLine == null
                || targetLine == null
                || ep == null
                || !PlaybackLineSelection.sameLineEdition(fromLine.name, targetLine.name, ep.name))
            return null;
        return PlaybackLineSelection.matching(targetLine, ep);
    }

    static DanmuOwnership.RequestContext beginDanmuContext(
            MainActivity a,
            Cms.Site s,
            Cms.Video v,
            Cms.Line line,
            Cms.Episode ep,
            boolean isSwitch) {
        String siteKey = s != null && s.key != null ? s.key : "";
        String vid = v != null && v.id != null ? v.id : "";
        String lineName = line != null && line.name != null ? line.name : "";
        String epName = ep != null && ep.name != null ? ep.name : "";
        String epUrl = ep != null && ep.url != null ? ep.url : "";
        int epIdx = (line != null && ep != null) ? line.episodes.indexOf(ep) : -1;
        DanmuOwnership.RequestContext ctx =
                DanmuOwnership.GLOBAL.beginResolve(
                        siteKey, vid, lineName, epName, epUrl, epIdx, isSwitch);
        if (a != null) {
            a.activeDanmuContext = ctx;
        }
        return ctx;
    }

    static DanmuOwnership.RequestContext ensureDanmuContext(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        String siteKey = s != null && s.key != null ? s.key : "";
        String vid = v != null && v.id != null ? v.id : "";
        String lineName = line != null && line.name != null ? line.name : "";
        String epName = ep != null && ep.name != null ? ep.name : "";
        String epUrl = ep != null && ep.url != null ? ep.url : "";
        int epIdx = (line != null && ep != null) ? line.episodes.indexOf(ep) : -1;
        DanmuOwnership.RequestContext ctx =
                DanmuOwnership.GLOBAL.ensureActiveContext(
                        siteKey, vid, lineName, epName, epUrl, epIdx);
        if (a != null) {
            a.activeDanmuContext = ctx;
        }
        return ctx;
    }

    static void resolvePlayer(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        resolvePlayer(a, s, v, line, ep, false);
    }

    private static void resolvePlayer(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep, boolean quiet) {
        if (a.playbackLoading != null && !s.supported()) return;
        TvHistoryResumeRecovery recovery = a.historyResumeRecovery;
        if (recovery != null && !recovery.matches(s.key, v.id, line, ep)) {
            if (recovery.timeout != null) a.ui.removeCallbacks(recovery.timeout);
            a.historyResumeRecovery = null;
        }
        finishAndFlushSeek(a);
        a.quietResolveGeneration = quiet ? a.generation : -1;
        a.playbackResolveSerial++;
        MediaOptions.copyRecoveryState(null, ep);
        resolveWithinPlayRequest(a, s, v, line, ep);
    }

    private static void resolveWithinPlayRequest(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        // Automatic fallback bypasses changeEpisode. Save and detach the failed
        // player before replacing its line identity, even if resolution fails.
        if (a.player != null
                && a.isTvDevice()
                && a.current != null
                && a.current.player
                && !a.miniMode
                && !a.isLive()
                && !a.isCast()
                && !"live".equals(s.key)
                && (a.activeLine != line || a.activeEpisode != ep)) {
            prepareInPlaceSwitch(a, line, ep);
        }
        if (a.historyResumeRecovery != null
                && !a.historyResumeRecovery.follow(s, v, line, ep)
                && CatalogScreen.retryHistoryResumeStartup(a, s, v)) return;
        clearMismatchedHistoryMigration(a, s, v);
        if (a.miniMode) {
            a.changingMiniEpisode = true;
            showEpisodeDetails(a, s, v);
        }
        boolean switchingExisting =
                a.activeDanmuContext != null
                        || (a.activeEpisode != null && a.activeEpisode != ep)
                        || (a.activeLine != null && a.activeLine != line);
        final DanmuOwnership.RequestContext resolveDanmuCtx =
                beginDanmuContext(a, s, v, line, ep, switchingExisting);
        a.activeLine = line;
        a.activeEpisode = ep;
        if (a.resumeAt == 0
                && a.prefs.getBoolean("cloudtv.resume", true)
                && line != null
                && ep != null) {
            int position =
                    ViewingLibrary.resume(
                            a, s.key, v.id, ep.name, Math.max(0, line.episodes.indexOf(ep)));
            if (position > 0) a.resumeAt = position;
        }
        if (a.resumeAt == 0 && a.prefs.getBoolean("cloudtv.resume", true)) {
            TvCrossSourceHistoryMerger.EpisodeResumeMatch savedMatch =
                    lookupSavedBookmarkResult(a, s, v, line, ep);
            if (savedMatch != null && savedMatch.resumePositionMs > 0) {
                a.resumeAt = savedMatch.resumePositionMs;
            }
        }
        a.tvDanmu.warm(resolveDanmuCtx, s, v, line, ep, a.resumeAt);
        // A personal file has already resolved to an account-bound local stream. Never
        // forward the private lease to a source plugin or a website parser.
        if ("cloudlib://quark".equals(s.api) || "cloudlib://uc".equals(s.api)) {
            if (TvCloudShareResolver.isActiveLeaseUrl(ep.url)) openPlayer(a, s, v, ep);
            else failInPlaceSwitch(a, "网盘播放地址已过期，请返回目录重新打开");
            return;
        }
        if (s.supported()) {
            String rewrittenEpUrl = LocalProxy.rewrite(ep.url);
            if (directCmsStream(s, rewrittenEpUrl)) {
                openPlayer(a, s, v, ep);
                return;
            }
            if (v != null && v.lines != null) {
                java.util.Set<String> triedLines = readTriedLineNames(ep, line);
                for (Cms.Line sibling : TvRouteHistory.prioritize(a, s, v, ep, v.lines)) {
                    if (sibling == null
                            || sibling == line
                            || (sibling.name != null && triedLines.contains(sibling.name.trim())))
                        continue;
                    Cms.Episode match = PlaybackLineSelection.matchBackup(v, line, ep, sibling);
                    if (match != null
                            && Cms.isDirectStreamUrl(LocalProxy.rewrite(match.url))
                            && TvPlaybackRecovery.allowBackup(a, s)
                            && TvPlaybackRecovery.budget(ep, 0, true)) {
                        MediaOptions.copyRecoveryState(ep, match);
                        try {
                            match.media.put("_lineHopCount", ep.media.optInt("_lineHopCount") + 1);
                        } catch (org.json.JSONException invalid) {
                            continue;
                        }
                        recordTriedLineNames(match, triedLines);
                        if (a.historyResumeRecovery != null
                                && !a.historyResumeRecovery.follow(s, v, sibling, match)) continue;
                        a.activeLine = sibling;
                        a.activeEpisode = match;
                        beginDanmuContext(a, s, v, sibling, match, true);
                        rememberEpisodeOnBackStack(a, sibling, match);
                        openPlayer(a, s, v, match);
                        return;
                    }
                }
            }
            resolveCmsWithParser(a, s, v, ep, s.playUrl);
            return;
        }
        if (a.playbackLoading != null) return;
        showPlaybackLoading(a);
        PluginDialogStyler.watch(a);
        final int serial = a.playbackResolveSerial, ticket = a.generation;
        final TvRouteHistory.Scope resolveNetwork = new TvRouteHistory.Scope(a);
        final boolean verifiedBackup = a.historyResumeRecovery != null;
        Future<?> request =
                RequestScope.submit(
                        PLAYER_RESOLVE,
                        () -> {
                            try {
                                Cms.Site targetSite = s;
                                Cms.Line chosenLine = line;
                                Cms.Episode chosenEp = ep;
                                java.util.Set<String> triedSibs = readTriedLineNames(ep, line);
                                // Proactive dead-GO-proxy bypass: on 32-bit TVs where aliproxy
                                // (127.0.0.1:10078) cannot execute, GO原画 lines return local
                                // proxy URLs that immediately fail with ECONNREFUSED. Prefer the
                                // reachable same-drive non-GO sibling line up front so playback
                                // starts cleanly without flashing "播放地址已失效".
                                if (isDeadGoProxyLine(chosenLine)
                                        && v != null
                                        && v.lines != null
                                        && v.lines.size() > 1) {
                                    String deadFam = extractCloudDriveFamily(chosenLine.name);
                                    for (Cms.Line altLine :
                                            rankSiblingFallbackLines(s, chosenLine, v.lines)) {
                                        if (altLine == null
                                                || altLine == chosenLine
                                                || altLine.episodes == null
                                                || altLine.episodes.isEmpty()) {
                                            continue;
                                        }
                                        if ((altLine.name != null
                                                        && triedSibs.contains(altLine.name.trim()))
                                                || isGoProxyLineName(altLine.name)
                                                || !deadFam.equals(
                                                        extractCloudDriveFamily(altLine.name))) {
                                            continue;
                                        }
                                        Cms.Episode altEp =
                                                findMatchingEpisode(altLine, chosenLine, chosenEp);
                                        if (altEp != null
                                                && altEp.url != null
                                                && !altEp.url.trim().isEmpty()
                                                && canAutoHopToLine(
                                                        s, chosenLine, altLine, altEp)) {
                                            chosenLine = altLine;
                                            chosenEp = altEp;
                                            break;
                                        }
                                    }
                                }
                                String targetFlag = chosenLine != null ? chosenLine.name : "";
                                String targetId = chosenEp.url != null ? chosenEp.url : "";
                                if (targetId.regionMatches(true, 0, "push://", 0, 7)) {
                                    Cms.Site pushSite = findPushSite(a);
                                    if (pushSite != null) {
                                        targetSite = pushSite;
                                        String pushTarget = targetId.substring(7);
                                        Cms.Listing pushList =
                                                Cms.listing(a.engine(pushSite).detail(pushTarget));
                                        if (!pushList.videos.isEmpty()
                                                && !pushList.videos.get(0).lines.isEmpty()
                                                && !pushList.videos
                                                        .get(0)
                                                        .lines
                                                        .get(0)
                                                        .episodes
                                                        .isEmpty()) {
                                            Cms.Line pLine = pushList.videos.get(0).lines.get(0);
                                            targetFlag = pLine.name;
                                            targetId = pLine.episodes.get(0).url;
                                        }
                                    }
                                }
                                JSONObject result = null;
                                Cms.Episode resolvedCandidate = null;
                                Exception primaryError = null;
                                PlayerProbeBudget probes =
                                        new PlayerProbeBudget(
                                                TvPlaybackRecovery.allowBackup(a, s)
                                                        ? ep.media.optInt("_lineHopCount", 0)
                                                        : MAX_BACKUP_LINES);
                                probes.remember(targetSite, targetFlag, targetId);
                                try {
                                    DanmuOwnership.RequestContext prevScope =
                                            DanmuOwnership.GLOBAL.bindThreadScope(resolveDanmuCtx);
                                    try {
                                        result =
                                                new JSONObject(
                                                        TvWebsiteDriveAccess.player(
                                                                a,
                                                                targetSite,
                                                                targetFlag,
                                                                targetId));
                                    } finally {
                                        DanmuOwnership.GLOBAL.restoreThreadScope(prevScope);
                                    }
                                    resolvedCandidate = pluginEpisode(targetSite, chosenEp, result);
                                    if (resolvedCandidate.url.regionMatches(
                                            true, 0, "push://", 0, 7)) {
                                        Cms.Site pushSite = findPushSite(a);
                                        if (pushSite != null) {
                                            String pushTarget = resolvedCandidate.url.substring(7);
                                            Cms.Listing pushList =
                                                    Cms.listing(
                                                            a.engine(pushSite).detail(pushTarget));
                                            if (!pushList.videos.isEmpty()
                                                    && !pushList.videos.get(0).lines.isEmpty()
                                                    && !pushList.videos
                                                            .get(0)
                                                            .lines
                                                            .get(0)
                                                            .episodes
                                                            .isEmpty()) {
                                                Cms.Line pLine =
                                                        pushList.videos.get(0).lines.get(0);
                                                if (!probes.remember(
                                                        pushSite,
                                                        pLine.name,
                                                        pLine.episodes.get(0).url)) {
                                                    throw new java.io.IOException(
                                                            "此剧集的推送播放地址无效或重复");
                                                }
                                                JSONObject pushRes;
                                                DanmuOwnership.RequestContext prevPushScope =
                                                        DanmuOwnership.GLOBAL.bindThreadScope(
                                                                resolveDanmuCtx);
                                                try {
                                                    pushRes =
                                                            new JSONObject(
                                                                    TvWebsiteDriveAccess.player(
                                                                            a,
                                                                            pushSite,
                                                                            pLine.name,
                                                                            pLine.episodes.get(0)
                                                                                    .url));
                                                } finally {
                                                    DanmuOwnership.GLOBAL.restoreThreadScope(
                                                            prevPushScope);
                                                }
                                                resolvedCandidate =
                                                        pluginEpisode(pushSite, chosenEp, pushRes);
                                                result = pushRes;
                                            }
                                        }
                                    }
                                } catch (Throwable e) {
                                    if (targetSite.api != null
                                            && targetSite.api.startsWith(
                                                    com.pilipala.emby.EmbyLibrary.PREFIX)
                                            && e instanceof Exception) throw (Exception) e;
                                    propagateLoginRequired(e);
                                    primaryError =
                                            e instanceof Exception
                                                    ? (Exception) e
                                                    : new java.io.IOException(
                                                            "运行环境或扩展异常："
                                                                    + e.getClass().getSimpleName(),
                                                            e);
                                }

                                boolean primaryPlayable =
                                        resolvedCandidate != null
                                                && resolvedCandidate.url != null
                                                && !resolvedCandidate.url.trim().isEmpty()
                                                && ((result != null
                                                                && (result.optInt("parse", 0) != 0
                                                                        || result.optInt("jx", 0)
                                                                                != 0))
                                                        || ((Cms.isMedia(
                                                                                resolvedCandidate
                                                                                        .url.trim())
                                                                        || resolvedCandidate
                                                                                .url
                                                                                .trim()
                                                                                .startsWith(
                                                                                        "magnet:?"))
                                                                && ensureReachablePlayableUrl(
                                                                        targetSite,
                                                                        resolvedCandidate)));
                                if (!primaryPlayable
                                        && !verifiedBackup
                                        && s != null
                                        && !"live".equals(s.key)
                                        && v != null
                                        && v.id != null
                                        && !v.id.trim().isEmpty()
                                        && !"0".equals(v.id.trim())
                                        && !"1".equals(v.id.trim())) {
                                    // Netdisk/CMS/Spider detail URLs may carry short-lived tokens;
                                    // invalidate stale cache and do one live detail refresh first.
                                    try {
                                        String dCacheKey =
                                                a.engineEpoch
                                                        + ":"
                                                        + s.key.length()
                                                        + ":"
                                                        + s.key
                                                        + v.id.trim();
                                        a.detailCache.remove(dCacheKey);
                                        SourceController.invalidateDetailDiskCache(
                                                a, s, v.id.trim());
                                        Cms.Listing freshList =
                                                Cms.listing(a.engine(s).detail(v.id.trim()));
                                        if (!freshList.videos.isEmpty()) {
                                            Cms.Video freshVideo = freshList.videos.get(0);
                                            if (!TvDetailHost.detailMatchesListing(v, freshVideo)
                                                    || !TvHistoryResumeRecovery.sameWork(
                                                            v, freshVideo))
                                                throw new java.io.IOException("刷新详情时作品不一致");
                                            FreshOriginalTarget freshTarget =
                                                    resolveFreshOriginalTarget(
                                                            freshVideo,
                                                            line,
                                                            chosenEp,
                                                            line != null ? line.name : "",
                                                            chosenEp != null ? chosenEp.name : "",
                                                            v.title);
                                            if (freshTarget != null
                                                    && freshTarget.line != null
                                                    && freshTarget.episode != null
                                                    && probes.remember(
                                                            s,
                                                            freshTarget.line.name,
                                                            freshTarget.episode.url)) {
                                                DanmuOwnership.RequestContext freshCtx =
                                                        beginDanmuContext(
                                                                a,
                                                                s,
                                                                freshVideo,
                                                                freshTarget.line,
                                                                freshTarget.episode,
                                                                true);
                                                DanmuOwnership.RequestContext prevFreshScope =
                                                        DanmuOwnership.GLOBAL.bindThreadScope(
                                                                freshCtx);
                                                JSONObject freshRes;
                                                try {
                                                    freshRes =
                                                            new JSONObject(
                                                                    TvWebsiteDriveAccess.player(
                                                                            a,
                                                                            s,
                                                                            freshTarget.line.name,
                                                                            freshTarget
                                                                                    .episode
                                                                                    .url));
                                                } finally {
                                                    DanmuOwnership.GLOBAL.restoreThreadScope(
                                                            prevFreshScope);
                                                }
                                                Cms.Episode freshResolved =
                                                        pluginEpisode(
                                                                s, freshTarget.episode, freshRes);
                                                String freshUrl =
                                                        freshResolved.url == null
                                                                ? ""
                                                                : freshResolved.url.trim();
                                                if (!freshUrl.isEmpty()
                                                        && ((freshRes.optInt("parse", 0) != 0
                                                                        || freshRes.optInt("jx", 0)
                                                                                != 0)
                                                                || ((Cms.isMedia(freshUrl)
                                                                                || freshUrl
                                                                                        .startsWith(
                                                                                                "magnet:?"))
                                                                        && ensureReachablePlayableUrl(
                                                                                s,
                                                                                freshResolved)))) {
                                                    result = freshRes;
                                                    resolvedCandidate = freshResolved;
                                                    chosenLine = freshTarget.line;
                                                    chosenEp = freshTarget.episode;
                                                    primaryError = null;
                                                    primaryPlayable = true;
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                        propagateLoginRequired(ignored);
                                    }
                                }
                                boolean canSearch =
                                        !verifiedBackup
                                                && s != null
                                                && !"live".equals(s.key)
                                                && s.searchable
                                                && v != null
                                                && v.title != null
                                                && !v.title.trim().isEmpty();
                                if (!primaryPlayable
                                        && v != null
                                        && v.lines != null
                                        && v.lines.size() > 1) {
                                    if (chosenLine != null && chosenLine.name != null) {
                                        triedSibs.add(chosenLine.name.trim());
                                    }
                                    List<Cms.Line> rankedSibs =
                                            PlaybackLineSelection.decoderOrder(
                                                    TvRouteHistory.prioritize(
                                                            a,
                                                            s,
                                                            v,
                                                            ep,
                                                            rankSiblingFallbackLines(
                                                                    s, line, v.lines)),
                                                    ep.media.optBoolean("_watchDecoderFailed"));
                                    for (int tier = 0; tier < 2 && !primaryPlayable; tier++) {
                                        for (Cms.Line altLine : rankedSibs) {
                                            if (!probes.hasBackup(canSearch)) break;
                                            if (altLine == null
                                                    || altLine == line
                                                    || altLine == chosenLine
                                                    || altLine.episodes.isEmpty()) {
                                                continue;
                                            }
                                            String altName =
                                                    altLine.name == null ? "" : altLine.name.trim();
                                            if (!altName.isEmpty() && triedSibs.contains(altName)) {
                                                continue;
                                            }
                                            Cms.Episode altEp =
                                                    PlaybackLineSelection.matchBackup(
                                                            v, line, ep, altLine);
                                            if (altEp == null || altEp.url == null) continue;
                                            boolean allowed =
                                                    tier == 0
                                                            ? canAutoHopToLine(
                                                                    s, line, altLine, altEp)
                                                            : canAutoHopCrossDriveFallback(
                                                                    s, line, altLine, altEp);
                                            if (!allowed
                                                    || !probes.takeBackup(
                                                            s, altLine.name, altEp.url, canSearch))
                                                continue;
                                            if (!altName.isEmpty()) triedSibs.add(altName);
                                            try {
                                                DanmuOwnership.RequestContext altCtx =
                                                        beginDanmuContext(
                                                                a, s, v, altLine, altEp, true);
                                                DanmuOwnership.RequestContext prevAltScope =
                                                        DanmuOwnership.GLOBAL.bindThreadScope(
                                                                altCtx);
                                                JSONObject altRes;
                                                try {
                                                    altRes =
                                                            new JSONObject(
                                                                    TvWebsiteDriveAccess.player(
                                                                            a,
                                                                            s,
                                                                            altLine.name,
                                                                            altEp.url));
                                                } finally {
                                                    DanmuOwnership.GLOBAL.restoreThreadScope(
                                                            prevAltScope);
                                                }
                                                Cms.Episode altResolved =
                                                        pluginEpisode(s, altEp, altRes);
                                                String altUrl =
                                                        altResolved.url == null
                                                                ? ""
                                                                : altResolved.url.trim();
                                                if (!altUrl.isEmpty()
                                                        && ((altRes.optInt("parse", 0) != 0
                                                                        || altRes.optInt("jx", 0)
                                                                                != 0)
                                                                || ((Cms.isMedia(altUrl)
                                                                                || altUrl
                                                                                        .startsWith(
                                                                                                "magnet:?"))
                                                                        && ensureReachablePlayableUrl(
                                                                                s, altResolved)))) {
                                                    result = altRes;
                                                    resolvedCandidate = altResolved;
                                                    chosenLine = altLine;
                                                    chosenEp = altEp;
                                                    primaryError = null;
                                                    primaryPlayable = true;
                                                    break;
                                                }
                                            } catch (Throwable ignored) {
                                                propagateLoginRequired(ignored);
                                            }
                                        }
                                    }
                                }
                                if (!primaryPlayable && canSearch) {
                                    // Same-site search rebind: when history's saved vod_id rotated
                                    // or expired on the exact same site, searching by title gets
                                    // the fresh vod_id & playable URLs without leaving the site!
                                    try {
                                        Cms.Video searchedVideo =
                                                searchFreshVideoOnSameSite(a, s, v.title, v.id);
                                        if (TvHistoryResumeRecovery.sameWork(v, searchedVideo)
                                                && searchedVideo.lines != null
                                                && !searchedVideo.lines.isEmpty()) {
                                            String origLName = line != null ? line.name : "";
                                            String origEName =
                                                    chosenEp != null ? chosenEp.name : "";
                                            FreshOriginalTarget sTarget =
                                                    resolveFreshOriginalTarget(
                                                            searchedVideo,
                                                            line,
                                                            chosenEp,
                                                            origLName,
                                                            origEName,
                                                            v.title);
                                            List<Cms.Line> tryLines = new ArrayList<>();
                                            if (sTarget.line != null && sTarget.episode != null) {
                                                tryLines.add(sTarget.line);
                                            }
                                            for (Cms.Line rl :
                                                    rankSiblingFallbackLines(
                                                            s, line, searchedVideo.lines)) {
                                                if (rl != null && !tryLines.contains(rl)) {
                                                    tryLines.add(rl);
                                                }
                                            }
                                            for (Cms.Line candLine : tryLines) {
                                                if (!probes.hasBackup(false)) break;
                                                if (candLine == null
                                                        || triedSibs.contains(
                                                                PlaybackLineSelection.lineKey(
                                                                        candLine))
                                                        || candLine.episodes == null
                                                        || candLine.episodes.isEmpty()) {
                                                    continue;
                                                }
                                                Cms.Episode candEp =
                                                        candLine == sTarget.line
                                                                ? sTarget.episode
                                                                : findMatchingEpisode(
                                                                        candLine, line, chosenEp);
                                                if (candEp == null
                                                        || candEp.url == null
                                                        || isQrOrAuthPromptLine(candLine, candEp)
                                                        || !probes.takeBackup(
                                                                s,
                                                                candLine.name,
                                                                candEp.url,
                                                                false)) {
                                                    continue;
                                                }
                                                try {
                                                    DanmuOwnership.RequestContext sCtx =
                                                            beginDanmuContext(
                                                                    a,
                                                                    s,
                                                                    searchedVideo,
                                                                    candLine,
                                                                    candEp,
                                                                    true);
                                                    DanmuOwnership.RequestContext prevSScope =
                                                            DanmuOwnership.GLOBAL.bindThreadScope(
                                                                    sCtx);
                                                    JSONObject sRes;
                                                    try {
                                                        sRes =
                                                                new JSONObject(
                                                                        TvWebsiteDriveAccess.player(
                                                                                a,
                                                                                s,
                                                                                candLine.name,
                                                                                candEp.url));
                                                    } finally {
                                                        DanmuOwnership.GLOBAL.restoreThreadScope(
                                                                prevSScope);
                                                    }
                                                    Cms.Episode sResolved =
                                                            pluginEpisode(s, candEp, sRes);
                                                    String sUrl =
                                                            sResolved.url == null
                                                                    ? ""
                                                                    : sResolved.url.trim();
                                                    if (!sUrl.isEmpty()
                                                            && ((sRes.optInt("parse", 0) != 0
                                                                            || sRes.optInt("jx", 0)
                                                                                    != 0)
                                                                    || ((Cms.isMedia(sUrl)
                                                                                    || sUrl
                                                                                            .startsWith(
                                                                                                    "magnet:?"))
                                                                            && ensureReachablePlayableUrl(
                                                                                    s,
                                                                                    sResolved)))) {
                                                        if (searchedVideo.id != null
                                                                && !searchedVideo
                                                                        .id
                                                                        .trim()
                                                                        .isEmpty()) {
                                                            v.id = searchedVideo.id.trim();
                                                        }
                                                        v.lines.clear();
                                                        v.lines.addAll(searchedVideo.lines);
                                                        v.embyItemOrder.clear();
                                                        v.embyItemOrder.addAll(
                                                                searchedVideo.embyItemOrder);
                                                        result = sRes;
                                                        resolvedCandidate = sResolved;
                                                        chosenLine = candLine;
                                                        chosenEp = candEp;
                                                        primaryError = null;
                                                        primaryPlayable = true;
                                                        break;
                                                    }
                                                } catch (Throwable ignored) {
                                                    propagateLoginRequired(ignored);
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                        propagateLoginRequired(ignored);
                                    }
                                }
                                if (primaryError != null && resolvedCandidate == null) {
                                    throw primaryError;
                                }
                                if (!primaryPlayable
                                        && resolvedCandidate != null
                                        && isUnreachableExternalLoopbackUrl(
                                                resolvedCandidate.url)) {
                                    throw new java.io.IOException("此剧集的本地播放代理未响应，请重试或切换线路");
                                }
                                final JSONObject finalResult =
                                        result != null ? result : new JSONObject();
                                final Cms.Episode resolved =
                                        resolvedCandidate != null
                                                ? resolvedCandidate
                                                : MediaOptions.episode(
                                                        targetSite, chosenEp, finalResult);
                                final Cms.Line finalLine = chosenLine;
                                final Cms.Episode finalEp = chosenEp;
                                final boolean switchedLine =
                                        chosenLine != line && chosenLine != null;
                                a.ui.post(
                                        () -> {
                                            if (serial != a.playbackResolveSerial
                                                    || ticket != a.generation
                                                    || a.isFinishing()) {
                                                JSONObject unused =
                                                        resolved.media.optJSONObject("embySession");
                                                if (unused != null
                                                        && s != null
                                                        && s.api != null
                                                        && s.api.startsWith(
                                                                com.pilipala.emby.EmbyLibrary
                                                                        .PREFIX))
                                                    try {
                                                        com.pilipala.emby.EmbyAccounts.open(
                                                                        a, s.api)
                                                                .track(unused)
                                                                .stop(0);
                                                    } catch (Exception ignored) {
                                                    }
                                                return;
                                            }
                                            try {
                                                MediaOptions.copyRecoveryState(ep, finalEp);
                                                if (switchedLine) {
                                                    if (ep != null
                                                            && !looksLikeNetdiskLine(
                                                                    s, line, ep.url)) {
                                                        TvRouteHistory.unresolved(
                                                                a,
                                                                s,
                                                                v,
                                                                line,
                                                                ep,
                                                                resolveNetwork.networkIfCurrent(a));
                                                    }
                                                    finalEp.media.put(
                                                            "_lineHopCount",
                                                            Math.max(1, probes.backups));
                                                }
                                                recordTriedLineNames(finalEp, triedSibs);
                                                MediaOptions.copyRecoveryState(finalEp, resolved);
                                                if (switchedLine) {
                                                    if (a.historyResumeRecovery != null
                                                            && !a.historyResumeRecovery.follow(
                                                                    s, v, finalLine, finalEp)) {
                                                        clearPlaybackLoading(a);
                                                        if (!CatalogScreen
                                                                .retryHistoryResumeStartup(a, s, v))
                                                            failInPlaceSwitch(a, "未能确认同季同集，请重新选集");
                                                        return;
                                                    }
                                                    a.activeLine = finalLine;
                                                    a.activeEpisode = finalEp;
                                                    a.toast("当前线路响应异常，已自动切换至 " + finalLine.name);
                                                }
                                                String url =
                                                        resolved.url == null
                                                                ? ""
                                                                : resolved.url.trim();
                                                String sourceMessage =
                                                        MediaOptions.playerMessage(finalResult);
                                                boolean netdisk =
                                                        looksLikeNetdiskLine(
                                                                s, finalLine, finalEp.url);
                                                boolean requiresLogin =
                                                        netdisk
                                                                && PlaybackFailure
                                                                        .requiresNetdiskLogin(
                                                                                sourceMessage);
                                                if (url.isEmpty()
                                                        && sourceMessage.isEmpty()
                                                        && finalEp.url != null) {
                                                    String fallbackEpUrl =
                                                            LocalProxy.rewrite(finalEp.url.trim());
                                                    if ((Cms.isMedia(fallbackEpUrl)
                                                                    && !Cms.isNetdiskSharePage(
                                                                            fallbackEpUrl))
                                                            || fallbackEpUrl.startsWith(
                                                                    "magnet:?")) {
                                                        url = fallbackEpUrl;
                                                        resolved.url = fallbackEpUrl;
                                                    }
                                                }
                                                if (!url.isEmpty()
                                                        && (finalResult.optInt("parse", 0) != 0
                                                                || finalResult.optInt("jx", 0)
                                                                        != 0)) {
                                                    String playPrefix =
                                                            finalResult.optString(
                                                                    "playUrl", s.playUrl);
                                                    if ((playPrefix == null || playPrefix.isEmpty())
                                                            && a.config != null
                                                            && !a.config.parses.isEmpty()) {
                                                        clearPlaybackLoading(a);
                                                        resolveCmsWithParser(a, s, v, resolved, "");
                                                        return;
                                                    }
                                                    resolveWebPage(a, s, v, resolved, playPrefix);
                                                    return;
                                                }
                                                clearPlaybackLoading(a);
                                                if (url.isEmpty()) {
                                                    a.changingMiniEpisode = false;
                                                    if (!requiresLogin && !netdisk) {
                                                        TvRouteHistory.unresolved(
                                                                a,
                                                                s,
                                                                v,
                                                                finalLine,
                                                                finalEp,
                                                                resolveNetwork.networkIfCurrent(a));
                                                    }
                                                    if (!requiresLogin
                                                            && tryHistoryCrossSourceFailover(
                                                                    a,
                                                                    s,
                                                                    v,
                                                                    a.resumeAt,
                                                                    netdisk
                                                                            ? "原网盘线路未返回播放地址"
                                                                            : "原片源未返回有效播放地址")) {
                                                        return;
                                                    }
                                                    failInPlaceSwitch(
                                                            a,
                                                            sourceMessage.isEmpty()
                                                                    ? PlaybackFailure
                                                                            .unresolvedAddress(
                                                                                    netdisk, true)
                                                                    : sourceMessage);
                                                    return;
                                                }
                                                if (!Cms.isMedia(url)
                                                        && !url.startsWith("magnet:?")) {
                                                    a.changingMiniEpisode = false;
                                                    failInPlaceSwitch(
                                                            a,
                                                            sourceMessage.isEmpty()
                                                                    ? PlaybackFailure
                                                                            .unresolvedAddress(
                                                                                    netdisk
                                                                                            || looksLikeNetdiskLine(
                                                                                                    s,
                                                                                                    finalLine,
                                                                                                    url),
                                                                                    !url.contains(
                                                                                            "://"))
                                                                    : sourceMessage);
                                                    return;
                                                }
                                                openPlayer(a, s, v, resolved);
                                            } catch (Throwable error) {
                                                AppLog.w(
                                                        "PlaybackController",
                                                        "parse player response failed",
                                                        error);
                                                a.changingMiniEpisode = false;
                                                clearPlaybackLoading(a);
                                                failInPlaceSwitch(a, "播放信息无法读取，请重试");
                                            }
                                        });
                            } catch (Throwable error) {
                                AppLog.w("PlaybackController", "engine.player failed", error);
                                a.ui.post(
                                        () -> {
                                            if (serial != a.playbackResolveSerial
                                                    || ticket != a.generation) return;
                                            a.changingMiniEpisode = false;
                                            clearPlaybackLoading(a);
                                            if (error instanceof LoginRequired) {
                                                failInPlaceSwitch(a, error.getMessage());
                                                return;
                                            }
                                            if (ep != null
                                                    && !looksLikeNetdiskLine(s, line, ep.url)
                                                    && !(error
                                                            instanceof
                                                            java.util.concurrent
                                                                    .CancellationException)
                                                    && !(error instanceof InterruptedException)) {
                                                TvRouteHistory.unresolved(
                                                        a,
                                                        s,
                                                        v,
                                                        line,
                                                        ep,
                                                        resolveNetwork.networkIfCurrent(a));
                                            }
                                            if (tryHistoryCrossSourceFailover(
                                                    a, s, v, a.resumeAt, "原片源解析失败")) {
                                                return;
                                            }
                                            failInPlaceSwitch(a, a.message(error));
                                        });
                            }
                        });
        a.pageRequests.add(request);
    }

    static final class LoginRequired extends java.io.IOException {
        LoginRequired(String message) {
            super(message);
        }
    }

    static Cms.Episode pluginEpisode(Cms.Site site, Cms.Episode original, JSONObject response)
            throws Exception {
        Cms.Episode resolved = MediaOptions.episode(site, original, response);
        String message = MediaOptions.playerMessage(response);
        if (PlaybackFailure.requiresNetdiskLogin(message)) {
            String url = resolved.url == null ? "" : resolved.url.trim();
            boolean canResolve =
                    !url.isEmpty()
                            && (response.optInt("parse", 0) != 0
                                    || response.optInt("jx", 0) != 0
                                    || MediaOptions.looksLikePlayableUrl(url)
                                    || url.regionMatches(true, 0, "webview://", 0, 10));
            if (!canResolve) throw new LoginRequired(message);
        }
        return resolved;
    }

    private static void propagateLoginRequired(Throwable error) throws LoginRequired {
        if (error instanceof LoginRequired) throw (LoginRequired) error;
        if (PlaybackFailure.requiresNetdiskLogin(error.getMessage())) {
            throw new LoginRequired(error.getMessage());
        }
    }

    private static String extractEmbeddedStreamUrl(String baseUrl, String body) {
        if (body == null || body.isEmpty()) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile(
                                "(?:const|var|let)?\\s*(?:url|main|playurl|src|vid)\\s*[:=]\\s*[\"']([^\"']+\\.(?:m3u8|mp4)(?:\\?[^\"']*)?)[\"']",
                                java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(body);
        if (!m.find()) {
            m =
                    java.util.regex.Pattern.compile(
                                    "[\"']((?:https?:)?//[^\"']+\\.(?:m3u8|mp4)(?:\\?[^\"']*)?|/[^\"'\\s<>]+\\.(?:m3u8|mp4)(?:\\?[^\"'\\s<>]*)?)[\"']",
                                    java.util.regex.Pattern.CASE_INSENSITIVE)
                            .matcher(body);
            if (!m.find()) return "";
        }
        String found = m.group(1).trim().replace("\\/", "/");
        if (found.isEmpty()) return "";
        try {
            if (found.startsWith("//")) return "https:" + found;
            if (Cms.isHttp(found)) return found;
            if (baseUrl != null && Cms.isHttp(baseUrl)) {
                return new java.net.URI(baseUrl).resolve(found).toString();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    static void resolveCmsWithParser(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, String preferredPrefix) {
        if (a.playbackLoading != null) return;
        String problem = MediaOptions.addressFailure(ep.url);
        if (problem != null) {
            a.changingMiniEpisode = false;
            if (!tryHistoryCrossSourceFailover(a, s, v, a.resumeAt, problem))
                failInPlaceSwitch(a, problem);
            return;
        }
        showPlaybackLoading(a);
        PluginDialogStyler.watch(a);
        final int serial = a.playbackResolveSerial, ticket = a.generation;
        Future<?> request =
                RequestScope.submit(
                        PLAYER_RESOLVE,
                        () -> {
                            // 0. If ep.url is an HTML share wrapper with an embedded .m3u8/.mp4,
                            // extract it directly before falling back to external parsers.
                            if (ep.url != null
                                    && Cms.isHttp(ep.url)
                                    && !Cms.isNetdiskSharePage(ep.url)) {
                                try {
                                    String html = Cms.fetch(ep.url, s.headers);
                                    String embedded = extractEmbeddedStreamUrl(ep.url, html);
                                    if (Cms.isDirectStreamUrl(embedded)) {
                                        final Cms.Episode directEp = new Cms.Episode();
                                        directEp.name = ep.name;
                                        directEp.url = embedded;
                                        if (ep.media != null && ep.media.length() > 0) {
                                            try {
                                                directEp.media =
                                                        new JSONObject(ep.media.toString());
                                            } catch (Exception ignored) {
                                            }
                                        }
                                        MediaOptions.copyRecoveryState(ep, directEp);
                                        directEp.headers.putAll(
                                                Cms.inheritedHeaders(s.api, embedded, s.headers));
                                        a.ui.post(
                                                () -> {
                                                    if (serial != a.playbackResolveSerial
                                                            || ticket != a.generation
                                                            || a.isFinishing()) return;
                                                    clearPlaybackLoading(a);
                                                    openPlayer(a, s, v, directEp);
                                                });
                                        return;
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                            // 1. Try preferredPrefix or JSON parsers in config.parses
                            List<Cms.Parse> candidates = new java.util.ArrayList<>();
                            if (preferredPrefix != null && Cms.isHttp(preferredPrefix)) {
                                Cms.Parse direct = new Cms.Parse();
                                direct.name = s.name;
                                direct.url = preferredPrefix;
                                direct.type = 1;
                                direct.headers.putAll(s.headers);
                                candidates.add(direct);
                            }
                            if (a.config != null && a.config.parses != null) {
                                for (Cms.Parse p : a.config.parses) {
                                    if (p != null && Cms.isHttp(p.url)) candidates.add(p);
                                }
                            }
                            String webFallbackPrefix =
                                    preferredPrefix != null ? preferredPrefix : "";
                            for (int i = 0; i < Math.min(4, candidates.size()); i++) {
                                if (Thread.currentThread().isInterrupted()) return;
                                Cms.Parse p = candidates.get(i);
                                if (p.type == 0 && webFallbackPrefix.isEmpty()) {
                                    webFallbackPrefix = p.url;
                                }
                                if (p.type == 1 || p.type == 2 || p.type == 3 || i == 0) {
                                    try {
                                        String targetUrl =
                                                p.url + java.net.URLEncoder.encode(ep.url, "UTF-8");
                                        String resp = Cms.fetch(targetUrl, p.headers);
                                        if (resp != null && resp.trim().startsWith("{")) {
                                            JSONObject jo = new JSONObject(resp.trim());
                                            String mediaUrl = jo.optString("url", "").trim();
                                            if (Cms.isMedia(mediaUrl)
                                                    && !Cms.isNetdiskSharePage(mediaUrl)) {
                                                final Cms.Episode resolved =
                                                        MediaOptions.episode(s, ep, jo);
                                                a.ui.post(
                                                        () -> {
                                                            if (serial != a.playbackResolveSerial
                                                                    || ticket != a.generation
                                                                    || a.isFinishing()) return;
                                                            clearPlaybackLoading(a);
                                                            openPlayer(a, s, v, resolved);
                                                        });
                                                return;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                            final String finalPrefix = webFallbackPrefix;
                            a.ui.post(
                                    () -> {
                                        if (serial != a.playbackResolveSerial
                                                || ticket != a.generation
                                                || a.isFinishing()) return;
                                        if (Cms.isHttp(finalPrefix + ep.url)) {
                                            resolveWebPage(a, s, v, ep, finalPrefix);
                                        } else if (Cms.isMedia(ep.url)
                                                && !Cms.isNetdiskSharePage(ep.url)) {
                                            clearPlaybackLoading(a);
                                            openPlayer(a, s, v, ep);
                                        } else {
                                            a.changingMiniEpisode = false;
                                            clearPlaybackLoading(a);
                                            failInPlaceSwitch(a, "此剧集需要外部解析，未找到可用解析接口");
                                        }
                                    });
                        });
        a.pageRequests.add(request);
    }

    static void showPlaybackLoading(MainActivity a) {
        a.playbackLoadingFocus = a.getCurrentFocus();
        if (a.markerHost != null) a.markerHost.abort();
        a.playbackLoading = new PlaybackLoading(a);
        if (a.quietResolveGeneration == a.generation)
            a.playbackLoading.setVisibility(View.INVISIBLE);
        a.root.addView(a.playbackLoading, new FrameLayout.LayoutParams(-1, -1));
        if (a.playerChrome != null) a.playerChrome.update();
        if (a.playbackLoading.getVisibility() == View.VISIBLE) a.playbackLoading.requestFocus();
    }

    static void clearPlaybackLoading(MainActivity a) {
        a.playbackResolveSerial++;
        if (a.playbackLoading != null) {
            if (a.playbackLoading.getParent() instanceof ViewGroup)
                ((ViewGroup) a.playbackLoading.getParent()).removeView(a.playbackLoading);
            a.playbackLoading = null;
            if (a.playerChrome != null) a.playerChrome.update();
            if (a.playbackLoadingFocus != null && UiCompat.isAttached(a.playbackLoadingFocus))
                a.playbackLoadingFocus.requestFocus();
            a.playbackLoadingFocus = null;
            if (a.playerChrome != null) a.playerChrome.update();
        }
    }

    static void openPlayer(MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode e) {
        if (a == null || !CloudTvManagedSites.playable(a, s)) {
            if (a != null) a.toast("此来源不属于当前可用线路");
            return;
        }
        clearMismatchedHistoryMigration(a, s, v);
        if (e.url != null) {
            e.url = e.url.trim();
            if (e.url.startsWith("//")) {
                e.url = "https:" + e.url;
            }
            if (e.url.regionMatches(true, 0, "webview://", 0, 10)) {
                e.url = e.url.substring(10).trim();
                resolveWebPage(a, s, v, e, "");
                return;
            }
            boolean needsProxy =
                    e.url.regionMatches(true, 0, "proxy://", 0, 8) || e.url.contains("/proxy");
            if (!needsProxy && e.media != null) {
                String dmUrl = e.media.optString("danmaku", "");
                if (dmUrl.regionMatches(true, 0, "proxy://", 0, 8) || dmUrl.contains("/proxy")) {
                    needsProxy = true;
                } else {
                    JSONArray dmList = e.media.optJSONArray("danmakuList");
                    if (dmList != null) {
                        for (int i = 0; i < dmList.length(); i++) {
                            String item = dmList.optString(i, "");
                            if (item.regionMatches(true, 0, "proxy://", 0, 8)
                                    || item.contains("/proxy")) {
                                needsProxy = true;
                                break;
                            }
                        }
                    }
                }
            }
            if (a.config != null && needsProxy) {
                try {
                    a.ensureProxy(a.config);
                } catch (Exception ignored) {
                }
            }
            e.url = LocalProxy.rewrite(e.url);
        }
        if (e.url != null && e.url.startsWith("magnet:?")) {
            magnetPlayer(a, s, v, e);
            return;
        }
        if (!Cms.isMedia(e.url)) {
            a.changingMiniEpisode = false;
            String problem = MediaOptions.addressFailure(e.url);
            failInPlaceSwitch(a, problem != null ? problem : "未取得可播放的地址，请重试或切换线路");
            return;
        }
        final boolean quiet = a.quietResolveGeneration == a.generation;
        a.quietResolveGeneration = -1;
        MainActivity.Screen screen =
                new MainActivity.Screen(() -> playerPage(a, s, v, e, true, quiet));
        screen.player = true;
        a.open(screen, a.current == null || !a.current.player);
    }

    static void magnetPlayer(MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode episode) {
        a.open(
                new MainActivity.Screen(
                        () -> {
                            a.renderPage(video.title, "MAGNET PLAYBACK");
                            TextView state = a.text("正在获取磁力文件列表…", 17, MainActivity.MUTED);
                            a.body.addView(state);
                            final int ticket = a.generation;
                            try {
                                a.magnetStream =
                                        MagnetStream.start(
                                                a,
                                                episode.url,
                                                new MagnetStream.Listener() {
                                                    public void progress(String message) {
                                                        if (ticket == a.generation)
                                                            state.setText(message);
                                                    }

                                                    public void files(
                                                            List<MagnetStream.MediaFile> files,
                                                            int suggested,
                                                            MagnetStream.Selection selection) {
                                                        if (ticket != a.generation) return;
                                                        String[] names = new String[files.size()];
                                                        for (int i = 0; i < names.length; i++)
                                                            names[i] = files.get(i).name;
                                                        new AppDialog.Builder(a)
                                                                .setTitle("选择要播放的视频")
                                                                .setSingleChoiceItems(
                                                                        names,
                                                                        suggested,
                                                                        (dialog, index) -> {
                                                                            dialog.dismiss();
                                                                            selection.select(index);
                                                                        })
                                                                .setNegativeButton(
                                                                        "取消",
                                                                        (dialog, index) ->
                                                                                a.onBackPressed())
                                                                .setOnCancelListener(
                                                                        dialog -> a.onBackPressed())
                                                                .show();
                                                    }

                                                    public void ready(
                                                            String url, String mime, String name) {
                                                        if (ticket != a.generation) return;
                                                        Cms.Episode resolved = new Cms.Episode();
                                                        resolved.name = name;
                                                        resolved.url = url;
                                                        resolved.headers.putAll(episode.headers);
                                                        try {
                                                            resolved.media =
                                                                    new JSONObject(
                                                                                    episode.media
                                                                                            .toString())
                                                                            .put("mimeType", mime);
                                                        } catch (Exception ignored) {
                                                        }
                                                        if (!a.back.isEmpty())
                                                            a.current = a.back.pop();
                                                        openPlayer(a, site, video, resolved);
                                                    }

                                                    public void error(String message) {
                                                        if (ticket == a.generation) {
                                                            state.setText(message);
                                                            a.addButton(
                                                                    a.body,
                                                                    a.button(
                                                                            "重试",
                                                                            "primary",
                                                                            a::refresh));
                                                        }
                                                    }
                                                });
                            } catch (Throwable error) {
                                AppLog.w("PlaybackController", "MagnetStream start failed", error);
                                state.setText("磁力播放初始化失败：" + error.getClass().getSimpleName());
                            }
                        }),
                true);
    }

    static void changeEpisode(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode episode,
            int position) {
        changeEpisode(a, site, video, line, episode, position, false);
    }

    static void changeEpisode(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode episode,
            int position,
            boolean automatic) {
        int pendingPosition = pendingSeekPosition(a);
        if ((position > 0 || line != a.activeLine)
                && pendingPosition >= 0
                && line != null
                && episode != null
                && a.activeEpisode != null
                && PlaybackLineSelection.matching(line, a.activeEpisode) == episode) {
            position = pendingPosition;
        }
        finishAndFlushSeek(a);
        boolean quiet =
                automatic && a.isTvDevice() && !a.miniMode && a.current != null && a.current.player;
        if (a.playerChrome != null && quiet) {
            a.playerChrome.quietStartup = true;
            showControls(a, false);
        }
        if (episode != null && episode.media != null && episode != a.activeEpisode) {
            episode.media.remove("_eofReconnectCount");
            episode.media.remove("_ioReconnectCount");
            episode.media.remove("_hwRetry");
            episode.media.remove("_dvMpvFallback");
            episode.media.remove("_autoMpvFallback");
            episode.media.remove("_dvToneMapMpv");
            episode.media.remove("_dvProfile5Detected");
            episode.media.remove("_dvGlToneMap");
            episode.media.remove("_dvGlFallback");
            episode.media.remove("_embyTranscodeFallback");
            clearBlurayIsoTransientState(episode);
        }
        if (line != null
                && a.activeLine != null
                && line != a.activeLine
                && episode != null
                && a.activeEpisode != null
                && EmbyMediaSourcePicker.isEmbyLine(line)
                && EmbyMediaSourcePicker.isEmbyLine(a.activeLine)) {
            String[] fromEmby = EmbyEngine.extractEmbyItemAndSourceId(a.activeEpisode.url);
            String[] toEmby = EmbyEngine.extractEmbyItemAndSourceId(episode.url);
            if (fromEmby != null
                    && toEmby != null
                    && !fromEmby[0].equals(toEmby[0])
                    && line.name != null
                    && !line.name.trim().isEmpty()) {
                a.toast("当前版本无此集，已自动切至 " + line.name.trim());
            }
        }
        a.changingMiniEpisode = a.miniMode;
        a.resumeAt = position;
        if (a.miniMode) {
            showEpisodeDetails(a, site, video);
        } else {
            rememberEpisodeOnBackStack(a, line, episode);
            if (a.current != null && a.current.player) {
                prepareInPlaceSwitch(a, line, episode);
            }
        }
        resolvePlayer(a, site, video, line, episode, quiet);
    }

    static void rememberEpisodeOnBackStack(MainActivity a, Cms.Line line, Cms.Episode episode) {
        if (a.back.isEmpty() || line == null || episode == null) return;
        MainActivity.Screen prev = a.back.peek();
        if (prev == null || prev.home || prev.retainedSearch != null) return;
        int epIdx = line.episodes.indexOf(episode);
        if (epIdx >= 0) {
            boolean desc = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false);
            int page = EpisodeSelection.pageFor(epIdx, line.episodes.size(), desc);
            prev.selection.select(line.name, page, line.episodes.size());
            prev.focus = "episode:" + line.name + ":" + epIdx;
            prev.episodeFocus = epIdx;
            prev.episodeFocusLine = line.name;
        }
    }

    static void prepareInPlaceSwitch(MainActivity a, Cms.Line line, Cms.Episode episode) {
        finishAndFlushSeek(a);
        a.playbackSessionId++;
        a.playbackOutputState = null;
        if (a.playbackControls != null) {
            a.playbackControls.onSwitchingAway();
        }
        DanmuOwnership.GLOBAL.invalidateForSwitch();
        a.activeDanmuContext = null;
        finishSeek(a, false);
        savePlaybackHistory(a, true);
        stopWeb(a);
        stopMagnet(a);
        stopEmbySession(a);
        detachPlayer(a);
        BlurayIsoProxy.releaseInactiveLeases(null, "");
        if (a.playerChrome != null) {
            a.playerChrome.switchEpisode(episode, line);
        }
    }

    static void showEpisodeDetails(MainActivity a, Cms.Site site, Cms.Video video) {
        releasePlayer(a);
        if (!a.isTvDevice()) {
            a.applyMobileSystemBars(false);
            a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
            if (a.usableWidth > a.usableHeight && a.usableHeight > 0) {
                int tmp = a.usableWidth;
                a.usableWidth = a.usableHeight;
                a.usableHeight = tmp;
            }
        }
        if (a.current != null && a.current.player)
            a.current =
                    a.back.isEmpty()
                            ? new MainActivity.Screen(() -> a.detail(site, video))
                            : a.back.pop();
        if (a.current != null) {
            a.detail(site, video, video);
            a.restore(a.current);
        }
    }

    static void leavePlayback(MainActivity a) {
        a.playerLocked = false;
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        if (!a.isTvDevice()) {
            a.applyMobileSystemBars(false);
            a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
            if (a.usableWidth > a.usableHeight && a.usableHeight > 0) {
                int tmp = a.usableWidth;
                a.usableWidth = a.usableHeight;
                a.usableHeight = tmp;
            }
        }
        if (!a.back.isEmpty()) {
            releasePlayer(a);
            clearPendingHistoryMigration(a);
            a.current = a.back.pop();
            a.renderReturn(a.current);
            a.restore(a.current);
        } else {
            clearPendingHistoryMigration(a);
            a.onBackPressed();
        }
    }

    static void minimizePlayback(MainActivity a) {
        if (a.playbackControls == null || a.miniMode) return;
        a.playbackControls.cancelCommittedSeekPreview();
        if (a.playerLocked) {
            setPlayerLocked(a, false);
        }
        a.miniMode = true;
        if (a.playerChrome != null && a.playerChrome.startSpecBanner != null) {
            a.playerChrome.startSpecBanner.setMiniModeSuppressed(true);
        }
        showControls(a, false);
        if (a.playerChrome != null) a.playerChrome.syncClockViews();
        a.playbackControls.subtitle.setVisibility(View.GONE);
        a.playbackControls.danmaku.setVisibility(View.GONE);
        a.miniDetails = new MiniDetails(a);
    }

    static void expandPlayback(MainActivity a) {
        if (!a.miniMode) return;
        a.miniMode = false;
        if (a.miniDetails != null) {
            a.miniDetails.remove();
            a.miniDetails = null;
        }
        UiCompat.setClipToOutline(a.playbackLayer, false);
        a.playbackLayer.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        a.playbackControls.subtitle.setVisibility(View.VISIBLE);
        a.playbackControls.danmaku.setVisibility(View.VISIBLE);
        if (a.playerChrome != null) {
            if (a.playerChrome.startSpecBanner != null) {
                a.playerChrome.startSpecBanner.setMiniModeSuppressed(false);
            }
            a.playerChrome.syncClockViews();
        }
        a.playbackLayer.post(
                () -> {
                    if (a.playbackControls != null) {
                        a.playbackControls.resize(
                                a.playbackControls.videoWidth, a.playbackControls.videoHeight);
                        showControls(a, true);
                        a.playbackControls.timeline.requestFocus();
                    }
                });
    }

    static boolean useAutomaticDecoderFallback(int decoderPreference, boolean fallbackRequested) {
        return decoderPreference == 0 && fallbackRequested;
    }

    static final class StoppedPlayback {
        final MainActivity.Screen screen;
        final Cms.Site site;
        final Cms.Video video;
        final Cms.Episode episode;
        final int position;
        final boolean playOnReturn;

        StoppedPlayback(MainActivity a, PlaybackControls controls, int position) {
            this.screen = a.current;
            this.site = controls.site;
            this.video = controls.video;
            this.episode = controls.resolved;
            this.position = position;
            this.playOnReturn = a.prepared ? a.playing : controls.playWhenPrepared;
        }
    }

    static void suspendStoppedPlayback(MainActivity a) {
        PlaybackControls controls = a.playbackControls;
        if (!a.isTvDevice()
                || a.isFinishing()
                || a.current == null
                || !a.current.player
                || controls == null
                || a.miniMode
                || a.isCast()) return;
        finishAndFlushSeek(a);
        int position = a.isLive() ? 0 : safeCurrentPosition(a.player);
        if (a.playbackControls != null) position = a.playbackControls.displayPosition(position);
        if (position <= 0 && !a.isLive()) {
            position = a.resumeAt;
            if (position == 0 && a.playingBookmark != null) position = a.playingBookmark.position;
        }
        a.stoppedTvPlayback = new StoppedPlayback(a, controls, position);
        // Invalidate pending init/retry callbacks before surrendering the scarce hardware codec.
        releasePlayer(a, true);
    }

    static void restoreStoppedPlayback(MainActivity a) {
        StoppedPlayback saved = a.stoppedTvPlayback;
        if (saved == null) return;
        a.stoppedTvPlayback = null;
        if (a.current != saved.screen || a.isFinishing() || a.player != null) return;
        // Honor a timer that expired while another app owned the screen.
        boolean timerExpired =
                PlaybackControls.SESSION_SLEEP_TIMER.tick(SystemClock.elapsedRealtime());
        PlaybackControls.markSleepTimerInPlaceSwitch();
        a.resumeAt = saved.position;
        playerPage(a, saved.site, saved.video, saved.episode, saved.playOnReturn && !timerExpired);
    }

    static void playerPage(MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep) {
        if (a == null || !CloudTvManagedSites.playable(a, s)) {
            if (a != null) a.toast("此来源不属于当前可用线路");
            return;
        }
        a.cloudPlayingManaged = CloudTvManagedSites.managed(a, s) || CloudTvManagedSites.live(a, s);
        a.cloudPlayingSite = a.cloudPlayingManaged ? s : null;
        playerPage(a, s, v, ep, true);
    }

    private static void playerPage(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, boolean playWhenPrepared) {
        playerPage(a, s, v, ep, playWhenPrepared, false);
    }

    private static void playerPage(
            MainActivity a,
            Cms.Site s,
            Cms.Video v,
            Cms.Episode ep,
            boolean playWhenPrepared,
            boolean quiet) {
        ep.url = LocalProxy.rewrite(ep.url);
        final DanmuOwnership.RequestContext pageDanmuCtx =
                ensureDanmuContext(
                        a, s, v, a.activeLine, a.activeEpisode != null ? a.activeEpisode : ep);
        try {
            String dm = ep.media.optString("danmaku");
            if (dm != null && !dm.isEmpty()) {
                ep.media.put("danmaku", LocalProxy.rewrite(dm));
            } else {
                String recentDm = CspEngine.consumeRecentPluginDanmaku(pageDanmuCtx, 120000L);
                if (!recentDm.isEmpty()) {
                    ep.media.put("danmaku", LocalProxy.rewrite(recentDm));
                    ep.media.put("_danmakuSource", "plugin");
                }
            }
            JSONArray dmList = ep.media.optJSONArray("danmakuList");
            if (dmList != null) {
                for (int i = 0; i < dmList.length(); i++) {
                    String item = dmList.optString(i, "");
                    if (!item.isEmpty()) dmList.put(i, LocalProxy.rewrite(item));
                }
            }
            JSONArray subtitles = ep.media.optJSONArray("subtitles");
            if (subtitles != null)
                for (int i = 0; i < subtitles.length(); i++) {
                    JSONObject sub = subtitles.optJSONObject(i);
                    if (sub != null) sub.put("url", LocalProxy.rewrite(sub.optString("url")));
                }
        } catch (Exception ignored) {
        }
        final boolean keepLocked =
                !a.isTvDevice()
                        && a.current != null
                        && a.current.player
                        && !a.miniMode
                        && a.playerLocked;
        JSONObject embySession = ep.media.optJSONObject("embySession");
        com.pilipala.emby.EmbyLibrary.Reporter retained = a.embyReporter;
        if (retained != null && retained.matches(embySession)) a.embyReporter = null;
        else retained = null;
        releasePlayer(a, true);
        a.activeDanmuContext = pageDanmuCtx;
        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_OPENING);
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            int trimMode =
                    am == null
                            ? PRE_PLAYBACK_TRIM_NONE
                            : prePlaybackCacheTrimMode(
                                    android.os.Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice(),
                                    am.getMemoryClass());
            if (trimMode == PRE_PLAYBACK_TRIM_FULL) {
                a.images.evictAll();
                ImageLoader.clearWallpaperCache();
                ImmersivePoster.trimMemory(
                        android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
            } else if (trimMode == PRE_PLAYBACK_TRIM_SOFT) {
                UiCompat.trimCache(a.images, a.images.maxSize() / 2);
                ImmersivePoster.trimMemory(
                        android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
            }
        } catch (Throwable ignored) {
        }
        a.embyReporter = retained;
        a.playingBookmark = null;
        a.deferPlayingBookmarkUntilMigrationCommit = false;
        if (s != null
                && s.api != null
                && s.api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                && embySession != null) {
            try {
                if (a.embyReporter == null)
                    a.embyReporter =
                            com.pilipala.emby.EmbyAccounts.open(a, s.api).track(embySession);
            } catch (Exception ignored) {
                // Check-in setup must not prevent an already resolved video from playing.
            }
        }
        String bookmarkId =
                v != null && v.id != null && !v.id.trim().isEmpty()
                        ? v.id.trim()
                        : (a.activeEpisode != null
                                        && a.activeEpisode.url != null
                                        && !a.activeEpisode.url.trim().isEmpty()
                                ? a.activeEpisode.url.trim()
                                : (v != null && v.title != null ? v.title.trim() : ""));
        if (v != null && !bookmarkId.isEmpty() && (v.id == null || v.id.trim().isEmpty())) {
            v.id = bookmarkId;
        }
        clearMismatchedHistoryMigration(a, s, v);
        if (!a.privateMode
                && s.key != null
                && !s.key.equals("live")
                && !bookmarkId.isEmpty()
                && a.activeLine != null
                && a.activeEpisode != null) {
            TvCrossSourceHistoryMerger.EpisodeResumeMatch savedMatch =
                    lookupSavedBookmarkResult(a, s, v, a.activeLine, a.activeEpisode);
            WatchHistory.Entry saved = savedMatch != null ? savedMatch.bookmark : null;
            if (saved != null
                    && savedMatch != null
                    && !savedMatch.fromCrossSource
                    && saved.site != null
                    && !s.key.equals(saved.site)
                    && !PlaybackLineSelection.managedCrossSource(saved.site, s.key)
                    && a.pendingHistoryMigration == null) {
                a.pendingHistoryMigration =
                        new WatchHistory.PendingMigration(saved.key(), s.key, bookmarkId);
            }
            int initialResume =
                    a.resumeAt > 0
                            ? a.resumeAt
                            : (a.resumeAt < 0
                                    ? 0
                                    : (savedMatch != null ? savedMatch.resumePositionMs : 0));
            String resolvedTmdb = TvCrossSourceHistoryMerger.resolveTmdbKey(a, s, v);
            if (resolvedTmdb.isEmpty() && saved != null) {
                resolvedTmdb = WatchHistory.sanitizeTmdbKey(saved.tmdbKey);
            }
            String resolvedDouban = TvCrossSourceHistoryMerger.resolveDoubanId(a, s, v);
            if (resolvedDouban.isEmpty() && saved != null) {
                resolvedDouban = WatchHistory.sanitizeDoubanId(saved.doubanId);
            }
            String resolvedYear = WatchHistory.sanitizeMediaYear(v.year);
            if (resolvedYear.isEmpty() && saved != null) {
                resolvedYear = WatchHistory.sanitizeMediaYear(saved.mediaYear);
            }
            TvOriginEvidence.remember(a, s, v);
            a.playingBookmark = new WatchHistory.Entry();
            a.playingBookmark.site = s.key;
            a.playingBookmark.id = bookmarkId;
            a.playingBookmark.title = v.title;
            a.playingBookmark.poster = v.poster;
            a.playingBookmark.line = a.activeLine.name;
            a.playingBookmark.episode = a.activeEpisode.name;
            a.playingBookmark.tmdbKey = resolvedTmdb;
            a.playingBookmark.doubanId = resolvedDouban;
            a.playingBookmark.mediaYear = resolvedYear;
            String shareCand =
                    (v.id != null && (v.id.startsWith("push://") || v.id.contains("://")))
                            ? v.id.trim()
                            : (a.activeEpisode != null
                                            && a.activeEpisode.url != null
                                            && a.activeEpisode.url.startsWith("push://")
                                    ? a.activeEpisode.url.trim()
                                    : "");
            a.playingBookmark.shareUrl = shareCand;
            a.playingBookmark.index = a.activeLine.episodes.indexOf(a.activeEpisode);
            if (ep.media != null && s.key.startsWith("ct@")) {
                a.playingBookmark.prerollEnd =
                        TvHandoffClock.prerollEnd(
                                initialResume, ep.media.optInt("_al14TransferAnchorMs", -1));
            }
            a.playingBookmark.position = Math.max(a.playingBookmark.prerollEnd, initialResume);
            ViewingLibrary.markTvResume(a, a.playingBookmark);
            a.playingBookmark.duration = saved != null ? Math.max(0, saved.duration) : 0;
            a.playingBookmark.updated = System.currentTimeMillis();
            a.lastBookmarkSave = a.playingBookmark.updated;
            final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
            boolean deferForMigration =
                    a.pendingHistoryMigration != null
                            && a.pendingHistoryMigration.matchesTarget(s.key, bookmarkId);
            a.deferPlayingBookmarkUntilMigrationCommit = deferForMigration;
            // A route can fail before preparation. Its inherited seek point does not
            // prove that this episode has played. Managed history starts on preparation.
            if (a.prefs != null
                    && snapshot != null
                    && !deferForMigration
                    && !s.key.startsWith("ct@")) {
                WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot);
                CloudSyncDialog.scheduleAutoPush(a, false);
            }
        }
        a.generation++;
        final int ticket = a.generation;
        final int sessionId = ++a.playbackSessionId;
        a.blackScreenRecoveryCount = ep.media.optInt("_blackScreenRecoveryCount", 0);
        a.playbackOutputState = null;
        if (!a.isTvDevice()) {
            a.applyMobileSystemBars(true);
            if (!keepLocked) {
                a.setRequestedOrientation(
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            } else if (android.os.Build.VERSION.SDK_INT >= 18) {
                a.setRequestedOrientation(
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);
            }
        }
        a.root = new FrameLayout(a);
        // Disable Android API 26+ defaultFocusHighlight and attach an explicit state_focused
        // pure-black background so a.root.requestFocus() when hiding TV controls never paints a
        // full-screen translucent gray highlight over letterbox bars or the video SurfaceView.
        UiCompat.setBackground(a.root, UiCompat.createFocusSafeColorBackground(Color.BLACK));
        UiCompat.setDefaultFocusHighlightEnabled(a.root, false);
        a.root.setFocusable(true);
        a.root.setFocusableInTouchMode(true);
        a.root.setTag("player-surface");
        a.scroll = null;
        final int decoderPreference = a.prefs.getInt(Prefs.DECODER_MODE, 0);
        final boolean autoMpvSelected =
                shouldSelectAutoMpv(
                        ep.media.optBoolean("_systemFallback"),
                        ep.media.optBoolean("_mpvFallback"),
                        ep.media.optBoolean("_dvMpvFallback"),
                        ep.media.optBoolean("_autoMpvFallback"),
                        MpvPlayer::isAvailable);
        final boolean useDecoderFallback =
                !autoMpvSelected
                        && useAutomaticDecoderFallback(
                                decoderPreference, ep.media.optBoolean("_softwareFallback"));
        boolean softwareVideoActive =
                !autoMpvSelected
                        && (decoderPreference == 2
                                || (useDecoderFallback
                                        && ep.media.optInt("_fallbackMode", 2) == 2));
        boolean useCompatibleOutput =
                !autoMpvSelected
                        && (a.prefs.getInt(Prefs.VIDEO_OUTPUT, 0) == 1
                                || softwareVideoActive
                                || ep.media.optBoolean("_videoOutputFallback"));
        VideoOutput surface = new VideoOutput(a, useCompatibleOutput);
        VideoOutput.setWindowHdrMode(a, false);
        a.playbackLayer = new FrameLayout(a);
        a.playbackLayer.setKeepScreenOn(true);
        UiCompat.setDefaultFocusHighlightEnabled(a.playbackLayer, false);
        a.playbackLayer.setTag("playback-layer");
        a.root.addView(a.playbackLayer, new FrameLayout.LayoutParams(-1, -1));
        a.playbackLayer.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        a.playerChrome =
                new PlayerChrome(
                        a,
                        v,
                        ep,
                        "live".equals(s.key) && !ep.media.optBoolean("catchupReplay", false),
                        s.key,
                        quiet);
        if (!a.isTvDevice()) {
            final PlayerChrome chrome = a.playerChrome;
            a.root.setOnApplyWindowInsetsListener(
                    (view, insets) -> {
                        int left = insets.getSystemWindowInsetLeft();
                        int top = insets.getSystemWindowInsetTop();
                        int right = insets.getSystemWindowInsetRight();
                        int bottom = insets.getSystemWindowInsetBottom();
                        if (android.os.Build.VERSION.SDK_INT >= 30) {
                            android.graphics.Insets safe =
                                    insets.getInsets(
                                            android.view.WindowInsets.Type.systemBars()
                                                    | android.view.WindowInsets.Type.displayCutout()
                                                    | android.view.WindowInsets.Type
                                                            .systemGestures());
                            left = safe.left;
                            top = safe.top;
                            right = safe.right;
                            android.graphics.Insets navigation =
                                    insets.getInsetsIgnoringVisibility(
                                            android.view.WindowInsets.Type.navigationBars());
                            left = Math.max(left, navigation.left);
                            right = Math.max(right, navigation.right);
                            bottom = Math.max(safe.bottom, navigation.bottom);
                        } else if (android.os.Build.VERSION.SDK_INT >= 28
                                && insets.getDisplayCutout() != null) {
                            android.view.DisplayCutout cutout = insets.getDisplayCutout();
                            left = Math.max(left, cutout.getSafeInsetLeft());
                            top = Math.max(top, cutout.getSafeInsetTop());
                            right = Math.max(right, cutout.getSafeInsetRight());
                            bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                        }
                        chrome.safeInsets(left, top, right, bottom);
                        return insets;
                    });
            a.root.requestApplyInsets();
        }
        a.playbackControls =
                new PlaybackControls(
                        a, a.playerChrome.dock, a.playerChrome.progress, surface, s, v, ep);
        if (!a.isTvDevice()) {
            TouchPlayerGesture.attach(a, surface);
        } else {
            a.playerChrome.enableTvTouch(a.playbackLayer);
        }
        final PlaybackControls controls = a.playbackControls;
        controls.playWhenPrepared = playWhenPrepared;
        a.root.addOnLayoutChangeListener(
                (view, l, t, r, b, ol, ot, or, ob) -> {
                    int w = r - l, h = b - t;
                    if (w > 0 && h > 0) {
                        if (w != a.usableWidth || h != a.usableHeight) {
                            a.usableWidth = w;
                            a.usableHeight = h;
                            view.requestApplyInsets();
                            view.post(
                                    () -> {
                                        if (ticket != a.generation || a.isFinishing()) return;
                                        if (a.playerChrome != null) a.playerChrome.relayout();
                                        if (a.playbackControls != null) {
                                            a.playbackControls.resize(
                                                    a.playbackControls.videoWidth,
                                                    a.playbackControls.videoHeight);
                                        }
                                    });
                        }
                    }
                });
        a.presentRoot(a.root, false);
        final boolean tvLiveOsd =
                a.isTvDevice()
                        && a.liveSession != null
                        && "live".equals(s.key)
                        && ep.media.optBoolean("live");
        if (tvLiveOsd && TvLiveChannelDrawer.isShowing()) a.playbackControls.dialogOpen = true;
        LiveController.attachLiveOsd(a, tvLiveOsd);
        final TvLiveWatchdog liveWatchdog =
                tvLiveOsd ? new TvLiveWatchdog(a, ticket, sessionId, s, v, ep) : null;
        if (liveWatchdog != null) {
            a.liveWatchdog = liveWatchdog;
            String resolveFailure = ep.media.optString("_liveResolveFailure", "");
            if (!resolveFailure.isEmpty()) {
                liveWatchdog.stop();
                showLivePlaybackFailure(a, resolveFailure);
                return;
            }
            liveWatchdog.start();
        }
        if ("live".equals(s.key) && ep.media.optBoolean("live")) {
            a.ui.post(
                    () -> {
                        if (sessionId == a.playbackSessionId) TvLiveChannelDrawer.prepare(a);
                    });
        }
        if (!a.isTvDevice()) a.root.requestApplyInsets();
        final String resolvedMime = MediaOptions.mime(ep.media);
        final boolean systemContainerUnsupported =
                MoviePlayer.isSystemPlayerUnsupportedContainer(ep.url, ep.name, resolvedMime)
                        || (!ep.media.optBoolean("live") && BlurayIsoProxy.isIsoTarget(ep.url, ep));
        final boolean useSystemBackend =
                !ep.media.optBoolean("_systemErrorFallback")
                        && !ep.media.optBoolean("_dvMpvFallback")
                        && !ep.media.optBoolean("_dvProfile5Detected")
                        && !systemContainerUnsupported
                        && (ep.media.optBoolean("_systemFallback")
                                || a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) == 1);
        final Surface[] activeSurface = new Surface[1];
        final boolean[] initDispatched = new boolean[1];
        final int[] latestVideoWidth = new int[1];
        final int[] latestVideoHeight = new int[1];
        final boolean[] liveSuccessRecorded = new boolean[1];
        final Runnable launchPlayerInit =
                () -> {
                    if (initDispatched[0]
                            || ticket != a.generation
                            || sessionId != a.playbackSessionId) return;
                    initDispatched[0] = true;
                    final boolean foregroundVod =
                            a.foreground
                                    && a.isTvDevice()
                                    && !"live".equals(s.key)
                                    && !ep.media.optBoolean("live");
                    submitPlayerInit(
                            a,
                            () -> {
                                MoviePlayer candidate = null;
                                final String[] mountedIsoLease = new String[1];
                                final boolean[] mpvBusyFallback = new boolean[1];
                                final MpvPlayer.CancelCheck mpvCancelled =
                                        () ->
                                                ticket != a.generation
                                                        || sessionId != a.playbackSessionId
                                                        || a.isFinishing();
                                try {
                                    if (mpvCancelled.isCancelled()) return;
                                    Map<String, String> mediaHeaders =
                                            Cms.inheritedHeaders(s.api, ep.url, s.headers);
                                    Cms.mergeHeaders(mediaHeaders, ep.headers);
                                    try {
                                        String epNameForMeta =
                                                (ep.name != null && !ep.name.isEmpty())
                                                        ? ep.name
                                                        : (a.activeEpisode != null
                                                                        && a.activeEpisode.name
                                                                                != null
                                                                ? a.activeEpisode.name
                                                                : "");
                                        if (!epNameForMeta.isEmpty()
                                                && ep.media
                                                        .optString("_episodeName", "")
                                                        .isEmpty()) {
                                            ep.media.put("_episodeName", epNameForMeta);
                                        }
                                        if (a.activeLine != null
                                                && a.activeLine.name != null
                                                && !a.activeLine.name.isEmpty()
                                                && ep.media.optString("_lineName", "").isEmpty()) {
                                            ep.media.put("_lineName", a.activeLine.name);
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    boolean isLiveStream = ep.media.optBoolean("live");
                                    if (!isLiveStream && BlurayIsoProxy.isIsoTarget(ep.url, ep)) {
                                        a.ui.post(
                                                () -> {
                                                    if (ticket == a.generation
                                                            && sessionId == a.playbackSessionId
                                                            && !a.isFinishing()) {
                                                        if (a.playStatus != null) {
                                                            a.playStatus.setText(
                                                                    "正在解析蓝光/DVD 原盘目录…");
                                                        }
                                                        if (a.playerChrome != null) {
                                                            a.playerChrome.setLoadingStatus(
                                                                    "正在解析蓝光/DVD 原盘目录…", null);
                                                        }
                                                    }
                                                });
                                    }
                                    final String playUrl =
                                            preparePlayUrl(
                                                    a,
                                                    s,
                                                    ep,
                                                    mediaHeaders,
                                                    embySession != null,
                                                    mountedIsoLease,
                                                    mpvCancelled::isCancelled);
                                    if (mpvCancelled.isCancelled()) {
                                        BlurayIsoProxy.releaseLeaseIfActive(mountedIsoLease[0]);
                                        return;
                                    }
                                    int engPref = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
                                    JSONObject drmObj = ep.media.optJSONObject("drm");
                                    String drmScheme =
                                            drmObj == null
                                                    ? ep.media.optString("drmScheme", "")
                                                    : drmObj.optString(
                                                            "scheme", drmObj.optString("type", ""));
                                    int decoderModePref = a.prefs.getInt(Prefs.DECODER_MODE, 0);
                                    boolean useDv5GlMedia3 =
                                            drmScheme.isEmpty()
                                                    && decoderModePref != 2
                                                    && !ep.media.optBoolean("_dvGlFallback")
                                                    && !ep.media.optBoolean("_dvMpvFallback")
                                                    && !ep.media.optBoolean(
                                                            "_embyTranscodeFallback")
                                                    && (ep.media.optBoolean("_dvGlToneMap")
                                                            || (ep.media.optBoolean(
                                                                            "_dvProfile5Detected")
                                                                    && engPref != 3));
                                    boolean preferMpvForMountedDisc =
                                            requiresMpvForMountedDiscStream(playUrl)
                                                    && drmScheme.isEmpty()
                                                    && !ep.media.optBoolean("_mpvFallback")
                                                    && MpvPlayer.isAvailable();
                                    boolean useMpv =
                                            preferMpvForMountedDisc
                                                    || shouldUseMpvEngine(
                                                            useDv5GlMedia3,
                                                            ep.media.optBoolean("_systemFallback"),
                                                            useDecoderFallback,
                                                            ep.media.optBoolean("_mpvFallback"),
                                                            drmScheme,
                                                            engPref,
                                                            ep.media.optBoolean("_dvMpvFallback"),
                                                            ep.media.optBoolean("_autoMpvFallback"),
                                                            MpvPlayer::isAvailable);
                                    boolean forceDvToneMapMpv =
                                            ep.media.optBoolean("_dvMpvFallback")
                                                    || ep.media.optBoolean("_dvToneMapMpv")
                                                    || (useMpv
                                                            && ep.media.optBoolean(
                                                                    "_dvProfile5Detected")
                                                            && !ep.media.optBoolean(
                                                                    "_embyTranscodeFallback"));
                                    boolean preferIjk =
                                            engPref == 2
                                                    || (engPref == 0
                                                            && ep.media.optInt("playerType", 0)
                                                                    == 2);
                                    if (useDv5GlMedia3) {
                                        if (foregroundVod)
                                            TvPlatformCodecList.onForegroundVodSelected(a);
                                        candidate = MoviePlayer.createDv5Gl(a);
                                    } else if (!ep.media.optBoolean("_systemErrorFallback")
                                            && !ep.media.optBoolean("_dvMpvFallback")
                                            && !ep.media.optBoolean("_dvProfile5Detected")
                                            && !systemContainerUnsupported
                                            && !BlurayIsoProxy.isBlurayProxyUrl(playUrl)
                                            && (ep.media.optBoolean("_systemFallback")
                                                    || engPref == 1)) {
                                        candidate = new SystemPlayer(a);
                                    } else if (useMpv) {
                                        try {
                                            candidate =
                                                    MpvPlayer.createWithBudget(
                                                            a,
                                                            MpvPlayer
                                                                    .DEFAULT_DESTROY_WAIT_BUDGET_MS,
                                                            mpvCancelled,
                                                            forceDvToneMapMpv);
                                        } catch (InterruptedException cancelled) {
                                            Thread.currentThread().interrupt();
                                            BlurayIsoProxy.releaseLeaseIfActive(mountedIsoLease[0]);
                                            return;
                                        } catch (MpvPlayer.MpvBusyTimeoutException busyTimeout) {
                                            AppLog.w(
                                                    "PlaybackController",
                                                    "MPV destroy timed out, single fallback to"
                                                            + " Media3",
                                                    busyTimeout);
                                            try {
                                                ep.media.put("_mpvFallback", true);
                                            } catch (Exception ignored) {
                                            }
                                            mpvBusyFallback[0] = true;
                                            candidate = new MoviePlayer(a);
                                        } catch (Throwable mpvInitErr) {
                                            AppLog.w(
                                                    "PlaybackController",
                                                    "MPV init failed, falling back to Media3",
                                                    mpvInitErr);
                                            try {
                                                ep.media.put("_mpvFallback", true);
                                            } catch (Exception ignored) {
                                            }
                                            candidate = new MoviePlayer(a);
                                        }
                                    } else if (useDecoderFallback) {
                                        candidate =
                                                new MoviePlayer(
                                                        a,
                                                        ep.media.optInt("_fallbackMode", 2),
                                                        preferIjk);
                                    } else if (preferIjk) {
                                        candidate = MoviePlayer.createIjk(a);
                                    } else {
                                        if (foregroundVod)
                                            TvPlatformCodecList.onForegroundVodSelected(a);
                                        candidate = new MoviePlayer(a);
                                    }
                                    if (mpvCancelled.isCancelled()) {
                                        safeReleasePlayer(candidate);
                                        BlurayIsoProxy.releaseLeaseIfActive(mountedIsoLease[0]);
                                        return;
                                    }
                                    candidate.configureDefaultAudio();
                                    candidate.setDataSource(a, Uri.parse(playUrl), mediaHeaders);
                                    candidate.setOptions(ep.media);
                                    final MoviePlayer ready = candidate;
                                    final boolean notifiedMpvFallback = mpvBusyFallback[0];
                                    postPlayerHandoff(
                                            () -> {
                                                if (ticket != a.generation
                                                        || sessionId != a.playbackSessionId
                                                        || (liveWatchdog != null
                                                                && !liveWatchdog.isCurrent())
                                                        || a.isFinishing()) {
                                                    safeReleasePlayer(ready);
                                                    BlurayIsoProxy.releaseLeaseIfActive(
                                                            mountedIsoLease[0]);
                                                    return;
                                                }
                                                if (useSystemBackend
                                                        && (activeSurface[0] == null
                                                                || !activeSurface[0].isValid())) {
                                                    initDispatched[0] = false;
                                                    safeReleasePlayer(ready);
                                                    BlurayIsoProxy.releaseLeaseIfActive(
                                                            mountedIsoLease[0]);
                                                    return;
                                                }
                                                final PlaybackOutputState outputState =
                                                        new PlaybackOutputState(
                                                                sessionId,
                                                                ready instanceof MpvPlayer,
                                                                a.foreground);
                                                a.player = ready;
                                                CrashReportStore.notePlayerState(
                                                        a,
                                                        CrashReportStore.ExitPhase.PLAYER_OPENING);
                                                if (a.isTvDevice()) {
                                                    ready.setOnPlayIntentListener(
                                                            wantsPlayback -> {
                                                                if (a.player == ready
                                                                        && a.playbackSessionId
                                                                                == sessionId) {
                                                                    updatePlaybackScreenOn(
                                                                            a, wantsPlayback);
                                                                    if (liveWatchdog != null) {
                                                                        liveWatchdog.playIntent(
                                                                                wantsPlayback);
                                                                    }
                                                                }
                                                            });
                                                }
                                                a.playbackOutputState = outputState;
                                                if (notifiedMpvFallback) {
                                                    a.toast("旧 MPV 释放较慢，本次已自动切换 Media3 续播");
                                                }
                                                try {
                                                    surface.setExternalNativeRenderer(
                                                            ready instanceof MpvPlayer);
                                                    if (activeSurface[0] != null
                                                            && activeSurface[0].isValid()) {
                                                        outputState.onSurfaceAttached(
                                                                System.identityHashCode(
                                                                        activeSurface[0]),
                                                                true,
                                                                SystemClock.elapsedRealtime());
                                                        if (surface.getWidth() > 0
                                                                && surface.getHeight() > 0) {
                                                            ready.setSurfaceSize(
                                                                    surface.getWidth(),
                                                                    surface.getHeight());
                                                        }
                                                        ready.setSurface(activeSurface[0]);
                                                    }
                                                    ready.bindSubtitles(
                                                            controls.subtitle,
                                                            text -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready) {
                                                                    controls.lastSubtitle =
                                                                            String.valueOf(text);
                                                                }
                                                            });
                                                    ready.setOnTextTracksChangedListener(
                                                            () -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready
                                                                        && a.playbackControls
                                                                                == controls) {
                                                                    controls
                                                                            .onPlayerTextTracksChanged();
                                                                }
                                                            });
                                                    ready.setOnAudioTracksChangedListener(
                                                            () -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready
                                                                        && a.playbackControls
                                                                                == controls) {
                                                                    controls
                                                                            .onPlayerAudioTracksChanged();
                                                                }
                                                            });
                                                    ready.setOnHdrChangedListener(
                                                            hdr -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready
                                                                        || a.isFinishing()) return;
                                                                boolean hdrSurface =
                                                                        hdr
                                                                                && surface
                                                                                        .usesSurfaceView();
                                                                surface.setHdrContent(hdr);
                                                                VideoOutput.setWindowHdrMode(
                                                                        a, hdrSurface);
                                                                if (a.playerChrome != null) {
                                                                    a.playerChrome
                                                                            .setHdrSurfaceActive(
                                                                                    hdrSurface);
                                                                }
                                                            });
                                                    ready.setOnBufferingListener(
                                                            (buf, pct) -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready
                                                                        || a.isFinishing()) return;
                                                                if (s != null
                                                                        && !"live".equals(s.key))
                                                                    TvPlaybackRecovery.event(
                                                                            a,
                                                                            ready,
                                                                            s,
                                                                            buf,
                                                                            () ->
                                                                                    ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId
                                                                                            && a.player
                                                                                                    == ready
                                                                                            && a.foreground
                                                                                            && a.prepared
                                                                                            && a.playing
                                                                                            && !a.seekGesture
                                                                                                    .active
                                                                                            && !a
                                                                                                    .seekBatch
                                                                                                    .belongsTo(
                                                                                                            ready,
                                                                                                            sessionId)
                                                                                            && !ready
                                                                                                    .isSeekInFlight(),
                                                                            () -> {
                                                                                if (!TvPlaybackRecovery
                                                                                        .budget(
                                                                                                ep,
                                                                                                SystemClock
                                                                                                        .elapsedRealtime(),
                                                                                                false))
                                                                                    return;
                                                                                TvRouteHistory
                                                                                        .sample(
                                                                                                a,
                                                                                                ready,
                                                                                                s.key,
                                                                                                v.id,
                                                                                                a.activeLine,
                                                                                                ep.name,
                                                                                                2);
                                                                                FreshOriginalTarget
                                                                                        next =
                                                                                                nextLineAfterPlaybackFailure(
                                                                                                        a,
                                                                                                        s,
                                                                                                        v,
                                                                                                        a.activeLine,
                                                                                                        a.activeEpisode,
                                                                                                        ep);
                                                                                if (next == null)
                                                                                    return;
                                                                                TvPlaybackRecovery
                                                                                        .mark(
                                                                                                next.episode);
                                                                                a.resumeAt =
                                                                                        TvHandoffClock
                                                                                                .confirmed(
                                                                                                        ep,
                                                                                                        next.episode,
                                                                                                        ready
                                                                                                                .getCurrentPosition(),
                                                                                                        ready
                                                                                                                .getDuration());
                                                                                a.toast(
                                                                                        "线路持续卡顿，切换至 "
                                                                                                + next.line
                                                                                                        .name);
                                                                                rememberEpisodeOnBackStack(
                                                                                        a,
                                                                                        next.line,
                                                                                        next.episode);
                                                                                resolveWithinPlayRequest(
                                                                                        a,
                                                                                        s,
                                                                                        v,
                                                                                        next.line,
                                                                                        next.episode);
                                                                            });
                                                                outputState.onBufferingChanged(
                                                                        buf,
                                                                        SystemClock
                                                                                .elapsedRealtime());
                                                                if (a.playerChrome != null) {
                                                                    a.playerChrome.setBuffering(
                                                                            buf, pct);
                                                                }
                                                                if (tvLiveOsd
                                                                        && a.liveOsd != null
                                                                        && (!buf || a.prepared)) {
                                                                    a.liveOsd.onBuffering(buf);
                                                                }
                                                                if (liveWatchdog != null
                                                                        && (!buf || a.prepared)) {
                                                                    liveWatchdog.buffering(buf);
                                                                }
                                                                if (!buf
                                                                        && !systemContainerUnsupported
                                                                        && ready
                                                                                .hasSustainedAudioUnderruns()
                                                                        && !ready.audioRecoveryPending) {
                                                                    recoverAudioStall(
                                                                            a,
                                                                            s,
                                                                            v,
                                                                            ep,
                                                                            ready,
                                                                            ready
                                                                                    .getCurrentPosition(),
                                                                            ticket,
                                                                            sessionId,
                                                                            false);
                                                                }
                                                            });
                                                    ready.setOnVideoOutputListener(
                                                            new MoviePlayer
                                                                    .OnVideoOutputListener() {
                                                                @Override
                                                                public void onFileOpened(
                                                                        MoviePlayer mp) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    outputState.onFileOpened();
                                                                }

                                                                @Override
                                                                public void onVideoTrackPresence(
                                                                        MoviePlayer mp,
                                                                        boolean hasVideoTrack) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    if (liveWatchdog != null
                                                                            && a.prepared
                                                                            && !hasVideoTrack) {
                                                                        liveWatchdog.ready();
                                                                    }
                                                                    outputState
                                                                            .onVideoTrackPresence(
                                                                                    hasVideoTrack,
                                                                                    SystemClock
                                                                                            .elapsedRealtime());
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                    maybeRecordLiveSuccess(
                                                                            a,
                                                                            ticket,
                                                                            sessionId,
                                                                            s,
                                                                            ep,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0],
                                                                            latestVideoWidth[0],
                                                                            latestVideoHeight[0],
                                                                            liveSuccessRecorded);
                                                                }

                                                                @Override
                                                                public void onFirstFrameRendered(
                                                                        MoviePlayer mp,
                                                                        Surface renderedSurface,
                                                                        long firstFrameMs) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    if (liveWatchdog != null)
                                                                        liveWatchdog.ready();
                                                                    if (a.playerChrome != null)
                                                                        a.playerChrome
                                                                                        .quietStartup =
                                                                                false;
                                                                    TvDanmuPlayback.trace(
                                                                            "phase=video-frame");
                                                                    TvWatchedEpisodeStill
                                                                            .afterFirstFrame(
                                                                                    a, s, v, ep,
                                                                                    surface, mp,
                                                                                    sessionId);
                                                                    int surfId =
                                                                            renderedSurface == null
                                                                                    ? 0
                                                                                    : System
                                                                                            .identityHashCode(
                                                                                                    renderedSurface);
                                                                    outputState
                                                                            .onFirstFrameRendered(
                                                                                    surfId,
                                                                                    firstFrameMs);
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                    maybeRecordLiveSuccess(
                                                                            a,
                                                                            ticket,
                                                                            sessionId,
                                                                            s,
                                                                            ep,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0],
                                                                            latestVideoWidth[0],
                                                                            latestVideoHeight[0],
                                                                            liveSuccessRecorded);
                                                                }

                                                                @Override
                                                                public void
                                                                        onVideoDecoderStartupStalled(
                                                                                MoviePlayer mp) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.prepared
                                                                            || a.isFinishing()
                                                                            || "live".equals(s.key)
                                                                            || a.playerChrome
                                                                                    == null) return;
                                                                    a.playerChrome.setTerminalError(
                                                                            "硬件解码启动失败，切换软解后仍未出画。请切换解码或换线。");
                                                                    releaseFailedVod(a, ready);
                                                                    showControls(a, true);
                                                                }

                                                                @Override
                                                                public void
                                                                        onVideoOutputUnconfirmed(
                                                                                MoviePlayer mp,
                                                                                String reason) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    outputState
                                                                            .onVideoOutputUnconfirmed();
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                }

                                                                @Override
                                                                public void onVideoOutputConfigured(
                                                                        MoviePlayer mp,
                                                                        Surface surf,
                                                                        boolean configured) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    int surfId =
                                                                            surf == null
                                                                                    ? 0
                                                                                    : System
                                                                                            .identityHashCode(
                                                                                                    surf);
                                                                    outputState.onMpvVoConfigured(
                                                                            surfId,
                                                                            configured,
                                                                            SystemClock
                                                                                    .elapsedRealtime());
                                                                    if (liveWatchdog != null
                                                                            && a.prepared
                                                                            && configured
                                                                            && surf != null
                                                                            && surf
                                                                                    == activeSurface[
                                                                                            0]) {
                                                                        liveWatchdog.ready();
                                                                    }
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                    if (configured) {
                                                                        maybeRecordLiveSuccess(
                                                                                a,
                                                                                ticket,
                                                                                sessionId,
                                                                                s,
                                                                                ep,
                                                                                ready,
                                                                                outputState,
                                                                                activeSurface[0],
                                                                                latestVideoWidth[0],
                                                                                latestVideoHeight[
                                                                                        0],
                                                                                liveSuccessRecorded);
                                                                    }
                                                                }
                                                            });
                                                    ready.setOnPreparedListener(
                                                            mp -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready
                                                                        || a.isFinishing()) return;
                                                                if (liveWatchdog != null
                                                                        && !liveWatchdog
                                                                                .isCurrent())
                                                                    return;
                                                                if (ep.media != null
                                                                        && ep.media.has(
                                                                                "_liveAttemptId")
                                                                        && !LiveController
                                                                                .ownsLiveAttempt(
                                                                                        a, ep))
                                                                    return;
                                                                TvHistoryResumeRecovery startup =
                                                                        a.historyResumeRecovery;
                                                                if (startup != null
                                                                        && startup.matches(
                                                                                s.key,
                                                                                v.id,
                                                                                a.activeLine,
                                                                                a.activeEpisode)) {
                                                                    if (!startup.current(a)) {
                                                                        releaseFailedVod(a, ready);
                                                                        return;
                                                                    }
                                                                    if (startup.remaining(
                                                                                            SystemClock
                                                                                                    .elapsedRealtime())
                                                                                    == 0
                                                                            || !startup
                                                                                    .acceptsDuration(
                                                                                            mp
                                                                                                    .getDuration())) {
                                                                        CatalogScreen
                                                                                .retryHistoryResumeStartup(
                                                                                        a, s, v);
                                                                        releaseFailedVod(a, ready);
                                                                        return;
                                                                    }
                                                                }
                                                                a.prepared = true;
                                                                if (!TvHandoffClock.acceptsTransfer(
                                                                        ep, mp.getDuration())) {
                                                                    a.resumeAt = 0;
                                                                    if (a.playingBookmark != null) {
                                                                        a.playingBookmark.position =
                                                                                0;
                                                                        a.playingBookmark
                                                                                        .prerollEnd =
                                                                                0;
                                                                        a.playingBookmark
                                                                                        .tvCheckpoint =
                                                                                null;
                                                                    }
                                                                    android.widget.Toast.makeText(
                                                                                    a,
                                                                                    "版本时长不一致，未自动续播",
                                                                                    android.widget
                                                                                            .Toast
                                                                                            .LENGTH_LONG)
                                                                            .show();
                                                                }
                                                                if (tvLiveOsd
                                                                        && a.liveOsd != null) {
                                                                    a.liveOsd.prepared(
                                                                            mp.mediaBadges(),
                                                                            latestVideoWidth[0],
                                                                            latestVideoHeight[0]);
                                                                }
                                                                CrashReportStore.notePlayerState(
                                                                        a,
                                                                        CrashReportStore.ExitPhase
                                                                                .PLAYER_PREPARED);
                                                                a.historyFallbackInFlight = false;
                                                                a.historyFallbackBookmark = null;
                                                                TvHistoryResumeRecovery recovery =
                                                                        a.historyResumeRecovery;
                                                                if (recovery != null
                                                                        && recovery.timeout != null)
                                                                    a.ui.removeCallbacks(
                                                                            recovery.timeout);
                                                                a.historyResumeRecovery = null;
                                                                boolean hdr = mp.isHdrVideo();
                                                                boolean hdrSurface =
                                                                        hdr
                                                                                && surface
                                                                                        .usesSurfaceView();
                                                                surface.setHdrContent(hdr);
                                                                VideoOutput.setWindowHdrMode(
                                                                        a, hdrSurface);
                                                                outputState.onForegroundChanged(
                                                                        a.foreground,
                                                                        SystemClock
                                                                                .elapsedRealtime());
                                                                outputState.onDecoderPrepared(
                                                                        SystemClock
                                                                                .elapsedRealtime(),
                                                                        a.foreground);
                                                                Boolean knownVideoTrack =
                                                                        mp.hasConfirmedVideoTrack();
                                                                if (liveWatchdog != null
                                                                        && (Boolean.FALSE.equals(
                                                                                        knownVideoTrack)
                                                                                || mp
                                                                                                instanceof
                                                                                                MpvPlayer
                                                                                        && isMpvVoConfigured(
                                                                                                mp,
                                                                                                activeSurface[
                                                                                                        0]))) {
                                                                    liveWatchdog.ready();
                                                                }
                                                                if (knownVideoTrack != null) {
                                                                    outputState
                                                                            .onVideoTrackPresence(
                                                                                    knownVideoTrack
                                                                                            .booleanValue(),
                                                                                    SystemClock
                                                                                            .elapsedRealtime());
                                                                }
                                                                if (a.playerChrome != null) {
                                                                    a.playerChrome
                                                                            .setHdrSurfaceActive(
                                                                                    hdrSurface);
                                                                }
                                                                syncChromeLoadingForOutputState(
                                                                        a,
                                                                        ready,
                                                                        outputState,
                                                                        activeSurface[0]);
                                                                maybeRecordLiveSuccess(
                                                                        a,
                                                                        ticket,
                                                                        sessionId,
                                                                        s,
                                                                        ep,
                                                                        ready,
                                                                        outputState,
                                                                        activeSurface[0],
                                                                        latestVideoWidth[0],
                                                                        latestVideoHeight[0],
                                                                        liveSuccessRecorded);
                                                                a.playing =
                                                                        a.foreground
                                                                                && playWhenPrepared;
                                                                try {
                                                                    if (a.playing) mp.start();
                                                                    else {
                                                                        mp.pause();
                                                                        updatePlaybackScreenOn(
                                                                                a, false);
                                                                    }
                                                                } catch (Exception startErr) {
                                                                    handleRecoverablePlaybackException(
                                                                            a,
                                                                            ticket,
                                                                            sessionId,
                                                                            ready,
                                                                            s,
                                                                            v,
                                                                            ep,
                                                                            "onPrepared.start",
                                                                            startErr);
                                                                    return;
                                                                }
                                                                controls.prepared();
                                                                if (!"live".equals(s.key)
                                                                        && a.foreground
                                                                        && !ep.media.optBoolean(
                                                                                "_dvColorWarned")) {
                                                                    String dvEpName =
                                                                            ep.media.optString(
                                                                                    "_episodeName",
                                                                                    ep.name != null
                                                                                            ? ep.name
                                                                                            : "");
                                                                    String dvLineName =
                                                                            ep.media.optString(
                                                                                    "_lineName",
                                                                                    a.activeLine
                                                                                                            != null
                                                                                                    && a.activeLine
                                                                                                                    .name
                                                                                                            != null
                                                                                            ? a.activeLine
                                                                                                    .name
                                                                                            : "");
                                                                    if (MoviePlayer
                                                                            .looksLikeTranscodedDolbyVisionColorRisk(
                                                                                    dvEpName,
                                                                                    dvLineName,
                                                                                    mp
                                                                                            .activeVideoMimeType())) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_dvColorWarned",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.toast(
                                                                                "纯杜比视界片源经转码易偏色，建议选"
                                                                                        + " HDR10 / SDR"
                                                                                        + " / DV+HDR"
                                                                                        + " 片源");
                                                                    }
                                                                }
                                                                savePlaybackHistoryOnPrepared(a);
                                                                a.playStatus.setText(
                                                                        a.playing
                                                                                ? ("live"
                                                                                                .equals(
                                                                                                        s.key)
                                                                                        ? (a
                                                                                                        .isTvDevice()
                                                                                                ? LiveController
                                                                                                        .TV_LIVE_PLAY_STATUS
                                                                                                : "正在直播 ·"
                                                                                                        + " 单击显示选台工具栏")
                                                                                        : (a
                                                                                                        .isTvDevice()
                                                                                                ? "正在播放 ·"
                                                                                                        + " 确认暂停"
                                                                                                        + " · 上下键显示工具条"
                                                                                                : "正在播放 ·"
                                                                                                        + " 双击暂停"
                                                                                                        + " · 左右滑快进"
                                                                                                        + " · 上下滑调亮度音量"))
                                                                                : (a.isTvDevice()
                                                                                        ? "已暂停 ·"
                                                                                                + " 按确认继续"
                                                                                        : "已暂停 ·"
                                                                                                + " 双击继续"));
                                                                clock(
                                                                        a,
                                                                        ticket,
                                                                        sessionId,
                                                                        surface,
                                                                        activeSurface,
                                                                        s,
                                                                        v,
                                                                        ep);
                                                                if (a.changingMiniEpisode) {
                                                                    a.changingMiniEpisode = false;
                                                                    minimizePlayback(a);
                                                                } else if (a.playing) {
                                                                    if (a.playerLocked) {
                                                                        showControls(a, false);
                                                                    } else if ("live"
                                                                            .equals(s.key)) {
                                                                        showControls(a, false);
                                                                    } else scheduleHide(a);
                                                                }
                                                            });
                                                    ready.setOnVideoSizeChangedListener(
                                                            (mp, w, h) -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready) {
                                                                    latestVideoWidth[0] = w;
                                                                    latestVideoHeight[0] = h;
                                                                    if (w > 0 && h > 0) {
                                                                        outputState
                                                                                .onVideoTrackPresence(
                                                                                        true,
                                                                                        SystemClock
                                                                                                .elapsedRealtime());
                                                                    }
                                                                    if (w > 0
                                                                            && h > 0
                                                                            && mp.isHdrVideo()) {
                                                                        boolean hdrSurface =
                                                                                surface
                                                                                        .usesSurfaceView();
                                                                        surface.setHdrContent(true);
                                                                        VideoOutput
                                                                                .setWindowHdrMode(
                                                                                        a,
                                                                                        hdrSurface);
                                                                        if (a.playerChrome
                                                                                != null) {
                                                                            a.playerChrome
                                                                                    .setHdrSurfaceActive(
                                                                                            hdrSurface);
                                                                        }
                                                                    }
                                                                    controls.resize(w, h);
                                                                    if (tvLiveOsd
                                                                            && a.liveOsd != null
                                                                            && a.prepared) {
                                                                        a.liveOsd.prepared(
                                                                                mp.mediaBadges(),
                                                                                w,
                                                                                h);
                                                                    }
                                                                    maybeRecordLiveSuccess(
                                                                            a,
                                                                            ticket,
                                                                            sessionId,
                                                                            s,
                                                                            ep,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0],
                                                                            w,
                                                                            h,
                                                                            liveSuccessRecorded);
                                                                }
                                                            });
                                                    ready.setOnCompletionListener(
                                                            mp -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready)
                                                                    return;
                                                                outputState.onCompleted();
                                                                updatePlaybackScreenOn(a, false);
                                                                if (a.markerHost != null)
                                                                    a.markerHost.abort();
                                                                int curPos =
                                                                        ready.getCurrentPosition();
                                                                int curDur = ready.getDuration();
                                                                if (curDur <= 0
                                                                        && a.playingBookmark != null
                                                                        && a.playingBookmark
                                                                                        .duration
                                                                                > 0) {
                                                                    curDur =
                                                                            a.playingBookmark
                                                                                    .duration;
                                                                }
                                                                int eofRetries =
                                                                        Math.max(
                                                                                ep.media.optInt(
                                                                                        "_eofReconnectCount",
                                                                                        0),
                                                                                a.activeEpisode
                                                                                                        != null
                                                                                                && a.activeEpisode
                                                                                                                .media
                                                                                                        != null
                                                                                        ? a
                                                                                                .activeEpisode
                                                                                                .media
                                                                                                .optInt(
                                                                                                        "_eofReconnectCount",
                                                                                                        0)
                                                                                        : 0);
                                                                if (MoviePlayer
                                                                                .isPrematureProgressiveEnd(
                                                                                        "live"
                                                                                                .equals(
                                                                                                        s.key),
                                                                                        curPos,
                                                                                        curDur)
                                                                        && eofRetries < 3
                                                                        && a.activeLine != null
                                                                        && a.activeEpisode
                                                                                != null) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_eofReconnectCount",
                                                                                eofRetries + 1);
                                                                        if (a.activeEpisode.media
                                                                                != null) {
                                                                            a.activeEpisode.media
                                                                                    .put(
                                                                                            "_eofReconnectCount",
                                                                                            eofRetries
                                                                                                    + 1);
                                                                        }
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    a.resumeAt = curPos;
                                                                    a.toast("网络波动，正在断点续连…");
                                                                    a.playStatus.setText(
                                                                            "网络中断，正在断点续连…");
                                                                    final Cms.Line retryLine =
                                                                            a.activeLine;
                                                                    final Cms.Episode retryEp =
                                                                            a.activeEpisode;
                                                                    a.ui.postDelayed(
                                                                            () -> {
                                                                                if (ticket
                                                                                                == a.generation
                                                                                        && sessionId
                                                                                                == a.playbackSessionId
                                                                                        && !a
                                                                                                .isFinishing()) {
                                                                                    resolveWithinPlayRequest(
                                                                                            a, s, v,
                                                                                            retryLine,
                                                                                            retryEp);
                                                                                }
                                                                            },
                                                                            450L);
                                                                    return;
                                                                }
                                                                if (!"live".equals(s.key)
                                                                        && curDur > 0
                                                                        && curPos >= curDur - 1500)
                                                                    ViewingLibrary.observeFrame(
                                                                            a, s.key, v.id, ep.name,
                                                                            ready, true);
                                                                if (a.playingBookmark != null) {
                                                                    if (curDur > 0) {
                                                                        a.playingBookmark.duration =
                                                                                curDur;
                                                                        a.playingBookmark.position =
                                                                                Math.max(
                                                                                        a.playingBookmark
                                                                                                .position,
                                                                                        curDur);
                                                                    } else if (a.playingBookmark
                                                                                    .position
                                                                            <= 0) {
                                                                        a.playingBookmark.position =
                                                                                1000;
                                                                    }
                                                                }
                                                                if (a.pendingHistoryMigration
                                                                                != null
                                                                        && a.pendingHistoryMigration
                                                                                .matchesSavedBookmark(
                                                                                        a.playingBookmark)) {
                                                                    tryCommitPendingHistoryMigration(
                                                                            a, true);
                                                                } else {
                                                                    savePlaybackHistory(a, true);
                                                                }
                                                                a.playing = false;
                                                                stopEmbySession(a);
                                                                a.playStatus.setText("播放结束");
                                                                controls.completed();
                                                            });
                                                    final boolean[] cmsRefreshStarted = {false};
                                                    ready.setOnErrorListener(
                                                            (mp, what, extra) -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready)
                                                                    return true;
                                                                if (cmsRefreshStarted[0])
                                                                    return true;
                                                                boolean rejected =
                                                                        s.key.startsWith("ct@")
                                                                                && !s
                                                                                        .isNetdiskSite()
                                                                                && PlaybackFailure
                                                                                        .rejectedAtStart(
                                                                                                what,
                                                                                                mp
                                                                                                        .libraryHttpStatus(),
                                                                                                a.prepared);
                                                                boolean unavailable =
                                                                        TvPlaybackRecovery
                                                                                        .unavailable(
                                                                                                s,
                                                                                                mp)
                                                                                || rejected
                                                                                || (mp
                                                                                                        .libraryHttpStatus()
                                                                                                == 403
                                                                                        && mp
                                                                                                .failedMediaSegment()
                                                                                        && ep.media
                                                                                                != null
                                                                                        && ep.media
                                                                                                .optBoolean(
                                                                                                        "_segmentRenewed"));
                                                                if (PlaybackFailure.decoderFallback(
                                                                                what)
                                                                        && ep.media != null) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_watchDecoderFailed",
                                                                                true);
                                                                    } catch (
                                                                            org.json.JSONException
                                                                                    ignored) {
                                                                    }
                                                                }
                                                                String libraryHold =
                                                                        TvPlaybackRecovery
                                                                                .holdMessage(
                                                                                        a, s, mp,
                                                                                        what);
                                                                if (libraryHold != null) {
                                                                    releaseFailedVod(a, ready);
                                                                    if (a.playerChrome != null)
                                                                        a.playerChrome
                                                                                .setTerminalError(
                                                                                        libraryHold);
                                                                    a.playStatus.setText(
                                                                            libraryHold);
                                                                    showControls(a, true);
                                                                    a.toast(libraryHold);
                                                                    return true;
                                                                }
                                                                if (liveWatchdog != null) {
                                                                    liveWatchdog.fail(
                                                                            mp.getFailureMessage(
                                                                                    what));
                                                                    return true;
                                                                }
                                                                if (a.markerHost != null)
                                                                    a.markerHost.abort();
                                                                int currentPos =
                                                                        mp.getCurrentPosition();
                                                                if (what == 2004
                                                                        && renewSegment(
                                                                                a,
                                                                                s,
                                                                                v,
                                                                                ep,
                                                                                mp,
                                                                                currentPos))
                                                                    return true;
                                                                int preservedResumePos =
                                                                        currentPos > 0
                                                                                        && (a.prepared
                                                                                                || a.resumeAt
                                                                                                        <= 0)
                                                                                ? currentPos
                                                                                : Math.max(
                                                                                        0,
                                                                                        a.resumeAt);
                                                                if (audioStallFallback(mp, ep)
                                                                        && what != 2004) {
                                                                    finishAudioStall(a, mp);
                                                                    return true;
                                                                }
                                                                if (what == 1003
                                                                        && !unavailable
                                                                        && !systemContainerUnsupported
                                                                        && recoverAudioStall(
                                                                                a,
                                                                                s,
                                                                                v,
                                                                                ep,
                                                                                mp,
                                                                                currentPos,
                                                                                ticket,
                                                                                sessionId,
                                                                                true)) return true;
                                                                int failedExtLoopPort =
                                                                        extractExternalLoopbackPort(
                                                                                ep.url);
                                                                if (failedExtLoopPort > 0
                                                                        && PlaybackFailure
                                                                                .retryableAsIo(
                                                                                        what)) {
                                                                    markLoopbackPortUnreachable(
                                                                            failedExtLoopPort);
                                                                    if (tryAdvanceQualityOrLiveStream(
                                                                            a, ticket, s, v, ep)) {
                                                                        return true;
                                                                    }
                                                                }
                                                                // A short-lived link may be
                                                                // refreshed by its own plugin once.
                                                                // Never reconnect a rejected
                                                                // address as a network stall.
                                                                boolean renewPlugin =
                                                                        rejected
                                                                                && mp
                                                                                                .libraryHttpStatus()
                                                                                        == 403
                                                                                && a.historyFallbackBookmark
                                                                                        != null
                                                                                && !s.supported()
                                                                                && !ep.media
                                                                                        .optBoolean(
                                                                                                "_fastPlayerReResolve");
                                                                if ((!unavailable || renewPlugin)
                                                                        && a.historyResumeRecovery
                                                                                == null
                                                                        && a.activeLine != null
                                                                        && a.activeEpisode != null
                                                                        && !mp
                                                                                .isUnsupportedDolbyVisionProfile5()
                                                                        && !ep.media.optBoolean(
                                                                                "_dvProfile5Detected")
                                                                        && !shouldProbeIsoOnPlaybackError(
                                                                                "live"
                                                                                        .equals(
                                                                                                s.key),
                                                                                mp
                                                                                        instanceof
                                                                                        MpvPlayer,
                                                                                what,
                                                                                a.prepared,
                                                                                ep)
                                                                        && shouldFreshReResolveOriginalLine(
                                                                                s,
                                                                                a.activeLine,
                                                                                ep,
                                                                                a.prepared,
                                                                                currentPos,
                                                                                a.historyFallbackBookmark)
                                                                        && (a.activeEpisode.media
                                                                                        == null
                                                                                || !a.activeEpisode
                                                                                        .media
                                                                                        .optBoolean(
                                                                                                "_freshReResolve",
                                                                                                false))) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_freshReResolve",
                                                                                true);
                                                                        if (a.activeEpisode.media
                                                                                != null) {
                                                                            a.activeEpisode.media
                                                                                    .put(
                                                                                            "_freshReResolve",
                                                                                            true);
                                                                        }
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    triggerFreshOriginalLineReResolve(
                                                                            a,
                                                                            ticket,
                                                                            s,
                                                                            v,
                                                                            a.activeLine,
                                                                            a.activeEpisode,
                                                                            ep != null
                                                                                    ? ep.url
                                                                                    : "",
                                                                            preservedResumePos);
                                                                    return true;
                                                                }
                                                                boolean stuckTimeout =
                                                                        what == 1003
                                                                                || mp
                                                                                        .isLastErrorStuckPlayer();
                                                                if (!unavailable
                                                                        && !"live".equals(s.key)
                                                                        && (PlaybackFailure
                                                                                        .retryableAsIo(
                                                                                                what)
                                                                                || stuckTimeout)
                                                                        && (currentPos > 0
                                                                                || preservedResumePos
                                                                                        > 0)
                                                                        && a.activeLine != null
                                                                        && a.activeEpisode
                                                                                != null) {
                                                                    int ioRetries =
                                                                            Math.max(
                                                                                    ep.media.optInt(
                                                                                            "_ioReconnectCount",
                                                                                            0),
                                                                                    a.activeEpisode
                                                                                                            .media
                                                                                                    != null
                                                                                            ? a
                                                                                                    .activeEpisode
                                                                                                    .media
                                                                                                    .optInt(
                                                                                                            "_ioReconnectCount",
                                                                                                            0)
                                                                                            : 0);
                                                                    if (ioRetries < 2) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_ioReconnectCount",
                                                                                    ioRetries + 1);
                                                                            if (a.activeEpisode
                                                                                            .media
                                                                                    != null) {
                                                                                a.activeEpisode
                                                                                        .media.put(
                                                                                        "_ioReconnectCount",
                                                                                        ioRetries
                                                                                                + 1);
                                                                            }
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        int targetResumePos =
                                                                                stuckTimeout
                                                                                                && ioRetries
                                                                                                        >= 1
                                                                                        ? Math.max(
                                                                                                0,
                                                                                                preservedResumePos
                                                                                                        - 5000)
                                                                                        : preservedResumePos;
                                                                        a.resumeAt =
                                                                                targetResumePos;
                                                                        a.toast(
                                                                                stuckTimeout
                                                                                        ? "跳转缓冲较慢，正在重新定位续播…"
                                                                                        : "连接波动，正在刷新播放链接并续播…");
                                                                        a.playStatus.setText(
                                                                                stuckTimeout
                                                                                        ? "正在重新定位续播…"
                                                                                        : "连接波动，正在刷新播放链接…");
                                                                        final Cms.Line retryLine =
                                                                                a.activeLine;
                                                                        final Cms.Episode retryEp =
                                                                                a.activeEpisode;
                                                                        final boolean directReopen =
                                                                                stuckTimeout
                                                                                        && ioRetries
                                                                                                == 0
                                                                                        && ep.url
                                                                                                != null
                                                                                        && Cms
                                                                                                .isMedia(
                                                                                                        ep.url);
                                                                        a.ui.postDelayed(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId
                                                                                            && !a
                                                                                                    .isFinishing()) {
                                                                                        if (directReopen) {
                                                                                            playerPage(
                                                                                                    a,
                                                                                                    s,
                                                                                                    v,
                                                                                                    ep,
                                                                                                    playWhenPrepared);
                                                                                        } else {
                                                                                            resolveWithinPlayRequest(
                                                                                                    a,
                                                                                                    s,
                                                                                                    v,
                                                                                                    retryLine,
                                                                                                    retryEp);
                                                                                        }
                                                                                    }
                                                                                },
                                                                                500L);
                                                                        return true;
                                                                    }
                                                                }
                                                                if (mp instanceof SystemPlayer
                                                                        && !ep.media.optBoolean(
                                                                                "_systemErrorFallback")) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_systemErrorFallback",
                                                                                true);
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    a.resumeAt = preservedResumePos;
                                                                    a.playStatus.setText(
                                                                            "系统播放器不支持该格式，正在切换内置解码内核…");
                                                                    a.ui.post(
                                                                            () -> {
                                                                                if (ticket
                                                                                                == a.generation
                                                                                        && sessionId
                                                                                                == a.playbackSessionId
                                                                                        && !a
                                                                                                .isFinishing()) {
                                                                                    playerPage(
                                                                                            a,
                                                                                            s,
                                                                                            v,
                                                                                            ep,
                                                                                            playWhenPrepared);
                                                                                }
                                                                            });
                                                                    return true;
                                                                }
                                                                if (mp instanceof MpvPlayer
                                                                        && !ep.media.optBoolean(
                                                                                "_mpvFallback")) {
                                                                    boolean autoEnteredMpv =
                                                                            ep.media.optBoolean(
                                                                                            "_dvMpvFallback")
                                                                                    || ep.media
                                                                                            .optBoolean(
                                                                                                    "_autoMpvFallback");
                                                                    try {
                                                                        ep.media.put(
                                                                                "_mpvFallback",
                                                                                true);
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    if (!autoEnteredMpv) {
                                                                        a.resumeAt =
                                                                                preservedResumePos;
                                                                        a.playStatus.setText(
                                                                                "MPV 播放异常，正在切换 Media3"
                                                                                        + " 内核…");
                                                                        a.ui.post(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId)
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                });
                                                                        return true;
                                                                    }
                                                                    boolean dvP5Marked =
                                                                            ep.media.optBoolean(
                                                                                    "_dvProfile5Detected");
                                                                    if (dvP5Marked
                                                                            && tryEmbyLegacyTranscodeFallback(
                                                                                    a,
                                                                                    ticket,
                                                                                    sessionId,
                                                                                    s,
                                                                                    v,
                                                                                    ep,
                                                                                    preservedResumePos,
                                                                                    playWhenPrepared)) {
                                                                        return true;
                                                                    }
                                                                    if (!dvP5Marked
                                                                            && !ep.media.optBoolean(
                                                                                    "_systemFallback")
                                                                            && !shouldBlockSystemPlayerFallback(
                                                                                    false,
                                                                                    false,
                                                                                    a.prefs.getInt(
                                                                                            Prefs
                                                                                                    .PLAYER_ENGINE,
                                                                                            0))) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_systemFallback",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt =
                                                                                preservedResumePos;
                                                                        a.playStatus.setText(
                                                                                "正在切换至系统硬件播放器…");
                                                                        a.ui.post(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId)
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                });
                                                                        return true;
                                                                    }
                                                                }
                                                                boolean isLiveForIso =
                                                                        "live".equals(s.key)
                                                                                || ep.media
                                                                                        .optBoolean(
                                                                                                "live");
                                                                if (shouldFallbackMountedIsoToMpv(
                                                                        isLiveForIso,
                                                                        mp instanceof MpvPlayer,
                                                                        what,
                                                                        ep,
                                                                        MpvPlayer.isAvailable())) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_autoMpvFallback",
                                                                                true);
                                                                        ep.media.remove(
                                                                                "_softwareFallback");
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    a.resumeAt = preservedResumePos;
                                                                    if (a.playStatus != null) {
                                                                        a.playStatus.setText(
                                                                                "蓝光/DVD 原盘切换 MPV 内核播放…");
                                                                    }
                                                                    a.ui.post(
                                                                            () -> {
                                                                                if (ticket
                                                                                                == a.generation
                                                                                        && sessionId
                                                                                                == a.playbackSessionId
                                                                                        && !a
                                                                                                .isFinishing()) {
                                                                                    playerPage(
                                                                                            a,
                                                                                            s,
                                                                                            v,
                                                                                            ep,
                                                                                            playWhenPrepared);
                                                                                }
                                                                            });
                                                                    return true;
                                                                }
                                                                boolean unsupportedDvP5Early =
                                                                        mp
                                                                                .isUnsupportedDolbyVisionProfile5();
                                                                boolean dvP5AnyMode =
                                                                        unsupportedDvP5Early
                                                                                || ep.media
                                                                                        .optBoolean(
                                                                                                "_dvProfile5Detected");
                                                                if (!unavailable
                                                                        && PlaybackFailure
                                                                                .decoderFallback(
                                                                                        what)
                                                                        && (dvP5AnyMode
                                                                                || a.prefs.getInt(
                                                                                                Prefs
                                                                                                        .DECODER_MODE,
                                                                                                0)
                                                                                        == 0)) {
                                                                    boolean unsupportedDvP5 =
                                                                            unsupportedDvP5Early;
                                                                    if (unsupportedDvP5) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_dvProfile5Detected",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                    }
                                                                    boolean dvP5Marked =
                                                                            unsupportedDvP5
                                                                                    || ep.media
                                                                                            .optBoolean(
                                                                                                    "_dvProfile5Detected");
                                                                    JSONObject drmForFallback =
                                                                            ep.media.optJSONObject(
                                                                                    "drm");
                                                                    String drmSchemeForFallback =
                                                                            drmForFallback == null
                                                                                    ? ep.media
                                                                                            .optString(
                                                                                                    "drmScheme",
                                                                                                    "")
                                                                                    : drmForFallback
                                                                                            .optString(
                                                                                                    "scheme",
                                                                                                    drmForFallback
                                                                                                            .optString(
                                                                                                                    "type",
                                                                                                                    ""));
                                                                    if (dvP5Marked
                                                                            && tryEmbyLegacyTranscodeFallback(
                                                                                    a,
                                                                                    ticket,
                                                                                    sessionId,
                                                                                    s,
                                                                                    v,
                                                                                    ep,
                                                                                    preservedResumePos,
                                                                                    playWhenPrepared)) {
                                                                        return true;
                                                                    }
                                                                    if (dvP5Marked
                                                                            && drmSchemeForFallback
                                                                                    .isEmpty()
                                                                            && a.prefs.getInt(
                                                                                            Prefs
                                                                                                    .DECODER_MODE,
                                                                                            0)
                                                                                    != 2
                                                                            && !ep.media.optBoolean(
                                                                                    "_dvGlToneMap")
                                                                            && !ep.media.optBoolean(
                                                                                    "_dvGlFallback")) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_dvGlToneMap",
                                                                                    true);
                                                                            ep.media.remove(
                                                                                    "_softwareFallback");
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt =
                                                                                preservedResumePos;
                                                                        a.playStatus.setText(
                                                                                "检测到杜比视界 Profile 5，正在启用"
                                                                                        + " GPU 零拷贝色彩映射…");
                                                                        a.ui.post(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId)
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                });
                                                                        return true;
                                                                    }
                                                                    if (mp.isDv5GlToneMapActive()) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_dvGlFallback",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                    }
                                                                    if (shouldRouteUnsupportedDvToMpv(
                                                                            dvP5Marked,
                                                                            ep.media.optBoolean(
                                                                                    "_dvMpvFallback"),
                                                                            ep.media.optBoolean(
                                                                                    "_mpvFallback"),
                                                                            drmSchemeForFallback
                                                                                    .isEmpty(),
                                                                            MpvPlayer
                                                                                    .isAvailable())) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_dvMpvFallback",
                                                                                    true);
                                                                            ep.media.put(
                                                                                    "_dvToneMapMpv",
                                                                                    true);
                                                                            ep.media.remove(
                                                                                    "_softwareFallback");
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt =
                                                                                preservedResumePos;
                                                                        a.playStatus.setText(
                                                                                "检测到杜比视界 Profile 5，正在切换"
                                                                                        + " MPV 色彩映射内核…");
                                                                        a.ui.post(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId)
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                });
                                                                        return true;
                                                                    }
                                                                    if (a.prefs.getInt(
                                                                                    Prefs
                                                                                            .DECODER_MODE,
                                                                                    0)
                                                                            != 0) {
                                                                        // Non-auto decoder modes
                                                                        // only run DV5 recovery;
                                                                        // skip generic SW/System
                                                                        // decoder fallbacks.
                                                                    } else if (currentPos >= 5000
                                                                            && !ep.media.optBoolean(
                                                                                    "_hwRetry")
                                                                            && !ep.media.optBoolean(
                                                                                    "_softwareFallback")
                                                                            && !ep.media.optBoolean(
                                                                                    "_systemFallback")
                                                                            && !dvP5Marked) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_hwRetry",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt = currentPos;
                                                                        a.playStatus.setText(
                                                                                "解码器波动，正在重新初始化硬件解码…");
                                                                        a.ui.postDelayed(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId
                                                                                            && !a
                                                                                                    .isFinishing()) {
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                    }
                                                                                },
                                                                                250L);
                                                                        return true;
                                                                    }
                                                                    if (a.prefs.getInt(
                                                                                    Prefs
                                                                                            .DECODER_MODE,
                                                                                    0)
                                                                            == 0) {
                                                                        if (!ep.media.optBoolean(
                                                                                        "_softwareFallback")
                                                                                && !dvP5Marked) {
                                                                            try {
                                                                                ep.media.put(
                                                                                        "_softwareFallback",
                                                                                        true);
                                                                                ep.media.put(
                                                                                        "_fallbackMode",
                                                                                        mp
                                                                                                .softFallbackMode());
                                                                            } catch (
                                                                                    Exception
                                                                                            ignored) {
                                                                            }
                                                                            a.resumeAt =
                                                                                    preservedResumePos;
                                                                            a.playStatus.setText(
                                                                                    "正在尝试内置软解码…");
                                                                            a.ui.post(
                                                                                    () -> {
                                                                                        if (ticket
                                                                                                        == a.generation
                                                                                                && sessionId
                                                                                                        == a.playbackSessionId)
                                                                                            playerPage(
                                                                                                    a,
                                                                                                    s,
                                                                                                    v,
                                                                                                    ep,
                                                                                                    playWhenPrepared);
                                                                                    });
                                                                            return true;
                                                                        }
                                                                        if (shouldAutoFallbackToMpvBeforeSystem(
                                                                                ep.media.optBoolean(
                                                                                        "_softwareFallback"),
                                                                                ep.media.optBoolean(
                                                                                        "_autoMpvFallback"),
                                                                                ep.media.optBoolean(
                                                                                        "_mpvFallback"),
                                                                                drmSchemeForFallback
                                                                                        .isEmpty(),
                                                                                MpvPlayer
                                                                                        .isAvailable())) {
                                                                            try {
                                                                                ep.media.put(
                                                                                        "_autoMpvFallback",
                                                                                        true);
                                                                                if (mp
                                                                                                .isDolbyVisionTrackDetected()
                                                                                        || mp
                                                                                                .isHdrVideo()
                                                                                        || dvP5Marked) {
                                                                                    ep.media.put(
                                                                                            "_dvToneMapMpv",
                                                                                            true);
                                                                                }
                                                                                ep.media.remove(
                                                                                        "_softwareFallback");
                                                                            } catch (
                                                                                    Exception
                                                                                            ignored) {
                                                                            }
                                                                            a.resumeAt =
                                                                                    preservedResumePos;
                                                                            a.playStatus.setText(
                                                                                    "正在切换 MPV"
                                                                                            + " 高兼容色彩内核…");
                                                                            a.ui.post(
                                                                                    () -> {
                                                                                        if (ticket
                                                                                                        == a.generation
                                                                                                && sessionId
                                                                                                        == a.playbackSessionId)
                                                                                            playerPage(
                                                                                                    a,
                                                                                                    s,
                                                                                                    v,
                                                                                                    ep,
                                                                                                    playWhenPrepared);
                                                                                    });
                                                                            return true;
                                                                        }
                                                                        if (!ep.media.optBoolean(
                                                                                        "_systemFallback")
                                                                                && !shouldBlockSystemPlayerFallback(
                                                                                        unsupportedDvP5,
                                                                                        dvP5Marked,
                                                                                        a.prefs
                                                                                                .getInt(
                                                                                                        Prefs
                                                                                                                .PLAYER_ENGINE,
                                                                                                        0))) {
                                                                            try {
                                                                                ep.media.put(
                                                                                        "_systemFallback",
                                                                                        true);
                                                                            } catch (
                                                                                    Exception
                                                                                            ignored) {
                                                                            }
                                                                            a.resumeAt =
                                                                                    preservedResumePos;
                                                                            a.playStatus.setText(
                                                                                    "正在切换至系统硬件播放器…");
                                                                            a.ui.post(
                                                                                    () -> {
                                                                                        if (ticket
                                                                                                        == a.generation
                                                                                                && sessionId
                                                                                                        == a.playbackSessionId)
                                                                                            playerPage(
                                                                                                    a,
                                                                                                    s,
                                                                                                    v,
                                                                                                    ep,
                                                                                                    playWhenPrepared);
                                                                                    });
                                                                            return true;
                                                                        }
                                                                    }
                                                                }
                                                                final Runnable
                                                                        continueTerminalError =
                                                                                () -> {
                                                                                    if (tryAdvanceQualityOrLiveStream(
                                                                                            a,
                                                                                            ticket,
                                                                                            s, v,
                                                                                            ep)) {
                                                                                        return;
                                                                                    }
                                                                                    TvRouteHistory
                                                                                            .sample(
                                                                                                    a,
                                                                                                    ready,
                                                                                                    s.key,
                                                                                                    v.id,
                                                                                                    a.activeLine,
                                                                                                    ep.name,
                                                                                                    0);
                                                                                    FreshOriginalTarget
                                                                                            next =
                                                                                                    nextLineAfterPlaybackFailure(
                                                                                                            a,
                                                                                                            s,
                                                                                                            v,
                                                                                                            a.activeLine,
                                                                                                            a.activeEpisode,
                                                                                                            ep);
                                                                                    if (next
                                                                                            != null) {
                                                                                        int
                                                                                                position =
                                                                                                        preservedResumePos;
                                                                                        if (unavailable
                                                                                                && !a.prepared
                                                                                                && a.resumeAt
                                                                                                        >= 0
                                                                                                && a.historyResumeRecovery
                                                                                                        == null
                                                                                                && a.historyFallbackBookmark
                                                                                                        == null
                                                                                                && a
                                                                                                        .prefs
                                                                                                        .getBoolean(
                                                                                                                "cloudtv.resume",
                                                                                                                true)) {
                                                                                            // This
                                                                                            // stream never started. Its own older checkpoint must
                                                                                            // not
                                                                                            // mask
                                                                                            // the
                                                                                            // exact
                                                                                            // bookmark of the playable alternative.
                                                                                            int
                                                                                                    saved =
                                                                                                            ViewingLibrary
                                                                                                                    .resume(
                                                                                                                            a,
                                                                                                                            s.key,
                                                                                                                            v.id,
                                                                                                                            next.episode
                                                                                                                                    .name,
                                                                                                                            next
                                                                                                                                    .line
                                                                                                                                    .episodes
                                                                                                                                    .indexOf(
                                                                                                                                            next.episode));
                                                                                            if (saved
                                                                                                    > 0)
                                                                                                position =
                                                                                                        saved;
                                                                                        }
                                                                                        a.resumeAt =
                                                                                                TvHandoffClock
                                                                                                        .confirmed(
                                                                                                                ep,
                                                                                                                next.episode,
                                                                                                                position,
                                                                                                                mp
                                                                                                                        .getDuration());
                                                                                        a.playStatus
                                                                                                .setText(
                                                                                                        "当前线路异常，正在切换至 "
                                                                                                                + next.line
                                                                                                                        .name
                                                                                                                + "…");
                                                                                        a.ui.post(
                                                                                                () -> {
                                                                                                    if (ticket
                                                                                                                    == a.generation
                                                                                                            && sessionId
                                                                                                                    == a.playbackSessionId) {
                                                                                                        rememberEpisodeOnBackStack(
                                                                                                                a,
                                                                                                                next.line,
                                                                                                                next.episode);
                                                                                                        resolveWithinPlayRequest(
                                                                                                                a,
                                                                                                                s,
                                                                                                                v,
                                                                                                                next.line,
                                                                                                                next.episode);
                                                                                                    }
                                                                                                });
                                                                                        return;
                                                                                    }
                                                                                    if (tryHistoryCrossSourceFailover(
                                                                                            a,
                                                                                            s,
                                                                                            v,
                                                                                            Math
                                                                                                    .max(
                                                                                                            0,
                                                                                                            mp
                                                                                                                    .getCurrentPosition()),
                                                                                            PlaybackFailure
                                                                                                    .startReason(
                                                                                                            what,
                                                                                                            mp
                                                                                                                    .libraryHttpStatus()))) {
                                                                                        releaseFailedVod(
                                                                                                a,
                                                                                                ready);
                                                                                        return;
                                                                                    }
                                                                                    String failMsg =
                                                                                            rejected
                                                                                                    ? PlaybackFailure
                                                                                                                    .startReason(
                                                                                                                            what,
                                                                                                                            mp
                                                                                                                                    .libraryHttpStatus())
                                                                                                            + "，可重试或手动换线"
                                                                                                    : mp
                                                                                                                    .getFailureMessage(
                                                                                                                            what)
                                                                                                            + "（"
                                                                                                            + what
                                                                                                            + "）";
                                                                                    releaseFailedVod(
                                                                                            a,
                                                                                            ready);
                                                                                    stopEmbySession(
                                                                                            a);
                                                                                    clearPendingHistoryMigration(
                                                                                            a);
                                                                                    a.prepared =
                                                                                            false;
                                                                                    a.playing =
                                                                                            false;
                                                                                    updatePlaybackScreenOn(
                                                                                            a,
                                                                                            false);
                                                                                    if (a.playerChrome
                                                                                            != null) {
                                                                                        a
                                                                                                .playerChrome
                                                                                                .setTerminalError(
                                                                                                        failMsg);
                                                                                    } else if (a.playStatus
                                                                                            != null) {
                                                                                        a.playStatus
                                                                                                .setText(
                                                                                                        failMsg);
                                                                                    }
                                                                                    showControls(
                                                                                            a,
                                                                                            true);
                                                                                };
                                                                if (rejected
                                                                        && refreshRejectedCms(
                                                                                a,
                                                                                s,
                                                                                v,
                                                                                ep,
                                                                                what,
                                                                                mp
                                                                                        .libraryHttpStatus(),
                                                                                preservedResumePos,
                                                                                continueTerminalError)) {
                                                                    cmsRefreshStarted[0] = true;
                                                                    return true;
                                                                }
                                                                if (!unavailable
                                                                        && shouldProbeIsoOnPlaybackError(
                                                                                isLiveForIso,
                                                                                mp
                                                                                        instanceof
                                                                                        MpvPlayer,
                                                                                what,
                                                                                a.prepared,
                                                                                ep)) {
                                                                    try {
                                                                        ep.media.put(
                                                                                MEDIA_KEY_ISO_PROBE_ATTEMPTED,
                                                                                true);
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    String normProbeUrl = ep.url;
                                                                    if (Cms.isHttp(ep.url)) {
                                                                        try {
                                                                            normProbeUrl =
                                                                                    ProxyAddress
                                                                                            .normalizeMediaHttpUrl(
                                                                                                    Cms
                                                                                                            .normalizeHttp(
                                                                                                                    ep.url));
                                                                        } catch (
                                                                                Exception ignored) {
                                                                            normProbeUrl = ep.url;
                                                                        }
                                                                    }
                                                                    final String probeTarget =
                                                                            normProbeUrl;
                                                                    final Map<String, String>
                                                                            probeHeaders =
                                                                                    Cms
                                                                                            .inheritedHeaders(
                                                                                                    s.api,
                                                                                                    ep.url,
                                                                                                    s.headers);
                                                                    Cms.mergeHeaders(
                                                                            probeHeaders,
                                                                            ep.headers);
                                                                    if (a.playStatus != null) {
                                                                        a.playStatus.setText(
                                                                                "正在识别媒体格式…");
                                                                    }
                                                                    a.pageRequests.add(
                                                                            RequestScope.submit(
                                                                                    PLAYER_RESOLVE,
                                                                                    () -> {
                                                                                        boolean
                                                                                                detectedIso =
                                                                                                        false;
                                                                                        try {
                                                                                            detectedIso =
                                                                                                    BlurayIsoProxy
                                                                                                            .probeIsIsoStream(
                                                                                                                    probeTarget,
                                                                                                                    probeHeaders);
                                                                                        } catch (
                                                                                                Throwable
                                                                                                        ignored) {
                                                                                        }
                                                                                        final
                                                                                        boolean
                                                                                                isIso =
                                                                                                        detectedIso;
                                                                                        a.ui.post(
                                                                                                () -> {
                                                                                                    if (ticket
                                                                                                                    != a.generation
                                                                                                            || sessionId
                                                                                                                    != a.playbackSessionId
                                                                                                            || a.player
                                                                                                                    != ready
                                                                                                            || a
                                                                                                                    .isFinishing()) {
                                                                                                        return;
                                                                                                    }
                                                                                                    if (isIso) {
                                                                                                        try {
                                                                                                            ep
                                                                                                                    .media
                                                                                                                    .put(
                                                                                                                            "_isoHint",
                                                                                                                            true);
                                                                                                            ep
                                                                                                                    .media
                                                                                                                    .remove(
                                                                                                                            "_mpvFallback");
                                                                                                            ep
                                                                                                                    .media
                                                                                                                    .remove(
                                                                                                                            "_autoMpvFallback");
                                                                                                            ep
                                                                                                                    .media
                                                                                                                    .remove(
                                                                                                                            "_systemErrorFallback");
                                                                                                            ep
                                                                                                                    .media
                                                                                                                    .remove(
                                                                                                                            "_softwareFallback");
                                                                                                        } catch (
                                                                                                                Exception
                                                                                                                        ignored) {
                                                                                                        }
                                                                                                        a.resumeAt =
                                                                                                                preservedResumePos;
                                                                                                        if (a.playStatus
                                                                                                                != null) {
                                                                                                            a
                                                                                                                    .playStatus
                                                                                                                    .setText(
                                                                                                                            "检测到蓝光/DVD 原盘镜像，正在挂载正片流…");
                                                                                                        }
                                                                                                        playerPage(
                                                                                                                a,
                                                                                                                s,
                                                                                                                v,
                                                                                                                ep,
                                                                                                                playWhenPrepared);
                                                                                                    } else {
                                                                                                        continueTerminalError
                                                                                                                .run();
                                                                                                    }
                                                                                                });
                                                                                    }));
                                                                    return true;
                                                                }
                                                                continueTerminalError.run();
                                                                return true;
                                                            });
                                                    a.playStatus.setText("正在加载播放…");
                                                    if (ready.getClass() == MoviePlayer.class) {
                                                        ready.setSpeed(
                                                                controls.effectivePlaybackSpeed());
                                                    }
                                                    ready.setHlsResumeHint(a.resumeAt);
                                                    ready.prepareForForegroundVod(
                                                            playWhenPrepared
                                                                    && a.foreground
                                                                    && !a.isLive()
                                                                    && !a.isCast()
                                                                    && controls
                                                                            .startsFromBeginning());
                                                    if (audioStallFallback(ready, ep)) {
                                                        watchAudioFallbackPrepare(
                                                                a, ready, ticket, sessionId);
                                                    }
                                                    if (liveWatchdog == null
                                                            && "live".equals(s.key)) {
                                                        JSONArray liveQs =
                                                                ep.media.optJSONArray("qualities");
                                                        int curQIdx =
                                                                ep.media.optInt("_qualityIdx", 0);
                                                        if (liveQs != null
                                                                && curQIdx + 1 < liveQs.length()) {
                                                            a.ui.postDelayed(
                                                                    () -> {
                                                                        if (ticket == a.generation
                                                                                && sessionId
                                                                                        == a.playbackSessionId
                                                                                && !a.prepared
                                                                                && a.current != null
                                                                                && a.current
                                                                                        .player) {
                                                                            tryAdvanceQualityOrLiveStream(
                                                                                    a, ticket, s, v,
                                                                                    ep);
                                                                        }
                                                                    },
                                                                    7500L);
                                                        }
                                                    }
                                                } catch (Throwable attachErr) {
                                                    if (attachErr instanceof ThreadDeath)
                                                        throw (ThreadDeath) attachErr;
                                                    handleRecoverablePlaybackException(
                                                            a,
                                                            ticket,
                                                            sessionId,
                                                            ready,
                                                            s,
                                                            v,
                                                            ep,
                                                            "uiAttach",
                                                            attachErr);
                                                }
                                            });
                                } catch (Throwable ex) {
                                    AppLog.w("PlaybackController", "player init failed", ex);
                                    safeReleasePlayer(candidate);
                                    BlurayIsoProxy.releaseLeaseIfActive(mountedIsoLease[0]);
                                    a.ui.post(
                                            () -> {
                                                if (ticket == a.generation
                                                        && sessionId == a.playbackSessionId) {
                                                    String failMsg =
                                                            ex
                                                                                    instanceof
                                                                                    BlurayIsoProxy
                                                                                            .BlurayIsoException
                                                                            && ex.getMessage()
                                                                                    != null
                                                                            && !ex.getMessage()
                                                                                    .trim()
                                                                                    .isEmpty()
                                                                    ? ex.getMessage().trim()
                                                                    : a.message(ex);
                                                    if (liveWatchdog != null) {
                                                        liveWatchdog.fail(failMsg);
                                                        return;
                                                    }
                                                    clearPendingHistoryMigration(a);
                                                    if (a.player == null) a.tvDanmu.stop();
                                                    if (a.playerChrome != null) {
                                                        a.playerChrome.setTerminalError(failMsg);
                                                    } else if (a.playStatus != null) {
                                                        a.playStatus.setText(failMsg);
                                                    }
                                                    showControls(a, true);
                                                }
                                            });
                                }
                            });
                };
        surface.listen(
                new VideoOutput.Listener() {
                    public void available(Surface value) {
                        activeSurface[0] = value;
                        if (ticket != a.generation || sessionId != a.playbackSessionId) return;
                        if (a.playbackOutputState != null
                                && a.playbackOutputState.sessionId == sessionId) {
                            a.playbackOutputState.onSurfaceAttached(
                                    value == null ? 0 : System.identityHashCode(value),
                                    value != null && value.isValid(),
                                    SystemClock.elapsedRealtime());
                        }
                        if (a.player != null) {
                            final MoviePlayer currentPlayer = a.player;
                            try {
                                if (surface.getWidth() > 0 && surface.getHeight() > 0) {
                                    currentPlayer.setSurfaceSize(
                                            surface.getWidth(), surface.getHeight());
                                }
                                currentPlayer.setSurface(value);
                            } catch (Exception surfaceErr) {
                                handleRecoverablePlaybackException(
                                        a,
                                        ticket,
                                        sessionId,
                                        currentPlayer,
                                        s,
                                        v,
                                        ep,
                                        "surface.available",
                                        surfaceErr);
                            }
                            return;
                        }
                        launchPlayerInit.run();
                    }

                    public void resized(int width, int height) {
                        if (ticket == a.generation
                                && sessionId == a.playbackSessionId
                                && a.player != null) {
                            final MoviePlayer currentPlayer = a.player;
                            try {
                                currentPlayer.setSurfaceSize(width, height);
                            } catch (Exception resizeErr) {
                                handleRecoverablePlaybackException(
                                        a,
                                        ticket,
                                        sessionId,
                                        currentPlayer,
                                        s,
                                        v,
                                        ep,
                                        "surface.resized",
                                        resizeErr);
                            }
                        }
                    }

                    public void destroyed() {
                        activeSurface[0] = null;
                        if (ticket != a.generation || sessionId != a.playbackSessionId) return;
                        if (a.playbackOutputState != null
                                && a.playbackOutputState.sessionId == sessionId) {
                            a.playbackOutputState.onSurfaceDestroyed(SystemClock.elapsedRealtime());
                        }
                        if (a.player != null) {
                            try {
                                a.player.setSurface(null);
                            } catch (Exception detachErr) {
                                AppLog.w(
                                        "PlaybackController",
                                        "surface.destroyed setSurface(null) failed",
                                        detachErr);
                            }
                        }
                    }
                });
        if (!useSystemBackend) {
            launchPlayerInit.run();
        }
        if (keepLocked) {
            a.playerLocked = true;
            a.controlsVisible = false;
            if (a.playbackControls != null) a.playbackControls.visible(false);
            if (a.playerOverlay != null) {
                a.playerOverlay.animate().cancel();
                a.playerOverlay.setAlpha(0f);
                a.playerOverlay.setVisibility(View.GONE);
            }
            if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
            setUnlockButtonVisible(a, false, false);
            a.root.requestFocus();
        } else if (quiet) {
            showControls(a, false);
        } else {
            a.playbackControls.timeline.requestFocus();
            if ("live".equals(s.key)) showControls(a, false);
        }
    }

    static boolean isPlayerLocked(MainActivity a) {
        return a != null && !a.isTvDevice() && a.playerLocked;
    }

    static void setPlayerLocked(MainActivity a, boolean locked) {
        if (a == null || a.isTvDevice() || a.playerLocked == locked) return;
        if (locked) {
            finishSeek(a, false);
            if (a.touchPlayerGesture != null) {
                a.touchPlayerGesture.cancelActiveGesture();
            }
            if (a.playbackControls != null) {
                a.playbackControls.sliderSeeking = false;
                a.playbackControls.touchSeeking = false;
                if (a.playbackControls.activeDialog != null) {
                    a.playbackControls.activeDialog.dismiss();
                    a.playbackControls.activeDialog = null;
                    a.playbackControls.dialogOpen = false;
                }
            }
            showControls(a, false);
            a.playerLocked = true;
            if (android.os.Build.VERSION.SDK_INT >= 18) {
                a.setRequestedOrientation(
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);
            }
            setUnlockButtonVisible(a, true, true);
            if (a.touchPlayerGesture != null) {
                a.touchPlayerGesture.showBriefNotice("已锁定播放界面 · 防误触开启");
            }
        } else {
            a.playerLocked = false;
            a.setRequestedOrientation(
                    a.isPortrait()
                            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            setUnlockButtonVisible(a, false, false);
            showControls(a, true);
            if (a.touchPlayerGesture != null) {
                a.touchPlayerGesture.showBriefNotice("已解锁播放界面");
            }
        }
    }

    static void setUnlockButtonVisible(MainActivity a, boolean visible, boolean autoHide) {
        if (a == null) return;
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
        }
        if (a.playerChrome != null && a.playerChrome.unlockPill != null) {
            View pill = a.playerChrome.unlockPill;
            pill.animate().cancel();
            pill.setAlpha(1f);
            pill.setVisibility(visible && a.playerLocked ? View.VISIBLE : View.GONE);
        }
        if (visible && autoHide && a.playerLocked) {
            a.hideLockButton =
                    () -> {
                        if (a.playerLocked) {
                            setUnlockButtonVisible(a, false, false);
                        }
                    };
            a.ui.postDelayed(a.hideLockButton, 3500L);
        }
    }

    static void toggleUnlockButton(MainActivity a) {
        if (a == null || !a.playerLocked) return;
        boolean currentlyVisible =
                a.playerChrome != null
                        && a.playerChrome.unlockPill != null
                        && a.playerChrome.unlockPill.getVisibility() == View.VISIBLE;
        setUnlockButtonVisible(a, !currentlyVisible, !currentlyVisible);
    }

    static void revealLockedHint(MainActivity a) {
        if (a == null || !a.playerLocked) return;
        setUnlockButtonVisible(a, true, true);
        if (a.touchPlayerGesture != null) {
            a.touchPlayerGesture.showBriefNotice("屏幕已锁定 · 点击解锁恢复操作");
        }
    }

    static void showControls(MainActivity a, boolean visible) {
        showControls(a, visible, false);
    }

    static void showControls(MainActivity a, boolean visible, boolean progressOnly) {
        if (visible && LiveController.isTvLivePlayback(a)) {
            visible = false;
        }
        if (!visible) finishAndFlushSeek(a);
        if (visible && !progressOnly) {
            a.seekGestureSerial++;
            if (a.playerChrome != null) a.playerChrome.hideLightSeekCapsuleNow();
        }
        if (visible && a.playerChrome != null) a.playerChrome.cancelEpisodeHoldSwitch();
        if (a.miniMode && visible) return;
        if (a.playerLocked && visible) {
            setUnlockButtonVisible(a, true, true);
            return;
        }
        boolean changed = a.controlsVisible != visible;
        a.controlsVisible = visible;
        if (visible && a.playClock != null && a.player != null && a.prepared) {
            try {
                int rawPos = a.player.getCurrentPosition();
                int displayPos =
                        a.playbackControls != null
                                ? a.playbackControls.displayPosition(rawPos)
                                : rawPos;
                int dur = a.player.getDuration();
                if (dur <= 0 && a.playingBookmark != null && a.playingBookmark.duration > 0) {
                    dur = a.playingBookmark.duration;
                }
                String clockText =
                        formatTime(displayPos)
                                + " / "
                                + (dur > 0 ? formatTime(dur) : (a.isLive() ? "直播" : "--:--"));
                if (!clockText.contentEquals(a.playClock.getText())) {
                    a.playClock.setText(clockText);
                }
            } catch (Exception ignored) {
            }
        }
        if (a.playerChrome != null) {
            a.playerChrome.setProgressOnlyMode(visible && progressOnly);
        }
        if (a.playbackControls != null) a.playbackControls.visible(visible);
        if (a.playerChrome != null) a.playerChrome.update();
        if (a.playerOverlay != null) {
            a.playerOverlay.animate().cancel();
            if (visible) {
                a.playerOverlay.setAlpha(1f);
                a.playerOverlay.setTranslationY(0f);
                a.playerOverlay.setVisibility(View.VISIBLE);
                if (changed && !a.reduced && !a.isTvDevice()) {
                    a.playerOverlay.setAlpha(0f);
                    a.playerOverlay.animate().alpha(1f).setDuration(150).start();
                }
            } else {
                if (a.reduced || a.isTvDevice()) {
                    a.playerOverlay.setAlpha(0f);
                    a.playerOverlay.setVisibility(View.GONE);
                } else {
                    long hideDur = 140;
                    UiCompat.startWithEndAction(
                            a.playerOverlay.animate().alpha(0f).setDuration(hideDur),
                            a.playerOverlay,
                            hideDur,
                            () -> {
                                if (!a.controlsVisible && a.playerOverlay != null)
                                    a.playerOverlay.setVisibility(View.GONE);
                            });
                }
                a.root.requestFocus();
            }
        }
        if (visible) {
            if (a.playerChrome != null && a.playerChrome.terminalError && a.isTvDevice()) {
                a.playerChrome.focusPrimaryErrorAction();
            } else if (changed && a.playbackControls != null && a.isTvDevice()) {
                a.playbackControls.timeline.requestFocus();
            }
            scheduleHide(a);
        } else if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
    }

    static void scheduleHide(MainActivity a) {
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        int sessionId = a.playbackSessionId;
        a.hideControls =
                () -> {
                    if (sessionId == a.playbackSessionId
                            && a.prepared
                            && a.playing
                            && (a.playbackOutputState == null
                                    || !a.playbackOutputState.reportedStalled)
                            && (a.playerChrome == null || !a.playerChrome.terminalError)
                            && (a.playbackControls == null || !a.playbackControls.dialogOpen))
                        showControls(a, false);
                };
        a.ui.postDelayed(a.hideControls, 5000);
    }

    static final String STALLED_NO_PICTURE_MESSAGE = "检测到视频流未正常出画，请切换播放器内核或输出方式后重试";

    private static void detachPlayer(MainActivity a) {
        cancelPlayerInit(a);
        if (a.playbackClock != null) a.ui.removeCallbacks(a.playbackClock);
        a.playbackClock = null;
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        a.hideControls = null;
        MoviePlayer old = a.player;
        a.player = null;
        a.prepared = false;
        a.playing = false;
        TvPlaybackRecovery.forget(old);
        safeReleasePlayer(old);
    }

    // Retain the actions and original episode for retry, but no stale decoder,
    // seek callbacks or pending source lookups after a terminal VOD failure.
    static void releaseFailedVod(MainActivity a, MoviePlayer failed) {
        if (failed == null || a.player != failed || a.isLive() || a.isCast()) return;
        finishAndFlushSeek(a);
        a.playbackSessionId++;
        a.playbackOutputState = null;
        finishSeek(a, false);
        savePlaybackHistory(a, true);
        stopEmbySession(a);
        if (a.playbackControls != null) a.playbackControls.onSwitchingAway();
        a.tvDanmu.stop();
        DanmuOwnership.GLOBAL.clearActiveScope();
        a.activeDanmuContext = null;
        detachPlayer(a);
        updatePlaybackScreenOn(a, false);
    }

    private static void safeReleasePlayer(MoviePlayer mp) {
        if (mp == null) return;
        try {
            mp.release();
        } catch (Exception ignored) {
        }
    }

    private static int safeCurrentPosition(MoviePlayer mp) {
        if (mp == null) return 0;
        try {
            return Math.max(0, mp.getCurrentPosition());
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static boolean safeIsPlaying(MoviePlayer mp) {
        if (mp == null) return false;
        try {
            return mp.isPlaying();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isMpvVoConfigured(MoviePlayer mp, Surface currentSurface) {
        if (!(mp instanceof MpvPlayer)) return false;
        MpvPlayer mpv = (MpvPlayer) mp;
        return currentSurface != null
                ? mpv.isVoConfiguredForSurface(currentSurface)
                : mpv.isVoConfigured();
    }

    /**
     * Pure-JVM production bridge from the 1Hz playback clock into {@link PlayerChrome.OverlayState}
     * so unit tests execute the exact same clock-to-overlay contract as Android runtime.
     */
    static PlaybackOutputState.WatchdogAction stepClockOutputOverlay(
            PlaybackOutputState outputState,
            PlayerChrome.OverlayState overlayState,
            long nowMs,
            boolean foreground,
            boolean mpvVoConfigured,
            boolean prepared) {
        outputState.onForegroundChanged(foreground, nowMs);
        PlaybackOutputState.WatchdogAction action =
                outputState.evaluateWatchdog(nowMs, mpvVoConfigured);
        PlaybackOutputState.UiOverlayMode mode = outputState.resolveOverlayMode(mpvVoConfigured);
        overlayState.applyOutputOverlayMode(mode, STALLED_NO_PICTURE_MESSAGE, prepared);
        return action;
    }

    private static void syncChromeLoadingForOutputState(
            MainActivity a,
            MoviePlayer ready,
            PlaybackOutputState outputState,
            Surface currentSurface) {
        if (a == null || a.playerChrome == null || outputState == null || !a.prepared) return;
        boolean mpvVoOk = isMpvVoConfigured(ready, currentSurface);
        PlaybackOutputState.UiOverlayMode mode = outputState.resolveOverlayMode(mpvVoOk);
        if (a.liveWatchdog != null
                && mode == PlaybackOutputState.UiOverlayMode.RECOVERY_STALLED_ERROR) {
            a.liveWatchdog.fail(STALLED_NO_PICTURE_MESSAGE);
            return;
        }
        a.playerChrome.applyOutputOverlayMode(mode, STALLED_NO_PICTURE_MESSAGE);
        if (mode == PlaybackOutputState.UiOverlayMode.RECOVERY_STALLED_ERROR
                && !a.controlsVisible) {
            showControls(a, true);
        }
    }

    private static void maybeRecordLiveSuccess(
            MainActivity a,
            int ticket,
            int sessionId,
            Cms.Site s,
            Cms.Episode ep,
            MoviePlayer mp,
            PlaybackOutputState outputState,
            Surface activeSurface,
            int w,
            int h,
            boolean[] recordedFlag) {
        if (recordedFlag == null || recordedFlag[0]) return;
        if (a == null || s == null || ep == null || mp == null || outputState == null) return;
        if (!"live".equals(s.key) || a.prefs == null) return;
        if (ep.media != null && ep.media.optBoolean("catchupReplay", false)) return;
        boolean mpvVoOk = mp instanceof MpvPlayer && isMpvVoConfigured(mp, activeSurface);
        boolean outputConfirmed = outputState.shouldRecordLiveSuccess(mpvVoOk);
        if (!outputConfirmed) return;
        if (outputState.videoTrack == PlaybackOutputState.VideoTrackPresence.PRESENT
                && (w <= 0 || h <= 0)) {
            w = mp.getVideoWidth();
            h = mp.getVideoHeight();
            if (w <= 0 || h <= 0) return;
        }
        if (a.privateMode) {
            recordedFlag[0] = true;
            return;
        }
        boolean committed =
                LiveController.commitConfirmedLiveSuccess(
                        a, s, ep, ticket, sessionId, outputConfirmed);
        if (!committed) return;
        recordedFlag[0] = true;
        String updated =
                LiveQualityPolicy.recordStreamSuccess(
                        a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                        ep.url,
                        Math.max(0, w),
                        Math.max(0, h),
                        (int) Math.max(-1L, mp.getFirstFrameMs()),
                        System.currentTimeMillis());
        a.prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, updated).apply();
    }

    interface AvailabilityCheck {
        boolean isAvailable();
    }

    static final int PRE_PLAYBACK_TRIM_NONE = 0;
    static final int PRE_PLAYBACK_TRIM_SOFT = 1;
    static final int PRE_PLAYBACK_TRIM_FULL = 2;

    static int prePlaybackCacheTrimMode(boolean lowRamDevice, int memoryClassMb) {
        if (lowRamDevice || (memoryClassMb > 0 && memoryClassMb <= 192)) {
            return PRE_PLAYBACK_TRIM_FULL;
        }
        if (memoryClassMb > 0 && memoryClassMb <= 256) {
            return PRE_PLAYBACK_TRIM_SOFT;
        }
        return PRE_PLAYBACK_TRIM_NONE;
    }

    /** Short-circuits fallback flags before probing {@link MpvPlayer#isAvailable()} so engine=0 never loads libmpv. */
    static boolean shouldSelectAutoMpv(
            boolean systemFallback,
            boolean mpvFallback,
            boolean dvMpvFallback,
            boolean autoMpvFallback,
            AvailabilityCheck mpvAvailable) {
        return !systemFallback
                && !mpvFallback
                && (dvMpvFallback || autoMpvFallback)
                && mpvAvailable != null
                && mpvAvailable.isAvailable();
    }

    /** Short-circuits engine/fallback predicates before loading libmpv native libraries. */
    static boolean shouldUseMpvEngine(
            boolean useDv5GlMedia3,
            boolean systemFallback,
            boolean useDecoderFallback,
            boolean mpvFallback,
            String drmScheme,
            int engPref,
            boolean dvMpvFallback,
            boolean autoMpvFallback,
            AvailabilityCheck mpvAvailable) {
        return !useDv5GlMedia3
                && !systemFallback
                && !useDecoderFallback
                && !mpvFallback
                && (drmScheme == null || drmScheme.isEmpty())
                && (engPref == 3 || dvMpvFallback || autoMpvFallback)
                && mpvAvailable != null
                && mpvAvailable.isAvailable();
    }

    private static boolean automaticAudioRecovery(MainActivity a) {
        // Both a manual Exo selection and the unset default read back as zero.
        return !a.prefs.contains(Prefs.PLAYER_ENGINE) && a.prefs.getInt(Prefs.DECODER_MODE, 0) == 0;
    }

    private static boolean audioRecoveryCurrent(MainActivity a, MoviePlayer player) {
        return a.playbackControls != null
                && a.prepared
                && a.foreground
                && a.playing
                && !a.miniMode
                && !a.playbackControls.dialogOpen
                && !a.seekGesture.active
                && !a.seekBatch.belongsTo(player, a.playbackSessionId)
                && !player.isSeekInFlight();
    }

    private static boolean recoverAudioStall(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode ep,
            MoviePlayer player,
            int position,
            int ticket,
            int sessionId,
            boolean failed) {
        Cms.Line line = a.activeLine;
        Cms.Episode original = a.activeEpisode;
        JSONObject media = ep.media;
        if (player.getClass() != MoviePlayer.class
                || !player.hasBufferedAudioStall(position, failed)
                || position <= 0
                || position >= player.getDuration() - 1000
                || !a.isTvDevice()
                || a.isLive()
                || a.isCast()
                || "live".equals(site.key)
                || media.optBoolean("live")
                || media.optBoolean("catchupReplay")
                || line == null
                || original == null
                || original.media == null
                || site.isNetdiskSite()
                || !Cms.isHttp(ep.url)
                || BlurayIsoProxy.isBlurayProxyUrl(ep.url)
                || media.has("drm")
                || media.has("drmScheme")
                || media.has("embySession")
                || media.optInt("playerType") != 0
                || media.optBoolean("_dvProfile5Detected")
                || media.optBoolean("_dvMpvFallback")
                || media.optBoolean("_softwareFallback")
                || media.optBoolean("_mpvFallback")
                || media.optBoolean("_systemErrorFallback")
                || media.optBoolean("_systemFallback")
                || (media.optJSONObject("extra") != null
                        && media.optJSONObject("extra").has("audio"))
                || !TvPlaybackRecovery.allowBackup(a, site)
                || !automaticAudioRecovery(a)) return false;

        // A failed player is idle and needs a retry action. A live observation
        // may recover before dispatch, in which case leave the player alone.
        int serial = a.playbackResolveSerial;
        boolean canResume = audioRecoveryCurrent(a, player);
        long seek = player.seekGeneration();
        if (!failed) player.audioRecoveryPending = true;
        a.ui.post(
                () -> {
                    if (!failed) player.audioRecoveryPending = false;
                    if (ticket != a.generation
                            || sessionId != a.playbackSessionId
                            || serial != a.playbackResolveSerial
                            || a.activeLine != line
                            || a.activeEpisode != original
                            || a.player != player
                            || a.isFinishing()
                            || a.isDestroyed()
                            || a.playbackControls == null
                            || a.playbackControls.resolved != ep
                            || a.playbackControls.transitioning
                            || a.playbackControls.cancelSourceSelection != null
                            || !CloudTvManagedSites.playable(a, site)) return;
                    int resume = failed ? position : player.getCurrentPosition();
                    if (!canResume
                            || !audioRecoveryCurrent(a, player)
                            || player.seekGeneration() != seek
                            || !player.hasBufferedAudioStall(resume, failed)
                            || !automaticAudioRecovery(a)
                            || resume <= 0
                            || resume >= player.getDuration() - 1000
                            || !TvPlaybackRecovery.allowBackup(a, site)
                            || media.optBoolean("_audioStallTried")
                            || original.media.optBoolean("_audioStallTried")) {
                        if (failed) finishAudioStall(a, player);
                        return;
                    }
                    // Direct CMS play may share ep with the catalogue. Keep the engine override
                    // private to this open. Only the spent budget follows automatic re-resolution.
                    Cms.Episode retry = new Cms.Episode();
                    retry.name = ep.name;
                    retry.url = ep.url;
                    retry.headers.putAll(ep.headers);
                    retry.details = ep.details;
                    try {
                        for (java.util.Iterator<String> keys = media.keys(); keys.hasNext(); ) {
                            String key = keys.next();
                            retry.media.put(key, media.get(key));
                        }
                        retry.media.put("_systemFallback", true);
                        retry.media.put("_audioStallTried", true);
                        media.put("_audioStallTried", true);
                        original.media.put("_audioStallTried", true);
                    } catch (org.json.JSONException invalid) {
                        if (failed) finishAudioStall(a, player);
                        return;
                    }
                    a.resumeAt = resume;
                    a.toast("音频播放停滞，正在切换系统播放器续播…");
                    playerPage(a, site, video, retry, true);
                });
        return true;
    }

    private static boolean audioStallFallback(MoviePlayer player, Cms.Episode ep) {
        return player instanceof SystemPlayer
                && ep.media.optBoolean("_audioStallTried")
                && ep.media.optBoolean("_systemFallback");
    }

    // A native prepare may return without delivering either callback. The first
    // progress tick replaces this deadline. Detaching removes it even before READY.
    private static void watchAudioFallbackPrepare(
            MainActivity a, MoviePlayer player, int ticket, int sessionId) {
        if (a.player != player || a.prepared) return;
        a.playbackClock =
                () -> {
                    if (a.generation == ticket && a.playbackSessionId == sessionId && !a.prepared) {
                        finishAudioStall(a, player);
                    }
                };
        a.ui.postDelayed(a.playbackClock, 30_000L);
    }

    private static void finishAudioStall(MainActivity a, MoviePlayer player) {
        if (a.player != player
                || a.isFinishing()
                || a.isDestroyed()
                || a.playbackControls == null
                || a.playbackControls.transitioning
                || a.playbackControls.cancelSourceSelection != null) return;
        releaseFailedVod(a, player);
        clearPendingHistoryMigration(a);
        String message = "播放恢复失败，请重试或手动切换线路";
        if (a.playerChrome != null) a.playerChrome.setTerminalError(message);
        else if (a.playStatus != null) a.playStatus.setText(message);
        showControls(a, true);
    }

    private static void handleRecoverablePlaybackException(
            MainActivity a,
            int ticket,
            int sessionId,
            MoviePlayer failedPlayer,
            Cms.Site s,
            Cms.Video v,
            Cms.Episode ep,
            String phase,
            Throwable error) {
        AppLog.w("PlaybackController", "recoverable playback exception at " + phase, error);
        if (a == null
                || ticket != a.generation
                || sessionId != a.playbackSessionId
                || a.isFinishing()) {
            safeReleasePlayer(failedPlayer);
            return;
        }
        if (a.player != null && failedPlayer != null && a.player != failedPlayer) {
            safeReleasePlayer(failedPlayer);
            return;
        }
        int intent = a.player == failedPlayer ? pendingSeekPosition(a) : -1;
        if (a.player == failedPlayer) finishAndFlushSeek(a);
        int savedPos = safeCurrentPosition(failedPlayer);
        if (a.player == failedPlayer && a.playbackControls != null)
            savedPos = a.playbackControls.displayPosition(savedPos);
        if (intent >= 0) savedPos = intent;
        if (savedPos > 0 || intent == 0) a.resumeAt = savedPos;
        if (a.player == failedPlayer) {
            savePlaybackHistory(a, true);
            TvPlaybackRecovery.forget(failedPlayer);
            a.player = null;
        }
        safeReleasePlayer(failedPlayer);
        a.prepared = false;
        a.playing = false;
        updatePlaybackScreenOn(a, false);
        if (a.liveWatchdog != null) {
            a.liveWatchdog.fail(a.message(error));
            return;
        }
        if (failedPlayer instanceof MpvPlayer
                && !ep.media.optBoolean("_mpvFallback")
                && !ep.media.optBoolean("_dvMpvFallback")
                && !ep.media.optBoolean("_autoMpvFallback")) {
            try {
                ep.media.put("_mpvFallback", true);
            } catch (Exception ignored) {
            }
            if (a.playStatus != null) a.playStatus.setText("MPV 启动异常，正在切换 Media3 内核…");
            a.ui.post(
                    () -> {
                        if (ticket == a.generation
                                && sessionId == a.playbackSessionId
                                && !a.isFinishing()) {
                            playerPage(a, s, v, ep);
                        }
                    });
            return;
        }
        if (failedPlayer instanceof SystemPlayer
                && !audioStallFallback(failedPlayer, ep)
                && !ep.media.optBoolean("_systemErrorFallback")) {
            try {
                ep.media.put("_systemErrorFallback", true);
                ep.media.remove("_systemFallback");
            } catch (Exception ignored) {
            }
            if (a.playStatus != null) a.playStatus.setText("系统播放器异常，正在切换 Media3 内核…");
            a.ui.post(
                    () -> {
                        if (ticket == a.generation
                                && sessionId == a.playbackSessionId
                                && !a.isFinishing()) {
                            playerPage(a, s, v, ep);
                        }
                    });
            return;
        }
        clearPendingHistoryMigration(a);
        if (ep != null && ep.media != null) {
            BlurayIsoProxy.releaseLeaseIfActive(ep.media.optString("_blurayLeaseId", ""));
        }
        String failMsg = "播放器启动异常，请重试或切换内核";
        if (a.playbackControls != null) a.playbackControls.onSwitchingAway();
        a.tvDanmu.stop();
        if (a.playerChrome != null) {
            a.playerChrome.setTerminalError(failMsg);
        } else if (a.playStatus != null) {
            a.playStatus.setText(failMsg);
        }
        showControls(a, true);
    }

    static void clock(
            MainActivity a,
            int ticket,
            int sessionId,
            VideoOutput surface,
            Surface[] activeSurface,
            Cms.Site s,
            Cms.Video v,
            Cms.Episode ep) {
        if (ticket != a.generation
                || sessionId != a.playbackSessionId
                || a.player == null
                || !a.prepared) return;
        SourcePreferences.notePlayback(a, s);
        updateInMemoryBookmark(a);
        savePlaybackHistory(a, false);
        PlaybackOutputState outputState = a.playbackOutputState;
        if (outputState != null && outputState.sessionId == sessionId) {
            long nowMs = SystemClock.elapsedRealtime();
            Surface curSurface =
                    activeSurface != null && activeSurface.length > 0 ? activeSurface[0] : null;
            boolean mpvVoOk = isMpvVoConfigured(a.player, curSurface);
            outputState.onForegroundChanged(a.foreground, nowMs);
            PlaybackOutputState.WatchdogAction action =
                    outputState.evaluateWatchdog(nowMs, mpvVoOk);
            boolean dvMpvSwDecode =
                    a.player instanceof MpvPlayer && ep.media.optBoolean("_dvMpvFallback");
            if (action == PlaybackOutputState.WatchdogAction.REBIND_SURFACE && !dvMpvSwDecode) {
                a.blackScreenRecoveryCount++;
                AppLog.w(
                        "PlaybackDiag",
                        "black_screen_rebind session="
                                + sessionId
                                + " attempt="
                                + outputState.recoveryAttempts);
                if (curSurface != null && curSurface.isValid()) {
                    try {
                        if (a.player instanceof MpvPlayer) {
                            outputState.onMpvVoConfigured(
                                    System.identityHashCode(curSurface), false, nowMs);
                        }
                        a.player.setSurface(null);
                        if (surface != null && surface.getWidth() > 0 && surface.getHeight() > 0) {
                            a.player.setSurfaceSize(surface.getWidth(), surface.getHeight());
                        }
                        a.player.setSurface(curSurface);
                    } catch (Exception rebindErr) {
                        handleRecoverablePlaybackException(
                                a,
                                ticket,
                                sessionId,
                                a.player,
                                s,
                                v,
                                ep,
                                "watchdog.rebind",
                                rebindErr);
                        return;
                    }
                }
            } else if (action == PlaybackOutputState.WatchdogAction.FALLBACK_ONCE) {
                if (audioStallFallback(a.player, ep)) {
                    finishAudioStall(a, a.player);
                    return;
                }
                a.blackScreenRecoveryCount++;
                boolean canFallback = false;
                try {
                    if (a.player instanceof MpvPlayer
                            && !dvMpvSwDecode
                            && !ep.media.optBoolean("_mpvFallback")) {
                        ep.media.put("_mpvFallback", true);
                        canFallback = true;
                    } else if (surface != null
                            && surface.usesSurfaceView()
                            && !dvMpvSwDecode
                            && !ep.media.optBoolean("_videoOutputFallback")) {
                        ep.media.put("_videoOutputFallback", true);
                        canFallback = true;
                    } else if (a.player instanceof SystemPlayer
                            && !ep.media.optBoolean("_systemErrorFallback")) {
                        ep.media.put("_systemErrorFallback", true);
                        ep.media.remove("_systemFallback");
                        canFallback = true;
                    }
                    ep.media.put("_blackScreenRecoveryCount", a.blackScreenRecoveryCount);
                } catch (Exception ignored) {
                }
                if (canFallback) {
                    int pos = safeCurrentPosition(a.player);
                    if (pos > 0) a.resumeAt = pos;
                    AppLog.w(
                            "PlaybackDiag",
                            "black_screen_fallback session="
                                    + sessionId
                                    + " count="
                                    + a.blackScreenRecoveryCount);
                    a.toast("检测到视频未出画，正在切换兼容输出续播…");
                    if (a.playStatus != null) a.playStatus.setText("正在切换兼容输出续播…");
                    a.ui.post(
                            () -> {
                                if (ticket == a.generation
                                        && sessionId == a.playbackSessionId
                                        && !a.isFinishing()) {
                                    playerPage(a, s, v, ep);
                                }
                            });
                    return;
                }
                outputState.markReportedStalled();
                action = PlaybackOutputState.WatchdogAction.REPORT_STALLED;
            }
            // A settled overlay would run the same full chrome update again below.
            if (a.playerChrome != null) {
                PlayerChrome chrome = a.playerChrome;
                PlaybackOutputState.UiOverlayMode mode = outputState.resolveOverlayMode(mpvVoOk);
                boolean settled =
                        chrome.buffering
                                ? a.isTvDevice()
                                        && !chrome.isLiveStream
                                        && mode
                                                == PlaybackOutputState.UiOverlayMode
                                                        .PLAYBACK_BUFFERING
                                : mode == PlaybackOutputState.UiOverlayMode.READY_CLEAN;
                if (!settled
                        || chrome.loading
                        || chrome.waitingForFirstFrame
                        || chrome.terminalError
                        || action != PlaybackOutputState.WatchdogAction.NONE) {
                    syncChromeLoadingForOutputState(a, a.player, outputState, curSurface);
                }
            }
            if (action == PlaybackOutputState.WatchdogAction.REPORT_STALLED) {
                AppLog.w(
                        "PlaybackDiag",
                        "black_screen_stalled session="
                                + sessionId
                                + " state="
                                + outputState.diagnosticStateName());
                showControls(a, true);
            }
        }
        try {
            if (a.embyReporter != null)
                a.embyReporter.update(a.player.getCurrentPosition(), !a.player.isPlaying());
            if (a.seekGesture.active) previewSeek(a);
            else if (a.playbackControls == null || !a.playbackControls.isUserSeeking()) {
                int rawPos = a.player.getCurrentPosition();
                int displayPos =
                        a.playbackControls != null
                                ? a.playbackControls.displayPosition(rawPos)
                                : rawPos;
                int dur = a.player.getDuration();
                if (dur <= 0 && a.playingBookmark != null && a.playingBookmark.duration > 0) {
                    dur = a.playingBookmark.duration;
                }
                if (a.playerChrome != null) {
                    a.playerChrome.updatePlaybackHud(displayPos, dur, a.isLive());
                }
                if (a.controlsVisible && a.playClock != null) {
                    String clockText =
                            formatTime(displayPos)
                                    + " / "
                                    + (dur > 0 ? formatTime(dur) : (a.isLive() ? "直播" : "--:--"));
                    if (!clockText.contentEquals(a.playClock.getText())) {
                        a.playClock.setText(clockText);
                    }
                }
                if (a.playbackControls != null) a.playbackControls.tick();
            }
            if (a.playerChrome != null) a.playerChrome.update();
        } catch (Exception ignored) {
        }
        // A tick can itself trigger an episode switch.
        if (ticket != a.generation || sessionId != a.playbackSessionId || a.player == null) return;
        if (a.playbackClock != null) a.ui.removeCallbacks(a.playbackClock);
        a.playbackClock = () -> clock(a, ticket, sessionId, surface, activeSurface, s, v, ep);
        a.ui.postDelayed(a.playbackClock, 1000);
    }

    static void togglePlayback(MainActivity a) {
        requestPlayback(a, null);
    }

    private static boolean isMedia3Vod(MainActivity a) {
        if (!a.player.isStandardMedia3()) return false;
        return a.playbackControls == null
                || a.playbackControls.site == null
                || (!a.isLive() && !a.isCast());
    }

    static void handleMediaPlaybackKey(MainActivity a, int key) {
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            togglePlayback(a);
        } else if (key == KeyEvent.KEYCODE_MEDIA_PLAY || key == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (a.player == null || !a.prepared) return;
            boolean play = key == KeyEvent.KEYCODE_MEDIA_PLAY;
            if (isMedia3Vod(a)) requestPlayback(a, play);
            else if (play != a.playing) togglePlayback(a);
        }
    }

    // A null target toggles. Decide only once, after any pending seek has reached the player.
    static void requestPlayback(MainActivity a, Boolean play) {
        if (a.player == null || !a.prepared) return;
        finishAndFlushSeek(a);
        try {
            boolean wantsPlayback =
                    a.player.isPlaying()
                            || (isMedia3Vod(a) && a.player.isRebufferingWithPlayIntent());
            if (play != null && play == wantsPlayback) return;
            if (a.embyReporter == null
                    && a.playbackControls != null
                    && a.playbackControls.site != null
                    && a.playbackControls.site.api != null
                    && a.playbackControls.site.api.startsWith(
                            com.pilipala.emby.EmbyLibrary.PREFIX)) {
                a.resumeAt = -1;
                resolvePlayer(
                        a,
                        a.playbackControls.site,
                        a.playbackControls.video,
                        a.activeLine,
                        a.activeEpisode);
                return;
            }
            if (wantsPlayback) {
                observePendingHistoryMigration(a);
                a.player.pause();
                a.playing = false;
                if (a.playbackOutputState != null) {
                    a.playbackOutputState.onPlayStateChanged(
                            false, false, SystemClock.elapsedRealtime());
                }
                savePlaybackHistory(a, true);
                a.playStatus.setText(a.isTvDevice() ? "已暂停 · 按确认继续" : "已暂停 · 双击继续");
            } else {
                if (a.player.getDuration() > 0
                        && a.player.getCurrentPosition() >= a.player.getDuration() - 300) {
                    if (a.playbackControls != null) {
                        a.playbackControls.recordUserSeek(0);
                    } else {
                        notifyPendingHistoryMigrationSeek(a, 0);
                    }
                    a.player.seekTo(0);
                }
                a.player.start();
                a.playing = true;
                observePendingHistoryMigration(a);
                if (a.playbackOutputState != null) {
                    a.playbackOutputState.onPlayStateChanged(
                            true, true, SystemClock.elapsedRealtime());
                }
                a.playStatus.setText(
                        LiveController.isTvLivePlayback(a)
                                ? LiveController.TV_LIVE_PLAY_STATUS
                                : a.isTvDevice()
                                        ? "正在播放 · 确认暂停 · 上下键显示工具条"
                                        : "正在播放 · 双击暂停 · 左右滑快进 · 上下滑调亮度音量");
            }
            if (a.playerChrome != null) a.playerChrome.update();
            if (a.embyReporter != null)
                a.embyReporter.update(a.player.getCurrentPosition(), !a.playing);
        } catch (Exception error) {
            AppLog.w("PlaybackController", "requestPlayback failed", error);
        }
    }

    /**
     * Pure-JVM policy: in Modern TV Floating Card style with controls collapsed, left/right seek
     * uses ONLY the light directional time capsule without popping the full dock/timeline or moving
     * focus.
     */
    static boolean shouldUseLightSeekCapsule(
            boolean tvDevice, boolean modernTv, boolean controlsVisible, boolean progressOnlyMode) {
        return tvDevice && modernTv && (!controlsVisible || progressOnlyMode);
    }

    static boolean isDedicatedSeekKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND;
    }

    static void beginSeek(MainActivity a, int direction) {
        if (a.player == null || !a.prepared || a.player.getDuration() <= 0 || a.isLive()) return;
        boolean startingNew = !a.seekGesture.active;
        long now = SystemClock.uptimeMillis();
        if (!startingNew) a.seekGesture.advance(now);
        int current = a.player.getCurrentPosition();
        if (a.playbackControls != null) current = a.playbackControls.displayPosition(current);
        int position =
                a.seekGesture.active
                        ? a.seekGesture.target
                        : a.seekBatch.position(a.player, a.playbackSessionId, current);
        a.ui.removeCallbacks(a.flushSeekBatch);
        a.seekGestureOwner = a.player;
        a.seekGestureSession = a.playbackSessionId;
        if (startingNew) {
            a.seekStatus = a.playStatus != null ? a.playStatus.getText().toString() : "";
            a.seekLightCapsuleMode =
                    shouldUseLightSeekCapsule(
                            a.isTvDevice(),
                            a.playerChrome != null && a.playerChrome.modernTv,
                            a.controlsVisible,
                            a.playerChrome != null && a.playerChrome.progressOnlyMode);
        } else if (a.playbackControls != null) {
            a.playbackControls.cancelSeekPreview();
        }
        a.seekGestureSerial++;
        if (a.playerChrome != null) {
            a.playerChrome.cancelLightSeekCapsuleHide();
        }
        a.seekGesture.begin(direction, position, a.player.getDuration(), now);
        if (!a.seekLightCapsuleMode) {
            showControls(a, true, a.isTvDevice() && !a.controlsVisible);
            if (a.playbackControls != null && a.isTvDevice()) {
                a.playbackControls.timeline.requestFocus();
            }
        }
        previewSeek(a);
        a.ui.removeCallbacks(a.seekPulse);
        a.ui.postDelayed(a.seekPulse, 50);
    }

    static void previewSeek(MainActivity a) {
        if (!a.seekGesture.active) return;
        if (a.playbackControls != null) a.playbackControls.updateRemoteSeekPreview(a.seekGesture);
        if (a.seekLightCapsuleMode) {
            if (a.playerChrome != null) {
                a.playerChrome.showLightSeekCapsule(
                        a.seekGesture.direction,
                        a.seekGesture.target,
                        a.seekGestureSerial,
                        a.generation);
            }
            return;
        }
        if (a.playbackControls == null) return;
        a.playbackControls.timeline.setProgress(a.seekGesture.target);
        a.playClock.setText(
                formatTime(a.seekGesture.target) + " / " + formatTime(a.seekGesture.duration));
        long now = SystemClock.uptimeMillis();
        int seekSpeed = a.seekGesture.speed(now);
        boolean accel = a.seekGesture.accelerated(now);
        String msg =
                (a.seekGesture.direction > 0 ? "快进" : "快退")
                        + (seekSpeed > 0
                                ? (accel ? " · 加速 " : " · ") + seekSpeed + " 秒/秒"
                                : " · 15 秒")
                        + " · 松开跳转";
        if (a.playStatus != null) a.playStatus.setText(msg);
        if (a.playerChrome != null && a.playerChrome.seekHint != null) {
            a.playerChrome.seekHint.setText(msg);
        }
    }

    static void finishSeek(MainActivity a, boolean commit) {
        finishSeek(a, commit, false);
    }

    /** Commit only the last target in a burst, while preserving player/session ownership. */
    private static void queueSeek(MainActivity a, int target) {
        if (a.player == null || !a.prepared || a.isLive()) return;
        int duration = a.player.getDuration();
        if (duration <= 0) return;
        int bounded = Math.max(0, Math.min(duration, target));
        int current = a.player.getCurrentPosition();
        if (a.playbackControls != null) current = a.playbackControls.displayPosition(current);
        int prior = a.seekBatch.position(a.player, a.playbackSessionId, current);
        if (bounded == prior) {
            if (a.seekBatch.belongsTo(a.player, a.playbackSessionId)) {
                a.ui.removeCallbacks(a.flushSeekBatch);
                a.ui.postDelayed(a.flushSeekBatch, TvSeekBatch.IDLE_MS);
            }
            return;
        }
        a.seekBatch.offer(a.player, a.playbackSessionId, bounded, duration);
        a.ui.removeCallbacks(a.flushSeekBatch);
        a.ui.postDelayed(a.flushSeekBatch, TvSeekBatch.IDLE_MS);
    }

    private static int pendingSeekPosition(MainActivity a) {
        if (a.seekGesture.active
                && a.player == a.seekGestureOwner
                && a.playbackSessionId == a.seekGestureSession) {
            a.seekGesture.advance(SystemClock.uptimeMillis());
            return a.seekGesture.target;
        }
        return a.seekBatch.belongsTo(a.player, a.playbackSessionId)
                ? a.seekBatch.position(a.player, a.playbackSessionId, 0)
                : -1;
    }

    static void flushSeekBatch(MainActivity a) {
        a.ui.removeCallbacks(a.flushSeekBatch);
        int target = a.seekBatch.take(a.player, a.playbackSessionId);
        if (target < 0 || a.player == null || !a.prepared) return;
        int duration = a.player.getDuration();
        if (duration <= 0) return;
        target = Math.min(target, duration);
        if (!a.player.isSeekInFlight() && a.player.getCurrentPosition() == target) return;
        if (a.playbackControls != null) a.playbackControls.recordUserSeek(target);
        else notifyPendingHistoryMigrationSeek(a, target);
        try {
            a.player.seekTo(target);
        } catch (RuntimeException failure) {
            a.resumeAt = target;
            AppLog.w("PlaybackController", "seek failed", failure);
        }
        if (a.playbackControls != null)
            a.playbackControls.settleSeekPreview(target, a.player.getDuration());
        if (a.playingBookmark != null) a.playingBookmark.position = target;
        savePlaybackHistory(a, true, target);
    }

    /** Flush before leaving, pausing or replacing the current player. */
    static void finishAndFlushSeek(MainActivity a) {
        if (a.seekGesture.active) finishSeek(a, true);
        flushSeekBatch(a);
    }

    /** A phone remote sends individual deltas without Android key-up events. */
    static void remoteSeekDelta(MainActivity a, long delta) {
        if (a.player == null || !a.prepared || a.isLive()) return;
        if (a.seekGesture.active) finishSeek(a, true, true);
        int duration = a.player.getDuration();
        if (duration <= 0) return;
        int actual = a.player.getCurrentPosition();
        int current =
                a.playbackControls != null ? a.playbackControls.displayPosition(actual) : actual;
        int prior = a.seekBatch.position(a.player, a.playbackSessionId, current);
        int target = a.seekBatch.relative(a.player, a.playbackSessionId, current, delta, duration);
        if (target < 0 || target == prior) return;
        a.ui.removeCallbacks(a.flushSeekBatch);
        a.ui.postDelayed(a.flushSeekBatch, TvSeekBatch.IDLE_MS);
        if (a.playbackControls != null) {
            a.playbackControls.timeline.setProgress(target);
            a.playbackControls.updateTouchSeekPreview(target, duration);
        }
        if (a.playClock != null)
            a.playClock.setText(formatTime(target) + " / " + formatTime(duration));
        if (a.playerChrome != null) a.playerChrome.update();
    }

    private static void finishSeek(MainActivity a, boolean commit, boolean releasedRemoteKey) {
        if (!a.seekGesture.active) return;
        boolean settle =
                releasedRemoteKey && commit && a.isTvDevice() && a.player != null && a.prepared;
        if (!settle && a.playbackControls != null) a.playbackControls.cancelSeekPreview();
        int dir = a.seekGesture.direction;
        a.seekGesture.advance(SystemClock.uptimeMillis());
        int target = a.seekGesture.target;
        a.seekGesture.cancel();
        a.ui.removeCallbacks(a.seekPulse);
        boolean owned =
                a.player != null
                        && a.player == a.seekGestureOwner
                        && a.playbackSessionId == a.seekGestureSession
                        && a.prepared;
        a.seekGestureOwner = null;
        if (commit && owned) {
            queueSeek(a, target);
            if (!releasedRemoteKey) flushSeekBatch(a);
            if (settle && a.playbackControls != null) {
                a.playbackControls.settleSeekPreview(target, a.seekGesture.duration);
            }
        } else if (a.seekBatch.belongsTo(a.player, a.playbackSessionId)) {
            // Cancel this preview while retaining earlier completed key taps.
            flushSeekBatch(a);
        }
        boolean light = a.seekLightCapsuleMode;
        int ser = a.seekGestureSerial;
        a.seekLightCapsuleMode = false;
        a.activeSeekKeyCode = 0;
        if (light) {
            if (a.player != null && a.prepared && a.playbackControls != null) {
                int position = commit ? target : a.player.getCurrentPosition();
                int dur = a.player.getDuration();
                a.playbackControls.timeline.setProgress(position);
                if (a.playClock != null) {
                    a.playClock.setText(formatTime(position) + " / " + formatTime(dur));
                }
                if (a.playerChrome != null) {
                    a.playerChrome.updatePlaybackHud(
                            a.playbackControls.displayPosition(position), dur, a.isLive());
                }
            }
            if (a.playerChrome != null) {
                if (commit) {
                    a.playerChrome.showLightSeekCapsule(dir, target, ser, a.generation);
                    a.playerChrome.scheduleLightSeekCapsuleHide(ser, a.generation, 1100L);
                } else {
                    a.playerChrome.hideLightSeekCapsuleNow();
                }
            }
            return;
        }
        if (a.playStatus != null) a.playStatus.setText(a.seekStatus);
        if (a.playerChrome != null && a.playerChrome.seekHint != null) {
            a.playerChrome.seekHint.setText("");
        }
        if (a.player != null && a.prepared && a.playbackControls != null) {
            int position = commit ? target : a.player.getCurrentPosition();
            int dur = a.player.getDuration();
            a.playbackControls.timeline.setProgress(position);
            a.playClock.setText(formatTime(position) + " / " + formatTime(dur));
            if (a.playerChrome != null) {
                a.playerChrome.updatePlaybackHud(
                        a.playbackControls.displayPosition(position), dur, a.isLive());
            }
        }
        if (commit) scheduleHide(a);
    }

    static boolean tryAdvanceQualityOrLiveStream(
            MainActivity a, int ticket, Cms.Site s, Cms.Video v, Cms.Episode ep) {
        boolean live = "live".equals(s.key);
        if (live && (ticket != a.generation || !LiveController.ownsLiveAttempt(a, ep)))
            return false;
        boolean tvLive = a.isTvDevice() && live && ep.media.optBoolean("live");
        JSONArray qualities = ep.media.optJSONArray("qualities");
        int qIdx =
                tvLive
                        ? LiveQualityPolicy.checkedQualityIndex(
                                ep.media, qualities == null ? 0 : qualities.length())
                        : ep.media.optInt("_qualityIdx", 0);
        JSONObject currentQ = qualities == null ? null : qualities.optJSONObject(qIdx);
        String failedUrl = currentQ == null ? ep.url : currentQ.optString("url", ep.url);
        if ("live".equals(s.key) && a.prefs != null && failedUrl != null && !failedUrl.isEmpty()) {
            String failedMetrics =
                    LiveQualityPolicy.recordStreamFailure(
                            a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                            failedUrl,
                            System.currentTimeMillis());
            a.prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, failedMetrics).apply();
        }
        JSONArray tried = ep.media.optJSONArray("_liveTried");
        if (tvLive && qIdx >= 0) {
            if (tried == null) tried = new JSONArray();
            tried.put(qIdx);
            try {
                ep.media.put("_liveTried", tried);
            } catch (org.json.JSONException ignored) {
            }
        }
        if (qualities == null) return false;
        int nextIndex = tvLive ? LiveQualityPolicy.nextLiveQuality(ep.media) : qIdx + 1;
        if (nextIndex < 0 || nextIndex >= qualities.length()) return false;
        JSONObject nextQ = qualities.optJSONObject(nextIndex);
        String nextUrl = nextQ != null ? nextQ.optString("url", "") : "";
        if (nextUrl.isEmpty()) return false;
        try {
            ep.media.put("_qualityIdx", nextIndex);
            ep.media.remove("_liveReconnected");
            ep.media.remove("_livePreferredStart");
            ep.media.remove("_liveResolveFailure");
            ep.media.remove("_liveResolveStarted");
            if (tvLive) ep.media.remove("embySession");
            ep.media.remove("_softwareFallback");
            ep.media.remove("_systemFallback");
            ep.media.remove("_systemErrorFallback");
            ep.media.remove("_mpvFallback");
            ep.media.remove("_dvMpvFallback");
            ep.media.remove("_autoMpvFallback");
            ep.media.remove("_dvToneMapMpv");
            ep.media.remove("_dvProfile5Detected");
            ep.media.remove("_dvGlToneMap");
            ep.media.remove("_dvGlFallback");
            ep.media.remove("_embyTranscodeFallback");
            ep.media.remove("_videoOutputFallback");
            ep.media.remove("_blackScreenRecoveryCount");
            clearBlurayIsoTransientState(ep);
        } catch (Exception ignored) {
        }
        applyCandidateHeaders(s, ep, nextQ);
        if ("live".equals(s.key)) {
            LiveController.onLiveFailoverAdvanced(a, nextIndex);
        }
        if (tvLive && a.liveOsd != null) {
            a.liveOsd.status(
                    "线路 "
                            + LiveQualityPolicy.lineNumberLabel(qIdx)
                            + " 无响应，切换至线路 "
                            + (nextIndex + 1));
            a.liveOsd.starting(a.liveSession.index);
        }
        final long owner = a.playbackSessionId;
        // A newer channel may already be resolving while the previous player is still attached.
        if (tvLive) {
            a.ui.post(
                    () -> {
                        if (ticket == a.generation
                                && owner == a.playbackSessionId
                                && LiveController.ownsLiveAttempt(a, ep)
                                && ep.media.optInt("_qualityIdx") == nextIndex) {
                            LiveController.openLiveLine(a, s, v, ep, nextUrl);
                        }
                    });
            return true;
        }
        if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
            a.ui.post(
                    () -> {
                        if (ticket == a.generation
                                && owner == a.playbackSessionId
                                && (!live
                                        || (LiveController.ownsLiveAttempt(a, ep)
                                                && ep.media.optInt("_qualityIdx") == nextIndex))) {
                            LiveController.playEmbyLiveAsync(a, s, v, ep, nextUrl);
                        }
                    });
            return true;
        }
        ep.url = LocalProxy.rewrite(nextUrl);
        String qName = nextQ.optString("name", "备用线路");
        if (a.playStatus != null) {
            a.playStatus.setText("正在切换至 " + qName + "…");
        }
        if (a.playerChrome != null) {
            a.playerChrome.resetLoadingSpeedSession();
            a.playerChrome.setLoadingStatus("正在切换至 " + qName + "…", null);
        }
        a.ui.post(
                () -> {
                    if (ticket == a.generation
                            && owner == a.playbackSessionId
                            && (!live
                                    || (LiveController.ownsLiveAttempt(a, ep)
                                            && ep.media.optInt("_qualityIdx") == nextIndex)))
                        playerPage(a, s, v, ep);
                });
        return true;
    }

    static boolean shouldRouteUnsupportedDvToMpv(
            boolean unsupportedDvP5,
            boolean dvMpvAttempted,
            boolean mpvFallback,
            boolean drmEmpty,
            boolean mpvAvailable) {
        return unsupportedDvP5 && !dvMpvAttempted && !mpvFallback && drmEmpty && mpvAvailable;
    }

    static boolean shouldAutoFallbackToMpvBeforeSystem(
            boolean softwareFallbackTried,
            boolean autoMpvAttempted,
            boolean mpvFallback,
            boolean drmEmpty,
            boolean mpvAvailable) {
        return softwareFallbackTried
                && !autoMpvAttempted
                && !mpvFallback
                && drmEmpty
                && mpvAvailable;
    }

    static boolean shouldBlockSystemPlayerFallback(
            boolean unsupportedDvP5, boolean dvProfile5Marked, int enginePref) {
        return unsupportedDvP5 || dvProfile5Marked || enginePref == 1;
    }

    static String resolveEmbySourceEpisodeUrl(Cms.Episode ep, Cms.Episode activeEpisode) {
        if (ep != null
                && ep.url != null
                && ep.url.contains("/Videos/")
                && !ep.url.contains("/127.0.0.1:")) {
            return ep.url.trim();
        }
        if (activeEpisode != null
                && activeEpisode.url != null
                && !activeEpisode.url.trim().isEmpty()) {
            return activeEpisode.url.trim();
        }
        return ep != null && ep.url != null ? ep.url.trim() : "";
    }

    private static boolean tryEmbyLegacyTranscodeFallback(
            final MainActivity a,
            final int ticket,
            final int sessionId,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Episode ep,
            final int resumePos,
            final boolean playWhenPrepared) {
        if (a == null
                || s == null
                || ep == null
                || ep.media == null
                || s.api == null
                || !s.api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                || ep.media.optJSONObject("embySession") == null
                || ep.media.optBoolean("_embyTranscodeFallback")
                || ep.media.optBoolean("_embyTranscodeUnavailable")) {
            return false;
        }
        final String origUrl = resolveEmbySourceEpisodeUrl(ep, a.activeEpisode);
        if (origUrl.isEmpty()) return false;
        try {
            ep.media.put("_embyTranscodeFallback", true);
        } catch (Exception ignored) {
        }
        a.resumeAt = resumePos;
        if (a.playStatus != null) {
            a.playStatus.setText("当前电视不支持杜比视界直解，正在请求 Emby 服务器兼容转码…");
        }
        final Cms.Episode templateEp = a.activeEpisode != null ? a.activeEpisode : ep;
        RequestScope.submit(
                PLAYER_RESOLVE,
                () -> {
                    try {
                        SourceEngine eng = a.engine(s);
                        if (eng instanceof QueuedSourceEngine) {
                            eng = ((QueuedSourceEngine) eng).delegate;
                        }
                        if (!(eng instanceof EmbyEngine)) {
                            throw new IllegalStateException("Emby engine unavailable");
                        }
                        JSONObject resp = new JSONObject(((EmbyEngine) eng).playerLegacy(origUrl));
                        JSONObject session = resp.optJSONObject("embySession");
                        String method = session != null ? session.optString("PlayMethod", "") : "";
                        AppLog.i("PlaybackController", "Emby legacy fallback PlayMethod=" + method);
                        if (!"Transcode".equalsIgnoreCase(method)) {
                            throw new IllegalStateException(
                                    "Emby server returned non-transcode PlayMethod=" + method);
                        }
                        Cms.Episode transcoded = pluginEpisode(s, templateEp, resp);
                        if (transcoded == null
                                || transcoded.url == null
                                || transcoded.url.trim().isEmpty()) {
                            throw new IllegalStateException("Emby legacy transcode empty URL");
                        }
                        try {
                            transcoded.media.put("_embyTranscodeFallback", true);
                            transcoded.media.put("_dvProfile5Detected", true);
                            transcoded.media.put("_mpvFallback", true);
                        } catch (Exception ignored) {
                        }
                        a.ui.post(
                                () -> {
                                    if (ticket == a.generation
                                            && sessionId == a.playbackSessionId
                                            && !a.isFinishing()) {
                                        playerPage(a, s, v, transcoded, playWhenPrepared);
                                    }
                                });
                    } catch (Throwable err) {
                        AppLog.w(
                                "PlaybackController", "Emby legacy transcode fallback failed", err);
                        a.ui.post(
                                () -> {
                                    if (ticket != a.generation
                                            || sessionId != a.playbackSessionId
                                            || a.isFinishing()) {
                                        return;
                                    }
                                    try {
                                        ep.media.put("_embyTranscodeUnavailable", true);
                                    } catch (Exception ignored) {
                                    }
                                    if (!ep.media.optBoolean("_dvGlToneMap")
                                            && !ep.media.optBoolean("_dvGlFallback")
                                            && a.prefs.getInt(Prefs.DECODER_MODE, 0) != 2) {
                                        try {
                                            ep.media.put("_dvGlToneMap", true);
                                            ep.media.remove("_softwareFallback");
                                        } catch (Exception ignored) {
                                        }
                                        a.resumeAt = resumePos;
                                        if (a.playStatus != null) {
                                            a.playStatus.setText(
                                                    "Emby 服务器未开启转码，正在启用 GPU 零拷贝杜比视界色彩映射…");
                                        }
                                        playerPage(a, s, v, ep, playWhenPrepared);
                                        return;
                                    }
                                    if (!ep.media.optBoolean("_dvMpvFallback")
                                            && MpvPlayer.isAvailable()) {
                                        try {
                                            ep.media.put("_dvMpvFallback", true);
                                            ep.media.put("_dvToneMapMpv", true);
                                            ep.media.remove("_mpvFallback");
                                            ep.media.remove("_softwareFallback");
                                        } catch (Exception ignored) {
                                        }
                                        a.resumeAt = resumePos;
                                        if (a.playStatus != null) {
                                            a.playStatus.setText(
                                                    "Emby 服务器未开启转码，正在切换 MPV 杜比视界色彩映射…");
                                        }
                                        playerPage(a, s, v, ep, playWhenPrepared);
                                        return;
                                    }
                                    String msg =
                                            "此 Emby 片源为杜比视界 Profile 5，当前电视不支持原生解码且兼容转码不可用，请选择其他清晰度版本";
                                    if (a.playerChrome != null) {
                                        a.playerChrome.setTerminalError(msg);
                                    } else if (a.playStatus != null) {
                                        a.playStatus.setText(msg);
                                    }
                                    showControls(a, true);
                                });
                    }
                });
        return true;
    }

    static void reconnectTvLiveLine(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode episode) {
        JSONArray qualities = episode.media.optJSONArray("qualities");
        JSONObject line =
                qualities == null
                        ? null
                        : qualities.optJSONObject(episode.media.optInt("_qualityIdx", 0));
        String url = line == null ? episode.url : line.optString("url", episode.url);
        LiveController.openLiveLine(a, site, video, episode, url);
    }

    static void showLivePlaybackFailure(MainActivity a, String reason) {
        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_RELEASE);
        if (a.liveWatchdog != null) a.liveWatchdog.stop();
        Cms.Episode activeEp = a.playbackControls != null ? a.playbackControls.resolved : null;
        if (LiveController.handleAutoPlayTerminalFailure(a, activeEp)) {
            return;
        }
        MoviePlayer failed = a.player;
        a.player = null;
        safeReleasePlayer(failed);
        a.prepared = false;
        a.playing = false;
        updatePlaybackScreenOn(a, false);
        stopEmbySession(a);
        clearPendingHistoryMigration(a);
        showControls(a, false);
        if (a.playStatus != null) a.playStatus.setText(reason);
        if (a.liveOsd != null) a.liveOsd.showTerminal(reason);
    }

    static void applyCandidateHeaders(Cms.Site s, Cms.Episode ep, JSONObject qObj) {
        if (ep == null || qObj == null) return;
        clearBlurayIsoTransientState(ep);
        ep.headers.clear();
        if (s != null && !"live".equals(s.key)) {
            ep.headers.putAll(s.headers);
            if (ep.media != null) {
                Object topHeader = ep.media.opt("header");
                if (topHeader instanceof String) {
                    try {
                        topHeader = new JSONObject((String) topHeader);
                    } catch (Throwable ignored) {
                    }
                }
                if (topHeader instanceof JSONObject) {
                    JSONObject topObj = (JSONObject) topHeader;
                    java.util.Iterator<String> topKeys = topObj.keys();
                    while (topKeys.hasNext()) {
                        String tk = topKeys.next();
                        String tv = topObj.optString(tk, "");
                        if (!tv.isEmpty()) ep.headers.put(tk, tv);
                    }
                }
                for (String uaKey : new String[] {"User-Agent", "UA", "ua"}) {
                    String uaVal = ep.media.optString(uaKey, "");
                    if (!uaVal.isEmpty()) ep.headers.put("User-Agent", uaVal);
                }
                for (String refKey : new String[] {"Referer", "referer"}) {
                    String refVal = ep.media.optString(refKey, "");
                    if (!refVal.isEmpty()) ep.headers.put("Referer", refVal);
                }
            }
        }
        JSONObject hs = qObj.optJSONObject("headers");
        if (hs != null) {
            java.util.Iterator<String> keys = hs.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String val = hs.optString(k, "");
                if (!val.isEmpty()) ep.headers.put(k, val);
            }
        }
        if (s != null && "live".equals(s.key)) {
            s.headers.clear();
            s.headers.putAll(ep.headers);
            if (!LiveQualityPolicy.isEmbyLiveUrl(qObj.optString("url", ""))) {
                ep.media.remove("embySession");
                s.api = qObj.optString("url", "");
            }
        }
        String mime = qObj.optString("mimeType", "").trim();
        JSONObject drm = qObj.optJSONObject("drm");
        int candPlayerType = qObj.optInt("playerType", 0);
        String candClick = qObj.optString("click", "").trim();
        try {
            if (!mime.isEmpty()) ep.media.put("mimeType", mime);
            else ep.media.remove("mimeType");
            if (drm != null) ep.media.put("drm", new JSONObject(drm.toString()));
            else ep.media.remove("drm");
            if (candPlayerType > 0) ep.media.put("playerType", candPlayerType);
            else if (s != null && "live".equals(s.key)) ep.media.remove("playerType");
            if (!candClick.isEmpty()) ep.media.put("click", candClick);
            else if (s != null && "live".equals(s.key)) ep.media.remove("click");
        } catch (Exception ignored) {
        }
    }

    static void notifyPendingHistoryMigrationSeek(MainActivity a, int targetPosMs) {
        if (a == null || a.pendingHistoryMigration == null) return;
        if (a.playingBookmark != null
                && !a.pendingHistoryMigration.matchesSavedBookmark(a.playingBookmark)) {
            return;
        }
        a.pendingHistoryMigration.resetProgressBaselineForSeek(
                targetPosMs, safeCurrentPosition(a.player));
    }

    static float safePlaybackSpeed(MoviePlayer player) {
        if (player == null) return 1.0f;
        try {
            float speed = player.getSpeed();
            return (Float.isNaN(speed) || Float.isInfinite(speed) || speed <= 0f) ? 1.0f : speed;
        } catch (Exception ignored) {
            return 1.0f;
        }
    }

    static boolean observePendingHistoryMigration(MainActivity a) {
        if (a == null
                || a.privateMode
                || a.player == null
                || !a.prepared
                || a.playingBookmark == null
                || a.pendingHistoryMigration == null
                || !a.pendingHistoryMigration.matchesSavedBookmark(a.playingBookmark)) {
            return false;
        }
        a.pendingHistoryMigration.syncPlayerSeekGeneration(
                a.player.seekGeneration(),
                a.player.lastSeekTargetMs(),
                a.player.lastSeekPrePosMs());
        int seekTargetMs =
                Math.max(
                        Math.max(0, a.playingBookmark.position),
                        a.playbackControls != null
                                ? Math.max(0, a.playbackControls.pendingResumeMs)
                                : 0);
        return a.pendingHistoryMigration.observePlaybackProgress(
                a.foreground,
                a.playing,
                safeIsPlaying(a.player),
                safeCurrentPosition(a.player),
                seekTargetMs,
                a.player.supportsSeekConfirmation(),
                a.player.isSeekInFlight(),
                safePlaybackSpeed(a.player),
                SystemClock.elapsedRealtime());
    }

    static boolean tryCommitPendingHistoryMigration(MainActivity a, boolean completedInForeground) {
        if (a == null) return false;
        WatchHistory.PendingMigration pending = a.pendingHistoryMigration;
        if (pending == null) return false;
        if (a.privateMode) {
            a.pendingHistoryMigration = null;
            return false;
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return false;
        if (!pending.matchesSavedBookmark(a.playingBookmark)) {
            a.pendingHistoryMigration = null;
            return false;
        }
        if (completedInForeground) {
            pending.markCompletedInForeground(a.foreground, a.playing);
        }
        observePendingHistoryMigration(a);
        if (!pending.isProgressConfirmed()) {
            return false;
        }
        updateInMemoryBookmark(a);
        a.lastBookmarkSave = a.playingBookmark.updated;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs == null || !WatchHistory.isValidEntry(snapshot)) {
            return false;
        }
        a.pendingHistoryMigration = null;
        a.deferPlayingBookmarkUntilMigrationCommit = false;
        WatchHistory.enqueueUpsertAndMigrate(a.historyPersistence(), snapshot, pending.oldKey);
        CloudSyncDialog.scheduleAutoPush(a, completedInForeground);
        return true;
    }

    static void savePlaybackHistoryOnPrepared(MainActivity a) {
        if (a == null) return;
        if (a.privateMode) {
            a.pendingHistoryMigration = null;
            return;
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        WatchHistory.PendingMigration pending = a.pendingHistoryMigration;
        if (pending != null) {
            if (pending.matchesSavedBookmark(a.playingBookmark)) {
                tryCommitPendingHistoryMigration(a, false);
                return;
            }
            a.pendingHistoryMigration = null;
        }
        if (a.deferPlayingBookmarkUntilMigrationCommit) return;
        updateInMemoryBookmark(a);
        a.lastBookmarkSave = a.playingBookmark.updated;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs == null || snapshot == null) return;
        WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot);
        CloudSyncDialog.scheduleAutoPush(a, false);
    }

    static void savePlaybackHistory(MainActivity a, boolean force) {
        savePlaybackHistory(a, force, -1);
    }

    private static void savePlaybackHistory(MainActivity a, boolean force, int explicitSeek) {
        if (a.privateMode) {
            a.pendingHistoryMigration = null;
            return;
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        if (a.seekGesture.active) {
            if (force) finishAndFlushSeek(a);
            return;
        }
        if (a.seekBatch.belongsTo(a.player, a.playbackSessionId)) {
            if (force) flushSeekBatch(a);
            return;
        }
        if (explicitSeek >= 0) {
            // Save the user's final target even while the decoder still reports the old clock.
            a.playingBookmark.position = explicitSeek;
        } else {
            TvRouteHistory.sample(
                    a,
                    a.player,
                    a.playingBookmark.site,
                    a.playingBookmark.id,
                    a.activeLine,
                    a.playingBookmark.episode,
                    1);
            ViewingLibrary.observeFrame(
                    a,
                    a.playingBookmark.site,
                    a.playingBookmark.id,
                    a.playingBookmark.episode,
                    a.player,
                    false);
        }
        WatchHistory.PendingMigration pending = a.pendingHistoryMigration;
        if (pending != null) {
            if (pending.matchesSavedBookmark(a.playingBookmark)) {
                tryCommitPendingHistoryMigration(a, false);
                return;
            }
            a.pendingHistoryMigration = null;
        }
        if (a.deferPlayingBookmarkUntilMigrationCommit) return;
        updateInMemoryBookmark(a);
        boolean intentional = a.playbackControls != null && a.playbackControls.pendingUserSeek;
        if (explicitSeek >= 0) a.playingBookmark.position = explicitSeek;
        if (a.playingBookmark.position == 0 && !intentional && explicitSeek < 0) return;
        long now = System.currentTimeMillis();
        if (!force && now - a.lastBookmarkSave < DISK_SAVE_INTERVAL_MS) return;
        a.lastBookmarkSave = now;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs != null && snapshot != null) {
            WatchHistory.Seek seek =
                    explicitSeek >= 0
                            ? WatchHistory.Seek.REMOTE
                            : intentional ? WatchHistory.Seek.SINGLE : WatchHistory.Seek.NONE;
            WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot, force, seek);
            if (a.playbackControls != null) a.playbackControls.pendingUserSeek = false;
        }
        CloudSyncDialog.scheduleAutoPush(a, force);
    }

    static void stopEmbySession(MainActivity a) {
        if (a.embyReporter == null) return;
        int position = 0;
        try {
            if (a.player != null && a.prepared) position = a.player.getCurrentPosition();
        } catch (Exception ignored) {
        }
        a.embyReporter.stop(position);
        a.embyReporter = null;
    }

    static void releasePlayer(MainActivity a) {
        releasePlayer(a, false);
    }

    private static void updatePlaybackScreenOn(MainActivity a, boolean wantsPlayback) {
        if (a.playbackLayer != null) {
            a.playbackLayer.setKeepScreenOn(
                    wantsPlayback || !a.prefs.getBoolean(Prefs.TV_PAUSE_SCREENSAVER, true));
        }
    }

    static void releasePlayer(MainActivity a, boolean preserveDanmuScope) {
        finishAndFlushSeek(a);
        a.playbackSessionId++;
        if (a.liveWatchdog != null) {
            a.liveWatchdog.stop();
            a.liveWatchdog = null;
        }
        a.playbackOutputState = null;
        if (!preserveDanmuScope) {
            a.tvDanmu.stop();
            DanmuOwnership.GLOBAL.clearActiveScope();
            a.activeDanmuContext = null;
            a.pendingLiveAttempt = null;
            a.restoredLiveLine = null;
            a.clearLiveAutoPlayRecovery();
        }
        if (a.markerHost != null) a.markerHost.abort();
        a.seekGestureSerial++;
        a.suppressBackUpAfterSeekCancel = false;
        a.activeSeekKeyCode = 0;
        if (a.playerChrome != null) {
            a.playerChrome.cancelEpisodeHoldSwitch();
            a.playerChrome.hideLightSeekCapsuleNow();
            if (a.playerChrome.loadingSpeedMonitor != null) {
                a.playerChrome.loadingSpeedMonitor.stop();
            }
        }
        finishSeek(a, false);
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        a.playerLocked = false;
        a.touchPlayerGesture = null;
        LiveController.cancelLiveStep(a);
        a.clearLiveNumber();
        if (!preserveDanmuScope) LiveController.attachLiveOsd(a, false);
        savePlaybackHistory(a, true);
        if (!preserveDanmuScope) {
            a.activeLine = null;
            a.activeEpisode = null;
        }
        a.deferPlayingBookmarkUntilMigrationCommit = false;
        stopEmbySession(a);
        a.miniMode = false;
        a.miniDetails = null;
        if (a.playbackControls != null) a.playbackControls.close();
        a.playbackControls = null;
        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_RELEASE);
        detachPlayer(a);
        VideoOutput.setWindowHdrMode(a, false);
        if (a.playbackLayer != null) a.playbackLayer.setKeepScreenOn(false);
        BlurayIsoProxy.releaseInactiveLeases(a, "");
    }

    static final String MEDIA_KEY_ISO_PROBE_ATTEMPTED = "_isoProbeAttempted";

    static void clearBlurayIsoTransientState(Cms.Episode ep) {
        if (ep == null || ep.media == null) return;
        String prevLease = ep.media.optString("_blurayLeaseId", "").trim();
        ep.media.remove("_blurayLeaseId");
        ep.media.remove("_isoHint");
        ep.media.remove(MEDIA_KEY_ISO_PROBE_ATTEMPTED);
        if (!prevLease.isEmpty()) {
            BlurayIsoProxy.releaseLeaseIfActive(prevLease);
        }
    }

    static boolean requiresMpvForMountedDiscStream(String preparedUrl) {
        if (preparedUrl == null || preparedUrl.trim().isEmpty()) return false;
        String lowerNoQuery = preparedUrl.trim().split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
        if (!lowerNoQuery.contains("/bluray/")) return false;
        return lowerNoQuery.endsWith(".vob")
                || lowerNoQuery.endsWith(".mpg")
                || lowerNoQuery.endsWith(".mpeg");
    }

    static boolean shouldProbeIsoOnPlaybackError(
            boolean isLive, boolean isMpv, int errorWhat, boolean prepared, Cms.Episode ep) {
        if (isLive || ep == null || ep.url == null || ep.url.trim().isEmpty()) return false;
        if (ep.media != null) {
            if (ep.media.optBoolean("_isoHint", false)
                    || ep.media.optBoolean(MEDIA_KEY_ISO_PROBE_ATTEMPTED, false)
                    || !ep.media.optString("_blurayLeaseId", "").isEmpty()) {
                return false;
            }
        }
        if (isMpv) {
            return !prepared && errorWhat == -1;
        }
        return errorWhat == 3001 || errorWhat == 3002 || errorWhat == 3003 || errorWhat == 3004;
    }

    static boolean shouldFallbackMountedIsoToMpv(
            boolean isLive, boolean isMpv, int errorWhat, Cms.Episode ep, boolean mpvAvailable) {
        if (isLive || isMpv || !mpvAvailable || ep == null || ep.media == null) return false;
        if (ep.media.optBoolean("_mpvFallback", false)
                || ep.media.optBoolean("_autoMpvFallback", false)) {
            return false;
        }
        String leaseId = ep.media.optString("_blurayLeaseId", "").trim();
        if (leaseId.isEmpty()) return false;
        return errorWhat == 2000
                || (errorWhat >= 3000 && errorWhat < 4000)
                || PlaybackFailure.decoderFallback(errorWhat);
    }

    static String preparePlayUrl(
            MainActivity a,
            Cms.Site s,
            Cms.Episode ep,
            Map<String, String> mediaHeaders,
            boolean embyActive,
            String[] mountedLeaseOut)
            throws Exception {
        return preparePlayUrl(a, s, ep, mediaHeaders, embyActive, mountedLeaseOut, null);
    }

    static String preparePlayUrl(
            MainActivity a,
            Cms.Site s,
            Cms.Episode ep,
            Map<String, String> mediaHeaders,
            boolean embyActive,
            String[] mountedLeaseOut,
            BlurayIsoProxy.CancelCheck cancelled)
            throws Exception {
        String rawPlayUrl =
                Cms.isHttp(ep.url)
                        ? ProxyAddress.normalizeMediaHttpUrl(Cms.normalizeHttp(ep.url))
                        : ep.url;
        boolean isLiveStream = ep.media != null && ep.media.optBoolean("live");
        boolean isoTarget = !isLiveStream && BlurayIsoProxy.isIsoTarget(rawPlayUrl, ep);
        boolean isoMountFailed = false;
        if (isoTarget) {
            try {
                BlurayIsoProxy isoProxy = BlurayIsoProxy.shared();
                BlurayIsoProxy.Lease isoLease = isoProxy.open(rawPlayUrl, mediaHeaders, cancelled);
                if (isoLease != null) {
                    if (mountedLeaseOut != null && mountedLeaseOut.length > 0) {
                        mountedLeaseOut[0] = isoLease.id;
                    }
                    if (ep.media != null) {
                        String prevLeaseId = ep.media.optString("_blurayLeaseId", "").trim();
                        if (!prevLeaseId.isEmpty() && !prevLeaseId.equals(isoLease.id)) {
                            isoProxy.releaseLease(prevLeaseId);
                        }
                        try {
                            ep.media.put("_blurayLeaseId", isoLease.id);
                        } catch (Exception ignored) {
                        }
                    }
                    if (mediaHeaders != null) {
                        mediaHeaders.clear();
                    }
                    return isoProxy.leaseUrl(isoLease);
                }
            } catch (BlurayIsoProxy.BlurayIsoException isoErr) {
                throw isoErr;
            } catch (Exception isoErr) {
                isoMountFailed = true;
                if (ep.media != null) {
                    try {
                        ep.media.put("_isoHint", true);
                    } catch (Exception ignored) {
                    }
                }
                AppLog.w("PlaybackController", "Blu-ray ISO proxy fallback to direct URL", isoErr);
            }
        }
        if (!Cms.isHttp(rawPlayUrl)) {
            return rawPlayUrl;
        }
        String playUrl = rawPlayUrl;
        String declaredMime = MediaOptions.mime(ep.media);
        // Negotiated Emby URLs already carry server session and range semantics.
        boolean proxyVod = !isLiveStream && !embyActive;
        if (proxyVod
                && a != null
                && a.prefs != null
                && a.prefs.getBoolean(Prefs.HLS_PROXY_ENABLED, true)
                && HlsStreamProxy.looksLikeHls(rawPlayUrl, declaredMime)) {
            try {
                SourceController.ensureProxy(a, a.config);
                playUrl =
                        HlsStreamProxy.register(
                                rawPlayUrl,
                                mediaHeaders,
                                a.prefs.getBoolean(Prefs.HLS_AD_STRIP, false));
            } catch (Exception proxyErr) {
                AppLog.w("PlaybackController", "HLS proxy fallback to direct URL", proxyErr);
            }
        } else if (proxyVod
                && !isoTarget
                && !isoMountFailed
                && !rawPlayUrl.toLowerCase(Locale.ROOT).split("[?#]", 2)[0].endsWith(".iso")
                && a != null
                && a.prefs != null) {
            int cacheMb = a.prefs.getInt(Prefs.MEDIA_CACHE_MB, 256);
            if (cacheMb > 0 && MediaDiskCache.isCacheableDirectUrl(rawPlayUrl, declaredMime)) {
                try {
                    SourceController.ensureProxy(a, a.config);
                    playUrl =
                            MediaDiskCache.getInstance(a.getCacheDir(), cacheMb)
                                    .register(rawPlayUrl, mediaHeaders);
                } catch (Exception cacheErr) {
                    AppLog.w(
                            "PlaybackController",
                            "Disk cache proxy fallback to direct URL",
                            cacheErr);
                }
            }
        }
        return playUrl;
    }

    /**
     * Policy for HUD visibility on TV pause/resume toggle: clicking pause on TV keeps the frame
     * clean without popping up top/bottom toolbars or timeline HUD.
     */
    static boolean shouldShowHudOnPauseToggle(
            boolean tvDevice, boolean controlsAlreadyVisible, boolean nowPlaying) {
        if (!tvDevice) return true;
        return false;
    }

    static boolean dispatchPlaybackKey(MainActivity a, KeyEvent event) {
        if (a.current == null
                || !a.current.player
                || a.miniMode
                || (a.playbackControls != null && a.playbackControls.dialogOpen)) return false;
        if (a.liveOsd != null && a.liveOsd.terminalShowing()) return false;
        if (a.playbackControls != null && a.playbackControls.isFirstPlayGuideShowing()) {
            return a.playbackControls.handleFirstPlayGuideKey(event);
        }
        int key = event.getKeyCode();
        EpisodeHoldSwitchOverlay holdOverlay =
                a.playerChrome != null ? a.playerChrome.episodeHoldOverlay : null;
        if (holdOverlay != null) {
            if (holdOverlay.isTracking() && !holdOverlay.isTrackingKey(key)) {
                holdOverlay.cancel();
            }
            if (EpisodeHoldSwitchOverlay.isEpisodeHoldKey(key)) {
                int action = event.getAction();
                boolean eligibleHold =
                        a.isTvDevice()
                                && !a.isLive()
                                && !a.isCast()
                                && a.prepared
                                && a.markerHost == null
                                && !a.seekGesture.active
                                && (!a.controlsVisible
                                        || (a.playerChrome != null
                                                && a.playerChrome.progressOnlyMode))
                                && (a.playbackControls == null
                                        || !a.playbackControls.isSkipCountdownActive());
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0 && eligibleHold) {
                        int dir = EpisodeHoldSwitchOverlay.Controller.directionForKeyCode(key);
                        boolean hasTarget =
                                a.playbackControls != null
                                        && a.playbackControls.hasAdjacentEpisode(dir);
                        String targetName =
                                a.playbackControls != null
                                        ? a.playbackControls.peekAdjacentEpisodeName(dir)
                                        : "";
                        if (holdOverlay.beginHold(
                                key, event.getDownTime(), hasTarget, targetName)) {
                            return true;
                        }
                    } else if (holdOverlay.isTrackingKey(key)) {
                        holdOverlay.onKeyRepeat(key);
                        return true;
                    }
                } else if (action == KeyEvent.ACTION_UP && holdOverlay.isTrackingKey(key)) {
                    int upResult = holdOverlay.handleKeyUp(key, event.isCanceled());
                    if (upResult == EpisodeHoldSwitchOverlay.Controller.UP_SHORT_PRESS) {
                        if (key == KeyEvent.KEYCODE_DPAD_UP && a.playbackControls != null) {
                            KeyEvent syntheticDown =
                                    new KeyEvent(
                                            event.getDownTime(),
                                            event.getEventTime(),
                                            KeyEvent.ACTION_DOWN,
                                            KeyEvent.KEYCODE_DPAD_UP,
                                            0);
                            if (a.playbackControls.markers().open(syntheticDown)) {
                                return true;
                            }
                        }
                        showControls(a, true, false);
                        if (a.playbackControls != null) a.playbackControls.focusPrimaryAction();
                    }
                    return true;
                }
            }
        }
        View focus = a.getCurrentFocus();
        if (a.playerChrome != null && a.playerChrome.isErrorCardFocused(focus)) {
            return false;
        }
        if (a.isTvDevice()
                && key == KeyEvent.KEYCODE_DPAD_UP
                && a.playbackControls != null
                && a.playbackControls.markers().open(event)) return true;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = event.getAction() == KeyEvent.ACTION_UP;
        if (key == KeyEvent.KEYCODE_BACK) {
            if (down) {
                if (a.seekGesture.active) {
                    finishSeek(a, false);
                    a.suppressBackUpAfterSeekCancel = true;
                    return true;
                }
                if (a.suppressBackUpAfterSeekCancel) {
                    if (event.getRepeatCount() > 0) {
                        return true;
                    }
                    a.suppressBackUpAfterSeekCancel = false;
                }
            } else if (up && a.suppressBackUpAfterSeekCancel) {
                a.suppressBackUpAfterSeekCancel = false;
                return true;
            }
        }
        boolean dedicatedSeek = isDedicatedSeekKey(key);
        boolean horizontal =
                key == KeyEvent.KEYCODE_DPAD_LEFT
                        || key == KeyEvent.KEYCODE_DPAD_RIGHT
                        || dedicatedSeek;
        if (a.seekGesture.active && !horizontal && down)
            finishSeek(a, key != KeyEvent.KEYCODE_BACK);
        boolean confirm = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        if (confirm
                && (!a.controlsVisible
                        || focus == a.root
                        || a.playbackControls != null && focus == a.playbackControls.timeline)) {
            if (down && event.getRepeatCount() == 0) {
                if (!a.prepared
                        && a.playerChrome != null
                        && a.playerChrome.terminalError
                        && a.playbackControls != null) {
                    a.playbackControls.reload(false);
                    return true;
                }
                boolean wasVisible = a.controlsVisible;
                togglePlayback(a);
                if (shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                    showControls(a, true);
                } else {
                    if (wasVisible && !a.playing) {
                        showControls(a, false);
                    } else if (a.playerChrome != null) {
                        a.playerChrome.update();
                    }
                }
            }
            return true;
        }
        if ((!a.controlsVisible || (a.playerChrome != null && a.playerChrome.progressOnlyMode))
                && (key == KeyEvent.KEYCODE_DPAD_UP
                        || key == KeyEvent.KEYCODE_DPAD_DOWN
                        || key == KeyEvent.KEYCODE_MENU)) {
            if (down) {
                showControls(a, true, false);
                if (a.playbackControls != null) a.playbackControls.focusPrimaryAction();
            }
            return true;
        }
        if (a.controlsVisible && key == KeyEvent.KEYCODE_MENU) {
            if (down && event.getRepeatCount() == 0) {
                if (a.playbackControls != null && focus == a.playbackControls.timeline) {
                    a.playbackControls.focusPrimaryAction();
                } else {
                    showControls(a, false);
                }
            }
            return true;
        }
        if (horizontal
                && !a.isLive()
                && (a.seekGesture.active
                        || dedicatedSeek
                        || !a.controlsVisible
                        || focus == a.root
                        || a.playbackControls != null && focus == a.playbackControls.timeline)) {
            int direction =
                    (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_MEDIA_REWIND)
                            ? -1
                            : 1;
            if (down) {
                if ((!a.seekGesture.active && event.getRepeatCount() == 0)
                        || (a.seekGesture.active
                                && a.seekGesture.direction != direction
                                && event.getRepeatCount() == 0)) {
                    a.activeSeekKeyCode = key;
                    beginSeek(a, direction);
                }
            } else if (up
                    && a.seekGesture.active
                    && a.seekGesture.direction == direction
                    && (a.activeSeekKeyCode == 0 || a.activeSeekKeyCode == key)) {
                finishSeek(a, !event.isCanceled(), true);
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || key == KeyEvent.KEYCODE_MEDIA_PLAY
                || key == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (down && event.getRepeatCount() == 0) {
                boolean wasVisible = a.controlsVisible;
                handleMediaPlaybackKey(a, key);
                if (shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                    showControls(a, true);
                } else {
                    if (wasVisible && !a.playing) {
                        showControls(a, false);
                    } else if (a.playerChrome != null) {
                        a.playerChrome.update();
                    }
                }
            }
            return true;
        }
        if (a.controlsVisible && down) scheduleHide(a);
        return false;
    }
}
