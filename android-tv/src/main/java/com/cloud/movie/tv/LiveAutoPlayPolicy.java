package com.cloud.movie.tv;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Pure-Java state machine and target resolution policy for "Click Live -> Auto-play last
 * confirmed successful channel". Enforces:
 *
 * <ul>
 *   <li>Consume-once explicit user click intent (never captured permanently in back-stack lambdas).
 *   <li>Confirmed-success-only recording gated by generation, playback session, attempt ID,
 *       non-catchup, and non-privacy mode.
 *   <li>Target source and unique channel resolution BEFORE binding the full channel list, honoring
 *       disabled/deleted sources, hidden groups, privacy mode, and merge-mode switches.
 *   <li>Never guessing channel 1 or an ambiguous/hidden channel on failure.
 * </ul>
 */
final class LiveAutoPlayPolicy {
    private LiveAutoPlayPolicy() {}

    /**
     * One-shot consumable intent generated ONLY by an explicit user click on "直播" / "电视直播".
     * Invalidated immediately on back, user interaction, source switch, settings rebuild, or
     * generation change.
     */
    static final class AutoPlayIntent {
        final long nonce;
        final int generation;
        private boolean consumed;
        private boolean invalidated;

        AutoPlayIntent(long nonce, int generation) {
            this.nonce = nonce;
            this.generation = generation;
        }

        synchronized boolean isActive(int currentGeneration) {
            return !consumed && !invalidated && generation == currentGeneration;
        }

        synchronized boolean consume(int currentGeneration) {
            if (consumed || invalidated || generation != currentGeneration) return false;
            consumed = true;
            return true;
        }

        synchronized void invalidate() {
            invalidated = true;
        }

        synchronized boolean isConsumed() {
            return consumed;
        }

        synchronized boolean isInvalidated() {
            return invalidated;
        }
    }

    /**
     * Single-shot, generation+attempt guarded recovery handle for pre-player async auto-play
     * launches (WebView sniffing, Emby live resolution, or synchronous rejection). Guarantees that
     * terminal pre-player failure restores the actionable channel list and focus exactly once
     * without leaving the loading overlay stuck or looping.
     */
    static final class PrePlayerRecovery {
        final int generation;
        final int attemptId;
        private final Runnable restoreListAction;
        private boolean consumed;
        private boolean cancelled;

        PrePlayerRecovery(int generation, int attemptId, Runnable restoreListAction) {
            this.generation = generation;
            this.attemptId = attemptId;
            this.restoreListAction = restoreListAction;
        }

        synchronized boolean trigger(int currentGeneration, int currentAttemptId) {
            if (consumed || cancelled) return false;
            if (currentGeneration != generation) return false;
            if (attemptId > 0 && currentAttemptId > 0 && currentAttemptId != attemptId) {
                return false;
            }
            consumed = true;
            if (restoreListAction != null) restoreListAction.run();
            return true;
        }

        synchronized void cancel() {
            cancelled = true;
        }

        synchronized boolean isConsumed() {
            return consumed;
        }

        synchronized boolean isCancelled() {
            return cancelled;
        }
    }

    static final class ResolvedTarget {
        final LiveCatalog.Source source;
        final int sourceIndex;
        final int groupIndex;
        final String groupName;
        final LiveCatalog.Channel channel;
        final String channelOrderKey;
        final LiveCatalog.Stream stream;
        final int streamIndex;

        ResolvedTarget(
                LiveCatalog.Source source,
                int sourceIndex,
                int groupIndex,
                String groupName,
                LiveCatalog.Channel channel,
                String channelOrderKey,
                LiveCatalog.Stream stream,
                int streamIndex) {
            this.source = source;
            this.sourceIndex = sourceIndex;
            this.groupIndex = groupIndex;
            this.groupName = groupName == null ? "" : groupName;
            this.channel = channel;
            this.channelOrderKey = channelOrderKey == null ? "" : channelOrderKey;
            this.stream = stream;
            this.streamIndex = streamIndex;
        }
    }

    /**
     * Resolves the exact target source index from {@code availableSources} before rendering the
     * channel list. Returns {@code -1} when auto-play is disabled, privacy mode is active, no
     * confirmed record exists, or the recorded source is deleted, disabled, or ambiguous.
     */
    static int resolveTargetSourceIndex(
            List<LiveCatalog.Source> availableSources,
            LiveLineMemory.LastSuccessRecord record,
            boolean autoPlayEnabled,
            boolean privateMode) {
        if (!autoPlayEnabled
                || privateMode
                || record == null
                || !record.isValid()
                || availableSources == null
                || availableSources.isEmpty()) {
            return -1;
        }
        int matched = -1;
        for (int i = 0; i < availableSources.size(); i++) {
            LiveCatalog.Source src = availableSources.get(i);
            if (src == null) continue;
            if (matchesSource(src, record)) {
                if (matched >= 0) {
                    // Ambiguous duplicate source key -> refuse to guess
                    return -1;
                }
                matched = i;
            }
        }
        return matched;
    }

    static boolean matchesSource(
            LiveCatalog.Source source, LiveLineMemory.LastSuccessRecord record) {
        if (record == null || source == null) return false;
        return record.sourceScopeDigest.equals(
                        LiveLineMemory.sourceScopeDigest(source.playbackKey()))
                || (source.subscription == null
                        && !source.selectionKey().equals(source.legacySelectionKey())
                        && record.sourceScopeDigest.equals(
                                LiveLineMemory.sourceScopeDigest(source.legacySelectionKey())));
    }

    /**
     * Resolves the unique playable channel and best matching stream inside {@code session} for
     * {@code record}. Respects {@code blockedGroups} (never auto-plays a hidden group's channel),
     * refuses ambiguous matches, and prefers the exact last-succeeded stream when still available.
     */
    static ResolvedTarget resolveTargetChannel(
            LiveCatalog.Source source,
            int sourceIndex,
            LiveSession session,
            Set<String> blockedGroups,
            LiveLineMemory.LastSuccessRecord record,
            String udpxyBase,
            LiveQualityPolicy.UrlRewriter rewriter) {
        if (source == null
                || session == null
                || session.displayGroups == null
                || session.displayGroups.isEmpty()
                || record == null
                || !record.isValid()) {
            return null;
        }
        Set<String> blocked = blockedGroups == null ? Collections.emptySet() : blockedGroups;
        if (!record.groupName.isEmpty() && blocked.contains(record.groupName)) {
            return null;
        }

        final boolean mergedCatalog = session.catalog != null && session.catalog.mergedSingleSource;

        // 1. Search the recorded group first (excluding synthetic Favorites/Search groups)
        if (!record.groupName.isEmpty()) {
            for (int gIdx = 0; gIdx < session.displayGroups.size(); gIdx++) {
                LiveCatalog.Group g = session.displayGroups.get(gIdx);
                if (g == null
                        || !record.groupName.equals(g.name)
                        || LiveSession.FAVORITES_GROUP_NAME.equals(g.name)
                        || LiveSession.SEARCH_GROUP_NAME.equals(g.name)) {
                    continue;
                }
                GroupMatch match =
                        matchInGroup(
                                source,
                                sourceIndex,
                                gIdx,
                                g,
                                record,
                                udpxyBase,
                                rewriter,
                                mergedCatalog,
                                false);
                if (match.outcome == MatchOutcome.UNIQUE) return match.target;
                if (match.outcome == MatchOutcome.AMBIGUOUS) return null;
                break;
            }
        }

        // 2. Cross-group fallback when the recorded group disappeared or channel moved across
        //    groups: evaluate ALL visible non-synthetic groups uniformly, explicitly distinguishing
        //    NONE, UNIQUE, and AMBIGUOUS so an ambiguous multi-row match in group B NEVER gets
        //    silently skipped in favor of a single match in group C regardless of group ordering.
        ResolvedTarget uniqueFallback = null;
        for (int gIdx = 0; gIdx < session.displayGroups.size(); gIdx++) {
            LiveCatalog.Group g = session.displayGroups.get(gIdx);
            if (g == null
                    || LiveSession.FAVORITES_GROUP_NAME.equals(g.name)
                    || LiveSession.SEARCH_GROUP_NAME.equals(g.name)
                    || (!record.groupName.isEmpty() && record.groupName.equals(g.name))) {
                continue;
            }
            GroupMatch match =
                    matchInGroup(
                            source,
                            sourceIndex,
                            gIdx,
                            g,
                            record,
                            udpxyBase,
                            rewriter,
                            mergedCatalog,
                            true);
            if (match.outcome == MatchOutcome.AMBIGUOUS) {
                return null;
            }
            if (match.outcome == MatchOutcome.UNIQUE) {
                if (uniqueFallback != null) return null; // Ambiguous across groups -> refuse
                uniqueFallback = match.target;
            }
        }
        return uniqueFallback;
    }

    private enum MatchOutcome {
        NONE,
        UNIQUE,
        AMBIGUOUS
    }

    private static final class GroupMatch {
        static final GroupMatch NONE = new GroupMatch(MatchOutcome.NONE, null);
        static final GroupMatch AMBIGUOUS = new GroupMatch(MatchOutcome.AMBIGUOUS, null);
        final MatchOutcome outcome;
        final ResolvedTarget target;

        private GroupMatch(MatchOutcome outcome, ResolvedTarget target) {
            this.outcome = outcome;
            this.target = target;
        }

        static GroupMatch unique(ResolvedTarget target) {
            return target == null ? NONE : new GroupMatch(MatchOutcome.UNIQUE, target);
        }
    }

    private static boolean hasFastStableIdConflict(
            LiveCatalog.Channel ch, LiveLineMemory.LastSuccessRecord record) {
        if (ch == null || record == null) return true;
        String recId = record.stableChannelId;
        if (recId.isEmpty()) return false;
        String curId = LiveQualityPolicy.extractStableChannelIdForMerge(ch);
        if (!curId.isEmpty()) {
            return !recId.equals(curId);
        }
        if (!ch.mergedRawIds.isEmpty()) {
            for (String rawId : ch.mergedRawIds) {
                if (rawId != null
                        && recId.equals(rawId.trim().toLowerCase(java.util.Locale.ROOT))) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean candidateMatchesStableId(
            LiveCatalog.Channel ch, LiveLineMemory.LastSuccessRecord record) {
        if (ch == null || record == null || record.stableChannelId.isEmpty()) return false;
        String recId = record.stableChannelId;
        String curId = LiveQualityPolicy.extractStableChannelIdForMerge(ch);
        if (!curId.isEmpty()) {
            return recId.equals(curId);
        }
        for (String rawId : ch.mergedRawIds) {
            if (rawId != null && recId.equals(rawId.trim().toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static String effectiveMergeKey(LiveCatalog.Channel ch) {
        if (ch == null) return "";
        if (ch.mergeKey != null && !ch.mergeKey.isEmpty()) return ch.mergeKey;
        return LiveQualityPolicy.singleSourceMergeKey(ch.name);
    }

    private static GroupMatch matchInGroup(
            LiveCatalog.Source source,
            int sourceIndex,
            int gIdx,
            LiveCatalog.Group group,
            LiveLineMemory.LastSuccessRecord record,
            String udpxyBase,
            LiveQualityPolicy.UrlRewriter rewriter,
            boolean mergedCatalog,
            boolean crossGroupStrict) {
        if (group == null || group.channels == null || group.channels.isEmpty()) {
            return GroupMatch.NONE;
        }

        // Cheap pre-filter pass: screen candidates by stableChannelId, channelKey, and precomputed
        // mergeKey BEFORE computing any SHA-256 line digests or group order keys. Eliminates
        // O(N) digest work on unrelated channels when a group disappeared.
        List<Integer> preFiltered = null;
        List<Integer> exactKeyPre = null;
        List<Integer> mergeKeyPre = null;
        final boolean hasRecId = !record.stableChannelId.isEmpty();
        final boolean hasMergeKey = !record.mergeKey.isEmpty();
        for (int i = 0; i < group.channels.size(); i++) {
            LiveCatalog.Channel ch = group.channels.get(i);
            if (ch == null || hasFastStableIdConflict(ch, record)) continue;
            if (crossGroupStrict && hasRecId && !candidateMatchesStableId(ch, record)) continue;
            boolean keyMatch = record.channelKey.equals(LiveLineMemory.channelKey(ch));
            boolean mergeMatch = false;
            if (hasMergeKey) {
                String mk = effectiveMergeKey(ch);
                mergeMatch = !mk.isEmpty() && record.mergeKey.equals(mk);
            }
            if (!keyMatch && !mergeMatch) continue;
            if (preFiltered == null) preFiltered = new ArrayList<>(2);
            preFiltered.add(i);
            if (keyMatch) {
                if (exactKeyPre == null) exactKeyPre = new ArrayList<>(2);
                exactKeyPre.add(i);
            }
            if (mergeMatch) {
                if (mergeKeyPre == null) mergeKeyPre = new ArrayList<>(2);
                mergeKeyPre.add(i);
            }
        }
        if (preFiltered == null) return GroupMatch.NONE;

        // Without a recorded stableChannelId (whether merge was ON or OFF), auto-play MUST verify
        // full stream continuity (preserving volatile token rotation while refusing unverified
        // URL/ID replacements such as an ID-less channel replaced by a new stable ID + new URL).
        final boolean requiresStreamContinuity = !hasRecId;

        // Pass 0: Exact lineDigest match on pre-filtered candidates (survives merge ON <-> OFF
        // where succeeded line lives on an alias row), strictly rejecting stableChannelId
        // conflicts.
        if (!record.lineDigest.isEmpty()) {
            List<Integer> exactLineHits = new ArrayList<>(2);
            for (int i : preFiltered) {
                LiveCatalog.Channel ch = group.channels.get(i);
                if (matchesExactLineDigest(ch, record, udpxyBase)) {
                    exactLineHits.add(i);
                }
            }
            if (exactLineHits.size() == 1) {
                return pickUniqueOrDisambiguateByStream(
                        source,
                        sourceIndex,
                        gIdx,
                        group,
                        exactLineHits,
                        record,
                        udpxyBase,
                        rewriter);
            }
            if (exactLineHits.size() > 1) return GroupMatch.AMBIGUOUS;
        }

        // Pass A: Exact channelKey match (id|name or name). Require full stream continuity whenever
        // stable ID is absent or dropped so unrelated same-name replacements never misplay.
        if (exactKeyPre != null) {
            List<Integer> exactHits = new ArrayList<>(exactKeyPre.size());
            for (int i : exactKeyPre) {
                LiveCatalog.Channel ch = group.channels.get(i);
                boolean droppedStableId = hasRecId && !candidateMatchesStableId(ch, record);
                boolean needsStream = droppedStableId || requiresStreamContinuity;
                if (needsStream && !matchesRecordedStream(ch, record, udpxyBase)) continue;
                exactHits.add(i);
            }
            GroupMatch match =
                    pickUniqueOrDisambiguateByStream(
                            source,
                            sourceIndex,
                            gIdx,
                            group,
                            exactHits,
                            record,
                            udpxyBase,
                            rewriter);
            if (match.outcome != MatchOutcome.NONE) return match;
        }

        // Pass B: Survive merge ON <-> OFF via mergeKey (rejecting stableChannelId conflicts and
        // requiring stream continuity whenever identity cannot be proven solely by stable ID).
        if (mergeKeyPre != null) {
            List<Integer> mergeHits = new ArrayList<>(mergeKeyPre.size());
            for (int i : mergeKeyPre) {
                LiveCatalog.Channel ch = group.channels.get(i);
                boolean droppedStableId = hasRecId && !candidateMatchesStableId(ch, record);
                boolean needsStream =
                        droppedStableId || requiresStreamContinuity || ch.hasIdConflict;
                if (needsStream && !matchesRecordedStream(ch, record, udpxyBase)) continue;
                mergeHits.add(i);
            }
            return pickUniqueOrDisambiguateByStream(
                    source, sourceIndex, gIdx, group, mergeHits, record, udpxyBase, rewriter);
        }
        return GroupMatch.NONE;
    }

    private static GroupMatch pickUniqueOrDisambiguateByStream(
            LiveCatalog.Source source,
            int sourceIndex,
            int gIdx,
            LiveCatalog.Group group,
            List<Integer> candidates,
            LiveLineMemory.LastSuccessRecord record,
            String udpxyBase,
            LiveQualityPolicy.UrlRewriter rewriter) {
        if (candidates.isEmpty()) return GroupMatch.NONE;
        int pickedIdx = -1;
        if (candidates.size() == 1) {
            pickedIdx = candidates.get(0);
        } else {
            // Multiple candidates: accept ONLY if exactly one contains the previously succeeded
            // stream; otherwise explicitly report AMBIGUOUS so outer cross-group search stops!
            for (int idx : candidates) {
                if (matchesRecordedStream(group.channels.get(idx), record, udpxyBase)) {
                    if (pickedIdx >= 0) return GroupMatch.AMBIGUOUS;
                    pickedIdx = idx;
                }
            }
            if (pickedIdx < 0) return GroupMatch.AMBIGUOUS;
        }
        LiveCatalog.Channel ch = group.channels.get(pickedIdx);
        List<LiveQualityPolicy.QualityLine> playable =
                LiveQualityPolicy.selectableLines(ch.streams, udpxyBase, rewriter);
        if (playable.isEmpty()) return GroupMatch.NONE;
        LiveCatalog.Stream chosenStream = selectPreferredStream(ch, playable, record, udpxyBase);
        if (chosenStream == null) return GroupMatch.NONE;
        int streamIdx = ch.streams.indexOf(chosenStream);
        if (streamIdx < 0) return GroupMatch.NONE;
        List<String> orderKeys = LiveSession.assignGroupChannelKeys(group.channels);
        String orderKey = pickedIdx < orderKeys.size() ? orderKeys.get(pickedIdx) : "";
        return GroupMatch.unique(
                new ResolvedTarget(
                        source,
                        sourceIndex,
                        gIdx,
                        group.name,
                        ch,
                        orderKey,
                        chosenStream,
                        streamIdx));
    }

    private static boolean matchesExactLineDigest(
            LiveCatalog.Channel ch, LiveLineMemory.LastSuccessRecord record, String udpxyBase) {
        if (ch == null || ch.streams == null || record == null || record.lineDigest.isEmpty()) {
            return false;
        }
        for (LiveCatalog.Stream s : ch.streams) {
            if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
            if (record.lineDigest.equals(
                    LiveLineMemory.streamLineDigest(
                            record.sourceScopeDigest, s, ch.options, udpxyBase))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesRecordedStream(
            LiveCatalog.Channel ch, LiveLineMemory.LastSuccessRecord record, String udpxyBase) {
        if (ch == null || ch.streams == null || record == null) return false;
        // When a full lineDigest (which already strips volatile query tokens while preserving
        // Referer/headers/playerType/DRM/MIME) was recorded, NEVER relax a digest mismatch down
        // to URL-only streamMetricKey.
        if (!record.lineDigest.isEmpty()) {
            return matchesExactLineDigest(ch, record, udpxyBase);
        }
        if (!record.streamMetricKey.isEmpty()) {
            for (LiveCatalog.Stream s : ch.streams) {
                if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
                String eff = LiveQualityPolicy.rewriteMulticastUrl(s.url.trim(), udpxyBase);
                if (record.streamMetricKey.equals(LiveQualityPolicy.metricKey(eff))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static LiveCatalog.Stream selectPreferredStream(
            LiveCatalog.Channel ch,
            List<LiveQualityPolicy.QualityLine> playable,
            LiveLineMemory.LastSuccessRecord record,
            String udpxyBase) {
        LiveCatalog.Stream preferred =
                LiveQualityPolicy.resolvePreferredStream(
                        playable,
                        record.sourceScopeDigest,
                        ch == null ? null : ch.options,
                        record.lineDigest,
                        record.lineDigest.isEmpty() ? record.streamMetricKey : "",
                        udpxyBase);
        if (preferred != null) return preferred;
        // 3. Fallback to highest-ranked playable direct (or compatible) line of the same channel
        return playable.get(0).stream;
    }

    /**
     * Resolves a legacy {@link LiveLineMemory#lastChannel} key to a list focus location (group name
     * + channel order key) when no confirmed {@code last_success_v1} record matched. Used solely to
     * position channel-list focus after upgrading from pre-{@code last_success_v1} versions or
     * across merge-mode transitions; NEVER triggers automatic playback.
     *
     * @return {@code String[]{groupName, channelOrderKey}}, or {@code null} if not uniquely found.
     */
    static String[] resolveLegacyListChannel(LiveSession session, String legacyLastChannelKey) {
        if (session == null
                || session.displayGroups == null
                || legacyLastChannelKey == null
                || legacyLastChannelKey.trim().isEmpty()) {
            return null;
        }
        String key = legacyLastChannelKey.trim();
        // Pass 1: exact LiveLineMemory.channelKey(ch) match (preserves pre-upgrade behavior).
        for (LiveCatalog.Group group : session.displayGroups) {
            if (group == null
                    || group.channels == null
                    || LiveSession.FAVORITES_GROUP_NAME.equals(group.name)
                    || LiveSession.SEARCH_GROUP_NAME.equals(group.name)) {
                continue;
            }
            for (int pos = 0; pos < group.channels.size(); pos++) {
                LiveCatalog.Channel ch = group.channels.get(pos);
                if (ch != null && key.equals(LiveLineMemory.channelKey(ch))) {
                    return new String[] {
                        group.name == null ? "" : group.name,
                        LivePreferences.channelOrderKeyAt(group.channels, pos)
                    };
                }
            }
        }
        // Pass 2: upgrade/merge-transition fallback via normalized mergeKey, rejecting stable ID
        // conflicts and refusing ambiguous matches.
        String legacyId = "";
        String legacyName = key;
        int pipe = key.indexOf('|');
        if (pipe > 0 && pipe < key.length() - 1) {
            legacyId = key.substring(0, pipe).trim().toLowerCase(java.util.Locale.ROOT);
            legacyName = key.substring(pipe + 1).trim();
        }
        String legacyMergeKey = LiveQualityPolicy.singleSourceMergeKey(legacyName);
        if (legacyMergeKey.isEmpty()) return null;
        String[] uniqueHit = null;
        for (LiveCatalog.Group group : session.displayGroups) {
            if (group == null
                    || group.channels == null
                    || LiveSession.FAVORITES_GROUP_NAME.equals(group.name)
                    || LiveSession.SEARCH_GROUP_NAME.equals(group.name)) {
                continue;
            }
            for (int pos = 0; pos < group.channels.size(); pos++) {
                LiveCatalog.Channel ch = group.channels.get(pos);
                if (ch == null) continue;
                if (!legacyId.isEmpty()) {
                    String curId = LiveQualityPolicy.extractStableChannelIdForMerge(ch);
                    if (!curId.isEmpty() && !legacyId.equals(curId)) continue;
                    if (curId.isEmpty() && !ch.mergedRawIds.isEmpty()) {
                        boolean idFound = false;
                        for (String rawId : ch.mergedRawIds) {
                            if (rawId != null
                                    && legacyId.equals(
                                            rawId.trim().toLowerCase(java.util.Locale.ROOT))) {
                                idFound = true;
                                break;
                            }
                        }
                        if (!idFound) continue;
                    }
                }
                if (legacyMergeKey.equals(effectiveMergeKey(ch))) {
                    if (uniqueHit != null) return null; // ambiguous -> refuse to guess
                    uniqueHit =
                            new String[] {
                                group.name == null ? "" : group.name,
                                LivePreferences.channelOrderKeyAt(group.channels, pos)
                            };
                }
            }
        }
        return uniqueHit;
    }

    /**
     * Pure gate determining whether a live playback callback may persist the confirmed-success
     * record. Rejects catchup replays, previews, privacy mode, unconfirmed output, stale
     * generations, stale playback sessions, and superseded tune attempts.
     */
    static boolean canCommitPlaybackSuccess(
            boolean isLiveSite,
            boolean isLiveMedia,
            boolean isCatchupReplay,
            boolean isPreview,
            boolean privateMode,
            boolean outputShouldRecord,
            int currentGeneration,
            int expectedGeneration,
            int currentPlaybackSessionId,
            int expectedPlaybackSessionId,
            boolean sessionMatches,
            int currentAttemptId,
            int expectedAttemptId) {
        return isLiveSite
                && isLiveMedia
                && !isCatchupReplay
                && !isPreview
                && !privateMode
                && outputShouldRecord
                && currentGeneration == expectedGeneration
                && currentPlaybackSessionId == expectedPlaybackSessionId
                && sessionMatches
                && expectedAttemptId > 0
                && currentAttemptId == expectedAttemptId;
    }
}
