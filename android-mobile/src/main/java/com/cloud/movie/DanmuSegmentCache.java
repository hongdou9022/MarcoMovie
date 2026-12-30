// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import com.cloud.movie.DanmuProvider.BlockFilter;
import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.DanmuProvider.EpisodeSession;
import com.cloud.movie.DanmuProvider.HttpStatusException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Windowed 30-second danmu cache with signed effective-clock snapshots, 3-window LRU pinning
 * ({@code {w-1, w, w+1}}), 60% prefetch, HTTP 410 singleflight epoch refresh, and 180ms seek-storm
 * debounce/cancellation. Also hosts the pure-Java collision-free {@link LayoutEngine} and TV {@link
 * FramePacingMonitor} shared with {@link DanmakuView}.
 */
public final class DanmuSegmentCache implements AutoCloseable {

    public static final int WINDOW_DURATION_MS = 30000;
    public static final int MAX_COMMENT_LIFETIME_MS = 12000;
    public static final int PREFETCH_OFFSET_MS = 18000; // 60% of 30s
    public static final int MAX_CACHED_WINDOWS = 24;
    public static final int MAX_WINDOW_ITEMS = 1500;
    public static final int MAX_TOTAL_ITEMS = 18000;
    public static final int MAX_SESSION_410_REFRESHES = 3;
    public static final long SEEK_DEBOUNCE_MS = 180L;
    private static final long BACKWARD_TOLERANCE_MS = 100L;

    public interface Listener {
        void onWindowReady(int windowIndex, int count);

        void onSessionReady(boolean segmented);

        void onError(String message);
    }

    private static final class RefreshFlight {
        final int fromEpoch;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile EpisodeSession newSession;
        volatile boolean succeeded;

        RefreshFlight(int fromEpoch) {
            this.fromEpoch = fromEpoch;
        }
    }

    private static final class WindowEntry {
        final List<DanmuItem> rawItems;
        List<DanmuItem> filteredItems;

        WindowEntry(List<DanmuItem> rawItems, List<DanmuItem> filteredItems) {
            this.rawItems = rawItems;
            this.filteredItems = filteredItems;
        }
    }

    private final DanmuProvider provider;
    private final boolean parallelWindows;
    private final long seekDebounceMs;
    private final ExecutorService workerPool;
    private final ScheduledExecutorService scheduler;
    private final Object lock = new Object();
    // One-based positions in this frame's visible w-1 prefix. No row references
    // survive the snapshot. A window has at most 1,500 items.
    private static final int PREFIX_CAPACITY = Integer.highestOneBit(2 * MAX_WINDOW_ITEMS - 1) << 1;
    private final short[] prefixSlots = new short[PREFIX_CAPACITY];

    // Access-order LRU map of windowIndex -> raw + pre-filtered DanmuItem lists
    private final LinkedHashMap<Integer, WindowEntry> windowCache =
            new LinkedHashMap<>(32, 0.75f, true);
    private final Map<Integer, CancellationToken> inFlightWindows = new HashMap<>();
    private final Set<Integer> retried410Windows = new HashSet<>();
    private final LinkedHashMap<Integer, Long> retryAfterNanos = new LinkedHashMap<>();
    private final AtomicInteger activeTasks = new AtomicInteger(0);

    private String boundEpisodeId = "";
    private EpisodeSession activeSession;
    private CancellationToken openSessionToken;
    private boolean openSessionInFlight;
    private boolean deferredOpen;
    private int visibleTypes = 7;
    private int pendingWindowAfterOpen = -1;
    private int backfillForWindow = -1;
    private int activePrefetchWindow = -1;
    private int bindGeneration = 0;
    private int sessionEpoch = 0;
    private int session410RefreshCount = 0;
    private RefreshFlight activeRefreshFlight;

    private long timeOffsetMs = 0L;
    private long commentLifetimeMs = MAX_COMMENT_LIFETIME_MS;
    private int currentPinnedWindow = 0;
    private int totalCachedItems = 0;
    private boolean seeking = false;
    private long seekSequence = 0L;
    private ScheduledFuture<?> pendingSeekFuture;
    private BlockFilter blockFilter = BlockFilter.EMPTY;
    private int filterGeneration = 0;
    private int fastWindowIndex = -1;
    private List<DanmuItem> fastPrevFiltered;
    private List<DanmuItem> fastCurrFiltered;
    private boolean fastCurrCached = false;
    private boolean fastNextCached = false;
    private Listener listener;
    private WindowListener windowListener;
    private WindowSample sample;
    private boolean playingWindow;
    private boolean closed = false;

    public DanmuSegmentCache(DanmuProvider provider) {
        this(provider, SEEK_DEBOUNCE_MS);
    }

    public DanmuSegmentCache(DanmuProvider provider, long seekDebounceMs) {
        if (provider == null) throw new IllegalArgumentException("provider required");
        this.provider = provider;
        this.parallelWindows = provider.supportsParallelWindows();
        this.seekDebounceMs = Math.max(0L, seekDebounceMs);
        this.workerPool = Executors.newFixedThreadPool(3);
        this.scheduler = Executors.newSingleThreadScheduledExecutor();
    }

    public static long computeEffectiveMs(long rawPositionMs, long offsetMs) {
        return rawPositionMs + offsetMs;
    }

    public static int computeFetchWindowIndex(long effectiveMs) {
        if (effectiveMs < 0L) return 0;
        return (int) (effectiveMs / WINDOW_DURATION_MS);
    }

    /** Retain the tail that can still be visible at the selected scroll speed. */
    public void setCommentLifetimeMs(long durationMs) {
        synchronized (lock) {
            long next =
                    Math.max(
                            LayoutEngine.PINNED_DURATION_MS,
                            Math.min(WINDOW_DURATION_MS, durationMs));
            if (commentLifetimeMs != next) {
                commentLifetimeMs = next;
                backfillForWindow = -1;
            }
        }
    }

    public void setListener(Listener listener) {
        synchronized (lock) {
            this.listener = listener;
        }
    }

    // The automatic built-in selector is optional. Never signal simply because a
    // neighbouring slice loaded. The listener only enqueues work on the UI thread.
    interface WindowListener {
        void current(WindowSample window);
    }

    static final class WindowSample {
        final int index, types, count;
        final BlockFilter filter;
        final CancellationToken token = new CancellationToken();
        private boolean pending = true;

        WindowSample(int index, int types, BlockFilter filter, List<DanmuItem> filtered) {
            this.index = index;
            this.types = types;
            this.filter = filter;
            this.count = count(filtered);
        }

        int count(List<DanmuItem> filtered) {
            return enabledCount(
                    filtered,
                    0,
                    filtered.size(),
                    BlockFilter.EMPTY,
                    (types & 1) != 0,
                    (types & 2) != 0,
                    (types & 4) != 0);
        }
    }

    void watchCurrentWindow(WindowListener listener) {
        synchronized (lock) {
            if (closed) return;
            cancelSampleLocked();
            windowListener = listener;
        }
    }

    private void cancelSampleLocked() {
        if (sample != null) sample.token.cancel();
        sample = null;
    }

    private void sampleCurrentLocked(int w) {
        if (windowListener == null || !playingWindow || sample != null || seeking) return;
        WindowEntry entry = windowCache.get(w);
        if (entry == null) return;
        sample = new WindowSample(w, visibleTypes, blockFilter, entry.filteredItems);
        windowListener.current(sample);
    }

    // Commit the exact slice already compared by the worker, without a second
    // bind/download or a frame containing the previous track's tail.
    boolean finishComparison(
            WindowSample expected,
            EpisodeSession next,
            List<DanmuItem> rows,
            List<DanmuItem> filtered) {
        synchronized (lock) {
            if (closed || sample != expected || expected.token.isCancelled() || !expected.pending)
                return false;
            expected.pending = false;
            if (next == null) return false;
            cancelInFlightLocked(true);
            bindGeneration++;
            boundEpisodeId = next.boundEpisodeId;
            activeSession = next;
            sessionEpoch = session410RefreshCount = 0;
            activeRefreshFlight = null;
            retried410Windows.clear();
            retryAfterNanos.clear();
            windowCache.clear();
            totalCachedItems = 0;
            backfillForWindow = expected.index;
            putWindowLocked(expected.index, rows, filtered);
            return true;
        }
    }

    // Match the renderer. A large window of blocked comments must not prevent a
    // usable alternative. Only compare the active slice, never the backing file.
    static int enabledCount(
            List<DanmuItem> items,
            int from,
            int to,
            BlockFilter filter,
            boolean scroll,
            boolean top,
            boolean bottom) {
        if (scroll && top && bottom && filter.isEmpty()) return to - from;
        int count = 0;
        for (int i = from; i < to; i++) {
            DanmuItem row = items.get(i);
            if ((row.mode == 4 ? bottom : row.mode == 5 ? top : scroll)
                    && !filter.isBlocked(row.text)) count++;
        }
        return count;
    }

    static List<DanmuItem> filterItems(List<DanmuItem> raw, BlockFilter filter) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        if (filter == null || filter.isEmpty()) return raw;
        ArrayList<DanmuItem> kept = null;
        int n = raw.size();
        for (int i = 0; i < n; i++) {
            DanmuItem item = raw.get(i);
            if (filter.isBlocked(item.text)) {
                if (kept == null) {
                    kept = new ArrayList<>(Math.max(0, n - 1));
                    for (int j = 0; j < i; j++) {
                        kept.add(raw.get(j));
                    }
                }
            } else if (kept != null) {
                kept.add(item);
            }
        }
        if (kept == null) return raw;
        return kept.isEmpty()
                ? Collections.<DanmuItem>emptyList()
                : Collections.unmodifiableList(kept);
    }

    private void invalidateFastWindowLocked() {
        fastWindowIndex = -1;
        fastPrevFiltered = null;
        fastCurrFiltered = null;
        fastCurrCached = false;
        fastNextCached = false;
    }

    public void setBlockFilter(BlockFilter filter) {
        BlockFilter next = filter == null ? BlockFilter.EMPTY : filter;
        synchronized (lock) {
            if (this.blockFilter.sameRules(next)) {
                return;
            }
            this.blockFilter = next;
            cancelSampleLocked();
            this.filterGeneration++;
            for (WindowEntry entry : windowCache.values()) {
                entry.filteredItems = filterItems(entry.rawItems, next);
            }
            invalidateFastWindowLocked();
        }
    }

    public void setTimeOffsetMs(long offsetMs) {
        long clamped = Math.max(-30000L, Math.min(30000L, offsetMs));
        synchronized (lock) {
            if (timeOffsetMs != clamped) cancelSampleLocked();
            this.timeOffsetMs = clamped;
        }
    }

    public long getTimeOffsetMs() {
        synchronized (lock) {
            return timeOffsetMs;
        }
    }

    // Keep the selected session and cached rows when every type is hidden. Resume
    // from the next real clock sample, never a seek or prefetch from before hiding.
    void setVisibleTypes(boolean scroll, boolean top, boolean bottom) {
        int mask = (scroll ? 1 : 0) | (top ? 2 : 0) | (bottom ? 4 : 0);
        synchronized (lock) {
            if (closed || visibleTypes == mask) return;
            cancelSampleLocked();
            visibleTypes = mask;
            if (mask != 0) return;
            deferredOpen |= openSessionInFlight;
            bindGeneration++;
            cancelInFlightLocked(true);
            pendingWindowAfterOpen = -1;
            seeking = false;
        }
    }

    public void bindSession(final String boundEpisodeId) {
        synchronized (lock) {
            if (closed) return;
            cancelSampleLocked();
            playingWindow = false;
            cancelInFlightLocked(true);
            this.bindGeneration++;
            this.boundEpisodeId = boundEpisodeId == null ? "" : boundEpisodeId.trim();
            this.activeSession = null;
            this.sessionEpoch = 0;
            this.session410RefreshCount = 0;
            this.activeRefreshFlight = null;
            this.retried410Windows.clear();
            this.retryAfterNanos.clear();
            this.windowCache.clear();
            invalidateFastWindowLocked();
            this.totalCachedItems = 0;
            this.currentPinnedWindow = 0;
            this.pendingWindowAfterOpen = -1;
            this.seeking = false;
            deferredOpen = !this.boundEpisodeId.isEmpty();
            if (deferredOpen && visibleTypes != 0) openSessionLocked();
        }
    }

    private void openSessionLocked() {
        deferredOpen = false;
        final int gen = bindGeneration;
        final String ref = boundEpisodeId;
        final CancellationToken token = new CancellationToken();
        openSessionToken = token;
        openSessionInFlight = true;
        activeTasks.incrementAndGet();
        workerPool.execute(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            EpisodeSession session = provider.openSession(ref, token);
                            Listener l;
                            int pendingW;
                            synchronized (lock) {
                                if (closed || gen != bindGeneration) return;
                                activeSession = session;
                                openSessionInFlight = false;
                                openSessionToken = null;
                                l = listener;
                                pendingW = pendingWindowAfterOpen;
                                pendingWindowAfterOpen = -1;
                                if (!seeking && pendingW >= 0) {
                                    startWindowFetchLocked(pendingW, false, gen);
                                }
                            }
                            if (l != null) {
                                l.onSessionReady(session.segmented);
                            }
                        } catch (Exception e) {
                            Listener l;
                            synchronized (lock) {
                                if (gen == bindGeneration) {
                                    openSessionInFlight = false;
                                    openSessionToken = null;
                                }
                                l = closed ? null : listener;
                            }
                            if (l != null && !token.isCancelled()) {
                                l.onError(e.getMessage() == null ? "弹幕会话初始化失败" : e.getMessage());
                            }
                        } finally {
                            finishTask();
                        }
                    }
                });
    }

    // A seek or a rebuilt view can land just after a boundary with no cached w-1.
    // Prioritize w, and request its surviving tail once, even if w opens asynchronously.
    private void updateBackfillLocked(int w, long effectiveMs, boolean showTail) {
        if (w <= 0 || effectiveMs - (long) w * WINDOW_DURATION_MS >= commentLifetimeMs) {
            backfillForWindow = -1;
        } else if (backfillForWindow != w) {
            backfillForWindow = showTail ? w : -1;
            if (showTail && windowCache.containsKey(w)) {
                startWindowFetchLocked(w - 1, false, bindGeneration);
            }
        }
    }

    public void onPlaybackTick(long rawPositionMs, boolean playing) {
        synchronized (lock) {
            if (closed || visibleTypes == 0 || boundEpisodeId.isEmpty()) return;
            if (deferredOpen) openSessionLocked();
            long effectiveMs = computeEffectiveMs(rawPositionMs, timeOffsetMs);
            int w = computeFetchWindowIndex(effectiveMs);
            playingWindow = playing;
            if (sample != null && (!playing || sample.index != w)) cancelSampleLocked();
            sampleCurrentLocked(w);
            if (!seeking) updateBackfillLocked(w, effectiveMs, playing);
            if (w == currentPinnedWindow
                    && w == fastWindowIndex
                    && fastCurrCached
                    && activeSession != null
                    && !seeking) {
                long windowStartMs = (long) w * WINDOW_DURATION_MS;
                if (!playing
                        || effectiveMs < windowStartMs + PREFETCH_OFFSET_MS
                        || fastNextCached
                        || activePrefetchWindow == w + 1) {
                    return;
                }
            }
            currentPinnedWindow = w;
            evictIfNeededLocked();
            if (seeking) return;

            if (activeSession == null) {
                pendingWindowAfterOpen = w;
                return;
            }
            if (!windowCache.containsKey(w) && !inFlightWindows.containsKey(w)) {
                startWindowFetchLocked(w, false, bindGeneration);
            }
            long windowStartMs = (long) w * WINDOW_DURATION_MS;
            if (playing && effectiveMs >= windowStartMs + PREFETCH_OFFSET_MS) {
                if (sample != null && sample.pending && !sample.token.isCancelled()) return;
                // Submission order does not guarantee which worker acquires a serial
                // reader first. Re-evaluate lookahead on the next playing frame.
                if (!parallelWindows && inFlightWindows.containsKey(w)) return;
                int nextW = w + 1;
                if (activePrefetchWindow == -1
                        && !windowCache.containsKey(nextW)
                        && !inFlightWindows.containsKey(nextW)) {
                    startWindowFetchLocked(nextW, true, bindGeneration);
                }
            }
        }
    }

    public void onSeekInitiated() {
        synchronized (lock) {
            if (closed || visibleTypes == 0) return;
            cancelSampleLocked();
            playingWindow = false;
            seeking = true;
            seekSequence++;
            cancelInFlightLocked(false);
        }
    }

    public void onSeekSettled(final long targetRawPositionMs) {
        final long seq;
        final int gen;
        synchronized (lock) {
            if (closed || visibleTypes == 0) return;
            cancelSampleLocked();
            playingWindow = false;
            seeking = true;
            seekSequence++;
            seq = seekSequence;
            gen = bindGeneration;
            cancelInFlightLocked(false);
            Runnable settleTask =
                    new Runnable() {
                        @Override
                        public void run() {
                            synchronized (lock) {
                                if (closed || seq != seekSequence || gen != bindGeneration) return;
                                seeking = false;
                                pendingSeekFuture = null;
                                long effectiveMs =
                                        computeEffectiveMs(targetRawPositionMs, timeOffsetMs);
                                int targetW = computeFetchWindowIndex(effectiveMs);
                                updateBackfillLocked(targetW, effectiveMs, true);
                                currentPinnedWindow = targetW;
                                evictIfNeededLocked();
                                if (activeSession == null) {
                                    pendingWindowAfterOpen = targetW;
                                    return;
                                }
                                if (!windowCache.containsKey(targetW)
                                        && !inFlightWindows.containsKey(targetW)) {
                                    startWindowFetchLocked(targetW, false, gen);
                                }
                            }
                        }
                    };
            if (seekDebounceMs == 0L) {
                settleTask.run();
            } else {
                pendingSeekFuture =
                        scheduler.schedule(settleTask, seekDebounceMs, TimeUnit.MILLISECONDS);
            }
        }
    }

    public List<DanmuItem> visibleWindowSnapshot(long rawPositionMs) {
        List<DanmuItem> out = new ArrayList<>();
        fillVisibleWindowSnapshot(rawPositionMs, out);
        return out.isEmpty() ? Collections.<DanmuItem>emptyList() : out;
    }

    // Called only after a blank frame. The next window may not be ready yet, so also
    // wake at its boundary. This lookup neither starts a fetch nor touches LRU order.
    long nextWakeTimeMs(long effectiveMs) {
        int window = computeFetchWindowIndex(effectiveMs);
        long boundary = (window + 1L) * WINDOW_DURATION_MS;
        List<DanmuItem> rows;
        synchronized (lock) {
            rows = window == fastWindowIndex ? fastCurrFiltered : null;
        }
        return Math.min(boundary, nextCommentTimeMs(rows, effectiveMs));
    }

    static long nextCommentTimeMs(List<DanmuItem> rows, long afterMs) {
        if (rows == null) return Long.MAX_VALUE;
        int lo = 0, hi = rows.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (rows.get(mid).timeMs <= afterMs) lo = mid + 1;
            else hi = mid;
        }
        return lo == rows.size() ? Long.MAX_VALUE : rows.get(lo).timeMs;
    }

    /**
     * Zero-allocation snapshot helper for {@link DanmakuView#onDraw}: clears {@code reusableOut}
     * and populates pre-filtered active items from {@code w - 1} and {@code w} in chronological
     * order without per-frame regex/string matching or {@link Integer} boxing past 64 minutes.
     */
    public void fillVisibleWindowSnapshot(long rawPositionMs, List<DanmuItem> reusableOut) {
        reusableOut.clear();
        final long effectiveMs;
        final List<DanmuItem> prevItems;
        final List<DanmuItem> currItems;
        final long lifetimeMs;
        synchronized (lock) {
            effectiveMs = computeEffectiveMs(rawPositionMs, timeOffsetMs);
            lifetimeMs = commentLifetimeMs;
            if (effectiveMs < 0L) {
                return;
            }
            int w = (int) (effectiveMs / WINDOW_DURATION_MS);
            if (w == fastWindowIndex) {
                prevItems = fastPrevFiltered;
                currItems = fastCurrFiltered;
            } else {
                WindowEntry prevEntry = w > 0 ? windowCache.get(w - 1) : null;
                WindowEntry currEntry = windowCache.get(w);
                prevItems = prevEntry != null ? prevEntry.filteredItems : null;
                currItems = currEntry != null ? currEntry.filteredItems : null;
                fastWindowIndex = w;
                fastPrevFiltered = prevItems;
                fastCurrFiltered = currItems;
                fastCurrCached = currEntry != null;
                fastNextCached = windowCache.containsKey(w + 1);
            }
        }
        if ((prevItems == null || prevItems.isEmpty())
                && (currItems == null || currItems.isEmpty())) {
            return;
        }
        long minTimeMs = effectiveMs - lifetimeMs;
        appendVisibleNoAlloc(prevItems, minTimeMs, effectiveMs, reusableOut, 0, null);
        int prevAdded = reusableOut.size();
        if (currItems == null || currItems.isEmpty() || currItems.get(0).timeMs > effectiveMs)
            return;
        // A short prefix or fewer than eight arrivals is cheaper to scan directly.
        if (prevAdded < 16 || currItems.size() < 8 || currItems.get(7).timeMs > effectiveMs) {
            appendVisibleNoAlloc(currItems, minTimeMs, effectiveMs, reusableOut, prevAdded, null);
            return;
        }
        // Index only the visible, filtered tail. An expired or blocked row must
        // not hide a live row with the same ID. Keep this work outside the cache lock.
        synchronized (prefixSlots) {
            java.util.Arrays.fill(prefixSlots, (short) 0);
            for (int i = 0; i < prevAdded; i++) {
                int slot = prefixSlot(prefixSlots, reusableOut, reusableOut.get(i).id);
                prefixSlots[slot] = (short) (i + 1);
            }
            appendVisibleNoAlloc(
                    currItems, minTimeMs, effectiveMs, reusableOut, prevAdded, prefixSlots);
        }
    }

    private static int prefixSlot(short[] slots, List<DanmuItem> rows, String id) {
        // Mix decimal suffixes before masking so sequential IDs do not cluster.
        int hash = id.hashCode() * 0x9e3779b9;
        int slot = (hash ^ (hash >>> 16)) & (slots.length - 1);
        while (slots[slot] != 0 && !id.equals(rows.get(slots[slot] - 1).id)) {
            slot = (slot + 1) & (slots.length - 1);
        }
        return slot;
    }

    private static void appendVisibleNoAlloc(
            List<DanmuItem> source,
            long minTimeMs,
            long maxTimeMs,
            List<DanmuItem> dest,
            int dedupLimit,
            short[] slots) {
        if (source == null || source.isEmpty()) return;
        int lo = 0;
        int hi = source.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (source.get(mid).timeMs < minTimeMs) lo = mid + 1;
            else hi = mid;
        }
        for (int i = lo; i < source.size(); i++) {
            DanmuItem item = source.get(i);
            if (item.timeMs > maxTimeMs) break;
            if (item.timeMs < minTimeMs) continue;
            if (dedupLimit > 0 && containsIdInPrefix(dest, dedupLimit, slots, item.id)) continue;
            dest.add(item);
        }
    }

    private static boolean containsIdInPrefix(
            List<DanmuItem> list, int limit, short[] slots, String id) {
        if (slots != null) return slots[prefixSlot(slots, list, id)] != 0;
        for (int i = 0; i < limit; i++) {
            if (id.equals(list.get(i).id)) return true;
        }
        return false;
    }

    private void startWindowFetchLocked(
            final int windowIndex, final boolean isPrefetch, final int gen) {
        if (activeSession == null || visibleTypes == 0 || windowIndex < 0) return;
        if (windowCache.containsKey(windowIndex) || inFlightWindows.containsKey(windowIndex))
            return;
        Long retryAt = retryAfterNanos.get(windowIndex);
        if (retryAt != null) {
            if (System.nanoTime() - retryAt < 0) return;
            retryAfterNanos.remove(windowIndex);
        }
        final EpisodeSession sessionSnapshot = activeSession;
        final int epochSnapshot = sessionEpoch;
        final CancellationToken token = new CancellationToken();
        inFlightWindows.put(windowIndex, token);
        if (isPrefetch) {
            activePrefetchWindow = windowIndex;
        }
        activeTasks.incrementAndGet();
        workerPool.execute(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            List<DanmuItem> items =
                                    fetchWith410Handling(
                                            sessionSnapshot,
                                            epochSnapshot,
                                            windowIndex,
                                            gen,
                                            token);
                            if (items == null) return;
                            final BlockFilter filterSnap;
                            final int filterGenSnap;
                            synchronized (lock) {
                                filterSnap = blockFilter;
                                filterGenSnap = filterGeneration;
                            }
                            List<DanmuItem> bounded = boundWindowItems(items);
                            List<DanmuItem> prefiltered = filterItems(bounded, filterSnap);
                            Listener l = null;
                            synchronized (lock) {
                                if (!closed && gen == bindGeneration && !token.isCancelled()) {
                                    List<DanmuItem> finalFiltered =
                                            filterGenSnap == filterGeneration
                                                    ? prefiltered
                                                    : filterItems(bounded, blockFilter);
                                    putWindowLocked(windowIndex, bounded, finalFiltered);
                                    if (currentPinnedWindow == windowIndex)
                                        sampleCurrentLocked(windowIndex);
                                    l = listener;
                                }
                            }
                            if (l != null) {
                                l.onWindowReady(windowIndex, items.size());
                            }
                        } catch (Exception e) {
                            Listener l;
                            synchronized (lock) {
                                if (closed || token.isCancelled() || gen != bindGeneration) return;
                                // Ticks are frame driven. A failed window must not start a new
                                // request on every frame or block a seek to another window.
                                long waitMs =
                                        e instanceof HttpStatusException
                                                ? ((HttpStatusException) e).retryAfterMs
                                                : 0L;
                                waitMs = Math.max(3000L, Math.min(waitMs, 86400000L));
                                retryAfterNanos.put(
                                        windowIndex,
                                        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs));
                                if (retryAfterNanos.size() > 16)
                                    retryAfterNanos.remove(
                                            retryAfterNanos.keySet().iterator().next());
                                l = listener;
                            }
                            if (l != null) {
                                l.onError(e.getMessage() == null ? "分片弹幕拉取失败" : e.getMessage());
                            }
                        } finally {
                            synchronized (lock) {
                                if (inFlightWindows.get(windowIndex) == token) {
                                    inFlightWindows.remove(windowIndex);
                                    if (isPrefetch && activePrefetchWindow == windowIndex) {
                                        activePrefetchWindow = -1;
                                    }
                                    if (backfillForWindow == windowIndex
                                            && windowCache.containsKey(windowIndex)) {
                                        startWindowFetchLocked(windowIndex - 1, false, gen);
                                    }
                                }
                            }
                            finishTask();
                        }
                    }
                });
    }

    private List<DanmuItem> fetchWith410Handling(
            EpisodeSession sessionSnapshot,
            int usedEpoch,
            int windowIndex,
            int gen,
            CancellationToken token)
            throws IOException {
        try {
            return provider.fetchWindow(sessionSnapshot, windowIndex, token);
        } catch (HttpStatusException ex) {
            if (ex.statusCode != 410) {
                throw ex;
            }
            EpisodeSession retrySession =
                    resolveSingleflight410Refresh(usedEpoch, windowIndex, gen, token);
            if (retrySession == null) {
                return Collections.emptyList();
            }
            try {
                return provider.fetchWindow(retrySession, windowIndex, token);
            } catch (HttpStatusException retryErr) {
                if (retryErr.statusCode == 410) {
                    // Already retried once for this window; mark empty to stop loops.
                    return Collections.emptyList();
                }
                throw retryErr;
            }
        }
    }

    private EpisodeSession resolveSingleflight410Refresh(
            int usedEpoch, int windowIndex, int gen, CancellationToken token) throws IOException {
        RefreshFlight toLead = null;
        RefreshFlight toAwait = null;
        String currentBoundId;
        synchronized (lock) {
            if (closed || gen != bindGeneration || token.isCancelled()) return null;
            if (retried410Windows.contains(windowIndex)) {
                return null;
            }
            retried410Windows.add(windowIndex);

            // Already refreshed to a newer epoch by a concurrent caller: reuse without openSession!
            if (sessionEpoch > usedEpoch && activeSession != null) {
                return activeSession;
            }
            if (activeRefreshFlight != null && activeRefreshFlight.fromEpoch == usedEpoch) {
                toAwait = activeRefreshFlight;
                currentBoundId = boundEpisodeId;
            } else {
                if (session410RefreshCount >= MAX_SESSION_410_REFRESHES) {
                    return null;
                }
                session410RefreshCount++;
                toLead = new RefreshFlight(usedEpoch);
                activeRefreshFlight = toLead;
                currentBoundId = boundEpisodeId;
            }
        }

        if (toLead != null) {
            try {
                EpisodeSession refreshed = provider.openSession(currentBoundId, token);
                synchronized (lock) {
                    if (!closed && gen == bindGeneration && refreshed != null) {
                        activeSession = refreshed;
                        sessionEpoch++;
                        toLead.newSession = refreshed;
                        toLead.succeeded = true;
                    }
                    if (activeRefreshFlight == toLead) {
                        activeRefreshFlight = null;
                    }
                }
                return toLead.succeeded ? toLead.newSession : null;
            } catch (IOException err) {
                synchronized (lock) {
                    if (activeRefreshFlight == toLead) {
                        activeRefreshFlight = null;
                    }
                }
                return null;
            } finally {
                toLead.latch.countDown();
            }
        }

        if (toAwait != null) {
            try {
                while (!toAwait.latch.await(25L, TimeUnit.MILLISECONDS)) {
                    if (token.isCancelled()) {
                        token.throwIfCancelled();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DanmuProvider.CancelledException("410 singleflight wait interrupted");
            }
            return toAwait.succeeded ? toAwait.newSession : null;
        }
        return null;
    }

    static List<DanmuItem> boundWindowItems(List<DanmuItem> items) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        if (items.size() > MAX_WINDOW_ITEMS) {
            // The input is ordered. Keep the first and last comments and sample throughout
            // the segment, otherwise a burst at the start blanks the rest of the interval.
            List<DanmuItem> sampled = new ArrayList<>(MAX_WINDOW_ITEMS);
            for (int i = 0; i < MAX_WINDOW_ITEMS; i++) {
                int index = (int) ((long) i * (items.size() - 1) / (MAX_WINDOW_ITEMS - 1));
                sampled.add(items.get(index));
            }
            return Collections.unmodifiableList(sampled);
        }
        return Collections.unmodifiableList(new ArrayList<>(items));
    }

    private void putWindowLocked(
            int windowIndex, List<DanmuItem> boundedRaw, List<DanmuItem> filtered) {
        WindowEntry entry = new WindowEntry(boundedRaw, filtered);
        WindowEntry prev = windowCache.put(windowIndex, entry);
        if (prev != null) {
            totalCachedItems -= prev.rawItems.size();
        }
        totalCachedItems += boundedRaw.size();
        invalidateFastWindowLocked();
        evictIfNeededLocked();
    }

    private boolean isPinnedLocked(int windowIndex) {
        int prev = Math.max(0, currentPinnedWindow - 1);
        return windowIndex == prev
                || windowIndex == currentPinnedWindow
                || windowIndex == currentPinnedWindow + 1;
    }

    private void evictIfNeededLocked() {
        while (windowCache.size() > MAX_CACHED_WINDOWS || totalCachedItems > MAX_TOTAL_ITEMS) {
            boolean evicted = false;
            Iterator<Map.Entry<Integer, WindowEntry>> it = windowCache.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, WindowEntry> entry = it.next();
                if (!isPinnedLocked(entry.getKey())) {
                    totalCachedItems -= entry.getValue().rawItems.size();
                    it.remove();
                    invalidateFastWindowLocked();
                    evicted = true;
                    break;
                }
            }
            if (!evicted) break;
        }
    }

    private void cancelInFlightLocked(boolean cancelOpenSession) {
        if (pendingSeekFuture != null) {
            pendingSeekFuture.cancel(false);
            pendingSeekFuture = null;
        }
        for (CancellationToken token : inFlightWindows.values()) {
            token.cancel();
        }
        inFlightWindows.clear();
        backfillForWindow = -1;
        activePrefetchWindow = -1;
        if (cancelOpenSession && openSessionToken != null) {
            openSessionToken.cancel();
            openSessionToken = null;
            openSessionInFlight = false;
        }
    }

    private void finishTask() {
        if (activeTasks.decrementAndGet() <= 0) {
            synchronized (activeTasks) {
                activeTasks.notifyAll();
            }
        }
    }

    public boolean awaitIdle(long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        synchronized (activeTasks) {
            while (hasPendingWork()) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0L) return false;
                activeTasks.wait(Math.min(rem, 20L));
            }
            return true;
        }
    }

    private boolean hasPendingWork() {
        synchronized (lock) {
            // The debounce task clears its future and submits the fetch under
            // this lock. A split read can miss both halves of that handoff.
            return activeTasks.get() > 0
                    || pendingSeekFuture != null && !pendingSeekFuture.isDone();
        }
    }

    public int getSessionEpoch() {
        synchronized (lock) {
            return sessionEpoch;
        }
    }

    public int getSession410RefreshCount() {
        synchronized (lock) {
            return session410RefreshCount;
        }
    }

    public int getCachedWindowCount() {
        synchronized (lock) {
            return windowCache.size();
        }
    }

    public int getTotalCachedItemCount() {
        synchronized (lock) {
            return totalCachedItems;
        }
    }

    public boolean isWindowCached(int windowIndex) {
        synchronized (lock) {
            return windowCache.containsKey(windowIndex);
        }
    }

    public EpisodeSession getCurrentSession() {
        synchronized (lock) {
            return activeSession;
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            cancelSampleLocked();
            windowListener = null;
            cancelInFlightLocked(true);
            windowCache.clear();
            invalidateFastWindowLocked();
            totalCachedItems = 0;
        }
        scheduler.shutdownNow();
        workerPool.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // Pure-Java Collision-Free Lane Allocator (Linear Kinematics Tail Clearance)
    // -------------------------------------------------------------------------

    public interface TextWidthMeasurer {
        float measureWidth(String text);
    }

    public static final class ActiveSlot {
        public boolean active;
        public String id;
        public String text;
        public int mode;
        public int rgbColor;
        public int colorOrdinal;
        public int lane;
        public long startMs;
        public long durationMs;
        public float widthPx;
        public double velocityPxPerMs;
        public float x;
        public float y;
        public boolean visibleReported;
    }

    /**
     * Zero-allocation-per-frame collision-free danmu layout engine enforcing >= 24px clearance at
     * both right entry ({@code x = W_view}) and left tail exit ({@code x = 0}).
     */
    public static final class LayoutEngine {
        public static final int MIN_ROWS = 1;
        public static final int MAX_SUPPORTED_LANES = 24;
        public static final int MAX_ACTIVE_SLOTS = 384;
        public static final float CLEARANCE_PX = 24.0f;
        public static final float LINE_HEIGHT_FACTOR = 1.42f;
        public static final long PINNED_DURATION_MS = 4000L;
        private static final long MAX_PIN_WAIT_MS = PINNED_DURATION_MS - 1000L;
        private static final int MIN_PRIORITY_ROWS = 4;
        public static final long MOBILE_BASE_SCROLL_MS = 7600L;
        public static final long TV_BASE_SCROLL_MS = 8200L;
        // Both adjacent windows can contribute up to 3000 IDs. Keep admissions and rejects
        // together so a dense window cannot evict its own rejects on every animation frame.
        private final RecentIds recentIds = new RecentIds();

        private static final class RecentIds {
            private final String[] ring = new String[4096];
            private final String[] table = new String[8192];
            private int cursor;

            private int bucket(String id) {
                int hash = id.hashCode();
                return (hash ^ (hash >>> 16)) & (table.length - 1);
            }

            boolean contains(String id) {
                if (id == null) return false;
                int index = bucket(id);
                while (table[index] != null) {
                    if (id.equals(table[index])) return true;
                    index = (index + 1) & (table.length - 1);
                }
                return false;
            }

            private void insert(String id) {
                int index = bucket(id);
                while (table[index] != null) index = (index + 1) & (table.length - 1);
                table[index] = id;
            }

            private void remove(String id) {
                int index = bucket(id);
                while (table[index] != null && !id.equals(table[index]))
                    index = (index + 1) & (table.length - 1);
                if (table[index] == null) return;
                table[index] = null;
                // Reinsert the following cluster so deletion never hides a colliding ID.
                for (index = (index + 1) & (table.length - 1);
                        table[index] != null;
                        index = (index + 1) & (table.length - 1)) {
                    String displaced = table[index];
                    table[index] = null;
                    insert(displaced);
                }
            }

            void add(String id) {
                if (id == null || contains(id)) return;
                if (ring[cursor] != null) remove(ring[cursor]);
                ring[cursor] = id;
                insert(id);
                cursor = (cursor + 1) & (ring.length - 1);
            }

            void clear() {
                Arrays.fill(ring, null);
                Arrays.fill(table, null);
                cursor = 0;
            }
        }

        private final double[] entryClearTimeMs = new double[MAX_SUPPORTED_LANES];
        private final double[] tailExitTimeMs = new double[MAX_SUPPORTED_LANES];
        private final double[] prevVelocity = new double[MAX_SUPPORTED_LANES];
        private final long[] topPinnedUntilMs = new long[MAX_SUPPORTED_LANES];
        private final long[] bottomPinnedUntilMs = new long[MAX_SUPPORTED_LANES];
        private final ActiveSlot[] slots = new ActiveSlot[MAX_ACTIVE_SLOTS];
        // Only one contested pin per lifetime. Its original end time never moves.
        private ActiveSlot priorityPin;
        private double priorityFromMs;
        private final double[] clearAtMs = new double[MAX_SUPPORTED_LANES];
        private final ActiveSlot[] singleNewBlocker = new ActiveSlot[MAX_SUPPORTED_LANES];
        private int nextColorOrdinal;
        private int activeCount = 0;
        private long lastEffectiveMs = Long.MIN_VALUE;
        private int lastViewW = -1;
        private int lastViewH = -1;
        private float lastFontSizePx = -1f;

        public LayoutEngine() {
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                slots[i] = new ActiveSlot();
            }
            reset();
        }

        public static int computeMaxRows(
                int viewHeightPx,
                float topInsetPx,
                float bottomSafeInsetPx,
                float area,
                float fontSizePx,
                int platformRowCap) {
            int cap = Math.max(MIN_ROWS, Math.min(MAX_SUPPORTED_LANES, platformRowCap));
            if (viewHeightPx <= 0 || fontSizePx <= 0f) return 0;
            float clampedArea = Math.max(0.25f, Math.min(1.0f, area));
            // The area and subtitle inset are both limits measured from the viewport.
            // Never scale the already-inset height a second time for the 3/4 preset.
            float height = Math.max(0f, viewHeightPx - Math.max(0f, topInsetPx));
            float safeHeight = height - Math.max(0f, bottomSafeInsetPx);
            float usableH = Math.min(height * clampedArea, safeHeight);
            if (usableH < fontSizePx * LINE_HEIGHT_FACTOR) return 0;
            int computed = (int) Math.floor(usableH / (fontSizePx * LINE_HEIGHT_FACTOR));
            return Math.max(MIN_ROWS, Math.min(cap, computed));
        }

        public static long computeScrollDurationMs(boolean isTv, float speedMultiplier) {
            float mult = Math.max(0.5f, Math.min(2.0f, speedMultiplier));
            long base = isTv ? TV_BASE_SCROLL_MS : MOBILE_BASE_SCROLL_MS;
            return Math.max(2500L, Math.round(base / mult));
        }

        private void clearLane(int lane) {
            entryClearTimeMs[lane] = Double.NEGATIVE_INFINITY;
            tailExitTimeMs[lane] = Double.NEGATIVE_INFINITY;
            prevVelocity[lane] = 0.0;
            topPinnedUntilMs[lane] = Long.MIN_VALUE;
            bottomPinnedUntilMs[lane] = Long.MIN_VALUE;
        }

        // A feed with whole-second timestamps can put more scrolls at one instant
        // than there are rows. Only keep overflow from one such burst. No lane
        // reservations: on-time entries and fixed comments get first choice.
        private static final long BURST_WAIT_MS = 600L;
        private final DanmuItem[] waitingRolls = new DanmuItem[MAX_SUPPORTED_LANES];
        private final float[] waitingWidths = new float[MAX_SUPPORTED_LANES];
        private int waitingCount;

        private void trimWaiting(int keep) {
            while (waitingCount > keep) waitingRolls[--waitingCount] = null;
        }

        // Limit intake to a newly arrived batch. A seek into the middle of a
        // window must not requeue all the past scrolls in its first snapshot.
        private void deferScroll(DanmuItem row, float width, long age, int rows) {
            if (age > 100L || row.timeMs % 1000L != 0 || waitingCount >= rows) return;
            if (waitingCount > 0 && waitingRolls[0].timeMs != row.timeMs) return;
            waitingRolls[waitingCount] = row;
            waitingWidths[waitingCount++] = width;
        }

        private void retryScrolls(long now, int viewWidth, int rows, int cap, long duration) {
            int r = 0;
            while (r < rows && entryClearTimeMs[r] > now) r++;
            if (r == rows) return;
            int keep = 0;
            for (int i = 0; i < waitingCount; i++) {
                DanmuItem item = waitingRolls[i];
                float width = waitingWidths[i];
                int lane =
                        activeCount < cap
                                ? allocateScrollLane(now, viewWidth, width, duration, rows, 0)
                                : -1;
                if (lane < 0) {
                    waitingRolls[keep] = item;
                    waitingWidths[keep++] = width;
                    continue;
                }
                ActiveSlot slot = findFreeSlot();
                if (slot == null) break;
                fillSlot(slot, item, lane, width, now, duration, viewWidth);
                activeCount++;
            }
            trimWaiting(keep);
        }

        private void fillSlot(
                ActiveSlot slot,
                DanmuItem item,
                int lane,
                float width,
                long start,
                long duration,
                int viewWidth) {
            slot.active = true;
            slot.id = item.id;
            slot.text = item.text;
            slot.mode = item.mode;
            slot.rgbColor = item.rgbColor;
            slot.lane = lane;
            slot.startMs = start;
            slot.durationMs = duration;
            slot.widthPx = width;
            slot.velocityPxPerMs = (viewWidth + width) / (double) duration;
            slot.visibleReported = false;
            slot.colorOrdinal = nextColorOrdinal++;
        }

        public void reset() {
            trimWaiting(0);
            priorityPin = null;
            for (int i = 0; i < MAX_SUPPORTED_LANES; i++) clearLane(i);
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                slots[i].active = false;
                slots[i].id = null;
                slots[i].text = null;
            }
            recentIds.clear();
            activeCount = 0;
            nextColorOrdinal = 0;
            lastEffectiveMs = Long.MIN_VALUE;
        }

        public int allocateScrollLane(
                long startMs, float viewWidthPx, float textWidthPx, long durationMs, int maxRows) {
            return allocateScrollLane(startMs, viewWidthPx, textWidthPx, durationMs, maxRows, 0);
        }

        private int allocateScrollLane(
                long startMs,
                float viewWidthPx,
                float textWidthPx,
                long durationMs,
                int maxRows,
                int blockedRows) {
            int rows = Math.max(MIN_ROWS, Math.min(MAX_SUPPORTED_LANES, maxRows));
            double vCurr = (viewWidthPx + textWidthPx) / (double) durationMs;
            // A faster follower closes the gap until the leading tail leaves the screen.
            // Its head must still be at least CLEARANCE_PX from the left edge at that instant.
            double headAtClearanceMs = startMs + (viewWidthPx - CLEARANCE_PX) / vCurr;
            for (int r = 0; r < rows; r++) {
                if ((blockedRows & (1 << r)) != 0) continue;
                if ((double) startMs < entryClearTimeMs[r]) continue;
                if (vCurr > prevVelocity[r] && headAtClearanceMs < tailExitTimeMs[r]) continue;
                entryClearTimeMs[r] = startMs + (textWidthPx + CLEARANCE_PX) / vCurr;
                tailExitTimeMs[r] = startMs + durationMs;
                prevVelocity[r] = vCurr;
                return r;
            }
            return -1;
        }

        public int allocateTopLane(long startMs, int maxRows) {
            return allocatePinnedLane(startMs, maxRows, false, 0);
        }

        private int allocatePinnedLane(long startMs, int maxRows, boolean bottom, int blockedRows) {
            int rows = Math.max(MIN_ROWS, Math.min(MAX_SUPPORTED_LANES, maxRows));
            long[] until = bottom ? bottomPinnedUntilMs : topPinnedUntilMs;
            for (int i = 0; i < rows; i++) {
                int r = bottom ? rows - 1 - i : i;
                if ((blockedRows & (1 << r)) != 0) continue;
                if (startMs >= until[r]) {
                    until[r] = startMs + PINNED_DURATION_MS;
                    return r;
                }
            }
            return -1;
        }

        public int allocateBottomLane(long startMs, int maxRows) {
            return allocatePinnedLane(startMs, maxRows, true, 0);
        }

        private int blockedRows(
                int mode,
                long startMs,
                long durationMs,
                float widthPx,
                int viewW,
                boolean planPin,
                int firstNewOrdinal) {
            int mask = 0;
            int occupied = 0;
            if (planPin) {
                Arrays.fill(clearAtMs, 0);
                Arrays.fill(singleNewBlocker, null);
            }
            for (ActiveSlot slot : slots) {
                if (!slot.active || (mode == 1 && slot.mode == 1)) continue;
                if (planPin) {
                    int bit = 1 << slot.lane;
                    singleNewBlocker[slot.lane] =
                            (occupied & bit) == 0
                                            && slot.mode == 1
                                            && slot.colorOrdinal >= firstNewOrdinal
                                    ? slot
                                    : null;
                    occupied |= bit;
                }
                // A moving line travels monotonically. It may share the row if its tail
                // has cleared the fixed text at pin time, or it won't reach it until expiry.
                if (mode == 1 || slot.mode == 1) {
                    boolean incomingScroll = mode == 1;
                    long scrollStart = incomingScroll ? startMs : slot.startMs;
                    long pinStart = incomingScroll ? slot.startMs : startMs;
                    long travelMs = incomingScroll ? durationMs : slot.durationMs;
                    double velocity =
                            incomingScroll
                                    ? (viewW + widthPx) / (double) durationMs
                                    : slot.velocityPxPerMs;
                    double margin =
                            (viewW - (incomingScroll ? slot.widthPx : widthPx)) * .5 - CLEARANCE_PX;
                    if ((pinStart + PINNED_DURATION_MS - scrollStart) * velocity <= margin
                            || (scrollStart + travelMs - pinStart) * velocity <= margin) continue;
                    if (planPin) {
                        int row = slot.lane;
                        clearAtMs[row] =
                                Math.max(
                                        clearAtMs[row],
                                        scrollStart + travelMs - Math.max(0, margin) / velocity);
                    }
                } else if (planPin) {
                    clearAtMs[slot.lane] = Double.POSITIVE_INFINITY;
                }
                mask |= 1 << slot.lane;
            }
            return mask;
        }

        // Prefer the requested edge on ties. A single scroll newly assigned in this step has
        // never been drawn. Otherwise wait for every conflicting tail, leaving >= 1 s to read.
        private int contestedLane(long startMs, int rows, boolean bottom) {
            int best = -1;
            double latest = startMs + MAX_PIN_WAIT_MS;
            long[] until = bottom ? bottomPinnedUntilMs : topPinnedUntilMs;
            for (int i = 0; i < rows; i++) {
                int row = bottom ? rows - 1 - i : i;
                if (startMs < until[row] || clearAtMs[row] == 0) continue;
                if (singleNewBlocker[row] != null) return row;
                if (clearAtMs[row] <= latest && (best < 0 || clearAtMs[row] < clearAtMs[best]))
                    best = row;
            }
            return best;
        }

        /**
         * Updates active slots for the current frame with zero object allocations.
         *
         * @return number of active visible slots stored in {@link #getSlots()}
         */
        public int step(
                long effectiveMs,
                List<DanmuItem> candidates,
                int viewW,
                int viewH,
                float fontSizePx,
                float topInsetPx,
                float bottomSafeInsetPx,
                float area,
                int platformRowCap,
                int maxOnScreenItems,
                long scrollDurationMs,
                boolean showScroll,
                boolean showTop,
                boolean showBottom,
                TextWidthMeasurer measurer) {
            return step(
                    effectiveMs,
                    candidates,
                    viewW,
                    viewH,
                    fontSizePx,
                    topInsetPx,
                    bottomSafeInsetPx,
                    area,
                    platformRowCap,
                    maxOnScreenItems,
                    scrollDurationMs,
                    showScroll,
                    showTop,
                    showBottom,
                    measurer,
                    null);
        }

        /**
         * Updates active slots for the current frame with zero object allocations. If an optional
         * {@code entryBlockFilter} is supplied (for unfiltered candidate feeds), each newly
         * arriving danmu is evaluated once on entry and recorded in a bounded ID table.
         *
         * @return number of active visible slots stored in {@link #getSlots()}
         */
        public int step(
                long effectiveMs,
                List<DanmuItem> candidates,
                int viewW,
                int viewH,
                float fontSizePx,
                float topInsetPx,
                float bottomSafeInsetPx,
                float area,
                int platformRowCap,
                int maxOnScreenItems,
                long scrollDurationMs,
                boolean showScroll,
                boolean showTop,
                boolean showBottom,
                TextWidthMeasurer measurer,
                BlockFilter entryBlockFilter) {
            if (viewW <= 0 || viewH <= 0 || effectiveMs < 0L) {
                reset();
                return 0;
            }
            // A HUD or subtitle can remove physical lanes mid-flight. Don't replay the whole
            // window (including previously dropped IDs) whenever an overlay appears or fades.
            int safeRows =
                    computeMaxRows(
                            viewH,
                            topInsetPx,
                            bottomSafeInsetPx,
                            area,
                            fontSizePx,
                            MAX_SUPPORTED_LANES);
            int maxRows = Math.min(safeRows, Math.max(MIN_ROWS, platformRowCap));
            boolean geometryChanged =
                    viewW != lastViewW
                            || viewH != lastViewH
                            || Math.abs(fontSizePx - lastFontSizePx) > 0.25f;
            boolean timeJumped =
                    lastEffectiveMs != Long.MIN_VALUE
                            && (effectiveMs < lastEffectiveMs - BACKWARD_TOLERANCE_MS
                                    || effectiveMs > lastEffectiveMs + 3000L);
            if (geometryChanged || timeJumped) {
                reset();
                lastViewW = viewW;
                lastViewH = viewH;
                lastFontSizePx = fontSizePx;
            }
            lastEffectiveMs = effectiveMs;

            // 1. Expire finished or mode-disabled slots in place
            // A scheduled pin participates in expiry and collision checks like any other pin.
            // Expose it to the renderer only once the centre is clear (also on clock jitter).
            int itemCap = Math.max(1, Math.min(MAX_ACTIVE_SLOTS, maxOnScreenItems));
            boolean waiting = priorityPin != null && !priorityPin.active;
            if (waiting) priorityPin.active = true;
            boolean hasPin = false;
            int count = 0;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                ActiveSlot slot = slots[i];
                if (!slot.active) continue;
                long age = effectiveMs - slot.startMs;
                boolean modeDisabled =
                        (slot.mode == 1 && !showScroll)
                                || (slot.mode == 5 && !showTop)
                                || (slot.mode == 4 && !showBottom);
                // Adaptive row caps constrain new entries only. Hard bounds also retire unsafe
                // rows.
                if (modeDisabled || slot.lane >= safeRows || age < 0L || age >= slot.durationMs) {
                    if (slot.lane >= safeRows) clearLane(slot.lane);
                    slot.active = false;
                    slot.id = null;
                    slot.text = null;
                } else {
                    count++;
                    if (slot.mode != 1) hasPin = true;
                }
            }
            if (priorityPin != null && !priorityPin.active) priorityPin = null;
            if (waiting
                    && priorityPin != null
                    && (count > itemCap
                            || maxRows < MIN_PRIORITY_ROWS
                            || priorityPin.lane >= maxRows)) {
                priorityPin.active = false;
                priorityPin.id = priorityPin.text = null;
                priorityPin = null;
                count--;
            }
            activeCount = count;

            // 2. Admit newly arrived candidates
            int firstNewOrdinal = nextColorOrdinal;
            boolean planned = false;
            boolean hasEntryFilter = entryBlockFilter != null && !entryBlockFilter.isEmpty();
            boolean allowBurst = showScroll && maxRows > 0 && !hasEntryFilter;
            if (waitingCount != 0) {
                long age = effectiveMs - waitingRolls[0].timeMs;
                if (!allowBurst
                        || waitingCount > maxRows
                        || age < 0L
                        || age > BURST_WAIT_MS
                        || age >= scrollDurationMs) trimWaiting(0);
            }
            int queued = waitingCount, seen = 0;
            long lastScrollMs = Long.MIN_VALUE;
            if (maxRows > 0 && candidates != null) {
                int n = candidates.size();
                for (int i = 0; i < n; i++) {
                    DanmuItem item = candidates.get(i);
                    long age = effectiveMs - item.timeMs;
                    if (age < 0L) break;
                    int mode = item.mode;
                    if (mode == 1 && !showScroll) continue;
                    if (mode == 5 && !showTop) continue;
                    if (mode == 4 && !showBottom) continue;
                    boolean tied = mode == 1 && lastScrollMs == item.timeMs;
                    if (mode == 1) lastScrollMs = item.timeMs;
                    if (seen < queued && item == waitingRolls[seen]) {
                        seen++;
                        continue;
                    }
                    long duration =
                            (mode == 4 || mode == 5) ? PINNED_DURATION_MS : scrollDurationMs;
                    if (age >= duration) continue;
                    if (isTrackedOrDropped(item.id)) continue;
                    if (hasEntryFilter && entryBlockFilter.isBlocked(item.text)) {
                        recordDropped(item.id);
                        continue;
                    }

                    if (activeCount >= itemCap) {
                        recordDropped(item.id);
                        continue;
                    }
                    float widthPx = measurer.measureWidth(item.text);
                    if (!(widthPx > 0f)) {
                        recordDropped(item.id);
                        continue;
                    }
                    // The contested row can consume at most 1/4 of the usable lanes.
                    // Gather clearance times during the first eligible pin's normal slot pass.
                    boolean planPin =
                            (mode == 4 || mode == 5)
                                    && !planned
                                    && priorityPin == null
                                    && maxRows >= MIN_PRIORITY_ROWS
                                    && age <= MAX_PIN_WAIT_MS;
                    if (planPin) planned = true;
                    int blockedRows =
                            mode == 1 && !hasPin
                                    ? 0
                                    : blockedRows(
                                            mode,
                                            item.timeMs,
                                            duration,
                                            widthPx,
                                            viewW,
                                            planPin,
                                            firstNewOrdinal);
                    int lane;
                    if (mode == 5) {
                        lane = allocatePinnedLane(item.timeMs, maxRows, false, blockedRows);
                    } else if (mode == 4) {
                        lane = allocatePinnedLane(item.timeMs, maxRows, true, blockedRows);
                    } else {
                        lane =
                                allocateScrollLane(
                                        item.timeMs,
                                        viewW,
                                        widthPx,
                                        duration,
                                        maxRows,
                                        blockedRows);
                    }
                    boolean priority = lane < 0 && planPin;
                    if (priority) lane = contestedLane(item.timeMs, maxRows, mode == 4);
                    if (lane < 0) {
                        if (tied && allowBurst) deferScroll(item, widthPx, age, maxRows);
                        recordDropped(item.id);
                        continue;
                    }
                    ActiveSlot replace = priority ? singleNewBlocker[lane] : null;
                    // The only occupant was never drawn. Discard its entry and exit times too.
                    if (replace != null) clearLane(lane);
                    ActiveSlot free = replace != null ? replace : findFreeSlot();
                    if (free == null) {
                        recordDropped(item.id);
                        continue;
                    }
                    fillSlot(free, item, lane, widthPx, item.timeMs, duration, viewW);
                    if (mode != 1) hasPin = true;
                    if (priority) {
                        priorityPin = free;
                        priorityFromMs = replace != null ? item.timeMs : clearAtMs[lane];
                    }
                    recentIds.add(item.id);
                    if (replace == null) activeCount++;
                }
            }

            // Only reuse the exact immutable items that survived this frame's filtering.
            if (seen != queued) {
                trimWaiting(0);
            } else if (queued > 0 && activeCount < itemCap && !hasPin) {
                retryScrolls(effectiveMs, viewW, maxRows, itemCap, scrollDurationMs);
            }

            // 3. Update draw coordinates for active slots
            if (priorityPin != null && effectiveMs < priorityFromMs) {
                priorityPin.active = false;
                activeCount--;
            }
            float lineHeightPx = fontSizePx * LINE_HEIGHT_FACTOR;
            float firstRowBaselinePx = topInsetPx + fontSizePx * 0.96f;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                ActiveSlot slot = slots[i];
                if (!slot.active) continue;
                long age = effectiveMs - slot.startMs;
                if (slot.mode == 5) {
                    slot.x = (viewW - slot.widthPx) * 0.5f;
                    slot.y = firstRowBaselinePx + slot.lane * lineHeightPx;
                } else if (slot.mode == 4) {
                    slot.x = (viewW - slot.widthPx) * 0.5f;
                    slot.y = firstRowBaselinePx + slot.lane * lineHeightPx;
                } else {
                    slot.x = (float) (viewW - slot.velocityPxPerMs * age);
                    slot.y = firstRowBaselinePx + slot.lane * lineHeightPx;
                }
            }
            return activeCount;
        }

        public ActiveSlot[] getSlots() {
            return slots;
        }

        public int getActiveCount() {
            return activeCount;
        }

        public void purgeBlocked(BlockFilter filter) {
            trimWaiting(0);
            if (filter == null || filter.isEmpty()) return;
            if (priorityPin != null && !priorityPin.active && filter.isBlocked(priorityPin.text)) {
                priorityPin.id = priorityPin.text = null;
                priorityPin = null;
            }
            int remaining = 0;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                ActiveSlot s = slots[i];
                if (!s.active) continue;
                if (filter.isBlocked(s.text)) {
                    if (s == priorityPin) priorityPin = null;
                    s.active = false;
                    s.id = null;
                    s.text = null;
                } else {
                    remaining++;
                }
            }
            activeCount = remaining;
        }

        public void onBlockFilterChanged(BlockFilter filter) {
            purgeBlocked(filter);
            recentIds.clear();
            if (priorityPin != null && !priorityPin.active) recentIds.add(priorityPin.id);
            for (ActiveSlot slot : slots) if (slot.active) recentIds.add(slot.id);
        }

        private boolean isTrackedOrDropped(String id) {
            if (id == null) return false;
            if (recentIds.contains(id)) return true;
            for (int i = 0, left = activeCount; i < MAX_ACTIVE_SLOTS && left > 0; i++) {
                ActiveSlot s = slots[i];
                if (!s.active) continue;
                left--;
                if (id.equals(s.id)) return true;
            }
            return false;
        }

        private void recordDropped(String id) {
            recentIds.add(id);
        }

        private ActiveSlot findFreeSlot() {
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                if (!slots[i].active) return slots[i];
            }
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // TV P90 Frame-Time Adaptive Lane Degradation (Zero Allocations)
    // -------------------------------------------------------------------------

    /**
     * Tracks 30-frame P90 intervals on Android TV to keep low-end ARM32 boxes >= 50fps:
     * 2 consecutive 30-frame windows with {@code P90 > 20.0ms} drop 2 rows (min 2 rows / 20 items);
     * 180 consecutive frames (6 windows) with {@code P90 < 15.5ms} recover +1 row up to ceiling.
     */
    public static final class FramePacingMonitor {
        public static final int WINDOW_FRAMES = 30;
        public static final double DEGRADE_P90_MS = 20.0;
        public static final double RECOVER_P90_MS = 15.5;
        public static final int DEGRADE_STREAK_WINDOWS = 2;
        public static final int RECOVER_CONSECUTIVE_FRAMES = 180;
        public static final int TV_MIN_ROWS = 2;
        public static final int TV_DEFAULT_ROWS = 6;
        public static final int TV_MAX_ROWS = 8;
        public static final int TV_MIN_ITEMS = 20;
        public static final int TV_DEFAULT_ITEMS = 48;

        private final double[] samples = new double[WINDOW_FRAMES];
        private final double[] scratch = new double[WINDOW_FRAMES];
        private int sampleCount = 0;
        private int ceilingRows;
        private int effectiveMaxRows;
        private int effectiveMaxItems;
        private int highLatencyWindowStreak = 0;
        private int lowLatencyFrameStreak = 0;
        private double lastP90Ms = 0.0;

        public FramePacingMonitor() {
            this(TV_DEFAULT_ROWS);
        }

        public FramePacingMonitor(int configuredTvRows) {
            this.ceilingRows = Math.max(TV_MIN_ROWS, Math.min(TV_MAX_ROWS, configuredTvRows));
            this.effectiveMaxRows = this.ceilingRows;
            this.effectiveMaxItems = computeItemsForRows(this.effectiveMaxRows);
        }

        public void setCeilingRows(int configuredTvRows) {
            this.ceilingRows = Math.max(TV_MIN_ROWS, Math.min(TV_MAX_ROWS, configuredTvRows));
            if (effectiveMaxRows > ceilingRows) {
                effectiveMaxRows = ceilingRows;
                effectiveMaxItems = computeItemsForRows(effectiveMaxRows);
            }
        }

        public void reset() {
            sampleCount = 0;
            highLatencyWindowStreak = 0;
            lowLatencyFrameStreak = 0;
            effectiveMaxRows = ceilingRows;
            effectiveMaxItems = computeItemsForRows(effectiveMaxRows);
            lastP90Ms = 0.0;
        }

        public boolean recordFrameIntervalMs(double dtMs) {
            if (dtMs <= 0.0 || dtMs > 250.0) return false;
            samples[sampleCount++] = dtMs;
            if (sampleCount < WINDOW_FRAMES) return false;
            sampleCount = 0;

            System.arraycopy(samples, 0, scratch, 0, WINDOW_FRAMES);
            // In-place insertion sort (zero allocations)
            for (int i = 1; i < WINDOW_FRAMES; i++) {
                double key = scratch[i];
                int j = i - 1;
                while (j >= 0 && scratch[j] > key) {
                    scratch[j + 1] = scratch[j];
                    j--;
                }
                scratch[j + 1] = key;
            }
            // Nearest-rank P90 of 30 samples = index 26 (27th smallest)
            double p90 = scratch[26];
            lastP90Ms = p90;
            int prevRows = effectiveMaxRows;

            if (p90 > DEGRADE_P90_MS) {
                highLatencyWindowStreak++;
                lowLatencyFrameStreak = 0;
                if (highLatencyWindowStreak >= DEGRADE_STREAK_WINDOWS) {
                    effectiveMaxRows = Math.max(TV_MIN_ROWS, effectiveMaxRows - 2);
                    effectiveMaxItems = computeItemsForRows(effectiveMaxRows);
                    highLatencyWindowStreak = 0;
                }
            } else if (p90 < RECOVER_P90_MS) {
                highLatencyWindowStreak = 0;
                lowLatencyFrameStreak += WINDOW_FRAMES;
                if (lowLatencyFrameStreak >= RECOVER_CONSECUTIVE_FRAMES) {
                    effectiveMaxRows = Math.min(ceilingRows, effectiveMaxRows + 1);
                    effectiveMaxItems = computeItemsForRows(effectiveMaxRows);
                    lowLatencyFrameStreak = 0;
                }
            } else {
                highLatencyWindowStreak = 0;
                lowLatencyFrameStreak = 0;
            }
            return effectiveMaxRows != prevRows;
        }

        private static int computeItemsForRows(int rows) {
            if (rows <= TV_MIN_ROWS) return TV_MIN_ITEMS;
            if (rows >= TV_DEFAULT_ROWS) return TV_DEFAULT_ITEMS;
            return Math.max(TV_MIN_ITEMS, (TV_DEFAULT_ITEMS * rows) / TV_DEFAULT_ROWS);
        }

        public int getEffectiveMaxRows() {
            return effectiveMaxRows;
        }

        public int getEffectiveMaxItems() {
            return effectiveMaxItems;
        }

        public double getLastP90Ms() {
            return lastP90Ms;
        }
    }

    /**
     * Monotonic sub-tick media clock interpolator that re-anchors smoothly whenever {@code
     * playSpeed} changes (e.g. M2 long-press 2.0x boost release -> 1.0x), preventing backward
     * jumps that would trigger {@link LayoutEngine#reset()}.
     */
    public static final class SmoothClock {
        private static final long MAX_TICK_AGE_MS = 500L;
        private int lastRawPos = -1;
        private long tickWallMs;
        private long speedWallMs;
        private double speedBaseMs;
        private long lastShownMs;
        private float playSpeed = 1.0f;

        public void reset() {
            lastRawPos = -1;
        }

        public float getPlaySpeed() {
            return playSpeed;
        }

        public void setPlaySpeed(float speed, int currentRawPos, boolean playing, long wallMs) {
            float clamped = Math.max(0.5f, Math.min(2.0f, speed));
            if (!playing) {
                reset();
            } else if (lastRawPos >= 0) {
                if (needsAnchor(currentRawPos)) {
                    anchor(currentRawPos, wallMs);
                } else if (playSpeed != clamped) {
                    // Preserve the fraction earned at the old rate, but not a fresh 500 ms budget.
                    speedBaseMs = estimate(wallMs);
                    speedWallMs = wallMs;
                }
            }
            playSpeed = clamped;
        }

        private boolean needsAnchor(int raw) {
            // Compare with the last accepted player tick, not the interpolated frame.
            // A small wobble must not rewind active rows or restart the 500 ms interval.
            return lastRawPos < 0 || raw > lastRawPos || raw < lastRawPos - BACKWARD_TOLERANCE_MS;
        }

        private void anchor(int raw, long wallMs) {
            // A late forward tick can hold the last frame, but only the actual player
            // position may anchor the next interval. Never accumulate rounded frames.
            if (lastRawPos < 0 || raw < lastRawPos) lastShownMs = raw;
            lastRawPos = raw;
            speedBaseMs = raw;
            tickWallMs = speedWallMs = wallMs;
        }

        private double estimate(long wallMs) {
            long end = Math.min(wallMs, tickWallMs + MAX_TICK_AGE_MS);
            return speedBaseMs + Math.max(0L, end - speedWallMs) * (double) playSpeed;
        }

        public long sample(int raw, boolean playing, long wallMs) {
            if (!playing) {
                reset();
                return raw;
            }
            if (needsAnchor(raw)) anchor(raw, wallMs);
            lastShownMs = Math.max(lastShownMs, Math.round(estimate(wallMs)));
            return lastShownMs;
        }
    }
}
