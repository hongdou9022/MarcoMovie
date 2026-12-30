package com.cloud.movie.tv;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.json.JSONObject;

/** Live-only settings, kept separate from the published preference manifest. */
final class LiveLineMemory {
    static final String FILE = "live_state";
    private static final String REVERSE = "reverse_steps";
    private static final String AUTO_PLAY = "auto_play_last";
    static final String MERGE_SAME_NAME = "merge_same_name";
    static final String LAST_SUCCESS = "last_success_v1";
    static final int LAST_SUCCESS_VERSION = 1;

    static boolean deviceSetting(String key) {
        return REVERSE.equals(key) || AUTO_PLAY.equals(key) || MERGE_SAME_NAME.equals(key);
    }

    interface Store {
        String read(String key);

        void write(String key, String value);
    }

    /**
     * Atomic, versioned record of the last confirmed successful live playback. Stores only
     * source-scoped digests and non-secret identifiers — never raw tokens, Cookies, Authorization
     * headers, full volatile URLs, proxy temp addresses, or list indices.
     */
    static final class LastSuccessRecord {
        final int version;
        final String sourceScopeDigest;
        final String groupName;
        final String channelStableDigest;
        final String channelKey;
        final String stableChannelId;
        final String mergeKey;
        final String lineDigest;
        final String streamMetricKey;
        final boolean wasMergedMode;
        final long confirmedAtMs;

        LastSuccessRecord(
                int version,
                String sourceScopeDigest,
                String groupName,
                String channelStableDigest,
                String channelKey,
                String mergeKey,
                String lineDigest,
                String streamMetricKey,
                boolean wasMergedMode,
                long confirmedAtMs) {
            this(
                    version,
                    sourceScopeDigest,
                    groupName,
                    channelStableDigest,
                    channelKey,
                    "",
                    mergeKey,
                    lineDigest,
                    streamMetricKey,
                    wasMergedMode,
                    confirmedAtMs);
        }

        LastSuccessRecord(
                int version,
                String sourceScopeDigest,
                String groupName,
                String channelStableDigest,
                String channelKey,
                String stableChannelId,
                String mergeKey,
                String lineDigest,
                String streamMetricKey,
                boolean wasMergedMode,
                long confirmedAtMs) {
            this.version = version;
            this.sourceScopeDigest = safe(sourceScopeDigest);
            this.groupName = safe(groupName);
            this.channelStableDigest = safe(channelStableDigest);
            this.channelKey = safe(channelKey);
            this.mergeKey = safe(mergeKey);
            String cleanId = safe(stableChannelId).toLowerCase(java.util.Locale.ROOT);
            this.stableChannelId =
                    cleanId.isEmpty()
                            ? inferLegacyStableId(this.channelKey, this.mergeKey)
                            : cleanId;
            this.lineDigest = safe(lineDigest);
            this.streamMetricKey = safe(streamMetricKey);
            this.wasMergedMode = wasMergedMode;
            this.confirmedAtMs = Math.max(0L, confirmedAtMs);
        }

        private static String inferLegacyStableId(String channelKey, String mergeKey) {
            if (channelKey == null || channelKey.isEmpty()) return "";
            int pipe = channelKey.indexOf('|');
            if (pipe <= 0 || pipe >= channelKey.length() - 1) return "";
            String idPart = channelKey.substring(0, pipe).trim();
            String namePart = channelKey.substring(pipe + 1).trim();
            if (idPart.isEmpty() || namePart.isEmpty()) return "";
            if (mergeKey != null && !mergeKey.isEmpty()) {
                // If the whole channelKey itself normalizes to mergeKey (e.g. an ID-less channel
                // literally named "CCTV-1|高清" or "新闻|直播"), '|' belonged to the channel title.
                if (mergeKey.equals(channelKey)
                        || mergeKey.equals(LiveQualityPolicy.singleSourceMergeKey(channelKey))) {
                    return "";
                }
                if (mergeKey.equals(namePart)
                        || mergeKey.equals(LiveQualityPolicy.singleSourceMergeKey(namePart))) {
                    return idPart.toLowerCase(java.util.Locale.ROOT);
                }
            }
            return idPart.toLowerCase(java.util.Locale.ROOT);
        }

        boolean isValid() {
            return version == LAST_SUCCESS_VERSION
                    && !sourceScopeDigest.isEmpty()
                    && !channelStableDigest.isEmpty()
                    && !channelKey.isEmpty();
        }

        LastSuccessRecord withSourceScopeDigest(String newScopeDigest) {
            String nextScope = safe(newScopeDigest);
            if (nextScope.isEmpty() || nextScope.equals(sourceScopeDigest)) return this;
            String nextChannelDigest = channelStableDigest(nextScope, groupName, channelKey);
            return new LastSuccessRecord(
                    version,
                    nextScope,
                    groupName,
                    nextChannelDigest,
                    channelKey,
                    stableChannelId,
                    mergeKey,
                    "",
                    streamMetricKey,
                    wasMergedMode,
                    confirmedAtMs);
        }

        String toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("v", version);
                obj.put("s", sourceScopeDigest);
                obj.put("g", groupName);
                obj.put("cd", channelStableDigest);
                obj.put("ck", channelKey);
                if (!stableChannelId.isEmpty()) obj.put("cid", stableChannelId);
                obj.put("mk", mergeKey);
                obj.put("ld", lineDigest);
                obj.put("sm", streamMetricKey);
                obj.put("mm", wasMergedMode);
                obj.put("ts", confirmedAtMs);
            } catch (Exception ignored) {
            }
            return obj.toString();
        }

        static LastSuccessRecord fromJson(String raw) {
            if (raw == null || raw.trim().isEmpty()) return null;
            try {
                JSONObject obj = new JSONObject(raw.trim());
                int v = obj.optInt("v", 0);
                if (v != LAST_SUCCESS_VERSION) return null;
                LastSuccessRecord rec =
                        new LastSuccessRecord(
                                v,
                                obj.optString("s", ""),
                                obj.optString("g", ""),
                                obj.optString("cd", ""),
                                obj.optString("ck", ""),
                                obj.optString("cid", ""),
                                obj.optString("mk", ""),
                                obj.optString("ld", ""),
                                obj.optString("sm", ""),
                                obj.optBoolean("mm", false),
                                obj.optLong("ts", 0L));
                return rec.isValid() ? rec : null;
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private final Store store;

    LiveLineMemory(Store store) {
        this.store = store;
    }

    String lastChannel(String sourceKey) {
        return store.read(key("channel", sourceKey));
    }

    void rememberChannel(String sourceKey, String channelKey) {
        if (!sourceKey.isEmpty() && !channelKey.isEmpty())
            store.write(key("channel", sourceKey), channelKey);
    }

    String preferredStream(String channelKey) {
        return store.read(key("stream", channelKey));
    }

    void rememberStream(String channelKey, String metricKey) {
        if (!channelKey.isEmpty() && !metricKey.isEmpty())
            store.write(key("stream", channelKey), metricKey);
    }

    private static String scopedPreferredStreamKey(
            String sourceSelectionKey, String groupName, String channelKey) {
        return sourceScopeDigest(sourceSelectionKey)
                + "\n"
                + safe(groupName)
                + "\n"
                + safe(channelKey);
    }

    String preferredStreamDigest(String sourceSelectionKey, String groupName, String channelKey) {
        String ck = safe(channelKey);
        if (ck.isEmpty()) return "";
        String exact =
                store.read(
                        key(
                                "stream_v2",
                                scopedPreferredStreamKey(sourceSelectionKey, groupName, ck)));
        if (exact != null && !exact.trim().isEmpty()) return exact.trim();
        if (!safe(groupName).isEmpty()) {
            String fallback =
                    store.read(
                            key("stream_v2", scopedPreferredStreamKey(sourceSelectionKey, "", ck)));
            if (fallback != null && !fallback.trim().isEmpty()) return fallback.trim();
        }
        return "";
    }

    void rememberPreferredStream(
            String sourceSelectionKey, String groupName, String channelKey, String lineDigest) {
        String ck = safe(channelKey);
        String ld = safe(lineDigest);
        if (ck.isEmpty() || ld.isEmpty()) return;
        store.write(
                key("stream_v2", scopedPreferredStreamKey(sourceSelectionKey, groupName, ck)), ld);
        store.write(key("stream_v2_owned", ck), "1");
    }

    /**
     * Production manual-preference resolver used by {@link LiveController#playLive}. Resolves by
     * exact source-scoped {@link #streamLineDigest} first (preserving same-URL lines with distinct
     * Referer / headers / playerType / DRM), falling back to legacy URL-only {@link
     * #preferredStream} only when unambiguous and not superseded by a v2 scoped preference.
     */
    LiveCatalog.Stream resolvePreferredStream(
            String sourceSelectionKey,
            String groupName,
            LiveCatalog.Channel channel,
            java.util.List<LiveQualityPolicy.QualityLine> qualityLines,
            String udpxyBase) {
        if (channel == null || qualityLines == null || qualityLines.isEmpty()) return null;
        String scopeDigest = sourceScopeDigest(sourceSelectionKey);
        String chKey = channelKey(channel);
        String digest = preferredStreamDigest(sourceSelectionKey, groupName, chKey);
        boolean v2Owned = "1".equals(store.read(key("stream_v2_owned", chKey)));
        String legacy = (digest.isEmpty() && !v2Owned) ? preferredStream(chKey) : "";
        return LiveQualityPolicy.resolvePreferredStream(
                qualityLines, scopeDigest, channel.options, digest, legacy, udpxyBase);
    }

    LastSuccessRecord lastSuccessRecord() {
        return LastSuccessRecord.fromJson(store.read(LAST_SUCCESS));
    }

    void recordLastSuccess(LastSuccessRecord record) {
        if (record == null || !record.isValid()) return;
        store.write(LAST_SUCCESS, record.toJson());
    }

    void clearLastSuccess() {
        store.write(LAST_SUCCESS, "");
    }

    void migrateSourceScope(String oldSourceKey, String newSourceKey) {
        if (oldSourceKey == null
                || oldSourceKey.trim().isEmpty()
                || newSourceKey == null
                || newSourceKey.trim().isEmpty()
                || oldSourceKey.trim().equals(newSourceKey.trim())) {
            return;
        }
        LastSuccessRecord current = lastSuccessRecord();
        if (current == null) return;
        String oldDigest = sourceScopeDigest(oldSourceKey);
        if (oldDigest.equals(current.sourceScopeDigest)) {
            recordLastSuccess(current.withSourceScopeDigest(sourceScopeDigest(newSourceKey)));
        }
    }

    boolean reverseSteps() {
        return Boolean.parseBoolean(store.read(REVERSE));
    }

    void reverseSteps(boolean reversed) {
        store.write(REVERSE, Boolean.toString(reversed));
    }

    boolean autoPlayLastChannel() {
        return Boolean.parseBoolean(store.read(AUTO_PLAY));
    }

    void autoPlayLastChannel(boolean enabled) {
        store.write(AUTO_PLAY, Boolean.toString(enabled));
    }

    boolean hasMergeSameNameSetting() {
        String raw = store.read(MERGE_SAME_NAME);
        return raw != null && !raw.trim().isEmpty();
    }

    /**
     * One-time default initialization run before the first live write: fresh installs default to
     * {@code true}; upgraded users with prior live records or custom channel orders default to
     * {@code false} so their existing layout is preserved and the switch shows the actual value.
     */
    boolean initMergeSameNameDefaultIfUnset(boolean hasExistingLiveRecordsOrOrders) {
        String raw = store.read(MERGE_SAME_NAME);
        if (raw != null && !raw.trim().isEmpty()) {
            return Boolean.parseBoolean(raw.trim());
        }
        boolean initial = !hasExistingLiveRecordsOrOrders;
        store.write(MERGE_SAME_NAME, Boolean.toString(initial));
        return initial;
    }

    boolean mergeSameName() {
        String raw = store.read(MERGE_SAME_NAME);
        if (raw == null || raw.trim().isEmpty()) return true;
        return Boolean.parseBoolean(raw.trim());
    }

    void mergeSameName(boolean enabled) {
        store.write(MERGE_SAME_NAME, Boolean.toString(enabled));
    }

    static String sourceScopeDigest(String sourceSelectionKey) {
        String clean = safe(sourceSelectionKey);
        if (clean.isEmpty()) return "";
        return LiveQualityPolicy.sha256Hex("src:" + clean);
    }

    static String channelStableDigest(
            String sourceScopeDigest, String groupName, String channelKey) {
        String s = safe(sourceScopeDigest);
        String ck = safe(channelKey);
        if (s.isEmpty() || ck.isEmpty()) return "";
        return LiveQualityPolicy.sha256Hex("ch:" + s + "\n" + safe(groupName) + "\n" + ck);
    }

    /**
     * Source-scoped non-secret line digest combining stable URL metric key, normalized header
     * signature, effective playerType, DRM/MIME marker, and web-compatible flag. Survives volatile
     * query token rotation while distinguishing same-URL streams with different headers or options.
     */
    static String streamLineDigest(
            String sourceScopeDigest, LiveCatalog.Stream stream, String udpxyBase) {
        return LiveQualityPolicy.streamLineDigest(sourceScopeDigest, stream, null, udpxyBase);
    }

    static String streamLineDigest(
            String sourceScopeDigest,
            LiveCatalog.Stream stream,
            Map<String, String> fallbackChannelOptions,
            String udpxyBase) {
        return LiveQualityPolicy.streamLineDigest(
                sourceScopeDigest, stream, fallbackChannelOptions, udpxyBase);
    }

    static LastSuccessRecord buildRecord(
            String sourceSelectionKey,
            String groupName,
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream,
            String udpxyBase,
            boolean mergedMode,
            long nowMs) {
        if (channel == null
                || stream == null
                || stream.url == null
                || stream.url.trim().isEmpty()) {
            return null;
        }
        String scopeDigest = sourceScopeDigest(sourceSelectionKey);
        String chKey = channelKey(channel);
        if (scopeDigest.isEmpty() || chKey.isEmpty()) return null;
        String cleanGroup = safe(groupName);
        String chDigest = channelStableDigest(scopeDigest, cleanGroup, chKey);
        String stableId = LiveQualityPolicy.extractStableChannelIdForMerge(channel);
        String mKey =
                channel.mergeKey != null && !channel.mergeKey.trim().isEmpty()
                        ? channel.mergeKey.trim()
                        : LiveQualityPolicy.singleSourceMergeKey(channel.name);
        String effective = LiveQualityPolicy.rewriteMulticastUrl(stream.url.trim(), udpxyBase);
        String smKey = LiveQualityPolicy.metricKey(effective);
        String lnDigest = streamLineDigest(scopeDigest, stream, channel.options, udpxyBase);
        return new LastSuccessRecord(
                LAST_SUCCESS_VERSION,
                scopeDigest,
                cleanGroup,
                chDigest,
                chKey,
                stableId,
                mKey,
                lnDigest,
                smKey,
                mergedMode,
                nowMs);
    }

    static String channelKey(LiveCatalog.Channel channel) {
        if (channel == null) return "";
        String name = LiveSession.channelOrderBaseKey(channel);
        String id = channel.id == null ? "" : channel.id.trim();
        return id.isEmpty() ? name : id + "|" + name;
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static String key(String prefix, String value) {
        return prefix + "." + UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }
}
