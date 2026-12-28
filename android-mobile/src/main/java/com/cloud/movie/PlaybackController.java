package com.cloud.movie;

import android.graphics.Color;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.cloud.movie.hud.EpisodeHoldSwitchOverlay;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Playback resolution (direct, plugin/JS player, web resolver, magnet stream), player page
 * lifecycle, mini-player transitions, remote seek gesture, control overlay auto-hide, and watch
 * history bookmark persistence extracted from {@link MainActivity}.
 */
final class PlaybackController {
    static final ExecutorService PLAYER_RESOLVE = createPlayerPool(8, "player-resolve");
    static final ExecutorService PLAYER_INIT = createPlayerPool(1, "player-init");

    private static ExecutorService createPlayerPool(int threads, String name) {
        java.util.concurrent.ThreadPoolExecutor exec =
                new java.util.concurrent.ThreadPoolExecutor(
                        threads,
                        threads,
                        30L,
                        java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, name);
                            t.setDaemon(true);
                            return t;
                        });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    static final ExecutorService STORAGE_EXECUTOR = WatchHistory.STORAGE_EXECUTOR;
    private static final long DISK_SAVE_INTERVAL_MS = 15000L;
    private static final Map<MainActivity, Boolean> SHORT_DRAMA_SESSIONS =
            Collections.synchronizedMap(new WeakHashMap<MainActivity, Boolean>());
    private static final Map<MainActivity, MoviePlayer> ISO_PROBE_IN_FLIGHT =
            Collections.synchronizedMap(new WeakHashMap<MainActivity, MoviePlayer>());
    private static final long LIVE_HEALTHY_RESET_DELAY_MS = 8000L;
    private static final Map<MainActivity, Runnable> FULLSCREEN_LIVE_STALL_WATCHDOGS =
            Collections.synchronizedMap(new WeakHashMap<MainActivity, Runnable>());
    private static final Map<MainActivity, Runnable> FULLSCREEN_LIVE_HEALTHY_RESETS =
            Collections.synchronizedMap(new WeakHashMap<MainActivity, Runnable>());

    private PlaybackController() {}

    static long resolveLiveStallTimeoutMs(MainActivity a) {
        if (a == null) {
            return LiveQualityPolicy.resolveStallSwitchTimeoutMs(
                    LiveQualityPolicy.DEFAULT_STALL_SWITCH_SECONDS);
        }
        int sec =
                a.mobilePrefs()
                        .getInt(
                                Prefs.LIVE_STALL_SWITCH_SECONDS,
                                LiveQualityPolicy.DEFAULT_STALL_SWITCH_SECONDS);
        return LiveQualityPolicy.resolveStallSwitchTimeoutMs(sec);
    }

    static void armFullscreenLiveStallWatchdog(
            final MainActivity a,
            final int ticket,
            final int sessionId,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Episode ep,
            final MoviePlayer ready,
            final boolean initialConnect) {
        cancelFullscreenLiveStallWatchdog(a);
        if (a == null
                || s == null
                || !"live".equals(s.key)
                || ep == null
                || ep.media == null
                || ready == null) {
            return;
        }
        final long liveTimeoutMs = resolveLiveStallTimeoutMs(a);
        if (liveTimeoutMs <= 0L) return;
        JSONArray liveQs = ep.media.optJSONArray("qualities");
        int curQIdx = ep.media.optInt("_qualityIdx", 0);
        int triedCount = ep.media.optInt("_liveFailoverTried", 0);
        if (liveQs == null
                || LiveQualityPolicy.nextFailoverStreamIndex(curQIdx, liveQs.length(), triedCount)
                        < 0) {
            return;
        }
        scheduleFullscreenLiveStallWatchdog(
                a,
                liveTimeoutMs,
                () -> {
                    if (resolveLiveStallTimeoutMs(a) <= 0L) return;
                    if (!isFullscreenSessionActive(a, ticket, sessionId) || a.player != ready) {
                        return;
                    }
                    boolean stalled =
                            initialConnect
                                    ? !a.prepared
                                    : (a.prepared
                                            && a.playing
                                            && SeekCommitGuard.forHost(a).buffering);
                    if (!stalled) return;
                    boolean switched =
                            tryAdvanceQualityOrLiveStream(a, ticket, sessionId, s, v, ep);
                    if (a.playStatus != null) {
                        if (switched) {
                            a.playStatus.setText(
                                    (initialConnect ? "连接超时（" : "缓冲卡顿超时（")
                                            + (liveTimeoutMs / 1000L)
                                            + "秒），正在自动换源…");
                        } else {
                            a.playStatus.setText("暂无更多可用备用线路");
                        }
                    }
                });
    }

    static void refreshFullscreenLiveStallWatchdog(MainActivity a) {
        if (a == null
                || a.current == null
                || !a.current.player
                || a.player == null
                || a.playbackControls == null
                || a.playbackControls.site == null
                || !"live".equals(a.playbackControls.site.key)
                || a.playbackControls.resolved == null) {
            return;
        }
        if (resolveLiveStallTimeoutMs(a) <= 0L) {
            cancelFullscreenLiveStallWatchdog(a);
            return;
        }
        boolean initialConnect = !a.prepared;
        boolean midBuffer = a.prepared && a.playing && SeekCommitGuard.forHost(a).buffering;
        if (initialConnect || midBuffer) {
            armFullscreenLiveStallWatchdog(
                    a,
                    a.generation,
                    a.fullscreenPlaybackSession,
                    a.playbackControls.site,
                    a.playbackControls.video,
                    a.playbackControls.resolved,
                    a.player,
                    initialConnect);
        }
    }

    static void scheduleFullscreenLiveStallWatchdog(MainActivity a, long delayMs, Runnable action) {
        cancelFullscreenLiveStallWatchdog(a);
        if (a == null || action == null || delayMs <= 0L) return;
        Runnable wrapped =
                () -> {
                    FULLSCREEN_LIVE_STALL_WATCHDOGS.remove(a);
                    action.run();
                };
        FULLSCREEN_LIVE_STALL_WATCHDOGS.put(a, wrapped);
        a.ui.postDelayed(wrapped, delayMs);
    }

    static void cancelFullscreenLiveStallWatchdog(MainActivity a) {
        if (a == null) return;
        Runnable prev = FULLSCREEN_LIVE_STALL_WATCHDOGS.remove(a);
        if (prev != null) {
            a.ui.removeCallbacks(prev);
        }
    }

    static void scheduleFullscreenLiveHealthyReset(
            final MainActivity a,
            final int ticket,
            final int sessionId,
            final MoviePlayer ready,
            final Cms.Episode ep) {
        cancelFullscreenLiveHealthyReset(a);
        if (a == null || ready == null || ep == null || ep.media == null) return;
        Runnable resetTask =
                () -> {
                    FULLSCREEN_LIVE_HEALTHY_RESETS.remove(a);
                    if (isFullscreenSessionActive(a, ticket, sessionId)
                            && a.player == ready
                            && a.prepared
                            && a.playing
                            && !SeekCommitGuard.forHost(a).buffering) {
                        try {
                            ep.media.put("_liveFailoverTried", 0);
                        } catch (Exception ignored) {
                        }
                    }
                };
        FULLSCREEN_LIVE_HEALTHY_RESETS.put(a, resetTask);
        a.ui.postDelayed(resetTask, LIVE_HEALTHY_RESET_DELAY_MS);
    }

    static void cancelFullscreenLiveHealthyReset(MainActivity a) {
        if (a == null) return;
        Runnable prev = FULLSCREEN_LIVE_HEALTHY_RESETS.remove(a);
        if (prev != null) {
            a.ui.removeCallbacks(prev);
        }
    }

    static boolean isFullscreenIsoProbeInFlight(MainActivity a, MoviePlayer ready) {
        return a != null && ready != null && ISO_PROBE_IN_FLIGHT.get(a) == ready;
    }

    static void setShortDramaMode(MainActivity a, boolean enabled) {
        if (a == null) return;
        if (enabled) {
            SHORT_DRAMA_SESSIONS.put(a, Boolean.TRUE);
        } else {
            SHORT_DRAMA_SESSIONS.remove(a);
        }
    }

    static boolean isShortDramaMode(MainActivity a) {
        return a != null && Boolean.TRUE.equals(SHORT_DRAMA_SESSIONS.get(a));
    }

    static WatchHistory.Entry cloneBookmark(WatchHistory.Entry src) {
        return WatchHistory.cloneEntry(src);
    }

    static void updateInMemoryBookmark(MainActivity a) {
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        try {
            int rawPos = a.player.getCurrentPosition();
            boolean isPlayingNow = a.player.isPlaying();
            SeekCommitGuard guard = SeekCommitGuard.forHost(a);
            guard.onPlaybackTick(rawPos, isPlayingNow, guard.buffering);
            int position;
            if (guard.isPendingSeek()) {
                // Keep last confirmed reached position while a seek is still unconfirmed/stalled.
                position = guard.historyPositionMs();
            } else {
                position =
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
                if (guard.historyPositionMs() > 0 && guard.buffering) {
                    position = guard.historyPositionMs();
                }
            }
            if (position >= a.playingBookmark.resumeFloor) a.playingBookmark.resumeFloor = 0;
            a.playingBookmark.position = Math.max(a.playingBookmark.resumeFloor, position);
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
        return sec >= 3600
                ? String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60)
                : String.format(Locale.ROOT, "%02d:%02d", sec / 60, sec % 60);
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

    static Cms.Config playbackConfig(MainActivity a, Cms.Site site) {
        return site != null && site.ownerConfig != null ? site.ownerConfig : a.config;
    }

    static void resolveWebPage(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, String prefix) {
        String address = ExternalParserResolver.buildWebParserUrl(prefix, ep.url);
        if (!Cms.isHttp(address)) {
            a.changingMiniEpisode = false;
            clearPlaybackLoading(a);
            failInPlaceSwitch(a, "解析页面地址不受支持。");
            return;
        }
        final int ticket = a.generation;
        final int serial = a.playbackResolveSerial;
        stopWeb(a);
        try {
            Cms.Config cfg = playbackConfig(a, s);
            List<Cms.SniffRule> sniffRules =
                    cfg != null ? cfg.rules : java.util.Collections.emptyList();
            List<String> adHosts = cfg != null ? cfg.ads : java.util.Collections.emptyList();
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
                                            || ("live".equals(s.key)
                                                    && !LiveController.ownsLiveAttempt(a, ep)))
                                        return;
                                    a.webResolver = null;
                                    clearPlaybackLoading(a);
                                    Cms.Episode resolved = new Cms.Episode();
                                    resolved.name = ep.name;
                                    resolved.url = url;
                                    resolved.headers.putAll(headers);
                                    resolved.media = ep.media;
                                    openPlayer(a, s, v, resolved);
                                }

                                public void failed(String reason) {
                                    if (ticket == a.generation
                                            && serial == a.playbackResolveSerial
                                            && (!"live".equals(s.key)
                                                    || LiveController.ownsLiveAttempt(a, ep))) {
                                        a.changingMiniEpisode = false;
                                        clearPlaybackLoading(a);
                                        stopWeb(a);
                                        failInPlaceSwitch(a, reason);
                                    }
                                }
                            });
            if (a.webResolver.view() != null) {
                ViewGroup host = a.playbackLoading != null ? a.playbackLoading : a.root;
                if (host != null) {
                    host.addView(a.webResolver.view(), new FrameLayout.LayoutParams(1, 1));
                }
            }
        } catch (Exception error) {
            AppLog.w("PlaybackController", "WebResolver init failed", error);
            a.changingMiniEpisode = false;
            clearPlaybackLoading(a);
            failInPlaceSwitch(a, "这台设备无法打开网页播放组件。");
        }
    }

    static void failInPlaceSwitch(MainActivity a, String message) {
        failInPlaceSwitchQuiet(a, message);
        a.toast(message);
    }

    static void failInPlaceSwitchQuiet(MainActivity a, String message) {
        if (a.playerChrome != null) a.playerChrome.setLoading(false);
        if (a.current != null && a.current.player) {
            if (a.playStatus != null) a.playStatus.setText(message);
            showControls(a, true);
        } else if (a.inlinePlayer != null) {
            a.inlinePlayer.showResolveFailure(message);
        } else if (a.current != null && a.current.directWatch) {
            MobileDetailScreen.watchResolveFailed(a, message);
        }
    }

    static boolean tryHistoryCrossSourceFailover(
            MainActivity a, Cms.Site failedSite, int currentPositionMs, String reason) {
        if (a == null
                || failedSite == null
                || "live".equals(failedSite.key)
                || a.historyFallbackInFlight) {
            return false;
        }
        if (CatalogScreen.retryHistoryStartup(a, failedSite)) return true;
        WatchHistory.Entry bm = a.historyFallbackBookmark;
        if (bm == null || bm.title == null || bm.title.trim().isEmpty()) {
            return false;
        }
        if (a.activeEpisode == null
                || a.activeLine == null
                || !HistoryResumeMatcher.matchesBookmarkSelection(
                        a.activeLine,
                        a.activeEpisode,
                        a.activeLine.episodes.indexOf(a.activeEpisode),
                        bm)) {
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

    static CrossSourceHistoryMerger.EpisodeResumeMatch lookupSavedBookmarkResult(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        if (a == null
                || s == null
                || s.key == null
                || "live".equals(s.key)
                || v == null
                || v.id == null
                || ep == null) {
            return null;
        }
        // V2 position (including complete or no proven match) is resolved by ViewingLibrary.resume.
        if (ViewingLibrary.identityReady(a, s.key)) return null;
        int epIdx = line != null ? line.episodes.indexOf(ep) : -1;
        boolean merge = CrossSourceHistoryMerger.isEnabled(a);
        if (!merge) {
            String key = s.key + "\n" + v.id;
            for (WatchHistory.Entry e : a.watchHistory()) {
                if (e == null || !key.equals(e.key())) continue;
                int pos = HistoryResumeMatcher.resolveResumePositionMs(line, ep, epIdx, e);
                if (pos > 0) {
                    return new CrossSourceHistoryMerger.EpisodeResumeMatch(
                            e, pos, false, CrossSourceHistoryMerger.MATCH_NONE);
                }
            }
            return null;
        }
        String tmdbKey = MobileDetailScreen.activeTmdbKeyForVideo(s, v);
        if (tmdbKey.isEmpty()) {
            tmdbKey = CrossSourceHistoryMerger.resolveTmdbKey(a, s, v, 0, true);
        }
        String doubanId =
                CrossSourceHistoryMerger.resolveDoubanId(
                        a, s, v, MobileDetailScreen.activeDoubanIdForVideo(s, v));
        String year = MobileDetailScreen.activeMediaYearForVideo(s, v);
        if (year.isEmpty()) year = WatchHistory.sanitizeMediaYear(v.year);
        return CrossSourceHistoryMerger.findBestBookmarkForEpisode(
                a.watchHistory(), s, v, line, ep, epIdx, tmdbKey, doubanId, year, true);
    }

    static WatchHistory.Entry lookupSavedBookmark(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        CrossSourceHistoryMerger.EpisodeResumeMatch match =
                lookupSavedBookmarkResult(a, s, v, line, ep);
        return match != null ? match.bookmark : null;
    }

    static Cms.Site findPushSite(MainActivity a) {
        return findPushSite(a, null);
    }

    static Cms.Site findPushSite(MainActivity a, Cms.Site contextSite) {
        if (a == null) return null;
        if (a.config != null && a.config.sites != null) {
            for (Cms.Site site : a.config.sites) {
                if (site != null
                        && site.api != null
                        && site.api.toLowerCase(Locale.ROOT).contains("push")
                        && a.available(site)) {
                    return site;
                }
            }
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
            for (Cms.Site raw : contextSite.ownerConfig.sites) {
                if (raw == null
                        || raw.api == null
                        || !raw.api.toLowerCase(Locale.ROOT).contains("push")
                        || !SourceController.available(a, contextSite.ownerConfig, raw)) {
                    continue;
                }
                Cms.Site cloned =
                        MobileSearchPage.cloneDepotSite(raw, depotIdx, "", contextSite.ownerConfig);
                if (SourceController.available(a, a.config, cloned)) {
                    return cloned;
                }
            }
        }
        return null;
    }

    private static boolean looksLikeNetdiskLine(Cms.Site s, Cms.Line line, String url) {
        return !detectNetdiskDriveFromLine(s, line, url).isEmpty()
                || NetdiskStore.isExtendedNetdiskLine(line);
    }

    static Cms.Episode findMatchingEpisode(Cms.Line targetLine, Cms.Line fromLine, Cms.Episode ep) {
        return PlaybackLineSelection.sibling(targetLine, fromLine, ep);
    }

    static Cms.Episode matchUcShareFile(Cms.Line targetLine, JSONObject selected) {
        if (targetLine == null
                || selected == null
                || !"uc".equals(NetdiskStore.detectDriveKeyFromLineName(targetLine.rawName())))
            return null;
        String fid = selected.optString("fid"), share = selected.optString("sId");
        if (selected.isNull("fid")
                || selected.isNull("sId")
                || fid.trim().isEmpty()
                || share.trim().isEmpty()) return null;
        for (Cms.Episode candidate : targetLine.episodes) {
            if (candidate == null || candidate.url == null || !candidate.url.startsWith("{"))
                continue;
            try {
                JSONObject file = new JSONObject(candidate.url);
                if (fid.equals(file.optString("fid")) && share.equals(file.optString("sId")))
                    return candidate;
            } catch (org.json.JSONException ignored) {
            }
        }
        return null;
    }

    static String ucSharePage(Cms.Site site, Cms.Line line, Cms.Episode episode) {
        if (site == null
                || !"csp_WoGGGuard".equalsIgnoreCase(site.api)
                || line == null
                || !"uc".equals(NetdiskStore.detectDriveKeyFromLineName(line.rawName()))
                || episode == null
                || episode.url == null) return "";
        try {
            String shareId = new JSONObject(episode.url).optString("sId");
            return shareId.matches("[A-Za-z0-9_-]{6,80}") ? "https://drive.uc.cn/s/" + shareId : "";
        } catch (org.json.JSONException ignored) {
            return "";
        }
    }

    static void openUcSharePage(MainActivity a, String page) {
        try {
            a.startActivity(
                    new android.content.Intent(
                            android.content.Intent.ACTION_VIEW, Uri.parse(page)));
        } catch (android.content.ActivityNotFoundException unavailable) {
            a.toast("请安装可打开 UC 官方分享的浏览器");
        }
    }

    static void resolvePlayer(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        MediaOptions.carryLineState(null, ep);
        resolveWithinRequest(a, s, v, line, ep);
    }

    static void resolveWithinRequest(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        // A fullscreen automatic hop bypasses changeEpisode. Retire the outgoing session
        // before changing its line identity, including when the next resolver stalls or fails.
        if (a.player != null
                && a.current != null
                && a.current.player
                && a.inlinePlayer == null
                && !a.miniMode
                && !a.isLive()
                && !a.isCast()
                && !"live".equals(s.key)
                && (a.activeLine != line || a.activeEpisode != ep)) {
            prepareInPlaceSwitch(a, line, ep);
        }
        if (a.historyRecovery != null && !a.historyRecovery.followLine(s.key, v, line, ep)) {
            if (a.historyRecovery.startupDeadline != null)
                a.ui.removeCallbacks(a.historyRecovery.startupDeadline);
            a.historyRecovery = null;
            a.historyFallbackBookmark = null;
            a.historyFallbackInFlight = false;
        }
        if (a.historyRecovery != null) a.historyRecovery.tag(ep);
        MobileOriginCredits.remember(a, s, v);
        MobileFloatingMiniPlayer.closeIfActive(a, true);
        if (s != null
                && MobileDownloads.DOWNLOAD_SITE_KEY.equals(s.key)
                && ep != null
                && ep.url != null
                && ep.url.startsWith("file:")) {
            a.activeLine = line;
            a.activeEpisode = ep;
            if (a.current != null && a.current.player) {
                playerPage(a, s, v, ep);
            } else {
                MainActivity.Screen screen = new MainActivity.Screen(() -> a.playerPage(s, v, ep));
                screen.player = true;
                a.open(screen, true);
            }
            return;
        }
        if (!s.supported() && a.playbackLoading != null) return;
        final int choice = ++a.biliAuthRequest;
        if (BiliPlayback.matches(s, line, ep)
                && !(a.biliGuestGeneration == a.generation && a.biliGuestLine.get() == line)) {
            a.activeLine = line;
            a.activeEpisode = ep;
            final int page = a.generation;
            final MobileInlinePlayer inline = a.inlinePlayer;
            final boolean wasHistoryFallback = a.historyFallbackInFlight;
            a.worker.execute(
                    () -> {
                        boolean configured = AccountPanel.isDriveLoggedIn(a, "bili");
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || a.generation != page
                                            || choice != a.biliAuthRequest
                                            || a.activeLine != line
                                            || a.activeEpisode != ep
                                            || a.inlinePlayer != inline) return;
                                    if (configured) {
                                        boolean prevFb = a.historyFallbackInFlight;
                                        if (wasHistoryFallback) a.historyFallbackInFlight = true;
                                        try {
                                            resolveSelectedEpisode(a, s, v, line, ep);
                                        } finally {
                                            a.historyFallbackInFlight = prevFb;
                                        }
                                    } else {
                                        offerBiliPlayback(a, s, v, line, ep, false);
                                    }
                                });
                    });
            return;
        }
        resolveSelectedEpisode(a, s, v, line, ep);
    }

    private static void offerBiliPlayback(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode ep,
            boolean denied) {
        final int page = a.generation;
        final MobileInlinePlayer inline = a.inlinePlayer;
        final int choice = a.biliAuthRequest;
        if (inline != null) inline.showAccountWaiting();
        Runnable resume =
                () -> {
                    if (a.isFinishing()
                            || a.generation != page
                            || choice != a.biliAuthRequest
                            || a.activeLine != line
                            || a.activeEpisode != ep
                            || a.inlinePlayer != inline) return;
                    resolveSelectedEpisode(a, site, video, line, ep);
                };
        Runnable guest =
                () -> {
                    a.biliGuestGeneration = page;
                    a.biliGuestLine = new java.lang.ref.WeakReference<>(line);
                    resume.run();
                };
        BiliPlayback.offer(
                a,
                site,
                ep,
                denied,
                resume,
                guest,
                () -> {
                    if (a.generation == page
                            && a.activeLine == line
                            && a.activeEpisode == ep
                            && inline != null
                            && a.inlinePlayer == inline) inline.showResolveFailure("可以重试本集或选择其他线路");
                });
    }

    private static void resolveSelectedEpisode(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        if (a.miniMode) {
            a.changingMiniEpisode = true;
            showEpisodeDetails(a, s, v);
        }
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
            CrossSourceHistoryMerger.EpisodeResumeMatch savedMatch =
                    lookupSavedBookmarkResult(a, s, v, line, ep);
            if (savedMatch != null && savedMatch.resumePositionMs > 0) {
                a.resumeAt = savedMatch.resumePositionMs;
                if (savedMatch.fromCrossSource && savedMatch.resumePositionMs >= 5000) {
                    a.toast("已同步跨源进度 · 从 " + formatTime(savedMatch.resumePositionMs) + " 继续");
                }
            }
        }
        if (s.supported()) {
            a.mobileDanmu.warm(s, v, line, ep, Math.max(0, a.resumeAt));
            String rewrittenEpUrl = LocalProxy.rewrite(ep.url);
            String cleanPath =
                    rewrittenEpUrl == null
                            ? ""
                            : rewrittenEpUrl.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
            boolean declaredParser =
                    ExternalParserResolver.declaredParserLine(
                            playbackConfig(a, s), line != null ? line.rawName() : "");
            boolean looksLikeWebPage =
                    cleanPath.endsWith(".html")
                            || cleanPath.endsWith(".htm")
                            || cleanPath.endsWith(".shtml")
                            || cleanPath.contains("/share/")
                            || ExternalParserResolver.isKnownVipPageUrl(rewrittenEpUrl)
                            || declaredParser;
            if (Cms.isDirectStreamUrl(rewrittenEpUrl)
                    || (!s.requiresParser && Cms.isMedia(rewrittenEpUrl) && !looksLikeWebPage)) {
                openPlayer(a, s, v, ep);
                return;
            }
            if (!declaredParser
                    && !BiliPlayback.matches(s, line, ep)
                    && v != null
                    && v.lines != null) {
                for (Cms.Line sibling : MobileLineJournal.ranked(a, s, v, line, ep, v.lines)) {
                    if (sibling == line
                            || PlaybackLineSelection.tried(ep, line)
                                    .contains(PlaybackLineSelection.lineKey(sibling))) continue;
                    Cms.Episode match = findMatchingEpisode(sibling, line, ep);
                    if (match != null
                            && Cms.isDirectStreamUrl(LocalProxy.rewrite(match.url))
                            && MobileVodRecovery.allowLineChange(a, s)
                            && MobileVodRecovery.budget(ep, 0, true)) {
                        MediaOptions.carryLineState(ep, match);
                        PlaybackLineSelection.markHop(ep, line, match);
                        if (a.historyRecovery != null
                                && !a.historyRecovery.followLine(s.key, v, sibling, match))
                            continue;
                        a.activeLine = sibling;
                        a.activeEpisode = match;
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
        if (SourceController.isConfigOrNetdiskSite(s)) {
            PluginDialogStyler.allowInteractivePluginUi();
            PluginDialogStyler.watch(a);
        }
        final int serial = a.playbackResolveSerial, ticket = a.generation;
        final String resolveNetwork = MobileLineJournal.network(a);
        final boolean explicitUserLineChoice =
                !a.historyFallbackInFlight
                        && MobileDetailScreen.wasLineExplicitlyChosenByUser(a, line);
        Future<?> request =
                RequestScope.submit(
                        PLAYER_RESOLVE,
                        () -> {
                            try {
                                Cms.Site targetSite = s;
                                Cms.Line chosenLine = line;
                                Cms.Episode chosenEp = ep;
                                String targetFlag = line != null ? line.rawName() : "";
                                String targetId = ep.url != null ? ep.url : "";
                                if (targetId.regionMatches(true, 0, "push://", 0, 7)) {
                                    Cms.Site pushSite = findPushSite(a, s);
                                    if (pushSite != null) {
                                        targetSite = pushSite;
                                        String pushTarget = targetId.substring(7);
                                        Cms.Listing pushList =
                                                Cms.listing(
                                                        SourceController.engineForPlayback(
                                                                        a, pushSite)
                                                                .detail(pushTarget));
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
                                try {
                                    result =
                                            new JSONObject(
                                                    SourceController.engineForPlayback(
                                                                    a, targetSite)
                                                            .player(targetFlag, targetId));
                                    resolvedCandidate =
                                            MediaOptions.episode(targetSite, chosenEp, result);
                                    if (resolvedCandidate.url.regionMatches(
                                            true, 0, "push://", 0, 7)) {
                                        Cms.Site pushSite = findPushSite(a, targetSite);
                                        if (pushSite != null) {
                                            String pushTarget = resolvedCandidate.url.substring(7);
                                            Cms.Listing pushList =
                                                    Cms.listing(
                                                            SourceController.engineForPlayback(
                                                                            a, pushSite)
                                                                    .detail(pushTarget));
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
                                                JSONObject pushRes =
                                                        new JSONObject(
                                                                SourceController.engineForPlayback(
                                                                                a, pushSite)
                                                                        .player(
                                                                                pLine.name,
                                                                                pLine.episodes.get(
                                                                                                0)
                                                                                        .url));
                                                resolvedCandidate =
                                                        MediaOptions.episode(
                                                                pushSite, chosenEp, pushRes);
                                                result = pushRes;
                                            }
                                        }
                                    }
                                } catch (Exception e) {
                                    primaryError = e;
                                }

                                boolean primaryPlayable =
                                        resolvedCandidate != null
                                                && resolvedCandidate.url != null
                                                && !resolvedCandidate.url.trim().isEmpty()
                                                && (Cms.isMedia(resolvedCandidate.url.trim())
                                                        || resolvedCandidate
                                                                .url
                                                                .trim()
                                                                .startsWith("magnet:?")
                                                        || (result != null
                                                                && (result.optInt("parse", 0) != 0
                                                                        || result.optInt("jx", 0)
                                                                                != 0)));
                                JSONObject ucFile = null;
                                if (result != null
                                        && result.optBoolean("ucSharePlaceholder")
                                        && s == targetSite
                                        && line != null
                                        && "csp_WoGGGuard".equalsIgnoreCase(s.api)
                                        && "uc"
                                                .equals(
                                                        NetdiskStore.detectDriveKeyFromLineName(
                                                                line.rawName()))) {
                                    try {
                                        ucFile = new JSONObject(targetId);
                                    } catch (org.json.JSONException ignored) {
                                    }
                                }
                                if (!primaryPlayable
                                        && MobileVodRecovery.allowLineChange(a, s)
                                        && v != null
                                        && v.lines != null
                                        && v.lines.size() > 1
                                        && !BiliPlayback.authError(
                                                s, line, ep, pluginMessage(result))
                                        && !(result != null
                                                && result.optInt("code", 0) == -101
                                                && BiliPlayback.matches(s, line, ep))
                                        && !(primaryError != null
                                                && BiliPlayback.authError(
                                                        s, line, ep, primaryError.getMessage()))
                                        && (ucFile != null
                                                || !looksLikeNetdiskLine(s, line, targetId)
                                                || canFailoverUnconfiguredNetdiskLine(
                                                        a,
                                                        s,
                                                        line,
                                                        targetId,
                                                        explicitUserLineChoice))) {
                                    java.util.Set<String> triedLines =
                                            PlaybackLineSelection.tried(ep, line);
                                    int hops =
                                            ep.media == null
                                                    ? 0
                                                    : ep.media.optInt("_lineHopCount", 0);
                                    for (Cms.Line altLine :
                                            MobileLineJournal.ranked(a, s, v, line, ep, v.lines)) {
                                        if (hops >= 3) break;
                                        String routeKey = PlaybackLineSelection.lineKey(altLine);
                                        if (routeKey.isEmpty() || triedLines.contains(routeKey))
                                            continue;
                                        if (altLine == null
                                                || altLine == line
                                                || altLine.episodes.isEmpty()) {
                                            continue;
                                        }
                                        Cms.Episode altEp =
                                                ucFile == null
                                                        ? findMatchingEpisode(altLine, line, ep)
                                                        : matchUcShareFile(altLine, ucFile);
                                        if (altEp == null || altEp.url == null) continue;
                                        if (ucFile == null
                                                && looksLikeNetdiskLine(s, altLine, altEp.url)
                                                && !isConfiguredNetdiskAltLine(
                                                        a, s, altLine, altEp.url)) continue;
                                        try {
                                            hops++;
                                            triedLines.add(routeKey);
                                            JSONObject altRes =
                                                    new JSONObject(
                                                            SourceController.engineForPlayback(a, s)
                                                                    .player(
                                                                            altLine.rawName(),
                                                                            altEp.url));
                                            Cms.Episode altResolved =
                                                    MediaOptions.episode(s, altEp, altRes);
                                            String altUrl =
                                                    altResolved.url == null
                                                            ? ""
                                                            : altResolved.url.trim();
                                            if (!altUrl.isEmpty()
                                                    && (Cms.isMedia(altUrl)
                                                            || altUrl.startsWith("magnet:?")
                                                            || altRes.optInt("parse", 0) != 0
                                                            || altRes.optInt("jx", 0) != 0)) {
                                                MediaOptions.carryLineState(ep, altResolved);
                                                altResolved.media.put("_lineHopCount", hops);
                                                altResolved.media.put(
                                                        "_triedLines", new JSONArray(triedLines));
                                                result = altRes;
                                                resolvedCandidate = altResolved;
                                                chosenLine = altLine;
                                                chosenEp = altEp;
                                                primaryError = null;
                                                break;
                                            }
                                        } catch (Exception ignored) {
                                        }
                                    }
                                }
                                if (primaryError != null && resolvedCandidate == null) {
                                    throw primaryError;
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
                                                                MobileEmbyLibrary.PREFIX))
                                                    try {
                                                        MobileEmbyAccounts.open(a, s.api)
                                                                .track(unused)
                                                                .stop(0);
                                                    } catch (Exception ignored) {
                                                    }
                                                return;
                                            }
                                            try {
                                                if (switchedLine) {
                                                    if (ep != null
                                                            && !looksLikeNetdiskLine(
                                                                    s, line, ep.url)) {
                                                        MobileLineJournal.unresolved(
                                                                a, s, v, line, ep, resolveNetwork);
                                                    }
                                                    MediaOptions.carryLineState(resolved, finalEp);
                                                    if (a.historyRecovery != null
                                                            && !a.historyRecovery.followLine(
                                                                    s.key, v, finalLine, finalEp)) {
                                                        clearPlaybackLoading(a);
                                                        if (!CatalogScreen.retryHistoryStartup(
                                                                a, s))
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
                                                String authMessage = pluginMessage(finalResult);
                                                if (BiliPlayback.authError(
                                                                s, finalLine, finalEp, authMessage)
                                                        || (finalResult.optInt("code", 0) == -101
                                                                && BiliPlayback.matches(
                                                                        s, finalLine, finalEp))) {
                                                    clearPlaybackLoading(a);
                                                    a.changingMiniEpisode = false;
                                                    offerBiliPlayback(
                                                            a, s, v, finalLine, finalEp, true);
                                                    return;
                                                }
                                                String spiderMsg =
                                                        MediaOptions.playerMessage(finalResult);
                                                if (url.isEmpty()
                                                        && finalEp.url != null
                                                        && spiderMsg.isEmpty()) {
                                                    String fallbackEpUrl =
                                                            LocalProxy.rewrite(finalEp.url.trim());
                                                    if (Cms.isMedia(fallbackEpUrl)
                                                            || fallbackEpUrl.startsWith(
                                                                    "magnet:?")) {
                                                        url = fallbackEpUrl;
                                                        resolved.url = fallbackEpUrl;
                                                    }
                                                }
                                                int parseFlag = finalResult.optInt("parse", 0);
                                                int jxFlag = finalResult.optInt("jx", 0);
                                                Cms.Config sourceConfig = playbackConfig(a, s);
                                                if (ExternalParserResolver.inferMissingParserFlag(
                                                        finalResult,
                                                        url,
                                                        sourceConfig,
                                                        finalLine != null
                                                                ? finalLine.rawName()
                                                                : "")) {
                                                    parseFlag = 1;
                                                }
                                                if (!url.isEmpty()
                                                        && (parseFlag != 0 || jxFlag != 0)) {
                                                    String playPrefix =
                                                            Cms.optSafeString(
                                                                            finalResult,
                                                                            "playUrl",
                                                                            s.playUrl == null
                                                                                    ? ""
                                                                                    : s.playUrl)
                                                                    .trim();
                                                    List<Cms.Parse> cfgParses =
                                                            sourceConfig != null
                                                                    ? sourceConfig.parses
                                                                    : java.util.Collections
                                                                            .<Cms.Parse>emptyList();
                                                    boolean needsJsonParser =
                                                            ExternalParserResolver
                                                                    .shouldRouteThroughExternalParsers(
                                                                            parseFlag,
                                                                            jxFlag,
                                                                            playPrefix,
                                                                            resolved.url,
                                                                            cfgParses);
                                                    if (needsJsonParser) {
                                                        clearPlaybackLoading(a);
                                                        resolveCmsWithParser(
                                                                a, s, v, resolved, playPrefix);
                                                        return;
                                                    }
                                                    resolveWebPage(a, s, v, resolved, playPrefix);
                                                    return;
                                                }
                                                clearPlaybackLoading(a);
                                                if (url.isEmpty()) {
                                                    a.changingMiniEpisode = false;
                                                    if (SourceController.isConfigOrNetdiskSite(s)) {
                                                        String rawPlayJson = finalResult.toString();
                                                        if (ConfigActionDialog.tryShowFromPayload(
                                                                a, s, rawPlayJson, 0)) {
                                                            failInPlaceSwitchQuiet(
                                                                    a, "请在弹窗中完成配置后重试");
                                                            return;
                                                        }
                                                        String cfgMsg =
                                                                Cms.optSafeString(
                                                                                finalResult,
                                                                                "msg",
                                                                                Cms.optSafeString(
                                                                                        finalResult,
                                                                                        "message",
                                                                                        ""))
                                                                        .trim();
                                                        if (!cfgMsg.isEmpty()
                                                                && !SourceController
                                                                        .isInternalActionCode(
                                                                                cfgMsg,
                                                                                finalEp.url)) {
                                                            failInPlaceSwitchQuiet(a, cfgMsg);
                                                            a.notice(cfgMsg);
                                                        } else {
                                                            failInPlaceSwitchQuiet(
                                                                    a, "当前操作已完成，如需播放请重新点击");
                                                        }
                                                        if (!a.privateMode) {
                                                            NetdiskCookieSync.syncAllSourcesAsync(
                                                                    a, false, null);
                                                        }
                                                        SourceController
                                                                .refreshCurrentConfigCategory(a, s);
                                                        return;
                                                    }
                                                    if (finalResult.optBoolean(
                                                            "ucSharePlaceholder")) {
                                                        String message =
                                                                finalResult.optString("msg");
                                                        String page =
                                                                ucSharePage(s, finalLine, finalEp);
                                                        failInPlaceSwitch(a, message);
                                                        if (!page.isEmpty() && !a.privateMode) {
                                                            if (a.inlinePlayer != null
                                                                    && (a.current == null
                                                                            || !a.current.player)) {
                                                                a.inlinePlayer.offerUcSharePage(
                                                                        page);
                                                            } else {
                                                                MobileBottomSheet.showConfirm(
                                                                        a,
                                                                        "UC 分享暂时无法直接播放",
                                                                        message,
                                                                        "查看 UC 官方分享",
                                                                        false,
                                                                        () ->
                                                                                openUcSharePage(
                                                                                        a, page));
                                                            }
                                                        }
                                                        return;
                                                    }
                                                    if (!looksLikeNetdiskLine(
                                                            s, finalLine, finalEp.url)) {
                                                        MobileLineJournal.unresolved(
                                                                a,
                                                                s,
                                                                v,
                                                                finalLine,
                                                                finalEp,
                                                                resolveNetwork);
                                                    }
                                                    if (tryHistoryCrossSourceFailover(
                                                            a, s, a.resumeAt, "原片源未返回有效播放地址")) {
                                                        return;
                                                    }
                                                    if (looksLikeNetdiskLine(
                                                            s, finalLine, finalEp.url)) {
                                                        logNetdiskResolve(s, finalResult, "empty");
                                                        offerPlayerNetdiskQrRetry(
                                                                a,
                                                                s,
                                                                v,
                                                                finalLine,
                                                                finalEp,
                                                                finalResult,
                                                                spiderMsg.isEmpty()
                                                                        ? "该网盘线路需要扫码授权，扫码完成后将自动同步配置中心并继续当前线路播放。"
                                                                        : spiderMsg);
                                                    } else if (!spiderMsg.isEmpty()) {
                                                        failInPlaceSwitch(a, spiderMsg);
                                                    } else {
                                                        failInPlaceSwitch(
                                                                a, "当前线路未返回有效播放地址，请点击右上角 ⇄ 切换其他线路");
                                                    }
                                                    return;
                                                }
                                                if (!Cms.isMedia(url)
                                                        && !url.startsWith("magnet:?")) {
                                                    a.changingMiniEpisode = false;
                                                    if (looksLikeNetdiskLine(s, finalLine, url)) {
                                                        logNetdiskResolve(
                                                                s, finalResult, "unsupported");
                                                        offerPlayerNetdiskQrRetry(
                                                                a,
                                                                s,
                                                                v,
                                                                finalLine,
                                                                finalEp,
                                                                finalResult,
                                                                "该网盘线路需要扫码授权，扫码完成后将自动同步配置中心并继续播放。");
                                                    } else {
                                                        failInPlaceSwitch(
                                                                a,
                                                                url.contains("://")
                                                                        ? "来源返回的播放协议暂不支持，请切换其他线路"
                                                                        : "未取得可播放的地址，请重试或切换线路");
                                                    }
                                                    return;
                                                }
                                                openPlayer(a, s, v, resolved);
                                            } catch (Exception error) {
                                                AppLog.w(
                                                        "PlaybackController",
                                                        "parse player response failed",
                                                        error);
                                                a.changingMiniEpisode = false;
                                                clearPlaybackLoading(a);
                                                failInPlaceSwitch(a, "解析失败：播放信息无法读取，请重试");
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
                                            if (BiliPlayback.authError(
                                                    s, line, ep, error.getMessage())) {
                                                offerBiliPlayback(a, s, v, line, ep, true);
                                                return;
                                            }
                                            if (ep != null
                                                    && !looksLikeNetdiskLine(s, line, ep.url)
                                                    && !SourceController.isConfigOrNetdiskSite(s)
                                                    && !(error
                                                            instanceof
                                                            java.util.concurrent
                                                                    .CancellationException)
                                                    && !(error instanceof InterruptedException)) {
                                                MobileLineJournal.unresolved(
                                                        a, s, v, line, ep, resolveNetwork);
                                            }
                                            if (tryHistoryCrossSourceFailover(
                                                    a, s, a.resumeAt, "原片源解析失败")) {
                                                return;
                                            }
                                            String rawEpUrl =
                                                    ep != null && ep.url != null ? ep.url : "";
                                            if (looksLikeNetdiskLine(s, line, rawEpUrl)
                                                    && !isConfiguredNetdiskAltLine(
                                                            a, s, line, rawEpUrl)) {
                                                offerPlayerNetdiskQrRetry(
                                                        a,
                                                        s,
                                                        v,
                                                        line,
                                                        ep,
                                                        new JSONObject(),
                                                        "该网盘线路需要登录授权，登录完成后将自动同步并继续播放。");
                                                return;
                                            }
                                            failInPlaceSwitch(
                                                    a,
                                                    SourceController.stageMessage("解析失败", error));
                                        });
                            }
                        });
        a.playbackResolveRequest = request;
        a.pageRequests.add(request);
    }

    private static String pluginMessage(JSONObject result) {
        if (result == null) return "";
        return result.optString("msg")
                + " "
                + result.optString("message")
                + " "
                + result.optString("tip");
    }

    private static void logNetdiskResolve(Cms.Site site, JSONObject result, String stage) {
        String api =
                site != null && site.api != null && site.api.matches("csp_[A-Za-z0-9_]{1,72}")
                        ? site.api
                        : "other";
        String message = pluginMessage(result).toLowerCase(java.util.Locale.ROOT);
        AppLog.i(
                "CloudPlayback",
                "adapter="
                        + api
                        + " result="
                        + stage
                        + " code="
                        + result.optInt("code", 0)
                        + " status="
                        + result.optInt("status", 0)
                        + " urlField="
                        + result.has("url")
                        + " message="
                        + !message.trim().isEmpty()
                        + " auth="
                        + (message.contains("扫码")
                                || message.contains("登录")
                                || message.contains("cookie")
                                || message.contains("unauthorized"))
                        + " missing="
                        + (message.contains("失效")
                                || message.contains("不存在")
                                || message.contains("删除")));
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

    private static boolean canFailoverUnconfiguredNetdiskLine(
            MainActivity a, Cms.Site s, Cms.Line line, String url, boolean explicitUserLineChoice) {
        if (a == null || s == null || s.isNetdiskSite()) return false;
        if (explicitUserLineChoice) return false;
        String drive = detectNetdiskDriveFromLine(s, line, url);
        if (drive.isEmpty()) return true;
        try {
            return !AccountPanel.isDriveLoggedIn(a, drive);
        } catch (Throwable ignored) {
            return !NetdiskStore.isLoggedIn(a, drive);
        }
    }

    static boolean canAutoHopToLine(
            MainActivity a, Cms.Site s, Cms.Line candLine, Cms.Episode candEp) {
        if (candLine == null || candEp == null) return false;
        String u = candEp.url == null ? "" : candEp.url;
        if (!looksLikeNetdiskLine(s, candLine, u)) return true;
        return isConfiguredNetdiskAltLine(a, s, candLine, u);
    }

    private static boolean isConfiguredNetdiskAltLine(
            MainActivity a, Cms.Site s, Cms.Line altLine, String altUrl) {
        if (a == null) return false;
        String drive = detectNetdiskDriveFromLine(s, altLine, altUrl);
        if (drive.isEmpty()) return false;
        try {
            return AccountPanel.isDriveLoggedIn(a, drive);
        } catch (Throwable ignored) {
            return NetdiskStore.isLoggedIn(a, drive);
        }
    }

    static boolean isExplicitDirectLineLabel(Cms.Line line) {
        if (line == null) return false;
        String raw =
                ((line.name == null ? "" : line.name) + " " + line.rawName())
                        .toLowerCase(java.util.Locale.ROOT);
        return raw.contains("直连")
                || raw.contains("秒播")
                || raw.contains("在线")
                || raw.contains("切片")
                || raw.contains("m3u8")
                || raw.contains("hls");
    }

    static String detectNetdiskDriveFromLine(Cms.Site s, Cms.Line line, String url) {
        String provider = NetdiskStore.detectDriveKeyFromEpisodeUrl(url);
        if (provider.isEmpty() && url != null && url.startsWith("push://"))
            provider = NetdiskStore.detectDriveKeyFromEpisodeUrl(url.substring(7));
        if (!provider.isEmpty()) return provider;
        if (NetdiskStore.hasExplicitDirectMediaUrl(line)) return "";
        if (NetdiskStore.isExtendedNetdiskLine(line)) {
            return NetdiskStore.detectExtendedLineDriveKey(line);
        }
        provider = NetdiskStore.detectLineDriveKey(line);
        if (!provider.isEmpty() || s == null) return provider;
        if (isExplicitDirectLineLabel(line)) return "";
        if (s.isNetdiskSite() || Cms.Site.looksLikeNetdiskShareId(url)) {
            return NetdiskStore.detectDriveKeyFromLineName(s.name);
        }
        return "";
    }

    static boolean netdiskLoginRequired(JSONObject result) {
        if (result == null) return false;
        String message = pluginMessage(result).toLowerCase(java.util.Locale.ROOT);
        return result.optInt("code") == 401
                || result.optInt("status") == 401
                || message.contains("未登录")
                || message.contains("请登录")
                || message.contains("重新登录")
                || message.contains("登录已过期")
                || message.contains("扫码授权")
                || message.contains("unauthorized")
                || message.contains("login required");
    }

    static String netdiskSourceFailure(JSONObject result, String drive) {
        String message = "";
        for (String field : new String[] {"msg", "message", "tip"}) {
            if (result != null && !result.isNull(field) && result.opt(field) instanceof String) {
                message = result.optString(field).trim();
                if (!message.isEmpty()) break;
            }
        }
        String prefix = NetdiskStore.displayName(drive) + "线路";
        if (message.isEmpty()) return prefix + "未返回可播放地址，请重试或切换线路";
        message =
                AppLog.sanitize(message)
                        .replaceAll("(?i)https?://\\S+", "…")
                        .replaceAll("[A-Za-z0-9_+/%=-]{20,}", "…")
                        .replaceAll("\\p{Cntrl}", " ")
                        .trim();
        return prefix + "提示：" + message.substring(0, Math.min(message.length(), 120));
    }

    private static void offerPlayerNetdiskQrRetry(
            final MainActivity a,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Line line,
            final Cms.Episode ep,
            final JSONObject result,
            final String reason) {
        if (a == null || a.isFinishing()) return;
        if (a.isTvDevice()) {
            failInPlaceSwitch(a, reason);
            return;
        }
        final String drive = detectNetdiskDriveFromLine(s, line, ep != null ? ep.url : "");
        if (drive.isEmpty()) {
            failInPlaceSwitch(a, "未能识别该线路所属网盘，请在云盘中心检查来源账号。");
            return;
        }
        boolean driveLogged = false;
        try {
            driveLogged = AccountPanel.isDriveLoggedIn(a, drive);
        } catch (Throwable ignored) {
            driveLogged = NetdiskStore.isLoggedIn(a, drive);
        }
        if (MobileWebsiteDriveAccess.managed(a, drive)) {
            if (MobileWebsiteDriveAccess.allowed(a, s, drive)) {
                failInPlaceSwitch(a, "网盘线路不可用，请检查网站凭证和插件兼容性");
            } else {
                failInPlaceSwitchQuiet(a, "网站网盘凭证需单独授权给第三方线路");
                MobileWebsiteDriveAccess.chooseSite(a, drive);
            }
            return;
        }
        if (driveLogged) {
            String scope = NetdiskCookieSync.siteScope(playbackConfig(a, s), s);
            if (!netdiskLoginRequired(result)
                    && (NetdiskCookieSync.authorizedSiteAccounts(a, scope).containsKey(drive)
                            || !NetdiskStore.DEFAULT_ORDER.contains(drive))) {
                failInPlaceSwitch(a, netdiskSourceFailure(result, drive));
                return;
            }
            failInPlaceSwitchQuiet(a, NetdiskStore.displayName(drive) + "线路需同步凭据后重试");
            int generation = a.generation;
            MobileBottomSheet.showConfirm(
                    a,
                    NetdiskStore.displayName(drive) + "线路未能播放",
                    "本机已有此网盘账号，可将已保存的网盘凭据同步到已添加的订阅源后重试。如授权已过期，可在云盘中心重新登录。",
                    "同步并重试",
                    false,
                    () ->
                            NetdiskCookieSync.syncAllSourcesAsync(
                                    a,
                                    playbackConfig(a, s),
                                    false,
                                    true,
                                    report -> {
                                        if (a.generation != generation) return;
                                        if (report != null && report.driveCount > 0)
                                            resolvePlayer(a, s, v, line, ep);
                                        else a.toast("同步失败，请检查云盘账号");
                                    }));
            return;
        }
        failInPlaceSwitchQuiet(a, "需要登录" + NetdiskStore.displayName(drive) + "，也可切换其他线路或点击重试");
        if (!NetdiskStore.DEFAULT_ORDER.contains(drive)) {
            MobileBottomSheet.showConfirm(
                    a,
                    "需要配置" + NetdiskStore.displayName(drive),
                    reason,
                    "前往云盘中心配置",
                    false,
                    () -> AccountPanel.show(a));
            return;
        }
        MobileBottomSheet.showConfirm(
                a,
                "需要登录" + NetdiskStore.displayName(drive),
                reason,
                "扫码登录并续播",
                false,
                () ->
                        PersonalNetdiskBrowser.showQrLoginSheet(
                                a,
                                drive,
                                true,
                                () -> {
                                    a.toast("登录完成，正在继续原线路播放…");
                                    resolvePlayer(a, s, v, line, ep);
                                }));
    }

    static void resolveCmsWithParser(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, String preferredPrefix) {
        if (a.playbackLoading != null) return;
        String problem = MediaOptions.playbackProblem(ep.url);
        if (problem != null) {
            a.changingMiniEpisode = false;
            if (!tryHistoryCrossSourceFailover(a, s, a.resumeAt, problem))
                failInPlaceSwitch(a, problem);
            return;
        }
        showPlaybackLoading(a);
        if (SourceController.isConfigOrNetdiskSite(s)) {
            PluginDialogStyler.allowInteractivePluginUi();
            PluginDialogStyler.watch(a);
        }
        final int serial = a.playbackResolveSerial, ticket = a.generation;
        final String lineFlag = a.activeLine != null ? a.activeLine.rawName() : "";
        Future<?> request =
                RequestScope.submit(
                        PLAYER_RESOLVE,
                        () -> {
                            Cms.Config cfg = playbackConfig(a, s);
                            List<Cms.Parse> allParses =
                                    cfg != null && cfg.parses != null
                                            ? cfg.parses
                                            : java.util.Collections.<Cms.Parse>emptyList();
                            final ExternalParserResolver.ResolutionOutcome outcome =
                                    ExternalParserResolver.executeParserChain(
                                            ep.url,
                                            lineFlag,
                                            preferredPrefix,
                                            allParses,
                                            s.headers,
                                            s.name,
                                            Cms::fetch,
                                            PlaybackController::extractEmbeddedStreamUrl);
                            if (Thread.currentThread().isInterrupted()) return;
                            a.ui.post(
                                    () -> {
                                        if (serial != a.playbackResolveSerial
                                                || ticket != a.generation
                                                || a.isFinishing()) return;
                                        if (ExternalParserResolver.ResolutionOutcome
                                                .KIND_DIRECT_EMBEDDED
                                                .equals(outcome.kind)) {
                                            Cms.Episode directEp = new Cms.Episode();
                                            directEp.name = ep.name;
                                            directEp.url = outcome.url;
                                            directEp.headers.putAll(
                                                    Cms.inheritedHeaders(
                                                            s.api, outcome.url, s.headers));
                                            if (ep.media != null) {
                                                try {
                                                    directEp.media =
                                                            new JSONObject(ep.media.toString());
                                                } catch (Exception ignored) {
                                                    directEp.media = ep.media;
                                                }
                                            }
                                            clearPlaybackLoading(a);
                                            openPlayer(a, s, v, directEp);
                                        } else if (ExternalParserResolver.ResolutionOutcome
                                                        .KIND_JSON_PARSER
                                                        .equals(outcome.kind)
                                                && outcome.rawJson != null) {
                                            try {
                                                Cms.Episode resolved =
                                                        MediaOptions.episode(
                                                                s, ep, outcome.rawJson);
                                                if (resolved.headers.isEmpty()
                                                        && !outcome.headers.isEmpty()) {
                                                    resolved.headers.putAll(outcome.headers);
                                                }
                                                clearPlaybackLoading(a);
                                                openPlayer(a, s, v, resolved);
                                            } catch (Exception parseErr) {
                                                a.changingMiniEpisode = false;
                                                clearPlaybackLoading(a);
                                                failInPlaceSwitch(a, a.message(parseErr));
                                            }
                                        } else if (ExternalParserResolver.ResolutionOutcome
                                                .KIND_WEB_SNIFF
                                                .equals(outcome.kind)) {
                                            Cms.Episode sniffEp = new Cms.Episode();
                                            sniffEp.name = ep.name;
                                            sniffEp.url = outcome.url;
                                            sniffEp.headers.putAll(ep.headers);
                                            Cms.mergeHeaders(sniffEp.headers, outcome.headers);
                                            sniffEp.media = ep.media;
                                            resolveWebPage(a, s, v, sniffEp, "");
                                        } else if (ExternalParserResolver.ResolutionOutcome
                                                .KIND_WEB_PARSER
                                                .equals(outcome.kind)) {
                                            if (!outcome.headers.isEmpty()) {
                                                Cms.mergeHeaders(ep.headers, outcome.headers);
                                            }
                                            resolveWebPage(a, s, v, ep, outcome.webPrefix);
                                        } else if (ExternalParserResolver.ResolutionOutcome
                                                .KIND_DIRECT_URL
                                                .equals(outcome.kind)) {
                                            clearPlaybackLoading(a);
                                            openPlayer(a, s, v, ep);
                                        } else {
                                            a.changingMiniEpisode = false;
                                            clearPlaybackLoading(a);
                                            failInPlaceSwitch(
                                                    a,
                                                    outcome.error.isEmpty()
                                                            ? "此剧集需要外部解析，未找到可用解析接口"
                                                            : outcome.error);
                                        }
                                    });
                        });
        a.playbackResolveRequest = request;
        a.pageRequests.add(request);
    }

    static void showPlaybackLoading(MainActivity a) {
        boolean showOverlay = a.isTvDevice();
        a.playbackLoadingFocus = showOverlay ? a.getCurrentFocus() : null;
        if (a.markerHost != null) a.markerHost.abort();
        a.playbackLoading = new PlaybackLoading(a);
        a.syncAutoPip();
        if (showOverlay) {
            a.root.addView(a.playbackLoading, new FrameLayout.LayoutParams(-1, -1));
        }
        if (a.playerChrome != null) a.playerChrome.update();
        if (showOverlay) {
            a.playbackLoading.requestFocus();
        }
    }

    static void clearPlaybackLoading(MainActivity a) {
        a.playbackResolveSerial++;
        a.playbackResolveRequest = null;
        if (a.playbackLoading != null) {
            if (a.playbackLoading.getParent() instanceof ViewGroup)
                ((ViewGroup) a.playbackLoading.getParent()).removeView(a.playbackLoading);
            a.playbackLoading = null;
            a.syncAutoPip();
            if (a.playerChrome != null) a.playerChrome.update();
            if (a.playbackLoadingFocus != null && UiCompat.isAttached(a.playbackLoadingFocus))
                a.playbackLoadingFocus.requestFocus();
            a.playbackLoadingFocus = null;
        }
    }

    /** Invalidate the old selection before cancelling its network work. */
    static void cancelPlaybackResolution(MainActivity a) {
        if (a == null) return;
        Future<?> request = a.playbackResolveRequest;
        clearPlaybackLoading(a);
        if (request != null) request.cancel(true);
    }

    static void setPendingLiveHandoff(MainActivity a, LivePlayerHandoff next) {
        if (a == null) return;
        LivePlayerHandoff stale = a.pendingLiveHandoff;
        a.pendingLiveHandoff = next;
        if (stale != null && stale != next) {
            String nextCloud = next != null && next.cloudLeaseId != null ? next.cloudLeaseId : "";
            String nextBluray =
                    extractEpisodeBlurayLeaseId(next != null ? next.resolvedEpisode : null);
            cleanupOrphanedLiveHandoff(a, stale, nextCloud, nextBluray);
        }
    }

    static void releaseUnusedPendingLiveHandoff(MainActivity a) {
        releaseUnusedPendingLiveHandoff(a, "", "");
    }

    static void releaseUnusedPendingLiveHandoff(
            MainActivity a, String keepCloudLeaseId, String keepBlurayLeaseId) {
        if (a == null || a.pendingLiveHandoff == null) return;
        LivePlayerHandoff stale = a.pendingLiveHandoff;
        a.pendingLiveHandoff = null;
        cleanupOrphanedLiveHandoff(a, stale, keepCloudLeaseId, keepBlurayLeaseId);
    }

    static String extractEpisodeCloudLeaseId(Cms.Episode ep) {
        return ep != null && ep.media != null ? ep.media.optString("_cloudLeaseId", "").trim() : "";
    }

    static String extractEpisodeBlurayLeaseId(Cms.Episode ep) {
        return ep != null && ep.media != null
                ? ep.media.optString("_blurayLeaseId", "").trim()
                : "";
    }

    static void cleanupOrphanedLiveHandoff(
            MainActivity a,
            LivePlayerHandoff orphan,
            String keepCloudLeaseId,
            String keepBlurayLeaseId) {
        if (orphan == null) return;
        if (orphan.player != null) {
            try {
                detachAllPlayerListeners(orphan.player);
            } catch (Throwable ignored) {
            }
            try {
                orphan.player.setSurface(null);
            } catch (Throwable ignored) {
            }
            try {
                orphan.player.release();
            } catch (Throwable ignored) {
            }
        }
        if (orphan.retainedSurface != null) {
            orphan.retainedSurface.releaseIfUnconsumed();
        }
        String keepCloud = keepCloudLeaseId == null ? "" : keepCloudLeaseId.trim();
        String miniCloud = a != null ? MobileFloatingMiniPlayer.activeCloudLeaseId(a) : "";
        if (orphan.cloudLeaseId != null
                && !orphan.cloudLeaseId.isEmpty()
                && !orphan.cloudLeaseId.equals(keepCloud)
                && !orphan.cloudLeaseId.equals(miniCloud)
                && (a == null || !orphan.cloudLeaseId.equals(a.inlineReturnLeaseId))) {
            PersonalNetdiskBrowser.releaseLeaseById(orphan.cloudLeaseId);
        }
        if (a != null && a.player == null && a.inlinePlayer == null) {
            String safeKeepBluray =
                    keepBlurayLeaseId != null && !keepBlurayLeaseId.trim().isEmpty()
                            ? keepBlurayLeaseId.trim()
                            : (!readInlineReturnBlurayLeaseSafe(a).isEmpty()
                                    ? readInlineReturnBlurayLeaseSafe(a)
                                    : MobileFloatingMiniPlayer.activeBlurayLeaseId(a));
            BlurayIsoProxy.releaseInactiveLeases(a, safeKeepBluray);
        }
    }

    static void openPlayer(MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode e) {
        if (a == null || !CloudTvManagedSites.playable(a, s)) {
            if (a != null) a.toast("此来源不属于当前可用线路");
            return;
        }
        if (a != null && a.pendingLiveHandoff == null) {
            MobileFloatingMiniPlayer.closeIfActive(a, true);
        }
        if (e.url != null) {
            e.url = e.url.trim();
            if (e.url.startsWith("//")) {
                e.url = "https:" + e.url;
            }
            e.url = MediaOptions.stripInlineHeaders(e.url, e.headers);
            if (e.url.regionMatches(true, 0, "webview://", 0, 10)) {
                releaseUnusedPendingLiveHandoff(a);
                e.url = e.url.substring(10).trim();
                resolveWebPage(a, s, v, e, "");
                return;
            }
            boolean needsProxy =
                    e.url.regionMatches(true, 0, "proxy://", 0, 8) || e.url.contains("/proxy");
            if (!needsProxy && e.media != null) {
                for (String dmCand : MediaOptions.extractDanmakuUrls(e.media)) {
                    if (dmCand.regionMatches(true, 0, "proxy://", 0, 8)
                            || dmCand.contains("/proxy")) {
                        needsProxy = true;
                        break;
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
            releaseUnusedPendingLiveHandoff(a);
            magnetPlayer(a, s, v, e);
            return;
        }
        if (!Cms.isMedia(e.url)) {
            releaseUnusedPendingLiveHandoff(a);
            a.changingMiniEpisode = false;
            String problem = MediaOptions.playbackProblem(e.url);
            failInPlaceSwitch(a, problem != null ? problem : "未取得可播放的地址，请重试或切换线路");
            return;
        }
        if (EditionImpl.interceptResolvedPlayback(a, s, v, e)) {
            releaseUnusedPendingLiveHandoff(a);
            return;
        }
        if (a.inlinePlayer != null) {
            a.inlinePlayer.detach();
            a.inlinePlayer = null;
        }
        MainActivity.Screen screen = new MainActivity.Screen(() -> playerPage(a, s, v, e));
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
                            } catch (Exception error) {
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
        if (episode != null && episode.media != null) {
            if (episode != a.activeEpisode) {
                episode.media.remove("_eofReconnectCount");
                episode.media.remove("_ioReconnectCount");
                episode.media.remove("_hwRetry");
            } else {
                clearTransientFallbackFlags(episode.media);
            }
        }
        a.changingMiniEpisode = a.miniMode;
        a.resumeAt = position;
        if (a.miniMode) {
            showEpisodeDetails(a, site, video);
        } else {
            rememberEpisodeOnBackStack(a, line, episode);
            if (!a.isTvDevice()) {
                MobileDetailScreen.syncActiveEpisodeHighlight(a, line, episode);
            }
            if (a.current != null && a.current.player) {
                prepareInPlaceSwitch(a, line, episode);
            }
        }
        resolvePlayer(a, site, video, line, episode);
    }

    static void rememberEpisodeOnBackStack(MainActivity a, Cms.Line line, Cms.Episode episode) {
        if (a.back.isEmpty() || line == null || episode == null) return;
        MainActivity.Screen prev = a.back.peek();
        if (prev == null) return;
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
        a.fullscreenPlaybackSession++;
        clearFullscreenTasks(a);
        cancelPlaybackResolution(a);
        String incomingLeaseId =
                episode != null && episode.media != null
                        ? episode.media.optString("_cloudLeaseId", "")
                        : "";
        PersonalNetdiskBrowser.releaseActiveLeaseExcept(incomingLeaseId);
        PersonalNetdiskBrowser.adoptLeaseIfMatching(incomingLeaseId);
        SeekCommitGuard guard = SeekCommitGuard.forHost(a);
        guard.onSeekFailedOrCancelled();
        guard.buffering = false;
        finishSeek(a, false);
        savePlaybackHistory(a, true);
        stopWeb(a);
        stopMagnet(a);
        if (a.player != null) {
            MoviePlayer outgoing = a.player;
            a.player = null;
            try {
                PlaybackEngineCleanup.release(outgoing);
            } catch (Exception error) {
                AppLog.w("PlaybackController", "player.release failed", error);
            }
        }
        String incomingBlurayLeaseId =
                episode != null && episode.media != null
                        ? episode.media.optString("_blurayLeaseId", "")
                        : "";
        BlurayIsoProxy.releaseInactiveLeases(a, incomingBlurayLeaseId);
        a.prepared = false;
        a.playing = false;
        a.syncAutoPip();
        if (a.playerChrome != null) {
            a.playerChrome.switchEpisode(episode, line);
        }
    }

    private static final java.util.WeakHashMap<MainActivity, Boolean> PRE_FULLSCREEN_PORTRAIT =
            new java.util.WeakHashMap<>();

    private static boolean readPreFullscreenPortrait(MainActivity a) {
        if (a == null) return true;
        Boolean cached = PRE_FULLSCREEN_PORTRAIT.get(a);
        if (cached != null) return cached;
        try {
            return a.preFullscreenPortrait;
        } catch (NoSuchFieldError ignored) {
            return true;
        }
    }

    private static void writePreFullscreenPortrait(MainActivity a, boolean portrait) {
        if (a == null) return;
        PRE_FULLSCREEN_PORTRAIT.put(a, portrait);
        try {
            a.preFullscreenPortrait = portrait;
        } catch (NoSuchFieldError ignored) {
        }
    }

    private static void refreshWindowTrackerSafe(MainActivity a) {
        if (a == null) return;
        try {
            if (a.windowTracker != null) {
                a.ui.post(
                        () -> {
                            try {
                                if (a.windowTracker != null) a.windowTracker.refreshNow();
                            } catch (Throwable ignored) {
                            }
                        });
            }
        } catch (NoSuchFieldError ignored) {
        }
    }

    static void showEpisodeDetails(MainActivity a, Cms.Site site, Cms.Video video) {
        setShortDramaMode(a, false);
        releasePlayer(a);
        if (!a.isTvDevice()) {
            a.applyMobileSystemBars(false);
            a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
            if (shouldSwapToPortraitOnLeave(
                    readPreFullscreenPortrait(a),
                    a.usableWidth,
                    a.usableHeight,
                    resolveSmallestWidthDp(a))) {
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

    static boolean shouldSwapToPortraitOnLeave(
            boolean preFullscreenPortrait,
            int usableWidth,
            int usableHeight,
            float smallestWidthDp) {
        if (usableWidth <= usableHeight || usableHeight <= 0) return false;
        if (!preFullscreenPortrait) return false;
        return smallestWidthDp < 600f;
    }

    private static float resolveSmallestWidthDp(MainActivity a) {
        if (a == null) return 360f;
        try {
            if (a.windowTracker != null) {
                MobileWindowState.WindowSnapshot snap = a.windowTracker.currentSnapshot();
                if (snap != null && snap.widthPx > 0 && snap.heightPx > 0) {
                    return Math.min(snap.widthDp(), snap.heightDp());
                }
            }
            android.util.DisplayMetrics dm =
                    a.getResources() != null ? a.getResources().getDisplayMetrics() : null;
            float d = (dm != null && dm.density > 0f) ? dm.density : 1f;
            int w = a.windowWidth();
            int h = a.windowHeight();
            if (w > 0 && h > 0) {
                return Math.min(w, h) / d;
            }
        } catch (Throwable ignored) {
        }
        return 360f;
    }

    private static LiveSession readLiveSessionSafe(MainActivity a) {
        if (a == null) return null;
        try {
            return a.liveSession;
        } catch (LinkageError ignored) {
            return null;
        }
    }

    private static String readInlineReturnBlurayLeaseSafe(MainActivity a) {
        if (a == null) return "";
        try {
            return a.inlineReturnBlurayLeaseId == null ? "" : a.inlineReturnBlurayLeaseId;
        } catch (LinkageError ignored) {
            return "";
        }
    }

    private static boolean returnToMobileLivePreview(MainActivity a) {
        if (a == null
                || a.isTvDevice()
                || a.current == null
                || !a.current.player
                || a.miniMode
                || a.playerLocked) {
            return false;
        }
        if (a.playbackControls == null
                || a.playbackControls.site == null
                || !"live".equals(a.playbackControls.site.key)) {
            return false;
        }
        if (a.back == null || a.back.isEmpty()) return false;
        MainActivity.Screen prev = a.back.peek();
        if (prev == null || !prev.home) return false;
        if (MobileRootShell.activeTab != MobileRootShell.TAB_LIVE) return false;

        LiveSession session = readLiveSessionSafe(a);
        if (session == null || session.source == null) return false;

        boolean catchupReplay =
                a.playbackControls.resolved != null
                        && a.playbackControls.resolved.media != null
                        && a.playbackControls.resolved.media.optBoolean("catchupReplay", false);
        LiveCatalog.Channel activeCh = session.activeChannel();
        int gIdx =
                session.currentGroupIndex >= 0
                        ? session.currentGroupIndex
                        : session.findGroupIndexForChannel(activeCh);
        LiveCatalog.Group grp =
                (session.catalog != null && gIdx >= 0 && gIdx < session.catalog.groups.size())
                        ? session.catalog.groups.get(gIdx)
                        : null;
        String gName =
                (grp != null && grp.name != null)
                        ? grp.name
                        : (session.currentGroupName != null ? session.currentGroupName : "");
        String stUrl = session.currentStreamUrl != null ? session.currentStreamUrl : "";
        int stIdx = Math.max(0, session.currentStreamIndex);
        LiveCatalog.Stream activeSt = null;
        if (activeCh != null && activeCh.streams != null && !activeCh.streams.isEmpty()) {
            if (stIdx < activeCh.streams.size() && stUrl.equals(activeCh.streams.get(stIdx).url)) {
                activeSt = activeCh.streams.get(stIdx);
            } else if (!stUrl.isEmpty()) {
                for (int i = 0; i < activeCh.streams.size(); i++) {
                    LiveCatalog.Stream cand = activeCh.streams.get(i);
                    if (cand != null && stUrl.equals(cand.url)) {
                        activeSt = cand;
                        stIdx = i;
                        break;
                    }
                }
            }
            if (activeSt == null) {
                int clamped = Math.max(0, Math.min(activeCh.streams.size() - 1, stIdx));
                activeSt = activeCh.streams.get(clamped);
                stIdx = clamped;
                if (activeSt != null && activeSt.url != null) {
                    stUrl = activeSt.url;
                }
            }
        }
        MobileLivePage.recordRelayoutState(
                new MobileLivePage.LiveRelayoutState(
                        session.source.selectionKey(),
                        0,
                        Math.max(0, gIdx),
                        gName,
                        "",
                        0,
                        0,
                        gIdx,
                        gName,
                        activeCh != null && activeCh.name != null ? activeCh.name : "",
                        stUrl,
                        stIdx));

        MoviePlayer livePlayer = null;
        VideoOutput.RetainedSurface retainedSurface = null;
        if (!catchupReplay && canHandoffLivePlayer(a.player, a.prepared)) {
            livePlayer = a.player;
            boolean wasPlaying = livePlayer.isPlaying() || a.playing;
            int vw = 0;
            int vh = 0;
            try {
                vw = livePlayer.getVideoWidth();
                vh = livePlayer.getVideoHeight();
            } catch (Throwable ignored) {
            }
            String resolvedUrl =
                    a.playbackControls.resolved != null && a.playbackControls.resolved.url != null
                            ? a.playbackControls.resolved.url
                            : "";
            if (a.touchPlayerGesture != null) {
                a.touchPlayerGesture.onHandoffToMiniOrInline();
            }
            detachAllPlayerListeners(livePlayer);
            if (a.playbackControls.surface != null) {
                retainedSurface = a.playbackControls.surface.detachTextureForHandoff();
            }
            if (retainedSurface == null) {
                try {
                    livePlayer.setSurface(null);
                } catch (Throwable ignored) {
                }
            }
            a.player = null;
            a.prepared = false;
            a.playing = false;
            a.syncAutoPip();
            MobileLivePage.stageReturnHandoff(
                    new MobileLivePage.LiveReturnHandoff(
                            livePlayer,
                            session.source,
                            grp,
                            gIdx,
                            activeCh,
                            activeSt,
                            resolvedUrl,
                            wasPlaying,
                            vw,
                            vh,
                            retainedSurface));
        }

        a.playerLocked = false;
        setShortDramaMode(a, false);
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        a.cancelPageRequests();
        a.clearPlaybackLoading();
        a.changingMiniEpisode = false;
        a.generation++;
        releasePlayer(a);

        a.applyMobileSystemBars(false);
        boolean restorePortraitPhone = resolveSmallestWidthDp(a) < 600f;
        a.setRequestedOrientation(
                restorePortraitPhone
                        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
        if (restorePortraitPhone) {
            if (a.usableWidth > a.usableHeight && a.usableHeight > 0) {
                int tmp = a.usableWidth;
                a.usableWidth = a.usableHeight;
                a.usableHeight = tmp;
            }
            a.ui.postDelayed(
                    () -> {
                        if (!a.isFinishing() && (a.current == null || !a.current.player)) {
                            a.setRequestedOrientation(
                                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
                        }
                    },
                    450L);
        }
        refreshWindowTrackerSafe(a);

        a.current = a.back.pop();
        a.renderReturn(a.current);
        a.restore(a.current);
        return true;
    }

    static void leavePlayback(MainActivity a) {
        if (returnToMobileLivePreview(a)) {
            return;
        }
        a.playerLocked = false;
        setShortDramaMode(a, false);
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        if (!a.isTvDevice()) {
            a.applyMobileSystemBars(false);
            a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
            if (shouldSwapToPortraitOnLeave(
                    readPreFullscreenPortrait(a),
                    a.usableWidth,
                    a.usableHeight,
                    resolveSmallestWidthDp(a))) {
                int tmp = a.usableWidth;
                a.usableWidth = a.usableHeight;
                a.usableHeight = tmp;
            }
            refreshWindowTrackerSafe(a);
        }
        if (!a.back.isEmpty()) {
            a.generation++;
            releasePlayer(a);
            a.current = a.back.pop();
            a.renderReturn(a.current);
            a.restore(a.current);
        } else a.onBackPressed();
    }

    static final class InlineReturn {
        final Cms.Site site;
        final Cms.Video video;
        final Cms.Episode resolved;

        InlineReturn(Cms.Site site, Cms.Video video, Cms.Episode resolved) {
            this.site = site;
            this.video = video;
            this.resolved = resolved;
        }
    }

    /**
     * One-shot live {@link MoviePlayer} transfer between {@link MobileInlinePlayer} and fullscreen
     * {@link #playerPage} so switching portrait inline ↔ landscape fullscreen rebinds the output
     * surface in place without releasing the decoder, re-resolving URLs, re-buffering, or stalling.
     */
    static final class LivePlayerHandoff {
        final MoviePlayer player;
        final Cms.Site site;
        final Cms.Video video;
        final Cms.Line line;
        final Cms.Episode rawEpisode;
        final Cms.Episode resolvedEpisode;
        final EnginePlan enginePlan;
        final boolean playing;
        final int videoWidth;
        final int videoHeight;
        final boolean hdrVideo;
        final boolean compatibleOutput;
        final String cloudLeaseId;
        final VideoOutput.RetainedSurface retainedSurface;
        final boolean hasDetailOrigin;

        LivePlayerHandoff(
                MoviePlayer player,
                Cms.Site site,
                Cms.Video video,
                Cms.Line line,
                Cms.Episode rawEpisode,
                Cms.Episode resolvedEpisode,
                EnginePlan enginePlan,
                boolean playing,
                int videoWidth,
                int videoHeight,
                boolean hdrVideo,
                boolean compatibleOutput,
                String cloudLeaseId) {
            this(
                    player,
                    site,
                    video,
                    line,
                    rawEpisode,
                    resolvedEpisode,
                    enginePlan,
                    playing,
                    videoWidth,
                    videoHeight,
                    hdrVideo,
                    compatibleOutput,
                    cloudLeaseId,
                    null,
                    true);
        }

        LivePlayerHandoff(
                MoviePlayer player,
                Cms.Site site,
                Cms.Video video,
                Cms.Line line,
                Cms.Episode rawEpisode,
                Cms.Episode resolvedEpisode,
                EnginePlan enginePlan,
                boolean playing,
                int videoWidth,
                int videoHeight,
                boolean hdrVideo,
                boolean compatibleOutput,
                String cloudLeaseId,
                VideoOutput.RetainedSurface retainedSurface) {
            this(
                    player,
                    site,
                    video,
                    line,
                    rawEpisode,
                    resolvedEpisode,
                    enginePlan,
                    playing,
                    videoWidth,
                    videoHeight,
                    hdrVideo,
                    compatibleOutput,
                    cloudLeaseId,
                    retainedSurface,
                    true);
        }

        LivePlayerHandoff(
                MoviePlayer player,
                Cms.Site site,
                Cms.Video video,
                Cms.Line line,
                Cms.Episode rawEpisode,
                Cms.Episode resolvedEpisode,
                EnginePlan enginePlan,
                boolean playing,
                int videoWidth,
                int videoHeight,
                boolean hdrVideo,
                boolean compatibleOutput,
                String cloudLeaseId,
                VideoOutput.RetainedSurface retainedSurface,
                boolean hasDetailOrigin) {
            this.player = player;
            this.site = site;
            this.video = video;
            this.line = line;
            this.rawEpisode = rawEpisode;
            this.resolvedEpisode = resolvedEpisode;
            this.enginePlan = enginePlan;
            this.playing = playing;
            this.videoWidth = videoWidth;
            this.videoHeight = videoHeight;
            this.hdrVideo = hdrVideo;
            this.compatibleOutput = compatibleOutput;
            this.cloudLeaseId = cloudLeaseId == null ? "" : cloudLeaseId;
            this.retainedSurface = retainedSurface;
            this.hasDetailOrigin = hasDetailOrigin;
        }
    }

    /**
     * Pure-JVM output mode policy: {@link MpvPlayer} always renders sRGB via libplacebo on Android
     * ({@code outputsHdrSurface() == false}) and destroys/re-initializes its HEVC decoder (wiping
     * Dolby Vision RPU state) whenever {@code vo="null"} is triggered by a {@link
     * android.view.SurfaceView} swap. Hosting {@link MpvPlayer} on {@link android.view.TextureView}
     * allows zero-reinit {@link android.graphics.SurfaceTexture} handoff across inline/fullscreen
     * transitions while keeping {@link android.view.SurfaceView} HDR passthrough intact for Media3.
     */
    static boolean shouldUseCompatibleVideoOutput(
            int videoOutputPref, boolean softwareVideoActive, boolean mpvSelectedOrFallback) {
        return videoOutputPref == 1 || softwareVideoActive || mpvSelectedOrFallback;
    }

    static boolean canHandoffLivePlayer(MoviePlayer mp, boolean prepared) {
        if (mp == null || !prepared) return false;
        if (mp instanceof SystemPlayer && android.os.Build.VERSION.SDK_INT < 26) {
            return false;
        }
        return true;
    }

    static void detachAllPlayerListeners(MoviePlayer mp) {
        MobileVodRecovery.dispose(mp);
        PlaybackEngineCleanup.detachListeners(mp);
    }

    private static LivePlayerHandoff consumeMatchingLiveHandoff(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep) {
        if (a == null || a.pendingLiveHandoff == null) return null;
        LivePlayerHandoff candidate = a.pendingLiveHandoff;
        a.pendingLiveHandoff = null;
        boolean sameWork =
                candidate.player != null
                        && s != null
                        && v != null
                        && ep != null
                        && candidate.site != null
                        && candidate.video != null
                        && candidate.resolvedEpisode != null
                        && java.util.Objects.equals(candidate.site.key, s.key)
                        && java.util.Objects.equals(candidate.video.id, v.id)
                        && java.util.Objects.equals(candidate.resolvedEpisode.url, ep.url);
        if (sameWork) {
            return candidate;
        }
        cleanupOrphanedLiveHandoff(
                a, candidate, extractEpisodeCloudLeaseId(ep), extractEpisodeBlurayLeaseId(ep));
        return null;
    }

    /**
     * Shrinks active fullscreen or inline playback into the global in-app floating mini-window
     * ({@link MobileFloatingMiniPlayer}) and returns to the underlying app screen so the user can
     * browse, search, pre-download, or inspect download status without interrupting playback.
     */
    static boolean shrinkToFloatingMiniPlayer(MainActivity a) {
        if (a == null || a.isTvDevice() || a.isFinishing()) return false;
        if (a.inlinePlayer != null && (a.current == null || !a.current.player)) {
            return a.inlinePlayer.shrinkToFloatingMiniPlayer();
        }
        if (a.current == null || !a.current.player || a.isCast()) {
            return false;
        }
        if (!canHandoffLivePlayer(a.player, a.prepared)) {
            return false;
        }
        InlineReturn session = a.fullscreenInlineReturn;
        if (session == null
                || session.site == null
                || session.video == null
                || session.resolved == null) {
            return false;
        }
        final MoviePlayer livePlayer = a.player;
        final boolean wasPlaying = livePlayer.isPlaying() || a.playing;
        int vw = 0;
        int vh = 0;
        boolean hdr = false;
        try {
            vw = livePlayer.getVideoWidth();
            vh = livePlayer.getVideoHeight();
            hdr = livePlayer.isHdrVideo();
        } catch (Throwable ignored) {
        }
        int eng =
                livePlayer instanceof MpvPlayer
                        ? ENGINE_MPV
                        : (livePlayer instanceof SystemPlayer ? ENGINE_SYSTEM : ENGINE_MEDIA3);
        EnginePlan livePlan =
                new EnginePlan(eng, false, 0, false, livePlayer.activeEngineShortLabel(), "");
        JSONObject media = session.resolved.media;
        String cloudLeaseId = media != null ? media.optString("_cloudLeaseId", "") : "";
        String blurayLeaseId = media != null ? media.optString("_blurayLeaseId", "") : "";

        a.playerLocked = false;
        setShortDramaMode(a, false);
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        if (a.touchPlayerGesture != null) {
            a.touchPlayerGesture.onHandoffToMiniOrInline();
        }
        savePlaybackHistory(a, true);
        detachAllPlayerListeners(livePlayer);
        VideoOutput.RetainedSurface retainedSurface = null;
        if (VideoOutput.canTransferTexture(livePlayer)
                && a.playbackControls != null
                && a.playbackControls.surface != null) {
            retainedSurface = a.playbackControls.surface.detachTextureForHandoff();
        }
        if (retainedSurface == null) {
            try {
                livePlayer.setSurface(null);
            } catch (Throwable ignored) {
            }
        }
        boolean detailOrigin =
                session.site != null
                        && !"live".equals(session.site.key)
                        && !"download".equals(session.site.key)
                        && !"cast".equals(session.site.key)
                        && !PersonalNetdiskLibrary.isPersonalCloudSiteKey(session.site.key)
                        && session.video != null
                        && !PersonalNetdiskLibrary.isPersonalCloudPlayId(session.video.id)
                        && a.activeLine != null
                        && a.activeEpisode != null;
        final LivePlayerHandoff handoff =
                new LivePlayerHandoff(
                        livePlayer,
                        session.site,
                        session.video,
                        a.activeLine,
                        a.activeEpisode,
                        session.resolved,
                        livePlan,
                        wasPlaying,
                        vw,
                        vh,
                        hdr,
                        true,
                        cloudLeaseId,
                        retainedSurface,
                        detailOrigin);

        // Clear MainActivity ownership BEFORE releasePlayer so livePlayer stays running.
        a.player = null;
        a.prepared = false;
        a.playing = false;
        a.syncAutoPip();

        boolean mounted = false;
        try {
            a.cancelPageRequests();
            a.clearPlaybackLoading();
            a.changingMiniEpisode = false;
            releasePlayer(a, cloudLeaseId, blurayLeaseId);

            a.applyMobileSystemBars(false);
            a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
            if (shouldSwapToPortraitOnLeave(
                    readPreFullscreenPortrait(a),
                    a.usableWidth,
                    a.usableHeight,
                    resolveSmallestWidthDp(a))) {
                int tmp = a.usableWidth;
                a.usableWidth = a.usableHeight;
                a.usableHeight = tmp;
            }
            refreshWindowTrackerSafe(a);

            a.generation++;
            mounted = MobileFloatingMiniPlayer.show(a, handoff) != null;
            if (!mounted) {
                return false;
            }
            try {
                if (!a.back.isEmpty()) {
                    a.current = a.back.pop();
                    a.renderReturn(a.current);
                    a.restore(a.current);
                } else {
                    MainActivity.Screen homeScreen = new MainActivity.Screen(a::home);
                    homeScreen.home = true;
                    a.openScreenNow(homeScreen, false);
                }
            } catch (Throwable renderErr) {
                MobileFloatingMiniPlayer.closeIfActive(a, false);
                throw renderErr;
            }
            return true;
        } finally {
            if (!mounted) {
                try {
                    livePlayer.setSurface(null);
                } catch (Throwable ignored) {
                }
                try {
                    livePlayer.release();
                } catch (Throwable ignored) {
                }
                if (retainedSurface != null) {
                    retainedSurface.releaseIfUnconsumed();
                }
                PersonalNetdiskBrowser.releaseLeaseById(cloudLeaseId);
                BlurayIsoProxy.releaseInactiveLeases(a, "");
            }
        }
    }

    static boolean returnToPortraitInline(MainActivity a) {
        InlineReturn session = a.fullscreenInlineReturn;
        Cms.Line line = a.activeLine;
        Cms.Episode episode = a.activeEpisode;
        if (a.isTvDevice()
                || a.playerLocked
                || a.miniMode
                || a.current == null
                || !a.current.player
                || a.isLive()
                || a.isCast()
                || session == null
                || line == null
                || episode == null) return false;

        if (a.touchPlayerGesture != null) {
            a.touchPlayerGesture.onHandoffToMiniOrInline();
        }
        int position = a.player == null ? 0 : a.player.getCurrentPosition();
        int resume =
                resolveFallbackResumePosition(
                        position,
                        a.resumeAt,
                        a.playingBookmark == null ? 0 : a.playingBookmark.position);
        boolean paused = a.prepared && !a.playing;
        boolean resolvingNewEpisode = a.playbackLoading != null;
        JSONObject media = session.resolved.media;
        int epNumber = Math.max(1, line.episodes.indexOf(episode) + 1);
        a.inlineReturnLeaseId = resolvingNewEpisode ? "" : media.optString("_cloudLeaseId", "");
        String returningBlurayLeaseId =
                resolvingNewEpisode || media == null ? "" : media.optString("_blurayLeaseId", "");
        a.inlineReturnBlurayLeaseId = returningBlurayLeaseId;
        MoviePlayer livePlayer = null;
        EnginePlan livePlan = null;
        VideoOutput.RetainedSurface retainedSurface = null;
        if (!resolvingNewEpisode && canHandoffLivePlayer(a.player, a.prepared)) {
            livePlayer = a.player;
            paused = !livePlayer.isPlaying() && (!a.playing);
            int eng =
                    livePlayer instanceof MpvPlayer
                            ? ENGINE_MPV
                            : (livePlayer instanceof SystemPlayer ? ENGINE_SYSTEM : ENGINE_MEDIA3);
            livePlan =
                    new EnginePlan(eng, false, 0, false, livePlayer.activeEngineShortLabel(), "");
            savePlaybackHistory(a, true);
            detachAllPlayerListeners(livePlayer);
            if (VideoOutput.canTransferTexture(livePlayer)
                    && a.playbackControls != null
                    && a.playbackControls.surface != null) {
                retainedSurface = a.playbackControls.surface.detachTextureForHandoff();
            }
            if (retainedSurface == null) {
                try {
                    livePlayer.setSurface(null);
                } catch (Throwable ignored) {
                }
            }
            // Clear MainActivity ownership BEFORE releasePlayer so livePlayer stays running.
            a.player = null;
            a.prepared = false;
            a.playing = false;
            a.syncAutoPip();
        }
        boolean handedOff = false;
        try {
            a.cancelPageRequests();
            a.clearPlaybackLoading();
            a.changingMiniEpisode = false;
            setShortDramaMode(a, false);
            releasePlayer(a, a.inlineReturnLeaseId, returningBlurayLeaseId);
            a.applyMobileSystemBars(false);
            boolean restorePortraitPhone = resolveSmallestWidthDp(a) < 600f;
            a.setRequestedOrientation(
                    restorePortraitPhone
                            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
            if (restorePortraitPhone && a.usableWidth > a.usableHeight && a.usableHeight > 0) {
                int width = a.usableWidth;
                a.usableWidth = a.usableHeight;
                a.usableHeight = width;
            }
            MainActivity.Screen previous = a.back.peek();
            if (previous != null && previous.mobileDetail) {
                a.current = a.back.pop();
            } else {
                a.current =
                        new MainActivity.Screen(
                                () -> a.detail(session.site, session.video, session.video));
            }
            a.restoringWatchPlayer = true;
            try {
                a.detail(session.site, session.video, session.video);
            } finally {
                a.restoringWatchPlayer = false;
            }
            a.restore(a.current);
            MobileInlinePlayer inline = MobileDetailScreen.obtainInlinePlayer(a);
            if (inline == null) return true;
            if (livePlayer != null) {
                inline.adoptLivePlayer(
                        livePlayer,
                        session.site,
                        session.video,
                        line,
                        episode,
                        session.resolved,
                        media.optInt("_tmdbId"),
                        media.optBoolean("_isTv", true),
                        media.optInt("_seasonNum", 1),
                        epNumber,
                        paused,
                        livePlan,
                        retainedSurface);
            } else {
                a.resumeAt = resume;
                inline.startEpisode(
                        session.site,
                        session.video,
                        line,
                        episode,
                        media.optInt("_tmdbId"),
                        media.optBoolean("_isTv", true),
                        media.optInt("_seasonNum", 1),
                        epNumber,
                        resolvingNewEpisode ? null : session.resolved,
                        paused);
            }
            refreshWindowTrackerSafe(a);
            handedOff = true;
            return true;
        } finally {
            if (!handedOff && livePlayer != null) {
                try {
                    livePlayer.setSurface(null);
                } catch (Throwable ignored) {
                }
                try {
                    livePlayer.release();
                } catch (Throwable ignored) {
                }
            }
            if (!handedOff && retainedSurface != null) {
                retainedSurface.releaseIfUnconsumed();
            }
            if (!handedOff && !a.inlineReturnLeaseId.isEmpty()) {
                PersonalNetdiskBrowser.releaseLeaseById(a.inlineReturnLeaseId);
            }
            a.inlineReturnLeaseId = "";
            a.inlineReturnBlurayLeaseId = "";
            if (!handedOff && !returningBlurayLeaseId.isEmpty()) {
                BlurayIsoProxy.releaseInactiveLeases(a, "");
            }
        }
    }

    static void minimizePlayback(MainActivity a) {
        if (a.playbackControls == null || a.miniMode) return;
        if (a.playerLocked) {
            setPlayerLocked(a, false);
        }
        a.miniMode = true;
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
        if (a.playerChrome != null) a.playerChrome.syncClockViews();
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

    static void playerPage(MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep) {
        if (a == null || !CloudTvManagedSites.playable(a, s)) {
            if (a != null) a.toast("此来源不属于当前可用线路");
            return;
        }
        a.cloudPlayingManaged = CloudTvManagedSites.managed(a, s) || CloudTvManagedSites.live(a, s);
        a.cloudPlayingSite = a.cloudPlayingManaged ? s : null;
        ep.url = LocalProxy.rewrite(ep.url);
        try {
            String dm = ep.media.optString("danmaku");
            if (dm != null && !dm.isEmpty()) {
                ep.media.put("danmaku", LocalProxy.rewrite(dm));
            } else {
                String recentDm = CspEngine.consumeRecentPluginDanmaku(120000L);
                if (!recentDm.isEmpty()) {
                    ep.media.put("danmaku", LocalProxy.rewrite(recentDm));
                }
            }
            JSONArray dmList = ep.media.optJSONArray("danmakuList");
            if (dmList != null && dmList.length() > 0) {
                JSONArray rewrittenList = new JSONArray();
                for (int i = 0; i < dmList.length(); i++) {
                    String item = dmList.optString(i, "").trim();
                    if (!item.isEmpty()) {
                        rewrittenList.put(LocalProxy.rewrite(item));
                    }
                }
                ep.media.put("danmakuList", rewrittenList);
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
        MobileEmbyLibrary.Reporter retained = a.embyReporter;
        if (retained != null && retained.matches(embySession)) a.embyReporter = null;
        else retained = null;
        String incomingLeaseId = ep.media != null ? ep.media.optString("_cloudLeaseId", "") : "";
        final LivePlayerHandoff liveHandoff = consumeMatchingLiveHandoff(a, s, v, ep);
        if (liveHandoff == null) {
            MobileFloatingMiniPlayer.closeIfActive(a, true);
        }
        if (incomingLeaseId.isEmpty() && liveHandoff != null) {
            incomingLeaseId = liveHandoff.cloudLeaseId;
        }
        String incomingBlurayLeaseId =
                ep.media != null ? ep.media.optString("_blurayLeaseId", "") : "";
        if (incomingBlurayLeaseId.isEmpty()
                && liveHandoff != null
                && liveHandoff.resolvedEpisode != null
                && liveHandoff.resolvedEpisode.media != null) {
            incomingBlurayLeaseId =
                    liveHandoff.resolvedEpisode.media.optString("_blurayLeaseId", "");
        }
        releasePlayer(a, incomingLeaseId, incomingBlurayLeaseId);
        PersonalNetdiskBrowser.adoptLeaseIfMatching(incomingLeaseId);
        a.fullscreenInlineReturn = new InlineReturn(s, v, ep);
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (am != null
                    && ((android.os.Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice())
                            || am.getMemoryClass() <= 128)) {
                a.images.evictAll();
                ImmersivePoster.trimMemory(
                        android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
            }
        } catch (Throwable ignored) {
        }
        a.embyReporter = retained;
        a.playingBookmark = null;
        if (s != null
                && s.api != null
                && s.api.startsWith(MobileEmbyLibrary.PREFIX)
                && embySession != null) {
            try {
                if (a.embyReporter == null)
                    a.embyReporter = MobileEmbyAccounts.open(a, s.api).track(embySession);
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
        if (!a.privateMode
                && s.key != null
                && !s.key.equals("live")
                && !bookmarkId.isEmpty()
                && a.activeLine != null
                && a.activeEpisode != null) {
            CrossSourceHistoryMerger.EpisodeResumeMatch savedMatch =
                    lookupSavedBookmarkResult(a, s, v, a.activeLine, a.activeEpisode);
            WatchHistory.Entry saved = savedMatch != null ? savedMatch.bookmark : null;
            int initialResume =
                    a.resumeAt > 0
                            ? a.resumeAt
                            : (a.resumeAt < 0
                                    ? 0
                                    : (savedMatch != null ? savedMatch.resumePositionMs : 0));
            String resolvedTmdbKey = MobileDetailScreen.activeTmdbKeyForVideo(s, v);
            if (resolvedTmdbKey.isEmpty()) {
                resolvedTmdbKey = CrossSourceHistoryMerger.resolveTmdbKey(a, s, v, 0, true);
            }
            String resolvedDoubanId =
                    CrossSourceHistoryMerger.resolveDoubanId(
                            a, s, v, MobileDetailScreen.activeDoubanIdForVideo(s, v));
            String resolvedYear = MobileDetailScreen.activeMediaYearForVideo(s, v);
            if (resolvedYear.isEmpty()) {
                resolvedYear = WatchHistory.sanitizeMediaYear(v.year);
            }
            long nowMs = System.currentTimeMillis();
            a.playingBookmark =
                    WatchHistory.buildPlaybackEntry(
                            s.key,
                            bookmarkId,
                            v.title,
                            v.poster,
                            a.activeLine.rawName(),
                            a.activeLine.lineId(),
                            NetdiskStore.detectLineDriveKey(a.activeLine),
                            a.activeEpisode.name,
                            a.activeEpisode.url,
                            a.activeLine.episodes.indexOf(a.activeEpisode),
                            initialResume,
                            saved != null ? saved.duration : 0,
                            nowMs,
                            saved,
                            resolvedTmdbKey,
                            resolvedDoubanId,
                            resolvedYear);
            if (ep.media != null && s.key.startsWith("ct@")) {
                a.playingBookmark.resumeFloor =
                        MobileTransferClock.resumeFloor(
                                initialResume, ep.media.optInt("_al14TransferAnchorMs", -1));
            }
            a.playingBookmark.resumeAnchor =
                    ViewingLibrary.mobileResumeAnchor(
                            a,
                            s.key,
                            bookmarkId,
                            a.activeEpisode.name,
                            a.playingBookmark.index,
                            Math.max(initialResume, a.playingBookmark.resumeFloor));
            a.lastBookmarkSave = nowMs;
            final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
            // Managed routes will save on preparation. A failed URL is not a played episode.
            if (a.prefs != null && snapshot != null && !s.key.startsWith("ct@")) {
                WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot);
                MobileDynamicPill.markPlaybackReturned();
            }
            CloudSyncDialog.scheduleAutoPush(a, false);
        }
        a.generation++;
        if (a.historyRecovery != null && a.historyRecovery.owns(s.key, v))
            a.historyRecovery.enterPage(a.generation);
        OnlineSubtitleDanmakuService.cancelPendingSelection();
        final int ticket = a.generation;
        final int sessionId = ++a.fullscreenPlaybackSession;
        ISO_PROBE_IN_FLIGHT.remove(a);
        cancelFullscreenLiveStallWatchdog(a);
        cancelFullscreenLiveHealthyReset(a);
        a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (!a.isTvDevice()) {
            if (a.current == null || !a.current.player) {
                writePreFullscreenPortrait(a, a.isPortrait());
            }
            a.applyMobileSystemBars(true);
            if (!keepLocked) {
                a.setRequestedOrientation(
                        isShortDramaMode(a)
                                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                : android.content.pm.ActivityInfo
                                        .SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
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
        boolean softwareVideoActive =
                a.prefs.getInt(Prefs.DECODER_MODE, 0) == 2
                        || (ep.media.optBoolean("_softwareFallback")
                                && ep.media.optInt("_fallbackMode", 2) == 2);
        int initialEngPref = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        boolean proactiveDoviMpv =
                (initialEngPref == ENGINE_MEDIA3 || initialEngPref == ENGINE_MPV)
                        && !deviceSupportsNativeDolbyVision(a)
                        && isLikelyDolbyVisionMedia(
                                ep.url,
                                ep.name,
                                a.activeLine != null ? a.activeLine.name : "",
                                v != null ? v.title : "",
                                v != null ? v.remarks : "");
        boolean mpvPlanned =
                isMpvPlannedForVideoOutput(
                        initialEngPref,
                        ep.media,
                        ep.url,
                        MpvPlayer.isAvailable(),
                        proactiveDoviMpv,
                        BlurayIsoProxy.isIsoTarget(ep.url, ep)
                                || requiresMpvForBlurayOrM2ts(ep.url, null, ep));
        VideoOutput.RetainedSurface adoptedSurface =
                liveHandoff != null ? liveHandoff.retainedSurface : null;
        boolean useCompatibleOutput =
                liveHandoff != null
                        ? (liveHandoff.compatibleOutput
                                || (adoptedSurface != null && adoptedSurface.isReadyForAdoption()))
                        : shouldUseCompatibleVideoOutput(
                                a.prefs.getInt(Prefs.VIDEO_OUTPUT, VideoOutput.defaultMode(a)),
                                softwareVideoActive,
                                mpvPlanned);
        VideoOutput surface = new VideoOutput(a, useCompatibleOutput, adoptedSurface);
        if (adoptedSurface != null && !adoptedSurface.isConsumed()) {
            if (liveHandoff != null && liveHandoff.player != null) {
                try {
                    liveHandoff.player.setSurface(null);
                } catch (Throwable ignored) {
                }
            }
            adoptedSurface.releaseIfUnconsumed();
        }
        VideoOutput.setWindowHdrMode(a, false);
        a.playbackLayer = new FrameLayout(a);
        UiCompat.setDefaultFocusHighlightEnabled(a.playbackLayer, false);
        a.playbackLayer.setTag("playback-layer");
        a.root.addView(a.playbackLayer, new FrameLayout.LayoutParams(-1, -1));
        a.playbackLayer.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        a.playerChrome = new PlayerChrome(a, v, ep, "live".equals(s.key), s);
        final int[] lastCutoutTopPx = new int[1];
        if (!a.isTvDevice()) {
            final PlayerChrome chrome = a.playerChrome;
            a.root.setOnApplyWindowInsetsListener(
                    (view, insets) -> {
                        int left = insets.getSystemWindowInsetLeft();
                        int top = insets.getSystemWindowInsetTop();
                        int right = insets.getSystemWindowInsetRight();
                        int bottom = insets.getSystemWindowInsetBottom();
                        int cutoutTop = 0;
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
                            cutoutTop =
                                    insets.getInsets(android.view.WindowInsets.Type.displayCutout())
                                            .top;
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
                            cutoutTop = cutout.getSafeInsetTop();
                            right = Math.max(right, cutout.getSafeInsetRight());
                            bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                        }
                        lastCutoutTopPx[0] = cutoutTop;
                        chrome.cutoutTopInset = Math.max(0, cutoutTop);
                        chrome.safeInsets(left, top, right, bottom);
                        if (a.playbackControls != null && a.playbackControls.danmaku != null) {
                            a.playbackControls.danmaku.setPadding(
                                    0,
                                    computeDanmakuTopInsetPx(
                                            view.getWidth(), view.getHeight(), cutoutTop),
                                    0,
                                    0);
                        }
                        return insets;
                    });
            a.root.requestApplyInsets();
        }
        a.playbackControls =
                new PlaybackControls(
                        a, a.playerChrome.dock, a.playerChrome.progress, surface, s, v, ep);
        TouchPlayerGesture.attach(a, surface);
        if (!a.isTvDevice()) {
            if (a.mobilePlayerOverlay != null) {
                a.mobilePlayerOverlay.detach();
            }
            a.mobilePlayerOverlay = new MobilePlayerOverlay(a, s, v, ep);
            if (a.foldableTabletop != null) {
                a.foldableTabletop.detach();
            }
            a.foldableTabletop = new FoldableTabletopController(a, s, v, ep, a.playbackControls);
        }
        final PlaybackControls controls = a.playbackControls;
        a.playbackLayer.addOnLayoutChangeListener(
                (layerView, l, t, r, b, ol, ot, or, ob) -> {
                    int lw = r - l;
                    int lh = b - t;
                    int prevW = or - ol;
                    int prevH = ob - ot;
                    if (lw > 0 && lh > 0 && (lw != prevW || lh != prevH)) {
                        layerView.post(
                                () -> {
                                    if (ticket != a.generation
                                            || a.isFinishing()
                                            || a.playbackControls != controls) {
                                        return;
                                    }
                                    controls.resize(controls.videoWidth, controls.videoHeight);
                                });
                    }
                });
        a.root.addOnLayoutChangeListener(
                (view, l, t, r, b, ol, ot, or, ob) -> {
                    int w = r - l, h = b - t;
                    if (w > 0 && h > 0) {
                        if (!a.isTvDevice()
                                && a.playbackControls != null
                                && a.playbackControls.danmaku != null) {
                            a.playbackControls.danmaku.setPadding(
                                    0, computeDanmakuTopInsetPx(w, h, lastCutoutTopPx[0]), 0, 0);
                        }
                        int prevW = or - ol;
                        int prevH = ob - ot;
                        boolean inPip = a.isInPipModeSafe();
                        boolean deferDims = inPip || !a.foreground || a.isStalePostPipBounds(w, h);
                        boolean viewBoundsChanged = w != prevW || h != prevH;
                        boolean usableChanged =
                                !deferDims && (w != a.usableWidth || h != a.usableHeight);
                        if (usableChanged) {
                            a.usableWidth = w;
                            a.usableHeight = h;
                        }
                        if ((viewBoundsChanged || usableChanged) && (a.foreground || inPip)) {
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
        a.setContentView(a.root);
        if (!a.isTvDevice()) a.root.requestApplyInsets();
        if (liveHandoff != null && liveHandoff.player != null) {
            adoptLiveHandoffInFullscreen(
                    a, s, v, ep, surface, controls, liveHandoff, ticket, sessionId);
        } else {
            attachFullscreenSurfaceAndInit(a, s, v, ep, surface, controls, ticket, sessionId);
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
        } else {
            a.playbackControls.timeline.requestFocus();
            if ("live".equals(s.key)) showControls(a, false);
        }
    }

    /**
     * Swaps ONLY the fullscreen {@link MoviePlayer} engine and its index-0 {@link VideoOutput}
     * surface in place while keeping {@code a.root}, {@link PlayerChrome} (including the drama
     * title), {@link PlaybackControls}, danmaku, and overlays steadily mounted so switching player
     * kernels never flashes or rebuilds the HUD title.
     */
    static boolean swapFullscreenPlayerInPlace(
            final MainActivity a,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Episode ep,
            int resumePosMs,
            boolean clearManualSwitchFlags) {
        if (a == null
                || a.isFinishing()
                || a.current == null
                || !a.current.player
                || a.miniMode
                || a.isCast()
                || a.playbackLayer == null
                || a.playerChrome == null
                || a.playbackControls == null
                || s == null
                || v == null
                || ep == null
                || ep.url == null
                || ep.url.trim().isEmpty()) {
            return false;
        }
        if (ep.media == null) {
            ep.media = new JSONObject();
        }
        if (clearManualSwitchFlags) {
            clearAllManualSwitchFlags(ep.media);
            if (a.activeEpisode != null && a.activeEpisode.media != null) {
                clearAllManualSwitchFlags(a.activeEpisode.media);
            }
        }
        boolean wasPlaying = a.prepared ? a.playing : true;
        SeekCommitGuard guard = SeekCommitGuard.forHost(a);
        guard.onSeekFailedOrCancelled();
        guard.buffering = false;
        guard.pendingStartPaused = !wasPlaying;
        finishSeek(a, false);
        savePlaybackHistory(a, true);

        final int ticket = a.generation;
        final int sessionId = ++a.fullscreenPlaybackSession;
        ISO_PROBE_IN_FLIGHT.remove(a);
        clearFullscreenTasks(a);
        OnlineSubtitleDanmakuService.cancelPendingSelection();
        if (a.playbackControls.subtitle != null) {
            a.playbackControls.subtitle.setCues(Collections.emptyList());
        }

        if (a.player != null) {
            MoviePlayer outgoing = a.player;
            a.player = null;
            try {
                PlaybackEngineCleanup.release(outgoing);
            } catch (Exception error) {
                AppLog.w("PlaybackController", "in-place player.release failed", error);
            }
        }
        a.prepared = false;
        a.playing = false;
        a.syncAutoPip();
        a.resumeAt = Math.max(0, resumePosMs);
        VideoOutput.setWindowHdrMode(a, false);
        a.playerChrome.setHdrSurfaceActive(false);

        boolean softwareVideoActive =
                a.prefs.getInt(Prefs.DECODER_MODE, 0) == 2
                        || (ep.media.optBoolean("_softwareFallback")
                                && ep.media.optInt("_fallbackMode", 2) == 2);
        int swapEngPref = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        boolean proactiveDoviMpv =
                (swapEngPref == ENGINE_MEDIA3 || swapEngPref == ENGINE_MPV)
                        && !deviceSupportsNativeDolbyVision(a)
                        && isLikelyDolbyVisionMedia(
                                ep.url,
                                ep.name,
                                a.activeLine != null ? a.activeLine.name : "",
                                v != null ? v.title : "",
                                v != null ? v.remarks : "");
        boolean mpvPlanned =
                isMpvPlannedForVideoOutput(
                        swapEngPref,
                        ep.media,
                        ep.url,
                        MpvPlayer.isAvailable(),
                        proactiveDoviMpv,
                        BlurayIsoProxy.isIsoTarget(ep.url, ep)
                                || requiresMpvForBlurayOrM2ts(ep.url, null, ep));
        boolean useCompatibleOutput =
                shouldUseCompatibleVideoOutput(
                        a.prefs.getInt(Prefs.VIDEO_OUTPUT, VideoOutput.defaultMode(a)),
                        softwareVideoActive,
                        mpvPlanned);

        final PlaybackControls controls = a.playbackControls;
        VideoOutput oldSurface = controls.surface;
        if (oldSurface != null) {
            oldSurface.listen(null);
            if (oldSurface.getParent() == a.playbackLayer) {
                a.playbackLayer.removeView(oldSurface);
            }
            oldSurface.release();
        }
        VideoOutput freshSurface = new VideoOutput(a, useCompatibleOutput);
        a.playbackLayer.addView(
                freshSurface, 0, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        controls.replaceSurface(freshSurface);
        TouchPlayerGesture.attach(a, freshSurface);
        controls.updateLabels();
        if (a.playStatus != null) {
            a.playStatus.setText("正在切换播放器内核…");
        }
        attachFullscreenSurfaceAndInit(a, s, v, ep, freshSurface, controls, ticket, sessionId);
        return true;
    }

    private static void adoptLiveHandoffInFullscreen(
            final MainActivity a,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Episode ep,
            final VideoOutput surface,
            final PlaybackControls controls,
            final LivePlayerHandoff handoff,
            final int ticket,
            final int sessionId) {
        final MoviePlayer ready = handoff.player;
        a.player = ready;
        a.prepared = true;
        a.playing = handoff.playing;
        controls.updateLabels();
        String playUrl = ep != null && ep.url != null ? ep.url : "";
        bindFullscreenRuntimeListeners(
                a, s, v, ep, surface, controls, ready, playUrl, ticket, sessionId);

        if (ready instanceof MpvPlayer) {
            ((MpvPlayer) ready).armSurfaceReattachOnResize();
        }
        surface.listen(
                new VideoOutput.Listener() {
                    public void available(Surface value) {
                        if (!isFullscreenSessionActive(a, ticket, sessionId) || a.player != ready)
                            return;
                        ready.setSurface(value);
                        if (surface.getWidth() > 0 && surface.getHeight() > 0) {
                            ready.setSurfaceSize(surface.getWidth(), surface.getHeight());
                        }
                    }

                    public void resized(int width, int height) {
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player == ready) {
                            ready.setSurfaceSize(width, height);
                        }
                    }

                    public void framePresented() {
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player == ready) {
                            ready.onSurfaceFramePresented();
                        }
                    }

                    public void visibilityChanged(boolean visible) {
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player == ready) {
                            ready.onSurfaceVisibilityChanged(visible);
                        }
                    }

                    public void destroyed() {
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player == ready) {
                            ready.setSurface(null);
                        }
                    }
                });

        boolean hdr = handoff.hdrVideo || ready.isHdrVideo();
        boolean hdrSurface = hdr && surface.usesSurfaceView() && ready.outputsHdrSurface();
        surface.setHdrContent(hdr);
        VideoOutput.setWindowHdrMode(a, hdrSurface);
        if (a.playerChrome != null) {
            a.playerChrome.setHdrSurfaceActive(hdrSurface);
            a.playerChrome.setLoading(false);
        }
        SeekCommitGuard guard = SeekCommitGuard.forHost(a);
        guard.pendingStartPaused = false;
        boolean handedOffBuffering = false;
        try {
            handedOffBuffering = ready.isBuffering();
        } catch (Throwable ignored) {
        }
        guard.buffering = handedOffBuffering;
        guard.reset(Math.max(0, ready.getCurrentPosition()));

        boolean shouldPlay = a.foreground && handoff.playing;
        a.playing = shouldPlay;
        if (shouldPlay && !ready.isPlaying()) {
            try {
                ready.start();
            } catch (Exception ignored) {
            }
        } else if (!shouldPlay && ready.isPlaying()) {
            try {
                ready.pause();
            } catch (Exception ignored) {
            }
        }
        if ("live".equals(s.key) && shouldPlay) {
            if (handedOffBuffering) {
                armFullscreenLiveStallWatchdog(a, ticket, sessionId, s, v, ep, ready, false);
            } else {
                scheduleFullscreenLiveHealthyReset(a, ticket, sessionId, ready, ep);
            }
        }
        controls.prepared(true);
        int vw = handoff.videoWidth > 0 ? handoff.videoWidth : ready.getVideoWidth();
        int vh = handoff.videoHeight > 0 ? handoff.videoHeight : ready.getVideoHeight();
        if (vw > 0 && vh > 0) {
            controls.resize(vw, vh);
        }
        savePlaybackHistoryOnPrepared(a);
        if (a.playStatus != null) {
            a.playStatus.setText(
                    shouldPlay
                            ? (a.isTvDevice()
                                    ? "正在播放 · 确认暂停 · 上下键显示工具条"
                                    : "正在播放 · 双击暂停 · 左右滑快进 · 上下滑调亮度音量")
                            : (a.isTvDevice() ? "已暂停 · 按确认继续" : "已暂停 · 双击继续"));
        }
        clock(a, ticket, sessionId);
        if (a.foreground) {
            if (a.playerLocked) {
                showControls(a, false);
            } else {
                scheduleHide(a);
            }
        }
    }

    private static void attachFullscreenSurfaceAndInit(
            final MainActivity a,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Episode ep,
            final VideoOutput surface,
            final PlaybackControls controls,
            final int ticket,
            final int sessionId) {
        final boolean useSystemBackend =
                ep.media.optBoolean("_systemFallback")
                        || a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) == 1;
        final VideoOutput[] currentSurface = {surface};
        final Surface[] activeSurface = new Surface[1];
        final boolean[] initDispatched = new boolean[1];
        final VideoOutput.Listener[] surfaceListenerRef = {null};
        final Runnable launchPlayerInit =
                () -> {
                    if (initDispatched[0] || !isFullscreenSessionActive(a, ticket, sessionId))
                        return;
                    initDispatched[0] = true;
                    final Cms.Line lineSnap = a.activeLine;
                    final String lineNameSnap =
                            lineSnap != null && lineSnap.name != null ? lineSnap.name : "";
                    final String lineRawNameSnap = lineSnap != null ? lineSnap.rawName() : "";
                    a.fullscreenPreparation.submit(
                            PLAYER_INIT,
                            () -> {
                                try {
                                    final Map<String, String> mediaHeaders =
                                            Cms.inheritedHeaders(s.api, ep.url, s.headers);
                                    Cms.mergeHeaders(mediaHeaders, ep.headers);
                                    int engPref = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
                                    final String playUrl = preparePlayUrl(a, s, ep, mediaHeaders);
                                    annotateLocalHlsMpvCompatibility(playUrl, ep.media);
                                    annotateDashMpvCompatibility(ep.url, playUrl, ep.media);
                                    annotateBlurayIsoPreflight(ep.url, playUrl, ep);
                                    annotateDolbyVisionPreflight(
                                            playUrl,
                                            ep.name,
                                            lineNameSnap,
                                            v != null ? v.title : "",
                                            v != null ? v.remarks : "",
                                            ep.media,
                                            deviceSupportsNativeDolbyVision(a));
                                    final EnginePlan plan =
                                            planEngine(engPref, ep.media, MpvPlayer.isAvailable());
                                    commitPreparedLaunchOnMain(
                                            a.ui::post,
                                            () -> isFullscreenSessionActive(a, ticket, sessionId),
                                            () -> {
                                                if (useSystemBackend
                                                        && (activeSurface[0] == null
                                                                || !activeSurface[0].isValid())) {
                                                    initDispatched[0] = false;
                                                    return null;
                                                }
                                                try {
                                                    if (ep.name != null && !ep.name.isEmpty()) {
                                                        ep.media.put("_episodeName", ep.name);
                                                    }
                                                    if (!lineNameSnap.isEmpty()) {
                                                        ep.media.put("_lineName", lineNameSnap);
                                                    }
                                                    if (!lineRawNameSnap.isEmpty()) {
                                                        ep.media.put(
                                                                "_lineRawName", lineRawNameSnap);
                                                    }
                                                    if (s != null) {
                                                        if (s.key != null && !s.key.isEmpty()) {
                                                            ep.media.put("_siteKey", s.key);
                                                        }
                                                        if (s.name != null && !s.name.isEmpty()) {
                                                            ep.media.put("_siteName", s.name);
                                                        }
                                                        if (s.api != null
                                                                && s.api.startsWith("csp_")) {
                                                            ep.media.put("_siteApi", s.api);
                                                        }
                                                    }
                                                    if (v != null
                                                            && v.title != null
                                                            && !v.title.isEmpty()) {
                                                        ep.media.put("_videoTitle", v.title);
                                                    }
                                                } catch (Exception ignored) {
                                                }
                                                MoviePlayer[] created = new MoviePlayer[1];
                                                EnginePlan actualPlan =
                                                        createPlayerWithPlan(a, ep, plan, created);
                                                final MoviePlayer ready = created[0];
                                                try {
                                                    if (engPref == ENGINE_MPV
                                                            && actualPlan.engine == ENGINE_MEDIA3) {
                                                        ep.media.put(
                                                                MEDIA_KEY_SINGLE_PLAY_FALLBACK_FROM_MPV,
                                                                true);
                                                    } else {
                                                        ep.media.remove(
                                                                MEDIA_KEY_SINGLE_PLAY_FALLBACK_FROM_MPV);
                                                    }
                                                } catch (Exception ignored) {
                                                }
                                                try {
                                                    if (!actualPlan.fallbackReason.isEmpty()) {
                                                        AppLog.i(
                                                                "PlaybackController",
                                                                "Engine fallback ("
                                                                        + actualPlan.engineLabel
                                                                        + "): "
                                                                        + actualPlan
                                                                                .fallbackReason);
                                                        if (a.isTvDevice()
                                                                || (plan.engine != actualPlan.engine
                                                                        && a.foreground))
                                                            a.toast(actualPlan.fallbackReason);
                                                    }
                                                    ready.configureDefaultAudio();
                                                    ready.setDataSource(
                                                            a, Uri.parse(playUrl), mediaHeaders);
                                                    ready.setOptions(ep.media);
                                                } catch (Throwable setupErr) {
                                                    try {
                                                        ready.release();
                                                    } catch (Exception ignored) {
                                                    }
                                                    throw setupErr;
                                                }
                                                try {
                                                    a.player = ready;
                                                    if (ready instanceof MpvPlayer
                                                            && currentSurface[0] != null
                                                            && currentSurface[0].usesSurfaceView()
                                                            && a.playbackLayer != null) {
                                                        VideoOutput oldVo = currentSurface[0];
                                                        oldVo.listen(null);
                                                        if (oldVo.getParent() == a.playbackLayer) {
                                                            a.playbackLayer.removeView(oldVo);
                                                        }
                                                        oldVo.release();
                                                        activeSurface[0] = null;
                                                        VideoOutput freshVo =
                                                                new VideoOutput(a, true);
                                                        currentSurface[0] = freshVo;
                                                        a.playbackLayer.addView(
                                                                freshVo,
                                                                0,
                                                                new FrameLayout.LayoutParams(
                                                                        -1, -1, Gravity.CENTER));
                                                        controls.replaceSurface(freshVo);
                                                        TouchPlayerGesture.attach(a, freshVo);
                                                        if (surfaceListenerRef[0] != null) {
                                                            freshVo.listen(surfaceListenerRef[0]);
                                                        }
                                                    }
                                                    controls.updateLabels();
                                                    VideoOutput boundVo = currentSurface[0];
                                                    if (activeSurface[0] != null
                                                            && activeSurface[0].isValid()) {
                                                        ready.setSurface(activeSurface[0]);
                                                        if (boundVo != null
                                                                && boundVo.getWidth() > 0
                                                                && boundVo.getHeight() > 0) {
                                                            ready.setSurfaceSize(
                                                                    boundVo.getWidth(),
                                                                    boundVo.getHeight());
                                                        }
                                                    }
                                                    bindFullscreenRuntimeListeners(
                                                            a, s, v, ep, boundVo, controls, ready,
                                                            playUrl, ticket, sessionId);
                                                    a.playStatus.setText("正在加载播放…");
                                                    ready.setHlsResumeHint(a.resumeAt);
                                                    ready.prepareAsync();
                                                } catch (Throwable prepErr) {
                                                    detachAllPlayerListeners(ready);
                                                    try {
                                                        ready.setSurface(null);
                                                    } catch (Throwable ignored) {
                                                    }
                                                    try {
                                                        ready.release();
                                                    } catch (Throwable ignored) {
                                                    }
                                                    if (a.player == ready) {
                                                        a.player = null;
                                                    }
                                                    throw prepErr;
                                                }
                                                if ("live".equals(s.key)) {
                                                    armFullscreenLiveStallWatchdog(
                                                            a, ticket, sessionId, s, v, ep, ready,
                                                            true);
                                                } else {
                                                    String fsDrive =
                                                            a.activeLine != null
                                                                    ? NetdiskStore
                                                                            .detectDriveKeyFromLineName(
                                                                                    a.activeLine
                                                                                            .rawName())
                                                                    : "";
                                                    boolean fsIso =
                                                            BlurayIsoProxy.isIsoTarget(ep.url, ep)
                                                                    || playUrl.contains("/bluray/");
                                                    long prepareTimeoutMs =
                                                            resolveVodPrepareTimeoutMs(
                                                                    fsDrive,
                                                                    "baidu".equals(fsDrive),
                                                                    fsIso);
                                                    if (prepareTimeoutMs > 0L
                                                            && !a.prepared
                                                            && a.player == ready
                                                            && isFullscreenSessionActive(
                                                                    a, ticket, sessionId)) {
                                                        a.fullscreenPreparation.watch(
                                                                a.ui,
                                                                () -> {
                                                                    if (!isFullscreenSessionActive(
                                                                                    a, ticket,
                                                                                    sessionId)
                                                                            || a.prepared
                                                                            || a.player != ready
                                                                            || isFullscreenIsoProbeInFlight(
                                                                                    a, ready)) {
                                                                        return;
                                                                    }
                                                                    if (tryAdvanceQualityOrLiveStream(
                                                                            a, ticket, sessionId, s,
                                                                            v, ep)) {
                                                                        return;
                                                                    }
                                                                    try {
                                                                        ready.release();
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    if (a.player == ready) {
                                                                        a.player = null;
                                                                    }
                                                                    BlurayIsoProxy
                                                                            .releaseInactiveLeases(
                                                                                    a);
                                                                    if (a.playerChrome != null) {
                                                                        a.playerChrome.setLoading(
                                                                                false);
                                                                    }
                                                                    a.playStatus.setText(
                                                                            "线路加载超时，请点击重试或切换线路");
                                                                    showControls(a, true);
                                                                },
                                                                prepareTimeoutMs);
                                                    }
                                                }
                                                return ready;
                                            },
                                            ex -> {
                                                AppLog.w(
                                                        "PlaybackController",
                                                        "player init failed",
                                                        ex);
                                                if (a.playerChrome != null) {
                                                    a.playerChrome.setLoading(false);
                                                }
                                                a.playStatus.setText(a.message(ex));
                                                showControls(a, true);
                                            });
                                } catch (Exception ex) {
                                    AppLog.w("PlaybackController", "player prepare failed", ex);
                                    a.ui.post(
                                            () -> {
                                                if (isFullscreenSessionActive(
                                                        a, ticket, sessionId)) {
                                                    if (a.playerChrome != null)
                                                        a.playerChrome.setLoading(false);
                                                    a.playStatus.setText(a.message(ex));
                                                    showControls(a, true);
                                                }
                                            });
                                }
                            });
                };
        VideoOutput.Listener surfaceListener =
                new VideoOutput.Listener() {
                    public void available(Surface value) {
                        activeSurface[0] = value;
                        if (!isFullscreenSessionActive(a, ticket, sessionId)) return;
                        if (a.player != null) {
                            a.player.setSurface(value);
                            VideoOutput vo = currentSurface[0];
                            if (vo != null && vo.getWidth() > 0 && vo.getHeight() > 0) {
                                a.player.setSurfaceSize(vo.getWidth(), vo.getHeight());
                            }
                            return;
                        }
                        launchPlayerInit.run();
                    }

                    public void resized(int width, int height) {
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player != null) {
                            a.player.setSurfaceSize(width, height);
                        }
                    }

                    public void framePresented() {
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player != null) {
                            a.player.onSurfaceFramePresented();
                        }
                    }

                    public void visibilityChanged(boolean visible) {
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player != null) {
                            a.player.onSurfaceVisibilityChanged(visible);
                        }
                    }

                    public void destroyed() {
                        activeSurface[0] = null;
                        if (isFullscreenSessionActive(a, ticket, sessionId) && a.player != null) {
                            a.player.setSurface(null);
                        }
                    }
                };
        surfaceListenerRef[0] = surfaceListener;
        surface.listen(surfaceListener);
        if (!useSystemBackend) {
            launchPlayerInit.run();
        }
    }

    private static void bindFullscreenRuntimeListeners(
            final MainActivity a,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Episode ep,
            final VideoOutput surface,
            final PlaybackControls controls,
            final MoviePlayer ready,
            final String playUrl,
            final int ticket,
            final int sessionId) {
        final int preparedLine =
                "live".equals(s.key) && a.liveSession != null
                        ? a.liveSession.currentStreamIndex
                        : -1;
        ready.bindSubtitles(
                controls.subtitle,
                text -> {
                    if (ticket == a.generation) {
                        controls.lastSubtitle = String.valueOf(text);
                    }
                });
        ready.setOnTextTracksChangedListener(
                () -> {
                    if (ticket == a.generation
                            && a.player == ready
                            && a.playbackControls == controls) {
                        controls.onPlayerTextTracksChanged();
                    }
                });
        ready.setOnAudioTracksChangedListener(
                () -> {
                    if (ticket == a.generation
                            && a.player == ready
                            && a.playbackControls == controls) {
                        controls.onPlayerAudioTracksChanged();
                    }
                });
        ready.setOnHdrChangedListener(
                hdr -> {
                    if (ticket != a.generation || a.player != ready || a.isFinishing()) return;
                    boolean hdrSurface =
                            hdr && surface.usesSurfaceView() && ready.outputsHdrSurface();
                    surface.setHdrContent(hdr);
                    VideoOutput.setWindowHdrMode(a, hdrSurface);
                    if (a.playerChrome != null) {
                        a.playerChrome.setHdrSurfaceActive(hdrSurface);
                    }
                });
        MoviePlayer.OnBufferingListener buffering =
                buf -> {
                    if (isFullscreenSessionActive(a, ticket, sessionId) && a.player == ready) {
                        SeekCommitGuard.forHost(a).buffering = buf;
                        if (s != null && !"live".equals(s.key))
                            MobileVodRecovery.event(
                                    a,
                                    ready,
                                    s,
                                    buf,
                                    () ->
                                            isFullscreenSessionActive(a, ticket, sessionId)
                                                    && a.player == ready
                                                    && a.foreground
                                                    && a.prepared
                                                    && a.playing
                                                    && !SeekCommitGuard.forHost(a).isPendingSeek(),
                                    () -> {
                                        if (!MobileVodRecovery.budget(
                                                        ep,
                                                        android.os.SystemClock.elapsedRealtime(),
                                                        false)
                                                || v == null
                                                || v.lines == null
                                                || a.activeLine == null) return;
                                        java.util.Set<String> seen =
                                                PlaybackLineSelection.tried(ep, a.activeLine);
                                        MobileLineJournal.observe(
                                                a, ready, s.key, v.id, a.activeLine, ep.name, 2);
                                        for (Cms.Line alt :
                                                MobileLineJournal.ranked(
                                                        a, s, v, a.activeLine, ep, v.lines)) {
                                            if (alt == a.activeLine
                                                    || seen.contains(
                                                            PlaybackLineSelection.lineKey(alt)))
                                                continue;
                                            Cms.Episode candidate =
                                                    PlaybackLineSelection.sibling(
                                                            alt,
                                                            a.activeLine,
                                                            a.activeEpisode == null
                                                                    ? ep
                                                                    : a.activeEpisode);
                                            if (candidate == null
                                                    || !canAutoHopToLine(a, s, alt, candidate))
                                                continue;
                                            PlaybackLineSelection.markHop(
                                                    ep, a.activeLine, candidate);
                                            MobileVodRecovery.mark(candidate);
                                            a.resumeAt =
                                                    MobileTransferClock.confirmed(
                                                            ep,
                                                            candidate,
                                                            ready.getCurrentPosition(),
                                                            ready.getDuration());
                                            a.toast("线路持续卡顿，切换至 " + alt.name);
                                            rememberEpisodeOnBackStack(a, alt, candidate);
                                            resolveWithinRequest(a, s, v, alt, candidate);
                                            return;
                                        }
                                    });
                        if ("live".equals(s.key)) {
                            if (buf) {
                                cancelFullscreenLiveHealthyReset(a);
                                if (a.prepared && a.playing) {
                                    armFullscreenLiveStallWatchdog(
                                            a, ticket, sessionId, s, v, ep, ready, false);
                                }
                            } else if (a.prepared) {
                                cancelFullscreenLiveStallWatchdog(a);
                                if (a.playing) {
                                    scheduleFullscreenLiveHealthyReset(
                                            a, ticket, sessionId, ready, ep);
                                }
                            }
                        }
                    }
                };
        ready.setOnBufferingListener(buffering);
        if (ready.isBuffering()) buffering.onBufferingChanged(true);
        ready.setOnPreparedListener(
                mp -> {
                    if (!isFullscreenSessionActive(a, ticket, sessionId) || a.player != ready)
                        return;
                    if (ep.media != null
                            && ep.media.has("_liveAttemptId")
                            && !LiveController.ownsLiveAttempt(a, ep)) return;
                    a.fullscreenPreparation.clear(a.ui);
                    cancelFullscreenLiveStallWatchdog(a);
                    if ("live".equals(s.key)) {
                        scheduleFullscreenLiveHealthyReset(a, ticket, sessionId, ready, ep);
                    }
                    if (a.historyRecovery != null
                            && !CatalogScreen.acceptHistoryPreparation(
                                    a,
                                    s,
                                    v,
                                    mp.getDuration(),
                                    android.os.SystemClock.elapsedRealtime())) {
                        a.player = null;
                        PlaybackEngineCleanup.release(ready);
                        return;
                    }
                    a.prepared = true;
                    if (!MobileTransferClock.acceptsTransfer(ep, mp.getDuration())) {
                        a.resumeAt = 0;
                        if (a.playingBookmark != null) {
                            a.playingBookmark.position = 0;
                            a.playingBookmark.resumeFloor = 0;
                            a.playingBookmark.resumeAnchor = null;
                        }
                        android.widget.Toast.makeText(
                                        a, "两条线路时长差异过大，未沿用原播放时间", android.widget.Toast.LENGTH_LONG)
                                .show();
                    }
                    a.historyFallbackInFlight = false;
                    a.historyFallbackBookmark = null;
                    CatalogScreen.historyStartupPrepared(a, s);
                    if (a.migratingHistoryOldKey != null) {
                        String oldKey = a.migratingHistoryOldKey;
                        a.migratingHistoryOldKey = null;
                        if (a.playingBookmark == null || !oldKey.equals(a.playingBookmark.key())) {
                            CloudSyncDialog.removeHistoryWithTombstone(a, oldKey, null);
                        }
                    }
                    boolean hdr = mp.isHdrVideo();
                    boolean hdrSurface = hdr && surface.usesSurfaceView() && mp.outputsHdrSurface();
                    surface.setHdrContent(hdr);
                    VideoOutput.setWindowHdrMode(a, hdrSurface);
                    if (a.playerChrome != null) {
                        a.playerChrome.setHdrSurfaceActive(hdrSurface);
                        a.playerChrome.setLoading(false);
                    }
                    SeekCommitGuard guard = SeekCommitGuard.forHost(a);
                    boolean startPaused = guard.pendingStartPaused;
                    guard.pendingStartPaused = false;
                    boolean shouldPlay = a.foreground && !startPaused;
                    a.playing = shouldPlay;
                    guard.buffering = false;
                    guard.reset(Math.max(0, mp.getCurrentPosition()));
                    if (shouldPlay) {
                        mp.start();
                        if (preparedLine >= 0)
                            LiveController.rememberPreparedLive(a, ep, preparedLine);
                    } else {
                        mp.pause();
                    }
                    controls.prepared();
                    if (!"live".equals(s.key)
                            && a.foreground
                            && !ep.media.optBoolean("_dvColorWarned")) {
                        String dvEpName =
                                ep.media.optString("_episodeName", ep.name != null ? ep.name : "");
                        String dvLineName =
                                ep.media.optString(
                                        "_lineName",
                                        a.activeLine != null && a.activeLine.name != null
                                                ? a.activeLine.name
                                                : "");
                        if (MoviePlayer.looksLikeTranscodedDolbyVisionColorRisk(
                                dvEpName, dvLineName, mp.activeVideoMimeType())) {
                            try {
                                ep.media.put("_dvColorWarned", true);
                            } catch (Exception ignored) {
                            }
                            a.toast("纯杜比视界片源经转码易偏色，建议选 HDR10 / SDR / DV+HDR 片源");
                        }
                    }
                    savePlaybackHistoryOnPrepared(a);
                    a.playStatus.setText(
                            a.foreground
                                    ? ("live".equals(s.key)
                                            ? (a.isTvDevice()
                                                    ? "正在直播 · 上下换台 · 菜单键工具条"
                                                    : "正在直播 · 单击显示选台工具栏")
                                            : (a.isTvDevice()
                                                    ? "正在播放 · 确认暂停 · 上下键显示工具条"
                                                    : "正在播放 · 双击暂停 · 左右滑快进 · 上下滑调亮度音量"))
                                    : (a.isTvDevice() ? "已暂停 · 按确认继续" : "已暂停 · 双击继续"));
                    clock(a, ticket, sessionId);
                    if (a.changingMiniEpisode) {
                        a.changingMiniEpisode = false;
                        minimizePlayback(a);
                    } else if (a.foreground) {
                        if (a.playerLocked) {
                            showControls(a, false);
                        } else if ("live".equals(s.key)) {
                            showControls(a, false);
                            a.toast(
                                    "频道 "
                                            + (a.liveSession == null
                                                    ? ""
                                                    : (a.liveSession.index + 1) + " · ")
                                            + v.title);
                        } else scheduleHide(a);
                    }
                });
        ready.setOnVideoSizeChangedListener(
                (mp, w, h) -> {
                    if (ticket == a.generation && a.player == ready) {
                        if (w > 0 && h > 0 && mp.isHdrVideo()) {
                            boolean hdrSurface =
                                    surface.usesSurfaceView() && mp.outputsHdrSurface();
                            surface.setHdrContent(true);
                            VideoOutput.setWindowHdrMode(a, hdrSurface);
                            if (a.playerChrome != null) {
                                a.playerChrome.setHdrSurfaceActive(hdrSurface);
                            }
                        }
                        controls.resize(w, h);
                        if ("live".equals(s.key) && w > 0 && h > 0 && a.prefs != null) {
                            String updated =
                                    LiveQualityPolicy.recordStreamSuccess(
                                            a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                                            ep.url,
                                            w,
                                            h,
                                            (int) mp.getFirstFrameMs(),
                                            System.currentTimeMillis());
                            a.prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, updated).apply();
                        }
                    }
                });
        ready.setOnCompletionListener(
                mp -> {
                    if (ticket != a.generation
                            || sessionId != a.fullscreenPlaybackSession
                            || a.player != ready) return;
                    cancelFullscreenLiveStallWatchdog(a);
                    cancelFullscreenLiveHealthyReset(a);
                    if ("live".equals(s.key)
                            && tryAdvanceQualityOrLiveStream(a, ticket, sessionId, s, v, ep)) {
                        return;
                    }
                    if (a.markerHost != null) a.markerHost.abort();
                    int curPos = ready.getCurrentPosition();
                    int curDur = ready.getDuration();
                    if (curDur <= 0
                            && a.playingBookmark != null
                            && a.playingBookmark.duration > 0) {
                        curDur = a.playingBookmark.duration;
                    }
                    int eofRetries =
                            Math.max(
                                    ep.media.optInt("_eofReconnectCount", 0),
                                    a.activeEpisode != null && a.activeEpisode.media != null
                                            ? a.activeEpisode.media.optInt("_eofReconnectCount", 0)
                                            : 0);
                    if (MoviePlayer.isPrematureProgressiveEnd("live".equals(s.key), curPos, curDur)
                            && !MobileDownloads.DOWNLOAD_SITE_KEY.equals(s.key)
                            && eofRetries < 3
                            && a.activeLine != null
                            && a.activeEpisode != null) {
                        try {
                            ep.media.put("_eofReconnectCount", eofRetries + 1);
                            if (a.activeEpisode.media != null) {
                                a.activeEpisode.media.put("_eofReconnectCount", eofRetries + 1);
                            }
                        } catch (Exception ignored) {
                        }
                        a.resumeAt = curPos;
                        if (a.isTvDevice()) a.toast("网络波动，正在断点续连…");
                        a.playStatus.setText("网络中断，正在断点续连…");
                        final Cms.Line retryLine = a.activeLine;
                        final Cms.Episode retryEp = a.activeEpisode;
                        a.ui.postDelayed(
                                () -> {
                                    if (isFullscreenRetrySessionActive(
                                            a, ticket, sessionId, retryLine, retryEp)) {
                                        resolveWithinRequest(a, s, v, retryLine, retryEp);
                                    }
                                },
                                450L);
                        return;
                    }
                    if (!"live".equals(s.key) && curDur > 0 && curPos >= curDur - 1500)
                        ViewingLibrary.observeFrame(a, s.key, v.id, ep.name, ready, true);
                    if (a.playingBookmark != null) {
                        if (curDur > 0) {
                            a.playingBookmark.duration = curDur;
                            a.playingBookmark.position =
                                    Math.max(a.playingBookmark.position, curDur);
                        } else if (a.playingBookmark.position <= 0) {
                            a.playingBookmark.position = 1000;
                        }
                    }
                    savePlaybackHistory(a, true);
                    a.playing = false;
                    a.syncAutoPip();
                    stopEmbySession(a);
                    a.playStatus.setText("播放结束");
                    controls.completed();
                });
        final boolean[] renewing = {false};
        ready.setOnErrorListener(
                (mp, what, extra) -> {
                    if (renewing[0]
                            || ticket != a.generation
                            || sessionId != a.fullscreenPlaybackSession
                            || a.player != ready
                            || isFullscreenIsoProbeInFlight(a, ready)) return true;
                    String libraryHold = MobileVodRecovery.holdMessage(a, s, mp, what);
                    if (libraryHold != null) {
                        a.playStatus.setText(libraryHold);
                        a.toast(libraryHold);
                        return true;
                    }
                    cancelFullscreenLiveStallWatchdog(a);
                    cancelFullscreenLiveHealthyReset(a);
                    if (a.markerHost != null) a.markerHost.abort();
                    final int reportedPos = mp.getCurrentPosition();
                    final int currentPos =
                            recoveryPosition(
                                    a.prepared || "live".equals(s.key), reportedPos, a.resumeAt);
                    final boolean rejected =
                            s.key.startsWith("ct@")
                                    && !s.isNetdiskSite()
                                    && PlaybackFailure.rejectedAtStart(
                                            what, mp.libraryHttpStatus(), a.prepared);
                    final boolean unavailable = MobileVodRecovery.missingStream(s, mp) || rejected;
                    AppLog.w(
                            "PlaybackController",
                            "playerPage error what="
                                    + what
                                    + " extra="
                                    + extra
                                    + " engine="
                                    + mp.getClass().getSimpleName(),
                            null);
                    final Runnable continueErrorHandling =
                            () -> {
                                if (ticket != a.generation
                                        || sessionId != a.fullscreenPlaybackSession
                                        || a.player != ready) {
                                    return;
                                }
                                if (!unavailable
                                        && !"live".equals(s.key)
                                        && !MobileDownloads.DOWNLOAD_SITE_KEY.equals(s.key)
                                        && ((what >= 2000 && what < 3000 && what != 2003)
                                                || (ready instanceof MpvPlayer && what == -1))
                                        && (reportedPos > 0
                                                || (a.activeLine != null
                                                        && !NetdiskStore.detectLineDriveKey(
                                                                        a.activeLine)
                                                                .isEmpty()))
                                        && a.activeLine != null
                                        && a.activeEpisode != null) {
                                    int ioRetries =
                                            Math.max(
                                                    ep.media.optInt("_ioReconnectCount", 0),
                                                    a.activeEpisode.media != null
                                                            ? a.activeEpisode.media.optInt(
                                                                    "_ioReconnectCount", 0)
                                                            : 0);
                                    if (ioRetries < 2) {
                                        try {
                                            ep.media.put("_ioReconnectCount", ioRetries + 1);
                                            if (a.activeEpisode.media != null) {
                                                a.activeEpisode.media.put(
                                                        "_ioReconnectCount", ioRetries + 1);
                                            }
                                        } catch (Exception ignored) {
                                        }
                                        a.resumeAt = currentPos;
                                        if (a.isTvDevice()) a.toast("连接波动，正在刷新播放链接并续播…");
                                        a.playStatus.setText("连接波动，正在刷新播放链接…");
                                        final Cms.Line retryLine = a.activeLine;
                                        final Cms.Episode retryEp = a.activeEpisode;
                                        a.ui.postDelayed(
                                                () -> {
                                                    if (isFullscreenRetrySessionActive(
                                                            a, ticket, sessionId, retryLine,
                                                            retryEp)) {
                                                        resolveWithinRequest(
                                                                a, s, v, retryLine, retryEp);
                                                    }
                                                },
                                                500L);
                                        return;
                                    }
                                }
                                boolean autoSwitchKernel = shouldAutoSwitchKernel(a);
                                if (!unavailable
                                        && autoSwitchKernel
                                        && what != MpvPlayer.ERROR_WHAT_VIDEO_FREEZE
                                        && what != MpvPlayer.ERROR_WHAT_FD_LEAK
                                        && !"live".equals(s.key)
                                        && wasLoopbackCacheOrHlsUrl(playUrl)
                                        && ep.media != null
                                        && !ep.media.optBoolean(MEDIA_KEY_DIRECT_URL_FALLBACK)
                                        && a.activeLine != null
                                        && a.activeEpisode != null) {
                                    try {
                                        ep.media.put(MEDIA_KEY_DIRECT_URL_FALLBACK, true);
                                        clearTransientFallbackFlags(ep.media);
                                    } catch (Exception ignored) {
                                    }
                                    a.resumeAt =
                                            resolveFallbackResumePosition(
                                                    currentPos,
                                                    a.playingBookmark != null
                                                            ? a.playingBookmark.position
                                                            : 0,
                                                    a.resumeAt);
                                    if (a.isTvDevice()) a.toast("本地代理异常，已切换直连播放");
                                    a.playStatus.setText("本地代理异常，正在切换直连播放…");
                                    final Cms.Line retryLine = a.activeLine;
                                    final Cms.Episode retryEp = a.activeEpisode;
                                    final int retryPos = a.resumeAt;
                                    a.ui.post(
                                            () -> {
                                                if (isFullscreenRetrySessionActive(
                                                        a, ticket, sessionId, retryLine, retryEp)) {
                                                    if (!swapFullscreenPlayerInPlace(
                                                            a, s, v, ep, retryPos, false)) {
                                                        playerPage(a, s, v, ep);
                                                    }
                                                }
                                            });
                                    return;
                                }
                                int bookmarkPos =
                                        a.playingBookmark != null ? a.playingBookmark.position : 0;
                                if (mp instanceof MpvPlayer && what == -2) {
                                    try {
                                        ep.media.put(
                                                MEDIA_KEY_MPV_FREEZE_FROM_HWDEC,
                                                ((MpvPlayer) mp).currentHwdecForFreezeRetry());
                                    } catch (Exception ignored) {
                                    }
                                }
                                FullscreenFallbackAction kernelAction =
                                        unavailable
                                                ? FullscreenFallbackAction.NONE
                                                : decideFullscreenKernelFallback(
                                                        mp instanceof MpvPlayer,
                                                        what,
                                                        a.prefs.getInt(Prefs.DECODER_MODE, 0),
                                                        a.prefs.getInt(Prefs.PLAYER_ENGINE, 0),
                                                        ep.media,
                                                        mp.isUnsupportedDolbyVisionProfile5(),
                                                        mp.softFallbackMode(),
                                                        currentPos,
                                                        bookmarkPos,
                                                        a.resumeAt,
                                                        autoSwitchKernel,
                                                        MpvPlayer.isAvailable());
                                if (kernelAction.action != FullscreenFallbackAction.ACTION_NONE) {
                                    a.resumeAt = kernelAction.resumeAtMs;
                                    a.playStatus.setText(kernelAction.statusText);
                                    final Cms.Line retryLine = a.activeLine;
                                    final Cms.Episode retryEp = a.activeEpisode;
                                    final int retryPos = kernelAction.resumeAtMs;
                                    Runnable runFallback =
                                            () -> {
                                                if (isFullscreenRetrySessionActive(
                                                        a, ticket, sessionId, retryLine, retryEp)) {
                                                    if (!swapFullscreenPlayerInPlace(
                                                            a, s, v, ep, retryPos, false)) {
                                                        playerPage(a, s, v, ep);
                                                    }
                                                }
                                            };
                                    if (kernelAction.delayMs > 0L) {
                                        a.ui.postDelayed(runFallback, kernelAction.delayMs);
                                    } else {
                                        a.ui.post(runFallback);
                                    }
                                    return;
                                }
                                if (tryAdvanceQualityOrLiveStream(a, ticket, sessionId, s, v, ep)) {
                                    return;
                                }
                                if (v != null && s != null) {
                                    Cms.Episode failedEpisode =
                                            a.activeEpisode != null ? a.activeEpisode : ep;
                                    MobileLineJournal.observe(
                                            a,
                                            mp,
                                            s.key,
                                            v.id,
                                            a.activeLine,
                                            failedEpisode.name,
                                            0);
                                }
                                if (MobileVodRecovery.allowLineChange(a, s)
                                        && v != null
                                        && v.lines != null
                                        && v.lines.size() > 1
                                        && a.activeLine != null) {
                                    int curLineIdx = v.lines.indexOf(a.activeLine);
                                    int hopCount = ep.media.optInt("_lineHopCount", 0);
                                    if (curLineIdx >= 0
                                            && hopCount < Math.min(3, v.lines.size() - 1)) {
                                        Cms.Line chosenHopLine = null;
                                        Cms.Episode chosenHopEp = null;
                                        Cms.Episode refEp =
                                                a.activeEpisode != null ? a.activeEpisode : ep;
                                        java.util.Set<String> tried =
                                                PlaybackLineSelection.tried(ep, a.activeLine);
                                        for (Cms.Line candLine :
                                                MobileLineJournal.ranked(
                                                        a, s, v, a.activeLine, refEp, v.lines)) {
                                            if (candLine == null
                                                    || candLine == a.activeLine
                                                    || tried.contains(
                                                            PlaybackLineSelection.lineKey(
                                                                    candLine))) continue;
                                            Cms.Episode candEp =
                                                    findMatchingEpisode(
                                                            candLine, a.activeLine, refEp);
                                            if (candEp != null
                                                    && canAutoHopToLine(a, s, candLine, candEp)) {
                                                chosenHopLine = candLine;
                                                chosenHopEp = candEp;
                                                break;
                                            }
                                        }
                                        final Cms.Line nextLine = chosenHopLine;
                                        final Cms.Episode nextEp = chosenHopEp;
                                        if (nextLine != null && nextEp != null) {
                                            PlaybackLineSelection.markHop(ep, a.activeLine, nextEp);
                                            MobileVodRecovery.mark(nextEp);
                                            int anchor =
                                                    !a.prepared && a.resumeAt > 0
                                                            ? a.resumeAt
                                                            : resolveFallbackResumePosition(
                                                                    currentPos,
                                                                    bookmarkPos,
                                                                    a.resumeAt);
                                            if (unavailable
                                                    && !a.prepared
                                                    && a.historyFallbackBookmark == null
                                                    && a.historyRecovery == null) {
                                                anchor =
                                                        onMissingStream(
                                                                a, s, v, nextLine, nextEp, anchor);
                                            }
                                            a.resumeAt =
                                                    MobileTransferClock.confirmed(
                                                            ep, nextEp, anchor, mp.getDuration());
                                            a.playStatus.setText(
                                                    "当前线路异常，正在切换至 " + nextLine.name + "…");
                                            final Cms.Line origLine = a.activeLine;
                                            final Cms.Episode origEp = a.activeEpisode;
                                            a.ui.post(
                                                    () -> {
                                                        if (isFullscreenRetrySessionActive(
                                                                a, ticket, sessionId, origLine,
                                                                origEp)) {
                                                            rememberEpisodeOnBackStack(
                                                                    a, nextLine, nextEp);
                                                            resolveWithinRequest(
                                                                    a, s, v, nextLine, nextEp);
                                                        }
                                                    });
                                            return;
                                        }
                                    }
                                }
                                if (tryHistoryCrossSourceFailover(
                                        a,
                                        s,
                                        Math.max(0, mp.getCurrentPosition()),
                                        PlaybackFailure.startReason(
                                                what, mp.libraryHttpStatus()))) {
                                    a.player = null;
                                    PlaybackEngineCleanup.release(ready);
                                    return;
                                }
                                stopEmbySession(a);
                                String failMessage =
                                        rejected
                                                ? PlaybackFailure.startReason(
                                                                what, mp.libraryHttpStatus())
                                                        + "，可重试或切换线路"
                                                : mp.getFailureMessage(what)
                                                        + (autoSwitchKernel ? "" : "（自动切核已关闭）")
                                                        + "（"
                                                        + what
                                                        + "）";
                                if (a.player == ready) {
                                    a.player = null;
                                }
                                detachAllPlayerListeners(ready);
                                try {
                                    ready.setSurface(null);
                                } catch (Throwable ignored) {
                                }
                                try {
                                    ready.release();
                                } catch (Throwable ignored) {
                                }
                                a.prepared = false;
                                a.playing = false;
                                a.syncAutoPip();
                                if (a.playerChrome != null) a.playerChrome.setLoading(false);
                                a.playStatus.setText(failMessage);
                                showControls(a, true);
                            };

                    if (rejected
                            && MobileCmsRenewal.start(
                                    a,
                                    s,
                                    v,
                                    ep,
                                    what,
                                    mp.libraryHttpStatus(),
                                    a.prepared,
                                    () ->
                                            isFullscreenSessionActive(a, ticket, sessionId)
                                                    && !a.prepared
                                                    && a.player == ready,
                                    continueErrorHandling)) {
                        renewing[0] = true;
                        return true;
                    }
                    if (!unavailable
                            && shouldProbeIsoOnPlaybackError(
                                    "live".equals(s.key),
                                    mp instanceof MpvPlayer,
                                    what,
                                    a.prepared,
                                    ep)) {
                        try {
                            if (ep.media != null) {
                                ep.media.put(MEDIA_KEY_ISO_PROBE_ATTEMPTED, true);
                            }
                        } catch (Exception ignored) {
                        }
                        String normProbeUrl = ep.url;
                        if (Cms.isHttp(ep.url)) {
                            try {
                                normProbeUrl =
                                        ProxyAddress.normalizeMediaHttpUrl(
                                                Cms.normalizeHttp(ep.url));
                            } catch (Exception ignored) {
                                normProbeUrl = ProxyAddress.normalizeMediaHttpUrl(ep.url);
                            }
                        }
                        final String probeTarget = normProbeUrl;
                        final Map<String, String> probeHeaders =
                                Cms.inheritedHeaders(s.api, ep.url, s.headers);
                        Cms.mergeHeaders(probeHeaders, ep.headers);
                        final Cms.Line retryLine = a.activeLine;
                        final Cms.Episode retryEp = a.activeEpisode;
                        final int retryPos =
                                resolveFallbackResumePosition(
                                        currentPos,
                                        a.playingBookmark != null ? a.playingBookmark.position : 0,
                                        a.resumeAt);
                        if (a.playStatus != null) {
                            a.playStatus.setText("正在识别媒体格式…");
                        }
                        ISO_PROBE_IN_FLIGHT.put(a, ready);
                        PLAYER_RESOLVE.execute(
                                () -> {
                                    boolean detectedIso = false;
                                    try {
                                        detectedIso =
                                                BlurayIsoProxy.probeIsIsoStream(
                                                        probeTarget, probeHeaders);
                                    } catch (Throwable ignored) {
                                    }
                                    final boolean detectedIsoResult = detectedIso;
                                    a.ui.post(
                                            () -> {
                                                if (ISO_PROBE_IN_FLIGHT.get(a) == ready) {
                                                    ISO_PROBE_IN_FLIGHT.remove(a);
                                                }
                                                if (!isFullscreenRetrySessionActive(
                                                                a, ticket, sessionId, retryLine,
                                                                retryEp)
                                                        || a.player != ready) {
                                                    return;
                                                }
                                                if (detectedIsoResult) {
                                                    try {
                                                        if (ep.media != null) {
                                                            ep.media.put("_isoHint", true);
                                                            ep.media.remove(
                                                                    MEDIA_KEY_DIRECT_URL_FALLBACK);
                                                            clearTransientFallbackFlags(ep.media);
                                                        }
                                                    } catch (Exception ignored) {
                                                    }
                                                    a.resumeAt = retryPos;
                                                    if (a.playStatus != null) {
                                                        a.playStatus.setText(
                                                                "检测到蓝光/DVD 原盘镜像，正在挂载正片流…");
                                                    }
                                                    if (!swapFullscreenPlayerInPlace(
                                                            a, s, v, ep, retryPos, false)) {
                                                        playerPage(a, s, v, ep);
                                                    }
                                                } else {
                                                    continueErrorHandling.run();
                                                }
                                            });
                                });
                        return true;
                    }
                    continueErrorHandling.run();
                    return true;
                });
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
            boolean show = visible && a.playerLocked;
            a.playerChrome.unlockPillShown = show;
            if (!a.isTvDevice() && UiCompat.isAttached(pill)) {
                MobileMotion.crossfadeVisibility(
                        pill,
                        show,
                        0f,
                        0.94f,
                        show ? MotionTokens.DURATION_STANDARD_MS : MotionTokens.DURATION_FAST_MS,
                        true);
            } else {
                pill.animate().cancel();
                pill.setAlpha(1f);
                pill.setScaleX(1f);
                pill.setScaleY(1f);
                pill.setVisibility(show ? View.VISIBLE : View.GONE);
            }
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
                        && (!a.isTvDevice()
                                ? a.playerChrome.unlockPillShown
                                : a.playerChrome.unlockPill.getVisibility() == View.VISIBLE);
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
        if (!visible) finishSeek(a, false);
        if (visible && a.playerChrome != null) a.playerChrome.cancelEpisodeHoldSwitch();
        if (a.miniMode && visible) return;
        if (a.playerLocked && visible) {
            setUnlockButtonVisible(a, true, true);
            return;
        }
        if (a.foldableTabletop != null && a.foldableTabletop.isTabletopActive()) {
            a.controlsVisible = false;
            if (a.playerOverlay != null) {
                a.playerOverlay.animate().cancel();
                a.playerOverlay.setAlpha(0f);
                a.playerOverlay.setVisibility(View.GONE);
            }
            if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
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
        boolean wasProgressOnly = a.playerChrome != null && a.playerChrome.progressOnlyMode;
        if (a.playerChrome != null) {
            if (visible || a.isTvDevice()) {
                a.playerChrome.setProgressOnlyMode(visible && progressOnly);
            }
        }
        if (a.playbackControls != null) a.playbackControls.visible(visible);
        if (a.playerChrome != null) a.playerChrome.update();
        if (a.playerOverlay != null) {
            if (!a.isTvDevice() && a.playerChrome != null) {
                a.playerChrome.animateMobileControlsVisibility(
                        visible, visible && progressOnly, changed, wasProgressOnly);
                if (!visible && a.root != null) {
                    a.root.requestFocus();
                }
            } else {
                a.playerOverlay.animate().cancel();
                if (visible) {
                    a.playerOverlay.setAlpha(1f);
                    a.playerOverlay.setTranslationY(0f);
                    a.playerOverlay.setVisibility(View.VISIBLE);
                } else {
                    a.playerOverlay.setAlpha(0f);
                    a.playerOverlay.setVisibility(View.GONE);
                    if (a.root != null) {
                        a.root.requestFocus();
                    }
                }
            }
        }
        if (visible) {
            if (changed && a.playbackControls != null && a.isTvDevice()) {
                a.playbackControls.timeline.requestFocus();
            }
            scheduleHide(a);
        } else if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
    }

    static void scheduleHide(MainActivity a) {
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        int session = a.fullscreenPlaybackSession;
        a.hideControls =
                () -> {
                    if (session == a.fullscreenPlaybackSession
                            && a.prepared
                            && a.playing
                            && (a.playbackControls == null || !a.playbackControls.dialogOpen))
                        showControls(a, false);
                };
        a.ui.postDelayed(a.hideControls, 5000);
    }

    private static void clearFullscreenTasks(MainActivity a) {
        a.fullscreenPreparation.clear(a.ui);
        cancelFullscreenLiveStallWatchdog(a);
        cancelFullscreenLiveHealthyReset(a);
        if (a.fullscreenClock != null) a.ui.removeCallbacks(a.fullscreenClock);
        a.fullscreenClock = null;
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        a.hideControls = null;
    }

    // A stopped, paused player has no progress to sample. PiP and background audio keep ticking.
    static void pausePlaybackTicks(MainActivity a, boolean paused) {
        if (paused == a.playbackTicksPaused) return;
        a.playbackTicksPaused = paused;
        if (a.mobilePlayerOverlay != null) a.mobilePlayerOverlay.syncPulse();
        if (a.fullscreenClock == null) return;
        a.ui.removeCallbacks(a.fullscreenClock);
        if (!paused) a.ui.post(a.fullscreenClock);
    }

    static void clock(MainActivity a, int ticket) {
        clock(a, ticket, a != null ? a.fullscreenPlaybackSession : 0);
    }

    static void clock(MainActivity a, int ticket, int sessionId) {
        if (ticket != a.generation || sessionId != a.fullscreenPlaybackSession) return;
        if (a.fullscreenClock != null) a.ui.removeCallbacks(a.fullscreenClock);
        a.fullscreenClock =
                new Runnable() {
                    @Override
                    public void run() {
                        if (this != a.fullscreenClock
                                || a.playbackTicksPaused
                                || ticket != a.generation
                                || sessionId != a.fullscreenPlaybackSession
                                || a.player == null
                                || !a.prepared) return;
                        tickClock(a);
                        if (this == a.fullscreenClock && !a.playbackTicksPaused)
                            a.ui.postDelayed(this, 1000);
                    }
                };
        a.fullscreenClock.run();
    }

    private static void tickClock(MainActivity a) {
        a.syncAutoPip();
        if (a.foreground
                && a.playing
                && !a.seekGesture.active
                && (a.playbackControls == null || !a.playbackControls.isUserSeeking())
                && !SeekCommitGuard.forHost(a).isPendingSeek()) {
            MobileVodRecovery.resume(a.player);
        }
        SourcePreferences.notePlayback(
                a, a.playbackControls != null ? a.playbackControls.site : null);
        updateInMemoryBookmark(a);
        savePlaybackHistory(a, false);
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
            if (a.foldableTabletop != null) a.foldableTabletop.onPlaybackTick();
        } catch (Exception ignored) {
        }
    }

    static void togglePlayback(MainActivity a) {
        if (a.player == null || !a.prepared) return;
        if (a.embyReporter == null
                && a.playbackControls != null
                && a.playbackControls.site != null
                && a.playbackControls.site.api != null
                && a.playbackControls.site.api.startsWith(MobileEmbyLibrary.PREFIX)) {
            a.resumeAt = -1;
            resolvePlayer(
                    a,
                    a.playbackControls.site,
                    a.playbackControls.video,
                    a.activeLine,
                    a.activeEpisode);
            return;
        }
        try {
            if (a.player.isPlaying() || a.playing) {
                MobileVodRecovery.suspend(a.player);
                a.player.pause();
                a.playing = false;
                cancelFullscreenLiveStallWatchdog(a);
                cancelFullscreenLiveHealthyReset(a);
                savePlaybackHistory(a, true);
                a.playStatus.setText(a.isTvDevice() ? "已暂停 · 按确认继续" : "已暂停 · 双击继续");
            } else {
                if (a.player.getDuration() > 0
                        && a.player.getCurrentPosition() >= a.player.getDuration() - 300)
                    a.player.seekTo(0);
                a.player.start();
                a.playing = true;
                MobileVodRecovery.resume(a.player);
                if (a.playbackControls != null
                        && a.playbackControls.site != null
                        && "live".equals(a.playbackControls.site.key)
                        && a.playbackControls.resolved != null) {
                    boolean nowBuffering = SeekCommitGuard.forHost(a).buffering;
                    try {
                        nowBuffering = nowBuffering || a.player.isBuffering();
                    } catch (Throwable ignored) {
                    }
                    if (nowBuffering) {
                        SeekCommitGuard.forHost(a).buffering = true;
                        armFullscreenLiveStallWatchdog(
                                a,
                                a.generation,
                                a.fullscreenPlaybackSession,
                                a.playbackControls.site,
                                a.playbackControls.video,
                                a.playbackControls.resolved,
                                a.player,
                                false);
                    } else {
                        scheduleFullscreenLiveHealthyReset(
                                a,
                                a.generation,
                                a.fullscreenPlaybackSession,
                                a.player,
                                a.playbackControls.resolved);
                    }
                }
                a.playStatus.setText(
                        a.isTvDevice()
                                ? "正在播放 · 确认暂停 · 上下键显示工具条"
                                : "正在播放 · 双击暂停 · 左右滑快进 · 上下滑调亮度音量");
            }
            a.syncAutoPip();
            if (a.playerChrome != null) a.playerChrome.update();
            if (a.foldableTabletop != null) a.foldableTabletop.syncDynamicStates();
            if (a.embyReporter != null)
                a.embyReporter.update(a.player.getCurrentPosition(), !a.playing);
        } catch (Exception error) {
            AppLog.w("PlaybackController", "togglePlayback failed", error);
        }
    }

    static void beginSeek(MainActivity a, int direction) {
        if (a.player == null || !a.prepared || a.player.getDuration() <= 0) return;
        if (!a.seekGesture.active) MobileVodRecovery.suspend(a.player);
        int position = a.seekGesture.active ? a.seekGesture.target : a.player.getCurrentPosition();
        if (!a.seekGesture.active) a.seekStatus = a.playStatus.getText().toString();
        a.seekGesture.begin(
                direction, position, a.player.getDuration(), SystemClock.uptimeMillis());
        showControls(a, true, a.isTvDevice());
        if (a.playbackControls != null && a.isTvDevice()) {
            a.playbackControls.timeline.requestFocus();
        }
        previewSeek(a);
        a.ui.removeCallbacks(a.seekPulse);
        a.ui.postDelayed(a.seekPulse, 100);
    }

    static void previewSeek(MainActivity a) {
        if (!a.seekGesture.active || a.playbackControls == null) return;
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
        if (!a.seekGesture.active) return;
        a.seekGesture.advance(SystemClock.uptimeMillis());
        int target = a.seekGesture.target;
        a.seekGesture.cancel();
        a.ui.removeCallbacks(a.seekPulse);
        if (commit && a.player != null && a.prepared) {
            SeekCommitGuard.forHost(a).beginSeek(target);
            if (a.playbackControls == null) MobileVodRecovery.userSeek(a, a.player);
            a.player.seekTo(target);
            if (a.playbackControls != null) {
                a.playbackControls.recordUserSeek(target);
            }
            // Do NOT persist unconfirmed target to WatchHistory before playback reaches & advances
            // at the destination; SeekCommitGuard commits it once confirmed.
        }
        if (!commit && a.player != null && a.playing) MobileVodRecovery.resume(a.player);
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
        return tryAdvanceQualityOrLiveStream(
                a, ticket, a != null ? a.fullscreenPlaybackSession : 0, s, v, ep);
    }

    static boolean tryAdvanceQualityOrLiveStream(
            MainActivity a, int ticket, int sessionId, Cms.Site s, Cms.Video v, Cms.Episode ep) {
        boolean live = "live".equals(s.key);
        if (live
                && (ticket != a.generation
                        || sessionId != a.fullscreenPlaybackSession
                        || !LiveController.ownsLiveAttempt(a, ep))) return false;
        if (live && a.prefs != null && ep.url != null && !ep.url.isEmpty()) {
            String failedMetrics =
                    LiveQualityPolicy.recordStreamFailure(
                            a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                            ep.url,
                            System.currentTimeMillis());
            a.prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, failedMetrics).apply();
        }
        JSONArray qualities = ep.media.optJSONArray("qualities");
        int qIdx = ep.media.optInt("_qualityIdx", 0);
        if (qualities == null || qualities.length() <= 1) return false;
        int nextIdx;
        int nextTried = ep.media.optInt("_liveFailoverTried", 0);
        if ("live".equals(s.key)) {
            nextIdx = -1;
            int probeIdx = qIdx;
            int probeTried = nextTried;
            while (probeTried < qualities.length() - 1) {
                int candIdx =
                        LiveQualityPolicy.nextFailoverStreamIndex(
                                probeIdx, qualities.length(), probeTried);
                if (candIdx < 0) break;
                probeTried++;
                JSONObject candQ = qualities.optJSONObject(candIdx);
                String candUrl = candQ != null ? candQ.optString("url", "") : "";
                if (!candUrl.isEmpty()) {
                    nextIdx = candIdx;
                    nextTried = probeTried;
                    break;
                }
                probeIdx = candIdx;
            }
            if (nextIdx < 0) return false;
        } else {
            if (qIdx + 1 >= qualities.length()) return false;
            nextIdx = qIdx + 1;
        }
        JSONObject nextQ = qualities.optJSONObject(nextIdx);
        String nextUrl = nextQ != null ? nextQ.optString("url", "") : "";
        if (nextUrl.isEmpty()) return false;
        cancelFullscreenLiveStallWatchdog(a);
        cancelFullscreenLiveHealthyReset(a);
        try {
            ep.media.put("_qualityIdx", nextIdx);
            if ("live".equals(s.key)) {
                ep.media.put("_liveFailoverTried", nextTried);
            }
            clearTransientFallbackFlags(ep.media);
            ep.media.remove(MEDIA_KEY_DIRECT_URL_FALLBACK);
            ep.media.remove(MEDIA_KEY_MPV_INCOMPATIBLE_DASH);
            ep.media.remove(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS);
        } catch (Exception ignored) {
        }
        applyCandidateHeaders(s, ep, nextQ);
        final Cms.Line retryLine = a.activeLine;
        final Cms.Episode retryEp = a.activeEpisode;
        final boolean onPlayerScreen = a.current != null && a.current.player;
        final int nextLine = nextQ.optInt("_liveStreamIndex", -1);
        final int expectedQuality = nextIdx;
        if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
            if ("live".equals(s.key)) {
                syncLiveSessionStream(a, nextUrl, nextUrl, nextLine);
            }
            if (onPlayerScreen) {
                ++a.fullscreenPlaybackSession;
                clearFullscreenTasks(a);
                if (a.player != null) {
                    MoviePlayer outgoing = a.player;
                    a.player = null;
                    a.prepared = false;
                    a.playing = false;
                    try {
                        PlaybackEngineCleanup.release(outgoing);
                    } catch (Throwable ignored) {
                    }
                    a.syncAutoPip();
                }
                final int embySessionId = a.fullscreenPlaybackSession;
                a.ui.post(
                        () -> {
                            if (live
                                    && (!LiveController.ownsLiveAttempt(a, ep)
                                            || ep.media.optInt("_qualityIdx") != expectedQuality))
                                return;
                            if (isFullscreenRetrySessionActive(
                                    a, ticket, embySessionId, retryLine, retryEp)) {
                                LiveController.playEmbyLiveAsync(a, s, v, ep, nextUrl);
                            }
                        });
            } else {
                a.ui.post(
                        () -> {
                            if (live
                                    && (!LiveController.ownsLiveAttempt(a, ep)
                                            || ep.media.optInt("_qualityIdx") != expectedQuality))
                                return;
                            if (!a.isFinishing() && !a.isDestroyed() && a.generation == ticket) {
                                LiveController.playEmbyLiveAsync(a, s, v, ep, nextUrl);
                            }
                        });
            }
            return true;
        }
        ep.url = LocalProxy.rewrite(nextUrl);
        if ("live".equals(s.key)) {
            syncLiveSessionStream(a, nextUrl, ep.url, nextLine);
        }
        String qName = nextQ.optString("name", "备用线路");
        if (a.playStatus != null) {
            a.playStatus.setText("正在切换至 " + qName + "…");
        }
        if (a.playerChrome != null) {
            a.playerChrome.setLoadingStatus("正在切换至 " + qName + "…", null);
        }
        a.ui.post(
                () -> {
                    if (live
                            && (!LiveController.ownsLiveAttempt(a, ep)
                                    || ep.media.optInt("_qualityIdx") != expectedQuality)) return;
                    if (onPlayerScreen) {
                        if (isFullscreenRetrySessionActive(
                                a, ticket, sessionId, retryLine, retryEp)) {
                            playerPage(a, s, v, ep);
                        }
                    } else if (!a.isFinishing() && !a.isDestroyed() && a.generation == ticket) {
                        LiveController.openLivePlayerScreen(a, s, v, ep);
                    }
                });
        return true;
    }

    static void syncLiveSessionStream(
            MainActivity a, String nextUrl, String resolvedUrl, int line) {
        if (a == null) return;
        LiveSession session = readLiveSessionSafe(a);
        if (session == null || session.source == null) return;
        LiveCatalog.Channel activeCh = session.activeChannel();
        if (activeCh == null || activeCh.streams == null || activeCh.streams.isEmpty()) return;
        String udpxy = a.prefs != null ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") : "";
        String normNext = nextUrl == null ? "" : nextUrl.trim();
        String normResolved = resolvedUrl == null ? "" : resolvedUrl.trim();
        LiveCatalog.Stream matchedSt = null;
        int matchedIdx = -1;
        for (int i = 0; i < activeCh.streams.size(); i++) {
            if (line >= 0 && i != line) continue;
            LiveCatalog.Stream cand = activeCh.streams.get(i);
            if (cand == null || cand.url == null) continue;
            String rawCand = cand.url.trim();
            String rewrittenCand = LocalProxy.rewrite(rawCand);
            String multicastRewritten = LiveQualityPolicy.rewriteMulticastUrl(rawCand, udpxy);
            String proxyMulticast = LocalProxy.rewrite(multicastRewritten);
            if ((!normNext.isEmpty()
                            && (normNext.equals(rawCand)
                                    || normNext.equals(rewrittenCand)
                                    || normNext.equals(multicastRewritten)
                                    || normNext.equals(proxyMulticast)))
                    || (!normResolved.isEmpty()
                            && (normResolved.equals(rawCand)
                                    || normResolved.equals(rewrittenCand)
                                    || normResolved.equals(multicastRewritten)
                                    || normResolved.equals(proxyMulticast)))) {
                matchedSt = cand;
                matchedIdx = i;
                break;
            }
        }
        if (matchedSt != null) {
            session.currentStreamUrl = matchedSt.url;
            session.currentStreamIndex = matchedIdx;
        }
    }

    static void applyCandidateHeaders(Cms.Site s, Cms.Episode ep, JSONObject qObj) {
        if (ep == null || qObj == null) return;
        ep.headers.clear();
        if (s != null && !"live".equals(s.key)) {
            ep.headers.putAll(s.headers);
        }
        if ((s == null || !"live".equals(s.key)) && ep.media != null) {
            for (String hKey : new String[] {"header", "headers"}) {
                Object value = ep.media.opt(hKey);
                if (value instanceof String) {
                    try {
                        value = new JSONObject((String) value);
                    } catch (org.json.JSONException ignored) {
                    }
                }
                if (value instanceof JSONObject) {
                    MediaOptions.headers(ep.headers, (JSONObject) value);
                }
            }
            for (String key : new String[] {"User-Agent", "UA", "ua"}) {
                String val = ep.media.optString(key, "");
                if (!val.isEmpty()) MediaOptions.put(ep.headers, "User-Agent", val);
            }
            for (String key : new String[] {"Referer", "referer"}) {
                String val = ep.media.optString(key, "");
                if (!val.isEmpty()) MediaOptions.put(ep.headers, "Referer", val);
            }
        }
        JSONObject hs = qObj.optJSONObject("headers");
        if (hs != null) {
            java.util.Iterator<String> keys = hs.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String val = hs.optString(k, "");
                if (!val.isEmpty()) MediaOptions.put(ep.headers, k, val);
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
        try {
            if (ep.media != null) {
                if (!mime.isEmpty()) ep.media.put("mimeType", mime);
                else ep.media.remove("mimeType");
                if (drm != null) ep.media.put("drm", new JSONObject(drm.toString()));
                else ep.media.remove("drm");
                String prevBlurayLease = ep.media.optString("_blurayLeaseId", "").trim();
                clearTransientFallbackFlags(ep.media);
                ep.media.remove(MEDIA_KEY_DIRECT_URL_FALLBACK);
                ep.media.remove(MEDIA_KEY_MPV_INCOMPATIBLE_DASH);
                ep.media.remove(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS);
                ep.media.remove(MEDIA_KEY_PROACTIVE_DOVI_MPV);
                ep.media.remove(MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI);
                ep.media.remove("_blurayLeaseId");
                ep.media.remove("_isoHint");
                ep.media.remove(MEDIA_KEY_ISO_PROBE_ATTEMPTED);
                ep.media.remove(MEDIA_KEY_PROACTIVE_BLURAY_MPV);
                if (!prevBlurayLease.isEmpty()) {
                    BlurayIsoProxy.releaseLeaseIfActive(prevBlurayLease);
                }
            }
        } catch (Exception ignored) {
        }
    }

    static int onMissingStream(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode episode,
            int fallback) {
        if (a.resumeAt < 0 || !a.prefs.getBoolean("cloudtv.resume", true)) return fallback;
        int saved =
                ViewingLibrary.resume(
                        a, site.key, video.id, episode.name, line.episodes.indexOf(episode));
        return saved > 0 ? saved : fallback;
    }

    static void savePlaybackHistoryOnPrepared(MainActivity a) {
        if (a.privateMode) return;
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        updateInMemoryBookmark(a);
        a.lastBookmarkSave = a.playingBookmark.updated;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs != null && snapshot != null) {
            WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot);
            MobileDynamicPill.markPlaybackReturned();
        }
        CloudSyncDialog.scheduleAutoPush(a, false);
    }

    static void savePlaybackHistory(MainActivity a, boolean force) {
        if (a.privateMode) return;
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        MobileLineJournal.observe(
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
        updateInMemoryBookmark(a);
        if (a.playingBookmark.position < 1000 && a.playingBookmark.position == 0) return;
        long now = System.currentTimeMillis();
        if (!force && now - a.lastBookmarkSave < DISK_SAVE_INTERVAL_MS) return;
        a.lastBookmarkSave = now;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs != null && snapshot != null) {
            WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot, force);
            MobileDynamicPill.markPlaybackReturned();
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

    static final int ENGINE_MEDIA3 = 0;
    static final int ENGINE_SYSTEM = 1;
    static final int ENGINE_IJK = 2;
    static final int ENGINE_MPV = 3;
    static final String MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS = "_mpvIncompatibleLocalHls";
    static final String MEDIA_KEY_MPV_INCOMPATIBLE_DASH = "_mpvIncompatibleDash";
    static final String MEDIA_KEY_SINGLE_PLAY_FALLBACK_FROM_MPV = "_singlePlayFallbackFromMpv";
    static final String MEDIA_KEY_DIRECT_URL_FALLBACK = "_directUrlFallback";
    static final String MEDIA_KEY_TRY_MPV_FALLBACK = "_tryMpvFallback";
    static final String MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI = "_mpvSoftwareDovi";
    static final String MEDIA_KEY_PROACTIVE_DOVI_MPV = "_proactiveDoviMpv";
    static final String MEDIA_KEY_PROACTIVE_BLURAY_MPV = "_proactiveBlurayMpv";
    static final String MEDIA_KEY_ISO_PROBE_ATTEMPTED = "_isoProbeAttempted";
    static final String MEDIA_KEY_MPV_FREEZE_RETRY = "_mpvFreezeRetry";
    static final String MEDIA_KEY_MPV_FREEZE_FROM_HWDEC = "_mpvFreezeFromHwdec";
    static final String MEDIA_KEY_MPV_FD_RETRY = "_mpvFdRetry";
    private static final java.util.regex.Pattern DOLBY_VISION_TOKEN_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?:杜比视界|Dolby[\\s._\\-]*Vision|\\bDoVi\\b|\\bdvhe\\b|\\bdvh1\\b|"
                            + "(?:^|[\\s._\\-\\[\\(【（])DV(?=$|[\\s._\\-\\]\\)】）]))",
                    java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final int LOCAL_HLS_INSPECT_MAX_CHILDREN = 32;

    /**
     * Proactive pre-open Dolby Vision metadata matcher (Android Mobile parity with iOS {@code
     * IosMpvProfile.isLikelyDolbyVisionMedia}). Routes Dolby Vision sources directly to {@link
     * MpvPlayer} ({@code hwdec=no + vo=gpu-next}) before opening on devices lacking native DV
     * hardware decoding, eliminating Media3 false starts and mid-stream decoder restarts.
     */
    static boolean isLikelyDolbyVisionMedia(
            String url,
            String episodeName,
            String lineName,
            String videoTitle,
            String videoRemarks) {
        StringBuilder combined = new StringBuilder();
        if (episodeName != null && !episodeName.isEmpty()) combined.append(episodeName).append(' ');
        if (lineName != null && !lineName.isEmpty()) combined.append(lineName).append(' ');
        if (videoTitle != null && !videoTitle.isEmpty()) combined.append(videoTitle).append(' ');
        if (videoRemarks != null && !videoRemarks.isEmpty()) {
            combined.append(videoRemarks).append(' ');
        }
        if (url != null && !url.isEmpty()) combined.append(url);
        return combined.length() > 0 && DOLBY_VISION_TOKEN_PATTERN.matcher(combined).find();
    }

    static boolean deviceSupportsNativeDolbyVision(android.content.Context context) {
        if (context == null) return false;
        return DecoderRenderersFactory.hasDisplayDolbyVisionSupport(context)
                && DecoderRenderersFactory.hasNativeDolbyVisionDecoder();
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
        return errorWhat == 3002 || errorWhat == 3001;
    }

    static boolean requiresMpvForBlurayOrM2ts(String rawUrl, String preparedUrl, Cms.Episode ep) {
        String target =
                preparedUrl != null && !preparedUrl.trim().isEmpty()
                        ? preparedUrl.trim()
                        : (rawUrl == null ? "" : rawUrl.trim());
        if (target.isEmpty()) return false;
        String lowerNoQuery = target.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
        if (lowerNoQuery.contains("/bluray/")) {
            return lowerNoQuery.endsWith(".m2ts")
                    || lowerNoQuery.endsWith(".vob")
                    || lowerNoQuery.endsWith(".mpg")
                    || lowerNoQuery.endsWith(".mpeg")
                    || lowerNoQuery.endsWith(".iso");
        }
        if (lowerNoQuery.endsWith(".m2ts")
                || lowerNoQuery.endsWith(".vob")
                || lowerNoQuery.endsWith(".mpg")
                || lowerNoQuery.endsWith(".mpeg")
                || lowerNoQuery.endsWith(".iso")) {
            return true;
        }
        if (ep != null && ep.media != null && !ep.media.optString("_blurayLeaseId", "").isEmpty()) {
            return lowerNoQuery.endsWith(".m2ts")
                    || lowerNoQuery.endsWith(".vob")
                    || lowerNoQuery.endsWith(".mpg")
                    || lowerNoQuery.endsWith(".mpeg");
        }
        return ep != null && ep.media != null && ep.media.optBoolean("_isoHint", false);
    }

    static boolean annotateBlurayIsoPreflight(String rawUrl, String preparedUrl, Cms.Episode ep) {
        boolean proactive = requiresMpvForBlurayOrM2ts(rawUrl, preparedUrl, ep);
        if (ep != null && ep.media != null) {
            try {
                if (proactive) {
                    ep.media.put(MEDIA_KEY_PROACTIVE_BLURAY_MPV, true);
                } else {
                    ep.media.remove(MEDIA_KEY_PROACTIVE_BLURAY_MPV);
                }
            } catch (Exception ignored) {
            }
        }
        return proactive;
    }

    static boolean annotateDolbyVisionPreflight(
            String playUrl,
            String episodeName,
            String lineName,
            String videoTitle,
            String videoRemarks,
            JSONObject media,
            boolean nativeDolbyVisionSupported) {
        boolean proactive =
                !nativeDolbyVisionSupported
                        && isLikelyDolbyVisionMedia(
                                playUrl, episodeName, lineName, videoTitle, videoRemarks);
        if (media != null) {
            try {
                if (proactive) {
                    media.put(MEDIA_KEY_PROACTIVE_DOVI_MPV, true);
                    media.put(MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI, true);
                } else {
                    if (media.optBoolean(MEDIA_KEY_PROACTIVE_DOVI_MPV)) {
                        media.remove(MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI);
                    }
                    media.remove(MEDIA_KEY_PROACTIVE_DOVI_MPV);
                }
            } catch (Exception ignored) {
            }
        }
        return proactive;
    }

    /** Deterministic engine selection plan shared by both fullscreen and mobile inline players. */
    static final class EnginePlan {
        final int engine;
        final boolean softwareFallback;
        final int fallbackMode;
        final boolean preferIjk;
        final String engineLabel;
        final String fallbackReason;

        EnginePlan(
                int engine,
                boolean softwareFallback,
                int fallbackMode,
                boolean preferIjk,
                String engineLabel,
                String fallbackReason) {
            this.engine = engine;
            this.softwareFallback = softwareFallback;
            this.fallbackMode = fallbackMode;
            this.preferIjk = preferIjk;
            this.engineLabel = engineLabel;
            this.fallbackReason = fallbackReason == null ? "" : fallbackReason;
        }
    }

    private static final class LocalHlsScanResult {
        boolean isM3u;
        boolean incompatibleFmp4;
        final java.util.List<String> childPlaylists = new java.util.ArrayList<>();
    }

    /**
     * Inspects a local offline HLS playlist (strictly local files, zero network I/O) by streaming
     * line by line without prefix byte truncation, short-circuiting immediately once an
     * MPV-incompatible fMP4 multi-{@code #EXT-X-MAP} or fMP4 {@code #EXT-X-DISCONTINUITY} layout is
     * encountered. Shipped {@code libmpv} ({@code libavformat/mov.c}) skips subsequent {@code moov}
     * atoms with {@code "Found duplicated MOOV Atom. Skipped it"} and fails on zero-reset fMP4
     * discontinuity timestamps, causing video freeze and audio drop after the boundary. Ordinary
     * MP4, MPEG-TS HLS, and single-MAP fMP4 HLS without discontinuities return {@code false} and
     * stay on MPV.
     */
    static boolean annotateLocalHlsMpvCompatibility(String playUrl, JSONObject media) {
        boolean incompatible = requiresMedia3ForMpvIncompatibleLocalHls(playUrl);
        if (media != null) {
            try {
                if (incompatible) {
                    media.put(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS, true);
                } else {
                    media.remove(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS);
                }
            } catch (Exception ignored) {
            }
        }
        return incompatible;
    }

    static boolean requiresMedia3ForMpvIncompatibleLocalHls(String playUrl) {
        java.io.File rootFile = resolveLocalM3u8File(playUrl);
        if (rootFile == null || !rootFile.isFile()) return false;
        LocalHlsScanResult rootScan = scanLocalHlsFile(rootFile, true);
        if (rootScan == null || !rootScan.isM3u) return false;
        if (rootScan.incompatibleFmp4) return true;
        if (rootScan.childPlaylists.isEmpty()) return false;

        java.io.File parentDir = rootFile.getParentFile();
        if (parentDir == null) return false;
        String canonicalParent;
        try {
            canonicalParent = parentDir.getCanonicalPath();
        } catch (Exception ignored) {
            return false;
        }
        java.util.Set<String> visited = new java.util.LinkedHashSet<>();
        int checked = 0;
        for (String rel : rootScan.childPlaylists) {
            if (checked >= LOCAL_HLS_INSPECT_MAX_CHILDREN) break;
            if (rel == null || rel.isEmpty()) continue;
            String lower = rel.toLowerCase(Locale.ROOT);
            if (lower.startsWith("http://")
                    || lower.startsWith("https://")
                    || lower.startsWith("file:")
                    || rel.startsWith("/")
                    || rel.startsWith("\\")) {
                continue;
            }
            String cleanRel = rel.split("[?#]", 2)[0];
            if (!isM3uPath(cleanRel)) continue;
            java.io.File child = new java.io.File(parentDir, cleanRel);
            String canonicalChild;
            try {
                canonicalChild = child.getCanonicalPath();
            } catch (Exception ignored) {
                continue;
            }
            if (!canonicalChild.startsWith(canonicalParent + java.io.File.separator)) {
                continue;
            }
            if (!visited.add(canonicalChild) || !child.isFile()) continue;
            checked++;
            LocalHlsScanResult childScan = scanLocalHlsFile(child, false);
            if (childScan != null && childScan.isM3u && childScan.incompatibleFmp4) {
                return true;
            }
        }
        return false;
    }

    static boolean mediaPlaylistHasMpvIncompatibleFmp4Layout(String playlistText) {
        if (playlistText == null || playlistText.isEmpty()) return false;
        try (java.io.BufferedReader reader =
                new java.io.BufferedReader(new java.io.StringReader(playlistText))) {
            return scanHlsReader(reader, false, false).incompatibleFmp4;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static LocalHlsScanResult scanLocalHlsFile(java.io.File file, boolean collectChildren) {
        try (java.io.BufferedReader reader =
                new java.io.BufferedReader(
                        new java.io.InputStreamReader(
                                new java.io.FileInputStream(file),
                                java.nio.charset.StandardCharsets.UTF_8),
                        8192)) {
            return scanHlsReader(reader, true, collectChildren);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static LocalHlsScanResult scanHlsReader(
            java.io.BufferedReader reader, boolean requireExtM3uHeader, boolean collectChildren)
            throws java.io.IOException {
        LocalHlsScanResult res = new LocalHlsScanResult();
        boolean seenHeader = !requireExtM3uHeader;
        boolean hasDiscontinuity = false;
        String firstMapKey = null;
        boolean nextIsStreamPlaylist = false;
        String raw;
        while ((raw = reader.readLine()) != null) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (!seenHeader) {
                if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1).trim();
                }
                if (!line.startsWith("#EXTM3U")) {
                    res.isM3u = false;
                    return res;
                }
                seenHeader = true;
                res.isM3u = true;
                continue;
            }
            if ("#EXT-X-DISCONTINUITY".equals(line)) {
                hasDiscontinuity = true;
                if (firstMapKey != null) {
                    res.incompatibleFmp4 = true;
                    return res;
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                String uri = DownloadManager.attribute(line, "URI");
                if (uri != null && !uri.trim().isEmpty()) {
                    String byteRange = DownloadManager.attribute(line, "BYTERANGE");
                    String mapKey =
                            uri.trim()
                                    + (byteRange != null && !byteRange.trim().isEmpty()
                                            ? ("@" + byteRange.trim())
                                            : "");
                    if (firstMapKey == null) {
                        firstMapKey = mapKey;
                        if (hasDiscontinuity) {
                            res.incompatibleFmp4 = true;
                            return res;
                        }
                    } else if (!firstMapKey.equals(mapKey)) {
                        res.incompatibleFmp4 = true;
                        return res;
                    }
                }
            } else if (collectChildren) {
                if (line.startsWith("#EXT-X-MEDIA:")) {
                    String uri = DownloadManager.attribute(line, "URI");
                    if (uri != null && !uri.trim().isEmpty()) {
                        res.childPlaylists.add(uri.trim());
                    }
                } else if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    nextIsStreamPlaylist = true;
                } else if (!line.startsWith("#")) {
                    if (nextIsStreamPlaylist) {
                        res.childPlaylists.add(line);
                        nextIsStreamPlaylist = false;
                    }
                }
            }
        }
        res.isM3u = seenHeader;
        return res;
    }

    private static java.io.File resolveLocalM3u8File(String playUrl) {
        if (playUrl == null) return null;
        String trimmed = playUrl.trim();
        if (trimmed.isEmpty()) return null;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("rtsp://")
                || lower.startsWith("rtmp://")
                || lower.startsWith("content://")) {
            return null;
        }
        java.io.File file = null;
        if (lower.startsWith("file:")) {
            try {
                java.net.URI parsed = new java.net.URI(trimmed);
                if ("file".equalsIgnoreCase(parsed.getScheme()) && parsed.getPath() != null) {
                    file = new java.io.File(parsed);
                }
            } catch (Exception ignored) {
                int prefixLen = lower.startsWith("file://") ? "file://".length() : "file:".length();
                String rawPath = trimmed.substring(prefixLen).split("[?#]", 2)[0];
                file = new java.io.File(decodePercentUtf8(rawPath));
            }
        } else {
            String rawPath = trimmed.split("[?#]", 2)[0];
            file = new java.io.File(rawPath);
        }
        if (file == null || !isM3uPath(file.getName())) return null;
        return file;
    }

    private static boolean isM3uPath(String name) {
        if (name == null || name.isEmpty()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".m3u8") || lower.endsWith(".m3u");
    }

    private static String decodePercentUtf8(String input) {
        if (input == null || input.indexOf('%') < 0) return input == null ? "" : input;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '%' && i + 2 < input.length()) {
                int hi = Character.digit(input.charAt(i + 1), 16);
                int lo = Character.digit(input.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] utf8 = String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            out.write(utf8, 0, utf8.length);
        }
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    static boolean requiresMedia3ForMpvIncompatibleDash(String playUrl, JSONObject media) {
        String declared = media == null ? null : MediaOptions.mime(media);
        if (declared != null && declared.toLowerCase(Locale.ROOT).contains("dash")) {
            return true;
        }
        if (playUrl == null || playUrl.trim().isEmpty()) return false;
        String trimmed = playUrl.trim();
        if (trimmed.regionMatches(true, 0, "data:application/dash+xml", 0, 25)) {
            return true;
        }
        String lowerFull = trimmed.toLowerCase(Locale.ROOT);
        String clean = lowerFull.split("[?#]", 2)[0];
        if (clean.endsWith(".mpd")) return true;
        int q = lowerFull.indexOf('?');
        if (q >= 0) {
            String query = lowerFull.substring(q + 1);
            if (query.contains("type=mpd")
                    || query.contains("format=mpd")
                    || query.contains("type=dash")
                    || query.contains("format=dash")
                    || query.contains("application/dash+xml")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Marks DASH manifests ({@code .mpd} / {@code application/dash+xml}, e.g. Bilibili HDR/4K DASH)
     * as Media3-routed because bundled Android {@code libmpv.so} is built without {@code libxml2} /
     * {@code ff_dash_demuxer}. Routing directly to Media3 eliminates a wasted MPV failure roundtrip
     * and preserves hardware HDR10 {@code SurfaceView} passthrough instead of trapping fallback
     * playback on an 8-bit SDR {@code TextureView}.
     */
    static boolean annotateDashMpvCompatibility(
            String rawUrl, String effectiveUrl, JSONObject media) {
        boolean incompatible =
                requiresMedia3ForMpvIncompatibleDash(rawUrl, media)
                        || requiresMedia3ForMpvIncompatibleDash(effectiveUrl, media);
        if (media != null) {
            try {
                if (incompatible) {
                    media.put(MEDIA_KEY_MPV_INCOMPATIBLE_DASH, true);
                } else {
                    media.remove(MEDIA_KEY_MPV_INCOMPATIBLE_DASH);
                }
            } catch (Exception ignored) {
            }
        }
        return incompatible;
    }

    static boolean annotateDashMpvCompatibility(String playUrl, JSONObject media) {
        return annotateDashMpvCompatibility(playUrl, null, media);
    }

    /**
     * Pure-JVM policy deciding whether the upcoming playback session will actually instantiate
     * {@link MpvPlayer} (which requires {@code TextureView}) versus {@code Media3} / system player
     * (which should keep {@code SurfaceView} for hardware HDR10 passthrough when user selects
     * fidelity output). Matches {@link #planEngine(int, JSONObject, boolean)} precedence: hard MPV
     * disqualifiers first, then {@code MEDIA_KEY_TRY_MPV_FALLBACK}, then {@code _systemFallback} /
     * {@code _softwareFallback}, then engine preference.
     */
    static boolean isMpvPlannedForVideoOutput(
            int engPref,
            JSONObject media,
            String rawUrl,
            boolean mpvAvailable,
            boolean proactiveDoviMpv,
            boolean isoTarget) {
        if (!mpvAvailable) return false;
        JSONObject m = media == null ? new JSONObject() : media;
        if (requiresMedia3ForMpvIncompatibleDash(rawUrl, m)) {
            return false;
        }
        if (m.optBoolean("_mpvFallback")
                || m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)
                || m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_DASH)) {
            return false;
        }
        JSONObject drmObj = m.optJSONObject("drm");
        String drmScheme =
                drmObj == null
                        ? m.optString("drmScheme", "")
                        : drmObj.optString("scheme", drmObj.optString("type", ""));
        if (!drmScheme.isEmpty()) return false;
        if (m.optBoolean(MEDIA_KEY_TRY_MPV_FALLBACK)) return true;
        if (m.optBoolean("_systemFallback") || m.optBoolean("_softwareFallback")) {
            return false;
        }
        if (engPref == ENGINE_MPV) return true;
        if (engPref == ENGINE_MEDIA3) {
            return m.optBoolean(MEDIA_KEY_PROACTIVE_DOVI_MPV)
                    || m.optBoolean(MEDIA_KEY_PROACTIVE_BLURAY_MPV)
                    || proactiveDoviMpv
                    || isoTarget;
        }
        return false;
    }

    static EnginePlan planEngine(int engPref, JSONObject media, boolean mpvAvailable) {
        JSONObject m = media == null ? new JSONObject() : media;
        JSONObject drmObj = m.optJSONObject("drm");
        String drmScheme =
                drmObj == null
                        ? m.optString("drmScheme", "")
                        : drmObj.optString("scheme", drmObj.optString("type", ""));
        boolean sysFallback = m.optBoolean("_systemFallback");
        boolean swFallback = m.optBoolean("_softwareFallback");
        boolean mpvFallback = m.optBoolean("_mpvFallback");

        if (m.optBoolean(MEDIA_KEY_TRY_MPV_FALLBACK)
                && !mpvFallback
                && mpvAvailable
                && drmScheme.isEmpty()
                && !m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)
                && !m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_DASH)) {
            return new EnginePlan(
                    ENGINE_MPV, false, 0, false, "MPV", "Media3 / 系统播放器异常，已切换 MPV 兼容内核");
        }
        if (sysFallback) {
            return new EnginePlan(
                    ENGINE_SYSTEM, false, 0, false, "Android 系统播放器", "已回退至 Android 系统播放器");
        }
        if (engPref == ENGINE_SYSTEM) {
            return new EnginePlan(ENGINE_SYSTEM, false, 0, false, "Android 系统播放器", "");
        }
        if (engPref == ENGINE_MPV) {
            if (!drmScheme.isEmpty()) {
                return new EnginePlan(
                        ENGINE_MEDIA3,
                        swFallback,
                        swFallback ? m.optInt("_fallbackMode", 2) : 0,
                        false,
                        swFallback ? "Media3 (软解)" : "Media3",
                        "DRM 内容不支持 MPV，已回退 Media3");
            }
            if (!mpvAvailable) {
                return new EnginePlan(
                        ENGINE_MEDIA3,
                        swFallback,
                        swFallback ? m.optInt("_fallbackMode", 2) : 0,
                        false,
                        swFallback ? "Media3 (软解)" : "Media3",
                        "当前设备不支持 MPV，已回退 Media3");
            }
            if (m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)) {
                return new EnginePlan(
                        ENGINE_MEDIA3,
                        swFallback,
                        swFallback ? m.optInt("_fallbackMode", 2) : 0,
                        false,
                        swFallback ? "Media3 (软解)" : "Media3",
                        "离线多段 fMP4 HLS 不兼容 MPV，本次已回退 Media3（全局仍为 MPV）");
            }
            if (m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_DASH)) {
                return new EnginePlan(
                        ENGINE_MEDIA3,
                        swFallback,
                        swFallback ? m.optInt("_fallbackMode", 2) : 0,
                        false,
                        swFallback ? "Media3 (软解)" : "Media3",
                        "DASH 流媒体需使用 Media3 解析，本次已自动使用 Media3（全局仍为 MPV）");
            }
            if (!mpvFallback && !swFallback) {
                return new EnginePlan(ENGINE_MPV, false, 0, false, "MPV", "");
            }
            return new EnginePlan(
                    ENGINE_MEDIA3,
                    swFallback,
                    swFallback ? m.optInt("_fallbackMode", 2) : 0,
                    false,
                    swFallback ? "Media3 (软解)" : "Media3",
                    swFallback ? "MPV 与硬解失败，已回退 Media3 软解" : "MPV 播放失败，已回退 Media3");
        }
        boolean preferIjk =
                engPref == ENGINE_IJK
                        || (engPref == ENGINE_MEDIA3
                                && (m.optBoolean("live") || m.optInt("playerType", 0) == 2));
        if (swFallback) {
            return new EnginePlan(
                    preferIjk ? ENGINE_IJK : ENGINE_MEDIA3,
                    true,
                    m.optInt("_fallbackMode", 2),
                    preferIjk,
                    preferIjk ? "IJK (软解)" : "Media3 (软解)",
                    "硬件解码异常，已回退软件解码");
        }
        if (engPref == ENGINE_MEDIA3
                && !mpvFallback
                && !swFallback
                && mpvAvailable
                && drmScheme.isEmpty()
                && !m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)
                && !m.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_DASH)
                && (m.optBoolean(MEDIA_KEY_PROACTIVE_DOVI_MPV)
                        || m.optBoolean(MEDIA_KEY_PROACTIVE_BLURAY_MPV))) {
            return new EnginePlan(ENGINE_MPV, false, 0, false, "MPV", "");
        }
        if (preferIjk) {
            return new EnginePlan(ENGINE_IJK, false, 0, true, "IJK 兼容模式", "");
        }
        return new EnginePlan(ENGINE_MEDIA3, false, 0, false, "Media3", "");
    }

    interface SessionOwnership {
        boolean isCurrentOwner();
    }

    interface MainThreadDispatcher {
        void post(Runnable action);
    }

    interface PlayerFactory<P> {
        P createAndAttach() throws Throwable;
    }

    interface LaunchErrorHandler {
        void onError(Throwable error);
    }

    /**
     * Authoritative fullscreen playback ownership check verified on the main thread before creating
     * or starting a fullscreen player. Prevents a delayed offline/network prepare task from creating
     * or starting playback after the user leaves fullscreen (including returning to cached
     * {@link MobileRootShell}) or launches a newer playback session.
     */
    static boolean isFullscreenSessionActive(MainActivity a, int ticket, int sessionId) {
        return a != null
                && !a.isFinishing()
                && !a.isDestroyed()
                && a.generation == ticket
                && a.fullscreenPlaybackSession == sessionId
                && a.current != null
                && a.current.player;
    }

    /**
     * Authoritative guard for delayed/posted fullscreen retry callbacks (network reconnect, EOF
     * reconnect, kernel fallback, line hop, and live quality failover). Requires both the playback
     * session ID and the target line/episode to remain unchanged so an expired retry from episode A
     * can never overwrite {@code a.activeEpisode} or hijack playback after switching to episode B.
     */
    static boolean isFullscreenRetrySessionActive(
            MainActivity a,
            int ticket,
            int sessionId,
            Cms.Line expectedLine,
            Cms.Episode expectedEpisode) {
        if (a == null
                || a.isFinishing()
                || a.isDestroyed()
                || a.generation != ticket
                || a.fullscreenPlaybackSession != sessionId) {
            return false;
        }
        if (a.current != null && !a.current.player) {
            return false;
        }
        if (expectedLine != null && a.activeLine != expectedLine) {
            return false;
        }
        if (expectedEpisode != null && a.activeEpisode != expectedEpisode) {
            return false;
        }
        return true;
    }

    /**
     * Runs player instantiation and attachment on the main thread ONLY when {@code ownership}
     * still holds at commit time. This guarantees a stale background prepare task can never
     * construct a process-singleton player (such as {@link MpvPlayer}) and release a newer active
     * session.
     */
    static <P> void commitPreparedLaunchOnMain(
            MainThreadDispatcher mainThread,
            final SessionOwnership ownership,
            final PlayerFactory<P> createAndAttach,
            final LaunchErrorHandler onError) {
        mainThread.post(
                () -> {
                    if (!ownership.isCurrentOwner()) {
                        return;
                    }
                    try {
                        createAndAttach.createAndAttach();
                    } catch (Throwable err) {
                        if (onError != null && ownership.isCurrentOwner()) {
                            onError.onError(err);
                        }
                    }
                });
    }

    static EnginePlan createPlayerWithPlan(
            MainActivity a, Cms.Episode ep, EnginePlan plan, MoviePlayer[] outPlayer) {
        MoviePlayer candidate;
        EnginePlan actual = plan;
        if (plan.engine == ENGINE_SYSTEM) {
            candidate = new SystemPlayer(a);
        } else if (plan.engine == ENGINE_MPV) {
            try {
                candidate = new MpvPlayer(a);
            } catch (Throwable mpvInitErr) {
                if (!shouldAutoSwitchKernel(a)) {
                    AppLog.w(
                            "PlaybackController",
                            "MPV init failed with auto-switch kernel disabled",
                            mpvInitErr);
                    outPlayer[0] = null;
                    throw new IllegalStateException(
                            "MPV 初始化失败（已关闭自动切核），请手动切换内核或开启自动切核", mpvInitErr);
                }
                AppLog.w(
                        "PlaybackController",
                        "MPV init failed, falling back to Media3",
                        mpvInitErr);
                candidate = new MoviePlayer(a);
                actual =
                        new EnginePlan(
                                ENGINE_MEDIA3, false, 0, false, "Media3", "MPV 初始化失败，已回退 Media3");
            }
        } else if (plan.softwareFallback) {
            candidate = new MoviePlayer(a, plan.fallbackMode, plan.preferIjk);
        } else if (plan.preferIjk) {
            candidate = MoviePlayer.createIjk(a);
        } else {
            candidate = new MoviePlayer(a);
        }
        outPlayer[0] = candidate;
        return actual;
    }

    static boolean shouldAutoSwitchKernel(MainActivity a) {
        return a == null
                || a.isTvDevice()
                || a.mobilePrefs().getBoolean(Prefs.AUTO_SWITCH_KERNEL, true);
    }

    // A decoder can report a small positive timestamp before it applies the pending seek.
    static int recoveryPosition(boolean prepared, int reported, int pending) {
        return !prepared && pending > 0 ? pending : reported;
    }

    static int resolveFallbackResumePosition(
            int currentPosMs, int fallbackSavedPosMs, int existingResumeAtMs) {
        if (currentPosMs > 0) return currentPosMs;
        if (fallbackSavedPosMs > 0) return fallbackSavedPosMs;
        return Math.max(0, existingResumeAtMs);
    }

    static final class FullscreenFallbackAction {
        static final int ACTION_NONE = 0;
        static final int ACTION_MPV_TO_MEDIA3 = 1;
        static final int ACTION_HW_RETRY = 2;
        static final int ACTION_SOFTWARE_FALLBACK = 3;
        static final int ACTION_SYSTEM_FALLBACK = 4;
        static final int ACTION_MEDIA3_TO_MPV = 5;

        final int action;
        final int resumeAtMs;
        final long delayMs;
        final String statusText;

        FullscreenFallbackAction(int action, int resumeAtMs, long delayMs, String statusText) {
            this.action = action;
            this.resumeAtMs = Math.max(0, resumeAtMs);
            this.delayMs = Math.max(0L, delayMs);
            this.statusText = statusText == null ? "" : statusText;
        }

        static final FullscreenFallbackAction NONE =
                new FullscreenFallbackAction(ACTION_NONE, 0, 0L, "");
    }

    static FullscreenFallbackAction decideFullscreenKernelFallback(
            boolean isMpv,
            int errorWhat,
            int decoderMode,
            int enginePref,
            JSONObject media,
            boolean unsupportedDv5,
            int softFallbackMode,
            int currentPosMs,
            int bookmarkPosMs,
            int existingResumeAtMs,
            boolean autoSwitchKernel) {
        return decideFullscreenKernelFallback(
                isMpv,
                errorWhat,
                decoderMode,
                enginePref,
                media,
                unsupportedDv5,
                softFallbackMode,
                currentPosMs,
                bookmarkPosMs,
                existingResumeAtMs,
                autoSwitchKernel,
                false);
    }

    /**
     * Unified fullscreen kernel-fallback decision enforcing {@link Prefs#AUTO_SWITCH_KERNEL} and
     * preserving the playback position across kernel switches.
     */
    static FullscreenFallbackAction decideFullscreenKernelFallback(
            boolean isMpv,
            int errorWhat,
            int decoderMode,
            int enginePref,
            JSONObject media,
            boolean unsupportedDv5,
            int softFallbackMode,
            int currentPosMs,
            int bookmarkPosMs,
            int existingResumeAtMs,
            boolean autoSwitchKernel,
            boolean mpvAvailable) {
        if (media == null) return FullscreenFallbackAction.NONE;
        int resumePos =
                resolveFallbackResumePosition(currentPosMs, bookmarkPosMs, existingResumeAtMs);
        if (isMpv && !media.optBoolean("_mpvFallback")) {
            if (!autoSwitchKernel) {
                if (errorWhat == MpvPlayer.ERROR_WHAT_FD_LEAK
                        && !media.optBoolean(MEDIA_KEY_MPV_FD_RETRY)) {
                    try {
                        media.put(MEDIA_KEY_MPV_FD_RETRY, true);
                    } catch (Exception ignored) {
                    }
                    return new FullscreenFallbackAction(
                            FullscreenFallbackAction.ACTION_HW_RETRY,
                            resumePos,
                            0L,
                            "检测到播放器渲染句柄异常，正在自动恢复 MPV…");
                }
                if (errorWhat == -2 && !media.optBoolean(MEDIA_KEY_MPV_FREEZE_RETRY)) {
                    try {
                        media.put(MEDIA_KEY_MPV_FREEZE_RETRY, true);
                    } catch (Exception ignored) {
                    }
                    return new FullscreenFallbackAction(
                            FullscreenFallbackAction.ACTION_HW_RETRY,
                            resumePos,
                            0L,
                            "检测到画面卡住，正在恢复 MPV 解码管线…");
                }
                return FullscreenFallbackAction.NONE;
            }
            try {
                media.put("_mpvFallback", true);
            } catch (Exception ignored) {
            }
            return new FullscreenFallbackAction(
                    FullscreenFallbackAction.ACTION_MPV_TO_MEDIA3,
                    resumePos,
                    0L,
                    errorWhat == MpvPlayer.ERROR_WHAT_FD_LEAK
                            ? "MPV 渲染句柄异常，已自动切换 Media3 续播…"
                            : (errorWhat == -2
                                    ? "MPV 画面卡住，已自动切换 Media3 续播…"
                                    : "MPV 播放异常，正在切换 Media3 内核…"));
        }
        if (PlaybackFailure.decoderFallback(errorWhat) && decoderMode == 0) {
            if (!autoSwitchKernel) {
                return FullscreenFallbackAction.NONE;
            }
            if (currentPosMs >= 5000
                    && !media.optBoolean("_hwRetry")
                    && !media.optBoolean("_softwareFallback")
                    && !media.optBoolean("_systemFallback")
                    && !unsupportedDv5) {
                try {
                    media.put("_hwRetry", true);
                } catch (Exception ignored) {
                }
                return new FullscreenFallbackAction(
                        FullscreenFallbackAction.ACTION_HW_RETRY,
                        resumePos,
                        250L,
                        "解码器波动，正在重新初始化硬件解码…");
            }
            if (!media.optBoolean("_softwareFallback") && !unsupportedDv5) {
                try {
                    media.put("_softwareFallback", true);
                    media.put("_fallbackMode", softFallbackMode);
                } catch (Exception ignored) {
                }
                return new FullscreenFallbackAction(
                        FullscreenFallbackAction.ACTION_SOFTWARE_FALLBACK,
                        resumePos,
                        0L,
                        "正在尝试内置软解码…");
            }
            if (!media.optBoolean("_systemFallback")
                    && enginePref != ENGINE_SYSTEM
                    && !unsupportedDv5) {
                try {
                    media.put("_systemFallback", true);
                } catch (Exception ignored) {
                }
                return new FullscreenFallbackAction(
                        FullscreenFallbackAction.ACTION_SYSTEM_FALLBACK,
                        resumePos,
                        0L,
                        "正在切换至系统硬件播放器…");
            }
        }
        JSONObject drmObj = media.optJSONObject("drm");
        String drmScheme =
                drmObj == null
                        ? media.optString("drmScheme", "")
                        : drmObj.optString("scheme", drmObj.optString("type", ""));
        if (autoSwitchKernel
                && mpvAvailable
                && !isMpv
                && enginePref != ENGINE_MPV
                && drmScheme.isEmpty()
                && !media.optBoolean("_mpvFallback")
                && !media.optBoolean(MEDIA_KEY_TRY_MPV_FALLBACK)
                && !media.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)
                && !media.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_DASH)) {
            try {
                media.put(MEDIA_KEY_TRY_MPV_FALLBACK, true);
                if (unsupportedDv5) {
                    media.put(MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI, true);
                }
            } catch (Exception ignored) {
            }
            return new FullscreenFallbackAction(
                    FullscreenFallbackAction.ACTION_MEDIA3_TO_MPV,
                    resumePos,
                    0L,
                    unsupportedDv5 ? "检测到杜比视界 Profile 5，正在切换 MPV 色彩映射内核…" : "正在尝试 MPV 兼容内核…");
        }
        return FullscreenFallbackAction.NONE;
    }

    static String advanceFallbackPlan(
            JSONObject media, int activeEngine, boolean softwareActive, boolean autoSwitchKernel) {
        return advanceFallbackPlan(
                media, activeEngine, softwareActive, autoSwitchKernel, false, false, false);
    }

    static String advanceFallbackPlan(
            JSONObject media,
            int activeEngine,
            boolean softwareActive,
            boolean autoSwitchKernel,
            boolean mpvAvailable,
            boolean wasProxiedLoopback) {
        return advanceFallbackPlan(
                media,
                activeEngine,
                softwareActive,
                autoSwitchKernel,
                mpvAvailable,
                wasProxiedLoopback,
                false);
    }

    /**
     * Advances the shared engine fallback ladder ({@code Proxy->Direct -> MPV -> Media3 -> Media3 SW
     * -> System -> MPV}) when {@code autoSwitchKernel} is enabled. For Dolby Vision Profile 5 on
     * devices lacking native DV hardware codecs, skips Media3 SW and Android {@code MediaPlayer}
     * (which produces purple/green IPT-PQ-C2 corruption) and escalates directly to MPV.
     */
    static String advanceFallbackPlan(
            JSONObject media,
            int activeEngine,
            boolean softwareActive,
            boolean autoSwitchKernel,
            boolean mpvAvailable,
            boolean wasProxiedLoopback,
            boolean unsupportedDv5) {
        if (!autoSwitchKernel || media == null) return null;
        try {
            if (wasProxiedLoopback && !media.optBoolean(MEDIA_KEY_DIRECT_URL_FALLBACK)) {
                media.put(MEDIA_KEY_DIRECT_URL_FALLBACK, true);
                clearTransientFallbackFlags(media);
                return "本地代理异常，已自动切换直连播放";
            }
            if (activeEngine == ENGINE_MPV && !media.optBoolean("_mpvFallback")) {
                media.put("_mpvFallback", true);
                return "MPV 播放异常，已自动回退 Media3";
            }
            if (!unsupportedDv5
                    && (activeEngine == ENGINE_MEDIA3 || activeEngine == ENGINE_IJK)
                    && !softwareActive
                    && !media.optBoolean("_softwareFallback")) {
                media.put("_softwareFallback", true);
                media.put("_fallbackMode", 2);
                return "硬解异常，已自动切换软件解码";
            }
            if (!unsupportedDv5
                    && activeEngine != ENGINE_SYSTEM
                    && activeEngine != ENGINE_MPV
                    && !media.optBoolean("_systemFallback")) {
                media.put("_systemFallback", true);
                return "已自动切换 Android 系统播放器";
            }
            JSONObject drmObj = media.optJSONObject("drm");
            String drmScheme =
                    drmObj == null
                            ? media.optString("drmScheme", "")
                            : drmObj.optString("scheme", drmObj.optString("type", ""));
            if (mpvAvailable
                    && activeEngine != ENGINE_MPV
                    && drmScheme.isEmpty()
                    && !media.optBoolean("_mpvFallback")
                    && !media.optBoolean(MEDIA_KEY_TRY_MPV_FALLBACK)
                    && !media.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_LOCAL_HLS)
                    && !media.optBoolean(MEDIA_KEY_MPV_INCOMPATIBLE_DASH)) {
                media.put(MEDIA_KEY_TRY_MPV_FALLBACK, true);
                if (unsupportedDv5) {
                    media.put(MEDIA_KEY_FORCE_MPV_SOFTWARE_DOVI, true);
                }
                return unsupportedDv5 ? "检测到杜比视界 Profile 5，已自动切换 MPV 色彩映射内核" : "已自动切换 MPV 兼容内核";
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static int computeDanmakuTopInsetPx(int rootWidth, int rootHeight, int displayCutoutTopPx) {
        if (rootWidth <= 0 || rootHeight <= 0 || rootWidth >= rootHeight) {
            return 0;
        }
        return Math.max(0, displayCutoutTopPx);
    }

    static boolean wasLoopbackCacheOrHlsUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            java.net.URI uri = java.net.URI.create(url.trim());
            if (!ProxyAddress.isLoopbackHost(uri.getHost())) return false;
            String path = uri.getPath();
            return path != null && (path.startsWith("/kcache/") || path.startsWith("/hls"));
        } catch (Exception ignored) {
            return false;
        }
    }

    static void clearTransientFallbackFlags(JSONObject media) {
        if (media == null) return;
        media.remove("_hwRetry");
        media.remove("_softwareFallback");
        media.remove("_fallbackMode");
        media.remove("_systemFallback");
        media.remove("_tryMpvFallback");
        media.remove("_mpvFallback");
        media.remove("_mpvToMedia3Fallback");
        media.remove(MEDIA_KEY_MPV_FREEZE_RETRY);
        media.remove(MEDIA_KEY_MPV_FREEZE_FROM_HWDEC);
        media.remove(MEDIA_KEY_MPV_FD_RETRY);
    }

    static void clearAllManualSwitchFlags(JSONObject media) {
        if (media == null) return;
        clearTransientFallbackFlags(media);
        media.remove(MEDIA_KEY_SINGLE_PLAY_FALLBACK_FROM_MPV);
        media.remove(MEDIA_KEY_DIRECT_URL_FALLBACK);
        media.remove("_eofReconnectCount");
        media.remove("_ioReconnectCount");
    }

    static void launchExternalPlayer(MainActivity a, Cms.Video v, Cms.Episode ep) {
        if (a == null) return;
        if (ep == null || ep.url == null || ep.url.trim().isEmpty()) {
            a.toast("当前播放地址尚未就绪");
            return;
        }
        String raw = ep.url.trim();
        if (raw.startsWith("//")) raw = "https:" + raw;
        Map<String, String> headers = new LinkedHashMap<>(ep.headers);
        raw = MediaOptions.stripInlineHeaders(raw, headers);
        try {
            String launchUrl =
                    Cms.isHttp(raw)
                            ? ProxyAddress.normalizeMediaHttpUrl(Cms.normalizeHttp(raw))
                            : raw;
            android.content.Intent intent =
                    new android.content.Intent(android.content.Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse(launchUrl), "video/*");
            String title =
                    (v != null && v.title != null && !v.title.isEmpty() ? v.title + " - " : "")
                            + (ep.name != null ? ep.name : "");
            if (!title.isEmpty()) {
                intent.putExtra("title", title);
            }
            if (!headers.isEmpty()) {
                java.util.ArrayList<String> pairs = new java.util.ArrayList<>();
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        pairs.add(entry.getKey());
                        pairs.add(entry.getValue());
                    }
                }
                if (!pairs.isEmpty()) {
                    intent.putExtra("headers", pairs.toArray(new String[0]));
                }
            }
            a.startActivity(android.content.Intent.createChooser(intent, "选择外部播放器打开"));
        } catch (Exception e) {
            a.toast("未找到可用的外部播放器");
        }
    }

    static long resolveVodPrepareTimeoutMs(String streamDrive, boolean baiduDrive, boolean isIso) {
        if (baiduDrive) return 30_000L;
        if (isIso) return 25_000L;
        if (streamDrive != null && !streamDrive.trim().isEmpty()) return 25_000L;
        return 0L;
    }

    static String preparePlayUrl(
            MainActivity a, Cms.Site s, Cms.Episode ep, Map<String, String> mediaHeaders)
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
                BlurayIsoProxy.Lease isoLease = isoProxy.open(rawPlayUrl, mediaHeaders);
                if (isoLease != null) {
                    if (ep.media != null) {
                        String prevLeaseId = ep.media.optString("_blurayLeaseId", "").trim();
                        if (!prevLeaseId.isEmpty() && !prevLeaseId.equals(isoLease.id)) {
                            BlurayIsoProxy.releaseLeaseIfActive(prevLeaseId);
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
        if (ep.media != null && ep.media.optBoolean(MEDIA_KEY_DIRECT_URL_FALLBACK)) {
            return rawPlayUrl;
        }
        String playUrl = rawPlayUrl;
        String declaredMime = MediaOptions.mime(ep.media);
        boolean hlsAdStripEnabled = a.prefs.getBoolean(Prefs.HLS_AD_STRIP, false);
        MediaDiskCache.hlsAdStripEnabled = hlsAdStripEnabled;
        if (!isLiveStream
                && (a.prefs.getBoolean(Prefs.HLS_PROXY_ENABLED, true) || hlsAdStripEnabled)
                && HlsStreamProxy.looksLikeHls(rawPlayUrl, declaredMime)) {
            try {
                SourceController.ensureProxy(a, a.config != null ? a.config : new Cms.Config());
                playUrl = HlsStreamProxy.register(rawPlayUrl, mediaHeaders, hlsAdStripEnabled);
            } catch (Exception proxyErr) {
                AppLog.w("PlaybackController", "HLS proxy fallback to direct URL", proxyErr);
            }
        } else if (!isLiveStream
                && !isoTarget
                && !isoMountFailed
                && !rawPlayUrl.toLowerCase(Locale.ROOT).split("[?#]", 2)[0].endsWith(".iso")) {
            int cacheMb = a.prefs.getInt(Prefs.MEDIA_CACHE_MB, 256);
            if (cacheMb > 0
                    && !requiresMedia3ForMpvIncompatibleDash(rawPlayUrl, ep.media)
                    && MediaDiskCache.isCacheableDirectUrl(rawPlayUrl, declaredMime)) {
                try {
                    SourceController.ensureProxy(a, a.config != null ? a.config : new Cms.Config());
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

    static void releasePlayer(MainActivity a) {
        releasePlayer(a, "");
    }

    static void releasePlayer(MainActivity a, String keepCloudLeaseId) {
        releasePlayer(a, keepCloudLeaseId, "");
    }

    static void releasePlayer(MainActivity a, String keepCloudLeaseId, String keepBlurayLeaseId) {
        if (a == null) return;
        cancelPlaybackResolution(a);
        stopWeb(a);
        // Immediately revoke any in-flight fullscreen PLAYER_INIT session before releasing active
        // resources so delayed background init can never create or start a player after exit.
        a.fullscreenPlaybackSession++;
        clearFullscreenTasks(a);
        ISO_PROBE_IN_FLIGHT.remove(a);
        a.fullscreenInlineReturn = null;
        String safeKeepCloud = keepCloudLeaseId == null ? "" : keepCloudLeaseId;
        String safeKeepBluray = keepBlurayLeaseId == null ? "" : keepBlurayLeaseId;
        String effectiveCloudLease =
                !a.inlineReturnLeaseId.isEmpty()
                        ? a.inlineReturnLeaseId
                        : (!safeKeepCloud.isEmpty()
                                ? safeKeepCloud
                                : MobileFloatingMiniPlayer.activeCloudLeaseId(a));
        String effectiveBlurayLease =
                !safeKeepBluray.isEmpty()
                        ? safeKeepBluray
                        : (!readInlineReturnBlurayLeaseSafe(a).isEmpty()
                                ? readInlineReturnBlurayLeaseSafe(a)
                                : MobileFloatingMiniPlayer.activeBlurayLeaseId(a));
        if (a.pendingLiveHandoff != null) {
            LivePlayerHandoff orphan = a.pendingLiveHandoff;
            a.pendingLiveHandoff = null;
            cleanupOrphanedLiveHandoff(a, orphan, effectiveCloudLease, effectiveBlurayLease);
        }
        OnlineSubtitleDanmakuService.cancelPendingSelection();
        PersonalNetdiskBrowser.releaseActiveLeaseExcept(effectiveCloudLease);
        SeekCommitGuard guard = SeekCommitGuard.forHost(a);
        guard.onSeekFailedOrCancelled();
        guard.buffering = false;
        if (a.inlinePlayer != null) {
            a.inlinePlayer.detach();
            a.inlinePlayer = null;
        }
        if (a.markerHost != null) a.markerHost.abort();
        if (a.playerChrome != null) a.playerChrome.cancelEpisodeHoldSwitch();
        finishSeek(a, false);
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        a.playerLocked = false;
        if (a.touchPlayerGesture != null) {
            a.touchPlayerGesture.onPlayerReleased();
            TouchPlayerGesture.followSystemBrightness(a);
        }
        a.touchPlayerGesture = null;
        if (a.foldableTabletop != null) {
            a.foldableTabletop.detach();
            a.foldableTabletop = null;
        }
        if (a.mobilePlayerOverlay != null) {
            a.mobilePlayerOverlay.detach();
            a.mobilePlayerOverlay = null;
        }
        a.clearLiveNumber();
        savePlaybackHistory(a, true);
        stopEmbySession(a);
        a.miniMode = false;
        a.miniDetails = null;
        VideoOutput outgoingOutput = a.playbackControls != null ? a.playbackControls.surface : null;
        if (a.playbackControls != null) a.playbackControls.close();
        a.playbackControls = null;
        a.prepared = false;
        a.playing = false;
        a.syncAutoPip();
        if (a.player != null) {
            MoviePlayer outgoing = a.player;
            a.player = null;
            try {
                PlaybackEngineCleanup.release(outgoing);
            } catch (Exception error) {
                AppLog.w("PlaybackController", "player.release failed", error);
            }
        }
        if (outgoingOutput != null) outgoingOutput.discard();
        a.playerChrome = null;
        a.playerOverlay = null;
        a.playbackLayer = null;
        a.playClock = null;
        a.playStatus = null;
        String finalBlurayLease =
                !safeKeepBluray.isEmpty()
                        ? safeKeepBluray
                        : (!readInlineReturnBlurayLeaseSafe(a).isEmpty()
                                ? readInlineReturnBlurayLeaseSafe(a)
                                : MobileFloatingMiniPlayer.activeBlurayLeaseId(a));
        BlurayIsoProxy.releaseInactiveLeases(a, finalBlurayLease);
        VideoOutput.setWindowHdrMode(a, false);
        android.view.Window win = a.getWindow();
        if (win != null && !MobileFloatingMiniPlayer.isPlaying(a)) {
            win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    static boolean dispatchPlaybackKey(MainActivity a, KeyEvent event) {
        if (a.current == null
                || !a.current.player
                || a.miniMode
                || (a.playbackControls != null && a.playbackControls.dialogOpen)) return false;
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
        if (a.isTvDevice()
                && key == KeyEvent.KEYCODE_DPAD_UP
                && a.playbackControls != null
                && a.playbackControls.markers().open(event)) return true;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        View focus = a.getCurrentFocus();
        boolean horizontal =
                key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (a.seekGesture.active && !horizontal && down)
            finishSeek(a, key != KeyEvent.KEYCODE_BACK);
        boolean confirm = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        if (confirm
                && (!a.controlsVisible
                        || focus == a.root
                        || a.playbackControls != null && focus == a.playbackControls.timeline)) {
            if (down && event.getRepeatCount() == 0) {
                togglePlayback(a);
                showControls(a, true);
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
                        || !a.controlsVisible
                        || focus == a.root
                        || a.playbackControls != null && focus == a.playbackControls.timeline)) {
            int direction = key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
            if (down) {
                if (!a.seekGesture.active && event.getRepeatCount() == 0
                        || a.seekGesture.active
                                && a.seekGesture.direction != direction
                                && event.getRepeatCount() == 0) beginSeek(a, direction);
            } else if (event.getAction() == KeyEvent.ACTION_UP
                    && a.seekGesture.active
                    && a.seekGesture.direction == direction) finishSeek(a, !event.isCanceled());
            return true;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || key == KeyEvent.KEYCODE_MEDIA_PLAY
                || key == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (down && event.getRepeatCount() == 0) {
                if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        || (key == KeyEvent.KEYCODE_MEDIA_PLAY && !a.playing)
                        || (key == KeyEvent.KEYCODE_MEDIA_PAUSE && a.playing)) togglePlayback(a);
                showControls(a, true);
            }
            return true;
        }
        if (a.controlsVisible && down) scheduleHide(a);
        return false;
    }
}
