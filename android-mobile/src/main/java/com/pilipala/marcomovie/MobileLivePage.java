package com.pilipala.marcomovie;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Rational;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import org.json.JSONObject;

/**
 * Redesigned Mobile Live TV Page (Day/Night {@link MobileTheme} + {@link MobileIcons} +
 * {@link MobileMotion}):
 * - Portrait top {@code 16:9} inline live preview window with subtle buffering indicator, EPG info,
 *   stream line switcher, and vector fullscreen button into landscape live player
 * - {@link MobileSectionGroup#searchBar} with animated clear button + 0-match recovery CTA
 * - Bottom dual-column Group sidebar (left) + in-place highlighted Channel & EPG cards (right,
 *   preserving scroll position on channel selection).
 */
final class MobileLivePage {
    /**
     * Pure-JVM snapshot preserving Live TV source, group, search filter, left/right scroll offsets,
     * AND active preview channel + stream across single or consecutive same-direction
     * foldable/split-screen relayouts (including consecutive resizes before a slow catalog load
     * completes).
     */
    static final class LiveRelayoutState {
        final String sourceUrl;
        final int sourceIndex;
        final int groupIndex;
        final String groupName;
        final String filterQuery;
        final int groupScrollY;
        final int channelScrollY;
        final int previewGroupIndex;
        final String previewGroupName;
        final String channelName;
        final String streamUrl;
        final int streamIndex;

        LiveRelayoutState(
                String sourceUrl,
                int sourceIndex,
                int groupIndex,
                String filterQuery,
                int groupScrollY,
                int channelScrollY) {
            this(
                    sourceUrl,
                    sourceIndex,
                    groupIndex,
                    "",
                    filterQuery,
                    groupScrollY,
                    channelScrollY,
                    -1,
                    "",
                    "",
                    "",
                    0);
        }

        LiveRelayoutState(
                String sourceUrl,
                int sourceIndex,
                int groupIndex,
                String filterQuery,
                int groupScrollY,
                int channelScrollY,
                String channelName,
                String streamUrl,
                int streamIndex) {
            this(
                    sourceUrl,
                    sourceIndex,
                    groupIndex,
                    "",
                    filterQuery,
                    groupScrollY,
                    channelScrollY,
                    groupIndex,
                    "",
                    channelName,
                    streamUrl,
                    streamIndex);
        }

        LiveRelayoutState(
                String sourceUrl,
                int sourceIndex,
                int groupIndex,
                String groupName,
                String filterQuery,
                int groupScrollY,
                int channelScrollY,
                int previewGroupIndex,
                String previewGroupName,
                String channelName,
                String streamUrl,
                int streamIndex) {
            this.sourceUrl = sourceUrl == null ? "" : sourceUrl;
            this.sourceIndex = Math.max(0, sourceIndex);
            this.groupIndex = Math.max(0, groupIndex);
            this.groupName = groupName == null ? "" : groupName;
            this.filterQuery = filterQuery == null ? "" : filterQuery;
            this.groupScrollY = Math.max(0, groupScrollY);
            this.channelScrollY = Math.max(0, channelScrollY);
            this.previewGroupIndex = previewGroupIndex;
            this.previewGroupName = previewGroupName == null ? "" : previewGroupName;
            this.channelName = channelName == null ? "" : channelName;
            this.streamUrl = streamUrl == null ? "" : streamUrl;
            this.streamIndex = Math.max(0, streamIndex);
        }
    }

    /**
     * One-shot live {@link MoviePlayer} transfer from fullscreen Live playback or same-tab relayout
     * back into {@link MobileLivePage} so exiting fullscreen or rotating preserves the already
     * connected stream with zero network reconnect.
     */
    static final class LiveReturnHandoff {
        final MoviePlayer player;
        final LiveCatalog.Source source;
        final LiveCatalog.Group group;
        final int groupIndex;
        final LiveCatalog.Channel channel;
        final LiveCatalog.Stream stream;
        final String resolvedUrl;
        final boolean playing;
        final int videoWidth;
        final int videoHeight;
        final VideoOutput.RetainedSurface retainedSurface;

        LiveReturnHandoff(
                MoviePlayer player,
                LiveCatalog.Source source,
                LiveCatalog.Group group,
                int groupIndex,
                LiveCatalog.Channel channel,
                LiveCatalog.Stream stream,
                String resolvedUrl,
                boolean playing,
                int videoWidth,
                int videoHeight,
                VideoOutput.RetainedSurface retainedSurface) {
            this.player = player;
            this.source = source;
            this.group = group;
            this.groupIndex = groupIndex;
            this.channel = channel;
            this.stream = stream;
            this.resolvedUrl = resolvedUrl == null ? "" : resolvedUrl;
            this.playing = playing;
            this.videoWidth = Math.max(0, videoWidth);
            this.videoHeight = Math.max(0, videoHeight);
            this.retainedSurface = retainedSurface;
        }
    }

    private static final int MAX_REMEMBERED_LIVE_SOURCES = 16;

    private static LiveRelayoutState pendingRelayoutState;
    private static Runnable activeCaptureHook;
    private static LiveReturnHandoff pendingReturnHandoff;
    private static Runnable activeAdoptReturnHook;

    static void recordRelayoutState(LiveRelayoutState state) {
        pendingRelayoutState = state;
    }

    static void stageReturnHandoff(LiveReturnHandoff handoff) {
        releasePendingReturnHandoff();
        pendingReturnHandoff = handoff;
    }

    static boolean hasPendingReturnHandoff() {
        return pendingReturnHandoff != null && pendingReturnHandoff.player != null;
    }

    private interface PreviewSurfaceReplacer {
        void accept(VideoOutput.RetainedSurface adopted, MoviePlayer ownerForUnconsumed);
    }

    private interface RelayoutStateApplier {
        void accept(LiveRelayoutState returnedState);
    }

    private interface ChannelFullscreenLauncher {
        void accept(LiveCatalog.Channel targetCh, LiveCatalog.Stream targetSt);
    }

    private interface LiveFailoverTrigger {
        boolean trigger(
                LiveCatalog.Channel activeCh, LiveCatalog.Stream failedStream, String reasonLabel);
    }

    private interface LiveStallWatchdogArmer {
        void arm(
                int seq,
                MoviePlayer mp,
                LiveCatalog.Channel activeCh,
                LiveCatalog.Stream activeSt,
                boolean initialConnect);
    }

    private interface PipBridge {
        boolean isActiveForPip();

        Rational pipAspectRatio();

        Rect stageScreenRect();

        void setSystemPipMode(boolean inPip);
    }

    private static final long LIVE_HEALTHY_RESET_DELAY_MS = 8000L;
    private static final WeakHashMap<MainActivity, PipBridge> ACTIVE_PIP = new WeakHashMap<>();
    private static java.lang.ref.WeakReference<MainActivity> activeHooksOwner;

    static boolean shouldAllowLiveInlinePip(
            boolean onHome, int activeTab, boolean playerReady, boolean stageAttached) {
        return shouldAllowLiveInlinePip(onHome, activeTab, playerReady, stageAttached, true);
    }

    static boolean shouldAllowLiveInlinePip(
            boolean onHome,
            int activeTab,
            boolean playerReady,
            boolean stageAttached,
            boolean playing) {
        return onHome
                && activeTab == MobileRootShell.TAB_LIVE
                && playerReady
                && stageAttached
                && playing;
    }

    static void clearForActivity(MainActivity a) {
        if (a == null) return;
        PipBridge bridge = ACTIVE_PIP.remove(a);
        if (bridge != null) {
            try {
                bridge.setSystemPipMode(false);
            } catch (Throwable ignored) {
            }
        }
        MainActivity owner = activeHooksOwner != null ? activeHooksOwner.get() : null;
        if (owner == null || owner == a) {
            activeHooksOwner = null;
            activeStopPreviewHook = null;
            activeStartPreviewHook = null;
            activeAdoptReturnHook = null;
            activeCaptureHook = null;
        }
    }

    static int[] computePipAspectPair(int videoW, int videoH) {
        if (videoW > 0 && videoH > 0) {
            float r = videoW / (float) videoH;
            if (r >= 0.43f && r <= 2.38f) {
                return new int[] {videoW, videoH};
            }
            int clampedW = Math.round(Math.max(0.43f, Math.min(2.38f, r)) * 1000f);
            return new int[] {clampedW, 1000};
        }
        return new int[] {16, 9};
    }

    static boolean isActiveForPip(MainActivity a) {
        if (a == null
                || a.current == null
                || !a.current.home
                || MobileRootShell.activeTab != MobileRootShell.TAB_LIVE) {
            return false;
        }
        PipBridge bridge = ACTIVE_PIP.get(a);
        return bridge != null && bridge.isActiveForPip();
    }

    static Rational activePipAspectRatio(MainActivity a) {
        PipBridge bridge = a != null ? ACTIVE_PIP.get(a) : null;
        return bridge != null ? bridge.pipAspectRatio() : null;
    }

    static Rect activeStageScreenRect(MainActivity a) {
        PipBridge bridge = a != null ? ACTIVE_PIP.get(a) : null;
        return bridge != null ? bridge.stageScreenRect() : null;
    }

    static void setSystemPipMode(MainActivity a, boolean inPip) {
        PipBridge bridge = a != null ? ACTIVE_PIP.get(a) : null;
        if (bridge != null) {
            bridge.setSystemPipMode(inPip);
        }
    }

    static LiveReturnHandoff consumeReturnHandoff() {
        LiveReturnHandoff h = pendingReturnHandoff;
        pendingReturnHandoff = null;
        return h;
    }

    static void releasePendingReturnHandoff() {
        LiveReturnHandoff orphan = pendingReturnHandoff;
        pendingReturnHandoff = null;
        if (orphan == null) return;
        if (orphan.player != null) {
            try {
                PlaybackController.detachAllPlayerListeners(orphan.player);
                orphan.player.setSurface(null);
            } catch (Throwable ignored) {
            }
            releasePlayerAsync(orphan.player);
        }
        if (orphan.retainedSurface != null) {
            orphan.retainedSurface.releaseIfUnconsumed();
        }
    }

    static String sourceStorageKey(LiveCatalog.Source source) {
        if (source == null) return "";
        String url = source.url == null ? "" : source.url.trim();
        if (!url.isEmpty()) return url;
        String name = source.name == null ? "" : source.name.trim();
        return name.isEmpty() ? "" : ("name:" + name);
    }

    static String upsertLastChannelJson(
            String existingJson,
            String sourceKey,
            String groupName,
            int groupIndex,
            String channelName,
            String streamUrl,
            int streamIndex) {
        String key = sourceKey == null ? "" : sourceKey.trim();
        String chName = channelName == null ? "" : channelName.trim();
        String stUrl = streamUrl == null ? "" : streamUrl.trim();
        if (key.isEmpty() || (chName.isEmpty() && stUrl.isEmpty())) {
            return existingJson == null ? "" : existingJson;
        }
        JSONObject root;
        try {
            root =
                    existingJson != null && !existingJson.trim().isEmpty()
                            ? new JSONObject(existingJson)
                            : new JSONObject();
        } catch (Throwable ignored) {
            root = new JSONObject();
        }
        try {
            JSONObject entry = new JSONObject();
            entry.put("groupName", groupName == null ? "" : groupName.trim());
            entry.put("groupIndex", Math.max(0, groupIndex));
            entry.put("channelName", chName);
            entry.put("streamUrl", stUrl);
            entry.put("streamIndex", Math.max(0, streamIndex));
            entry.put("updatedAt", System.currentTimeMillis());
            root.remove(key);
            root.put(key, entry);
            while (root.length() > MAX_REMEMBERED_LIVE_SOURCES) {
                String oldestKey = null;
                long oldestTs = Long.MAX_VALUE;
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (key.equals(k)) continue;
                    JSONObject obj = root.optJSONObject(k);
                    long ts = obj != null ? obj.optLong("updatedAt", 0L) : 0L;
                    if (oldestKey == null || ts < oldestTs) {
                        oldestKey = k;
                        oldestTs = ts;
                    }
                }
                if (oldestKey == null) break;
                root.remove(oldestKey);
            }
            return root.toString();
        } catch (Throwable ignored) {
            return existingJson == null ? "" : existingJson;
        }
    }

    static LiveRelayoutState parseLastChannelState(
            String existingJson, String sourceKey, String sourceUrl) {
        String key = sourceKey == null ? "" : sourceKey.trim();
        if (key.isEmpty() || existingJson == null || existingJson.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(existingJson);
            JSONObject entry = root.optJSONObject(key);
            if (entry == null) return null;
            String chName = entry.optString("channelName", "").trim();
            String stUrl = entry.optString("streamUrl", "").trim();
            if (chName.isEmpty() && stUrl.isEmpty()) return null;
            String gName = entry.optString("groupName", "").trim();
            int gIdx = Math.max(0, entry.optInt("groupIndex", 0));
            int stIdx = Math.max(0, entry.optInt("streamIndex", 0));
            return new LiveRelayoutState(
                    sourceUrl == null ? "" : sourceUrl,
                    0,
                    gIdx,
                    gName,
                    "",
                    0,
                    0,
                    gIdx,
                    gName,
                    chName,
                    stUrl,
                    stIdx);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void saveLastChannel(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Group group,
            int groupIndex,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream) {
        if (a == null || a.privateMode || a.prefs == null || source == null || channel == null) {
            return;
        }
        String key = sourceStorageKey(source);
        if (key.isEmpty()) return;
        String gName = group != null && group.name != null ? group.name : "";
        String stUrl = stream != null && stream.url != null ? stream.url : "";
        int stIdx =
                stream != null && channel.streams != null
                        ? Math.max(0, channel.streams.indexOf(stream))
                        : 0;
        String prev = a.prefs.getString(Prefs.LIVE_LAST_CHANNEL_MAP, "");
        String next =
                upsertLastChannelJson(prev, key, gName, groupIndex, channel.name, stUrl, stIdx);
        a.prefs
                .edit()
                .putString(Prefs.LIVE_LAST_CHANNEL_MAP, next)
                .putString(Prefs.LIVE_LAST_SOURCE_URL, source.url == null ? "" : source.url)
                .apply();
    }

    static LiveRelayoutState readLastChannelState(MainActivity a, LiveCatalog.Source source) {
        if (a == null || a.privateMode || a.prefs == null || source == null) return null;
        return parseLastChannelState(
                a.prefs.getString(Prefs.LIVE_LAST_CHANNEL_MAP, ""),
                sourceStorageKey(source),
                source.url);
    }

    static void captureForRelayout() {
        if (pendingReturnHandoff != null) return;
        Runnable hook = activeCaptureHook;
        if (hook != null) {
            try {
                hook.run();
            } catch (Throwable ignored) {
            }
        }
    }

    static LiveRelayoutState consumeRelayoutState() {
        LiveRelayoutState s = pendingRelayoutState;
        pendingRelayoutState = null;
        return s;
    }

    private static Runnable activeStopPreviewHook;
    private static Runnable activeStartPreviewHook;
    private static final java.util.concurrent.ThreadPoolExecutor PREVIEW_RELEASE_EXECUTOR =
            createPreviewReleaseExecutor();

    private static java.util.concurrent.ThreadPoolExecutor createPreviewReleaseExecutor() {
        java.util.concurrent.ThreadPoolExecutor exec =
                new java.util.concurrent.ThreadPoolExecutor(
                        2,
                        2,
                        30L,
                        java.util.concurrent.TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        r -> {
                            Thread t = new Thread(r, "live-preview-release");
                            t.setDaemon(true);
                            return t;
                        });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static void releasePlayerAsync(final MoviePlayer player) {
        if (player == null) return;
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            try {
                player.release();
            } catch (Throwable ignored) {
            }
            return;
        }
        PREVIEW_RELEASE_EXECUTOR.execute(
                () -> {
                    try {
                        player.release();
                    } catch (Throwable ignored) {
                    }
                });
    }

    static void onPageExit() {
        Runnable stop = activeStopPreviewHook;
        if (stop != null) {
            try {
                stop.run();
            } catch (Throwable ignored) {
            }
        }
    }

    static void onPageEnter() {
        Runnable adopt = activeAdoptReturnHook;
        if (adopt != null && pendingReturnHandoff != null) {
            try {
                adopt.run();
                return;
            } catch (Throwable ignored) {
            }
        }
        Runnable start = activeStartPreviewHook;
        if (start != null) {
            try {
                start.run();
            } catch (Throwable ignored) {
            }
        }
    }

    static void clearRelayoutState() {
        pendingRelayoutState = null;
        activeCaptureHook = null;
        activeAdoptReturnHook = null;
        releasePendingReturnHandoff();
    }

    /**
     * Captures the next relayout snapshot without zeroing scroll offsets or losing the active
     * preview channel/stream when consecutive split-screen resizes occur before a slow catalog
     * finishes loading and applying the prior {@code unapplied} snapshot.
     */
    static LiveRelayoutState buildConsecutiveRelayoutSnapshot(
            String sourceUrl,
            int sourceIndex,
            int groupIndex,
            String filterQuery,
            int liveGroupScrollY,
            int liveChannelScrollY,
            boolean scrollRestorePending,
            LiveRelayoutState unapplied,
            String activeChannelName,
            String activeStreamUrl,
            int activeStreamIndex) {
        return buildConsecutiveRelayoutSnapshot(
                sourceUrl,
                sourceIndex,
                groupIndex,
                "",
                filterQuery,
                liveGroupScrollY,
                liveChannelScrollY,
                scrollRestorePending,
                unapplied,
                activeChannelName != null && !activeChannelName.isEmpty() ? groupIndex : -1,
                "",
                activeChannelName,
                activeStreamUrl,
                activeStreamIndex);
    }

    static LiveRelayoutState buildConsecutiveRelayoutSnapshot(
            String sourceUrl,
            int sourceIndex,
            int groupIndex,
            String browseGroupName,
            String filterQuery,
            int liveGroupScrollY,
            int liveChannelScrollY,
            boolean scrollRestorePending,
            LiveRelayoutState unapplied,
            int activePreviewGroupIndex,
            String activePreviewGroupName,
            String activeChannelName,
            String activeStreamUrl,
            int activeStreamIndex) {
        int effectiveGroupScrollY =
                (scrollRestorePending && liveGroupScrollY == 0 && unapplied != null)
                        ? unapplied.groupScrollY
                        : Math.max(0, liveGroupScrollY);
        int effectiveChannelScrollY =
                (scrollRestorePending && liveChannelScrollY == 0 && unapplied != null)
                        ? unapplied.channelScrollY
                        : Math.max(0, liveChannelScrollY);
        String effBrowseGrpName =
                browseGroupName != null && !browseGroupName.isEmpty()
                        ? browseGroupName
                        : (unapplied != null && groupIndex == unapplied.groupIndex
                                ? unapplied.groupName
                                : "");
        boolean hasLivePreview = activeChannelName != null && !activeChannelName.isEmpty();
        String effChan =
                hasLivePreview
                        ? activeChannelName
                        : (unapplied != null ? unapplied.channelName : "");
        String effStreamUrl =
                hasLivePreview && activeStreamUrl != null && !activeStreamUrl.isEmpty()
                        ? activeStreamUrl
                        : (unapplied != null ? unapplied.streamUrl : "");
        int effStreamIdx =
                hasLivePreview
                        ? Math.max(0, activeStreamIndex)
                        : (unapplied != null ? unapplied.streamIndex : 0);
        int effPreviewGrpIdx =
                hasLivePreview
                        ? activePreviewGroupIndex
                        : (unapplied != null ? unapplied.previewGroupIndex : -1);
        String effPreviewGrpName =
                hasLivePreview
                                && activePreviewGroupName != null
                                && !activePreviewGroupName.isEmpty()
                        ? activePreviewGroupName
                        : (hasLivePreview
                                ? ""
                                : (unapplied != null ? unapplied.previewGroupName : ""));
        return new LiveRelayoutState(
                sourceUrl,
                sourceIndex,
                groupIndex,
                effBrowseGrpName,
                filterQuery,
                effectiveGroupScrollY,
                effectiveChannelScrollY,
                effPreviewGrpIdx,
                effPreviewGrpName,
                effChan,
                effStreamUrl,
                effStreamIdx);
    }

    static int resolveRestoredSourceIndex(LiveRelayoutState saved, List<String> sourceUrls) {
        if (saved == null || sourceUrls == null || sourceUrls.isEmpty()) return 0;
        if (!saved.sourceUrl.isEmpty()) {
            for (int i = 0; i < sourceUrls.size(); i++) {
                if (saved.sourceUrl.equals(sourceUrls.get(i))) return i;
            }
        }
        return Math.min(saved.sourceIndex, sourceUrls.size() - 1);
    }

    static int resolveRestoredGroupIndex(LiveRelayoutState saved, int groupCount) {
        if (saved == null || groupCount <= 0) return 0;
        return Math.min(saved.groupIndex, groupCount - 1);
    }

    /**
     * Restores the currently browsed group index, matching {@link LiveRelayoutState#groupName}
     * first so catalog group reordering does not jump the browse pane to another group.
     */
    static int resolveRestoredBrowseGroupIndex(
            LiveCatalog.Catalog catalog, LiveRelayoutState saved) {
        if (catalog == null || catalog.groups == null || catalog.groups.isEmpty()) return 0;
        if (saved == null) return 0;
        if (!saved.groupName.isEmpty()) {
            for (int i = 0; i < catalog.groups.size(); i++) {
                LiveCatalog.Group g = catalog.groups.get(i);
                if (g != null && saved.groupName.equals(g.name)) {
                    return i;
                }
            }
        }
        return Math.min(saved.groupIndex, catalog.groups.size() - 1);
    }

    /**
     * Restores the owning group index of the active preview channel independently from the
     * currently browsed group, matching {@link LiveRelayoutState#previewGroupName} first so
     * catalog group reordering preserves exact preview channel identity.
     */
    static int resolveRestoredPreviewGroupIndex(
            LiveCatalog.Catalog catalog, int fallbackBrowseGroupIndex, LiveRelayoutState saved) {
        if (catalog == null || catalog.groups == null || catalog.groups.isEmpty()) return 0;
        int clampedBrowse =
                Math.max(0, Math.min(catalog.groups.size() - 1, fallbackBrowseGroupIndex));
        if (saved == null) return clampedBrowse;
        if (!saved.previewGroupName.isEmpty()) {
            for (int i = 0; i < catalog.groups.size(); i++) {
                LiveCatalog.Group g = catalog.groups.get(i);
                if (g != null && saved.previewGroupName.equals(g.name)) {
                    return i;
                }
            }
        }
        if (saved.previewGroupIndex >= 0) {
            return Math.min(saved.previewGroupIndex, catalog.groups.size() - 1);
        }
        return clampedBrowse;
    }

    private static boolean channelHasStreamUrl(LiveCatalog.Channel ch, String url) {
        if (ch == null || ch.streams == null || url == null || url.isEmpty()) return false;
        for (LiveCatalog.Stream st : ch.streams) {
            if (st != null && url.equals(st.url)) return true;
        }
        return false;
    }

    private static LiveCatalog.Channel findChannelInGroup(
            LiveCatalog.Group g, String channelName, String streamUrl) {
        if (g == null || g.channels == null || g.channels.isEmpty()) return null;
        boolean hasName = channelName != null && !channelName.isEmpty();
        boolean hasUrl = streamUrl != null && !streamUrl.isEmpty();
        if (hasName && hasUrl) {
            for (LiveCatalog.Channel ch : g.channels) {
                if (ch != null
                        && channelName.equals(ch.name)
                        && channelHasStreamUrl(ch, streamUrl)) {
                    return ch;
                }
            }
        }
        if (hasName) {
            for (LiveCatalog.Channel ch : g.channels) {
                if (ch != null && channelName.equals(ch.name)) {
                    return ch;
                }
            }
        }
        if (hasUrl) {
            for (LiveCatalog.Channel ch : g.channels) {
                if (channelHasStreamUrl(ch, streamUrl)) {
                    return ch;
                }
            }
        }
        return null;
    }

    /**
     * Restores the active preview channel after relayout using the saved preview channel's own
     * group ({@link #resolveRestoredPreviewGroupIndex}) — NOT the separately browsed group —
     * matching {@code (channelName + streamUrl)} before {@code channelName} or {@code streamUrl}
     * inside the preview group, and only then across other groups. Prevents browsing Group B while
     * playing Group A from jumping the browse group or switching to a shared-URL alias in Group B.
     */
    static LiveCatalog.Channel resolveRestoredChannel(
            LiveCatalog.Catalog catalog, int browseGroupIndex, LiveRelayoutState saved) {
        if (catalog == null || catalog.groups == null || catalog.groups.isEmpty()) return null;
        int clampedBrowse = Math.max(0, Math.min(catalog.groups.size() - 1, browseGroupIndex));
        if (saved != null && (!saved.channelName.isEmpty() || !saved.streamUrl.isEmpty())) {
            int previewGrpIdx = resolveRestoredPreviewGroupIndex(catalog, clampedBrowse, saved);
            LiveCatalog.Group previewGroup = catalog.groups.get(previewGrpIdx);
            LiveCatalog.Channel inPreviewGrp =
                    findChannelInGroup(previewGroup, saved.channelName, saved.streamUrl);
            if (inPreviewGrp != null) return inPreviewGrp;

            boolean hasName = !saved.channelName.isEmpty();
            boolean hasUrl = !saved.streamUrl.isEmpty();
            if (hasName && hasUrl) {
                for (LiveCatalog.Group g : catalog.groups) {
                    if (g == null || g.channels == null) continue;
                    for (LiveCatalog.Channel ch : g.channels) {
                        if (ch != null
                                && saved.channelName.equals(ch.name)
                                && channelHasStreamUrl(ch, saved.streamUrl)) {
                            return ch;
                        }
                    }
                }
            }
            if (hasName) {
                for (LiveCatalog.Group g : catalog.groups) {
                    if (g == null || g.channels == null) continue;
                    for (LiveCatalog.Channel ch : g.channels) {
                        if (ch != null && saved.channelName.equals(ch.name)) {
                            return ch;
                        }
                    }
                }
            }
            if (hasUrl) {
                for (LiveCatalog.Group g : catalog.groups) {
                    if (g == null || g.channels == null) continue;
                    for (LiveCatalog.Channel ch : g.channels) {
                        if (channelHasStreamUrl(ch, saved.streamUrl)) {
                            return ch;
                        }
                    }
                }
            }
        }
        LiveCatalog.Group browseGroup = catalog.groups.get(clampedBrowse);
        if (browseGroup != null
                && browseGroup.channels != null
                && !browseGroup.channels.isEmpty()) {
            return browseGroup.channels.get(0);
        }
        return null;
    }

    static int resolveRestoredGroupIndexForChannel(
            LiveCatalog.Catalog catalog, int fallbackGroupIndex, LiveCatalog.Channel restored) {
        if (catalog == null || catalog.groups == null || catalog.groups.isEmpty()) return 0;
        int clamped = Math.max(0, Math.min(catalog.groups.size() - 1, fallbackGroupIndex));
        if (restored == null) return clamped;
        LiveCatalog.Group pref = catalog.groups.get(clamped);
        if (pref != null && pref.channels != null && pref.channels.contains(restored)) {
            return clamped;
        }
        for (int i = 0; i < catalog.groups.size(); i++) {
            LiveCatalog.Group g = catalog.groups.get(i);
            if (g != null && g.channels != null && g.channels.contains(restored)) {
                return i;
            }
        }
        return clamped;
    }

    static LiveCatalog.Stream resolveRestoredStream(
            LiveCatalog.Channel ch, LiveRelayoutState saved) {
        if (ch == null || ch.streams == null || ch.streams.isEmpty()) return null;
        if (saved != null) {
            if (!saved.streamUrl.isEmpty()) {
                for (LiveCatalog.Stream st : ch.streams) {
                    if (st != null && saved.streamUrl.equals(st.url)) {
                        return st;
                    }
                }
            }
            if (saved.streamIndex >= 0 && saved.streamIndex < ch.streams.size()) {
                return ch.streams.get(saved.streamIndex);
            }
        }
        return ch.streams.get(0);
    }

    private MobileLivePage() {}

    private static final int CHANNEL_RENDER_BATCH = 60;
    static final String LIVE_CATALOG_READY_TAG = "live-catalog-ready";

    interface AutoPreviewSuppressionCheck {
        boolean shouldSuppressAutoPreview(MainActivity a);
    }

    static volatile AutoPreviewSuppressionCheck autoPreviewSuppressionCheck;

    static boolean hasActiveCatalog(FrameLayout slot) {
        return slot != null && slot.findViewWithTag(LIVE_CATALOG_READY_TAG) != null;
    }

    private static final class MatchedChannel {
        final LiveCatalog.Group group;
        final LiveCatalog.Channel channel;

        MatchedChannel(LiveCatalog.Group group, LiveCatalog.Channel channel) {
            this.group = group;
            this.channel = channel;
        }
    }

    private static final class ChannelRowHolder {
        final LiveCatalog.Group group;
        final LiveCatalog.Channel channel;
        final LinearLayout row;
        final TextView nameView;
        final TextView subView;
        final FrameLayout trailingSlot;

        ChannelRowHolder(
                LiveCatalog.Group group,
                LiveCatalog.Channel channel,
                LinearLayout row,
                TextView nameView,
                TextView subView,
                FrameLayout trailingSlot) {
            this.group = group;
            this.channel = channel;
            this.row = row;
            this.nameView = nameView;
            this.subView = subView;
            this.trailingSlot = trailingSlot;
        }
    }

    private static String buildChannelSubtitleText(LiveCatalog.Group grp, LiveCatalog.Channel ch) {
        String epg = ch.options.get("epg");
        String lineSummary = ch.streams.size() > 1 ? (ch.streams.size() + " 条线路") : "直连";
        String grpName = grp != null && grp.name != null ? grp.name : "直播";
        return (epg != null && !epg.trim().isEmpty())
                ? (ch.streams.size() > 1
                        ? (lineSummary + " · 正在播：" + epg.trim())
                        : ("正在播：" + epg.trim()))
                : (grpName + " · " + lineSummary);
    }

    static List<MobileEditorialChrome.TopActionSpec> buildLiveTopActions(
            final MainActivity a, final Runnable onRefresh) {
        List<MobileEditorialChrome.TopActionSpec> specs = new ArrayList<>(2);
        specs.add(
                new MobileEditorialChrome.TopActionSpec(
                        "live-import-btn",
                        null,
                        "导入直播源",
                        MobileIcons.IC_PLUS,
                        "导入源",
                        true,
                        () -> SourceController.showLiveImportDialog(a)));
        if (onRefresh != null) {
            specs.add(
                    new MobileEditorialChrome.TopActionSpec(
                            "live-refresh-btn",
                            null,
                            "刷新频道列表",
                            MobileIcons.IC_REFRESH,
                            "",
                            false,
                            onRefresh));
        }
        return specs;
    }

    static void render(final MobileRootShell shell, final FrameLayout container) {
        final MainActivity a = shell.a;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final MobilePostureLayout.AdaptiveShellSpec adaptive = shell.currentAdaptiveSpec();
        LinearLayout page = a.vertical();
        container.addView(page, new FrameLayout.LayoutParams(-1, -1));
        activeStopPreviewHook = null;
        activeStartPreviewHook = null;
        activeAdoptReturnHook = null;
        activeCaptureHook = null;
        ACTIVE_PIP.remove(a);
        page.setTag(LIVE_CATALOG_READY_TAG);

        final boolean classicStyle = shell.isClassicChromeStyle();
        final List<LiveCatalog.Source> sources = LiveController.sourcesFor(a);
        if (sources.isEmpty()) {
            a.syncAutoPip();
            releasePendingReturnHandoff();
            if (!classicStyle) {
                shell.setTopBarActions(buildLiveTopActions(a, null));
            }
            page.setGravity(Gravity.CENTER_HORIZONTAL);
            page.setPadding(
                    a.dp(24),
                    classicStyle
                            ? (shell.getTopDockClearancePx() + a.dp(72))
                            : (shell.getPersistentTopBarHeightPx() + a.dp(56)),
                    a.dp(24),
                    classicStyle
                            ? (shell.getBottomDockClearancePx() + a.dp(24))
                            : (a.navigationBarHeight() + a.dp(96)));

            FrameLayout badge = MobileIcons.badge(a, MobileIcons.IC_LIVE, p.accent, 54, 28);
            page.addView(badge, new LinearLayout.LayoutParams(a.dp(54), a.dp(54)));
            a.gap(page, 16);

            TextView titleEmpty = a.text("尚未导入电视直播源", 18, p.textPrimary);
            titleEmpty.setTypeface(null, Typeface.BOLD);
            titleEmpty.setGravity(Gravity.CENTER);
            page.addView(titleEmpty);
            a.gap(page, 8);

            TextView hint = a.text("支持常见电视直播频道列表与网络直播流", 13.5f, p.textSecondary);
            hint.setGravity(Gravity.CENTER);
            page.addView(hint);
            a.gap(page, 22);

            LinearLayout importBtn = a.row();
            importBtn.setGravity(Gravity.CENTER);
            importBtn.setPadding(a.dp(20), a.dp(13), a.dp(20), a.dp(13));
            importBtn.setBackground(MobileTheme.accentPillBg(a, 999));

            MobileIcons.IconView plusIcon =
                    MobileIcons.create(a, MobileIcons.IC_PLUS, 16f, p.accentOnFill);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(a.dp(16), a.dp(16));
            pLp.rightMargin = a.dp(7);
            importBtn.addView(plusIcon, pLp);

            TextView btnLbl = a.text("导入电视直播源", 14, p.accentOnFill);
            btnLbl.setTypeface(null, Typeface.BOLD);
            importBtn.addView(btnLbl);

            MobileMotion.bindPress(importBtn, 0.96f);
            importBtn.setOnClickListener(v -> SourceController.showLiveImportDialog(a));
            page.addView(importBtn, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        // 1. Editorial top bar OR Classic inline Live header row (电视直播 + 导入源 + 刷新)
        final Runnable[] refreshActionRef = {null};
        if (!classicStyle) {
            shell.setTopBarActions(
                    buildLiveTopActions(
                            a,
                            () -> {
                                if (refreshActionRef[0] != null) refreshActionRef[0].run();
                            }));
        }

        final boolean twoPaneStudio = adaptive.liveTwoPaneLandscape;
        final int padH = a.dp(adaptive.horizontalPaddingDp);
        page.setPadding(
                0,
                classicStyle
                        ? (shell.getTopDockClearancePx() + a.dp(8))
                        : (shell.getPersistentTopBarHeightPx() + a.dp(6)),
                0,
                0);

        if (classicStyle) {
            LinearLayout topRow = a.row();
            topRow.setTag("live-classic-header");
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            topRow.setPadding(padH, 0, padH, a.dp(8));

            TextView title = a.text("电视直播", 20f, p.textPrimary);
            title.setTypeface(null, Typeface.BOLD);
            topRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

            LinearLayout importTopBtn = a.row();
            importTopBtn.setTag("live-import-btn");
            importTopBtn.setGravity(Gravity.CENTER_VERTICAL);
            importTopBtn.setPadding(a.dp(10), a.dp(6), a.dp(11), a.dp(6));
            importTopBtn.setBackground(MobileTheme.cardBg(a, 999));
            if (!p.isDark) UiCompat.setElevation(importTopBtn, a.dp(1.5f));
            MobileIcons.IconView plusIc =
                    MobileIcons.create(a, MobileIcons.IC_PLUS, 13.5f, p.accent);
            LinearLayout.LayoutParams piLp =
                    new LinearLayout.LayoutParams(a.dp(13.5f), a.dp(13.5f));
            piLp.rightMargin = a.dp(4);
            importTopBtn.addView(plusIc, piLp);
            TextView importLbl = a.text("导入源", 12f, p.accent);
            importLbl.setTypeface(null, Typeface.BOLD);
            importTopBtn.addView(importLbl);
            MobileMotion.bindPress(importTopBtn, 0.94f);
            importTopBtn.setOnClickListener(v -> SourceController.showLiveImportDialog(a));
            LinearLayout.LayoutParams itLp = new LinearLayout.LayoutParams(-2, -2);
            itLp.rightMargin = a.dp(8);
            topRow.addView(importTopBtn, itLp);

            FrameLayout refreshBtn = new FrameLayout(a);
            refreshBtn.setTag("live-refresh-btn");
            refreshBtn.setBackground(MobileTheme.pillBg(a, false, 999));
            refreshBtn.setContentDescription("刷新频道列表");
            MobileIcons.IconView refIcon =
                    MobileIcons.create(a, MobileIcons.IC_REFRESH, 16f, p.textSecondary);
            refreshBtn.addView(
                    refIcon, new FrameLayout.LayoutParams(a.dp(16), a.dp(16), Gravity.CENTER));
            MobileMotion.bindPress(refreshBtn, 0.92f);
            refreshBtn.setOnClickListener(
                    v -> {
                        if (refreshActionRef[0] != null) refreshActionRef[0].run();
                    });
            topRow.addView(refreshBtn, new LinearLayout.LayoutParams(a.dp(34), a.dp(34)));
            page.addView(topRow, new LinearLayout.LayoutParams(-1, -2));
        }

        final EditText filterInput = new EditText(a);
        LinearLayout searchBar = MobileSectionGroup.searchBar(a, filterInput, "搜索频道名称…", null);

        HorizontalScrollView srcHsv = new HorizontalScrollView(a);
        srcHsv.setHorizontalScrollBarEnabled(false);
        srcHsv.setPadding(0, a.dp(6), 0, a.dp(2));
        final LinearLayout srcRow = a.row();
        srcHsv.addView(srcRow);

        // Adaptive stage host: Two-Pane Studio on foldables/tablets/landscape, stacked on portrait
        // phone
        LinearLayout leftStudioPane = null;
        LinearLayout rightStudioPane = null;
        if (twoPaneStudio) {
            LinearLayout studioRow = a.row();
            studioRow.setPadding(padH, 0, padH, 0);
            leftStudioPane = a.vertical();
            rightStudioPane = a.vertical();
            LinearLayout.LayoutParams lpL = new LinearLayout.LayoutParams(0, -1, 1.15f);
            lpL.rightMargin = a.dp(14);
            studioRow.addView(leftStudioPane, lpL);
            studioRow.addView(rightStudioPane, new LinearLayout.LayoutParams(0, -1, 1f));
            page.addView(studioRow, new LinearLayout.LayoutParams(-1, 0, 1f));

            rightStudioPane.addView(searchBar, new LinearLayout.LayoutParams(-1, a.dp(40)));
            a.gap(rightStudioPane, 8);
            leftStudioPane.addView(srcHsv, new LinearLayout.LayoutParams(-1, -2));
            a.gap(leftStudioPane, 6);
        } else {
            LinearLayout header = a.vertical();
            header.setPadding(padH, 0, padH, a.dp(4));
            header.addView(searchBar, new LinearLayout.LayoutParams(-1, a.dp(40)));
            header.addView(srcHsv, new LinearLayout.LayoutParams(-1, -2));
            page.addView(header, new LinearLayout.LayoutParams(-1, -2));
        }

        // 2. 16:9 Inline Live Stage (cinema dark video box in both Day & Night)
        int liveStageHostW = shell.getContentStageWidthPx();
        int stageW =
                twoPaneStudio
                        ? Math.max(
                                a.dp(240),
                                Math.round((liveStageHostW - padH * 2 - a.dp(14)) * 0.53f))
                        : Math.max(a.dp(240), liveStageHostW - padH * 2);
        int stageH = Math.round(stageW * 9f / 16f);
        if (twoPaneStudio) {
            int maxStudioH =
                    Math.max(
                            a.dp(180),
                            a.windowHeight()
                                    - shell.getTopDockClearancePx()
                                    - a.navigationBarHeight()
                                    - a.dp(classicStyle ? 196 : 156));
            stageH = Math.min(stageH, maxStudioH);
        }
        final FrameLayout liveStage = new FrameLayout(a);
        liveStage.setClipToOutline(true);
        liveStage.setBackground(a.bg(0xFF0A0B0E, 16));
        if (!p.isDark) UiCompat.setElevation(liveStage, a.dp(3f));
        if (twoPaneStudio && leftStudioPane != null) {
            LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(-1, stageH);
            stageLp.bottomMargin = a.dp(10);
            leftStudioPane.addView(liveStage, stageLp);
        } else {
            LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(-1, stageH);
            stageLp.setMargins(padH, a.dp(4), padH, a.dp(10));
            page.addView(liveStage, stageLp);
        }

        final FrameLayout previewSurfaceHost = new FrameLayout(a);
        liveStage.addView(previewSurfaceHost, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        final VideoOutput[] previewSurfaceRef = {null};
        final Runnable[] applyPreviewAspectRef = {null};
        liveStage.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                        if (applyPreviewAspectRef[0] != null) {
                            liveStage.post(applyPreviewAspectRef[0]);
                        }
                        if (a.current != null
                                && a.current.home
                                && MobileRootShell.activeTab == MobileRootShell.TAB_LIVE) {
                            liveStage.post(a::syncAutoPip);
                        }
                    }
                });

        // Subtle centered preview buffering pill (shown while switching / connecting)
        final LinearLayout bufferingPill = a.row();
        bufferingPill.setGravity(Gravity.CENTER_VERTICAL);
        bufferingPill.setPadding(a.dp(14), a.dp(8), a.dp(16), a.dp(8));
        bufferingPill.setBackground(a.bg(0xCC141720, 999));
        ProgressBar spinner = new ProgressBar(a, null, android.R.attr.progressBarStyleSmall);
        if (Build.VERSION.SDK_INT >= 21) {
            spinner.setIndeterminateTintList(ColorStateList.valueOf(p.accent));
        }
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(a.dp(16), a.dp(16));
        spLp.rightMargin = a.dp(8);
        bufferingPill.addView(spinner, spLp);
        TextView bufLabel = a.text("正在连接直播流…", 12.5f, Color.WHITE);
        bufLabel.setTypeface(null, Typeface.BOLD);
        bufferingPill.addView(bufLabel);
        bufferingPill.setVisibility(View.GONE);
        liveStage.addView(bufferingPill, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout stageHud = a.row();
        stageHud.setGravity(Gravity.CENTER_VERTICAL);
        stageHud.setPadding(a.dp(12), a.dp(12), a.dp(10), a.dp(10));
        stageHud.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x00000000, 0xCC0A0B0E}));

        final View liveDot = new View(a);
        liveDot.setBackground(a.bg(0x88FFFFFF, 999));
        LinearLayout.LayoutParams ldLp = new LinearLayout.LayoutParams(a.dp(7), a.dp(7));
        ldLp.rightMargin = a.dp(7);
        stageHud.addView(liveDot, ldLp);

        final TextView liveNowLabel = a.text("点选下方频道开始预览", 12.5f, Color.WHITE);
        liveNowLabel.setTypeface(null, Typeface.BOLD);
        liveNowLabel.setSingleLine(true);
        liveNowLabel.setEllipsize(TextUtils.TruncateAt.END);
        stageHud.addView(liveNowLabel, new LinearLayout.LayoutParams(0, -2, 1f));

        final TextView lineBtn = a.text("换线", 11.5f, Color.WHITE);
        lineBtn.setTypeface(null, Typeface.BOLD);
        lineBtn.setPadding(a.dp(10), a.dp(5), a.dp(10), a.dp(5));
        lineBtn.setBackground(a.bg(0x38FFFFFF, 999));
        lineBtn.setVisibility(View.GONE);
        MobileMotion.bindPress(lineBtn, 0.93f);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(-2, -2);
        lbLp.rightMargin = a.dp(6);
        stageHud.addView(lineBtn, lbLp);

        final LinearLayout fsBtn = a.row();
        fsBtn.setGravity(Gravity.CENTER_VERTICAL);
        fsBtn.setPadding(a.dp(10), a.dp(5), a.dp(11), a.dp(5));
        fsBtn.setBackground(MobileTheme.accentPillBg(a, 999));
        MobileIcons.IconView fsIcon =
                MobileIcons.create(a, MobileIcons.IC_FULLSCREEN, 12.5f, p.accentOnFill);
        LinearLayout.LayoutParams fsiLp = new LinearLayout.LayoutParams(a.dp(12.5f), a.dp(12.5f));
        fsiLp.rightMargin = a.dp(4);
        fsBtn.addView(fsIcon, fsiLp);
        TextView fsLabel = a.text("全屏", 11.5f, p.accentOnFill);
        fsLabel.setTypeface(null, Typeface.BOLD);
        fsBtn.addView(fsLabel);
        fsBtn.setVisibility(View.GONE);
        MobileMotion.bindPress(fsBtn, 0.93f);
        stageHud.addView(fsBtn, new LinearLayout.LayoutParams(-2, -2));

        liveStage.addView(stageHud, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        final MoviePlayer[] inlineLivePlayer = {null};
        final Surface[] readySurface = {null};
        final LiveCatalog.Source[] curSource = {null};
        final LiveCatalog.Group[] curPreviewGroup = {null};
        final LiveCatalog.Channel[] curChannel = {null};
        final LiveCatalog.Stream[] curStream = {null};
        final LiveCatalog.Catalog[] catHolder = {null};
        final int[] grpIdx = {0};
        final int[] previewSeq = {0};
        final boolean[] previewConnecting = {false};
        final boolean[] previewPrepared = {false};
        final String[] previewResolvedUrl = {""};
        final int[] previewVideoSize = {0, 0};
        final boolean[] userExplicitlyPickedChannel = {false};
        final boolean[] previewBuffering = {false};
        final boolean[] previewActivePlayback = {false};
        final boolean[] inSystemPip = {false};
        final int[] failoverAttempts = {0};
        final boolean[] failoverRetrying = {false};
        final java.util.Set<String> failoverTriedResolvedUrls = new java.util.HashSet<>();
        final Runnable[] liveStallWatchdogRef = {null};
        final Runnable[] liveHealthyResetRef = {null};
        final List<ChannelRowHolder> renderedRows = new ArrayList<>();
        final Runnable[] captureHookRef = {null};
        final Runnable[] debouncedFilterRebuildRef = {null};
        final Runnable[] syncActiveChannelInPlaceRef = {null};
        final Runnable[] rebuildColumnsRef = {null};
        final Runnable[] scrollActiveChannelIntoViewRef = {null};
        final Runnable[] adoptReturnHandoffRef = {null};

        final Runnable cancelPreviewStallTimers =
                () -> {
                    if (liveStallWatchdogRef[0] != null) {
                        a.ui.removeCallbacks(liveStallWatchdogRef[0]);
                        liveStallWatchdogRef[0] = null;
                    }
                    if (liveHealthyResetRef[0] != null) {
                        a.ui.removeCallbacks(liveHealthyResetRef[0]);
                        liveHealthyResetRef[0] = null;
                    }
                };

        final Runnable stopPreview =
                () -> {
                    cancelPreviewStallTimers.run();
                    previewSeq[0]++;
                    previewConnecting[0] = false;
                    previewPrepared[0] = false;
                    previewBuffering[0] = false;
                    previewActivePlayback[0] = false;
                    previewResolvedUrl[0] = "";
                    previewVideoSize[0] = 0;
                    previewVideoSize[1] = 0;
                    final MoviePlayer toRelease = inlineLivePlayer[0];
                    inlineLivePlayer[0] = null;
                    if (toRelease != null) {
                        PlaybackController.detachAllPlayerListeners(toRelease);
                        try {
                            toRelease.pause();
                        } catch (Throwable ignored) {
                        }
                        try {
                            toRelease.setSurface(null);
                        } catch (Throwable ignored) {
                        }
                        releasePlayerAsync(toRelease);
                    }
                    a.syncAutoPip();
                };
        final Runnable exitPreview =
                () -> {
                    userExplicitlyPickedChannel[0] = false;
                    failoverAttempts[0] = 0;
                    failoverRetrying[0] = false;
                    failoverTriedResolvedUrls.clear();
                    stopPreview.run();
                };
        activeHooksOwner = new java.lang.ref.WeakReference<>(a);
        activeStopPreviewHook = exitPreview;

        final Runnable[] ensurePreviewSurfaceReadyRef = {null};
        final Runnable[] startPreviewRef = new Runnable[1];

        final LiveFailoverTrigger triggerPreviewFailover =
                (activeCh, failedStream, reasonLabel) -> {
                    if (activeCh == null
                            || activeCh.streams == null
                            || activeCh.streams.size() <= 1) {
                        return false;
                    }
                    LiveCatalog.Stream badStream =
                            failedStream != null ? failedStream : curStream[0];
                    String badUrl =
                            badStream != null && badStream.url != null ? badStream.url.trim() : "";
                    boolean previewUnsupportedScheme =
                            !badUrl.isEmpty()
                                    && (LiveQualityPolicy.isEmbyLiveUrl(badUrl)
                                            || LiveQualityPolicy.isMulticastUrl(badUrl));
                    if (!previewUnsupportedScheme && a.prefs != null && !badUrl.isEmpty()) {
                        String failedMetrics =
                                LiveQualityPolicy.recordStreamFailure(
                                        a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                                        badUrl,
                                        System.currentTimeMillis());
                        a.prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, failedMetrics).apply();
                    }
                    int curIdx = curStream[0] != null ? activeCh.streams.indexOf(curStream[0]) : -1;
                    if (curIdx < 0 && badStream != null) {
                        curIdx = activeCh.streams.indexOf(badStream);
                    }
                    if (curIdx < 0 && !badUrl.isEmpty()) {
                        for (int si = 0; si < activeCh.streams.size(); si++) {
                            LiveCatalog.Stream cand = activeCh.streams.get(si);
                            if (cand != null && badUrl.equals(cand.url)) {
                                curIdx = si;
                                break;
                            }
                        }
                    }
                    String prevResolved =
                            previewResolvedUrl[0] != null ? previewResolvedUrl[0] : "";
                    if (!prevResolved.isEmpty()) {
                        failoverTriedResolvedUrls.add(prevResolved);
                    }
                    int probeIdx = curIdx;
                    int probeAttempts = failoverAttempts[0];
                    int chosenIdx = -1;
                    LiveCatalog.Stream chosenStream = null;
                    while (probeAttempts < activeCh.streams.size() - 1) {
                        int candIdx =
                                LiveQualityPolicy.nextFailoverStreamIndex(
                                        probeIdx, activeCh.streams.size(), probeAttempts);
                        if (candIdx < 0 || candIdx >= activeCh.streams.size()) {
                            break;
                        }
                        probeAttempts++;
                        probeIdx = candIdx;
                        LiveCatalog.Stream candSt = activeCh.streams.get(candIdx);
                        if (candSt == null) continue;
                        LiveController.PreviewTarget candTarget =
                                LiveController.resolvePreviewStream(a, activeCh, candSt);
                        if (candTarget == null
                                || candTarget.resolvedUrl == null
                                || candTarget.resolvedUrl.trim().isEmpty()) {
                            continue;
                        }
                        // Skip multicast/unsupported streams whose fallback bounced to a different
                        // stream, and skip any resolved URL already tried in this failover chain.
                        if (candTarget.stream != null && candTarget.stream != candSt) {
                            continue;
                        }
                        String candResolved =
                                LocalProxy.rewrite(
                                        MediaOptions.stripInlineHeaders(
                                                candTarget.resolvedUrl, new LinkedHashMap<>()));
                        if (!candResolved.isEmpty()
                                && failoverTriedResolvedUrls.contains(candResolved)) {
                            continue;
                        }
                        chosenIdx = candIdx;
                        chosenStream = candTarget.stream != null ? candTarget.stream : candSt;
                        break;
                    }
                    if (chosenIdx < 0 || chosenStream == null) {
                        failoverAttempts[0] = probeAttempts;
                        return false;
                    }
                    failoverAttempts[0] = probeAttempts;
                    failoverRetrying[0] = true;
                    curStream[0] = chosenStream;
                    int resolvedStreamIdx = activeCh.streams.indexOf(chosenStream);
                    int displayIdx = resolvedStreamIdx >= 0 ? resolvedStreamIdx : chosenIdx;
                    String reason =
                            reasonLabel != null && !reasonLabel.isEmpty() ? reasonLabel : "线路卡顿";
                    bufLabel.setText(
                            reason
                                    + "，切至线路 "
                                    + (displayIdx + 1)
                                    + "/"
                                    + activeCh.streams.size()
                                    + "…");
                    liveNowLabel.setText(
                            activeCh.name
                                    + " · "
                                    + reason
                                    + "，切换线路 "
                                    + (displayIdx + 1)
                                    + "/"
                                    + activeCh.streams.size());
                    if (startPreviewRef[0] != null) {
                        startPreviewRef[0].run();
                    }
                    return true;
                };

        final LiveStallWatchdogArmer armPreviewStallWatchdog =
                (seq, mp, activeCh, activeSt, initialConnect) -> {
                    if (liveStallWatchdogRef[0] != null) {
                        a.ui.removeCallbacks(liveStallWatchdogRef[0]);
                        liveStallWatchdogRef[0] = null;
                    }
                    if (mp == null
                            || activeCh == null
                            || activeCh.streams == null
                            || activeCh.streams.size() <= 1) {
                        return;
                    }
                    final long timeoutMs = PlaybackController.resolveLiveStallTimeoutMs(a);
                    if (timeoutMs <= 0L) return;
                    int curIdx = curStream[0] != null ? activeCh.streams.indexOf(curStream[0]) : -1;
                    if (curIdx < 0 && activeSt != null) {
                        curIdx = activeCh.streams.indexOf(activeSt);
                    }
                    if (LiveQualityPolicy.nextFailoverStreamIndex(
                                    curIdx, activeCh.streams.size(), failoverAttempts[0])
                            < 0) {
                        return;
                    }
                    Runnable watchdog =
                            () -> {
                                liveStallWatchdogRef[0] = null;
                                if (PlaybackController.resolveLiveStallTimeoutMs(a) <= 0L) {
                                    return;
                                }
                                if (seq != previewSeq[0]
                                        || inlineLivePlayer[0] != mp
                                        || !liveStage.isAttachedToWindow()) {
                                    return;
                                }
                                boolean stalled =
                                        initialConnect
                                                ? !previewPrepared[0]
                                                : (previewPrepared[0] && previewBuffering[0]);
                                if (!stalled) return;
                                String reason =
                                        (initialConnect ? "连接超时" : "缓冲卡顿")
                                                + "（"
                                                + (timeoutMs / 1000L)
                                                + "秒）";
                                triggerPreviewFailover.trigger(activeCh, activeSt, reason);
                            };
                    liveStallWatchdogRef[0] = watchdog;
                    a.ui.postDelayed(watchdog, timeoutMs);
                };

        final Runnable refreshPreviewStallWatchdog =
                () -> {
                    if (PlaybackController.resolveLiveStallTimeoutMs(a) <= 0L) {
                        if (liveStallWatchdogRef[0] != null) {
                            a.ui.removeCallbacks(liveStallWatchdogRef[0]);
                            liveStallWatchdogRef[0] = null;
                        }
                        return;
                    }
                    MoviePlayer curMp = inlineLivePlayer[0];
                    LiveCatalog.Channel activeCh = curChannel[0];
                    if (curMp == null || activeCh == null) return;
                    boolean initialConnect = !previewPrepared[0];
                    boolean midBuffer = previewPrepared[0] && previewBuffering[0];
                    if (initialConnect || midBuffer) {
                        armPreviewStallWatchdog.arm(
                                previewSeq[0], curMp, activeCh, curStream[0], initialConnect);
                    }
                };

        final Runnable[] schedulePreviewHealthyResetRef = {null};
        schedulePreviewHealthyResetRef[0] =
                () -> {
                    if (liveHealthyResetRef[0] != null) {
                        a.ui.removeCallbacks(liveHealthyResetRef[0]);
                        liveHealthyResetRef[0] = null;
                    }
                    final int capturedSeq = previewSeq[0];
                    final MoviePlayer capturedMp = inlineLivePlayer[0];
                    if (capturedMp == null) return;
                    Runnable reset =
                            () -> {
                                liveHealthyResetRef[0] = null;
                                if (capturedSeq == previewSeq[0]
                                        && inlineLivePlayer[0] == capturedMp
                                        && previewPrepared[0]
                                        && !previewBuffering[0]) {
                                    failoverAttempts[0] = 0;
                                    failoverTriedResolvedUrls.clear();
                                }
                            };
                    liveHealthyResetRef[0] = reset;
                    a.ui.postDelayed(reset, LIVE_HEALTHY_RESET_DELAY_MS);
                };

        final Runnable startPreview =
                () -> {
                    if (MobileRootShell.activeTab != MobileRootShell.TAB_LIVE
                            || !a.foreground
                            || a.current == null
                            || !a.current.home
                            || !liveStage.isAttachedToWindow()) {
                        failoverRetrying[0] = false;
                        return;
                    }
                    AutoPreviewSuppressionCheck sup = autoPreviewSuppressionCheck;
                    if (!userExplicitlyPickedChannel[0]
                            && sup != null
                            && sup.shouldSuppressAutoPreview(a)) {
                        failoverRetrying[0] = false;
                        stopPreview.run();
                        liveDot.setBackground(a.bg(p.accent, 999));
                        MobileMotion.crossfadeVisibility(
                                bufferingPill,
                                false,
                                0f,
                                0.94f,
                                MotionTokens.DURATION_FAST_MS,
                                true);
                        liveNowLabel.setText("小窗播放中 · 点选下方频道切换直播");
                        fsBtn.setVisibility(curChannel[0] != null ? View.VISIBLE : View.GONE);
                        lineBtn.setVisibility(
                                curChannel[0] != null && curChannel[0].streams.size() > 1
                                        ? View.VISIBLE
                                        : View.GONE);
                        return;
                    }
                    if (previewSurfaceHost.getChildCount() == 0
                            || previewSurfaceRef[0] == null
                            || readySurface[0] == null
                            || !readySurface[0].isValid()) {
                        if (ensurePreviewSurfaceReadyRef[0] != null) {
                            ensurePreviewSurfaceReadyRef[0].run();
                        }
                        return;
                    }
                    boolean isAutoFailover = failoverRetrying[0];
                    failoverRetrying[0] = false;
                    if (!isAutoFailover) {
                        failoverAttempts[0] = 0;
                        failoverTriedResolvedUrls.clear();
                    }
                    stopPreview.run();
                    final int myPreviewSeq = previewSeq[0];
                    final LiveCatalog.Channel ch = curChannel[0];
                    final LiveCatalog.Stream st = curStream[0];
                    if (ch == null || st == null) return;
                    final LiveController.PreviewTarget target =
                            LiveController.resolvePreviewStream(a, ch, st);
                    if (target != null && target.stream != null) {
                        curStream[0] = target.stream;
                    }
                    fsBtn.setVisibility(View.VISIBLE);
                    lineBtn.setVisibility(ch.streams.size() > 1 ? View.VISIBLE : View.GONE);
                    if (target == null
                            || target.resolvedUrl == null
                            || target.resolvedUrl.isEmpty()) {
                        boolean isWebSource =
                                target != null
                                        && target.stream != null
                                        && MobileWebLivePlayer.isWebLiveStream(ch, target.stream);
                        if (!isWebSource && triggerPreviewFailover.trigger(ch, st, "线路不可用")) {
                            return;
                        }
                        liveDot.setBackground(a.bg(isWebSource ? p.accent : p.warning, 999));
                        MobileMotion.crossfadeVisibility(
                                bufferingPill,
                                false,
                                0f,
                                0.94f,
                                MotionTokens.DURATION_FAST_MS,
                                true);
                        liveNowLabel.setText(
                                isWebSource
                                        ? (ch.name + " · 官方网页稳定源（点全屏立即播放）")
                                        : (target != null && target.blockedByMissingUdpxy
                                                ? (ch.name + "（组播源需配置 udpxy）")
                                                : (ch.name + " · 点击全屏立即播放")));
                        return;
                    }
                    // Happy-Eyeballs background multi-line TTFB race: if current line has not
                    // been measured yet across >= 2 sibling lines and a faster sibling wins while
                    // current line is still connecting (!previewPrepared[0]), switch in ~150ms
                    // instead of stalling 5000ms on a dead/slow primary line!
                    if (!isAutoFailover && ch.streams != null && ch.streams.size() >= 2) {
                        String curEff =
                                LocalProxy.rewrite(
                                        LiveQualityPolicy.rewriteMulticastUrl(
                                                target.stream.url,
                                                a.prefs != null
                                                        ? a.prefs.getString(
                                                                Prefs.LIVE_UDPXY_URL, "")
                                                        : ""));
                        long nowElapsed = android.os.SystemClock.elapsedRealtime();
                        if (FastStreamRacer.peekFreshLatencyMs(curEff, nowElapsed) == null) {
                            final List<FastStreamRacer.Candidate> raceCands =
                                    LiveController.buildFastRaceCandidatesForChannel(
                                            ch,
                                            a.prefs != null
                                                    ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "")
                                                    : "");
                            final int activeIdx = ch.streams.indexOf(target.stream);
                            if (raceCands.size() >= 2) {
                                FastStreamRacer.executeAsync(
                                        () -> {
                                            FastStreamRacer.ProbeResult win =
                                                    FastStreamRacer.raceFirstWinner(
                                                            raceCands, 1300L, null);
                                            if (win == null
                                                    || !win.ok
                                                    || win.index == activeIdx
                                                    || win.index < 0
                                                    || win.index >= ch.streams.size()) {
                                                return;
                                            }
                                            a.ui.post(
                                                    () -> {
                                                        if (myPreviewSeq != previewSeq[0]
                                                                || curChannel[0] != ch
                                                                || previewPrepared[0]
                                                                || !liveStage
                                                                        .isAttachedToWindow()) {
                                                            return;
                                                        }
                                                        boolean curDead =
                                                                FastStreamRacer.isInDeadCooldown(
                                                                        curEff,
                                                                        android.os.SystemClock
                                                                                .elapsedRealtime());
                                                        if (curDead || win.latencyMs <= 380L) {
                                                            curStream[0] =
                                                                    ch.streams.get(win.index);
                                                            bufLabel.setText(
                                                                    "已优选最快线路 "
                                                                            + (win.index + 1)
                                                                            + " ("
                                                                            + win.latencyMs
                                                                            + "ms)…");
                                                            if (startPreviewRef[0] != null) {
                                                                startPreviewRef[0].run();
                                                            }
                                                        }
                                                    });
                                        });
                            }
                        }
                    }
                    liveDot.setBackground(a.bg(p.warning, 999));
                    if (!isAutoFailover) {
                        bufLabel.setText("正在连接直播流…");
                        liveNowLabel.setText("正在连接：" + ch.name + " …");
                    }
                    if (!inSystemPip[0]) {
                        MobileMotion.crossfadeVisibility(
                                bufferingPill,
                                true,
                                0f,
                                0.94f,
                                MotionTokens.DURATION_FAST_MS,
                                true);
                    }
                    final int ticket = a.generation;
                    previewConnecting[0] = true;
                    final Map<String, String> previewHeaders = new LinkedHashMap<>();
                    if (target.stream.headers != null) {
                        previewHeaders.putAll(target.stream.headers);
                    }
                    final String cleanResolvedUrl =
                            LocalProxy.rewrite(
                                    MediaOptions.stripInlineHeaders(
                                            target.resolvedUrl, previewHeaders));
                    final JSONObject previewOpts = new JSONObject();
                    try {
                        boolean preferHq =
                                a.prefs == null
                                        || a.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true);
                        previewOpts.put("live", true);
                        previewOpts.put("livePreferHighQuality", preferHq);
                        String kodiMime =
                                LiveQualityPolicy.mimeFromKodiProps(target.stream.options);
                        if (!kodiMime.isEmpty()) previewOpts.put("mimeType", kodiMime);
                        JSONObject kodiDrm =
                                LiveQualityPolicy.buildDrmFromKodiProps(target.stream.options);
                        if (kodiDrm != null) previewOpts.put("drm", kodiDrm);
                    } catch (Exception ignored) {
                    }
                    a.ui.post(
                            () -> {
                                if (myPreviewSeq == previewSeq[0]) {
                                    previewConnecting[0] = false;
                                }
                                if (a.isFinishing()
                                        || (android.os.Build.VERSION.SDK_INT >= 17
                                                && a.isDestroyed())
                                        || ticket != a.generation
                                        || myPreviewSeq != previewSeq[0]
                                        || MobileRootShell.activeTab != MobileRootShell.TAB_LIVE
                                        || !a.foreground
                                        || a.current == null
                                        || !a.current.home
                                        || !liveStage.isAttachedToWindow()
                                        || readySurface[0] == null
                                        || !readySurface[0].isValid()) {
                                    if (myPreviewSeq == previewSeq[0]) {
                                        bufferingPill.setVisibility(View.GONE);
                                    }
                                    return;
                                }
                                MoviePlayer createdMp = null;
                                try {
                                    int liveEngPref =
                                            a.prefs != null
                                                    ? a.prefs.getInt(Prefs.PLAYER_ENGINE, 0)
                                                    : 0;
                                    boolean liveHasDrm = previewOpts.optJSONObject("drm") != null;
                                    boolean liveDash =
                                            PlaybackController.requiresMedia3ForMpvIncompatibleDash(
                                                    cleanResolvedUrl, previewOpts);
                                    if (liveEngPref == PlaybackController.ENGINE_MPV
                                            && !liveHasDrm
                                            && !liveDash
                                            && MpvPlayer.isAvailable()) {
                                        try {
                                            createdMp = new MpvPlayer(a);
                                        } catch (Throwable mpvErr) {
                                            AppLog.w(
                                                    "MobileLivePage",
                                                    "Live preview MPV init failed, falling back to"
                                                            + " Media3",
                                                    mpvErr);
                                            createdMp = new MoviePlayer(a);
                                        }
                                    } else if (liveEngPref == PlaybackController.ENGINE_SYSTEM
                                            && !liveHasDrm) {
                                        createdMp = new SystemPlayer(a);
                                    } else if (liveEngPref == PlaybackController.ENGINE_IJK) {
                                        createdMp = MoviePlayer.createIjk(a);
                                    } else {
                                        createdMp = new MoviePlayer(a);
                                    }
                                    createdMp.configureDefaultAudio();
                                    createdMp.setDataSource(
                                            a, Uri.parse(cleanResolvedUrl), previewHeaders);
                                    createdMp.setOptions(previewOpts);
                                } catch (Throwable initErr) {
                                    if (createdMp != null) {
                                        releasePlayerAsync(createdMp);
                                    }
                                    LiveCatalog.Channel activeCh =
                                            curChannel[0] != null ? curChannel[0] : ch;
                                    if (triggerPreviewFailover.trigger(
                                            activeCh, target.stream, "线路初始化失败")) {
                                        return;
                                    }
                                    liveDot.setBackground(a.bg(p.danger, 999));
                                    MobileMotion.crossfadeVisibility(
                                            bufferingPill,
                                            false,
                                            0f,
                                            0.94f,
                                            MotionTokens.DURATION_FAST_MS,
                                            true);
                                    liveNowLabel.setText(activeCh.name + " 预览失败，可点全屏切换内核");
                                    return;
                                }
                                final MoviePlayer mp = createdMp;
                                inlineLivePlayer[0] = mp;
                                previewResolvedUrl[0] = cleanResolvedUrl;
                                previewPrepared[0] = false;
                                previewBuffering[0] = false;
                                try {
                                    VideoOutput vo = previewSurfaceRef[0];
                                    if (vo != null && vo.getWidth() > 0 && vo.getHeight() > 0) {
                                        mp.setSurfaceSize(vo.getWidth(), vo.getHeight());
                                    }
                                    mp.setSurface(readySurface[0]);
                                } catch (Throwable surfErr) {
                                    inlineLivePlayer[0] = null;
                                    releasePlayerAsync(mp);
                                    LiveCatalog.Channel activeCh =
                                            curChannel[0] != null ? curChannel[0] : ch;
                                    liveDot.setBackground(a.bg(p.danger, 999));
                                    MobileMotion.crossfadeVisibility(
                                            bufferingPill,
                                            false,
                                            0f,
                                            0.94f,
                                            MotionTokens.DURATION_FAST_MS,
                                            true);
                                    liveNowLabel.setText(activeCh.name + " 预览失败，可点全屏切换内核");
                                    return;
                                }
                                mp.setOnVideoSizeChangedListener(
                                        (player, w, h) -> {
                                            if (myPreviewSeq != previewSeq[0]) {
                                                return;
                                            }
                                            if (w > 0 && h > 0) {
                                                previewVideoSize[0] = w;
                                                previewVideoSize[1] = h;
                                                if (applyPreviewAspectRef[0] != null) {
                                                    applyPreviewAspectRef[0].run();
                                                }
                                                a.syncAutoPip();
                                            }
                                        });
                                mp.setOnBufferingListener(
                                        buf -> {
                                            if (myPreviewSeq != previewSeq[0]
                                                    || inlineLivePlayer[0] != mp) {
                                                return;
                                            }
                                            previewBuffering[0] = buf;
                                            LiveCatalog.Channel activeCh =
                                                    curChannel[0] != null ? curChannel[0] : ch;
                                            if (buf) {
                                                if (liveHealthyResetRef[0] != null) {
                                                    a.ui.removeCallbacks(liveHealthyResetRef[0]);
                                                    liveHealthyResetRef[0] = null;
                                                }
                                                if (previewPrepared[0]) {
                                                    bufLabel.setText("直播缓冲中…");
                                                    if (!inSystemPip[0]) {
                                                        MobileMotion.crossfadeVisibility(
                                                                bufferingPill,
                                                                true,
                                                                0f,
                                                                0.94f,
                                                                MotionTokens.DURATION_FAST_MS,
                                                                true);
                                                    }
                                                    armPreviewStallWatchdog.arm(
                                                            myPreviewSeq,
                                                            mp,
                                                            activeCh,
                                                            target.stream,
                                                            false);
                                                }
                                            } else if (previewPrepared[0]) {
                                                if (liveStallWatchdogRef[0] != null) {
                                                    a.ui.removeCallbacks(liveStallWatchdogRef[0]);
                                                    liveStallWatchdogRef[0] = null;
                                                }
                                                MobileMotion.crossfadeVisibility(
                                                        bufferingPill,
                                                        false,
                                                        0f,
                                                        0.94f,
                                                        MotionTokens.DURATION_FAST_MS,
                                                        true);
                                                schedulePreviewHealthyResetRef[0].run();
                                            }
                                        });
                                mp.setOnPreparedListener(
                                        player -> {
                                            if (myPreviewSeq != previewSeq[0]) {
                                                return;
                                            }
                                            if (liveStallWatchdogRef[0] != null) {
                                                a.ui.removeCallbacks(liveStallWatchdogRef[0]);
                                                liveStallWatchdogRef[0] = null;
                                            }
                                            previewPrepared[0] = true;
                                            previewBuffering[0] = false;
                                            try {
                                                int vw = player.getVideoWidth();
                                                int vh = player.getVideoHeight();
                                                if (vw > 0 && vh > 0) {
                                                    previewVideoSize[0] = vw;
                                                    previewVideoSize[1] = vh;
                                                    if (applyPreviewAspectRef[0] != null) {
                                                        liveStage.post(applyPreviewAspectRef[0]);
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                            LiveCatalog.Channel activeCh =
                                                    curChannel[0] != null ? curChannel[0] : ch;
                                            liveDot.setBackground(a.bg(p.success, 999));
                                            String epgNow = activeCh.options.get("epg");
                                            liveNowLabel.setText(
                                                    (epgNow != null && !epgNow.trim().isEmpty())
                                                            ? ("直播中 · "
                                                                    + activeCh.name
                                                                    + " · "
                                                                    + epgNow.trim())
                                                            : ("直播中 · " + activeCh.name));
                                            MobileMotion.crossfadeVisibility(
                                                    bufferingPill,
                                                    false,
                                                    0f,
                                                    0.94f,
                                                    MotionTokens.DURATION_FAST_MS,
                                                    true);
                                            previewActivePlayback[0] = true;
                                            player.start();
                                            schedulePreviewHealthyResetRef[0].run();
                                            a.syncAutoPip();
                                        });
                                mp.setOnCompletionListener(
                                        player -> {
                                            if (myPreviewSeq != previewSeq[0]
                                                    || inlineLivePlayer[0] != mp) {
                                                return;
                                            }
                                            cancelPreviewStallTimers.run();
                                            LiveCatalog.Channel activeCh =
                                                    curChannel[0] != null ? curChannel[0] : ch;
                                            if (triggerPreviewFailover.trigger(
                                                    activeCh, target.stream, "线路中断")) {
                                                return;
                                            }
                                            stopPreview.run();
                                            liveDot.setBackground(a.bg(p.danger, 999));
                                            MobileMotion.crossfadeVisibility(
                                                    bufferingPill,
                                                    false,
                                                    0f,
                                                    0.94f,
                                                    MotionTokens.DURATION_FAST_MS,
                                                    true);
                                            liveNowLabel.setText(activeCh.name + " 直播中断，可换线或点全屏重连");
                                        });
                                mp.setOnErrorListener(
                                        (player, what, extra) -> {
                                            if (myPreviewSeq != previewSeq[0]) {
                                                return true;
                                            }
                                            cancelPreviewStallTimers.run();
                                            LiveCatalog.Channel activeCh =
                                                    curChannel[0] != null ? curChannel[0] : ch;
                                            if (triggerPreviewFailover.trigger(
                                                    activeCh, target.stream, "线路异常")) {
                                                return true;
                                            }
                                            if (inlineLivePlayer[0] == mp) {
                                                inlineLivePlayer[0] = null;
                                                previewPrepared[0] = false;
                                                previewBuffering[0] = false;
                                                PlaybackController.detachAllPlayerListeners(mp);
                                                try {
                                                    mp.setSurface(null);
                                                } catch (Throwable ignored) {
                                                }
                                                releasePlayerAsync(mp);
                                                a.syncAutoPip();
                                            }
                                            liveDot.setBackground(a.bg(p.danger, 999));
                                            MobileMotion.crossfadeVisibility(
                                                    bufferingPill,
                                                    false,
                                                    0f,
                                                    0.94f,
                                                    MotionTokens.DURATION_FAST_MS,
                                                    true);
                                            liveNowLabel.setText(
                                                    activeCh.name + " 预览失败，可换线或点全屏切换内核");
                                            return true;
                                        });
                                try {
                                    mp.prepareAsync();
                                    armPreviewStallWatchdog.arm(
                                            myPreviewSeq,
                                            mp,
                                            curChannel[0] != null ? curChannel[0] : ch,
                                            target.stream,
                                            true);
                                } catch (Throwable prepErr) {
                                    cancelPreviewStallTimers.run();
                                    if (inlineLivePlayer[0] == mp) {
                                        inlineLivePlayer[0] = null;
                                    }
                                    PlaybackController.detachAllPlayerListeners(mp);
                                    try {
                                        mp.setSurface(null);
                                    } catch (Throwable ignored) {
                                    }
                                    releasePlayerAsync(mp);
                                    a.syncAutoPip();
                                    LiveCatalog.Channel activeCh =
                                            curChannel[0] != null ? curChannel[0] : ch;
                                    if (triggerPreviewFailover.trigger(
                                            activeCh, target.stream, "线路加载失败")) {
                                        return;
                                    }
                                    liveDot.setBackground(a.bg(p.danger, 999));
                                    MobileMotion.crossfadeVisibility(
                                            bufferingPill,
                                            false,
                                            0f,
                                            0.94f,
                                            MotionTokens.DURATION_FAST_MS,
                                            true);
                                    liveNowLabel.setText(activeCh.name + " 预览失败，可点全屏切换内核");
                                }
                            });
                };
        startPreviewRef[0] = startPreview;
        final VideoOutput.Listener previewSurfaceListener =
                new VideoOutput.Listener() {
                    @Override
                    public void available(Surface value) {
                        readySurface[0] = value;
                        if (inlineLivePlayer[0] != null) {
                            inlineLivePlayer[0].setSurface(value);
                            VideoOutput vo = previewSurfaceRef[0];
                            if (vo != null && vo.getWidth() > 0 && vo.getHeight() > 0) {
                                inlineLivePlayer[0].setSurfaceSize(vo.getWidth(), vo.getHeight());
                            }
                        } else if (curChannel[0] != null && !previewConnecting[0]) {
                            startPreview.run();
                        }
                    }

                    @Override
                    public void resized(int width, int height) {
                        if (inlineLivePlayer[0] != null) {
                            inlineLivePlayer[0].setSurfaceSize(width, height);
                        }
                    }

                    @Override
                    public void framePresented() {
                        if (inlineLivePlayer[0] != null) {
                            inlineLivePlayer[0].onSurfaceFramePresented();
                        }
                    }

                    @Override
                    public void visibilityChanged(boolean visible) {
                        if (inlineLivePlayer[0] != null) {
                            inlineLivePlayer[0].onSurfaceVisibilityChanged(visible);
                        }
                    }

                    @Override
                    public void destroyed() {
                        readySurface[0] = null;
                        if (inlineLivePlayer[0] != null) {
                            inlineLivePlayer[0].setSurface(null);
                        }
                    }
                };

        final Runnable applyPreviewAspect =
                () -> {
                    VideoOutput vo = previewSurfaceRef[0];
                    if (vo == null) return;
                    int hostW = previewSurfaceHost.getWidth();
                    int hostH = previewSurfaceHost.getHeight();
                    if (hostW <= 0 || hostH <= 0) {
                        hostW = liveStage.getWidth();
                        hostH = liveStage.getHeight();
                    }
                    int vw = previewVideoSize[0];
                    int vh = previewVideoSize[1];
                    if (hostW <= 0 || hostH <= 0 || vw <= 0 || vh <= 0) return;
                    boolean isMpv = inlineLivePlayer[0] instanceof MpvPlayer;
                    VideoAspectPolicy.LayoutPlan plan =
                            VideoAspectPolicy.compute(
                                    hostW,
                                    hostH,
                                    vw,
                                    vh,
                                    VideoAspectPolicy.MODE_FIT,
                                    isMpv,
                                    vo.usesSurfaceView());
                    if (plan == null) return;
                    if (inlineLivePlayer[0] != null) {
                        try {
                            inlineLivePlayer[0].setAspectMode(plan.playerAspectMode);
                        } catch (Throwable ignored) {
                        }
                    }
                    vo.setCropScale(plan.textureScaleX, plan.textureScaleY);
                    ViewGroup.LayoutParams curLp = vo.getLayoutParams();
                    if (!(curLp instanceof FrameLayout.LayoutParams)
                            || curLp.width != plan.viewWidth
                            || curLp.height != plan.viewHeight
                            || ((FrameLayout.LayoutParams) curLp).gravity != Gravity.CENTER) {
                        vo.setLayoutParams(
                                new FrameLayout.LayoutParams(
                                        plan.viewWidth, plan.viewHeight, Gravity.CENTER));
                    }
                };
        applyPreviewAspectRef[0] = applyPreviewAspect;

        final PreviewSurfaceReplacer replacePreviewSurfaceOutput =
                (adopted, ownerForUnconsumed) -> {
                    VideoOutput oldVo = previewSurfaceRef[0];
                    if (adopted == null && inlineLivePlayer[0] != null) {
                        try {
                            inlineLivePlayer[0].setSurface(null);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (oldVo != null) {
                        oldVo.listen(null);
                    }
                    previewSurfaceHost.removeAllViews();
                    if (oldVo != null) {
                        oldVo.release();
                    }
                    readySurface[0] = null;
                    VideoOutput vo = new VideoOutput(a, true, adopted);
                    if (adopted != null && !adopted.isConsumed()) {
                        if (ownerForUnconsumed != null) {
                            try {
                                ownerForUnconsumed.setSurface(null);
                            } catch (Throwable ignored) {
                            }
                        }
                        adopted.releaseIfUnconsumed();
                    }
                    previewSurfaceRef[0] = vo;
                    previewSurfaceHost.addView(
                            vo, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
                    vo.listen(previewSurfaceListener);
                    applyPreviewAspect.run();
                };
        ensurePreviewSurfaceReadyRef[0] =
                () -> {
                    if (previewSurfaceHost.getChildCount() == 0
                            || previewSurfaceRef[0] == null
                            || (readySurface[0] != null && !readySurface[0].isValid())) {
                        replacePreviewSurfaceOutput.accept(null, null);
                    }
                };
        replacePreviewSurfaceOutput.accept(null, null);

        final Runnable ensureLiveSessionHydrated =
                () -> {
                    LiveCatalog.Catalog curCat = catHolder[0];
                    LiveCatalog.Source activeSrc = curSource[0];
                    if (curCat != null
                            && activeSrc != null
                            && (a.liveSession == null
                                    || a.liveSession.source != activeSrc
                                    || a.liveSession.catalog != curCat)) {
                        a.liveSession = new LiveSession(activeSrc, curCat);
                    }
                };

        final RelayoutStateApplier syncCachedCatalogAndListForState =
                returnedState -> {
                    LiveCatalog.Catalog curCat = catHolder[0];
                    if (curCat == null || curCat.groups == null || curCat.groups.isEmpty()) {
                        return;
                    }
                    int prevGroup = grpIdx[0];
                    if (returnedState != null) {
                        int targetBrowseGrp =
                                resolveRestoredBrowseGroupIndex(curCat, returnedState);
                        LiveCatalog.Channel matchedCh =
                                resolveRestoredChannel(curCat, targetBrowseGrp, returnedState);
                        if (matchedCh != null) {
                            LiveCatalog.Stream matchedSt =
                                    resolveRestoredStream(matchedCh, returnedState);
                            int ownerGrpIdx =
                                    resolveRestoredGroupIndexForChannel(
                                            curCat, targetBrowseGrp, matchedCh);
                            if (ownerGrpIdx >= 0 && ownerGrpIdx < curCat.groups.size()) {
                                grpIdx[0] = ownerGrpIdx;
                                curPreviewGroup[0] = curCat.groups.get(ownerGrpIdx);
                            }
                            curChannel[0] = matchedCh;
                            if (matchedSt != null) curStream[0] = matchedSt;
                        }
                    } else if (curChannel[0] != null) {
                        int ownerGrpIdx = -1;
                        for (int gi = 0; gi < curCat.groups.size(); gi++) {
                            LiveCatalog.Group g = curCat.groups.get(gi);
                            if (g != null
                                    && g.channels != null
                                    && g.channels.contains(curChannel[0])) {
                                ownerGrpIdx = gi;
                                break;
                            }
                        }
                        if (ownerGrpIdx >= 0) {
                            grpIdx[0] = ownerGrpIdx;
                            curPreviewGroup[0] = curCat.groups.get(ownerGrpIdx);
                        }
                    }
                    String qNow = filterInput.getText().toString().trim().toLowerCase(Locale.ROOT);
                    boolean filterHidesActive =
                            !qNow.isEmpty()
                                    && curChannel[0] != null
                                    && (curChannel[0].name == null
                                            || !curChannel[0]
                                                    .name
                                                    .toLowerCase(Locale.ROOT)
                                                    .contains(qNow));
                    if (filterHidesActive) {
                        filterInput.setText("");
                    }
                    boolean rowVisible = false;
                    for (ChannelRowHolder holder : renderedRows) {
                        if (holder.channel == curChannel[0]) {
                            rowVisible = true;
                            break;
                        }
                    }
                    if (grpIdx[0] != prevGroup || !rowVisible) {
                        if (rebuildColumnsRef[0] != null) {
                            rebuildColumnsRef[0].run();
                        }
                    } else if (syncActiveChannelInPlaceRef[0] != null) {
                        syncActiveChannelInPlaceRef[0].run();
                    }
                    if (scrollActiveChannelIntoViewRef[0] != null) {
                        scrollActiveChannelIntoViewRef[0].run();
                    }
                };

        final Runnable adoptReturnHandoff =
                () -> {
                    if (!hasPendingReturnHandoff()) return;
                    if (a.isFinishing()
                            || MobileRootShell.activeTab != MobileRootShell.TAB_LIVE
                            || !a.foreground
                            || a.current == null
                            || !a.current.home) {
                        return;
                    }
                    LiveReturnHandoff handoff = consumeReturnHandoff();
                    if (handoff == null || handoff.player == null) return;
                    LiveRelayoutState returnedState = consumeRelayoutState();
                    stopPreview.run();
                    final int mySeq = previewSeq[0];
                    curSource[0] = handoff.source;
                    curPreviewGroup[0] = handoff.group;
                    curChannel[0] = handoff.channel;
                    curStream[0] = handoff.stream;
                    previewResolvedUrl[0] = handoff.resolvedUrl;
                    previewPrepared[0] = true;
                    previewVideoSize[0] = handoff.videoWidth;
                    previewVideoSize[1] = handoff.videoHeight;

                    final MoviePlayer adoptedPlayer = handoff.player;
                    PlaybackController.detachAllPlayerListeners(adoptedPlayer);
                    if (adoptedPlayer instanceof MpvPlayer) {
                        ((MpvPlayer) adoptedPlayer).armSurfaceReattachOnResize();
                    }
                    inlineLivePlayer[0] = adoptedPlayer;
                    replacePreviewSurfaceOutput.accept(handoff.retainedSurface, adoptedPlayer);
                    if (readySurface[0] != null && readySurface[0].isValid()) {
                        adoptedPlayer.setSurface(readySurface[0]);
                    }
                    adoptedPlayer.setOnVideoSizeChangedListener(
                            (player, w, h) -> {
                                if (mySeq != previewSeq[0]) return;
                                if (w > 0 && h > 0) {
                                    previewVideoSize[0] = w;
                                    previewVideoSize[1] = h;
                                    applyPreviewAspect.run();
                                    a.syncAutoPip();
                                }
                            });
                    adoptedPlayer.setOnBufferingListener(
                            buf -> {
                                if (mySeq != previewSeq[0]
                                        || inlineLivePlayer[0] != adoptedPlayer) {
                                    return;
                                }
                                previewBuffering[0] = buf;
                                LiveCatalog.Channel activeCh = curChannel[0];
                                if (buf) {
                                    if (liveHealthyResetRef[0] != null) {
                                        a.ui.removeCallbacks(liveHealthyResetRef[0]);
                                        liveHealthyResetRef[0] = null;
                                    }
                                    bufLabel.setText("直播缓冲中…");
                                    if (!inSystemPip[0]) {
                                        MobileMotion.crossfadeVisibility(
                                                bufferingPill,
                                                true,
                                                0f,
                                                0.94f,
                                                MotionTokens.DURATION_FAST_MS,
                                                true);
                                    }
                                    armPreviewStallWatchdog.arm(
                                            mySeq, adoptedPlayer, activeCh, curStream[0], false);
                                } else {
                                    if (liveStallWatchdogRef[0] != null) {
                                        a.ui.removeCallbacks(liveStallWatchdogRef[0]);
                                        liveStallWatchdogRef[0] = null;
                                    }
                                    MobileMotion.crossfadeVisibility(
                                            bufferingPill,
                                            false,
                                            0f,
                                            0.94f,
                                            MotionTokens.DURATION_FAST_MS,
                                            true);
                                    schedulePreviewHealthyResetRef[0].run();
                                }
                            });
                    adoptedPlayer.setOnCompletionListener(
                            player -> {
                                if (mySeq != previewSeq[0]
                                        || inlineLivePlayer[0] != adoptedPlayer) {
                                    return;
                                }
                                cancelPreviewStallTimers.run();
                                LiveCatalog.Channel activeCh = curChannel[0];
                                if (triggerPreviewFailover.trigger(
                                        activeCh, curStream[0], "线路中断")) {
                                    return;
                                }
                                stopPreview.run();
                                liveDot.setBackground(a.bg(p.danger, 999));
                                MobileMotion.crossfadeVisibility(
                                        bufferingPill,
                                        false,
                                        0f,
                                        0.94f,
                                        MotionTokens.DURATION_FAST_MS,
                                        true);
                                liveNowLabel.setText(
                                        (activeCh != null ? activeCh.name : "当前频道")
                                                + " 预览中断，可换线或点全屏重连");
                            });
                    adoptedPlayer.setOnErrorListener(
                            (player, what, extra) -> {
                                if (mySeq != previewSeq[0]) return true;
                                cancelPreviewStallTimers.run();
                                LiveCatalog.Channel activeCh = curChannel[0];
                                if (triggerPreviewFailover.trigger(
                                        activeCh, curStream[0], "线路异常")) {
                                    return true;
                                }
                                if (inlineLivePlayer[0] == adoptedPlayer) {
                                    inlineLivePlayer[0] = null;
                                    previewPrepared[0] = false;
                                    previewBuffering[0] = false;
                                    previewActivePlayback[0] = false;
                                    PlaybackController.detachAllPlayerListeners(adoptedPlayer);
                                    try {
                                        adoptedPlayer.setSurface(null);
                                    } catch (Throwable ignored) {
                                    }
                                    releasePlayerAsync(adoptedPlayer);
                                    a.syncAutoPip();
                                }
                                liveDot.setBackground(a.bg(p.danger, 999));
                                MobileMotion.crossfadeVisibility(
                                        bufferingPill,
                                        false,
                                        0f,
                                        0.94f,
                                        MotionTokens.DURATION_FAST_MS,
                                        true);
                                liveNowLabel.setText(
                                        (activeCh != null ? activeCh.name : "当前频道")
                                                + " 预览中断，可换线或点全屏重连");
                                return true;
                            });
                    try {
                        if (handoff.playing && !adoptedPlayer.isPlaying()) {
                            adoptedPlayer.start();
                        }
                    } catch (Throwable ignored) {
                    }
                    failoverAttempts[0] = 0;
                    failoverRetrying[0] = false;
                    failoverTriedResolvedUrls.clear();
                    previewActivePlayback[0] = handoff.playing;
                    boolean adoptedBuffering = false;
                    try {
                        adoptedBuffering = adoptedPlayer.isBuffering();
                    } catch (Throwable ignored) {
                    }
                    previewBuffering[0] = adoptedBuffering;
                    ensureLiveSessionHydrated.run();
                    syncCachedCatalogAndListForState.accept(returnedState);
                    LiveCatalog.Channel ch =
                            curChannel[0] != null ? curChannel[0] : handoff.channel;
                    if (handoff.playing) {
                        if (adoptedBuffering) {
                            armPreviewStallWatchdog.arm(
                                    mySeq, adoptedPlayer, ch, curStream[0], false);
                        } else {
                            schedulePreviewHealthyResetRef[0].run();
                        }
                    }
                    applyPreviewAspect.run();
                    liveDot.setBackground(a.bg(p.success, 999));
                    String epgNow = ch != null ? ch.options.get("epg") : null;
                    String chTitle = ch != null && ch.name != null ? ch.name : "直播中";
                    liveNowLabel.setText(
                            (epgNow != null && !epgNow.trim().isEmpty())
                                    ? ("直播中 · " + chTitle + " · " + epgNow.trim())
                                    : ("直播中 · " + chTitle));
                    MobileMotion.crossfadeVisibility(
                            bufferingPill, false, 0f, 0.94f, MotionTokens.DURATION_FAST_MS, true);
                    fsBtn.setVisibility(ch != null ? View.VISIBLE : View.GONE);
                    lineBtn.setVisibility(
                            ch != null && ch.streams.size() > 1 ? View.VISIBLE : View.GONE);
                    a.syncAutoPip();
                };
        adoptReturnHandoffRef[0] = adoptReturnHandoff;
        activeAdoptReturnHook = adoptReturnHandoff;

        final Runnable resumePreviewIfIdle =
                () -> {
                    ensureLiveSessionHydrated.run();
                    if (hasPendingReturnHandoff()) {
                        adoptReturnHandoff.run();
                        return;
                    }
                    LiveRelayoutState returnedState = consumeRelayoutState();
                    if (returnedState != null) {
                        syncCachedCatalogAndListForState.accept(returnedState);
                    }
                    if (previewSurfaceHost.getChildCount() == 0
                            || previewSurfaceRef[0] == null
                            || (readySurface[0] != null && !readySurface[0].isValid())) {
                        replacePreviewSurfaceOutput.accept(null, null);
                        return;
                    }
                    if (!previewConnecting[0]
                            && inlineLivePlayer[0] == null
                            && curChannel[0] != null) {
                        startPreview.run();
                    }
                };
        final List<View> pipHiddenViews = new ArrayList<>();
        final List<Integer> pipHiddenVisibilities = new ArrayList<>();
        final List<View> pipExpandedAncestors = new ArrayList<>();
        final List<ViewGroup.LayoutParams> pipSavedAncestorLps = new ArrayList<>();
        final List<View> pipPaddedViews = new ArrayList<>();
        final List<int[]> pipSavedPaddings = new ArrayList<>();
        final Drawable[] pipSavedPageBg = {null};
        final Drawable[] pipSavedStageBg = {null};
        final float[] pipSavedStageElevation = {0f};
        final int[] pipSavedStageHudVis = {View.VISIBLE};
        final java.lang.ref.WeakReference<MainActivity> pipHostRef =
                new java.lang.ref.WeakReference<>(a);
        final PipBridge livePipBridge =
                new PipBridge() {
                    @Override
                    public boolean isActiveForPip() {
                        MainActivity host = pipHostRef.get();
                        if (host == null) return false;
                        MoviePlayer mp = inlineLivePlayer[0];
                        boolean isPlayingNow = false;
                        if (mp != null && previewPrepared[0]) {
                            try {
                                isPlayingNow =
                                        mp.isPlaying()
                                                || (previewActivePlayback[0]
                                                        && previewBuffering[0]);
                            } catch (Throwable ignored) {
                                isPlayingNow = previewActivePlayback[0];
                            }
                        }
                        return shouldAllowLiveInlinePip(
                                host.current != null && host.current.home,
                                MobileRootShell.activeTab,
                                mp != null && previewPrepared[0],
                                liveStage.isAttachedToWindow(),
                                isPlayingNow);
                    }

                    @Override
                    public Rational pipAspectRatio() {
                        int vw = previewVideoSize[0];
                        int vh = previewVideoSize[1];
                        if ((vw <= 0 || vh <= 0) && inlineLivePlayer[0] != null) {
                            try {
                                vw = inlineLivePlayer[0].getVideoWidth();
                                vh = inlineLivePlayer[0].getVideoHeight();
                            } catch (Throwable ignored) {
                            }
                        }
                        int[] pair = computePipAspectPair(vw, vh);
                        return new Rational(pair[0], pair[1]);
                    }

                    @Override
                    public Rect stageScreenRect() {
                        if (liveStage.getWidth() <= 0 || liveStage.getHeight() <= 0) return null;
                        int[] loc = new int[2];
                        liveStage.getLocationOnScreen(loc);
                        return new Rect(
                                loc[0],
                                loc[1],
                                loc[0] + liveStage.getWidth(),
                                loc[1] + liveStage.getHeight());
                    }

                    @Override
                    public void setSystemPipMode(boolean inPip) {
                        if (inSystemPip[0] == inPip) return;
                        inSystemPip[0] = inPip;
                        if (inPip) {
                            pipHiddenViews.clear();
                            pipHiddenVisibilities.clear();
                            pipExpandedAncestors.clear();
                            pipSavedAncestorLps.clear();
                            pipPaddedViews.clear();
                            pipSavedPaddings.clear();

                            pipSavedStageHudVis[0] = stageHud.getVisibility();
                            stageHud.setVisibility(View.GONE);
                            bufferingPill.animate().cancel();
                            bufferingPill.setVisibility(View.GONE);

                            pipSavedStageBg[0] = liveStage.getBackground();
                            pipSavedStageElevation[0] =
                                    Build.VERSION.SDK_INT >= 21 ? liveStage.getElevation() : 0f;
                            liveStage.setBackgroundColor(Color.BLACK);
                            if (Build.VERSION.SDK_INT >= 21) {
                                UiCompat.setClipToOutline(liveStage, false);
                                UiCompat.setElevation(liveStage, 0f);
                            }

                            pipSavedPageBg[0] = page.getBackground();
                            page.setBackgroundColor(Color.BLACK);

                            View cur = liveStage;
                            while (cur != null) {
                                ViewParent vp = cur.getParent();
                                if (!(vp instanceof ViewGroup)) break;
                                ViewGroup parent = (ViewGroup) vp;
                                if (parent.getPaddingLeft() != 0
                                        || parent.getPaddingTop() != 0
                                        || parent.getPaddingRight() != 0
                                        || parent.getPaddingBottom() != 0) {
                                    pipPaddedViews.add(parent);
                                    pipSavedPaddings.add(
                                            new int[] {
                                                parent.getPaddingLeft(),
                                                parent.getPaddingTop(),
                                                parent.getPaddingRight(),
                                                parent.getPaddingBottom()
                                            });
                                    parent.setPadding(0, 0, 0, 0);
                                }
                                for (int i = 0; i < parent.getChildCount(); i++) {
                                    View sibling = parent.getChildAt(i);
                                    if (sibling != cur && sibling.getVisibility() != View.GONE) {
                                        pipHiddenViews.add(sibling);
                                        pipHiddenVisibilities.add(sibling.getVisibility());
                                        sibling.setVisibility(View.GONE);
                                    }
                                }
                                ViewGroup.LayoutParams oldLp = cur.getLayoutParams();
                                pipExpandedAncestors.add(cur);
                                pipSavedAncestorLps.add(oldLp);
                                ViewGroup.LayoutParams fullLp;
                                if (parent instanceof LinearLayout) {
                                    fullLp = new LinearLayout.LayoutParams(-1, -1);
                                } else if (parent instanceof FrameLayout) {
                                    fullLp = new FrameLayout.LayoutParams(-1, -1);
                                } else {
                                    fullLp = new ViewGroup.LayoutParams(-1, -1);
                                }
                                cur.setLayoutParams(fullLp);
                                if (parent == page) break;
                                cur = parent;
                            }
                        } else {
                            page.setBackground(pipSavedPageBg[0]);
                            pipSavedPageBg[0] = null;
                            liveStage.setBackground(pipSavedStageBg[0]);
                            pipSavedStageBg[0] = null;
                            if (Build.VERSION.SDK_INT >= 21) {
                                liveStage.setOutlineProvider(
                                        android.view.ViewOutlineProvider.BACKGROUND);
                                UiCompat.setClipToOutline(liveStage, true);
                                UiCompat.setElevation(liveStage, pipSavedStageElevation[0]);
                            }
                            for (int i = pipPaddedViews.size() - 1; i >= 0; i--) {
                                View pv = pipPaddedViews.get(i);
                                int[] pads = pipSavedPaddings.get(i);
                                if (pv != null && pads != null && pads.length == 4) {
                                    pv.setPadding(pads[0], pads[1], pads[2], pads[3]);
                                }
                            }
                            for (int i = pipExpandedAncestors.size() - 1; i >= 0; i--) {
                                View v = pipExpandedAncestors.get(i);
                                ViewGroup.LayoutParams lp = pipSavedAncestorLps.get(i);
                                if (v != null && lp != null) {
                                    v.setLayoutParams(lp);
                                }
                            }
                            for (int i = 0; i < pipHiddenViews.size(); i++) {
                                View v = pipHiddenViews.get(i);
                                int vis = pipHiddenVisibilities.get(i);
                                if (v != null) v.setVisibility(vis);
                            }
                            pipHiddenViews.clear();
                            pipHiddenVisibilities.clear();
                            pipExpandedAncestors.clear();
                            pipSavedAncestorLps.clear();
                            pipPaddedViews.clear();
                            pipSavedPaddings.clear();
                            stageHud.setVisibility(pipSavedStageHudVis[0]);
                            bufferingPill.animate().cancel();
                            bufferingPill.setAlpha(1f);
                            bufferingPill.setScaleX(1f);
                            bufferingPill.setScaleY(1f);
                            if (previewBuffering[0] || previewConnecting[0]) {
                                bufferingPill.setVisibility(View.VISIBLE);
                            }
                        }
                        liveStage.post(applyPreviewAspect);
                    }
                };
        ACTIVE_PIP.put(a, livePipBridge);

        activeStartPreviewHook = resumePreviewIfIdle;
        liveStage.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        activeHooksOwner = new java.lang.ref.WeakReference<>(a);
                        activeStopPreviewHook = exitPreview;
                        activeStartPreviewHook = resumePreviewIfIdle;
                        activeAdoptReturnHook = adoptReturnHandoff;
                        ACTIVE_PIP.put(a, livePipBridge);
                        if (captureHookRef[0] != null) {
                            activeCaptureHook = captureHookRef[0];
                        }
                        if (hasPendingReturnHandoff()) {
                            adoptReturnHandoff.run();
                        }
                        a.syncAutoPip();
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        if (activeStopPreviewHook == exitPreview) {
                            activeStopPreviewHook = null;
                        }
                        if (activeStartPreviewHook == resumePreviewIfIdle) {
                            activeStartPreviewHook = null;
                        }
                        if (activeAdoptReturnHook == adoptReturnHandoff) {
                            activeAdoptReturnHook = null;
                        }
                        if (captureHookRef[0] != null && activeCaptureHook == captureHookRef[0]) {
                            activeCaptureHook = null;
                        }
                        if (ACTIVE_PIP.get(a) == livePipBridge) {
                            livePipBridge.setSystemPipMode(false);
                            ACTIVE_PIP.remove(a);
                        }
                        if (debouncedFilterRebuildRef[0] != null) {
                            a.ui.removeCallbacks(debouncedFilterRebuildRef[0]);
                        }
                        exitPreview.run();
                        a.syncAutoPip();
                    }
                });

        final ChannelFullscreenLauncher enterFullscreenForChannel =
                (targetCh, targetSt) -> {
                    LiveCatalog.Source activeSrc = curSource[0];
                    if (activeSrc == null || targetCh == null || targetSt == null) return;
                    ensureLiveSessionHydrated.run();
                    MoviePlayer livePlayer = inlineLivePlayer[0];
                    LiveController.PreviewTarget previewTarget =
                            LiveController.resolvePreviewStream(a, targetCh, targetSt);
                    String expectedResolvedUrl = "";
                    if (previewTarget != null
                            && previewTarget.resolvedUrl != null
                            && !previewTarget.resolvedUrl.isEmpty()) {
                        Map<String, String> tmpHeaders = new LinkedHashMap<>();
                        if (previewTarget.stream != null && previewTarget.stream.headers != null) {
                            tmpHeaders.putAll(previewTarget.stream.headers);
                        }
                        expectedResolvedUrl =
                                LocalProxy.rewrite(
                                        MediaOptions.stripInlineHeaders(
                                                previewTarget.resolvedUrl, tmpHeaders));
                    }
                    int prefLiveEng = a.prefs != null ? a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) : 0;
                    boolean previewEngineMatchesPref =
                            livePlayer != null
                                    && ((prefLiveEng == PlaybackController.ENGINE_MPV
                                                    && MpvPlayer.isAvailable()
                                                    && !PlaybackController
                                                            .requiresMedia3ForMpvIncompatibleDash(
                                                                    expectedResolvedUrl, null))
                                            ? (livePlayer instanceof MpvPlayer)
                                            : (prefLiveEng == PlaybackController.ENGINE_SYSTEM
                                                    ? (livePlayer instanceof SystemPlayer)
                                                    : !(livePlayer instanceof MpvPlayer
                                                            || livePlayer
                                                                    instanceof SystemPlayer)));
                    boolean canHandoff =
                            livePlayer != null
                                    && previewPrepared[0]
                                    && previewEngineMatchesPref
                                    && targetCh == curChannel[0]
                                    && !expectedResolvedUrl.isEmpty()
                                    && expectedResolvedUrl.equals(previewResolvedUrl[0])
                                    && PlaybackController.canHandoffLivePlayer(livePlayer, true);
                    if (canHandoff) {
                        int vw = previewVideoSize[0];
                        int vh = previewVideoSize[1];
                        boolean hdr = false;
                        boolean playingNow = true;
                        try {
                            if (vw <= 0) vw = livePlayer.getVideoWidth();
                            if (vh <= 0) vh = livePlayer.getVideoHeight();
                            hdr = livePlayer.isHdrVideo();
                            playingNow = livePlayer.isPlaying() || previewPrepared[0];
                        } catch (Throwable ignored) {
                        }
                        int eng =
                                livePlayer instanceof MpvPlayer
                                        ? PlaybackController.ENGINE_MPV
                                        : (livePlayer instanceof SystemPlayer
                                                ? PlaybackController.ENGINE_SYSTEM
                                                : PlaybackController.ENGINE_MEDIA3);
                        PlaybackController.EnginePlan livePlan =
                                new PlaybackController.EnginePlan(
                                        eng,
                                        false,
                                        0,
                                        false,
                                        livePlayer.activeEngineShortLabel(),
                                        "");
                        PlaybackController.detachAllPlayerListeners(livePlayer);
                        VideoOutput.RetainedSurface retained =
                                previewSurfaceRef[0] != null
                                        ? previewSurfaceRef[0].detachTextureForHandoff()
                                        : null;
                        if (retained != null) {
                            readySurface[0] = null;
                            previewSurfaceRef[0] = null;
                        } else {
                            try {
                                livePlayer.setSurface(null);
                            } catch (Throwable ignored) {
                            }
                        }
                        // Clear local preview ownership BEFORE a.playLive triggers detach.
                        cancelPreviewStallTimers.run();
                        inlineLivePlayer[0] = null;
                        previewPrepared[0] = false;
                        previewBuffering[0] = false;
                        previewResolvedUrl[0] = "";
                        previewConnecting[0] = false;
                        previewSeq[0]++;
                        a.syncAutoPip();

                        Cms.Site handoffSite = new Cms.Site();
                        handoffSite.key = "live";
                        handoffSite.name = activeSrc.name;
                        Cms.Video handoffVideo = new Cms.Video();
                        handoffVideo.title = targetCh.name;
                        Cms.Episode handoffEp = new Cms.Episode();
                        handoffEp.url = expectedResolvedUrl;
                        handoffEp.name =
                                targetSt.label != null && !targetSt.label.trim().isEmpty()
                                        ? targetSt.label.trim()
                                        : "直播";
                        PlaybackController.setPendingLiveHandoff(
                                a,
                                new PlaybackController.LivePlayerHandoff(
                                        livePlayer,
                                        handoffSite,
                                        handoffVideo,
                                        null,
                                        handoffEp,
                                        handoffEp,
                                        livePlan,
                                        playingNow,
                                        vw,
                                        vh,
                                        hdr,
                                        true,
                                        "",
                                        retained,
                                        false));
                        a.playLive(activeSrc, targetCh, targetSt);
                    } else {
                        exitPreview.run();
                        a.playLive(activeSrc, targetCh, targetSt);
                    }
                };

        fsBtn.setOnClickListener(
                v -> {
                    if (curSource[0] != null && curChannel[0] != null && curStream[0] != null) {
                        enterFullscreenForChannel.accept(curChannel[0], curStream[0]);
                    }
                });
        lineBtn.setOnClickListener(
                v -> {
                    final LiveCatalog.Channel ch = curChannel[0];
                    if (ch == null || ch.streams.size() <= 1) return;
                    String[] labels = LiveController.streamLabelsFor(a, ch);
                    int curIdx = Math.max(0, ch.streams.indexOf(curStream[0]));
                    int stallSec =
                            LiveQualityPolicy.normalizeStallSwitchSeconds(
                                    a.mobilePrefs()
                                            .getInt(
                                                    Prefs.LIVE_STALL_SWITCH_SECONDS,
                                                    LiveQualityPolicy
                                                            .DEFAULT_STALL_SWITCH_SECONDS));
                    String subText =
                            stallSec <= 0
                                    ? "点右上角「测速优选」并发查找最快源 · 自动换源已关闭"
                                    : ("点右上角「测速优选」并发锁定最快源 · 卡顿 " + stallSec + " 秒自动换线");
                    MobileBottomSheet.showPicker(
                            a,
                            ch.name + " · 切换直播源线路",
                            subText,
                            "测速优选",
                            () -> {
                                String udpxy =
                                        a.prefs != null
                                                ? a.prefs.getString(Prefs.LIVE_UDPXY_URL, "")
                                                : "";
                                final List<FastStreamRacer.Candidate> raceCands =
                                        LiveController.buildFastRaceCandidatesForChannel(ch, udpxy);
                                if (raceCands.isEmpty()) {
                                    a.toast("当前频道无可测速 HTTP 直播流");
                                    return;
                                }
                                a.toast("正在并发测速 " + raceCands.size() + " 条直播线路…");
                                FastStreamRacer.executeAsync(
                                        () -> {
                                            List<FastStreamRacer.ProbeResult> results =
                                                    FastStreamRacer.probeAllConcurrently(
                                                            raceCands, 1500L, null);
                                            FastStreamRacer.ProbeResult best = null;
                                            for (FastStreamRacer.ProbeResult r : results) {
                                                if (r != null
                                                        && r.ok
                                                        && (best == null
                                                                || r.latencyMs < best.latencyMs)) {
                                                    best = r;
                                                }
                                            }
                                            final FastStreamRacer.ProbeResult winner = best;
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing()
                                                                || curChannel[0] != ch) {
                                                            return;
                                                        }
                                                        if (winner == null
                                                                || winner.index < 0
                                                                || winner.index
                                                                        >= ch.streams.size()) {
                                                            a.toast("测速完成：当前暂无低延迟直连线路，可尝试网页源");
                                                            return;
                                                        }
                                                        userExplicitlyPickedChannel[0] = true;
                                                        failoverAttempts[0] = 0;
                                                        failoverRetrying[0] = false;
                                                        failoverTriedResolvedUrls.clear();
                                                        curStream[0] = ch.streams.get(winner.index);
                                                        int saveGIdx =
                                                                a.liveSession != null
                                                                        ? a.liveSession
                                                                                .findGroupIndexForChannel(
                                                                                        ch)
                                                                        : 0;
                                                        saveLastChannel(
                                                                a,
                                                                curSource[0],
                                                                curPreviewGroup[0],
                                                                Math.max(0, saveGIdx),
                                                                ch,
                                                                curStream[0]);
                                                        a.toast(
                                                                "已切换至最快线路：线路 "
                                                                        + (winner.index + 1)
                                                                        + " ("
                                                                        + winner.latencyMs
                                                                        + "ms)");
                                                        startPreview.run();
                                                    });
                                        });
                            },
                            labels,
                            curIdx,
                            idx -> {
                                userExplicitlyPickedChannel[0] = true;
                                failoverAttempts[0] = 0;
                                failoverRetrying[0] = false;
                                failoverTriedResolvedUrls.clear();
                                AutoPreviewSuppressionCheck sup = autoPreviewSuppressionCheck;
                                if (sup != null && sup.shouldSuppressAutoPreview(a)) {
                                    MobileFloatingMiniPlayer.closeIfActive(a, true);
                                }
                                curStream[0] = ch.streams.get(idx);
                                int saveGIdx =
                                        a.liveSession != null
                                                ? a.liveSession.findGroupIndexForChannel(ch)
                                                : 0;
                                saveLastChannel(
                                        a,
                                        curSource[0],
                                        curPreviewGroup[0],
                                        Math.max(0, saveGIdx),
                                        ch,
                                        curStream[0]);
                                startPreview.run();
                            });
                });

        // 3. Dual-Column Group Sidebar + Channel List (stacked below stage on portrait phone,
        // or hosted in the right studio pane on unfolded foldables & landscape tablets)
        LinearLayout dualPane = a.row();
        if (twoPaneStudio && rightStudioPane != null) {
            rightStudioPane.addView(dualPane, new LinearLayout.LayoutParams(-1, 0, 1f));
        } else {
            page.addView(dualPane, new LinearLayout.LayoutParams(-1, 0, 1f));
        }

        int bottomPad =
                classicStyle
                        ? (shell.getBottomDockClearancePx() + a.dp(24))
                        : (a.navigationBarHeight() + a.dp(116));
        ScrollView groupSv = new ScrollView(a);
        groupSv.setVerticalScrollBarEnabled(false);
        final LinearLayout groupCol = a.vertical();
        groupCol.setPadding(twoPaneStudio ? 0 : padH, a.dp(2), a.dp(6), bottomPad);
        groupSv.addView(groupCol);
        dualPane.addView(
                groupSv, new LinearLayout.LayoutParams(a.dp(twoPaneStudio ? 96 : 106), -1));

        ScrollView chanSv = new ScrollView(a);
        chanSv.setVerticalScrollBarEnabled(false);
        final LinearLayout chanCol = a.vertical();
        chanCol.setPadding(a.dp(4), a.dp(2), twoPaneStudio ? 0 : padH, bottomPad);
        chanSv.addView(chanCol);
        dualPane.addView(chanSv, new LinearLayout.LayoutParams(0, -1, 1f));

        final LiveRelayoutState restoredState = consumeRelayoutState();
        List<String> sourceUrls = new ArrayList<>(sources.size());
        for (LiveCatalog.Source s : sources) {
            sourceUrls.add(s != null && s.url != null ? s.url : "");
        }
        int initialSrcIdx = resolveRestoredSourceIndex(restoredState, sourceUrls);
        if (restoredState == null && a.prefs != null) {
            String rememberedUrl = a.prefs.getString(Prefs.LIVE_LAST_SOURCE_URL, "");
            if (rememberedUrl != null && !rememberedUrl.isEmpty()) {
                int hit = sourceUrls.indexOf(rememberedUrl);
                if (hit >= 0) initialSrcIdx = hit;
            }
        }
        LiveRelayoutState initialRestore =
                restoredState != null
                        ? restoredState
                        : readLastChannelState(a, sources.get(initialSrcIdx));
        final LiveRelayoutState[] unappliedRelayout = {initialRestore};
        final int[] srcIdx = {initialSrcIdx};
        grpIdx[0] = initialRestore != null ? initialRestore.groupIndex : 0;
        final boolean[] scrollRestorePending = {
            restoredState != null
                    && (restoredState.groupScrollY > 0 || restoredState.channelScrollY > 0)
        };
        final int[] pendingTargetChanScrollY = {
            restoredState != null ? restoredState.channelScrollY : 0
        };
        final int[] reqSeq = {0};
        final boolean[] forceNextRefresh = {false};
        final Runnable[] loadCatalog = new Runnable[1];
        if (restoredState != null && !restoredState.filterQuery.isEmpty()) {
            filterInput.setText(restoredState.filterQuery);
            filterInput.setSelection(restoredState.filterQuery.length());
        }
        if (hasPendingReturnHandoff()) {
            adoptReturnHandoff.run();
        }
        final Runnable captureHook =
                () -> {
                    String sUrl =
                            srcIdx[0] >= 0 && srcIdx[0] < sources.size()
                                    ? sources.get(srcIdx[0]).url
                                    : "";
                    LiveCatalog.Catalog curCat = catHolder[0];
                    String browseGrpName =
                            (curCat != null
                                            && curCat.groups != null
                                            && grpIdx[0] >= 0
                                            && grpIdx[0] < curCat.groups.size()
                                            && curCat.groups.get(grpIdx[0]) != null
                                            && curCat.groups.get(grpIdx[0]).name != null)
                                    ? curCat.groups.get(grpIdx[0]).name
                                    : "";
                    int previewGrpIdx = -1;
                    String previewGrpName = "";
                    if (curPreviewGroup[0] != null) {
                        previewGrpName =
                                curPreviewGroup[0].name != null ? curPreviewGroup[0].name : "";
                        if (curCat != null && curCat.groups != null) {
                            previewGrpIdx = curCat.groups.indexOf(curPreviewGroup[0]);
                        }
                    } else if (curChannel[0] != null && curCat != null && curCat.groups != null) {
                        for (int gi = 0; gi < curCat.groups.size(); gi++) {
                            LiveCatalog.Group gg = curCat.groups.get(gi);
                            if (gg != null
                                    && gg.channels != null
                                    && gg.channels.contains(curChannel[0])) {
                                previewGrpIdx = gi;
                                previewGrpName = gg.name != null ? gg.name : "";
                                break;
                            }
                        }
                    }
                    String chName =
                            curChannel[0] != null && curChannel[0].name != null
                                    ? curChannel[0].name
                                    : "";
                    String stUrl =
                            curStream[0] != null && curStream[0].url != null
                                    ? curStream[0].url
                                    : "";
                    int stIdx =
                            curChannel[0] != null && curStream[0] != null
                                    ? Math.max(0, curChannel[0].streams.indexOf(curStream[0]))
                                    : 0;
                    recordRelayoutState(
                            buildConsecutiveRelayoutSnapshot(
                                    sUrl,
                                    srcIdx[0],
                                    grpIdx[0],
                                    browseGrpName,
                                    filterInput.getText().toString(),
                                    groupSv.getScrollY(),
                                    chanSv.getScrollY(),
                                    scrollRestorePending[0],
                                    unappliedRelayout[0],
                                    previewGrpIdx,
                                    previewGrpName,
                                    chName,
                                    stUrl,
                                    stIdx));
                    MoviePlayer relayoutPlayer = inlineLivePlayer[0];
                    if (relayoutPlayer != null
                            && previewPrepared[0]
                            && curSource[0] != null
                            && curChannel[0] != null
                            && PlaybackController.canHandoffLivePlayer(relayoutPlayer, true)) {
                        boolean playingNow = true;
                        int vw = previewVideoSize[0];
                        int vh = previewVideoSize[1];
                        try {
                            playingNow = relayoutPlayer.isPlaying() || previewPrepared[0];
                            if (vw <= 0) vw = relayoutPlayer.getVideoWidth();
                            if (vh <= 0) vh = relayoutPlayer.getVideoHeight();
                        } catch (Throwable ignored) {
                        }
                        PlaybackController.detachAllPlayerListeners(relayoutPlayer);
                        VideoOutput.RetainedSurface retained =
                                previewSurfaceRef[0] != null
                                        ? previewSurfaceRef[0].detachTextureForHandoff()
                                        : null;
                        if (retained != null) {
                            readySurface[0] = null;
                            previewSurfaceRef[0] = null;
                        } else {
                            try {
                                relayoutPlayer.setSurface(null);
                            } catch (Throwable ignored) {
                            }
                        }
                        cancelPreviewStallTimers.run();
                        inlineLivePlayer[0] = null;
                        previewPrepared[0] = false;
                        previewBuffering[0] = false;
                        previewConnecting[0] = false;
                        previewSeq[0]++;
                        stageReturnHandoff(
                                new LiveReturnHandoff(
                                        relayoutPlayer,
                                        curSource[0],
                                        curPreviewGroup[0],
                                        previewGrpIdx,
                                        curChannel[0],
                                        curStream[0],
                                        previewResolvedUrl[0],
                                        playingNow,
                                        vw,
                                        vh,
                                        retained));
                    }
                };
        captureHookRef[0] = captureHook;
        activeCaptureHook = captureHook;

        final Runnable syncActiveChannelInPlace =
                () -> {
                    for (ChannelRowHolder holder : renderedRows) {
                        boolean playingThis = (curChannel[0] == holder.channel);
                        applyChannelRowHighlight(a, p, holder, playingThis);
                    }
                };
        syncActiveChannelInPlaceRef[0] = syncActiveChannelInPlace;

        final Runnable refreshRenderedEpgInPlace =
                () -> {
                    for (ChannelRowHolder holder : renderedRows) {
                        holder.subView.setText(
                                buildChannelSubtitleText(holder.group, holder.channel));
                    }
                    if (curChannel[0] != null && inlineLivePlayer[0] != null) {
                        CharSequence curHud = liveNowLabel.getText();
                        if (curHud != null && curHud.toString().startsWith("直播中 · ")) {
                            String epgNow = curChannel[0].options.get("epg");
                            liveNowLabel.setText(
                                    (epgNow != null && !epgNow.trim().isEmpty())
                                            ? ("直播中 · "
                                                    + curChannel[0].name
                                                    + " · "
                                                    + epgNow.trim())
                                            : ("直播中 · " + curChannel[0].name));
                        }
                    }
                };

        final Runnable resetStageHud =
                () -> {
                    liveDot.setBackground(a.bg(0x88FFFFFF, 999));
                    MobileMotion.crossfadeVisibility(
                            bufferingPill, false, 0f, 0.94f, MotionTokens.DURATION_FAST_MS, true);
                    liveNowLabel.setText("点选下方频道开始预览");
                    fsBtn.setVisibility(View.GONE);
                    lineBtn.setVisibility(View.GONE);
                };

        final List<MatchedChannel> currentMatches = new ArrayList<>();
        final int[] renderedMatchCursor = {0};
        final TextView[] loadMoreChannelsRow = {null};
        final Runnable[] appendChannelBatchRef = new Runnable[1];

        appendChannelBatchRef[0] =
                () -> {
                    if (loadMoreChannelsRow[0] != null
                            && loadMoreChannelsRow[0].getParent() == chanCol) {
                        chanCol.removeView(loadMoreChannelsRow[0]);
                        loadMoreChannelsRow[0] = null;
                    }
                    int start = renderedMatchCursor[0];
                    int total = currentMatches.size();
                    if (start >= total) return;
                    int end = Math.min(total, start + CHANNEL_RENDER_BATCH);
                    for (int i = start; i < end; i++) {
                        MatchedChannel mc = currentMatches.get(i);
                        final LiveCatalog.Group grp = mc.group;
                        final LiveCatalog.Channel ch = mc.channel;
                        boolean playingThis = (curChannel[0] == ch);
                        LinearLayout row = a.row();
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));
                        MobileMotion.bindPress(row, 0.97f);

                        TextView badge = buildCallsignBadge(a, ch.name);
                        LinearLayout.LayoutParams bLp =
                                new LinearLayout.LayoutParams(a.dp(38), a.dp(38));
                        bLp.rightMargin = a.dp(10);
                        row.addView(badge, bLp);

                        LinearLayout info = a.vertical();
                        TextView cName = a.text(ch.name, 13.5f, p.textPrimary);
                        cName.setTypeface(null, Typeface.BOLD);
                        cName.setSingleLine(true);
                        cName.setEllipsize(TextUtils.TruncateAt.END);
                        info.addView(cName);

                        TextView sub =
                                a.text(buildChannelSubtitleText(grp, ch), 11.5f, p.textSecondary);
                        sub.setSingleLine(true);
                        sub.setEllipsize(TextUtils.TruncateAt.END);
                        sub.setPadding(0, a.dp(2), 0, 0);
                        info.addView(sub);
                        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1f));

                        FrameLayout trailingSlot = new FrameLayout(a);
                        LinearLayout.LayoutParams trLp =
                                new LinearLayout.LayoutParams(a.dp(18), a.dp(18));
                        trLp.leftMargin = a.dp(6);
                        row.addView(trailingSlot, trLp);

                        final ChannelRowHolder holder =
                                new ChannelRowHolder(grp, ch, row, cName, sub, trailingSlot);
                        applyChannelRowHighlight(a, p, holder, playingThis);
                        renderedRows.add(holder);

                        row.setOnClickListener(
                                v -> {
                                    if (ch.streams.isEmpty()) return;
                                    userExplicitlyPickedChannel[0] = true;
                                    failoverAttempts[0] = 0;
                                    failoverRetrying[0] = false;
                                    failoverTriedResolvedUrls.clear();
                                    AutoPreviewSuppressionCheck sup = autoPreviewSuppressionCheck;
                                    if (sup != null && sup.shouldSuppressAutoPreview(a)) {
                                        // User explicitly tapped a Live TV channel while floating
                                        // VOD mini-player was active: close mini-player cleanly
                                        // before starting Live TV preview audio/video!
                                        MobileFloatingMiniPlayer.closeIfActive(a, true);
                                    }
                                    curSource[0] = sources.get(srcIdx[0]);
                                    curPreviewGroup[0] = grp;
                                    curChannel[0] = ch;
                                    curStream[0] = ch.streams.get(0);
                                    unappliedRelayout[0] = null;
                                    int saveGIdx =
                                            catHolder[0] != null
                                                    ? catHolder[0].groups.indexOf(grp)
                                                    : grpIdx[0];
                                    saveLastChannel(
                                            a, curSource[0], grp, saveGIdx, ch, curStream[0]);
                                    startPreview.run();
                                    syncActiveChannelInPlace.run();
                                    MobileMotion.popBounce(holder.trailingSlot);
                                });
                        row.setOnLongClickListener(
                                v -> {
                                    if (ch.streams.isEmpty()) return true;
                                    curSource[0] = sources.get(srcIdx[0]);
                                    LiveCatalog.Stream targetSt =
                                            ch == curChannel[0] && curStream[0] != null
                                                    ? curStream[0]
                                                    : ch.streams.get(0);
                                    int saveGIdx =
                                            catHolder[0] != null
                                                    ? catHolder[0].groups.indexOf(grp)
                                                    : grpIdx[0];
                                    saveLastChannel(a, curSource[0], grp, saveGIdx, ch, targetSt);
                                    enterFullscreenForChannel.accept(ch, targetSt);
                                    return true;
                                });

                        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, -2);
                        rLp.bottomMargin = a.dp(8);
                        chanCol.addView(row, rLp);
                    }
                    renderedMatchCursor[0] = end;
                    int remain = total - end;
                    if (remain > 0) {
                        TextView moreRow = a.text("继续滑动或点此加载剩余 " + remain + " 个频道…", 12f, p.accent);
                        moreRow.setTypeface(null, Typeface.BOLD);
                        moreRow.setGravity(Gravity.CENTER);
                        moreRow.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
                        moreRow.setBackground(MobileTheme.subtleBg(a, 12));
                        moreRow.setOnClickListener(v -> appendChannelBatchRef[0].run());
                        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
                        mLp.bottomMargin = a.dp(8);
                        chanCol.addView(moreRow, mLp);
                        loadMoreChannelsRow[0] = moreRow;
                    }
                };

        shell.bindScrollBehavior(
                chanSv,
                () -> {
                    shell.updateTopBarScrolled(chanSv.getScrollY() > a.dp(6));
                    if (renderedMatchCursor[0] < currentMatches.size() && chanCol.getHeight() > 0) {
                        int distFromBottom =
                                chanCol.getHeight() - (chanSv.getScrollY() + chanSv.getHeight());
                        if (distFromBottom <= a.dp(280)) {
                            appendChannelBatchRef[0].run();
                        }
                    }
                });

        final Runnable rebuildColumns =
                new Runnable() {
                    @Override
                    public void run() {
                        groupCol.removeAllViews();
                        chanCol.removeAllViews();
                        renderedRows.clear();
                        currentMatches.clear();
                        renderedMatchCursor[0] = 0;
                        loadMoreChannelsRow[0] = null;
                        LiveCatalog.Catalog cat = catHolder[0];
                        if (cat == null || cat.groups.isEmpty()) return;

                        String rawQ = filterInput.getText().toString().trim();
                        String q = rawQ.toLowerCase(Locale.ROOT);

                        for (int i = 0; i < cat.groups.size(); i++) {
                            final int gIndex = i;
                            LiveCatalog.Group g = cat.groups.get(i);
                            boolean sel = q.isEmpty() && gIndex == grpIdx[0];
                            TextView gItem =
                                    a.text(
                                            g.name + " (" + g.channels.size() + ")",
                                            12f,
                                            sel ? p.accent : p.textSecondary);
                            gItem.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
                            gItem.setMaxLines(2);
                            gItem.setEllipsize(TextUtils.TruncateAt.END);
                            gItem.setPadding(a.dp(10), a.dp(9), a.dp(10), a.dp(9));
                            gItem.setBackground(MobileTheme.pillBg(a, sel, 12));
                            MobileMotion.bindPress(gItem, 0.94f);
                            gItem.setOnClickListener(
                                    v -> {
                                        grpIdx[0] = gIndex;
                                        chanSv.scrollTo(0, 0);
                                        if (!filterInput.getText().toString().isEmpty()) {
                                            filterInput.setText("");
                                        } else {
                                            run();
                                        }
                                    });
                            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(-1, -2);
                            gLp.bottomMargin = a.dp(6);
                            groupCol.addView(gItem, gLp);
                        }

                        int startG =
                                q.isEmpty()
                                        ? Math.max(0, Math.min(cat.groups.size() - 1, grpIdx[0]))
                                        : 0;
                        int endG = q.isEmpty() ? (startG + 1) : cat.groups.size();
                        int activeMatchIndex = -1;
                        for (int g = startG; g < endG; g++) {
                            LiveCatalog.Group grp = cat.groups.get(g);
                            for (final LiveCatalog.Channel ch : grp.channels) {
                                if (!q.isEmpty() && !ch.name.toLowerCase(Locale.ROOT).contains(q)) {
                                    continue;
                                }
                                if (curChannel[0] == ch) {
                                    activeMatchIndex = currentMatches.size();
                                }
                                currentMatches.add(new MatchedChannel(grp, ch));
                            }
                        }

                        if (currentMatches.isEmpty() && !q.isEmpty()) {
                            LinearLayout emptyBox = a.vertical();
                            emptyBox.setGravity(Gravity.CENTER_HORIZONTAL);
                            emptyBox.setPadding(a.dp(12), a.dp(36), a.dp(12), a.dp(24));
                            TextView msg = a.text("未找到包含「" + rawQ + "」的频道", 13.5f, p.textSecondary);
                            msg.setGravity(Gravity.CENTER);
                            emptyBox.addView(msg);
                            a.gap(emptyBox, 12);
                            TextView clearBtn = a.text("清空搜索", 13f, p.accent);
                            clearBtn.setTypeface(null, Typeface.BOLD);
                            clearBtn.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(8));
                            clearBtn.setBackground(MobileTheme.pillBg(a, true, 999));
                            MobileMotion.bindPress(clearBtn, 0.94f);
                            clearBtn.setOnClickListener(v -> filterInput.setText(""));
                            emptyBox.addView(clearBtn);
                            chanCol.addView(emptyBox, new LinearLayout.LayoutParams(-1, -2));
                            return;
                        }

                        int rowsForActive =
                                activeMatchIndex >= CHANNEL_RENDER_BATCH
                                        ? (activeMatchIndex + 12)
                                        : CHANNEL_RENDER_BATCH;
                        int rowsForScroll =
                                pendingTargetChanScrollY[0] > 0
                                        ? ((pendingTargetChanScrollY[0] / Math.max(1, a.dp(48)))
                                                + CHANNEL_RENDER_BATCH)
                                        : CHANNEL_RENDER_BATCH;
                        int targetMinRows =
                                Math.min(
                                        currentMatches.size(),
                                        Math.max(rowsForActive, rowsForScroll));
                        while (renderedMatchCursor[0] < targetMinRows
                                && renderedMatchCursor[0] < currentMatches.size()) {
                            appendChannelBatchRef[0].run();
                        }
                    }
                };
        rebuildColumnsRef[0] = rebuildColumns;
        scrollActiveChannelIntoViewRef[0] =
                () -> {
                    final int targetGrpIdx = grpIdx[0];
                    if (targetGrpIdx >= 0 && targetGrpIdx < groupCol.getChildCount()) {
                        groupSv.post(
                                () -> {
                                    if (targetGrpIdx < groupCol.getChildCount()) {
                                        View gv = groupCol.getChildAt(targetGrpIdx);
                                        if (gv != null) {
                                            int desiredY =
                                                    Math.max(
                                                            0,
                                                            gv.getTop()
                                                                    - Math.max(
                                                                            0,
                                                                            (groupSv.getHeight()
                                                                                            - gv
                                                                                                    .getHeight())
                                                                                    / 2));
                                            groupSv.scrollTo(0, desiredY);
                                        }
                                    }
                                });
                    }
                    View activeRow = null;
                    for (ChannelRowHolder holder : renderedRows) {
                        if (holder.channel == curChannel[0]) {
                            activeRow = holder.row;
                            break;
                        }
                    }
                    final View targetRow = activeRow;
                    if (targetRow != null) {
                        chanSv.post(
                                () -> {
                                    int desiredY =
                                            Math.max(
                                                    0,
                                                    targetRow.getTop()
                                                            - Math.max(
                                                                    0,
                                                                    (chanSv.getHeight()
                                                                                    - targetRow
                                                                                            .getHeight())
                                                                            / 3));
                                    chanSv.scrollTo(0, desiredY);
                                });
                    }
                };

        final Runnable debouncedFilterRebuild = () -> rebuildColumns.run();
        debouncedFilterRebuildRef[0] = debouncedFilterRebuild;
        filterInput.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        a.ui.removeCallbacks(debouncedFilterRebuild);
                        pendingTargetChanScrollY[0] = 0;
                        chanSv.scrollTo(0, 0);
                        if (s == null || s.length() == 0) {
                            rebuildColumns.run();
                        } else {
                            a.ui.postDelayed(debouncedFilterRebuild, 50L);
                        }
                    }
                });

        loadCatalog[0] =
                () -> {
                    final int myReq = ++reqSeq[0];
                    srcRow.removeAllViews();
                    for (int i = 0; i < sources.size(); i++) {
                        final int idx = i;
                        boolean active = (i == srcIdx[0]);
                        String rawName = sources.get(i).name == null ? "" : sources.get(i).name;
                        boolean hasSparkle =
                                LiveQualityPolicy.MERGED_SOURCE_URL.equals(sources.get(i).url)
                                        || rawName.startsWith("✨");
                        String cleanName =
                                rawName.startsWith("✨")
                                        ? rawName.replaceFirst("^✨\\s*", "").trim()
                                        : rawName;
                        View chipView;
                        if (hasSparkle) {
                            LinearLayout chipRow = a.row();
                            chipRow.setGravity(Gravity.CENTER_VERTICAL);
                            chipRow.setPadding(a.dp(12), a.dp(6), a.dp(13), a.dp(6));
                            chipRow.setBackground(MobileTheme.pillBg(a, active, 999));
                            MobileIcons.IconView spIc =
                                    MobileIcons.create(
                                            a,
                                            MobileIcons.IC_SPARKLE,
                                            13f,
                                            active ? p.accent : p.textSecondary);
                            LinearLayout.LayoutParams sparkleLp =
                                    new LinearLayout.LayoutParams(a.dp(13), a.dp(13));
                            sparkleLp.rightMargin = a.dp(5);
                            chipRow.addView(spIc, sparkleLp);
                            TextView lbl =
                                    a.text(cleanName, 12.5f, active ? p.accent : p.textSecondary);
                            lbl.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                            chipRow.addView(lbl);
                            chipView = chipRow;
                        } else {
                            TextView chip =
                                    a.text(cleanName, 12.5f, active ? p.accent : p.textSecondary);
                            chip.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
                            chip.setPadding(a.dp(13), a.dp(6), a.dp(13), a.dp(6));
                            chip.setBackground(MobileTheme.pillBg(a, active, 999));
                            chipView = chip;
                        }
                        MobileMotion.bindPress(chipView, 0.94f);
                        chipView.setOnClickListener(
                                v -> {
                                    if (idx == srcIdx[0] && catHolder[0] != null) return;
                                    stopPreview.run();
                                    resetStageHud.run();
                                    userExplicitlyPickedChannel[0] = false;
                                    srcIdx[0] = idx;
                                    grpIdx[0] = 0;
                                    catHolder[0] = null;
                                    curSource[0] = null;
                                    curChannel[0] = null;
                                    curStream[0] = null;
                                    curPreviewGroup[0] = null;
                                    pendingTargetChanScrollY[0] = 0;
                                    scrollRestorePending[0] = false;
                                    LiveRelayoutState rememberedForSrc =
                                            readLastChannelState(a, sources.get(idx));
                                    unappliedRelayout[0] = rememberedForSrc;
                                    if (rememberedForSrc != null) {
                                        grpIdx[0] = rememberedForSrc.groupIndex;
                                    }
                                    groupSv.scrollTo(0, 0);
                                    chanSv.scrollTo(0, 0);
                                    if (!a.privateMode && a.prefs != null) {
                                        String u = sources.get(idx).url;
                                        a.prefs
                                                .edit()
                                                .putString(
                                                        Prefs.LIVE_LAST_SOURCE_URL,
                                                        u == null ? "" : u)
                                                .apply();
                                    }
                                    loadCatalog[0].run();
                                });
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                        lp.rightMargin = a.dp(8);
                        srcRow.addView(chipView, lp);
                    }

                    LinearLayout addLive = a.row();
                    addLive.setGravity(Gravity.CENTER_VERTICAL);
                    addLive.setPadding(a.dp(11), a.dp(6), a.dp(12), a.dp(6));
                    addLive.setBackground(MobileTheme.pillBg(a, false, 999));
                    MobileIcons.IconView plus =
                            MobileIcons.create(a, MobileIcons.IC_PLUS, 12.5f, p.accent);
                    LinearLayout.LayoutParams plp =
                            new LinearLayout.LayoutParams(a.dp(12.5f), a.dp(12.5f));
                    plp.rightMargin = a.dp(4);
                    addLive.addView(plus, plp);
                    TextView addLbl = a.text("管理源", 12.5f, p.accent);
                    addLbl.setTypeface(null, Typeface.BOLD);
                    addLive.addView(addLbl);
                    MobileMotion.bindPress(addLive, 0.94f);
                    addLive.setOnClickListener(v -> SourceController.showLiveImportDialog(a));
                    srcRow.addView(addLive);

                    final LiveCatalog.Source selSrc = sources.get(srcIdx[0]);
                    final int ticket = a.generation;
                    final boolean forceRefreshNow = forceNextRefresh[0];
                    forceNextRefresh[0] = false;

                    final LiveController.CatalogWaveListener applyWaveOnUi =
                            (catalog, isFinal) -> {
                                if (a.isFinishing()
                                        || ticket != a.generation
                                        || myReq != reqSeq[0]
                                        || catalog == null) {
                                    return;
                                }
                                page.setTag(LIVE_CATALOG_READY_TAG);
                                boolean hadCatalogBefore = catHolder[0] != null;
                                String prevBrowseGrpName =
                                        (hadCatalogBefore
                                                        && grpIdx[0] >= 0
                                                        && grpIdx[0] < catHolder[0].groups.size())
                                                ? catHolder[0].groups.get(grpIdx[0]).name
                                                : "";
                                int prevGroupScrollY = groupSv.getScrollY();
                                int prevChanScrollY = chanSv.getScrollY();

                                catHolder[0] = catalog;
                                LiveRelayoutState pendingRestore = unappliedRelayout[0];
                                if (pendingRestore != null) {
                                    grpIdx[0] =
                                            resolveRestoredBrowseGroupIndex(
                                                    catalog, pendingRestore);
                                } else if (hadCatalogBefore && !prevBrowseGrpName.isEmpty()) {
                                    int matchedGrp = -1;
                                    for (int gi = 0; gi < catalog.groups.size(); gi++) {
                                        if (prevBrowseGrpName.equals(catalog.groups.get(gi).name)) {
                                            matchedGrp = gi;
                                            break;
                                        }
                                    }
                                    grpIdx[0] =
                                            matchedGrp >= 0
                                                    ? matchedGrp
                                                    : resolveRestoredGroupIndex(
                                                            new LiveRelayoutState(
                                                                    "", 0, grpIdx[0], "", 0, 0),
                                                            catalog.groups.size());
                                } else {
                                    grpIdx[0] =
                                            resolveRestoredGroupIndex(
                                                    new LiveRelayoutState(
                                                            "", 0, grpIdx[0], "", 0, 0),
                                                    catalog.groups.size());
                                }
                                a.liveSession = new LiveSession(selSrc, catalog);

                                boolean appliedDeferredRestore = false;
                                if (curChannel[0] != null && !catalog.groups.isEmpty()) {
                                    // If an earlier progressive wave did not yet contain the
                                    // remembered/restored channel, prefer resolving pendingRestore
                                    // once a later wave delivers it (unless user manually picked).
                                    LiveCatalog.Channel deferredRestored = null;
                                    if (pendingRestore != null
                                            && !userExplicitlyPickedChannel[0]
                                            && (!pendingRestore.channelName.isEmpty()
                                                    || !pendingRestore.streamUrl.isEmpty())) {
                                        LiveCatalog.Channel cand =
                                                resolveRestoredChannel(
                                                        catalog, grpIdx[0], pendingRestore);
                                        if (cand != null
                                                && ((!pendingRestore.channelName.isEmpty()
                                                                && pendingRestore.channelName
                                                                        .equals(cand.name))
                                                        || (!pendingRestore.streamUrl.isEmpty()
                                                                && channelHasStreamUrl(
                                                                        cand,
                                                                        pendingRestore
                                                                                .streamUrl)))) {
                                            deferredRestored = cand;
                                        }
                                    }
                                    String activeName =
                                            curChannel[0].name != null ? curChannel[0].name : "";
                                    String activeUrl =
                                            curStream[0] != null && curStream[0].url != null
                                                    ? curStream[0].url
                                                    : "";
                                    boolean curMatchesDeferred =
                                            deferredRestored != null
                                                    && ((!activeName.isEmpty()
                                                                    && activeName.equals(
                                                                            deferredRestored.name))
                                                            || (!activeUrl.isEmpty()
                                                                    && channelHasStreamUrl(
                                                                            deferredRestored,
                                                                            activeUrl)));
                                    if (deferredRestored != null && !curMatchesDeferred) {
                                        LiveCatalog.Stream targetSt =
                                                resolveRestoredStream(
                                                        deferredRestored, pendingRestore);
                                        if (targetSt != null) {
                                            int previewGrpIdx =
                                                    resolveRestoredGroupIndexForChannel(
                                                            catalog,
                                                            resolveRestoredPreviewGroupIndex(
                                                                    catalog,
                                                                    grpIdx[0],
                                                                    pendingRestore),
                                                            deferredRestored);
                                            curPreviewGroup[0] =
                                                    (previewGrpIdx >= 0
                                                                    && previewGrpIdx
                                                                            < catalog.groups.size())
                                                            ? catalog.groups.get(previewGrpIdx)
                                                            : null;
                                            curSource[0] = selSrc;
                                            curChannel[0] = deferredRestored;
                                            curStream[0] = targetSt;
                                            fsBtn.setVisibility(View.VISIBLE);
                                            lineBtn.setVisibility(
                                                    deferredRestored.streams.size() > 1
                                                            ? View.VISIBLE
                                                            : View.GONE);
                                            appliedDeferredRestore = true;
                                            startPreview.run();
                                        }
                                    } else {
                                        // Re-bind curChannel[0] onto the refreshed wave catalog if
                                        // a newer wave replaced the Channel object instances.
                                        int activeStreamIdx =
                                                curStream[0] != null
                                                        ? Math.max(
                                                                0,
                                                                curChannel[0].streams.indexOf(
                                                                        curStream[0]))
                                                        : 0;
                                        LiveRelayoutState synth =
                                                new LiveRelayoutState(
                                                        "",
                                                        0,
                                                        grpIdx[0],
                                                        "",
                                                        "",
                                                        0,
                                                        0,
                                                        grpIdx[0],
                                                        curPreviewGroup[0] != null
                                                                ? curPreviewGroup[0].name
                                                                : "",
                                                        activeName,
                                                        activeUrl,
                                                        activeStreamIdx);
                                        LiveCatalog.Channel rebound =
                                                resolveRestoredChannel(catalog, grpIdx[0], synth);
                                        if (rebound != null) {
                                            boolean matchedSameChannel =
                                                    (!activeName.isEmpty()
                                                                    && activeName.equals(
                                                                            rebound.name))
                                                            || (!activeUrl.isEmpty()
                                                                    && channelHasStreamUrl(
                                                                            rebound, activeUrl));
                                            boolean wasPreviewActive =
                                                    inlineLivePlayer[0] != null
                                                            || previewConnecting[0];
                                            curSource[0] = selSrc;
                                            curChannel[0] = rebound;
                                            int rebGrpIdx =
                                                    resolveRestoredGroupIndexForChannel(
                                                            catalog,
                                                            resolveRestoredPreviewGroupIndex(
                                                                    catalog, grpIdx[0], synth),
                                                            rebound);
                                            curPreviewGroup[0] =
                                                    (rebGrpIdx >= 0
                                                                    && rebGrpIdx
                                                                            < catalog.groups.size())
                                                            ? catalog.groups.get(rebGrpIdx)
                                                            : null;
                                            LiveCatalog.Stream reboundSt =
                                                    resolveRestoredStream(rebound, synth);
                                            if (reboundSt != null) curStream[0] = reboundSt;
                                            fsBtn.setVisibility(View.VISIBLE);
                                            lineBtn.setVisibility(
                                                    rebound.streams.size() > 1
                                                            ? View.VISIBLE
                                                            : View.GONE);
                                            if (!matchedSameChannel && wasPreviewActive) {
                                                startPreview.run();
                                            }
                                        }
                                    }
                                } else if (curChannel[0] == null && !catalog.groups.isEmpty()) {
                                    LiveCatalog.Channel targetCh =
                                            resolveRestoredChannel(
                                                    catalog, grpIdx[0], pendingRestore);
                                    LiveCatalog.Stream targetSt =
                                            resolveRestoredStream(targetCh, pendingRestore);
                                    if (targetCh != null && targetSt != null) {
                                        int previewGrpIdx =
                                                resolveRestoredGroupIndexForChannel(
                                                        catalog,
                                                        resolveRestoredPreviewGroupIndex(
                                                                catalog, grpIdx[0], pendingRestore),
                                                        targetCh);
                                        curPreviewGroup[0] =
                                                (previewGrpIdx >= 0
                                                                && previewGrpIdx
                                                                        < catalog.groups.size())
                                                        ? catalog.groups.get(previewGrpIdx)
                                                        : null;
                                        curSource[0] = selSrc;
                                        curChannel[0] = targetCh;
                                        curStream[0] = targetSt;
                                        a.ui.postDelayed(
                                                () -> {
                                                    if (!a.isFinishing()
                                                            && myReq == reqSeq[0]
                                                            && inlineLivePlayer[0] == null
                                                            && !previewConnecting[0]) {
                                                        startPreview.run();
                                                    }
                                                },
                                                80L);
                                    }
                                }
                                if (scrollRestorePending[0] && pendingRestore != null) {
                                    pendingTargetChanScrollY[0] = pendingRestore.channelScrollY;
                                } else if (hadCatalogBefore && prevChanScrollY > 0) {
                                    pendingTargetChanScrollY[0] = prevChanScrollY;
                                }
                                rebuildColumns.run();
                                if (scrollRestorePending[0] && pendingRestore != null) {
                                    final int gY = pendingRestore.groupScrollY;
                                    final int cY = pendingRestore.channelScrollY;
                                    groupSv.post(
                                            () -> {
                                                groupSv.scrollTo(0, gY);
                                                scrollRestorePending[0] = false;
                                            });
                                    chanSv.post(
                                            () -> {
                                                while (renderedMatchCursor[0]
                                                                < currentMatches.size()
                                                        && chanCol.getHeight()
                                                                < cY + chanSv.getHeight()) {
                                                    appendChannelBatchRef[0].run();
                                                }
                                                pendingTargetChanScrollY[0] = 0;
                                                chanSv.scrollTo(0, cY);
                                                scrollRestorePending[0] = false;
                                                unappliedRelayout[0] = null;
                                            });
                                } else if (hadCatalogBefore
                                        && !appliedDeferredRestore
                                        && (prevGroupScrollY > 0 || prevChanScrollY > 0)) {
                                    groupSv.post(() -> groupSv.scrollTo(0, prevGroupScrollY));
                                    chanSv.post(
                                            () -> {
                                                while (renderedMatchCursor[0]
                                                                < currentMatches.size()
                                                        && chanCol.getHeight()
                                                                < prevChanScrollY
                                                                        + chanSv.getHeight()) {
                                                    appendChannelBatchRef[0].run();
                                                }
                                                pendingTargetChanScrollY[0] = 0;
                                                chanSv.scrollTo(0, prevChanScrollY);
                                            });
                                } else {
                                    pendingTargetChanScrollY[0] = 0;
                                    scrollRestorePending[0] = false;
                                    boolean restoredMatched =
                                            curChannel[0] != null
                                                    && pendingRestore != null
                                                    && ((!pendingRestore.channelName.isEmpty()
                                                                    && pendingRestore.channelName
                                                                            .equals(
                                                                                    curChannel[0]
                                                                                            .name))
                                                            || (!pendingRestore.streamUrl.isEmpty()
                                                                    && channelHasStreamUrl(
                                                                            curChannel[0],
                                                                            pendingRestore
                                                                                    .streamUrl)));
                                    boolean keepPendingForLaterWave =
                                            !isFinal
                                                    && !appliedDeferredRestore
                                                    && pendingRestore != null
                                                    && !userExplicitlyPickedChannel[0]
                                                    && (!pendingRestore.channelName.isEmpty()
                                                            || !pendingRestore.streamUrl.isEmpty())
                                                    && !restoredMatched;
                                    if (!keepPendingForLaterWave) {
                                        unappliedRelayout[0] = null;
                                    }
                                    if ((pendingRestore != null || appliedDeferredRestore)
                                            && scrollActiveChannelIntoViewRef[0] != null) {
                                        scrollActiveChannelIntoViewRef[0].run();
                                    }
                                }
                                if (isFinal) {
                                    LiveController.enrichCatalogWithEpgAsync(
                                            a,
                                            selSrc,
                                            catalog,
                                            () -> {
                                                if (!a.isFinishing() && catHolder[0] == catalog) {
                                                    refreshRenderedEpgInPlace.run();
                                                }
                                            });
                                }
                            };

                    if (!forceRefreshNow) {
                        LiveCatalog.Catalog warm = LiveController.peekCachedCatalog(a, selSrc);
                        if (warm != null) {
                            applyWaveOnUi.onCatalogWave(warm, true);
                            if (!LiveController.isCachedCatalogSoftFresh(a, selSrc)) {
                                LiveController.LIVE_EXECUTOR.execute(
                                        () -> {
                                            try {
                                                final LiveCatalog.Catalog refreshed =
                                                        LiveController.loadCatalogProgressive(
                                                                a, selSrc, true, null);
                                                a.ui.post(
                                                        () -> {
                                                            if (a.isFinishing()
                                                                    || ticket != a.generation
                                                                    || myReq != reqSeq[0]
                                                                    || refreshed == null
                                                                    || refreshed.channelCount()
                                                                            <= 0) {
                                                                return;
                                                            }
                                                            applyWaveOnUi.onCatalogWave(
                                                                    refreshed, true);
                                                        });
                                            } catch (Exception ignored) {
                                            }
                                        });
                            }
                            return;
                        }
                    }

                    groupCol.removeAllViews();
                    chanCol.removeAllViews();
                    renderedRows.clear();
                    currentMatches.clear();
                    renderedMatchCursor[0] = 0;
                    chanCol.addView(a.text("正在加载频道列表…", 12.5f, p.textSecondary));
                    LiveController.LIVE_EXECUTOR.execute(
                            () -> {
                                try {
                                    LiveController.loadCatalogProgressive(
                                            a,
                                            selSrc,
                                            forceRefreshNow,
                                            (waveCat, isFinal) ->
                                                    a.ui.post(
                                                            () ->
                                                                    applyWaveOnUi.onCatalogWave(
                                                                            waveCat, isFinal)));
                                } catch (Exception e) {
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()
                                                        || ticket != a.generation
                                                        || myReq != reqSeq[0]) return;
                                                if (catHolder[0] != null) return;
                                                stopPreview.run();
                                                curSource[0] = null;
                                                curChannel[0] = null;
                                                curStream[0] = null;
                                                curPreviewGroup[0] = null;
                                                resetStageHud.run();
                                                page.setTag(null);
                                                chanCol.removeAllViews();
                                                chanCol.addView(
                                                        a.text(
                                                                "读取直播源失败：" + a.message(e),
                                                                12.5f,
                                                                p.textSecondary));
                                            });
                                }
                            });
                };

        refreshActionRef[0] =
                () -> {
                    LiveController.clearCatalogCache();
                    catHolder[0] = null;
                    forceNextRefresh[0] = true;
                    loadCatalog[0].run();
                };
        loadCatalog[0].run();
    }

    private static void applyChannelRowHighlight(
            MainActivity a, MobileTheme.Palette p, ChannelRowHolder holder, boolean playingThis) {
        if (playingThis) {
            holder.row.setBackground(a.bg(p.pillSelectedFill, 14));
            UiCompat.setElevation(holder.row, 0f);
        } else {
            holder.row.setBackground(MobileTheme.cardBg(a, 14));
            UiCompat.setElevation(holder.row, p.isDark ? 0f : a.dp(1.5f));
        }
        holder.nameView.setTextColor(playingThis ? p.accent : p.textPrimary);
        holder.trailingSlot.removeAllViews();
        if (playingThis) {
            MobileIcons.IconView liveInd =
                    MobileIcons.create(a, MobileIcons.IC_LIVE, 16f, p.accent);
            liveInd.setFilled(true);
            holder.trailingSlot.addView(
                    liveInd, new FrameLayout.LayoutParams(a.dp(16), a.dp(16), Gravity.CENTER));
        } else {
            MobileIcons.IconView chev =
                    MobileIcons.create(a, MobileIcons.IC_CHEVRON_RIGHT, 13f, p.textTertiary);
            holder.trailingSlot.addView(
                    chev, new FrameLayout.LayoutParams(a.dp(13), a.dp(13), Gravity.CENTER));
        }
    }

    private static TextView buildCallsignBadge(MainActivity a, String rawName) {
        String name = rawName == null ? "TV" : rawName.trim();
        String upper = name.toUpperCase(Locale.ROOT);
        int bgColor = 0xFF2563EB;
        String label;
        if (upper.startsWith("CCTV")) {
            bgColor = 0xFFE11D48;
            String num = upper.replaceFirst("^CCTV[-\\s]*", "").replaceAll("[^0-9A-Z+]", "");
            if (num.length() > 3) num = num.substring(0, 3);
            label = num.isEmpty() ? "CCTV" : ("CC\n" + num);
        } else if (name.contains("卫视")) {
            bgColor = 0xFFD97706;
            String p = name.replaceAll("卫视.*$", "").trim();
            label = p.length() >= 2 ? p.substring(0, 2) : "卫视";
        } else if (upper.contains("4K") || upper.contains("8K")) {
            bgColor = 0xFF7C3AED;
            label = upper.contains("8K") ? "8K" : "4K";
        } else {
            String clean = name.replaceAll("[\\[\\(（【].*?[\\]\\)）】]", "").trim();
            label = clean.length() >= 2 ? clean.substring(0, 2) : (clean.isEmpty() ? "TV" : clean);
        }
        TextView tv = a.text(label, 10.5f, Color.WHITE);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(a.bg(bgColor, 10));
        return tv;
    }
}
