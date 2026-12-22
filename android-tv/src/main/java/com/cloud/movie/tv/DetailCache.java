package com.cloud.movie.tv;

import java.util.*;

/**
 * Memory-only detail responses; no player() resolution results. Parse a fresh model on each use.
 *
 * <p>Tracks both data provenance ({@link Source#NETWORK} vs {@link Source#DISK}) and original fetch
 * age so backfilling a disk cache entry never resets memory freshness and history resume only
 * trusts fresh in-session network responses.
 */
final class DetailCache {
    interface Clock {
        long getAsLong();
    }

    enum Source {
        NETWORK,
        DISK
    }

    static final long TTL_MS = 5 * 60 * 1000;
    static final int MAX_ENTRIES = 24, MAX_CHARS = 1024 * 1024;

    static final class Entry {
        final String raw;
        final long time;
        final int size;
        final Source source;

        Entry(String r, long t, int bytes) {
            this(r, t, bytes, Source.NETWORK);
        }

        Entry(String r, long t, int bytes, Source src) {
            raw = r;
            time = t;
            size = bytes;
            source = src == null ? Source.NETWORK : src;
        }
    }

    final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(32, .75f, true);
    final Clock clock;
    int chars;

    DetailCache() {
        this(() -> System.nanoTime() / 1000000);
    }

    DetailCache(Clock time) {
        clock = time;
    }

    private Entry getValidEntry(String key) {
        Entry e = entries.get(key);
        if (e == null) return null;
        if (clock.getAsLong() - e.time >= TTL_MS) {
            entries.remove(key);
            chars -= e.size;
            return null;
        }
        return e;
    }

    synchronized String get(String key) {
        Entry e = getValidEntry(key);
        return e == null ? null : e.raw;
    }

    synchronized String getFreshNetwork(String key) {
        Entry e = getValidEntry(key);
        if (e == null || e.source != Source.NETWORK) return null;
        return e.raw;
    }

    synchronized boolean hasFreshNetwork(String key) {
        return getFreshNetwork(key) != null;
    }

    synchronized Source getSource(String key) {
        Entry e = getValidEntry(key);
        return e == null ? null : e.source;
    }

    synchronized void put(String key, String raw) {
        putInternal(key, raw, Source.NETWORK, 0L);
    }

    /**
     * Backfills a disk-cached response without resetting its real freshness. Entries whose disk age
     * already meets or exceeds {@link #TTL_MS} are not promoted into the memory cache, and disk data
     * never overwrites an unexpired {@link Source#NETWORK} entry.
     */
    synchronized void putFromDisk(String key, String raw, long diskAgeMs) {
        if (diskAgeMs < 0L || diskAgeMs >= TTL_MS) return;
        Entry existing = getValidEntry(key);
        if (existing != null && existing.source == Source.NETWORK) return;
        putInternal(key, raw, Source.DISK, diskAgeMs);
    }

    private void putInternal(String key, String raw, Source source, long ageMs) {
        if (key == null || raw == null || (long) raw.length() + key.length() > MAX_CHARS) return;
        long safeAge = Math.max(0L, ageMs);
        if (safeAge >= TTL_MS) return;
        int size = raw.length() + key.length();
        long originTime = clock.getAsLong() - safeAge;
        Entry previous = entries.put(key, new Entry(raw, originTime, size, source));
        if (previous != null) chars -= previous.size;
        chars += size;
        Iterator<Entry> i = entries.values().iterator();
        while (entries.size() > MAX_ENTRIES || chars > MAX_CHARS) {
            chars -= i.next().size;
            i.remove();
        }
    }

    synchronized void remove(String key) {
        if (key == null) return;
        Entry removed = entries.remove(key);
        if (removed != null) chars -= removed.size;
    }

    synchronized void clear() {
        entries.clear();
        chars = 0;
    }
}
