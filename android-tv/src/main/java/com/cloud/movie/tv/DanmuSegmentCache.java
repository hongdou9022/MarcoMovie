// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import com.cloud.movie.tv.DanmuProvider.BlockFilter;
import com.cloud.movie.tv.DanmuProvider.CancellationToken;
import com.cloud.movie.tv.DanmuProvider.DanmuItem;
import com.cloud.movie.tv.DanmuProvider.EpisodeSession;
import com.cloud.movie.tv.DanmuProvider.HttpStatusException;
import java.io.IOException;
import java.util.ArrayList;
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

    interface PlayingWindowListener {
        void onPlayingWindow(int window, CancellationToken token);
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
    // A failed segment must not be requested again on every rendered frame.
    private final LinkedHashMap<Integer, Long> retryAtNanos = new LinkedHashMap<>();
    private final Set<Integer> retried410Windows = new HashSet<>();
    private final AtomicInteger activeTasks = new AtomicInteger(0);

    private String boundEpisodeId = "";
    private EpisodeSession activeSession;
    private CancellationToken openSessionToken;
    private boolean openSessionInFlight;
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
    private boolean showScroll = true, showTop = true, showBottom = true;
    private boolean suspended;
    private PlayingWindowListener playingListener;
    private CancellationToken playingToken;
    private boolean comparing;
    private int playingWindow = -1;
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
    private volatile Throwable lastError;
    private boolean closed = false;

    public DanmuSegmentCache(DanmuProvider provider) {
        this(provider, SEEK_DEBOUNCE_MS);
    }

    public DanmuSegmentCache(DanmuProvider provider, long seekDebounceMs) {
        if (provider == null) throw new IllegalArgumentException("provider required");
        this.provider = provider;
        this.parallelWindows = provider.supportsParallelWindows();
        this.seekDebounceMs = Math.max(0L, seekDebounceMs);
        java.util.concurrent.ThreadPoolExecutor wp =
                new java.util.concurrent.ThreadPoolExecutor(
                        2,
                        2,
                        15L,
                        TimeUnit.SECONDS,
                        new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        new java.util.concurrent.ThreadFactory() {
                            @Override
                            public Thread newThread(Runnable r) {
                                Thread t = new Thread(r, "danmu-seg-worker");
                                t.setDaemon(true);
                                return t;
                            }
                        });
        wp.allowCoreThreadTimeOut(true);
        this.workerPool = wp;
        java.util.concurrent.ScheduledThreadPoolExecutor sp =
                new java.util.concurrent.ScheduledThreadPoolExecutor(
                        1,
                        new java.util.concurrent.ThreadFactory() {
                            @Override
                            public Thread newThread(Runnable r) {
                                Thread t = new Thread(r, "danmu-seg-sched");
                                t.setDaemon(true);
                                return t;
                            }
                        });
        sp.setKeepAliveTime(15L, TimeUnit.SECONDS);
        sp.allowCoreThreadTimeOut(true);
        this.scheduler = sp;
    }

    public static long computeEffectiveMs(long rawPositionMs, long offsetMs) {
        return rawPositionMs + offsetMs;
    }

    public static int computeFetchWindowIndex(long effectiveMs) {
        if (effectiveMs < 0L) return 0;
        return (int) (effectiveMs / WINDOW_DURATION_MS);
    }

    public Throwable getLastError() {
        return lastError;
    }

    public int getKnownTotalCommentCount() {
        synchronized (lock) {
            if (activeSession == null || activeSession.segmented) {
                return -1;
            }
            return activeSession.preloadComments.size();
        }
    }

    public void setListener(Listener listener) {
        synchronized (lock) {
            this.listener = listener;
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
            invalidatePlayingWindowLocked();
            this.filterGeneration++;
            for (WindowEntry entry : windowCache.values()) {
                entry.filteredItems = filterItems(entry.rawItems, next);
            }
            invalidateFastWindowLocked();
        }
    }

    // Hide all types without discarding the selected session, its windows or retry deadlines.
    void setDisplayTypes(boolean scroll, boolean top, boolean bottom) {
        synchronized (lock) {
            if (closed || showScroll == scroll && showTop == top && showBottom == bottom) return;
            showScroll = scroll;
            showTop = top;
            showBottom = bottom;
            invalidatePlayingWindowLocked();
            suspended = !scroll && !top && !bottom;
            if (suspended) {
                seekSequence++;
                seeking = false;
                pendingWindowAfterOpen = -1;
                cancelInFlightLocked(false);
            }
        }
    }

    void setPlayingWindowListener(PlayingWindowListener listener) {
        synchronized (lock) {
            if (closed) return;
            invalidatePlayingWindowLocked();
            playingListener = listener;
        }
    }

    private void invalidatePlayingWindowLocked() {
        if (playingToken != null) playingToken.cancel();
        playingToken = null;
        playingWindow = -1;
        comparing = false;
    }

    void setComparisonPending(CancellationToken token, boolean pending) {
        synchronized (lock) {
            if (token != null && token == playingToken) comparing = pending;
        }
    }

    public void setTimeOffsetMs(long offsetMs) {
        long clamped = Math.max(-30000L, Math.min(30000L, offsetMs));
        synchronized (lock) {
            this.timeOffsetMs = clamped;
        }
    }

    /** Match the renderer's slowest active scroll duration, including after seeking. */
    public void setCommentLifetimeMs(long durationMs) {
        synchronized (lock) {
            long next =
                    Math.max(
                            LayoutEngine.PINNED_DURATION_MS,
                            Math.min(WINDOW_DURATION_MS, durationMs));
            if (commentLifetimeMs == next) return;
            commentLifetimeMs = next;
            backfillForWindow = -1;
        }
    }

    public long getTimeOffsetMs() {
        synchronized (lock) {
            return timeOffsetMs;
        }
    }

    private void resetSessionLocked(String boundEpisodeId) {
        cancelInFlightLocked(true);
        this.bindGeneration++;
        this.boundEpisodeId = boundEpisodeId == null ? "" : boundEpisodeId.trim();
        this.activeSession = null;
        this.lastError = null;
        this.sessionEpoch = 0;
        this.session410RefreshCount = 0;
        this.activeRefreshFlight = null;
        this.retried410Windows.clear();
        this.retryAtNanos.clear();
        this.windowCache.clear();
        invalidateFastWindowLocked();
        this.totalCachedItems = 0;
        this.currentPinnedWindow = 0;
        this.pendingWindowAfterOpen = -1;
        this.seeking = false;
    }

    // Install the exact slice that won the comparison. Never reopen a second source
    // on the UI thread, backfill the previous source's tail or mix two timelines.
    boolean replacePlayingWindow(
            CancellationToken token,
            int window,
            EpisodeSession session,
            List<DanmuItem> raw,
            List<DanmuItem> filtered) {
        synchronized (lock) {
            if (closed
                    || token != playingToken
                    || token.isCancelled()
                    || window != playingWindow
                    || currentPinnedWindow != window
                    || suspended
                    || seeking) return false;
            resetSessionLocked(session.boundEpisodeId);
            activeSession = session;
            currentPinnedWindow = backfillForWindow = window;
            putWindowLocked(window, raw, filtered);
            return true;
        }
    }

    public void bindSession(final String boundEpisodeId) {
        final int gen;
        final CancellationToken token;
        synchronized (lock) {
            if (closed) return;
            resetSessionLocked(boundEpisodeId);
            gen = bindGeneration;
            if (this.boundEpisodeId.isEmpty()) {
                this.openSessionInFlight = false;
                return;
            }
            token = new CancellationToken();
            this.openSessionToken = token;
            this.openSessionInFlight = true;
        }
        activeTasks.incrementAndGet();
        workerPool.execute(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            EpisodeSession session =
                                    provider.openSession(boundEpisodeId.trim(), token);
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
                                lastError = e;
                                l.onError(e.getMessage() == null ? "弹幕会话初始化失败" : e.getMessage());
                            }
                        } finally {
                            finishTask();
                        }
                    }
                });
    }

    // A fresh surface or a seek can enter a window while comments from w-1
    // are still visible. Always request w first, even during async open.
    private void updateBackfillLocked(int w, long effectiveMs, boolean showTail) {
        if (w <= 0 || effectiveMs - (long) w * WINDOW_DURATION_MS >= commentLifetimeMs) {
            backfillForWindow = -1;
        } else if (showTail && backfillForWindow != w) {
            backfillForWindow = w;
            if (windowCache.containsKey(w)) startWindowFetchLocked(w - 1, false, bindGeneration);
        } else if (!showTail && backfillForWindow != w) {
            backfillForWindow = -1;
        }
    }

    // Playback ticks run on the view thread. A prefetched window gets no second
    // onWindowReady callback when the playhead crosses into it.
    public void onPlaybackTick(long rawPositionMs, boolean playing) {
        PlayingWindowListener observer;
        CancellationToken token;
        int window;
        boolean lookahead;
        synchronized (lock) {
            if (closed || suspended || boundEpisodeId.isEmpty()) return;
            long effectiveMs = computeEffectiveMs(rawPositionMs, timeOffsetMs);
            window = computeFetchWindowIndex(effectiveMs);
            lookahead = tickLocked(window, effectiveMs, playing);
            observer = playingListener;
            if (playingToken != null && (!playing || seeking || window != playingWindow))
                invalidatePlayingWindowLocked();
            if (observer == null
                    || !playing
                    || seeking
                    || playingToken != null
                    || !windowCache.containsKey(window)) {
                if (lookahead) prefetchLocked(window);
                return;
            }
            playingWindow = window;
            token = playingToken = new CancellationToken();
        }
        // A seek can enter a warm window past the prefetch threshold. Let the
        // current source comparison claim priority before scheduling w+1.
        observer.onPlayingWindow(window, token);
        if (lookahead)
            synchronized (lock) {
                if (token == playingToken) prefetchLocked(window);
            }
    }

    private boolean tickLocked(int w, long effectiveMs, boolean playing) {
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
                return false;
            }
        }
        currentPinnedWindow = w;
        evictIfNeededLocked();
        if (seeking) return false;

        if (activeSession == null) {
            pendingWindowAfterOpen = w;
            return false;
        }
        if (!windowCache.containsKey(w) && !inFlightWindows.containsKey(w)) {
            startWindowFetchLocked(w, false, bindGeneration);
        }
        long windowStartMs = (long) w * WINDOW_DURATION_MS;
        return playing && effectiveMs >= windowStartMs + PREFETCH_OFFSET_MS;
    }

    private void prefetchLocked(int w) {
        if (comparing && !playingToken.isCancelled()) return;
        // A serial reader must finish the current request first.
        if (!parallelWindows && inFlightWindows.containsKey(w)) return;
        int nextW = w + 1;
        if (activePrefetchWindow == -1
                && !windowCache.containsKey(nextW)
                && !inFlightWindows.containsKey(nextW)) {
            startWindowFetchLocked(nextW, true, bindGeneration);
        }
    }

    public void onSeekInitiated() {
        synchronized (lock) {
            if (closed || suspended) return;
            seeking = true;
            seekSequence++;
            cancelInFlightLocked(false);
        }
    }

    public void onSeekSettled(final long targetRawPositionMs) {
        final long seq;
        final int gen;
        synchronized (lock) {
            if (closed || suspended) return;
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
                                currentPinnedWindow = targetW;
                                evictIfNeededLocked();
                                updateBackfillLocked(targetW, effectiveMs, true);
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

    /**
     * Zero-allocation snapshot helper for {@link DanmakuView#onDraw}: clears {@code reusableOut}
     * and populates pre-filtered active items from {@code w - 1} and {@code w} in chronological
     * order without per-frame regex/string matching or {@link Integer} boxing past 64 minutes.
     */
    public void fillVisibleWindowSnapshot(long rawPositionMs, List<DanmuItem> reusableOut) {
        reusableOut.clear();
        final long effectiveMs;
        final long lifetimeMs;
        final List<DanmuItem> prevItems;
        final List<DanmuItem> currItems;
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
        if (suspended || activeSession == null || windowIndex < 0) return;
        if (windowCache.containsKey(windowIndex) || inFlightWindows.containsKey(windowIndex))
            return;
        Long retryAt = retryAtNanos.get(windowIndex);
        if (retryAt != null && System.nanoTime() - retryAt < 0) return;
        retryAtNanos.remove(windowIndex);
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
                                    l = listener;
                                }
                            }
                            if (l != null) {
                                l.onWindowReady(windowIndex, items.size());
                            }
                        } catch (Exception e) {
                            Listener l;
                            synchronized (lock) {
                                if (closed || gen != bindGeneration || token.isCancelled()) return;
                                long retry =
                                        e instanceof HttpStatusException
                                                ? ((HttpStatusException) e).retryAfterMs
                                                : 0L;
                                long delay = Math.max(5000L, Math.min(300000L, retry));
                                retryAtNanos.put(
                                        windowIndex,
                                        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delay));
                                if (retryAtNanos.size() > 16)
                                    retryAtNanos.remove(retryAtNanos.keySet().iterator().next());
                                l = currentPinnedWindow == windowIndex ? listener : null;
                            }
                            if (l != null) {
                                lastError = e;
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
                                            && currentPinnedWindow == windowIndex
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

    /** Sorted, deduplicated rows from a single half-open window spanning multiple parts. */
    static List<DanmuItem> sampleMergedWindow(List<DanmuItem> ordered, long startMs) {
        return sampleWindow(ordered, startMs, MAX_WINDOW_ITEMS);
    }

    static List<DanmuItem> sampleWindow(List<DanmuItem> ordered, long startMs, int limit) {
        if (ordered.size() <= limit) return boundWindowItems(ordered);
        // Share the budget across occupied seconds. Return unused places from sparse seconds
        // to dense ones, then sample each second once, preserving both ends where possible.
        int[] sizes = new int[WINDOW_DURATION_MS / 1000];
        for (DanmuItem row : ordered) sizes[(int) ((row.timeMs - startMs) / 1000)]++;
        int[] quotas = new int[sizes.length];
        int left = limit;
        while (left > 0) {
            for (int i = 0; i < sizes.length && left > 0; i++) {
                if (quotas[i] < sizes[i]) {
                    quotas[i]++;
                    left--;
                }
            }
        }
        List<DanmuItem> sample = new ArrayList<>(limit);
        int offset = 0;
        for (int s = 0; s < sizes.length; s++) {
            if (sizes[s] > 0) sampleSecond(ordered, offset, sizes[s], quotas[s], sample);
            offset += sizes[s];
        }
        return Collections.unmodifiableList(sample);
    }

    private static void sampleSecond(
            List<DanmuItem> rows, int start, int count, int take, List<DanmuItem> out) {
        int end = start + count;
        int distinct = 1;
        for (int i = start + 1; i < end && distinct <= take; i++) {
            if (rows.get(i).timeMs != rows.get(i - 1).timeMs) distinct++;
        }
        if (distinct > take || distinct == 1) {
            for (int i = 0; i < take; i++) {
                out.add(rows.get(start + i * (count - 1) / Math.max(1, take - 1)));
            }
            return;
        }
        // Enough places for every timestamp. Don't let a burst at the same
        // millisecond displace a lone row between the burst and the endpoint.
        int left = take - distinct;
        int duplicates = count - distinct;
        for (int i = start; i < end; ) {
            int next = i + 1;
            while (next < end && rows.get(next).timeMs == rows.get(i).timeMs) next++;
            int span = next - i - 1;
            int extra = duplicates == 0 ? 0 : left * span / duplicates;
            int first = next == end ? next - extra - 1 : i;
            for (int j = first; j <= first + extra; j++) out.add(rows.get(j));
            left -= extra;
            duplicates -= span;
            i = next;
        }
    }

    static List<DanmuItem> boundWindowItems(List<DanmuItem> items) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        if (items.size() > MAX_WINDOW_ITEMS) {
            // Sample the ordered window, retaining both endpoints on a dense custom source.
            List<DanmuItem> sample = new ArrayList<>(MAX_WINDOW_ITEMS);
            long last = items.size() - 1L;
            for (int i = 0; i < MAX_WINDOW_ITEMS; i++) {
                sample.add(items.get((int) (i * last / (MAX_WINDOW_ITEMS - 1))));
            }
            return Collections.unmodifiableList(sample);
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
        invalidatePlayingWindowLocked();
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
            // A settled seek clears its timer and submits the window under this lock.
            // Observe both together so an idle poll cannot miss the handoff.
            return activeTasks.get() > 0
                    || (pendingSeekFuture != null && !pendingSeekFuture.isDone());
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

    int currentWindowCount() {
        synchronized (lock) {
            WindowEntry entry = windowCache.get(currentPinnedWindow);
            if (closed || suspended || entry == null) return -1;
            return enabledCount(
                    entry.filteredItems,
                    0,
                    entry.filteredItems.size(),
                    BlockFilter.EMPTY,
                    showScroll,
                    showTop,
                    showBottom);
        }
    }

    boolean isCurrentWindow(int windowIndex) {
        synchronized (lock) {
            return !closed && currentPinnedWindow == windowIndex;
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
            playingListener = null;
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
        public int lane;
        public long startMs;
        public long durationMs;
        public float widthPx;
        public double velocityPxPerMs;
        public float x;
        public float y;
        private boolean countedVisible;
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
        public static final long MOBILE_BASE_SCROLL_MS = 7600L;
        public static final long TV_BASE_SCROLL_MS = 8200L;
        // Two bounded 30-second windows can expose 3,000 candidates at once. Remember rejected
        // IDs across that entire feed so a dense burst is never measured/filtered every frame.
        private static final int DROPPED_RING_SIZE = 4096;
        private static final int DROPPED_TABLE_SIZE = 8192;

        private final double[] entryClearTimeMs = new double[MAX_SUPPORTED_LANES];
        private final long[] tailExitTimeMs = new long[MAX_SUPPORTED_LANES];
        private final long[] topPinnedUntilMs = new long[MAX_SUPPORTED_LANES];
        private final long[] bottomPinnedUntilMs = new long[MAX_SUPPORTED_LANES];
        private final ActiveSlot[] slots = new ActiveSlot[MAX_ACTIVE_SLOTS];
        private final ActiveSlot[] loneScroll = new ActiveSlot[MAX_SUPPORTED_LANES];
        private final PinRetry topRetry = new PinRetry();
        private final PinRetry bottomRetry = new PinRetry();

        // One opportunity per edge, with no reservation. Keep the original four-second deadline.
        private static final long MAX_PIN_WAIT_MS = PINNED_DURATION_MS - 1500L;

        private static final class PinRetry {
            DanmuItem item;
            long readyMs;
            float width;

            void expire(long now, boolean enabled) {
                if (item != null && (!enabled || now - item.timeMs > MAX_PIN_WAIT_MS)) item = null;
            }
        }

        private final String[] droppedIds = new String[DROPPED_RING_SIZE];
        private final String[] droppedTable = new String[DROPPED_TABLE_SIZE];

        private int droppedCursor = 0;
        private int activeCount = 0;
        private long visibleAdmissions;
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
            float clampedArea = Math.max(0.10f, Math.min(1.0f, area));
            float available = Math.max(0f, viewHeightPx - Math.max(0f, topInsetPx));
            // Subtitle protection constrains only rows whose viewport area reaches it.
            float clear = available - Math.max(0f, bottomSafeInsetPx);
            if (clear < fontSizePx * LINE_HEIGHT_FACTOR) return 0;
            float usableH = Math.min(available * clampedArea, clear);
            int computed = (int) Math.floor(usableH / (fontSizePx * LINE_HEIGHT_FACTOR));
            return Math.max(MIN_ROWS, Math.min(cap, computed));
        }

        public static long computeScrollDurationMs(boolean isTv, float speedMultiplier) {
            float mult = Math.max(0.30f, Math.min(2.50f, speedMultiplier));
            long base = isTv ? TV_BASE_SCROLL_MS : MOBILE_BASE_SCROLL_MS;
            return Math.max(2500L, Math.round(base / mult));
        }

        static int outlineRgb(int rgb) {
            int r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
            return 299 * r + 587 * g + 114 * b < 105000 ? 0xffffff : 0;
        }

        public static float computeStrokeWidthPx(float fontSizePx, float density) {
            return Math.max(1f, Math.min(2.4f * Math.max(1f, density), fontSizePx * 0.12f));
        }

        private void freeRow(int row) {
            topPinnedUntilMs[row] = bottomPinnedUntilMs[row] = Long.MIN_VALUE;
            clearScroll(row);
        }

        private void clearScroll(int row) {
            entryClearTimeMs[row] = Double.NEGATIVE_INFINITY;
            tailExitTimeMs[row] = Long.MIN_VALUE;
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
            slot.velocityPxPerMs = (viewWidth + (double) width) / duration;
            slot.countedVisible = false;
        }

        public void reset() {
            trimWaiting(0);
            topRetry.item = bottomRetry.item = null;
            for (int i = 0; i < MAX_SUPPORTED_LANES; i++) freeRow(i);
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                slots[i].active = false;
                slots[i].id = null;
                slots[i].text = null;
            }
            for (int i = 0; i < DROPPED_RING_SIZE; i++) {
                droppedIds[i] = null;
            }
            java.util.Arrays.fill(droppedTable, null);
            droppedCursor = 0;
            activeCount = 0;
            visibleAdmissions = 0;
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
                int blockedLanes) {
            int rows = Math.max(MIN_ROWS, Math.min(MAX_SUPPORTED_LANES, maxRows));
            double travelPx = viewWidthPx + (double) textWidthPx;
            double travelLimit = (viewWidthPx - (double) CLEARANCE_PX) * durationMs;
            for (int r = 0; r < rows; r++) {
                if ((blockedLanes & (1 << r)) != 0) continue;
                if ((double) startMs < entryClearTimeMs[r]) continue;
                // The gap is linear. At the previous tail's actual exit, the new head
                // must still be at x >= CLEARANCE_PX. Compare before dividing by duration.
                if (tailExitTimeMs[r] > startMs
                        && (tailExitTimeMs[r] - startMs) * travelPx > travelLimit) continue;
                entryClearTimeMs[r] =
                        startMs + (textWidthPx + (double) CLEARANCE_PX) * durationMs / travelPx;
                tailExitTimeMs[r] = startMs + durationMs;
                return r;
            }
            return -1;
        }

        public int allocateTopLane(long startMs, int maxRows) {
            return allocatePinnedLane(startMs, maxRows, false, 0);
        }

        public int allocateBottomLane(long startMs, int maxRows) {
            return allocatePinnedLane(startMs, maxRows, true, 0);
        }

        private int allocatePinnedLane(
                long startMs, int maxRows, boolean bottom, int blockedLanes) {
            int rows = Math.max(MIN_ROWS, Math.min(MAX_SUPPORTED_LANES, maxRows));
            long[] occupied = bottom ? bottomPinnedUntilMs : topPinnedUntilMs;
            for (int offset = 0; offset < rows; offset++) {
                int r = bottom ? rows - 1 - offset : offset;
                if ((blockedLanes & (1 << r)) == 0 && startMs >= occupied[r]) {
                    occupied[r] = startMs + PINNED_DURATION_MS;
                    return r;
                }
            }
            return -1;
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
         * arriving danmu is evaluated AT MOST ONCE on entry and recorded in {@code droppedIds}.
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
            // A transient toolbar must not restart the comment stream or the visible counter.
            // Hard limits also apply to active slots. P90 changes only affect new admissions.
            int physicalRows =
                    computeMaxRows(
                            viewH,
                            topInsetPx,
                            bottomSafeInsetPx,
                            area,
                            fontSizePx,
                            MAX_SUPPORTED_LANES);
            // The legacy one-row minimum for scrolling may exceed a tiny selected area.
            // A stationary comment needs a whole row inside the user's band.
            if (physicalRows == 1
                    && (viewH - Math.max(0f, topInsetPx)) * Math.max(.10f, area)
                            < fontSizePx * LINE_HEIGHT_FACTOR) {
                showTop = showBottom = false;
            }
            int maxRows = Math.min(Math.max(MIN_ROWS, platformRowCap), physicalRows);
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

            // 1. Expire finished or mode-disabled slots in place
            int count = 0;
            boolean hasPins = false;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                ActiveSlot slot = slots[i];
                if (!slot.active) continue;
                long age = effectiveMs - slot.startMs;
                boolean modeDisabled =
                        (slot.mode == 1 && !showScroll)
                                || (slot.mode == 5 && !showTop)
                                || (slot.mode == 4 && !showBottom);
                if (modeDisabled
                        || slot.lane >= physicalRows
                        || age < 0L
                        || age >= slot.durationMs) {
                    if (slot.lane >= physicalRows) {
                        freeRow(slot.lane);
                        if (age >= 0 && age < slot.durationMs) recordDropped(slot.id);
                    }
                    slot.active = false;
                    slot.id = null;
                    slot.text = null;
                } else {
                    if (slot.mode != 1) hasPins = true;
                    count++;
                }
            }
            activeCount = count;

            // 2. Admit newly arrived candidates
            topRetry.expire(effectiveMs, showTop && physicalRows > 0);
            bottomRetry.expire(effectiveMs, showBottom && physicalRows > 0);
            int itemCap = Math.max(1, Math.min(MAX_ACTIVE_SLOTS, maxOnScreenItems));
            boolean hasEntryFilter = entryBlockFilter != null && !entryBlockFilter.isEmpty();
            // Never refill a burst once frame pacing has reduced the item budget.
            boolean allowBurst =
                    showScroll
                            && maxRows > 0
                            && !hasEntryFilter
                            && itemCap >= FramePacingMonitor.TV_DEFAULT_ITEMS;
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
            if (physicalRows != 0 && candidates != null) {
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
                    PinRetry pending = mode == 4 ? bottomRetry : mode == 5 ? topRetry : null;
                    long duration = pending != null ? PINNED_DURATION_MS : scrollDurationMs;
                    if (age >= duration) continue;

                    int lane;
                    long startMs = item.timeMs;
                    float widthPx;
                    // The snapshot reuses immutable items. Only retry if the original item is
                    // still in this filtered feed. Its ID is already in the rejection table.
                    if (pending != null && pending.item == item) {
                        if (effectiveMs < pending.readyMs) continue;
                        pending.item = null;
                        if (activeCount >= itemCap) continue;
                        widthPx = pending.width;
                        lane = admitPin(item, widthPx, viewW, maxRows, effectiveMs, null);
                        if (lane < 0) continue;
                        // The slot starts now, so even a small clock rewind cannot draw it
                        // before the gap. Keep the original item's end time.
                        startMs = effectiveMs;
                        duration -= age;
                    } else {
                        if (isTrackedOrDropped(item.id)) continue;
                        if ((hasEntryFilter && entryBlockFilter.isBlocked(item.text))
                                || activeCount >= itemCap) {
                            recordDropped(item.id);
                            continue;
                        }
                        widthPx = measurer.measureWidth(item.text);
                        if (!(widthPx > 0f)) {
                            recordDropped(item.id);
                            continue;
                        }
                        if (pending != null) {
                            lane =
                                    admitPin(
                                            item,
                                            widthPx,
                                            viewW,
                                            maxRows,
                                            startMs,
                                            age <= MAX_PIN_WAIT_MS ? pending : null);
                        } else {
                            int blockedLanes =
                                    hasPins
                                            ? pinsBlockingScroll(
                                                    item.timeMs, widthPx, viewW, duration)
                                            : 0;
                            lane =
                                    allocateScrollLane(
                                            item.timeMs,
                                            viewW,
                                            widthPx,
                                            duration,
                                            maxRows,
                                            blockedLanes);
                        }
                        if (lane < 0) {
                            if (tied && allowBurst) deferScroll(item, widthPx, age, maxRows);
                            recordDropped(item.id);
                            continue;
                        }
                    }
                    ActiveSlot free = findFreeSlot();
                    if (free == null) {
                        recordDropped(item.id);
                        continue;
                    }
                    fillSlot(free, item, lane, widthPx, startMs, duration, viewW);
                    if (mode != 1) hasPins = true;
                    activeCount++;
                }
            }

            // Only reuse the exact immutable items that survived this frame's filtering.
            if (seen != queued) {
                trimWaiting(0);
            } else if (queued > 0
                    && activeCount < itemCap
                    && !hasPins
                    && topRetry.item == null
                    && bottomRetry.item == null) {
                retryScrolls(effectiveMs, viewW, maxRows, itemCap, scrollDurationMs);
            }

            // 3. Update draw coordinates for active slots
            float lineHeightPx = fontSizePx * LINE_HEIGHT_FACTOR;
            float baselineOffsetPx = fontSizePx * 0.22f;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                ActiveSlot slot = slots[i];
                if (!slot.active) continue;
                long age = effectiveMs - slot.startMs;
                if (slot.mode == 5) {
                    slot.x = (viewW - slot.widthPx) * 0.5f;
                    slot.y = topInsetPx + (slot.lane + 1) * lineHeightPx - baselineOffsetPx;
                } else if (slot.mode == 4) {
                    slot.x = (viewW - slot.widthPx) * 0.5f;
                    slot.y = topInsetPx + (slot.lane + 1) * lineHeightPx - baselineOffsetPx;
                } else {
                    slot.x = (float) (viewW - slot.velocityPxPerMs * age);
                    slot.y = topInsetPx + (slot.lane + 1) * lineHeightPx - baselineOffsetPx;
                }
                if (!slot.countedVisible
                        && slot.x < viewW
                        && slot.x + slot.widthPx > 0
                        && slot.y > 0
                        && slot.y < viewH) {
                    slot.countedVisible = true;
                    visibleAdmissions++;
                }
            }
            lastEffectiveMs = effectiveMs;
            return activeCount;
        }

        // Use the normal free/shared row first. On a burst or seek, a scroll allocated earlier
        // in this step hasn't been drawn yet. Only a sole occupant can safely give up its row
        // without reconstructing scroll history. Never displace a second roll for the same mode.
        private int admitPin(
                DanmuItem pin,
                float width,
                int viewW,
                int maxRows,
                long visibleFrom,
                PinRetry pending) {
            int blocked = 0, seen = 0, single = 0;
            boolean alreadyPresent = false;
            double space = (viewW - width) * .5 - CLEARANCE_PX;
            for (int i = 0, left = activeCount; i < MAX_ACTIVE_SLOTS && left > 0; i++) {
                ActiveSlot slot = slots[i];
                if (!slot.active) continue;
                left--;
                int bit = 1 << slot.lane;
                if (slot.mode == pin.mode) alreadyPresent = true;
                if ((seen & bit) == 0 && slot.mode == 1) {
                    loneScroll[slot.lane] = slot;
                    single |= bit;
                } else {
                    single &= ~bit;
                }
                seen |= bit;
                if (slot.mode != 1
                        || !passesOutsidePin(
                                slot.startMs,
                                slot.durationMs,
                                slot.velocityPxPerMs,
                                visibleFrom,
                                pin.timeMs + PINNED_DURATION_MS,
                                space)) blocked |= bit;
            }
            boolean bottom = pin.mode == 4;
            int lane = allocatePinnedLane(pin.timeMs, maxRows, bottom, blocked);
            if (lane >= 0 || alreadyPresent || single == 0 || pending == null) return lane;
            long earliest = Long.MAX_VALUE;
            int provisional = 0;
            for (int r = 0; r < maxRows; r++) {
                if ((single & (1 << r)) == 0) continue;
                ActiveSlot scroll = loneScroll[r];
                if (!scroll.countedVisible && scroll.startMs > lastEffectiveMs) {
                    provisional |= 1 << r;
                    continue;
                }
                // The tail moves monotonically left. Predict the first clear millisecond,
                // then recheck the entire remaining hold once in case another roll arrived.
                if (pending.item == null) {
                    long clear =
                            scroll.startMs
                                    + scroll.durationMs
                                    - (long) (Math.max(0, space) / scroll.velocityPxPerMs);
                    earliest = Math.min(earliest, clear);
                }
            }
            if (provisional != 0) {
                lane = allocatePinnedLane(pin.timeMs, maxRows, bottom, ~provisional);
                if (lane >= 0) {
                    ActiveSlot scroll = loneScroll[lane];
                    recordDropped(scroll.id);
                    scroll.active = false;
                    scroll.id = scroll.text = null;
                    activeCount--;
                    clearScroll(lane);
                    return lane;
                }
            }
            if (earliest <= pin.timeMs + MAX_PIN_WAIT_MS) {
                pending.item = pin;
                pending.readyMs = earliest;
                pending.width = width;
            }
            return -1;
        }

        private int pinsBlockingScroll(long start, float width, int viewW, long duration) {
            int mask = 0;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                ActiveSlot slot = slots[i];
                if (!slot.active || slot.mode == 1) continue; // Scroll allocator handles catch-up.
                double speed = (viewW + (double) width) / duration;
                if (!passesOutsidePin(
                        start,
                        duration,
                        speed,
                        slot.startMs,
                        slot.startMs + slot.durationMs,
                        (viewW - slot.widthPx) * .5 - CLEARANCE_PX)) mask |= 1 << slot.lane;
            }
            return mask;
        }

        // Check the nearest approach at either end of the visible interval.
        private static boolean passesOutsidePin(
                long start,
                long travel,
                double speed,
                long visibleFrom,
                long pinEnd,
                double space) {
            return (pinEnd - start) * speed <= space
                    || (start + travel - visibleFrom) * speed <= space;
        }

        public ActiveSlot[] getSlots() {
            return slots;
        }

        public int getActiveCount() {
            return activeCount;
        }

        /** First visible frame per admission; reset/seek/re-layout may count the same ID again. */
        public long getVisibleAdmissions() {
            return visibleAdmissions;
        }

        public void purgeBlocked(BlockFilter filter) {
            trimWaiting(0);
            topRetry.item = bottomRetry.item = null;
            if (filter == null || filter.isEmpty()) return;
            int remaining = 0;
            for (int i = 0; i < MAX_ACTIVE_SLOTS; i++) {
                ActiveSlot s = slots[i];
                if (!s.active) continue;
                if (filter.isBlocked(s.text)) {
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
            for (int i = 0; i < DROPPED_RING_SIZE; i++) {
                droppedIds[i] = null;
            }
            java.util.Arrays.fill(droppedTable, null);
            droppedCursor = 0;
        }

        private boolean wasDropped(String id) {
            int bucket = droppedBucket(id);
            while (droppedTable[bucket] != null) {
                if (id.equals(droppedTable[bucket])) return true;
                bucket = (bucket + 1) & (DROPPED_TABLE_SIZE - 1);
            }
            return false;
        }

        private boolean isTrackedOrDropped(String id) {
            if (id == null) return false;
            if (wasDropped(id)) return true;
            for (int i = 0, left = activeCount; i < MAX_ACTIVE_SLOTS && left > 0; i++) {
                ActiveSlot s = slots[i];
                if (!s.active) continue;
                left--;
                if (id.equals(s.id)) return true;
            }
            return false;
        }

        private void recordDropped(String id) {
            // A retried scroll or pin may later lose its row. Don't put its ID
            // in the ring twice or evict its lookup entry early on wraparound.
            if (id == null || wasDropped(id)) return;
            String evicted = droppedIds[droppedCursor];
            if (evicted != null) removeDropped(evicted);
            droppedIds[droppedCursor] = id;
            droppedCursor = (droppedCursor + 1) % DROPPED_RING_SIZE;
            int bucket = droppedBucket(id);
            while (droppedTable[bucket] != null) {
                bucket = (bucket + 1) & (DROPPED_TABLE_SIZE - 1);
            }
            droppedTable[bucket] = id;
        }

        private static int droppedBucket(String id) {
            int hash = id.hashCode();
            return (hash ^ (hash >>> 16)) & (DROPPED_TABLE_SIZE - 1);
        }

        private void removeDropped(String id) {
            int hole = droppedBucket(id);
            while (droppedTable[hole] != null && !id.equals(droppedTable[hole])) {
                hole = (hole + 1) & (DROPPED_TABLE_SIZE - 1);
            }
            if (droppedTable[hole] == null) return;
            // Backward-shift deletion preserves probe chains without tombstones or allocations.
            int next = (hole + 1) & (DROPPED_TABLE_SIZE - 1);
            while (droppedTable[next] != null) {
                int home = droppedBucket(droppedTable[next]);
                if (((next - home) & (DROPPED_TABLE_SIZE - 1))
                        >= ((next - hole) & (DROPPED_TABLE_SIZE - 1))) {
                    droppedTable[hole] = droppedTable[next];
                    hole = next;
                }
                next = (next + 1) & (DROPPED_TABLE_SIZE - 1);
            }
            droppedTable[hole] = null;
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
     * Two slow 30-frame windows drop two rows. Six smooth windows recover one.
     * Thresholds follow slower HDMI modes, including 24 Hz film and 50 Hz TV.
     */
    public static final class FramePacingMonitor {
        public static final int WINDOW_FRAMES = 30;
        public static final double DEGRADE_P90_MS = 20.0;
        public static final double RECOVER_P90_MS = 18.0;
        public static final int DEGRADE_STREAK_WINDOWS = 2;
        public static final int RECOVER_CONSECUTIVE_FRAMES = 180;
        public static final int TV_MIN_ROWS = 1;
        public static final int TV_DEFAULT_ROWS = 10;
        public static final int TV_MAX_ROWS = 12;
        public static final int TV_MIN_ITEMS = 20;
        public static final int TV_DEFAULT_ITEMS = 64;
        private double frameScale = 1.0;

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
            int limit = Math.max(TV_MIN_ROWS, Math.min(TV_MAX_ROWS, configuredTvRows));
            if (ceilingRows == limit) return;
            ceilingRows = limit;
            reset();
        }

        public void setDisplayRefreshRate(float hz) {
            double scale = hz >= 23f && hz < 60f ? 60.0 / hz : 1.0;
            if (Math.abs(frameScale - scale) < 0.01) return;
            frameScale = scale;
            reset();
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

            if (p90 > DEGRADE_P90_MS * frameScale) {
                highLatencyWindowStreak++;
                lowLatencyFrameStreak = 0;
                if (highLatencyWindowStreak >= DEGRADE_STREAK_WINDOWS) {
                    int adaptiveFloor = Math.min(ceilingRows, 2);
                    effectiveMaxRows = Math.max(adaptiveFloor, effectiveMaxRows - 2);
                    effectiveMaxItems = computeItemsForRows(effectiveMaxRows);
                    highLatencyWindowStreak = 0;
                }
            } else if (p90 < RECOVER_P90_MS * frameScale) {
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
            return Math.max(TV_MIN_ITEMS, Math.min(TV_DEFAULT_ITEMS, rows * 8));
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
        private static final long MAX_INTERPOLATION_MS = 500L;
        private int lastRawPos = -1;
        private double interpolatedMs;
        private long remainingWallMs;
        private long lastShownMs = -1L;
        private long lastSampleWallMs = 0L;
        private float playSpeed = 1.0f;

        public void reset() {
            lastRawPos = -1;
            interpolatedMs = 0;
            remainingWallMs = 0;
            lastShownMs = -1L;
            lastSampleWallMs = 0L;
        }

        public float getPlaySpeed() {
            return playSpeed;
        }

        public void setPlaySpeed(float speed, int currentRawPos, boolean playing, long wallMs) {
            float clamped = Math.max(0.5f, Math.min(2.0f, speed));
            // Finish the previous speed's interval without restarting a frozen tick.
            if (lastRawPos >= 0) sample(currentRawPos, playing, wallMs);
            playSpeed = clamped;
        }

        public long sample(int raw, boolean playing, long wallMs) {
            if (!playing) {
                reset();
                return raw;
            }
            // Compare raw ticks, not the interpolated position. A small backwards
            // wobble after a stall must not look like a seek and replay active rows.
            boolean rewind = raw < lastRawPos - BACKWARD_TOLERANCE_MS;
            if (lastRawPos < 0 || raw > lastRawPos || rewind) {
                interpolatedMs = raw;
                remainingWallMs = MAX_INTERPOLATION_MS;
                lastShownMs = rewind ? raw : Math.max(lastShownMs, raw);
                lastRawPos = raw;
                lastSampleWallMs = wallMs;
                return lastShownMs;
            }
            // Keep fractional time between draws. Round only for display, and hold
            // the previous position if a fresh player tick has not caught up yet.
            long elapsed = Math.max(0L, Math.min(remainingWallMs, wallMs - lastSampleWallMs));
            lastSampleWallMs += elapsed;
            remainingWallMs -= elapsed;
            interpolatedMs += elapsed * (double) playSpeed;
            lastShownMs = Math.max(lastShownMs, Math.round(interpolatedMs));
            return lastShownMs;
        }
    }
}
