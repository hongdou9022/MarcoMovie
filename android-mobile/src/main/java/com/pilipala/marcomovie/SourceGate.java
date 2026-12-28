package com.pilipala.marcomovie;

import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

/** Per-instance serialization with interruptible waits, foreground preference, and wedged-call recovery. */
final class SourceGate {
    private static final ThreadLocal<long[]> TIMING = new ThreadLocal<>();
    private static final ConcurrentHashMap<Thread, SourceGate> ACTIVE_GATES =
            new ConcurrentHashMap<>();

    static <T> T measured(long[] result, Callable<T> work) throws Exception {
        long[] previous = TIMING.get();
        TIMING.set(result);
        try {
            return work.call();
        } finally {
            if (previous == null) TIMING.remove();
            else TIMING.set(previous);
        }
    }

    static void markWedged(Thread thread) {
        if (thread == null) return;
        SourceGate gate = ACTIVE_GATES.get(thread);
        if (gate != null) gate.tripWedged(thread);
    }

    private static final long CANCEL_UNWIND_GRACE_NANOS = 3_500_000_000L;
    private static final long NON_URGENT_PREEMPT_NANOS = 1_800_000_000L;

    private boolean occupied;
    private int foreground;
    private Thread holder;
    private boolean holderUrgent;
    private RequestScope holderScope;
    private long cancelledAtNanos;
    private volatile boolean wedged;

    boolean isWedged() {
        return wedged;
    }

    synchronized void tripWedged(Thread expectedHolder) {
        if (occupied && (expectedHolder == null || holder == expectedHolder)) {
            wedged = true;
            notifyAll();
        }
    }

    private synchronized void noteHolderScopeCancelled(Thread expectedHolder) {
        if (occupied && (expectedHolder == null || holder == expectedHolder)) {
            if (cancelledAtNanos == 0L) {
                cancelledAtNanos = System.nanoTime();
            }
            notifyAll();
        }
    }

    <T> T call(boolean urgent, Callable<T> task) throws Exception {
        long queued = System.nanoTime();
        Thread current = Thread.currentThread();
        RequestScope scopeToPreempt = null;
        synchronized (this) {
            if (urgent) foreground++;
            try {
                while (occupied || (!urgent && foreground > 0)) {
                    if (wedged) throw new IOException("来源请求尚未结束，请稍后重试或重新加载订阅");
                    if (occupied && cancelledAtNanos != 0L) {
                        long sinceCancel = System.nanoTime() - cancelledAtNanos;
                        long grace = urgent ? CANCEL_UNWIND_GRACE_NANOS : 800_000_000L;
                        if (sinceCancel >= grace) {
                            wedged = true;
                            notifyAll();
                            throw new IOException("来源请求尚未结束，请稍后重试或重新加载订阅");
                        }
                        wait(120L);
                        continue;
                    }
                    if (urgent
                            && occupied
                            && !holderUrgent
                            && holderScope != null
                            && !holderScope.cancelled) {
                        long waited = System.nanoTime() - queued;
                        if (waited >= NON_URGENT_PREEMPT_NANOS) {
                            scopeToPreempt = holderScope;
                            if (cancelledAtNanos == 0L) {
                                cancelledAtNanos = System.nanoTime();
                            }
                            break;
                        }
                        long remMs =
                                Math.max(50L, (NON_URGENT_PREEMPT_NANOS - waited) / 1_000_000L);
                        wait(Math.min(250L, remMs));
                        continue;
                    }
                    wait();
                }
                if (scopeToPreempt == null) {
                    if (current.isInterrupted()) throw new InterruptedException();
                    if (!urgent && wedged) {
                        throw new IOException("来源后台请求超时未释放，已暂时限流");
                    }
                    occupied = true;
                    wedged = false;
                    holder = current;
                    holderUrgent = urgent;
                    holderScope = RequestScope.current();
                    cancelledAtNanos = 0L;
                }
            } finally {
                if (urgent && scopeToPreempt == null) {
                    foreground--;
                    notifyAll();
                }
            }
        }
        if (scopeToPreempt != null) {
            try {
                scopeToPreempt.cancel();
            } catch (Throwable ignored) {
            }
            synchronized (this) {
                try {
                    while (occupied) {
                        if (wedged) throw new IOException("来源请求尚未结束，请稍后重试或重新加载订阅");
                        long sinceCancel =
                                cancelledAtNanos == 0L
                                        ? 0L
                                        : (System.nanoTime() - cancelledAtNanos);
                        if (sinceCancel >= CANCEL_UNWIND_GRACE_NANOS) {
                            wedged = true;
                            notifyAll();
                            throw new IOException("来源请求尚未结束，请稍后重试或重新加载订阅");
                        }
                        wait(120L);
                    }
                    if (current.isInterrupted()) throw new InterruptedException();
                    occupied = true;
                    wedged = false;
                    holder = current;
                    holderUrgent = true;
                    holderScope = RequestScope.current();
                    cancelledAtNanos = 0L;
                } finally {
                    foreground--;
                    notifyAll();
                }
            }
        }
        ACTIVE_GATES.put(current, this);
        Runnable onScopeCancel = !urgent ? () -> noteHolderScopeCancelled(current) : null;
        if (onScopeCancel != null) RequestScope.onCancel(onScopeCancel);
        long entered = System.nanoTime();
        long[] timing = TIMING.get();
        if (timing != null) timing[0] += entered - queued;
        try {
            return task.call();
        } finally {
            if (onScopeCancel != null) RequestScope.offCancel(onScopeCancel);
            ACTIVE_GATES.remove(current, this);
            if (timing != null) timing[1] += System.nanoTime() - entered;
            synchronized (this) {
                if (holder == current) {
                    occupied = false;
                    wedged = false;
                    holder = null;
                    holderUrgent = false;
                    holderScope = null;
                    cancelledAtNanos = 0L;
                }
                notifyAll();
            }
        }
    }
}
