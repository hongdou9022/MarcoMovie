// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reference-counted deferred destroyer for external spider instances.
 *
 * <p>Active spider calls hold a {@link Lease}. When a source cache evicts or replaces an engine
 * while calls are still in flight, {@link #scheduleDestroy(Object, Runnable)} defers teardown until
 * the last lease closes (or until {@link #DEFAULT_GRACE_MS} elapses for a wedged spider), ensuring
 * teardown runs at most once and never races live spider calls or stalls engine eviction queues.
 */
final class TvSpiderReaper {
    static final long DEFAULT_GRACE_MS = 20_000L;

    private static ThreadPoolExecutor createBoundedDestroyPool() {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        4,
                        4,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(64),
                        r -> {
                            Thread t = new Thread(r, "marco-tv-spider-reaper");
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    static final TvSpiderReaper GLOBAL =
            new TvSpiderReaper(
                    DEFAULT_GRACE_MS,
                    Executors.newSingleThreadScheduledExecutor(
                            r -> {
                                Thread t = new Thread(r, "marco-tv-spider-reaper-timer");
                                t.setDaemon(true);
                                return t;
                            }),
                    createBoundedDestroyPool());

    private static final class IdentityKey {
        final Object target;
        final int hash;

        IdentityKey(Object target) {
            this.target = target;
            this.hash = System.identityHashCode(target);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof IdentityKey && ((IdentityKey) o).target == target;
        }
    }

    private static final class Entry {
        final IdentityKey key;
        int inFlight;
        boolean retiring;
        Runnable destroyAction;
        ScheduledFuture<?> graceFuture;
        final AtomicBoolean destroyDispatched = new AtomicBoolean(false);

        Entry(IdentityKey key) {
            this.key = key;
        }
    }

    final class Lease implements AutoCloseable {
        private final Entry entry;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        Lease(Entry entry) {
            this.entry = entry;
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            if (entry != null) {
                releaseEntry(entry);
            }
        }
    }

    private final Object lock = new Object();
    private final Map<IdentityKey, Entry> entries = new HashMap<>();
    private final long graceMs;
    private final ScheduledExecutorService scheduler;
    private final Executor destroyExecutor;

    TvSpiderReaper(long graceMs, ScheduledExecutorService scheduler, Executor destroyExecutor) {
        this.graceMs = Math.max(10L, graceMs);
        this.scheduler = scheduler;
        this.destroyExecutor = destroyExecutor == null ? Runnable::run : destroyExecutor;
    }

    Lease acquire(Object spider) {
        if (spider == null) return new Lease(null);
        IdentityKey key = new IdentityKey(spider);
        synchronized (lock) {
            Entry entry = entries.get(key);
            if (entry == null) {
                entry = new Entry(key);
                entries.put(key, entry);
            }
            entry.inFlight++;
            return new Lease(entry);
        }
    }

    /**
     * Schedules {@code destroyAction} for {@code spider}.
     *
     * @return {@code true} if teardown was dispatched immediately (no active leases), {@code false}
     *     if deferred until active leases drain (or already scheduled).
     */
    boolean scheduleDestroy(Object spider, Runnable destroyAction) {
        if (spider == null) {
            if (destroyAction != null) {
                dispatchDestroy(destroyAction);
            }
            return true;
        }
        IdentityKey key = new IdentityKey(spider);
        Runnable immediate = null;
        synchronized (lock) {
            Entry entry = entries.get(key);
            if (entry == null || entry.inFlight <= 0) {
                if (entry != null) {
                    if (entry.retiring) {
                        return false;
                    }
                    entry.retiring = true;
                    entries.remove(key);
                    if (entry.graceFuture != null) {
                        entry.graceFuture.cancel(false);
                        entry.graceFuture = null;
                    }
                    if (entry.destroyDispatched.compareAndSet(false, true)) {
                        immediate = destroyAction;
                    }
                } else {
                    immediate = destroyAction;
                }
            } else {
                if (entry.retiring) {
                    return false;
                }
                entry.retiring = true;
                entry.destroyAction = destroyAction;
                if (scheduler != null) {
                    final Entry targetEntry = entry;
                    entry.graceFuture =
                            scheduler.schedule(
                                    () -> onGraceExpired(targetEntry),
                                    graceMs,
                                    TimeUnit.MILLISECONDS);
                }
                return false;
            }
        }
        if (immediate != null) {
            dispatchDestroy(immediate);
        }
        return true;
    }

    private void releaseEntry(Entry entry) {
        Runnable toRun = null;
        ScheduledFuture<?> toCancel = null;
        synchronized (lock) {
            if (entry.inFlight > 0) {
                entry.inFlight--;
            }
            if (entry.inFlight == 0) {
                if (entries.get(entry.key) == entry) {
                    entries.remove(entry.key);
                }
                toCancel = entry.graceFuture;
                entry.graceFuture = null;
                if (entry.retiring && entry.destroyDispatched.compareAndSet(false, true)) {
                    toRun = entry.destroyAction;
                    entry.destroyAction = null;
                }
            }
        }
        if (toCancel != null) {
            toCancel.cancel(false);
        }
        if (toRun != null) {
            dispatchDestroy(toRun);
        }
    }

    private void onGraceExpired(Entry entry) {
        Runnable toRun = null;
        synchronized (lock) {
            if (entries.get(entry.key) == entry) {
                entries.remove(entry.key);
            }
            entry.graceFuture = null;
            if (entry.retiring && entry.destroyDispatched.compareAndSet(false, true)) {
                toRun = entry.destroyAction;
                entry.destroyAction = null;
            }
        }
        if (toRun != null) {
            dispatchDestroy(toRun);
        }
    }

    private void dispatchDestroy(final Runnable action) {
        if (action == null) return;
        try {
            destroyExecutor.execute(
                    () -> {
                        try {
                            action.run();
                        } catch (Throwable ignored) {
                        }
                    });
        } catch (Throwable rejected) {
            try {
                action.run();
            } catch (Throwable ignored) {
            }
        }
    }

    int inFlightCount(Object spider) {
        if (spider == null) return 0;
        synchronized (lock) {
            Entry entry = entries.get(new IdentityKey(spider));
            return entry == null ? 0 : entry.inFlight;
        }
    }

    boolean isRetiring(Object spider) {
        if (spider == null) return false;
        synchronized (lock) {
            Entry entry = entries.get(new IdentityKey(spider));
            return entry != null && entry.retiring;
        }
    }

    int trackedCount() {
        synchronized (lock) {
            return entries.size();
        }
    }

    int pendingDestroyCount() {
        synchronized (lock) {
            int count = 0;
            for (Entry e : entries.values()) {
                if (e.retiring && !e.destroyDispatched.get()) count++;
            }
            return count;
        }
    }
}
