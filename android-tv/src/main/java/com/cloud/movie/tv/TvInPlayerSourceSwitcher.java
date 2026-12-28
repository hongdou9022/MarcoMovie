package com.cloud.movie.tv;

import android.util.TypedValue;
import android.widget.Button;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-player line, quality, and aggregated same-title source switcher for TV playback and {@link
 * MiniDetails}, preserving the active playback timestamp via {@link MainActivity#changeEpisode}
 * without exiting playback to global search.
 */
final class TvInPlayerSourceSwitcher {

    static final class TargetResolution {
        final Cms.Line line;
        final Cms.Episode episode;
        final int resumePosMs;

        TargetResolution(Cms.Line line, Cms.Episode episode, int resumePosMs) {
            this.line = line;
            this.episode = episode;
            this.resumePosMs = Math.max(0, resumePosMs);
        }
    }

    private static final AtomicInteger DIALOG_GENERATION = new AtomicInteger(0);

    private static final AtomicInteger SOURCE_SELECTION = new AtomicInteger();

    interface WarmListener {
        void accept(boolean found);
    }

    private TvInPlayerSourceSwitcher() {}

    static TargetResolution resolveInPlaceSourceTarget(
            String seriesTitle,
            Cms.Video targetVideo,
            String preferredLine,
            Cms.Line fromLine,
            Cms.Episode fromEpisode,
            SeriesScrapeStore.OverrideRecord targetOv,
            SeriesScrapeStore.OverrideRecord fromOv,
            int currentPosMs) {
        if (targetVideo == null || targetVideo.lines == null || targetVideo.lines.isEmpty()) {
            return null;
        }
        int lineIdx =
                TvDetailHost.readyLineIndex(
                        targetVideo.lines,
                        SourcePreferences.matchPreferredLineIndex(
                                targetVideo.lines, preferredLine));
        for (int offset = 0; offset < targetVideo.lines.size(); offset++) {
            Cms.Line line = targetVideo.lines.get((lineIdx + offset) % targetVideo.lines.size());
            Cms.Episode ep =
                    matchingReadyEpisode(
                            seriesTitle, line, targetOv, fromLine, fromEpisode, fromOv);
            if (ep != null) return new TargetResolution(line, ep, Math.max(0, currentPosMs));
        }
        return null;
    }

    private static Cms.Episode matchingReadyEpisode(
            String title,
            Cms.Line line,
            SeriesScrapeStore.OverrideRecord targetOv,
            Cms.Line fromLine,
            Cms.Episode from,
            SeriesScrapeStore.OverrideRecord fromOv) {
        if (line == null || Cms.pendingLine(line) || line.episodes.isEmpty()) return null;
        if (from != null && EmbyMediaSourcePicker.isSameEmbyServerLine(from.url, line)) {
            String[] fromEmby = EmbyEngine.extractEmbyItemAndSourceId(from.url);
            return fromEmby != null
                    ? EmbyMediaSourcePicker.findEpisodeByEmbyItemId(line, fromEmby[0])
                    : null;
        }
        Cms.Episode match = HistoryResumeMatcher.matchSelectedLine(title, fromLine, from, line);
        if (match == null) return null;
        if (targetOv != null || fromOv != null) {
            Cms.Episode mapped =
                    TvSeriesScraper.findMatchingEpisodeAcrossSources(
                            title, line, targetOv, fromLine, from, fromOv);
            if (mapped != match) return null;
        }
        return match;
    }

    static Button buildMiniSwitchButton(MainActivity a, PlaybackControls controls) {
        Button btn =
                DetailScreen.glassNavButton(
                        a,
                        "⇄ 换源/线路",
                        "mini-switch-source",
                        false,
                        () -> chooseLineOrSource(a, controls, null));
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
        return btn;
    }

    static void chooseLineOrSource(
            final MainActivity a, final PlaybackControls controls, final Runnable onCancelBack) {
        chooseLineOrSourceInternal(a, controls, onCancelBack, false, "");
    }

    static final class MenuModel {
        final String panelTitle;
        final String statusBanner;
        final List<PlayerBubble.Row> rows;
        final int initialFocus;
        final int altCount;
        final boolean canCrossSource;
        final String signature;
        final PlayerBubble.IntAction action;

        MenuModel(
                String panelTitle,
                String statusBanner,
                List<PlayerBubble.Row> rows,
                int initialFocus,
                int altCount,
                boolean canCrossSource,
                String signature,
                PlayerBubble.IntAction action) {
            this.panelTitle = panelTitle;
            this.statusBanner = statusBanner;
            this.rows = rows;
            this.initialFocus = initialFocus;
            this.altCount = altCount;
            this.canCrossSource = canCrossSource;
            this.signature = signature;
            this.action = action;
        }
    }

    static String buildStatusBanner(
            boolean canCrossSource,
            int altCount,
            boolean scanning,
            boolean finished,
            boolean explicitScanning) {
        if (!canCrossSource) return "";
        if (scanning) {
            if (explicitScanning) {
                return altCount > 0
                        ? "正在并发扫描更多同名片源（已找到 " + altCount + " 个）"
                        : "正在并发扫描更多同名片源，匹配到新片源后将自动刷新";
            }
            return altCount == 0 ? "正在后台匹配同名片源，匹配后可直接原地切源续播" : "正在后台匹配同名片源（已找到 " + altCount + " 个）";
        }
        if (finished) {
            return altCount > 0 ? ("本轮匹配完成 · 共 " + altCount + " 个同名片源") : "本轮匹配结束";
        }
        return "";
    }

    static String computeMenuSignature(
            String panelTitle, String statusBanner, List<PlayerBubble.Row> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append(panelTitle == null ? "" : panelTitle)
                .append('\n')
                .append(statusBanner == null ? "" : statusBanner)
                .append('\n');
        if (rows != null) {
            for (PlayerBubble.Row row : rows) {
                if (row == null) continue;
                sb.append(row.header ? 'H' : 'I')
                        .append('|')
                        .append(row.key)
                        .append('|')
                        .append(row.label)
                        .append('|')
                        .append(row.checked ? '1' : '0')
                        .append('\n');
            }
        }
        return sb.toString();
    }

    private static void chooseLineOrSourceInternal(
            final MainActivity a,
            final PlaybackControls controls,
            final Runnable onCancelBack,
            final boolean explicitScanning,
            final String focusedLabel) {
        if (a == null || controls == null) return;
        // Reopening and backing out of the menu must not commit an earlier pending choice.
        cancelPendingSelection(controls);
        final int openGen = DIALOG_GENERATION.incrementAndGet();
        final boolean[] explicitScanningRef = {explicitScanning};
        final String[] lastSignature = {""};
        final android.app.Dialog[] menuRef = new android.app.Dialog[1];
        final WarmListener[] listenerRef = new WarmListener[1];

        final Runnable[] triggerInPlaceRescan = new Runnable[1];
        triggerInPlaceRescan[0] =
                () -> {
                    android.app.Dialog active = menuRef[0];
                    if (a.playbackControls != controls
                            || controls.activeDialog != active
                            || active == null
                            || !active.isShowing()
                            || DIALOG_GENERATION.get() != openGen) {
                        return;
                    }
                    explicitScanningRef[0] = true;
                    Cms.Video curVideo = controls.video;
                    if (curVideo != null && curVideo.title != null && !curVideo.title.isEmpty()) {
                        a.toast("正在并发匹配《" + curVideo.title + "》同名片源…");
                    }
                    refreshLineOrSourceInPlace(
                            a,
                            controls,
                            active,
                            onCancelBack,
                            openGen,
                            lastSignature,
                            true,
                            false,
                            true,
                            triggerInPlaceRescan[0]);
                    WarmListener warmListener = listenerRef[0];
                    if (warmListener != null) {
                        warmSourcesInBackground(a, controls, warmListener);
                    }
                };

        boolean initialScanning =
                explicitScanning
                        || controls.sourceWarmCoordinator != null
                        || willAutoScan(a, controls);
        MenuModel initialModel =
                buildMenuModel(
                        a,
                        controls,
                        focusedLabel,
                        initialScanning,
                        false,
                        explicitScanning,
                        triggerInPlaceRescan[0]);
        if (initialModel == null) {
            controls.message("此内容只有当前地址。", onCancelBack);
            return;
        }
        lastSignature[0] = initialModel.signature;
        controls.showStructuredBubble(
                initialModel.panelTitle,
                initialModel.statusBanner,
                initialModel.rows,
                initialModel.initialFocus,
                initialModel.action,
                "",
                true,
                onCancelBack);
        menuRef[0] = controls.activeDialog;
        final WarmListener warmCallback =
                found -> {
                    android.app.Dialog active = menuRef[0];
                    if (a.playbackControls != controls
                            || controls.activeDialog != active
                            || active == null
                            || !active.isShowing()
                            || DIALOG_GENERATION.get() != openGen) {
                        return;
                    }
                    boolean stillScanning = controls.sourceWarmCoordinator != null;
                    refreshLineOrSourceInPlace(
                            a,
                            controls,
                            active,
                            onCancelBack,
                            openGen,
                            lastSignature,
                            stillScanning,
                            !stillScanning,
                            explicitScanningRef[0],
                            triggerInPlaceRescan[0]);
                };
        listenerRef[0] = warmCallback;
        if (initialModel.canCrossSource
                && (initialModel.altCount == 0
                        || explicitScanning
                        || controls.sourceWarmCoordinator != null)) {
            final android.app.Dialog menu = controls.activeDialog;
            warmSourcesInBackground(
                    a,
                    controls,
                    found -> {
                        if (a.playbackControls != controls
                                || controls.activeDialog != menu
                                || menu == null
                                || !menu.isShowing()
                                || DIALOG_GENERATION.get() != openGen) return;
                        warmCallback.accept(found);
                    });
        }
    }

    private static boolean willAutoScan(MainActivity a, PlaybackControls controls) {
        Cms.Site site = controls.site;
        Cms.Video video = controls.video;
        boolean isLiveMode = site != null && "live".equals(site.key);
        boolean canCrossSource =
                video != null
                        && video.title != null
                        && !video.title.trim().isEmpty()
                        && !isLiveMode;
        if (!canCrossSource) return false;
        String curSiteKey = site != null && site.key != null ? site.key : "";
        for (TvDetailHost.SourceCandidate c : TvDetailHost.getCachedAggregatedSources(a, video)) {
            if (c != null && c.site != null && !Objects.equals(curSiteKey, c.site.key)) {
                return false;
            }
        }
        return true;
    }

    private static void refreshLineOrSourceInPlace(
            MainActivity a,
            PlaybackControls controls,
            android.app.Dialog menu,
            Runnable onCancelBack,
            int openGen,
            String[] lastSignature,
            boolean scanning,
            boolean finished,
            boolean explicitScanning,
            Runnable onRescanInPlace) {
        if (a == null
                || controls == null
                || menu == null
                || !menu.isShowing()
                || controls.activeDialog != menu
                || DIALOG_GENERATION.get() != openGen) {
            return;
        }
        MenuModel updated =
                buildMenuModel(
                        a, controls, "", scanning, finished, explicitScanning, onRescanInPlace);
        if (updated == null) return;
        if (updated.signature.equals(lastSignature[0])) return;
        lastSignature[0] = updated.signature;
        controls.updateStructuredBubble(
                menu, updated.panelTitle, updated.statusBanner, updated.rows, updated.action);
    }

    private static MenuModel buildMenuModel(
            final MainActivity a,
            final PlaybackControls controls,
            final String focusedLabel,
            final boolean scanning,
            final boolean finished,
            final boolean explicitScanning,
            final Runnable onRescanInPlace) {
        final Cms.Site site = controls.site;
        final Cms.Video video = controls.video;
        final Cms.Episode resolved = controls.resolved;

        org.json.JSONArray qualities =
                resolved != null && resolved.media != null
                        ? resolved.media.optJSONArray("qualities")
                        : null;
        int qCount = qualities != null && qualities.length() > 1 ? qualities.length() : 0;
        org.json.JSONArray embyVersions =
                resolved != null && resolved.media != null
                        ? resolved.media.optJSONArray("_embyVersions")
                        : null;
        int curEmbyVerIdx =
                resolved != null && resolved.media != null
                        ? resolved.media.optInt("_embyVersionIdx", 0)
                        : 0;
        Cms.Episode curActiveEp = a.activeEpisode != null ? a.activeEpisode : resolved;
        String[] curEmbyParsed =
                EmbyEngine.extractEmbyItemAndSourceId(
                        curActiveEp != null && curActiveEp.url != null
                                ? curActiveEp.url
                                : (resolved != null ? resolved.url : ""));
        String curEmbyItemId = curEmbyParsed != null ? curEmbyParsed[0] : "";
        List<String> videoTracks =
                (a.player != null && a.prepared)
                        ? a.player.trackLabels(2)
                        : Collections.emptyList();
        int vTrackMenuCount = videoTracks.size() > 1 ? videoTracks.size() + 1 : 0;
        boolean isLiveMode = site != null && "live".equals(site.key);
        int embyVerCount =
                (!isLiveMode
                                && embyVersions != null
                                && embyVersions.length() > 1
                                && !EmbyMediaSourcePicker.allVersionsCoveredByLines(
                                        video, curEmbyItemId, embyVersions))
                        ? embyVersions.length()
                        : 0;
        boolean canCrossSource =
                video != null
                        && video.title != null
                        && !video.title.trim().isEmpty()
                        && !isLiveMode;
        boolean canEpg = isLiveMode && a.liveSession != null && a.liveSession.index >= 0;
        int lineCount = video != null && video.lines != null ? video.lines.size() : 0;

        List<TvDetailHost.SourceCandidate> altSources = new ArrayList<>();
        if (canCrossSource) {
            Set<String> listedSites = new HashSet<>();
            String curSiteKey = site != null && site.key != null ? site.key : "";
            for (TvDetailHost.SourceCandidate c :
                    TvDetailHost.getCachedAggregatedSources(a, video)) {
                if (c != null
                        && c.site != null
                        && !Objects.equals(curSiteKey, c.site.key)
                        && listedSites.add(c.site.key)) {
                    altSources.add(c);
                }
            }
        }

        if (lineCount == 0
                && embyVerCount == 0
                && qCount == 0
                && vTrackMenuCount == 0
                && !canCrossSource
                && !canEpg) {
            return null;
        }

        int groupCount =
                (lineCount > 0 ? 1 : 0)
                        + (embyVerCount > 0 ? 1 : 0)
                        + ((qCount > 0 || vTrackMenuCount > 0) ? 1 : 0)
                        + (canEpg ? 1 : 0)
                        + (canCrossSource ? 1 : 0);
        boolean useHeaders = groupCount > 1;
        List<PlayerBubble.Row> rows = new ArrayList<>();
        int nextActionIdx = 0;

        // 1. 本片线路
        final int curLineIdx = controls.lineIndex();
        final int lineStart = nextActionIdx;
        if (lineCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("本片线路"));
            for (int i = 0; i < lineCount; i++) {
                boolean active = (i == curLineIdx);
                Cms.Line l = video.lines.get(i);
                String name =
                        l != null
                                ? TvSeriesScraper.cleanLineDisplayName(l.name)
                                : ("线路 " + (i + 1));
                if (name.isEmpty()) name = "线路 " + (i + 1);
                String quality = TvSeriesScraper.extractLineAndSourceQualityTag("", "", l);
                int epCnt = l != null && l.episodes != null ? l.episodes.size() : 0;
                String baseLabel = EmbyMediaSourcePicker.appendNonRedundantSpec(name, quality);
                StringBuilder label = new StringBuilder(baseLabel);
                if (epCnt > 1) label.append(" · ").append(epCnt).append("集");
                if (active) {
                    label.append("（当前）");
                } else if (EmbyMediaSourcePicker.isSameEmbyLineSwitch(curEmbyItemId, l)
                        && EmbyMediaSourcePicker.findEpisodeByEmbyItemId(l, curEmbyItemId)
                                == null) {
                    label.append("（无本集）");
                }
                rows.add(
                        PlayerBubble.Row.itemWithKey(
                                nextActionIdx++, "line:" + i, label.toString(), active, true));
            }
        }

        // 1b. 本集 Emby 多版本（当从播放历史直达或本集有额外 MediaSource 未包含在当前线路时展示）
        final int embyVerStart = nextActionIdx;
        if (embyVerCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("本集版本"));
            for (int ev = 0; ev < embyVerCount; ev++) {
                org.json.JSONObject evObj = embyVersions.optJSONObject(ev);
                String evName =
                        evObj != null
                                ? evObj.optString("name", "版本 " + (ev + 1))
                                : "版本 " + (ev + 1);
                boolean activeEv = (ev == curEmbyVerIdx);
                rows.add(
                        PlayerBubble.Row.itemWithKey(
                                nextActionIdx++,
                                "embyver:" + ev,
                                evName + (activeEv ? "（当前）" : ""),
                                activeEv,
                                true));
            }
        }

        // 2. 清晰度 / 视频轨
        final int qStart = nextActionIdx;
        int currentQualityIdx =
                resolved != null && resolved.media != null
                        ? resolved.media.optInt("_qualityIdx", 0)
                        : 0;
        if (qCount > 0 || vTrackMenuCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("清晰度 / 视频轨"));
        }
        String qPrefix = isLiveMode ? "直播源 · " : "画质 · ";
        for (int q = 0; q < qCount; q++) {
            org.json.JSONObject qObj = qualities.optJSONObject(q);
            String qName = qObj != null ? qObj.optString("name", "线路 " + (q + 1)) : "线路 " + (q + 1);
            boolean activeQ = (q == currentQualityIdx);
            rows.add(
                    PlayerBubble.Row.itemWithKey(
                            nextActionIdx++,
                            "quality:" + q,
                            qPrefix + qName + (activeQ ? "（当前）" : ""),
                            activeQ,
                            true));
        }
        final int vTrackStart = nextActionIdx;
        if (vTrackMenuCount > 0) {
            boolean anyChecked = false;
            for (String vt : videoTracks) {
                if (vt != null && vt.startsWith("✓")) {
                    anyChecked = true;
                    break;
                }
            }
            rows.add(
                    PlayerBubble.Row.itemWithKey(
                            nextActionIdx++, "vtrack:auto", "视频轨 · 自动优选画质", !anyChecked, true));
            for (int vtIdx = 0; vtIdx < videoTracks.size(); vtIdx++) {
                String vt = videoTracks.get(vtIdx);
                boolean checked = vt != null && vt.startsWith("✓");
                String clean = vt == null ? "" : vt.replaceFirst("^✓\\s*", "");
                rows.add(
                        PlayerBubble.Row.itemWithKey(
                                nextActionIdx++,
                                "vtrack:" + vtIdx,
                                "视频轨 · " + clean,
                                checked,
                                true));
            }
        }

        final int epgIndex = canEpg ? nextActionIdx : -1;
        if (canEpg) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("直播节目单"));
            rows.add(
                    PlayerBubble.Row.itemWithKey(
                            nextActionIdx++, "action:epg", "节目单与回看 (EPG)", false, true));
        }

        // 3. 同名其他片源 (原地无缝切换并续接当前进度)
        final int altStart = nextActionIdx;
        final int altCount = altSources.size();
        int scanMoreIdx = -1;
        int crossSearchIdx = -1;
        if (canCrossSource) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("同名其他片源（保持进度原地切换）"));
            for (int i = 0; i < altCount; i++) {
                TvDetailHost.SourceCandidate cand = altSources.get(i);
                String altKey =
                        "alt:"
                                + (cand != null && cand.site != null
                                        ? cand.site.key
                                        : String.valueOf(i));
                rows.add(
                        PlayerBubble.Row.itemWithKey(
                                nextActionIdx++, altKey, formatAltSourceRow(cand), false, true));
            }
            scanMoreIdx = nextActionIdx++;
            rows.add(
                    PlayerBubble.Row.itemWithKey(
                            scanMoreIdx,
                            "action:scan-more",
                            altCount == 0 ? "↻ 后台并发搜索同名片源" : "↻ 刷新 / 扫描更多同名片源",
                            false,
                            onRescanInPlace == null));
            crossSearchIdx = nextActionIdx++;
            rows.add(
                    PlayerBubble.Row.itemWithKey(
                            crossSearchIdx,
                            "action:cross-search",
                            "🔍 离开播放去全局搜索 · " + video.title,
                            false,
                            true));
        }

        int initialFocus;
        if (embyVerCount > 0 && lineCount <= 1) {
            initialFocus = embyVerStart + Math.max(0, Math.min(embyVerCount - 1, curEmbyVerIdx));
        } else if (lineCount > 0) {
            initialFocus = lineStart + Math.max(0, Math.min(lineCount - 1, curLineIdx));
        } else if (embyVerCount > 0) {
            initialFocus = embyVerStart + Math.max(0, Math.min(embyVerCount - 1, curEmbyVerIdx));
        } else if (qCount > 0) {
            initialFocus = qStart + Math.max(0, Math.min(qCount - 1, currentQualityIdx));
        } else if (vTrackMenuCount > 0) {
            initialFocus = vTrackStart;
        } else if (altCount > 0) {
            initialFocus = altStart;
        } else {
            initialFocus = 0;
        }

        if (controls.menuAnchor != null
                && TvPlayerToolbarOrder.KEY_QUALITY.equals(controls.menuAnchor.getTag())) {
            if (qCount > 0)
                initialFocus = qStart + Math.max(0, Math.min(qCount - 1, currentQualityIdx));
            else if (vTrackMenuCount > 0) initialFocus = vTrackStart;
        }
        if (focusedLabel != null && !focusedLabel.isEmpty()) {
            for (PlayerBubble.Row row : rows) {
                if (row.actionIndex >= 0 && focusedLabel.equals(row.label)) {
                    initialFocus = row.actionIndex;
                    break;
                }
            }
        }

        String statusBanner =
                buildStatusBanner(canCrossSource, altCount, scanning, finished, explicitScanning);
        String panelTitle =
                altCount > 0
                        ? "换源 / 线路 / 画质"
                        : ((lineCount > 0
                                        && (embyVerCount > 0 || qCount > 0 || vTrackMenuCount > 0))
                                ? "线路 / 画质"
                                : (embyVerCount > 0
                                        ? "版本 / 画质"
                                        : (lineCount > 0 ? "线路与换源" : "清晰度 / 片源")));
        String signature = computeMenuSignature(panelTitle, statusBanner, rows);

        final int finalVTrackMenuCount = vTrackMenuCount;
        final int finalQCount = qCount;
        final org.json.JSONArray finalQualities = qualities;
        final int finalEmbyVerCount = embyVerCount;
        final org.json.JSONArray finalEmbyVersions = embyVersions;
        final String finalCurEmbyItemId = curEmbyItemId;
        final int finalScanMoreIdx = scanMoreIdx;
        final int finalCrossSearchIdx = crossSearchIdx;
        final List<TvDetailHost.SourceCandidate> finalAltSources = altSources;

        PlayerBubble.IntAction action =
                i -> {
                    final int selection = SOURCE_SELECTION.incrementAndGet();
                    if (epgIndex >= 0 && i == epgIndex) {
                        LiveController.showEpgAndCatchupDialog(a);
                        return;
                    }
                    if (finalScanMoreIdx >= 0 && i == finalScanMoreIdx) {
                        if (onRescanInPlace != null) {
                            onRescanInPlace.run();
                        } else {
                            a.toast("正在并发匹配《" + video.title + "》同名片源…");
                            chooseLineOrSourceInternal(a, controls, null, true, "");
                        }
                        return;
                    }
                    if (finalCrossSearchIdx >= 0 && i == finalCrossSearchIdx) {
                        PlaybackControls.clearSleepTimerOnLeave();
                        a.leavePlayback();
                        a.crossSearch(Cms.searchTitle(video));
                        return;
                    }
                    if (altCount > 0 && i >= altStart && i < altStart + altCount) {
                        TvDetailHost.SourceCandidate picked = finalAltSources.get(i - altStart);
                        switchToSourceInPlace(a, controls, picked, selection);
                        return;
                    }
                    if (finalVTrackMenuCount > 0
                            && i >= vTrackStart
                            && i < vTrackStart + finalVTrackMenuCount) {
                        int vtChoice = i - vTrackStart;
                        if (a.player != null && a.prepared) {
                            a.player.selectTrack(2, vtChoice == 0 ? -1 : vtChoice - 1);
                            a.toast(vtChoice == 0 ? "已切换为自动优选画质" : "已锁定所选视频画质轨道");
                        }
                        return;
                    }
                    int qChoice = i - qStart;
                    if (qChoice >= 0 && qChoice < finalQCount && finalQualities != null) {
                        if (isLiveMode
                                && resolved.media.optBoolean("live")
                                && a.liveSession != null) {
                            LiveController.tuneLive(a, a.liveSession.index, qChoice);
                            return;
                        }
                        org.json.JSONObject qObj = finalQualities.optJSONObject(qChoice);
                        if (qObj != null) {
                            String nextUrl = qObj.optString("url", "");
                            if (!nextUrl.isEmpty()) {
                                try {
                                    resolved.media.put("_qualityIdx", qChoice);
                                } catch (Exception ignored) {
                                }
                                PlaybackController.applyCandidateHeaders(site, resolved, qObj);
                                a.resumeAt =
                                        !isLiveMode && a.prepared && a.player != null
                                                ? a.player.getCurrentPosition()
                                                : 0;
                                PlaybackControls.markSleepTimerInPlaceSwitch();
                                if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
                                    LiveController.playEmbyLiveAsync(
                                            a, site, video, resolved, nextUrl);
                                } else {
                                    resolved.url = LocalProxy.rewrite(nextUrl);
                                    a.playerPage(site, video, resolved);
                                }
                            }
                        }
                        return;
                    }
                    int evChoice = i - embyVerStart;
                    if (evChoice >= 0
                            && evChoice < finalEmbyVerCount
                            && finalEmbyVersions != null) {
                        org.json.JSONObject evObj = finalEmbyVersions.optJSONObject(evChoice);
                        if (evObj != null) {
                            String vUrl = evObj.optString("url", "").trim();
                            String vItemId = evObj.optString("itemId", "").trim();
                            String vSourceId = evObj.optString("id", "").trim();
                            if (!vUrl.isEmpty()) {
                                int resumePos = currentResumePos(a, isLiveMode, 0);
                                PlaybackControls.markSleepTimerInPlaceSwitch();
                                Object[] matchedLineEp =
                                        EmbyMediaSourcePicker.findLineAndEpisodeForMediaSource(
                                                video, vItemId, vSourceId);
                                if (matchedLineEp != null) {
                                    a.changeEpisode(
                                            site,
                                            video,
                                            (Cms.Line) matchedLineEp[0],
                                            (Cms.Episode) matchedLineEp[1],
                                            resumePos);
                                } else {
                                    Cms.Episode prevEp =
                                            a.activeEpisode != null ? a.activeEpisode : resolved;
                                    Cms.Episode nextEp = new Cms.Episode();
                                    nextEp.name =
                                            prevEp != null && prevEp.name != null
                                                    ? prevEp.name
                                                    : "";
                                    nextEp.url = vUrl;
                                    if (prevEp != null && prevEp.headers != null) {
                                        nextEp.headers.putAll(prevEp.headers);
                                    }
                                    Cms.Line targetLine = a.activeLine;
                                    if (targetLine == null
                                            && video != null
                                            && video.lines != null
                                            && !video.lines.isEmpty()) {
                                        targetLine = video.lines.get(0);
                                    }
                                    a.changeEpisode(site, video, targetLine, nextEp, resumePos);
                                }
                            }
                        }
                        return;
                    }
                    int lineIdx = i - lineStart;
                    if (lineIdx >= 0 && lineIdx < lineCount) {
                        Cms.Line line = video.lines.get(lineIdx);
                        if (line != null && line.episodes != null && !line.episodes.isEmpty()) {
                            Cms.Episode prevEp =
                                    a.activeEpisode != null ? a.activeEpisode : resolved;
                            SeriesScrapeStore.OverrideRecord ov =
                                    SeriesScrapeStore.load(
                                            a, site != null ? site.key : "", video.id, video.title);
                            Cms.Episode matched;
                            if (EmbyMediaSourcePicker.isSameEmbyLineSwitch(
                                    finalCurEmbyItemId, line)) {
                                matched =
                                        EmbyMediaSourcePicker.findEpisodeByEmbyItemId(
                                                line, finalCurEmbyItemId);
                            } else {
                                matched =
                                        matchingReadyEpisode(
                                                video.title, line, ov, a.activeLine, prevEp, ov);
                            }
                            if (matched == null) {
                                a.toast("这条线路没有当前可播剧集，已保持当前播放");
                                return;
                            }
                            String prevName =
                                    prevEp != null && prevEp.name != null ? prevEp.name.trim() : "";
                            String nextName =
                                    matched != null && matched.name != null
                                            ? matched.name.trim()
                                            : "";
                            if (!nextName.isEmpty() && !nextName.equalsIgnoreCase(prevName)) {
                                a.toast("已切至 " + line.name + " · " + nextName);
                            }
                            int resumePos = currentResumePos(a, isLiveMode, a.resumeAt);
                            PlaybackControls.markSleepTimerInPlaceSwitch();
                            a.changeEpisode(site, video, line, matched, resumePos);
                        }
                    }
                };
        return new MenuModel(
                panelTitle,
                statusBanner,
                rows,
                initialFocus,
                altCount,
                canCrossSource,
                signature,
                action);
    }

    private static String formatAltSourceRow(TvDetailHost.SourceCandidate cand) {
        if (cand == null || cand.site == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(cand.site.name);
        if (cand.qualityTag != null && !cand.qualityTag.isEmpty()) {
            sb.append(" · ").append(cand.qualityTag);
        }
        if (cand.deliveryTag != null && !cand.deliveryTag.isEmpty()) {
            sb.append(" · ").append(cand.deliveryTag);
        }
        int eps = cand.episodeCount();
        if (eps > 0) {
            sb.append(" · ").append(eps).append("集");
        } else if (cand.effectiveVideo() != null
                && cand.effectiveVideo().remarks != null
                && !cand.effectiveVideo().remarks.trim().isEmpty()) {
            sb.append(" · ").append(cand.effectiveVideo().remarks.trim());
        }
        if (cand.latencyMs > 0) {
            sb.append(" · ").append(cand.latencyMs).append("ms");
        }
        return sb.toString();
    }

    private static int currentResumePos(MainActivity a, boolean isLiveMode, int fallbackMs) {
        if (isLiveMode || a == null) return 0;
        if (a.prepared && a.player != null) {
            int pos = a.player.getCurrentPosition();
            if (pos > 0) return pos;
        }
        return Math.max(0, fallbackMs);
    }

    static void cancelPendingSelection(PlaybackControls controls) {
        if (controls.cancelSourceSelection != null) controls.cancelSourceSelection.run();
    }

    private static void switchToSourceInPlace(
            final MainActivity a,
            final PlaybackControls controls,
            final TvDetailHost.SourceCandidate picked,
            final int selection) {
        if (a == null || controls == null || picked == null || picked.site == null) return;
        cancelPendingSelection(controls);
        final MoviePlayer player = a.player;
        List<TvDetailHost.SourceCandidate> attempts = new ArrayList<>();
        attempts.add(picked);
        List<TvDetailHost.SourceCandidate> otherMatches = new ArrayList<>();
        for (TvDetailHost.SourceCandidate other :
                TvDetailHost.getCachedAggregatedSources(a, controls.video)) {
            if (other.site.key.equals(picked.site.key) && !other.key().equals(picked.key()))
                otherMatches.add(other);
        }
        Collections.sort(
                otherMatches,
                (left, right) ->
                        Boolean.compare(
                                !Cms.hasReadyLines(left.effectiveVideo()),
                                !Cms.hasReadyLines(right.effectiveVideo())));
        for (TvDetailHost.SourceCandidate other : otherMatches) {
            if (attempts.size() >= TvDetailHost.MAX_MATCHES_PER_SITE) break;
            attempts.add(other);
        }
        if (!Cms.hasReadyLines(picked.effectiveVideo())) a.toast("正在读取所选片源，当前播放继续");
        final int ticket = a.generation, session = a.playbackSessionId, epoch = a.engineEpoch;
        final TvSearchContext context = new TvSearchContext(a.config, a.privateMode, epoch);
        final int serial = a.playbackResolveSerial;
        final long account = CloudTvTvStation.of(a).generation();
        final Cms.Video fromVideo = controls.video;
        final Cms.Line fromLine = a.activeLine;
        final Cms.Episode fromEpisode =
                a.activeEpisode != null ? a.activeEpisode : controls.resolved;
        final Cms.Site fromSite = controls.site;
        final String title = fromVideo.title;
        final SeriesScrapeStore.OverrideRecord fromOv =
                fromSite == null
                        ? null
                        : SeriesScrapeStore.load(a, fromSite.key, fromVideo.id, title);
        final String preferred = a.prefs != null ? a.prefs.getString(Prefs.PREFERRED_LINE, "") : "";
        final int position = currentResumePos(a, false, a.resumeAt);
        new Object() {
            int index;

            boolean current() {
                return selection == SOURCE_SELECTION.get()
                        && ticket == a.generation
                        && session == a.playbackSessionId
                        && serial == a.playbackResolveSerial
                        && a.playbackControls == controls
                        && a.player == player
                        && a.activeLine == fromLine
                        && (a.activeEpisode != null ? a.activeEpisode : controls.resolved)
                                == fromEpisode
                        && account == CloudTvTvStation.of(a).generation()
                        && !a.isDestroyed()
                        && context.matches(a.config, a.privateMode, a.engineEpoch)
                        && !a.isFinishing()
                        && a.current != null
                        && a.current.player;
            }

            void next() {
                if (!current()) return;
                if (index == attempts.size()) {
                    a.toast("「" + picked.site.name + "」没有当前可播剧集，已保持当前播放");
                    return;
                }
                TvDetailHost.SourceCandidate c = attempts.get(index++);
                if (Cms.hasReadyLines(c.effectiveVideo())) {
                    accept(c, c.effectiveVideo());
                    return;
                }
                // The old player keeps running while we try this candidate. Retire the request
                // before moving to a sibling so even an already posted reply loses ownership.
                class Detail implements Runnable {
                    final long deadline =
                            android.os.SystemClock.elapsedRealtime()
                                    + TvHistoryResumeRecovery.DETAIL_MS;
                    java.util.concurrent.Future<?> request;
                    final Runnable cancel = () -> finish(null, true);

                    @Override
                    public void run() {
                        finish(null, false);
                    }

                    void finish(Cms.Video detail, boolean cancelled) {
                        if (controls.cancelSourceSelection != cancel) return;
                        controls.cancelSourceSelection = null;
                        a.ui.removeCallbacks(this);
                        boolean expired = android.os.SystemClock.elapsedRealtime() >= deadline;
                        if (request != null && (cancelled || expired || detail == null))
                            request.cancel(true);
                        if (cancelled || !current()) return;
                        if (detail == null || expired) next();
                        else accept(c, detail);
                    }
                }
                Detail pending = new Detail();
                controls.cancelSourceSelection = pending.cancel;
                a.ui.postDelayed(pending, TvHistoryResumeRecovery.DETAIL_MS);
                try {
                    pending.request =
                            SourceController.loadDetail(
                                    a,
                                    c.site,
                                    c.listing.id,
                                    detail -> pending.finish(detail, false),
                                    ignored -> pending.run(),
                                    false,
                                    true);
                } catch (java.util.concurrent.RejectedExecutionException rejected) {
                    pending.run();
                }
            }

            void accept(TvDetailHost.SourceCandidate c, Cms.Video detail) {
                if (!current()) return;
                if (!TvDetailHost.detailMatchesCandidate(c, detail, attempts)
                        || !TvHistoryResumeRecovery.sameWork(fromVideo, detail)
                        || !Cms.hasReadyLines(detail)) {
                    next();
                    return;
                }
                TvDetailHost.mergeListingFallback(detail, c.listing);
                SeriesScrapeStore.OverrideRecord ov =
                        SeriesScrapeStore.load(a, c.site.key, detail.id, detail.title);
                if (ov != null) TvSeriesScrapeDialog.applyOverrideToVideo(detail, ov);
                int pos = currentResumePos(a, false, position);
                TargetResolution res =
                        resolveInPlaceSourceTarget(
                                title, detail, preferred, fromLine, fromEpisode, ov, fromOv, pos);
                if (res == null) {
                    next();
                    return;
                }
                TvDetailHost.publishAggregatedSource(
                        epoch, title, fromVideo, c.withResolvedDetail(detail, 0L));
                PlaybackControls.markSleepTimerInPlaceSwitch();
                a.toast("正在切至「" + c.site.name + "」· " + res.episode.name);
                a.changeEpisode(c.site, detail, res.line, res.episode, res.resumePosMs);
            }
        }.next();
    }

    private static void warmSourcesInBackground(
            MainActivity a, PlaybackControls controls, WarmListener onResults) {
        controls.sourceWarmListener = onResults;
        if (controls.sourceWarmCoordinator != null) return;
        Cms.Video video = controls.video;
        String query = video.title.trim();
        String excludeKey = controls.site.key;
        int epoch = a.engineEpoch;
        TvSearchContext context = new TvSearchContext(a.config, a.privateMode, epoch);
        Set<String> known = new HashSet<>();
        for (TvDetailHost.SourceCandidate c : TvDetailHost.getCachedAggregatedSources(a, video))
            known.add(c.site.key);
        List<Cms.Site> remaining = new ArrayList<>();
        for (Cms.Site site : TvDetailHost.collectUserSearchableSites(a)) {
            if (!known.contains(site.key) && !controls.scannedSwitchSites.contains(site.key))
                remaining.add(site);
        }
        List<Cms.Site> ordered =
                a.tvSourceCheck.prioritizeSearch(
                        a.config,
                        a.privateMode,
                        epoch,
                        remaining,
                        a.prefs.getString(Prefs.SELECTED_SITE, ""),
                        android.os.SystemClock.elapsedRealtime());
        List<Cms.Site> sites =
                TvDetailHost.selectPreSearchSources(
                        ordered, "", excludeKey, TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES);
        if (sites.isEmpty()) {
            controls.sourceWarmListener = null;
            onResults.accept(false);
            return;
        }
        int[] pending = {sites.size()};
        boolean[] prefetched = {false};
        boolean[] refreshScheduled = {false};
        final SearchCoordinator[] owner = new SearchCoordinator[1];
        java.util.concurrent.ConcurrentHashMap<String, Long> latency =
                new java.util.concurrent.ConcurrentHashMap<>();
        owner[0] =
                new SearchCoordinator(
                        (site, keyword) -> {
                            long started = android.os.SystemClock.elapsedRealtime();
                            try {
                                return TvDetailHost.rankedSiteMatches(
                                        site,
                                        video,
                                        TvNativeCheckClient.fetchPage(a, context, site, keyword, 1)
                                                .videos);
                            } finally {
                                latency.put(
                                        site.key,
                                        1L + android.os.SystemClock.elapsedRealtime() - started);
                            }
                        },
                        (site, videos, outcome) ->
                                a.ui.post(
                                        () -> {
                                            if (a.playbackControls != controls
                                                    || controls.sourceWarmCoordinator != owner[0]
                                                    || !context.matches(
                                                            a.config, a.privateMode, a.engineEpoch)
                                                    || a.isFinishing()) {
                                                owner[0].close();
                                                if (controls.sourceWarmCoordinator == owner[0]) {
                                                    controls.sourceWarmCoordinator = null;
                                                    controls.sourceWarmListener = null;
                                                }
                                                return;
                                            }
                                            Long ms = latency.remove(site.key);
                                            a.tvSourceCheck.recordSearchTiming(
                                                    site,
                                                    outcome,
                                                    ms == null ? 0L : ms.longValue(),
                                                    android.os.SystemClock.elapsedRealtime());
                                            // A queued site can time out before it runs. Keep it
                                            // eligible for the next scan.
                                            if (outcome != SearchCoordinator.Outcome.BUSY)
                                                controls.scannedSwitchSites.add(site.key);
                                            if (outcome == SearchCoordinator.Outcome.RESULT) {
                                                for (Cms.Video match : videos) {
                                                    TvDetailHost.SourceCandidate candidate =
                                                            new TvDetailHost.SourceCandidate(
                                                                    site,
                                                                    match,
                                                                    Cms.hasReadyLines(match)
                                                                            ? match
                                                                            : null,
                                                                    Math.max(
                                                                            40,
                                                                            TvCuratedHome
                                                                                    .scoreSourceMatch(
                                                                                            video,
                                                                                            match)),
                                                                    ms == null
                                                                            ? 0L
                                                                            : ms.longValue());
                                                    TvDetailHost.publishAggregatedSource(
                                                            epoch, query, video, candidate);
                                                    if (!prefetched[0]
                                                            && !Cms.hasReadyLines(match)
                                                            && !site.isNetdiskSite()) {
                                                        prefetched[0] = true;
                                                        prefetchSwitchDetail(
                                                                a, controls, context, epoch, query,
                                                                candidate);
                                                    }
                                                }
                                                if (!refreshScheduled[0]) {
                                                    refreshScheduled[0] = true;
                                                    a.ui.postDelayed(
                                                            () -> {
                                                                if (controls.sourceWarmCoordinator
                                                                        != owner[0]) return;
                                                                refreshScheduled[0] = false;
                                                                WarmListener listener =
                                                                        controls.sourceWarmListener;
                                                                if (listener != null)
                                                                    listener.accept(true);
                                                            },
                                                            280L);
                                                }
                                            }
                                            if (--pending[0] == 0) {
                                                owner[0].close();
                                                controls.sourceWarmCoordinator = null;
                                                WarmListener listener = controls.sourceWarmListener;
                                                controls.sourceWarmListener = null;
                                                if (listener != null)
                                                    listener.accept(refreshScheduled[0]);
                                            }
                                        }),
                        TvDetailHost.INLINE_PRE_SEARCH_SITE_TIMEOUT_MS,
                        TvDetailHost.INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS,
                        8,
                        TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY);
        controls.sourceWarmCoordinator = owner[0];
        owner[0].start(sites, query);
    }

    private static void prefetchSwitchDetail(
            MainActivity a,
            PlaybackControls controls,
            TvSearchContext context,
            int epoch,
            String query,
            TvDetailHost.SourceCandidate candidate) {
        a.loadDetail(
                candidate.site,
                candidate.listing.id,
                detail -> {
                    if (a.playbackControls != controls
                            || !context.matches(a.config, a.privateMode, a.engineEpoch)
                            || !Cms.hasReadyLines(detail)
                            || !TvDetailHost.sameEdition(controls.video, detail)
                            || !TvDetailHost.detailMatchesCandidate(
                                    candidate,
                                    detail,
                                    TvDetailHost.getCachedAggregatedSources(a, controls.video)))
                        return;
                    TvDetailHost.publishAggregatedSource(
                            epoch, query, controls.video, candidate.withResolvedDetail(detail, 0L));
                },
                ignored -> {});
    }
}
