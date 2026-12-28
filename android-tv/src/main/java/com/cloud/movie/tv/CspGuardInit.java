package com.cloud.movie.tv;

import java.io.InterruptedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Several sites may enter the same Guard native registry during one search. Serialize only
 * construction through init. Independent native registries can still initialize in parallel.
 */
final class CspGuardInit {
    private static final String GUARD = "com.github.catvod.spider.BaseSpiderGuard";
    private static final Map<Class<?>, ReentrantLock> LOCKS = new WeakHashMap<>();

    private CspGuardInit() {}

    // Child loaders can define separate Guard wrappers but inherit a single JNI bridge.
    // Resolve only its signature; never initialize or invoke the native class here.
    private static Class<?> registry(Class<?> base) {
        try {
            Class<?> bridge =
                    Class.forName(
                            "com.github.catvod.spider.DexNative", false, base.getClassLoader());
            Method factory = bridge.getDeclaredMethod("getSpider", Object.class, String.class);
            if (Modifier.isNative(factory.getModifiers())
                    && factory.getReturnType() == Object.class) return bridge;
        } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
            // Other Guard implementations keep their existing base-class lock.
        }
        return base;
    }

    /** Returns a held lock for Guard sites, or null for ordinary spiders. */
    static ReentrantLock acquire(Class<?> spiderType) throws InterruptedIOException {
        Class<?> base = spiderType;
        while (base != null && !GUARD.equals(base.getName())) base = base.getSuperclass();
        if (base == null) return null;

        checkBudget();
        Class<?> key = registry(base);
        ReentrantLock lock;
        synchronized (LOCKS) {
            lock = LOCKS.get(key);
            if (lock == null) {
                lock = new ReentrantLock(true);
                LOCKS.put(key, lock);
            }
        }
        // A cancelled search should not later run native code just because a slot freed up.
        try {
            for (; ; ) {
                long remaining = checkBudget();
                if (!lock.tryLock(Math.min(100L, remaining), TimeUnit.MILLISECONDS)) continue;
                try {
                    checkBudget();
                    return lock;
                } catch (InterruptedIOException cancelled) {
                    lock.unlock();
                    throw cancelled;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Guard initialization interrupted");
        }
    }

    static long checkBudget() throws InterruptedIOException {
        RequestScope.checkCurrent();
        long remaining = RequestScope.remainingBudgetMs();
        if (remaining <= 0L) throw new InterruptedIOException("Guard initialization timed out");
        return remaining;
    }
}
