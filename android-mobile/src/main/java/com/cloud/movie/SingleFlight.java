package com.cloud.movie;

import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.*;

/** Share in-progress initialization without holding a global lock during plugin work. */
final class SingleFlight<T> {
    private final ConcurrentHashMap<String, Flight<T>> pending = new ConcurrentHashMap<>();

    private static final class Flight<T> extends FutureTask<T> {
        boolean ownerCancelled;
        Flight<T> retry;

        Flight(Callable<T> factory) {
            super(factory);
        }

        @Override
        protected void setException(Throwable error) {
            // Capture the owner's state before FutureTask wakes unrelated waiters.
            RequestScope scope = RequestScope.current();
            ownerCancelled =
                    Thread.currentThread().isInterrupted() || (scope != null && scope.cancelled);
            super.setException(error);
        }
    }

    private static boolean cancelled(Flight<?> task, Throwable cause) {
        if (cause instanceof InterruptedException || cause instanceof CancellationException)
            return true;
        if (!(cause instanceof InterruptedIOException)
                || cause instanceof SocketTimeoutException
                || cause.getCause() instanceof SocketTimeoutException
                || cause.getCause() instanceof TimeoutException) return false;
        // Some transports surface a read deadline as a plain InterruptedIOException.
        String message = cause.getMessage();
        return cause.getCause() instanceof InterruptedException
                || "Request cancelled".equalsIgnoreCase(message)
                || "interrupted".equalsIgnoreCase(message)
                || (task.ownerCancelled && (message == null || message.isEmpty()));
    }

    private static int remainingMs() throws InterruptedIOException {
        RequestScope.checkCurrent();
        int remaining = RequestScope.remainingBudgetMs();
        if (remaining <= 0) throw new SocketTimeoutException("Request budget exhausted");
        return remaining;
    }

    private static <T> T await(Flight<T> task) throws Exception {
        if (RequestScope.current() == null) return task.get();
        // cancel(false) revokes the scope without interrupting a thread waiting in get().
        while (true) {
            try {
                return task.get(Math.min(remainingMs(), 100), TimeUnit.MILLISECONDS);
            } catch (TimeoutException pending) {
                // Recheck this caller's original deadline and cancellation, never cancel the owner.
            }
        }
    }

    T get(String key, Callable<T> factory) throws Exception {
        Flight<T> previous = null;
        while (true) {
            remainingMs();
            Flight<T> candidate = new Flight<>(factory);
            Flight<T> task;
            if (previous == null) {
                task = pending.putIfAbsent(key, candidate);
            } else {
                // All waiters on this failure share one replacement, even if it finishes
                // before a second waiter wakes up. No plugin code runs under this lock.
                synchronized (previous) {
                    task = previous.retry;
                    if (task == null) {
                        task = pending.putIfAbsent(key, candidate);
                        previous.retry = task == null ? candidate : task;
                    }
                }
            }
            boolean owner = task == null;
            if (owner) {
                task = candidate;
                task.run();
            }
            try {
                T result = owner ? task.get() : await(task);
                remainingMs();
                return result;
            } catch (CancellationException failure) {
                if (owner || previous != null) throw failure;
                previous = task;
            } catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (!owner && previous == null && cancelled(task, cause)) {
                    previous = task;
                    continue;
                }
                if (cause instanceof Exception) throw (Exception) cause;
                if (cause != null)
                    throw new java.io.IOException(
                            "运行环境或扩展异常：" + cause.getClass().getSimpleName(), cause);
                throw new IllegalStateException(failure);
            } finally {
                // A cancelled waiter must not remove an initialization still used by others.
                if (task.isDone()) pending.remove(key, task);
            }
        }
    }
}
