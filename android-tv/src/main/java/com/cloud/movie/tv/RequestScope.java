package com.cloud.movie.tv;

import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.util.Set;
import java.util.concurrent.*;

/** Cancellation reaches host-managed sockets, including requests made on the JS thread.
 * Third-party native networking is outside this scope and retains its own timeouts. */
final class RequestScope {
    private static final ThreadLocal<RequestScope> CURRENT = new ThreadLocal<>();
    private static final ExecutorService CLOSER =
            Executors.newFixedThreadPool(
                    2,
                    r -> {
                        Thread t = new Thread(r, "movie-request-close");
                        t.setDaemon(true);
                        return t;
                    });
    final Set<HttpURLConnection> connections =
            java.util.Collections.newSetFromMap(
                    new ConcurrentHashMap<HttpURLConnection, Boolean>());
    final Set<Runnable> cancelListeners =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<Runnable, Boolean>());
    volatile boolean cancelled;
    volatile long deadlineNanos;
    volatile boolean searchFastFail;

    static RequestScope current() {
        return CURRENT.get();
    }

    static void configureSearchBudget(long budgetMs, boolean fastFail) {
        RequestScope scope = CURRENT.get();
        if (scope == null) return;
        scope.searchFastFail = fastFail;
        scope.deadlineNanos =
                budgetMs > 0L
                        ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
                        : 0L;
    }

    static boolean isSearchFastFail() {
        RequestScope scope = CURRENT.get();
        return scope != null && scope.searchFastFail;
    }

    static long remainingBudgetMs() {
        RequestScope scope = CURRENT.get();
        if (scope == null || scope.deadlineNanos <= 0L) return Long.MAX_VALUE;
        long remainingNanos = scope.deadlineNanos - System.nanoTime();
        return remainingNanos <= 0L ? 0L : TimeUnit.NANOSECONDS.toMillis(remainingNanos);
    }

    static int boundedTimeoutMs(int defaultMs, int floorMs) {
        long remaining = remainingBudgetMs();
        if (remaining == Long.MAX_VALUE) return defaultMs;
        int floor = Math.max(150, floorMs);
        if (remaining <= floor) return floor;
        return (int) Math.min(defaultMs, remaining);
    }

    static void checkCurrent() throws InterruptedIOException {
        RequestScope scope = CURRENT.get();
        if (scope != null) scope.check();
        else if (Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Request cancelled");
    }

    static void onCancel(Runnable listener) {
        RequestScope scope = CURRENT.get();
        if (scope != null && listener != null) {
            scope.cancelListeners.add(listener);
            if (scope.cancelled && scope.cancelListeners.remove(listener)) {
                listener.run();
            }
        }
    }

    static void offCancel(Runnable listener) {
        RequestScope scope = CURRENT.get();
        if (scope != null && listener != null) {
            scope.cancelListeners.remove(listener);
        }
    }

    <T> T call(Callable<T> work) throws Exception {
        RequestScope previous = CURRENT.get();
        if (previous == null) {
            Thread.interrupted();
        }
        CURRENT.set(this);
        try {
            check();
            return work.call();
        } finally {
            if (previous == null) {
                CURRENT.remove();
                Thread.interrupted();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    void check() throws InterruptedIOException {
        if (cancelled || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Request cancelled");
    }

    static void attach(HttpURLConnection connection) throws InterruptedIOException {
        RequestScope scope = CURRENT.get();
        if (scope != null) {
            scope.check();
            scope.connections.add(connection);
            if (scope.cancelled) {
                scope.connections.remove(connection);
                CLOSER.execute(connection::disconnect);
                throw new InterruptedIOException("Request cancelled");
            }
        }
    }

    static void detach(HttpURLConnection connection) {
        RequestScope scope = CURRENT.get();
        if (scope != null) scope.connections.remove(connection);
    }

    // Stop new work immediately and close potentially blocking sockets off the UI thread.
    void cancelAsync() {
        cancelled = true;
        CLOSER.execute(this::cancel);
    }

    void cancel() {
        cancelled = true;
        for (HttpURLConnection connection : connections)
            if (connections.remove(connection)) CLOSER.execute(connection::disconnect);
        for (Runnable listener : cancelListeners)
            if (cancelListeners.remove(listener)) {
                try {
                    listener.run();
                } catch (Exception ignored) {
                }
            }
    }

    static Future<?> submit(ExecutorService executor, Runnable work) {
        ScopedTask task = new ScopedTask(new RequestScope(), work, executor);
        executor.execute(task);
        return task;
    }

    private static final class ScopedTask extends FutureTask<Void> {
        private final RequestScope scope;
        private volatile ThreadPoolExecutor pendingPool;

        ScopedTask(RequestScope scope, Runnable work, ExecutorService executor) {
            super(() -> scope.call(Executors.callable(work, null)));
            this.scope = scope;
            if (executor instanceof ThreadPoolExecutor) pendingPool = (ThreadPoolExecutor) executor;
        }

        @Override
        public void run() {
            // Once taken by a worker, this request no longer needs a queue lookup on cancel.
            pendingPool = null;
            super.run();
        }

        @Override
        public boolean cancel(boolean interrupt) {
            if (isDone()) return false;
            // Publish cancellation before interrupting a delegate: catching
            // InterruptedException clears its thread flag and may otherwise let it
            // start a fallback request before FutureTask.cancel returns.
            scope.cancelled = true;
            if (!super.cancel(interrupt)) return false;
            scope.cancel();
            ThreadPoolExecutor pool = pendingPool;
            if (pool != null) {
                pendingPool = null;
                try {
                    pool.remove(this);
                } catch (UnsupportedOperationException ignored) {
                    // A custom queue without removal still gets normal FutureTask cancellation.
                }
            }
            return true;
        }
    }
}
