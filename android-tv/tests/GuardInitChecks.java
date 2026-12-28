package com.cloud.movie.tv;

import java.io.File;
import java.io.InterruptedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

/** Stand-in sites use the real base class name in two isolated class loaders. */
public final class GuardInitChecks {
    private static void require(boolean passed, String diagnosis) {
        if (!passed) throw new AssertionError(diagnosis);
    }

    private static void waitForQueue(ReentrantLock lock, Future<?> pending) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!lock.hasQueuedThreads()) {
            require(!pending.isDone(), "another site bypassed active Guard initialization");
            require(System.nanoTime() < deadline, "other site did not queue on the shared base");
            Thread.sleep(2L);
        }
    }

    private static ReentrantLock runInit(Class<?> site, boolean fail) throws Exception {
        ReentrantLock held = CspGuardInit.acquire(site);
        try {
            require(held != null && held.isHeldByCurrentThread(), "missing Guard lock");
            if (fail) throw new IllegalStateException("fixture init failure");
            return held;
        } finally {
            if (held != null) held.unlock();
        }
    }

    private static boolean cancelled(Class<?> site) throws Exception {
        try {
            runInit(site, false);
            return false;
        } catch (InterruptedIOException expected) {
            return true;
        }
    }

    private static void bridgeIdentity(
            URL[] sites, ExecutorService pool, File bridge, boolean nativeBridge) throws Exception {
        URL[] parentFiles = {bridge.toURI().toURL()};
        String site = "com.github.catvod.spider.First";
        try (URLClassLoader parent = new URLClassLoader(parentFiles, null);
                URLClassLoader other = new URLClassLoader(parentFiles, null);
                URLClassLoader a = new URLClassLoader(sites, parent);
                URLClassLoader b = new URLClassLoader(sites, parent);
                URLClassLoader c = new URLClassLoader(sites, other)) {
            Class<?> first = a.loadClass(site);
            Class<?> second = b.loadClass(site);
            Class<?> isolated = c.loadClass(site);
            require(first.getSuperclass() != second.getSuperclass(), "fixture shares wrappers");
            ReentrantLock held = CspGuardInit.acquire(first);
            Future<ReentrantLock> pending;
            try {
                pending = pool.submit(() -> runInit(second, false));
                if (nativeBridge) waitForQueue(held, pending);
                else
                    require(
                            pending.get(2, TimeUnit.SECONDS) != held,
                            "non-native bridge serialized");
                require(
                        pool.submit(() -> runInit(isolated, false)).get(2, TimeUnit.SECONDS)
                                != held,
                        "separate bridge with the same name was blocked");
            } finally {
                held.unlock();
            }
            require(
                    (pending.get(2, TimeUnit.SECONDS) == held) == nativeBridge,
                    "wrong lock for delegated wrapper");
            require(
                    System.getProperty("guard.fixture.initialized") == null,
                    "lock lookup initialized the optional bridge");
        }
    }

    private static void lateCancellation(Class<?> site, boolean deadline) throws Exception {
        RequestScope budget = new RequestScope();
        budget.call(
                () -> {
                    ReentrantLock held = CspGuardInit.acquire(site);
                    try {
                        if (deadline) {
                            RequestScope.configureSearchBudget(50L, true);
                            Thread.sleep(70L);
                        } else {
                            budget.cancel();
                        }
                        try {
                            CspGuardInit.checkBudget();
                            throw new AssertionError(
                                    "stale request passed the constructor boundary");
                        } catch (InterruptedIOException expected) {
                            return null;
                        }
                    } finally {
                        held.unlock();
                    }
                });
        runInit(site, false);
    }

    public static void main(String[] args) throws Exception {
        URL[] files = {GuardInitChecks.class.getProtectionDomain().getCodeSource().getLocation()};
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try (URLClassLoader a = new URLClassLoader(files, null);
                URLClassLoader b = new URLClassLoader(files, null)) {
            String name = "com.github.catvod.spider.";
            Class<?> first = a.loadClass(name + "First");
            Class<?> second = a.loadClass(name + "Second");
            Class<?> ordinary = a.loadClass(name + "OrdinaryGuard");
            Class<?> isolated = b.loadClass(name + "Second");
            CountDownLatch start = new CountDownLatch(1);
            ReentrantLock held = CspGuardInit.acquire(first);
            Future<ReentrantLock> queued;
            try {
                queued =
                        pool.submit(
                                () -> {
                                    start.countDown();
                                    return runInit(second, true);
                                });
                require(start.await(2, TimeUnit.SECONDS), "second thread stalled");
                waitForQueue(held, queued);
                require(
                        pool.submit(() -> runInit(isolated, false)).get(2, TimeUnit.SECONDS)
                                != held,
                        "independent loader was blocked");
                require(
                        pool.submit(() -> CspGuardInit.acquire(ordinary)).get(2, TimeUnit.SECONDS)
                                == null,
                        "ordinary site should have no lock");
                RequestScope budget = new RequestScope();
                Future<Boolean> expired =
                        pool.submit(
                                () ->
                                        budget.call(
                                                () -> {
                                                    RequestScope.configureSearchBudget(50L, true);
                                                    return cancelled(second);
                                                }));
                require(expired.get(2, TimeUnit.SECONDS), "expired search started native init");
                require(!queued.isDone(), "second constructor ran before first init finished");
            } finally {
                held.unlock();
            }
            try {
                queued.get(2, TimeUnit.SECONDS);
                throw new AssertionError("fixture did not throw");
            } catch (ExecutionException expected) {
                require(
                        expected.getCause() instanceof IllegalStateException,
                        "wrong fixture error");
            }
            require(
                    pool.submit(() -> runInit(first, false)).get(2, TimeUnit.SECONDS) == held,
                    "failed init left the lock held");
            held.lock();
            try {
                RequestScope scope = new RequestScope();
                Future<Boolean> pending = pool.submit(() -> scope.call(() -> cancelled(second)));
                waitForQueue(held, pending);
                scope.cancel();
                require(pending.get(2, TimeUnit.SECONDS), "cancelled request stayed in the queue");
            } finally {
                held.unlock();
            }
            require(runInit(second, false) == held, "retry did not use the shared lock");
            bridgeIdentity(files, pool, new File(args[0]), true);
            bridgeIdentity(files, pool, new File(args[1]), false);
            lateCancellation(first, false);
            lateCancellation(first, true);
            System.out.println(
                    GuardInitChecks.class.getName()
                            + " passed: overlapping constructors, isolated loaders, ordinary sites,"
                            + " expired budget, failure release, cancelled waiter, retry,"
                            + " shared native bridge, independent bridges, non-native fallback,"
                            + " no class initialization, cancellation and timeout after lock acquisition");
        } finally {
            pool.shutdownNow();
        }
    }
}
