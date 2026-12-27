package com.cloud.movie;

import java.util.*;

/** Stable catalogue order for cross-group channel stepping and numeric tuning. */
final class LiveSession {
    final LiveCatalog.Source source;
    final LiveCatalog.Catalog catalog;
    final List<LiveCatalog.Channel> channels = new ArrayList<>();
    volatile LiveEpgService.Guide epgGuide;
    final java.util.concurrent.atomic.AtomicLong epgRequestToken =
            new java.util.concurrent.atomic.AtomicLong();
    int index = -1;
    int liveAttempt;

    void beginTune(int serial, LiveCatalog.Channel channel, LiveCatalog.Stream stream) {
        liveAttempt = serial;
        epgRequestToken.incrementAndGet();
        index = channels.indexOf(channel);
        currentGroupIndex = findGroupIndexForChannel(channel);
        currentGroupName = currentGroupIndex < 0 ? "" : catalog.groups.get(currentGroupIndex).name;
        currentStreamUrl = stream.url;
        currentStreamIndex = channel.streams.indexOf(stream);
    }

    String digits = "";
    String currentGroupName = "";
    int currentGroupIndex = -1;
    String currentStreamUrl = "";
    int currentStreamIndex = 0;

    LiveSession(LiveCatalog.Source selected, LiveCatalog.Catalog catalog) {
        source = selected;
        this.catalog = catalog;
        for (LiveCatalog.Group group : catalog.groups)
            for (LiveCatalog.Channel channel : group.channels)
                if (!channel.streams.isEmpty()) channels.add(channel);
    }

    int findGroupIndexForChannel(LiveCatalog.Channel target) {
        if (target == null || catalog == null || catalog.groups == null) return -1;
        for (int gi = 0; gi < catalog.groups.size(); gi++) {
            LiveCatalog.Group g = catalog.groups.get(gi);
            if (g != null && g.channels != null && g.channels.contains(target)) {
                return gi;
            }
        }
        return -1;
    }

    LiveCatalog.Channel activeChannel() {
        return index >= 0 && index < channels.size() ? channels.get(index) : null;
    }

    static LiveSession forChannel(
            LiveCatalog.Source source, LiveCatalog.Catalog catalog, LiveCatalog.Channel channel) {
        if (source == null || catalog == null || channel == null)
            throw new IllegalArgumentException("直播目录已失效");
        LiveSession session = new LiveSession(source, catalog);
        session.index = session.channels.indexOf(channel);
        if (session.index < 0) throw new IllegalArgumentException("频道不在当前直播目录中");
        return session;
    }

    int step(int direction) {
        if (channels.isEmpty()) return -1;
        if (index < 0) return direction < 0 ? channels.size() - 1 : 0;
        int n = channels.size();
        return ((index + direction) % n + n) % n;
    }

    boolean digit(int digit) {
        if (digit < 0 || digit > 9) return false;
        int max = Integer.toString(Math.max(1, channels.size())).length();
        if (digits.length() >= max) digits = "";
        digits += digit;
        return true;
    }

    int selectedNumber() {
        try {
            int n = Integer.parseInt(digits);
            return n > 0 && n <= channels.size() ? n - 1 : -1;
        } catch (Exception ignored) {
            return -1;
        }
    }

    void clear() {
        digits = "";
    }
}
