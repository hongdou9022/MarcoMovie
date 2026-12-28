package com.pilipala.marcomovie;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/**
 * Adversarial torture & boundary test suite hammering all 9 Android Mobile bugfixes and upgrades:
 * 1. Concurrency & Race Torture ({@link SourceGate} + {@link SingleFlight})
 * 2. Netdisk Cookie Self-Healing & Security Boundary Torture ({@link NetdiskCookieSync})
 * 3. Pan-Search vs Wogg Catalog Adversarial Matrix ({@link PanSearchSupport} + {@link MobileHomePage})
 * 4. Hero Auto-Carousel & Scrape Disable Edge Cases ({@link MobileHomePage} + {@link MobileSeriesScrape})
 * 5. Transport, Buffer & {@link CloudMediaProxy} Live Loopback Torture ({@link MoviePlayer} + {@link CloudMediaProxy})
 * 6. Structural Concurrency Invariants ({@link PlaybackController} cloud-transfer supersede serial)
 */
public final class MobileNineAdversarialChecks {
    private static int passed = 0;
    private static final List<String> failures = new ArrayList<>();

    private static synchronized void check(boolean cond, String id, String detail) {
        if (cond) {
            passed++;
            System.out.println("PASS [" + id + "] " + detail);
        } else {
            String msg = "FAIL [" + id + "] " + detail;
            failures.add(msg);
            System.out.println(msg);
        }
    }

    private static void runSection(String name, ThrowingRunnable section) {
        System.out.println("=== " + name + " ===");
        try {
            section.run();
        } catch (Throwable t) {
            check(
                    false,
                    name + ":UNCAUGHT",
                    "Uncaught " + t.getClass().getSimpleName() + ": " + t.getMessage());
            t.printStackTrace(System.out);
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Expected mobile Java source directory argument");
        }
        final File srcDir = new File(args[0]);

        runSection("Vector1-SourceGateAndSingleFlight", () -> testVector1ConcurrencyTorture());
        runSection("Vector2-NetdiskCookieAndSecurity", () -> testVector2NetdiskCookieAndSecurity());
        runSection("Vector3-PanSearchVsWoggMatrix", () -> testVector3PanSearchVsWoggMatrix());
        runSection("Vector4-HeroAndScrapeBoundaries", () -> testVector4HeroAndScrapeBoundaries());
        runSection(
                "Vector5-TransportBufferAndCloudProxy", () -> testVector5TransportAndCloudProxy());
        runSection(
                "Vector6-PlaybackResolveSerialGuards",
                () -> testVector6PlaybackResolveGuards(srcDir));

        System.out.println(
                "\nMobileNineAdversarialChecks summary: "
                        + passed
                        + " passed, "
                        + failures.size()
                        + " failed.");
        if (!failures.isEmpty()) {
            StringBuilder sb =
                    new StringBuilder("Adversarial checks caught ")
                            .append(failures.size())
                            .append(" failure(s):\n");
            for (String f : failures) {
                sb.append("  - ").append(f).append('\n');
            }
            throw new AssertionError(sb.toString());
        }
    }

    // =========================================================================
    // Vector 1: Concurrency & Race Torture (SourceGate + SingleFlight)
    // =========================================================================

    @SuppressWarnings("unchecked")
    private static ConcurrentHashMap<String, FutureTask<?>> singleFlightPendingMap(
            SingleFlight<?> sf) throws Exception {
        Field f = SingleFlight.class.getDeclaredField("pending");
        f.setAccessible(true);
        return (ConcurrentHashMap<String, FutureTask<?>>) f.get(sf);
    }

    private static void testVector1ConcurrencyTorture() throws Exception {
        // 1A: 16-thread multi-thread hammer: rapid non-urgent RequestScope cancellations racing
        // against urgent call(true, ...) detail/player arrivals.
        final SourceGate hammerGate = new SourceGate();
        final AtomicInteger activeInGate = new AtomicInteger(0);
        final AtomicInteger maxObservedOverlap = new AtomicInteger(0);
        final AtomicInteger urgentSuccessCount = new AtomicInteger(0);
        final AtomicReference<Throwable> unexpectedUrgentErr = new AtomicReference<>();
        final int threadCount = 16;
        final CountDownLatch startGun = new CountDownLatch(1);
        final List<Thread> hammerThreads = new ArrayList<>(threadCount);

        for (int t = 0; t < threadCount; t++) {
            final int tid = t;
            final boolean isUrgentWorker =
                    (tid % 3 == 0); // 6 urgent workers + 10 cancellable bg workers
            Thread worker =
                    new Thread(
                            () -> {
                                try {
                                    startGun.await(5, TimeUnit.SECONDS);
                                    for (int iter = 0; iter < 10; iter++) {
                                        final int round = iter;
                                        if (isUrgentWorker) {
                                            try {
                                                String res =
                                                        hammerGate.call(
                                                                true,
                                                                () -> {
                                                                    int cur =
                                                                            activeInGate
                                                                                    .incrementAndGet();
                                                                    updateMax(
                                                                            maxObservedOverlap,
                                                                            cur);
                                                                    try {
                                                                        Thread.sleep(
                                                                                1L + (round % 4));
                                                                        return "ok";
                                                                    } finally {
                                                                        activeInGate
                                                                                .decrementAndGet();
                                                                    }
                                                                });
                                                if ("ok".equals(res)) {
                                                    urgentSuccessCount.incrementAndGet();
                                                }
                                            } catch (Throwable err) {
                                                unexpectedUrgentErr.compareAndSet(null, err);
                                            }
                                        } else {
                                            final RequestScope scope = new RequestScope();
                                            final int delayCancelMs = (tid + iter) % 5;
                                            Thread canceller =
                                                    new Thread(
                                                            () -> {
                                                                try {
                                                                    Thread.sleep(delayCancelMs);
                                                                } catch (
                                                                        InterruptedException
                                                                                ignored) {
                                                                }
                                                                scope.cancel();
                                                            });
                                            canceller.setDaemon(true);
                                            canceller.start();
                                            try {
                                                scope.call(
                                                        () ->
                                                                hammerGate.call(
                                                                        false,
                                                                        () -> {
                                                                            int cur =
                                                                                    activeInGate
                                                                                            .incrementAndGet();
                                                                            updateMax(
                                                                                    maxObservedOverlap,
                                                                                    cur);
                                                                            try {
                                                                                final CountDownLatch
                                                                                        cancelWait =
                                                                                                new CountDownLatch(
                                                                                                        1);
                                                                                Runnable onCancel =
                                                                                        cancelWait
                                                                                                ::countDown;
                                                                                RequestScope
                                                                                        .onCancel(
                                                                                                onCancel);
                                                                                try {
                                                                                    cancelWait
                                                                                            .await(
                                                                                                    8L,
                                                                                                    TimeUnit
                                                                                                            .MILLISECONDS);
                                                                                } finally {
                                                                                    RequestScope
                                                                                            .offCancel(
                                                                                                    onCancel);
                                                                                }
                                                                                return "bg";
                                                                            } finally {
                                                                                activeInGate
                                                                                        .decrementAndGet();
                                                                            }
                                                                        }));
                                            } catch (Exception ignored) {
                                            }
                                            canceller.join(200L);
                                        }
                                    }
                                } catch (Throwable err) {
                                    unexpectedUrgentErr.compareAndSet(null, err);
                                }
                            },
                            "hammer-" + tid);
            hammerThreads.add(worker);
            worker.start();
        }
        startGun.countDown();
        boolean allJoined = true;
        for (Thread w : hammerThreads) {
            w.join(12_000L);
            if (w.isAlive()) allJoined = false;
        }
        check(
                allJoined
                        && maxObservedOverlap.get() == 1
                        && unexpectedUrgentErr.get() == null
                        && urgentSuccessCount.get() == 60
                        && !hammerGate.isWedged(),
                "V1-A",
                "16-thread SourceGate hammer: zero deadlocks ("
                        + allJoined
                        + "), maxOverlap="
                        + maxObservedOverlap.get()
                        + ", urgentOk="
                        + urgentSuccessCount.get()
                        + "/60, urgentErr="
                        + unexpectedUrgentErr.get());

        // 1B: Preemption when a non-urgent RequestScope stalls > 1.8s
        final SourceGate preemptGate = new SourceGate();
        final CountDownLatch bgEntered1B = new CountDownLatch(1);
        final AtomicBoolean bgPreempted1B = new AtomicBoolean(false);
        final AtomicInteger overlap1B = new AtomicInteger(0);
        final AtomicInteger maxOverlap1B = new AtomicInteger(0);
        final RequestScope stalledScope = new RequestScope();

        Thread stalledBg =
                new Thread(
                        () -> {
                            try {
                                stalledScope.call(
                                        () ->
                                                preemptGate.call(
                                                        false,
                                                        () -> {
                                                            updateMax(
                                                                    maxOverlap1B,
                                                                    overlap1B.incrementAndGet());
                                                            try {
                                                                final CountDownLatch cancelled =
                                                                        new CountDownLatch(1);
                                                                Runnable listener =
                                                                        () -> {
                                                                            bgPreempted1B.set(true);
                                                                            cancelled.countDown();
                                                                        };
                                                                RequestScope.onCancel(listener);
                                                                bgEntered1B.countDown();
                                                                try {
                                                                    cancelled.await(
                                                                            5, TimeUnit.SECONDS);
                                                                } finally {
                                                                    RequestScope.offCancel(
                                                                            listener);
                                                                }
                                                                RequestScope.checkCurrent();
                                                                return "stalled-bg";
                                                            } finally {
                                                                overlap1B.decrementAndGet();
                                                            }
                                                        }));
                            } catch (Exception ignored) {
                            }
                        },
                        "preempt-bg");
        stalledBg.start();
        check(
                bgEntered1B.await(2, TimeUnit.SECONDS),
                "V1-B1",
                "Non-urgent RequestScope entered SourceGate before urgent arrival");

        long tPreempt0 = System.nanoTime();
        String preemptResult =
                preemptGate.call(
                        true,
                        () -> {
                            updateMax(maxOverlap1B, overlap1B.incrementAndGet());
                            try {
                                return "urgent-after-preempt";
                            } finally {
                                overlap1B.decrementAndGet();
                            }
                        });
        long preemptElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tPreempt0);
        stalledBg.join(2000L);
        check(
                "urgent-after-preempt".equals(preemptResult)
                        && bgPreempted1B.get()
                        && stalledScope.cancelled
                        && preemptElapsedMs >= 1650L
                        && preemptElapsedMs < 3200L
                        && maxOverlap1B.get() == 1
                        && !preemptGate.isWedged(),
                "V1-B2",
                "Urgent call preempts stalled non-urgent RequestScope at ~1.8s (elapsed="
                        + preemptElapsedMs
                        + "ms, maxOverlap="
                        + maxOverlap1B.get()
                        + ")");

        // 1C: Cancelled holder refuses to unwind past 3.5s -> urgent gets IOException, subsequent
        // calls fail-fast without overlap, and gate recovers cleanly once wedged holder exits.
        final SourceGate wedgeGate = new SourceGate();
        final CountDownLatch wedgeEntered = new CountDownLatch(1);
        final CountDownLatch releaseWedge = new CountDownLatch(1);
        final AtomicInteger wedgeOverlap = new AtomicInteger(0);
        final AtomicInteger wedgeMaxOverlap = new AtomicInteger(0);
        final RequestScope stubbornScope = new RequestScope();

        Thread stubbornHolder =
                new Thread(
                        () -> {
                            try {
                                stubbornScope.call(
                                        () ->
                                                wedgeGate.call(
                                                        false,
                                                        () -> {
                                                            updateMax(
                                                                    wedgeMaxOverlap,
                                                                    wedgeOverlap.incrementAndGet());
                                                            try {
                                                                wedgeEntered.countDown();
                                                                while (releaseWedge.getCount()
                                                                        > 0) {
                                                                    try {
                                                                        releaseWedge.await(
                                                                                50,
                                                                                TimeUnit
                                                                                        .MILLISECONDS);
                                                                    } catch (
                                                                            InterruptedException
                                                                                    ignored) {
                                                                    }
                                                                }
                                                                return "stubborn";
                                                            } finally {
                                                                wedgeOverlap.decrementAndGet();
                                                            }
                                                        }));
                            } catch (Exception ignored) {
                            }
                        },
                        "stubborn-holder");
        stubbornHolder.start();
        wedgeEntered.await(2, TimeUnit.SECONDS);
        stubbornScope.cancel();

        long tWedge0 = System.nanoTime();
        IOException wedgeIo = null;
        try {
            wedgeGate.call(
                    true,
                    () -> {
                        updateMax(wedgeMaxOverlap, wedgeOverlap.incrementAndGet());
                        wedgeOverlap.decrementAndGet();
                        return "must-not-enter";
                    });
        } catch (IOException expected) {
            wedgeIo = expected;
        }
        long wedgeElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tWedge0);
        check(
                wedgeIo != null
                        && wedgeGate.isWedged()
                        && wedgeElapsedMs >= 3300L
                        && wedgeElapsedMs < 5000L
                        && wedgeMaxOverlap.get() == 1,
                "V1-C1",
                "Urgent call throws IOException after 3.5s grace when cancelled holder refuses to unwind (elapsed="
                        + wedgeElapsedMs
                        + "ms, wedged="
                        + wedgeGate.isWedged()
                        + ")");

        // Fast-fail while still wedged
        long tFast0 = System.nanoTime();
        IOException fastFailIo = null;
        try {
            wedgeGate.call(
                    true,
                    () -> {
                        updateMax(wedgeMaxOverlap, wedgeOverlap.incrementAndGet());
                        wedgeOverlap.decrementAndGet();
                        return "must-not-overlap";
                    });
        } catch (IOException expected) {
            fastFailIo = expected;
        }
        long fastFailMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tFast0);
        check(
                fastFailIo != null && fastFailMs < 300L && wedgeMaxOverlap.get() == 1,
                "V1-C2",
                "Subsequent urgent call fails fast ("
                        + fastFailMs
                        + "ms) with zero delegate overlap while wedged");

        // Release wedged holder -> gate self-heals
        releaseWedge.countDown();
        stubbornHolder.join(2000L);
        String recoveredVal = wedgeGate.call(true, () -> "recovered-urgent");
        String recoveredBg = wedgeGate.call(false, () -> "recovered-bg");
        check(
                !wedgeGate.isWedged()
                        && "recovered-urgent".equals(recoveredVal)
                        && "recovered-bg".equals(recoveredBg)
                        && wedgeMaxOverlap.get() == 1,
                "V1-C3",
                "SourceGate recovers cleanly once wedged holder finally exits");

        // 1D: SingleFlight 12-thread thundering herd across Normal, IOException,
        // InterruptedIOException (with 1 interrupted waiter vs 10 healthy waiters), and
        // CancellationException.
        runSingleFlightNormalHerd();
        runSingleFlightIoExceptionHerd();
        runSingleFlightInterruptedIoHerd();
        runSingleFlightCancellationHerd();
    }

    private static void runSingleFlightNormalHerd() throws Exception {
        final SingleFlight<String> sf = new SingleFlight<>();
        final AtomicInteger factoryCalls = new AtomicInteger(0);
        final CountDownLatch ready = new CountDownLatch(12);
        final CountDownLatch go = new CountDownLatch(1);
        final List<String> results = new CopyOnWriteArrayList<>();
        final List<Thread> threads = new ArrayList<>(12);
        for (int i = 0; i < 12; i++) {
            Thread t =
                    new Thread(
                            () -> {
                                try {
                                    ready.countDown();
                                    go.await(3, TimeUnit.SECONDS);
                                    String v =
                                            sf.get(
                                                    "herd-normal",
                                                    () -> {
                                                        factoryCalls.incrementAndGet();
                                                        Thread.sleep(50L);
                                                        return "shared-value";
                                                    });
                                    results.add(v);
                                } catch (Throwable ignored) {
                                }
                            });
            threads.add(t);
            t.start();
        }
        ready.await(3, TimeUnit.SECONDS);
        go.countDown();
        for (Thread t : threads) t.join(3000L);
        check(
                results.size() == 12
                        && factoryCalls.get() == 1
                        && Collections.frequency(results, "shared-value") == 12
                        && singleFlightPendingMap(sf).isEmpty(),
                "V1-D1",
                "SingleFlight 12-waiter normal value: factoryCalls="
                        + factoryCalls.get()
                        + ", pendingSize="
                        + singleFlightPendingMap(sf).size());
    }

    private static void runSingleFlightIoExceptionHerd() throws Exception {
        final SingleFlight<String> sf = new SingleFlight<>();
        final AtomicInteger factoryCalls = new AtomicInteger(0);
        final CountDownLatch leaderIn = new CountDownLatch(1);
        final CountDownLatch releaseFail = new CountDownLatch(1);
        final AtomicInteger ioCount = new AtomicInteger(0);
        final List<Thread> threads = new ArrayList<>(12);

        Thread leader =
                new Thread(
                        () -> {
                            try {
                                sf.get(
                                        "herd-ioe",
                                        () -> {
                                            factoryCalls.incrementAndGet();
                                            leaderIn.countDown();
                                            releaseFail.await(3, TimeUnit.SECONDS);
                                            throw new IOException("upstream-502");
                                        });
                            } catch (IOException e) {
                                ioCount.incrementAndGet();
                            } catch (Exception ignored) {
                            }
                        });
        threads.add(leader);
        leader.start();
        leaderIn.await(3, TimeUnit.SECONDS);

        for (int i = 0; i < 11; i++) {
            Thread w =
                    new Thread(
                            () -> {
                                try {
                                    sf.get(
                                            "herd-ioe",
                                            () -> {
                                                factoryCalls.incrementAndGet();
                                                return "should-not-retry-ioe";
                                            });
                                } catch (IOException e) {
                                    if ("upstream-502".equals(e.getMessage())) {
                                        ioCount.incrementAndGet();
                                    }
                                } catch (Exception ignored) {
                                }
                            });
            threads.add(w);
            w.start();
        }
        Thread.sleep(60L);
        releaseFail.countDown();
        for (Thread t : threads) t.join(3000L);
        check(
                ioCount.get() == 12
                        && factoryCalls.get() == 1
                        && singleFlightPendingMap(sf).isEmpty(),
                "V1-D2",
                "SingleFlight 12-thread IOException herd: no waiter retry (factoryCalls="
                        + factoryCalls.get()
                        + ", ioCount="
                        + ioCount.get()
                        + ", pendingEmpty="
                        + singleFlightPendingMap(sf).isEmpty()
                        + ")");
    }

    private static void runSingleFlightInterruptedIoHerd() throws Exception {
        final SingleFlight<String> sf = new SingleFlight<>();
        final AtomicInteger factoryCalls = new AtomicInteger(0);
        final CountDownLatch leaderIn = new CountDownLatch(1);
        final CountDownLatch releaseLeader = new CountDownLatch(1);
        final AtomicInteger recoveredWaiters = new AtomicInteger(0);
        final AtomicBoolean interruptedWaiterRetried = new AtomicBoolean(false);
        final AtomicReference<Throwable> interruptedWaiterOutcome = new AtomicReference<>();

        Thread leader =
                new Thread(
                        () -> {
                            try {
                                sf.get(
                                        "herd-int-ioe",
                                        () -> {
                                            factoryCalls.incrementAndGet();
                                            leaderIn.countDown();
                                            releaseLeader.await(3, TimeUnit.SECONDS);
                                            throw new InterruptedIOException("leader-cancelled");
                                        });
                            } catch (Throwable ignored) {
                            }
                        });
        leader.start();
        leaderIn.await(3, TimeUnit.SECONDS);

        // 10 un-interrupted waiters
        final List<Thread> healthyWaiters = new ArrayList<>(10);
        for (int i = 0; i < 10; i++) {
            Thread w =
                    new Thread(
                            () -> {
                                try {
                                    String out =
                                            sf.get(
                                                    "herd-int-ioe",
                                                    () -> {
                                                        factoryCalls.incrementAndGet();
                                                        Thread.sleep(40L);
                                                        return "recovered-ok";
                                                    });
                                    if ("recovered-ok".equals(out)) {
                                        recoveredWaiters.incrementAndGet();
                                    }
                                } catch (Throwable ignored) {
                                }
                            });
            healthyWaiters.add(w);
            w.start();
        }

        // 1 waiter whose own thread gets interrupted while waiting (or stays interrupted when
        // ExecutionException arrives)
        final CountDownLatch intWaiterReady = new CountDownLatch(1);
        Thread selfInterruptedWaiter =
                new Thread(
                        () -> {
                            try {
                                intWaiterReady.countDown();
                                sf.get(
                                        "herd-int-ioe",
                                        () -> {
                                            interruptedWaiterRetried.set(true);
                                            return "illegal-retry";
                                        });
                            } catch (Throwable t) {
                                interruptedWaiterOutcome.set(t);
                            }
                        });
        selfInterruptedWaiter.start();
        intWaiterReady.await(2, TimeUnit.SECONDS);
        Thread.sleep(40L);
        selfInterruptedWaiter.interrupt();
        selfInterruptedWaiter.join(1000L);

        // Verify pending map WAS NOT evicted by the self-interrupted waiter!
        boolean pendingIntactWhileLeaderRunning =
                singleFlightPendingMap(sf).containsKey("herd-int-ioe");

        releaseLeader.countDown();
        leader.join(3000L);
        for (Thread w : healthyWaiters) w.join(3000L);

        // Also test a waiter whose interrupt bit is set right as ExecutionException is caught:
        // simulate by pre-completed FutureTask in pending map + Thread.currentThread().interrupt()
        final SingleFlight<String> sfPreCompleted = new SingleFlight<>();
        FutureTask<String> failedTask =
                new FutureTask<>(
                        () -> {
                            throw new InterruptedIOException("already-failed");
                        });
        failedTask.run();
        singleFlightPendingMap(sfPreCompleted).put("pre-failed", failedTask);
        final AtomicBoolean preIntRetried = new AtomicBoolean(false);
        final AtomicReference<Throwable> preIntErr = new AtomicReference<>();
        Thread preInterruptedCaller =
                new Thread(
                        () -> {
                            Thread.currentThread().interrupt();
                            try {
                                sfPreCompleted.get(
                                        "pre-failed",
                                        () -> {
                                            preIntRetried.set(true);
                                            return "should-not-run";
                                        });
                            } catch (Throwable t) {
                                preIntErr.set(t);
                            }
                        });
        preInterruptedCaller.start();
        preInterruptedCaller.join(2000L);

        check(
                pendingIntactWhileLeaderRunning
                        && !interruptedWaiterRetried.get()
                        && (interruptedWaiterOutcome.get() instanceof InterruptedException)
                        && !preIntRetried.get()
                        && (preIntErr.get() instanceof InterruptedIOException)
                        && recoveredWaiters.get() == 10
                        && factoryCalls.get() == 2
                        && singleFlightPendingMap(sf).isEmpty()
                        && singleFlightPendingMap(sfPreCompleted).isEmpty(),
                "V1-D3",
                "SingleFlight InterruptedIOException herd: 10 healthy waiters share 1 retry (factoryCalls="
                        + factoryCalls.get()
                        + "), interrupted waiters never retry, pending leaked=0");
    }

    private static void runSingleFlightCancellationHerd() throws Exception {
        final SingleFlight<String> sf = new SingleFlight<>();
        final AtomicInteger retryFactoryCalls = new AtomicInteger(0);
        final CountDownLatch waitersQueued = new CountDownLatch(11);
        FutureTask<String> cancellableTask =
                new FutureTask<>(
                        () -> {
                            Thread.sleep(5000L);
                            return "never";
                        });
        singleFlightPendingMap(sf).put("herd-cancel", cancellableTask);

        final AtomicInteger recovered = new AtomicInteger(0);
        final List<Thread> waiters = new ArrayList<>(11);
        for (int i = 0; i < 11; i++) {
            Thread w =
                    new Thread(
                            () -> {
                                try {
                                    waitersQueued.countDown();
                                    String v =
                                            sf.get(
                                                    "herd-cancel",
                                                    () -> {
                                                        retryFactoryCalls.incrementAndGet();
                                                        Thread.sleep(30L);
                                                        return "after-cancel";
                                                    });
                                    if ("after-cancel".equals(v)) recovered.incrementAndGet();
                                } catch (Throwable ignored) {
                                }
                            });
            waiters.add(w);
            w.start();
        }
        waitersQueued.await(2, TimeUnit.SECONDS);
        Thread.sleep(40L);

        // Pre-interrupted 12th waiter on a cancelled task must NOT retry and must throw
        // CancellationException
        cancellableTask.cancel(true);
        for (Thread w : waiters) w.join(3000L);

        final SingleFlight<String> sfIntCancel = new SingleFlight<>();
        FutureTask<String> cancelledDone = new FutureTask<>(() -> "x");
        cancelledDone.cancel(false);
        singleFlightPendingMap(sfIntCancel).put("cancel-int", cancelledDone);
        final AtomicBoolean intCancelRetried = new AtomicBoolean(false);
        final AtomicReference<Throwable> intCancelThrown = new AtomicReference<>();
        Thread intWaiter =
                new Thread(
                        () -> {
                            Thread.currentThread().interrupt();
                            try {
                                sfIntCancel.get(
                                        "cancel-int",
                                        () -> {
                                            intCancelRetried.set(true);
                                            return "bad";
                                        });
                            } catch (Throwable t) {
                                intCancelThrown.set(t);
                            }
                        });
        intWaiter.start();
        intWaiter.join(2000L);

        check(
                recovered.get() == 11
                        && retryFactoryCalls.get() == 1
                        && !intCancelRetried.get()
                        && (intCancelThrown.get() instanceof CancellationException)
                        && singleFlightPendingMap(sf).isEmpty()
                        && singleFlightPendingMap(sfIntCancel).isEmpty(),
                "V1-D4",
                "SingleFlight CancellationException herd: 11 healthy waiters coalesce into 1 retry, interrupted waiter throws CancellationException, pendingEmpty=true");
    }

    private static void updateMax(AtomicInteger maxHolder, int candidate) {
        int prev;
        while (candidate > (prev = maxHolder.get())) {
            if (maxHolder.compareAndSet(prev, candidate)) break;
        }
    }

    // =========================================================================
    // Vector 2: Netdisk Cookie Self-Healing & Security Boundary Torture
    // =========================================================================

    private static final class InMemoryPrefs implements SharedPreferences {
        private final Map<String, Object> data = new ConcurrentHashMap<>();

        @Override
        public Map<String, ?> getAll() {
            return new LinkedHashMap<>(data);
        }

        @Override
        public String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = data.get(key);
            return v instanceof Set ? new LinkedHashSet<>((Set<String>) v) : defValues;
        }

        @Override
        public int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }

        @Override
        public float getFloat(String key, float defValue) {
            Object v = data.get(key);
            return v instanceof Float ? (Float) v : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object v = data.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }

        @Override
        public boolean contains(String key) {
            return data.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new Editor() {
                private final Map<String, Object> updates = new LinkedHashMap<>();
                private final Set<String> removals = new HashSet<>();
                private boolean clearAll = false;

                @Override
                public Editor putString(String key, String value) {
                    if (value == null) removals.add(key);
                    else updates.put(key, value);
                    return this;
                }

                @Override
                public Editor putStringSet(String key, Set<String> values) {
                    if (values == null) removals.add(key);
                    else updates.put(key, new LinkedHashSet<>(values));
                    return this;
                }

                @Override
                public Editor putInt(String key, int value) {
                    updates.put(key, value);
                    return this;
                }

                @Override
                public Editor putLong(String key, long value) {
                    updates.put(key, value);
                    return this;
                }

                @Override
                public Editor putFloat(String key, float value) {
                    updates.put(key, value);
                    return this;
                }

                @Override
                public Editor putBoolean(String key, boolean value) {
                    updates.put(key, value);
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    removals.add(key);
                    updates.remove(key);
                    return this;
                }

                @Override
                public Editor clear() {
                    clearAll = true;
                    updates.clear();
                    removals.clear();
                    return this;
                }

                @Override
                public boolean commit() {
                    apply();
                    return true;
                }

                @Override
                public void apply() {
                    if (clearAll) data.clear();
                    for (String r : removals) data.remove(r);
                    data.putAll(updates);
                }
            };
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}

        @Override
        public void unregisterOnSharedPreferenceChangeListener(
                OnSharedPreferenceChangeListener listener) {}
    }

    private static Context createFakeAccountContext(
            String authorizedScope, String quarkCookie, String baiduCookie) {
        final Map<String, InMemoryPrefs> stores = new ConcurrentHashMap<>();
        Context ctx =
                new ContextWrapper(null) {
                    @Override
                    public Context getApplicationContext() {
                        return this;
                    }

                    @Override
                    public SharedPreferences getSharedPreferences(String name, int mode) {
                        InMemoryPrefs existing = stores.get(name);
                        if (existing != null) return existing;
                        InMemoryPrefs created = new InMemoryPrefs();
                        InMemoryPrefs prev = stores.putIfAbsent(name, created);
                        return prev != null ? prev : created;
                    }
                };
        SharedPreferences secrets = ctx.getSharedPreferences(Prefs.SECRETS_FILE, 0);
        SharedPreferences vault = ctx.getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, 0);
        Set<String> sharedAccounts = new LinkedHashSet<>();
        if (quarkCookie != null && !quarkCookie.isEmpty()) {
            secrets.edit().putString("netdisk_cred_quark", quarkCookie).apply();
            sharedAccounts.add(NetdiskCookieSync.sha256("quark:" + quarkCookie));
        }
        if (baiduCookie != null && !baiduCookie.isEmpty()) {
            secrets.edit().putString("netdisk_cred_baidu", baiduCookie).apply();
            sharedAccounts.add(NetdiskCookieSync.sha256("baidu:" + baiduCookie));
        }
        Set<String> sharedSites = new LinkedHashSet<>();
        if (authorizedScope != null && !authorizedScope.isEmpty()) {
            sharedSites.add(authorizedScope);
        }
        vault.edit()
                .putStringSet("shared_sites", sharedSites)
                .putStringSet("shared_accounts", sharedAccounts)
                .apply();
        return ctx;
    }

    private static boolean hasCleanCookieHeaderAttributes(String cookie) {
        if (cookie == null) return false;
        String low = cookie.toLowerCase(Locale.ROOT);
        return !low.contains("expires=")
                && !low.contains("max-age=")
                && !low.contains("path=")
                && !low.contains("httponly")
                && !low.contains("samesite=")
                && !low.contains("secure");
    }

    private static void testVector2NetdiskCookieAndSecurity() throws Exception {
        final String baseQuark =
                "__pus=fixture_pus_primary_1234567890; __puus=fixture_puus_old_1234567890; __kp=fixture_kp_1";
        final String baseUc =
                "__pus=fixture_uc_pus_1234567890; __puus=fixture_uc_puus_old_1234; __pugs=fixture_pugs_1";
        final String baseBaidu =
                "BDUSS=fixture_bduss_primary_1234567890123456; STOKEN=fixture_stoken_old_111";

        // 2A-1: Comma-joined multi-Set-Cookie header where Expires=... precedes ", __puus=new_val"
        String commaJoined =
                "__kps=fixture_kps_new; Path=/; Expires=Wed, 21 Oct 2026 07:28:00 GMT, __puus=fixture_new_val_comma; Path=/; Secure; SameSite=None";
        String mergedComma =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth("quark", baseQuark, commaJoined);
        check(
                mergedComma.contains("__pus=fixture_pus_primary_1234567890")
                        && mergedComma.contains("__puus=fixture_new_val_comma")
                        && hasCleanCookieHeaderAttributes(mergedComma),
                "V2-A1",
                "Comma-joined multi-Set-Cookie ('Expires=..., __puus=new_val') preserves __pus, updates __puus, and strips attributes -> got: "
                        + mergedComma);

        // 2A-2: Partial rotated __puus Set-Cookie using Max-Age (without Expires=) or bare __puus=
        String maxAgePartial =
                "__puus=fixture_new_val_maxage; Max-Age=86400; Path=/; HttpOnly; Secure; SameSite=None";
        String mergedMaxAge =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", baseQuark, maxAgePartial);
        String mergedBarePuus =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", baseQuark, "__puus=fixture_new_val_bare");
        check(
                mergedMaxAge.contains("__pus=fixture_pus_primary_1234567890")
                        && mergedMaxAge.contains("__puus=fixture_new_val_maxage")
                        && hasCleanCookieHeaderAttributes(mergedMaxAge)
                        && mergedBarePuus.contains("__pus=fixture_pus_primary_1234567890")
                        && mergedBarePuus.contains("__puus=fixture_new_val_bare"),
                "V2-A2",
                "Partial __puus rotation without Expires= (Max-Age / bare pair) preserves primary __pus and strips attributes -> got maxAge=["
                        + mergedMaxAge
                        + "], bare=["
                        + mergedBarePuus
                        + "]");

        // 2A-3: Cookie revocation / deletion payloads (Max-Age=0, __puus=deleted, __puus=null)
        String deletedMaxAge0 = "__puus=deleted; Max-Age=0; Path=/; Secure";
        String nullSetCookie = "__puus=null; Path=/; HttpOnly";
        String expiredZero =
                "__puus=fixture_expired_tok; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/";
        String resDeleted =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", baseQuark, deletedMaxAge0);
        String resNullPair =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", baseQuark, nullSetCookie);
        String resExpiredZero =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth("quark", baseQuark, expiredZero);
        check(
                resDeleted.contains("__pus=fixture_pus_primary_1234567890")
                        && !resDeleted.toLowerCase(Locale.ROOT).contains("=deleted")
                        && hasCleanCookieHeaderAttributes(resDeleted)
                        && resNullPair.contains("__pus=fixture_pus_primary_1234567890")
                        && !resNullPair.toLowerCase(Locale.ROOT).contains("=null")
                        && resExpiredZero.contains("__pus=fixture_pus_primary_1234567890")
                        && !resExpiredZero.contains("fixture_expired_tok"),
                "V2-A3",
                "Max-Age=0 / __puus=deleted / __puus=null never clobbers primary __pus or poisons cookie -> deleted=["
                        + resDeleted
                        + "], null=["
                        + resNullPair
                        + "], maxAge0=["
                        + resExpiredZero
                        + "]");

        // 2A-4: JSON error strings, loopback/remote URLs, whitespace/CRLF/semicolon floods
        String[] poisonPayloads = {
            "{\"code\":401,\"message\":\"not login\"}",
            "http://127.0.0.1:9978/file/TV/quark.txt",
            "https://pan.example/login",
            "null",
            "undefined",
            "",
            "   \r\n;;;  ;\t;\r\n  "
        };
        boolean allPoisonsBlocked = true;
        String failedPoison = "";
        for (String poison : poisonPayloads) {
            String out =
                    NetdiskCookieSync.mergeCookiePreservingPrimaryAuth("quark", baseQuark, poison);
            if (!baseQuark.equals(out)) {
                allPoisonsBlocked = false;
                failedPoison = poison + " -> " + out;
                break;
            }
        }
        check(
                allPoisonsBlocked,
                "V2-A4",
                "JSON errors, URLs, null/undefined, and CRLF/semicolon floods preserve base cookie"
                        + (allPoisonsBlocked ? "" : " (failed: " + failedPoison + ")"));

        // 2A-5: UC (__pus + rotated __puus) and Baidu (BDUSS + rotated STOKEN)
        String ucRotated =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "uc",
                        baseUc,
                        "__puus=fixture_uc_puus_rotated_9999; Expires=Thu, 25 Dec 2026 08:00:00 GMT; Path=/; HttpOnly");
        String baiduRotated =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "baidu",
                        baseBaidu,
                        "STOKEN=fixture_stoken_rotated_999; Path=/; Domain=.baidu.com; HttpOnly");
        check(
                ucRotated.contains("__pus=fixture_uc_pus_1234567890")
                        && ucRotated.contains("__puus=fixture_uc_puus_rotated_9999")
                        && hasCleanCookieHeaderAttributes(ucRotated)
                        && baiduRotated.contains("BDUSS=fixture_bduss_primary_1234567890123456")
                        && baiduRotated.contains("STOKEN=fixture_stoken_rotated_999")
                        && hasCleanCookieHeaderAttributes(baiduRotated),
                "V2-A5",
                "UC __puus and Baidu STOKEN rotations preserve primary auth and strip attributes -> uc=["
                        + ucRotated
                        + "], baidu=["
                        + baiduRotated
                        + "]");

        // 2A-6: Initially INVALID base cookie is NOT resurrected over a valid incoming cookie
        String freshPlainIncoming =
                "__pus=fixture_fresh_pus_7777777777; __puus=fixture_fresh_puus_8888888888";
        String freshSetCookieIncoming =
                "__pus=fixture_fresh_pus_7777777777; Path=/; Expires=Wed, 21 Oct 2026 07:28:00 GMT; HttpOnly; Secure";
        String fromInvalidBase1 =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", "invalid_stale_garbage", freshPlainIncoming);
        String fromInvalidBase2 =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", "未登录", freshSetCookieIncoming);
        check(
                freshPlainIncoming.equals(fromInvalidBase1)
                        && fromInvalidBase2.contains("__pus=fixture_fresh_pus_7777777777")
                        && !fromInvalidBase2.contains("未登录")
                        && hasCleanCookieHeaderAttributes(fromInvalidBase2),
                "V2-A6",
                "Initially invalid base cookie is never resurrected over valid incoming cookie and Set-Cookie attributes are stripped -> got1=["
                        + fromInvalidBase1
                        + "], got2=["
                        + fromInvalidBase2
                        + "]");

        // 2B-1: isCloudDriveCapableSite against sneaky lookalikes vs legitimate cloud spiders
        check(
                !NetdiskCookieSync.isCloudDriveCapableSite("玩偶", "csp_Other")
                        && !NetdiskCookieSync.isCloudDriveCapableSite("Product", "")
                        && !NetdiskCookieSync.isCloudDriveCapableSite("普通影视", "csp_AppYsV2")
                        && !NetdiskCookieSync.isCloudDriveCapableSite(
                                "普通JS源", "https://repo.example/js/vod_cms.js")
                        && !NetdiskCookieSync.isCloudDriveCapableSite(
                                "普通PY源", "https://repo.example/py/vod_cms.py")
                        && NetdiskCookieSync.isCloudDriveCapableSite("玩偶哥哥", "csp_Wogg")
                        && NetdiskCookieSync.isCloudDriveCapableSite("玩偶Guard", "csp_WoGGGuard")
                        && NetdiskCookieSync.isCloudDriveCapableSite(
                                "玩偶JS", "https://repo.example/js/wogg.js"),
                "V2-B1a",
                "isCloudDriveCapableSite blocks csp_Other('玩偶'), empty api('Product'), and plain JS/PY VOD spiders");

        boolean englishSubstringSafe =
                !NetdiskCookieSync.isCloudDriveCapableSite("动漫站", "csp_Calibur")
                        && !NetdiskCookieSync.isCloudDriveCapableSite("影视站", "csp_Lucky")
                        && !NetdiskCookieSync.isCloudDriveCapableSite(
                                "普通影视JS", "https://repo.example/20261115/vod_cms.js");
        check(
                englishSubstringSafe,
                "V2-B1b",
                "isCloudDriveCapableSite avoids false-positive substring matches on csp_Calibur ('ali'), csp_Lucky ('uc'), or '/20261115/' ('115')");

        // 2B-2: csp_WoGGGuard must NOT leak raw quark_cookie or Cloud-drive grant when scope is
        // empty
        Map<String, String> vault = new LinkedHashMap<>();
        vault.put("quark", baseQuark);
        vault.put("uc", baseUc);
        vault.put("baidu", baseBaidu);

        Object guardNullEmptyScope =
                NetdiskCookieSync.rewriteSiteExtForRuntime(
                        null, "玩偶哥哥", "csp_WoGGGuard", vault, 19978, "");
        String guardJsonEmptyScope =
                String.valueOf(
                        NetdiskCookieSync.rewriteSiteExtForRuntime(
                                "{\"site\":\"https://wogg.example\"}",
                                "玩偶哥哥",
                                "csp_WoGGGuard",
                                vault,
                                19978,
                                ""));
        String guardSlotJsonEmptyScope =
                String.valueOf(
                        NetdiskCookieSync.rewriteSiteExtForRuntime(
                                "{\"site\":\"https://wogg.example\",\"quark_cookie\":\"\"}",
                                "玩偶哥哥",
                                "csp_WoGGGuard",
                                vault,
                                19978,
                                ""));
        check(
                guardNullEmptyScope == null
                        && !guardJsonEmptyScope.contains("fixture_pus_primary")
                        && !guardJsonEmptyScope.contains("grant=")
                        && !guardJsonEmptyScope.contains("Cloud-drive")
                        && !guardSlotJsonEmptyScope.contains("fixture_pus_primary"),
                "V2-B2",
                "csp_WoGGGuard never leaks raw quark_cookie or Cloud-drive grant when scope is empty -> basic="
                        + guardJsonEmptyScope
                        + ", preSlot="
                        + guardSlotJsonEmptyScope);

        // 2B-3: rewriteRuntimeLoopbackAccountUrl blocks unauthorized scopes & lookalike hosts
        Context authCtx = createFakeAccountContext("scope_authorized_1", baseQuark, baseBaidu);
        String legitimateLoopback = "http://127.0.0.1:9978/file/TV/quark.txt";
        String rewrittenAuth =
                NetdiskCookieSync.rewriteRuntimeLoopbackAccountUrl(
                        authCtx, legitimateLoopback, 19978, "scope_authorized_1");
        check(
                rewrittenAuth.startsWith(
                                "http://127.0.0.1:19978/file/account/scope_authorized_1/quark?grant=")
                        && NetdiskCookieSync.authorizedSiteAccounts(authCtx, "scope_unauth")
                                .isEmpty(),
                "V2-B3a",
                "Authorized scope rewrites loopback quark.txt to scoped grant URL");

        String unauthRewrite =
                NetdiskCookieSync.rewriteRuntimeLoopbackAccountUrl(
                        authCtx, legitimateLoopback, 19978, "scope_unauthorized_999");
        String emptyScopeRewrite =
                NetdiskCookieSync.rewriteRuntimeLoopbackAccountUrl(
                        authCtx, legitimateLoopback, 19978, "");
        String[] adversarialUrls = {
            "http://127.0.0.1.evil.example/file/TV/quark.txt",
            "http://127.0.0.1.evil.example:9978/file/TV/quark.txt",
            "http://localhost.evil.example:9978/file/TV/quark.txt",
            "http://evil.example/file/TV/quark.txt",
            "http://127.0.0.1:9978@evil.example/file/TV/quark.txt",
            "https://127.0.0.1:9978/file/TV/quark.txt"
        };
        boolean allLookalikesBlocked =
                legitimateLoopback.equals(unauthRewrite)
                        && legitimateLoopback.equals(emptyScopeRewrite);
        String leakedUrl = "";
        for (String adv : adversarialUrls) {
            String out =
                    NetdiskCookieSync.rewriteRuntimeLoopbackAccountUrl(
                            authCtx, adv, 19978, "scope_authorized_1");
            if (!adv.equals(out) || out.contains("grant=")) {
                allLookalikesBlocked = false;
                leakedUrl = adv + " -> " + out;
                break;
            }
        }
        check(
                allLookalikesBlocked,
                "V2-B3b",
                "rewriteRuntimeLoopbackAccountUrl blocks unauthorized/empty scopes and all lookalike non-loopback hosts"
                        + (allLookalikesBlocked ? "" : " (LEAKED: " + leakedUrl + ")"));

        // 2C-1: Account A -> Account B switch never creates split-brain hybrid cookie
        String accountA =
                "__pus=fixture_pus_account_A_1111111111; __puus=fixture_puus_A_1111; __uid=uid_account_A";
        String accountBSetCookie =
                "__pus=fixture_pus_account_B_2222222222; __puus=fixture_puus_B_2222; Path=/; Expires=Wed, 21 Oct 2026 07:28:00 GMT; HttpOnly; Secure";
        String switchedQuark =
                NetdiskCookieSync.mergeCookiePreservingPrimaryAuth(
                        "quark", accountA, accountBSetCookie);
        check(
                switchedQuark.contains("__pus=fixture_pus_account_B_2222222222")
                        && switchedQuark.contains("__puus=fixture_puus_B_2222")
                        && !switchedQuark.contains("account_A")
                        && hasCleanCookieHeaderAttributes(switchedQuark),
                "V2-C1",
                "Account A -> Account B login replaces Account A cleanly without split-brain __uid/__puus residue -> got: "
                        + switchedQuark);

        // 2C-2: hasCompleteCleanCookieAuth & isCredentialLikeKey precision
        boolean completeAuthChecks =
                NetdiskCookieSync.hasCompleteCleanCookieAuth("quark", baseQuark)
                        && !NetdiskCookieSync.hasCompleteCleanCookieAuth(
                                "quark", "__puus=fixture_only_puus_1234567890")
                        && !NetdiskCookieSync.hasCompleteCleanCookieAuth(
                                "quark", baseQuark + "; Path=/; HttpOnly")
                        && NetdiskCookieSync.isCredentialLikeKey("quark_cookie")
                        && NetdiskCookieSync.isCredentialLikeKey("Wex_quark_cookie")
                        && NetdiskCookieSync.isCredentialLikeKey("quarkck")
                        && NetdiskCookieSync.isCredentialLikeKey("uc_ut")
                        && !NetdiskCookieSync.isCredentialLikeKey("quark_cookie_time")
                        && !NetdiskCookieSync.isCredentialLikeKey("quark_nick")
                        && !NetdiskCookieSync.isCredentialLikeKey("quark_uid")
                        && !NetdiskCookieSync.isCredentialLikeKey("quark_switch")
                        && !NetdiskCookieSync.isCredentialLikeKey("Wex_ucpan_device_id")
                        && !NetdiskCookieSync.isCredentialLikeKey("quark_check")
                        && !NetdiskCookieSync.isCredentialLikeKey("quark_lock");
        check(
                completeAuthChecks,
                "V2-C2",
                "hasCompleteCleanCookieAuth rejects __puus-only/Set-Cookie strings and isCredentialLikeKey blocks metadata/timestamp/toggle keys");

        // 2C-3: PG cache file unauthorized drive guard, trailing '+' strip, JS composite keys &
        // PrivacySpace isolation
        Map<String, String> baiduOnlyVault = Collections.singletonMap("baidu", baseBaidu);
        String unauthQuarkPg =
                String.valueOf(
                        NetdiskCookieSync.rewriteSiteExtForRuntime(
                                "http://127.0.0.1:9978/file/TV/.quark_user.pg",
                                "玩偶",
                                "csp_Wogg",
                                baiduOnlyVault,
                                19978,
                                "scope_authorized_1"));
        String plusRuntimeUrl =
                NetdiskCookieSync.rewriteRuntimeLoopbackAccountUrl(
                        authCtx,
                        "http://127.0.0.1:9978/file/TV/tokenm.json+",
                        19978,
                        "scope_authorized_1");
        boolean jsCompositeOk =
                "quark".equals(NetdiskCookieSync.driveForJsStorageCompositeKey("box\nquark_cookie"))
                        && "quark"
                                .equals(
                                        NetdiskCookieSync.driveForJsStorageCompositeKey(
                                                "quark:cookie"))
                        && NetdiskCookieSync.driveForJsStorageCompositeKey(
                                        "quark\nquark_cookie_time")
                                == null;
        boolean privacyIsolated;
        PrivacySpace.active = true;
        try {
            String privLoopback =
                    NetdiskCookieSync.rewriteRuntimeLoopbackAccountUrl(
                            authCtx, legitimateLoopback, 19978, "scope_authorized_1");
            String privJsHeal =
                    NetdiskCookieSync.healScopedJsStorageCredential(
                            authCtx, "scope_authorized_1", "quark:cookie", "");
            privacyIsolated = legitimateLoopback.equals(privLoopback) && "".equals(privJsHeal);
        } finally {
            PrivacySpace.active = false;
        }
        String unauthScopeJsHeal =
                NetdiskCookieSync.healScopedJsStorageCredential(
                        authCtx, NetdiskCookieSync.UNAUTHORIZED_SCOPE, "quark:cookie", "");
        check(
                "http://127.0.0.1:9978/file/TV/.quark_user.pg".equals(unauthQuarkPg)
                        && plusRuntimeUrl.contains("?grant=")
                        && !plusRuntimeUrl.endsWith("+")
                        && jsCompositeOk
                        && privacyIsolated
                        && "".equals(unauthScopeJsHeal),
                "V2-C3",
                ".quark_user.pg blocked without quark grant, trailing '+' stripped on grant URL, JS \\n/: keys parsed, PrivacySpace & UNAUTHORIZED_SCOPE fail-closed");
    }

    // =========================================================================
    // Vector 3: Pan-Search vs Wogg Catalog Adversarial Matrix
    // =========================================================================

    private static Cms.Site site(
            String key, String name, String api, int type, boolean searchable) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.name = name;
        s.api = api;
        s.type = type;
        s.searchable = searchable;
        return s;
    }

    private static SourceEngine mockEngine(
            final String homeJson,
            final String homeVideosJson,
            final boolean throwHomeVideos,
            final String cat1Json,
            final boolean throwCategory,
            final AtomicInteger categoryCalls) {
        return new SourceEngine() {
            @Override
            public String home() {
                return homeJson;
            }

            @Override
            public String homeVideos() throws Exception {
                if (throwHomeVideos) throw new IOException("homeVideoContent unsupported");
                return homeVideosJson;
            }

            @Override
            public String category(String id, int page) throws Exception {
                if (categoryCalls != null) categoryCalls.incrementAndGet();
                if (throwCategory) throw new IOException("category fetch failed for id=" + id);
                if ("1".equals(id) && page == 1) return cat1Json;
                return "{\"list\":[]}";
            }

            @Override
            public String detail(String id) {
                return "{\"list\":[]}";
            }

            @Override
            public String search(String keyword, int page) {
                return "{\"list\":[]}";
            }

            @Override
            public String player(String flag, String id) {
                return "{\"url\":\"\"}";
            }

            @Override
            public boolean requiresExternalRuntime() {
                return false;
            }

            @Override
            public void close() {}
        };
    }

    private static void testVector3PanSearchVsWoggMatrix() throws Exception {
        List<Cms.Category> emptyCats = Collections.emptyList();
        List<Cms.Category> placeholderCats =
                Arrays.asList(
                        new Cms.Category("jarsearch", "仅支持搜索"),
                        new Cms.Category("cat:hot", "网盘搜索源"));
        List<Cms.Category> realCats =
                Arrays.asList(new Cms.Category("1", "电影"), new Cms.Category("2", "剧集"));
        List<Cms.Video> emptyVids = Collections.emptyList();
        Cms.Video sampleVid = new Cms.Video();
        sampleVid.id = "v1";
        sampleVid.title = "测试正片";
        List<Cms.Video> nonEmptyVids = Collections.singletonList(sampleVid);

        // 3A: Wogg-family catalog sites (Wogg, Wobg, Mogg, Muou, Ouge, Labi, Duoduo)
        Cms.Site[] woggFamily = {
            site("wogg", "👽玩偶哥哥 | 4K", "csp_Wogg", 3, true),
            site("wogg_guard", "👽玩偶Guard", "csp_WoGGGuard", 3, true),
            site("wobg", "玩偶表哥 | 4K", "csp_Wobg", 3, true),
            site("mogg", "魔歌 | 4K", "csp_Mogg", 3, true),
            site("muou", "木偶┃4K", "csp_Muou", 3, true),
            site("ouge", "欧歌┃4K", "csp_Ouge", 3, true),
            site("labi", "蜡笔┃4K", "csp_Labi", 3, true),
            site("duoduo", "多多┃4K", "csp_Duoduo", 3, true)
        };
        for (Cms.Site wf : woggFamily) {
            boolean notPan = !PanSearchSupport.isPanSearchSite(wf);
            boolean emptyStateNotSearchOnly =
                    !PanSearchSupport.isSearchOnlyEmptyState(wf, emptyCats, emptyVids)
                            && !PanSearchSupport.isSearchOnlyEmptyState(wf, realCats, emptyVids)
                            && !PanSearchSupport.isSearchOnlyEmptyState(
                                    wf, placeholderCats, nonEmptyVids);

            // Fallback recovery via category("1", 1) when homeContent returns empty class + list
            List<Cms.Category> recoveredCats = new ArrayList<>();
            AtomicInteger catCalls = new AtomicInteger(0);
            SourceEngine okEng =
                    mockEngine(
                            "{\"class\":[],\"list\":[]}",
                            "{\"list\":[]}",
                            false,
                            "{\"list\":[{\"vod_id\":\"id1\",\"vod_name\":\"剧集1\",\"vod_pic\":\"https://img.example/1.jpg\"}]}",
                            false,
                            catCalls);
            MobileHomePage.ResolvedHomeListing resolved =
                    MobileHomePage.resolveHomeListingWithOrigin(
                            okEng, wf, "{\"class\":[],\"list\":[]}", recoveredCats);

            // Throwing category("1", 1) on Wogg catalog must propagate exception (not mask outage)
            boolean propagatedThrow = false;
            try {
                MobileHomePage.resolveHomeListingWithOrigin(
                        mockEngine(
                                "{\"class\":[],\"list\":[]}",
                                "{\"list\":[]}",
                                false,
                                "{\"list\":[]}",
                                true,
                                null),
                        wf,
                        "{\"class\":[],\"list\":[]}",
                        new ArrayList<>());
            } catch (IOException expected) {
                propagatedThrow = true;
            }
            check(
                    notPan
                            && emptyStateNotSearchOnly
                            && resolved.listing.videos.size() == 1
                            && "1".equals(resolved.effectiveCategoryId)
                            && resolved.fromFirstCategoryFallback
                            && recoveredCats.size() == 4
                            && propagatedThrow,
                    "V3-A:" + wf.key,
                    wf.name
                            + " ("
                            + wf.api
                            + ") preserved as catalog site, recovers 4 tabs via category('1',1), propagates network error");
        }

        // 3B: Normal CMS VOD sites (AppYsV2, XML CMS, and standard Apple CMS /at/json/ VOD)
        Cms.Site[] normalCmsSites = {
            site("appys", "常规影视App", "csp_AppYsV2", 3, true),
            site("cms_xml", "采集XML站", "https://cms.example/api.php/provide/vod/at/xml/", 0, true),
            site("cms_json", "采集JSON站", "https://cms.example/api.php/provide/vod/at/json/", 1, true)
        };
        for (Cms.Site cms : normalCmsSites) {
            boolean notPan = !PanSearchSupport.isPanSearchSite(cms);
            boolean emptyCatsNotSearch =
                    !PanSearchSupport.isSearchOnlyEmptyState(cms, emptyCats, emptyVids);
            boolean realCatsNotSearch =
                    !PanSearchSupport.isSearchOnlyEmptyState(cms, realCats, emptyVids);
            boolean placeholderOnlyIsSearch =
                    PanSearchSupport.isSearchOnlyEmptyState(cms, placeholderCats, emptyVids);
            boolean nonEmptyNotSearch =
                    !PanSearchSupport.isSearchOnlyEmptyState(cms, placeholderCats, nonEmptyVids);
            check(
                    notPan
                            && emptyCatsNotSearch
                            && realCatsNotSearch
                            && placeholderOnlyIsSearch
                            && nonEmptyNotSearch,
                    "V3-B:" + cms.key,
                    "Normal CMS VOD site ("
                            + cms.api
                            + ") notPan="
                            + notPan
                            + ", realCatsEmptyVids->searchOnly="
                            + !realCatsNotSearch);
        }

        // 3C: Config Center pseudo-sites (never classified as PanSearch or SearchOnlyEmptyState)
        Cms.Site[] configSites = {
            site("cfg_center", "配置中心", "csp_ConfigCenter", 3, true),
            site("pan_cfg", "网盘配置", "csp_PanConfig", 3, true),
            site("mydrive", "我的云盘", "csp_MyDrive", 3, false)
        };
        for (Cms.Site cs : configSites) {
            boolean neverPan = !PanSearchSupport.isPanSearchSite(cs);
            boolean neverSearchWorkbench =
                    !PanSearchSupport.isSearchOnlyEmptyState(cs, emptyCats, emptyVids)
                            && !PanSearchSupport.isSearchOnlyEmptyState(
                                    cs, placeholderCats, emptyVids);
            AtomicInteger catCalls = new AtomicInteger(0);
            MobileHomePage.resolveHomeListingWithOrigin(
                    mockEngine(
                            "{\"class\":[],\"list\":[]}",
                            "{\"list\":[]}",
                            false,
                            "{\"list\":[]}",
                            true,
                            catCalls),
                    cs,
                    "{\"class\":[],\"list\":[]}",
                    new ArrayList<>());
            check(
                    neverPan && neverSearchWorkbench && catCalls.get() == 0,
                    "V3-C:" + cs.key,
                    "Config Center site ("
                            + cs.api
                            + ") never classified as pan-search and skips category('1',1)");
        }

        // 3D: Genuine PanSearch sites (盘搜, 易搜, 纸条, pansou://) across empty/placeholder/real
        // categories and throwing category('1', 1) & homeVideos() engines
        Cms.Site[] panSites = {
            site("pansou", "盘搜┃综合", "csp_PanSou", 3, true),
            site("yiso", "易搜┃网盘", "csp_YiSo", 3, true),
            site("zhitiao", "📜纸条┃搜盘", "csp_Paper", 3, true),
            site("zhitiao_pure", "📜小纸条", "csp_Paper", 3, true),
            site("pansou_proto", "聚合搜", "pansou://hub.example/api", 3, true)
        };
        for (Cms.Site ps : panSites) {
            boolean recognized = PanSearchSupport.isPanSearchSite(ps);
            boolean searchOnEmpty =
                    PanSearchSupport.isSearchOnlyEmptyState(ps, emptyCats, emptyVids);
            boolean searchOnPlaceholder =
                    PanSearchSupport.isSearchOnlyEmptyState(ps, placeholderCats, emptyVids);
            boolean notEmptyWhenHasVideos =
                    !PanSearchSupport.isSearchOnlyEmptyState(ps, emptyCats, nonEmptyVids);

            AtomicInteger catCalls = new AtomicInteger(0);
            boolean survivedThrowingCategory = false;
            try {
                MobileHomePage.resolveHomeListingWithOrigin(
                        mockEngine(
                                "{\"class\":[],\"list\":[]}",
                                "{\"list\":[]}",
                                false,
                                "{\"list\":[]}",
                                true,
                                catCalls),
                        ps,
                        "{\"class\":[],\"list\":[]}",
                        new ArrayList<>());
                survivedThrowingCategory = true;
            } catch (Exception ignored) {
            }

            boolean survivedThrowingHomeVideos = false;
            try {
                MobileHomePage.resolveHomeListingWithOrigin(
                        mockEngine(
                                "{\"class\":[],\"list\":[]}",
                                "{\"list\":[]}",
                                true,
                                "{\"list\":[]}",
                                true,
                                null),
                        ps,
                        "{\"class\":[],\"list\":[]}",
                        new ArrayList<>());
                survivedThrowingHomeVideos = true;
            } catch (Exception ignored) {
            }

            check(
                    recognized
                            && searchOnEmpty
                            && searchOnPlaceholder
                            && notEmptyWhenHasVideos
                            && catCalls.get() == 0
                            && survivedThrowingCategory
                            && survivedThrowingHomeVideos,
                    "V3-D:" + ps.key,
                    "PanSearch site ("
                            + ps.name
                            + " / "
                            + ps.api
                            + "): recognized="
                            + recognized
                            + ", catCalls="
                            + catCalls.get()
                            + ", survivedCatThrow="
                            + survivedThrowingCategory
                            + ", survivedHomeVidThrow="
                            + survivedThrowingHomeVideos);
        }
    }

    // =========================================================================
    // Vector 4: Hero Auto-Carousel & Scrape Disable Edge Cases
    // =========================================================================

    private static boolean heroOk(
            int slideCount,
            boolean autoEnabled,
            boolean reducedMotion,
            boolean attached,
            boolean windowFocus,
            boolean foreground,
            int tab,
            boolean onHome,
            boolean overlayOpen,
            boolean dragging,
            boolean springMoving,
            long nowMs,
            long lastTouchMs,
            int scrollY,
            int maxTopScrollY) {
        return MobileHomePage.shouldAutoAdvanceHero(
                slideCount,
                autoEnabled,
                reducedMotion,
                attached,
                windowFocus,
                foreground,
                tab,
                onHome,
                overlayOpen,
                dragging,
                springMoving,
                nowMs,
                lastTouchMs,
                scrollY,
                maxTopScrollY);
    }

    private static void testVector4HeroAndScrapeBoundaries() throws Exception {
        // 4A-1: Slide count boundaries (-1, 0, 1 -> false; 2 -> true)
        check(
                MobileHomePage.HERO_AUTO_ADVANCE_INTERVAL_MS == 6000L
                        && MobileHomePage.HERO_MANUAL_COOLDOWN_MS == 4500L
                        && !heroOk(
                                -1,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                0,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                1,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && heroOk(
                                2,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80),
                "V4-A1",
                "shouldAutoAdvanceHero slideCount boundaries (-1, 0, 1 -> false; 2 -> true) & 6000ms/4500ms constants");

        // 4A-2: Exact 4500ms manual touch cooldown boundary & negative/overflow timestamps
        boolean before4500 =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        6_499L,
                        2_000L,
                        0,
                        80);
        boolean exact4500 =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        6_500L,
                        2_000L,
                        0,
                        80);
        boolean clockBackwards =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        1_000L,
                        5_000L,
                        0,
                        80);
        boolean overflowUnderflow =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        Long.MIN_VALUE + 100L,
                        1_000L,
                        0,
                        80);
        boolean maxLongBefore =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        Long.MAX_VALUE,
                        Long.MAX_VALUE - 4_499L,
                        0,
                        80);
        boolean maxLongExact =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        Long.MAX_VALUE,
                        Long.MAX_VALUE - 4_500L,
                        0,
                        80);
        check(
                !before4500
                        && exact4500
                        && !clockBackwards
                        && !overflowUnderflow
                        && !maxLongBefore
                        && maxLongExact,
                "V4-A2",
                "Exact 4500ms cooldown & negative/overflow timestamps (4499ms="
                        + before4500
                        + ", 4500ms="
                        + exact4500
                        + ", underflow="
                        + overflowUnderflow
                        + ")");

        // 4A-3: Exact maxTopScrollYPx boundary & single-flag vetoes (PiP/background, overlay,
        // reduced motion, springMoving, dragging, unattached, unfocused, wrong tab)
        boolean atMaxScroll =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        10_000L,
                        0L,
                        80,
                        80);
        boolean overMaxScroll =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        10_000L,
                        0L,
                        81,
                        80);
        boolean negOverscroll =
                heroOk(
                        3,
                        true,
                        false,
                        true,
                        true,
                        true,
                        MobileRootShell.TAB_HOME,
                        true,
                        false,
                        false,
                        false,
                        10_000L,
                        0L,
                        -24,
                        80);
        boolean floorAt16 =
                heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                16,
                                0)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                17,
                                0);
        boolean singleFlagVetoes =
                !heroOk(
                                3,
                                false,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                true,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                false,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                false,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                false,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_SEARCH,
                                true,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                false,
                                false,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                true,
                                false,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                true,
                                false,
                                10_000L,
                                0L,
                                0,
                                80)
                        && !heroOk(
                                3,
                                true,
                                false,
                                true,
                                true,
                                true,
                                MobileRootShell.TAB_HOME,
                                true,
                                false,
                                false,
                                true,
                                10_000L,
                                0L,
                                0,
                                80);
        check(
                atMaxScroll && !overMaxScroll && negOverscroll && floorAt16 && singleFlagVetoes,
                "V4-A3",
                "Exact maxTopScrollYPx boundary (80->true, 81->false, 16px floor) and all 10 single-flag vetoes hold");

        // 4B: MobileSeriesScrape corrupt JSON, null fields, disabled:false vs disabled:true
        JSONObject disabledTrue = MobileSeriesScrape.createDisabledBinding();
        JSONObject disabledFalse = new JSONObject().put("disabled", false).put("id", "999");
        JSONObject disabledNull = new JSONObject().put("disabled", JSONObject.NULL);
        JSONObject validTvBinding =
                new JSONObject()
                        .put("disabled", false)
                        .put("kind", "tv")
                        .put("title", "测试综艺 第一季")
                        .put("episodes", new JSONObject().put("1", "刮削第一期").put("12", "刮削第十二期"))
                        .put("episodeOverviews", new JSONObject().put("1", "第一期简介"));
        JSONObject corruptHybridDisabled =
                new JSONObject(validTvBinding.toString()).put("disabled", true);
        JSONObject corruptEpisodesString =
                new JSONObject().put("kind", "tv").put("episodes", "not_an_object");

        check(
                MobileSeriesScrape.isDisabledBinding(disabledTrue)
                        && !MobileSeriesScrape.isDisabledBinding(disabledFalse)
                        && !MobileSeriesScrape.isDisabledBinding(disabledNull)
                        && !MobileSeriesScrape.isDisabledBinding(new JSONObject())
                        && !MobileSeriesScrape.isDisabledBinding(null),
                "V4-B1",
                "MobileSeriesScrape.isDisabledBinding distinguishes true vs false / JSONObject.NULL / empty / null");

        check(
                "".equals(MobileSeriesScrape.key("sub", null, "1", "Title"))
                        && "".equals(MobileSeriesScrape.key("sub", "  ", "1", "Title"))
                        && "".equals(MobileSeriesScrape.key("sub", "site", "", "Title"))
                        && "".equals(MobileSeriesScrape.key("sub", "site", "1", "   "))
                        && !MobileSeriesScrape.key(null, "site", "1", "Title").isEmpty()
                        && !MobileSeriesScrape.key(null, "site", "1", "Title")
                                .equals(MobileSeriesScrape.key("", "site", "1", "Title")),
                "V4-B2",
                "MobileSeriesScrape.key handles null/blank fields and isolates null vs empty subscription");

        check(
                "刮削第一期".equals(MobileSeriesScrape.episodeTitle(validTvBinding, "测试综艺", "第01集"))
                        && "刮削第十二期"
                                .equals(
                                        MobileSeriesScrape.episodeTitle(
                                                validTvBinding, "测试综艺", "第十二集"))
                        && "第一期简介"
                                .equals(
                                        MobileSeriesScrape.episodeOverview(
                                                validTvBinding, "测试综艺", "EP01"))
                        && ""
                                .equals(
                                        MobileSeriesScrape.episodeTitle(
                                                validTvBinding, "测试综艺", "第01集预告"))
                        && ""
                                .equals(
                                        MobileSeriesScrape.episodeTitle(
                                                validTvBinding, "测试综艺", "S02E01"))
                        && "".equals(MobileSeriesScrape.episodeTitle(disabledTrue, "测试综艺", "第01集"))
                        && ""
                                .equals(
                                        MobileSeriesScrape.episodeTitle(
                                                corruptEpisodesString, "测试综艺", "第01集"))
                        && "".equals(MobileSeriesScrape.episodeTitle(validTvBinding, null, null))
                        && ""
                                .equals(
                                        MobileSeriesScrape.episodeTitle(
                                                corruptHybridDisabled, "测试综艺", "第01集")),
                "V4-B3",
                "MobileSeriesScrape.episodeTitle handles valid, special, season-mismatch, corrupt, null, and disabled bindings (hybridDisabled='"
                        + MobileSeriesScrape.episodeTitle(corruptHybridDisabled, "测试综艺", "第01集")
                        + "')");
    }

    // =========================================================================
    // Vector 5: Transport, Buffer & CloudMediaProxy Adversarial Torture
    // =========================================================================

    private static void testVector5TransportAndCloudProxy() throws Exception {
        // 5A: MoviePlayer.isCloudDriveOrLocalProxyHost loopback vs external lookalikes & paths
        check(
                MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "127.0.0.1", "http://127.0.0.1:41234/cloud/lease1?_cm_token=a")
                        && MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "localhost", "http://localhost:41234/bluray/lease2?_bd_token=b")
                        && MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "127.0.0.1", "http://127.0.0.1:41234/kcache/seg01.mp4")
                        && MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "127.0.0.1", "http://127.0.0.1:9978/proxy?do=quark&id=1")
                        && !MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "127.0.0.1", "http://127.0.0.1:41234/hls/master.m3u8")
                        && !MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "127.0.0.1", "http://127.0.0.1:41234/cloud/stream.m3u8")
                        && !MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "127.0.0.1", "http://127.0.0.1:41234/cloud/manifest.mpd")
                        && !MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "127.0.0.1.evil.example",
                                "http://127.0.0.1.evil.example/cloud/lease1")
                        && !MoviePlayer.isCloudDriveOrLocalProxyHost(
                                "localhost.evil.example",
                                "http://localhost.evil.example/bluray/lease1"),
                "V5-A1",
                "isCloudDriveOrLocalProxyHost accepts loopback /cloud/, /bluray/, /kcache/, /proxy and rejects /hls/, .m3u8, .mpd, and loopback lookalikes");

        boolean nullHostSafe = false;
        String nullDiag = "";
        try {
            nullHostSafe =
                    !MoviePlayer.isCloudDriveOrLocalProxyHost(
                            null, "https://media.example/video.mkv");
            nullDiag = "returned false";
        } catch (Throwable t) {
            nullDiag = "threw " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        check(
                nullHostSafe,
                "V5-A2a",
                "isCloudDriveOrLocalProxyHost handles null host without NullPointerException ("
                        + nullDiag
                        + ")");

        boolean upperLocalhost =
                MoviePlayer.isCloudDriveOrLocalProxyHost(
                        "LOCALHOST", "http://localhost:41234/cloud/lease1");
        boolean upperQuark =
                MoviePlayer.isCloudDriveOrLocalProxyHost(
                        "DRIVE-PC.QUARK.CN", "https://media.example/file.mkv");
        check(
                upperLocalhost && upperQuark,
                "V5-A2b",
                "isCloudDriveOrLocalProxyHost matches mixed/uppercase hosts case-insensitively (upperLocalhost="
                        + upperLocalhost
                        + ", upperQuark="
                        + upperQuark
                        + ")");

        boolean lookalikeQuark =
                MoviePlayer.isCloudDriveOrLocalProxyHost(
                        "quark.cn.evil.example", "https://quark.cn.evil.example/video.mkv");
        boolean lookalikeUc =
                MoviePlayer.isCloudDriveOrLocalProxyHost(
                        "uc.cn.evil.example", "https://uc.cn.evil.example/video.mkv");
        boolean lookalikeAlipan =
                MoviePlayer.isCloudDriveOrLocalProxyHost(
                        "alipan.evil.example", "https://alipan.evil.example/video.mkv");
        check(
                !lookalikeQuark && !lookalikeUc && !lookalikeAlipan,
                "V5-A2c",
                "isCloudDriveOrLocalProxyHost rejects external domain suffix lookalikes (quark.cn.evil.example="
                        + lookalikeQuark
                        + ", uc.cn.evil.example="
                        + lookalikeUc
                        + ", alipan.evil.example="
                        + lookalikeAlipan
                        + ")");

        // 5B: resolveLoadControlProfile & safeBufferBytes extreme inputs
        int[] memClasses = {-1, 0, 64, 128, 256, 384, 1024};
        int[] bufSecs = {-100, 0, 30, 9999};
        boolean allProfilesValid = true;
        String badProfile = "";
        for (int mem : memClasses) {
            for (boolean lowRam : new boolean[] {false, true}) {
                for (int sec : bufSecs) {
                    for (boolean ijk : new boolean[] {false, true}) {
                        MoviePlayer.LoadControlProfile p =
                                MoviePlayer.resolveLoadControlProfile(mem, lowRam, sec, ijk);
                        int expectedStart = ijk ? 180 : 200;
                        int expectedRebuf = ijk ? 550 : 650;
                        boolean orderOk =
                                p.startBufferMs == expectedStart
                                        && p.rebufferMs == expectedRebuf
                                        && p.startBufferMs <= p.minBufferMs
                                        && p.rebufferMs <= p.minBufferMs
                                        && p.minBufferMs <= p.maxBufferMs
                                        && !p.prioritizeTimeOverSize;
                        boolean tierOk;
                        if (lowRam || (mem > 0 && mem <= 128)) {
                            tierOk =
                                    p.targetBufferBytes == 16 * 1024 * 1024
                                            && p.maxBufferMs <= 16_000;
                        } else if (mem > 0 && mem <= 256) {
                            tierOk = p.targetBufferBytes == 32 * 1024 * 1024;
                        } else if (mem >= 384) {
                            tierOk = p.targetBufferBytes == 128 * 1024 * 1024;
                        } else {
                            tierOk = p.targetBufferBytes == 64 * 1024 * 1024;
                        }
                        if (!orderOk || !tierOk) {
                            allProfilesValid = false;
                            badProfile =
                                    "mem="
                                            + mem
                                            + ",lowRam="
                                            + lowRam
                                            + ",sec="
                                            + sec
                                            + ",ijk="
                                            + ijk;
                            break;
                        }
                    }
                }
            }
        }
        check(
                allProfilesValid,
                "V5-B1",
                "resolveLoadControlProfile satisfies all Media3 buffer & RAM tier invariants across 112 extreme combinations"
                        + (allProfilesValid ? "" : " (failed: " + badProfile + ")"));

        long min48 = 48L * 1024 * 1024;
        long max256 = 256L * 1024 * 1024;
        long overflowProbeHeap = (Long.MAX_VALUE / 45L) + 1000L;
        boolean safeBufOk =
                MoviePlayer.safeBufferBytes(-1L) == min48
                        && MoviePlayer.safeBufferBytes(0L) == min48
                        && MoviePlayer.safeBufferBytes(64L * 1024 * 1024) == min48
                        && MoviePlayer.safeBufferBytes(200L * 1024 * 1024) == 90 * 1024 * 1024
                        && MoviePlayer.safeBufferBytes(1024L * 1024 * 1024) == max256
                        && MoviePlayer.safeBufferBytes(overflowProbeHeap) == max256
                        && MoviePlayer.safeBufferBytes(Long.MAX_VALUE) == max256;
        check(
                safeBufOk,
                "V5-B2",
                "safeBufferBytes clamps monotonically within [48MiB, 256MiB] without 64-bit overflow ((Long.MAX_VALUE/45)+1000 -> "
                        + MoviePlayer.safeBufferBytes(overflowProbeHeap)
                        + ")");

        // 5C: Live loopback HTTP server torture against CloudMediaProxy
        runCloudMediaProxyLoopbackTorture();
    }

    private static byte expectedMediaByte(long pos) {
        return (byte) ((pos * 31L + (pos >>> 11) * 17L + 0x5AL) & 0xFF);
    }

    private static final class SyntheticRangeServer implements Closeable {
        final ServerSocket server;
        final long totalBytes;
        final List<String> recordedRanges = new CopyOnWriteArrayList<>();
        volatile int maxBytesPer206 = Integer.MAX_VALUE;
        volatile long chunkDelayMs = 0L;
        volatile boolean corruptNextContentRange = false;
        private volatile boolean closed = false;
        private final ExecutorService pool =
                Executors.newCachedThreadPool(
                        r -> {
                            Thread t = new Thread(r, "test-upstream-range");
                            t.setDaemon(true);
                            return t;
                        });

        SyntheticRangeServer(long totalBytes) throws IOException {
            this.totalBytes = totalBytes;
            this.server = new ServerSocket();
            this.server.setReuseAddress(true);
            this.server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            Thread accept =
                    new Thread(
                            () -> {
                                while (!closed) {
                                    try {
                                        final Socket s = server.accept();
                                        pool.execute(() -> handle(s));
                                    } catch (Throwable e) {
                                        if (closed) break;
                                    }
                                }
                            },
                            "test-upstream-accept");
            accept.setDaemon(true);
            accept.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort() + "/media/remux.mkv";
        }

        private void handle(Socket socket) {
            try (Socket s = socket) {
                s.setSoTimeout(10_000);
                InputStream in = new BufferedInputStream(s.getInputStream(), 4096);
                OutputStream out = new BufferedOutputStream(s.getOutputStream(), 65536);
                String reqLine = readHttpLine(in);
                if (reqLine == null || reqLine.isEmpty()) return;
                String rangeHeader = null;
                for (; ; ) {
                    String h = readHttpLine(in);
                    if (h == null || h.isEmpty()) break;
                    if (h.regionMatches(true, 0, "Range:", 0, 6)) {
                        rangeHeader = h.substring(6).trim();
                    }
                }
                if (rangeHeader != null) {
                    recordedRanges.add(rangeHeader);
                }
                long delay = chunkDelayMs;
                if (delay > 0L) {
                    Thread.sleep(delay);
                }
                CloudMediaProxy.RangeSpec spec = CloudMediaProxy.parseClientRange(rangeHeader);
                long start = spec != null && spec.start >= 0 ? spec.start : 0L;
                if (start >= totalBytes) {
                    String h416 =
                            "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                    + "Connection: close\r\n"
                                    + "Content-Range: bytes */"
                                    + totalBytes
                                    + "\r\nContent-Length: 0\r\n\r\n";
                    out.write(h416.getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    return;
                }
                long reqEnd =
                        (spec != null && spec.end >= start)
                                ? Math.min(spec.end, totalBytes - 1L)
                                : (totalBytes - 1L);
                long capEnd = Math.min(reqEnd, start + maxBytesPer206 - 1L);
                int len = (int) (capEnd - start + 1L);

                long reportedStart = start;
                if (corruptNextContentRange && start > 0L) {
                    reportedStart = start + 4096L;
                }
                String head =
                        "HTTP/1.1 206 Partial Content\r\n"
                                + "Connection: close\r\n"
                                + "Accept-Ranges: bytes\r\n"
                                + "Content-Type: video/x-matroska\r\n"
                                + "Content-Range: bytes "
                                + reportedStart
                                + "-"
                                + (reportedStart + len - 1L)
                                + "/"
                                + totalBytes
                                + "\r\n"
                                + "Content-Length: "
                                + len
                                + "\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.US_ASCII));
                byte[] buf = new byte[Math.min(65536, len)];
                long pos = start;
                int remaining = len;
                while (remaining > 0) {
                    int n = Math.min(buf.length, remaining);
                    for (int i = 0; i < n; i++) {
                        buf[i] = expectedMediaByte(pos + i);
                    }
                    out.write(buf, 0, n);
                    pos += n;
                    remaining -= n;
                }
                out.flush();
            } catch (Throwable ignored) {
            }
        }

        private static String readHttpLine(InputStream in) throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\n') break;
                if (c != '\r') bos.write(c);
            }
            if (c == -1 && bos.size() == 0) return null;
            return new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            server.close();
            pool.shutdownNow();
        }
    }

    private static byte[] readFullRangeOverHttp(String url, long start, long endInclusive)
            throws IOException {
        HttpURLConnection conn =
                (HttpURLConnection) new URL(url).openConnection(java.net.Proxy.NO_PROXY);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(20_000);
        String rangeVal =
                endInclusive >= start
                        ? ("bytes=" + start + "-" + endInclusive)
                        : ("bytes=" + start + "-");
        conn.setRequestProperty("Range", rangeVal);
        try {
            int code = conn.getResponseCode();
            if (code != 206 && code != 200) {
                throw new IOException("Unexpected HTTP status: " + code);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(1024 * 1024);
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
            }
            return bos.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private static boolean verifyMediaBytes(byte[] actual, long startOffset, int expectedLen) {
        if (actual == null || actual.length != expectedLen) return false;
        for (int i = 0; i < expectedLen; i++) {
            if (actual[i] != expectedMediaByte(startOffset + i)) {
                return false;
            }
        }
        return true;
    }

    private static void runCloudMediaProxyLoopbackTorture() throws Exception {
        final int totalSize = 7 * 1024 * 1024 + 512 * 1024; // 7.5 MiB = 7,864,320 bytes
        try (SyntheticRangeServer upstream = new SyntheticRangeServer(totalSize);
                CloudMediaProxy proxy = new CloudMediaProxy()) {

            // 5C-1: Multi-MiB transfer verifying 256KiB probe -> 384KiB fast-start slice 0 ->
            // 2MiB parallel workers and 100% byte-exact output
            final AtomicBoolean guardActive = new AtomicBoolean(true);
            CloudMediaProxy.Lease lease1 =
                    proxy.createLease(upstream.url(), Collections.emptyMap(), guardActive::get);
            String proxyUrl1 = proxy.leaseUrl(lease1);

            byte[] fullPayload = readFullRangeOverHttp(proxyUrl1, 0L, -1L);
            boolean saw256KProbe = upstream.recordedRanges.contains("bytes=0-262143");
            boolean saw384KFastStart = upstream.recordedRanges.contains("bytes=262144-655359");
            boolean saw2MiBChunk1 = upstream.recordedRanges.contains("bytes=655360-2752511");
            boolean saw2MiBChunk2 = upstream.recordedRanges.contains("bytes=2752512-4849663");
            check(
                    verifyMediaBytes(fullPayload, 0L, totalSize)
                            && saw256KProbe
                            && saw384KFastStart
                            && saw2MiBChunk1
                            && saw2MiBChunk2
                            && lease1.metrics.currentBufferedBytes.get() == 0L,
                    "V5-C1",
                    "CloudMediaProxy 7.5MiB stream is 100% byte-exact across 256KiB probe -> 384KiB fast-start slice -> 2MiB chunks, bufferedAfter=0");

            // 5C-2: Adversarial short 206 responses mid-stream (512,113-byte prime cap on every
            // 206)
            upstream.recordedRanges.clear();
            upstream.maxBytesPer206 = 512_113;
            CloudMediaProxy.Lease lease2 =
                    proxy.createLease(upstream.url(), Collections.emptyMap(), () -> true);
            byte[] short206Payload = readFullRangeOverHttp(proxy.leaseUrl(lease2), 0L, -1L);
            upstream.maxBytesPer206 = Integer.MAX_VALUE;
            // Wait briefly for any cancelled speculative futures on short-206 boundaries to settle
            waitForZeroBuffer(lease2, 1500L);
            check(
                    verifyMediaBytes(short206Payload, 0L, totalSize)
                            && lease2.metrics.currentBufferedBytes.get() == 0L,
                    "V5-C2",
                    "CloudMediaProxy recovers seamlessly from mid-stream short 206 responses (7,864,320/7,864,320 exact bytes, bufferedAfter="
                            + lease2.metrics.currentBufferedBytes.get()
                            + ")");

            // 5C-3: Rapid seek preemption across 10 concurrent Range requests + zero leaked buffer
            upstream.chunkDelayMs = 25L;
            CloudMediaProxy.Lease seekLease =
                    proxy.createLease(upstream.url(), Collections.emptyMap(), () -> true);
            String seekUrl = proxy.leaseUrl(seekLease);
            List<Thread> abortedSeekers = new ArrayList<>();
            for (int s = 0; s < 9; s++) {
                final long seekStart = s * 393_216L; // >256KiB open-ended -> full window preemption
                Thread seeker =
                        new Thread(
                                () -> {
                                    HttpURLConnection c = null;
                                    try {
                                        c =
                                                (HttpURLConnection)
                                                        new URL(seekUrl)
                                                                .openConnection(
                                                                        java.net.Proxy.NO_PROXY);
                                        c.setRequestProperty(
                                                "Range",
                                                "bytes=" + seekStart + "-" + (totalSize - 1));
                                        try (InputStream in = c.getInputStream()) {
                                            byte[] small = new byte[8192];
                                            in.read(small);
                                        }
                                    } catch (Throwable ignored) {
                                    } finally {
                                        if (c != null) c.disconnect();
                                    }
                                });
                abortedSeekers.add(seeker);
                seeker.start();
                Thread.sleep(15L);
            }
            // 10th final seek reads from offset 4,718,592 (4.5 MiB) to EOF (3.0 MiB span)
            final long finalSeekOffset = 4_718_592L;
            final int expectedTailLen = (int) (totalSize - finalSeekOffset);
            byte[] finalSeekData = readFullRangeOverHttp(seekUrl, finalSeekOffset, totalSize - 1L);
            for (Thread t : abortedSeekers) t.join(3000L);
            upstream.chunkDelayMs = 0L;
            waitForZeroBuffer(seekLease, 2000L);
            long bufferedBeforeClose = seekLease.metrics.currentBufferedBytes.get();
            proxy.releaseLease(seekLease);
            waitForZeroBuffer(seekLease, 1000L);
            long bufferedAfterRelease = seekLease.metrics.currentBufferedBytes.get();

            check(
                    verifyMediaBytes(finalSeekData, finalSeekOffset, expectedTailLen)
                            && seekLease.metrics.preemptedRequests.get() >= 1
                            && seekLease.metrics.cancelledWindows.get() >= 1
                            && seekLease.metrics.peakBufferedBytes.get()
                                    <= CloudMediaProxy.DEFAULT_MAX_BUFFERED_BYTES
                            && bufferedBeforeClose == 0L
                            && bufferedAfterRelease == 0L,
                    "V5-C3",
                    "10-request rapid seek preemption: final 3MiB seek 100% byte-exact, preempted="
                            + seekLease.metrics.preemptedRequests.get()
                            + ", peakBuf="
                            + seekLease.metrics.peakBufferedBytes.get()
                            + ", leakedBufferedBytes="
                            + bufferedAfterRelease);

            // 5C-4: Security & integrity boundaries (bad token -> 403, revoked guard -> 403,
            // misaligned Content-Range -> rejected)
            HttpURLConnection badTokConn =
                    (HttpURLConnection)
                            new URL(proxyUrl1 + "_tampered")
                                    .openConnection(java.net.Proxy.NO_PROXY);
            int badTokStatus = badTokConn.getResponseCode();
            badTokConn.disconnect();

            guardActive.set(false);
            HttpURLConnection revokedConn =
                    (HttpURLConnection) new URL(proxyUrl1).openConnection(java.net.Proxy.NO_PROXY);
            int revokedStatus = revokedConn.getResponseCode();
            revokedConn.disconnect();

            upstream.corruptNextContentRange = true;
            CloudMediaProxy.Lease corruptLease =
                    proxy.createLease(upstream.url(), Collections.emptyMap(), () -> true);
            HttpURLConnection corruptConn =
                    (HttpURLConnection)
                            new URL(proxy.leaseUrl(corruptLease))
                                    .openConnection(java.net.Proxy.NO_PROXY);
            corruptConn.setRequestProperty("Range", "bytes=65536-131071");
            int corruptStatus = corruptConn.getResponseCode();
            corruptConn.disconnect();
            upstream.corruptNextContentRange = false;

            check(
                    badTokStatus == 403
                            && revokedStatus == 403
                            && corruptStatus == 502
                            && corruptLease.metrics.rejectedRangeResponses.get() >= 1,
                    "V5-C4",
                    "CloudMediaProxy enforces 403 on bad token/revoked AccessGuard and 502 on misaligned upstream Content-Range");
        }
    }

    private static void waitForZeroBuffer(CloudMediaProxy.Lease lease, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (lease.metrics.currentBufferedBytes.get() != 0L
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
    }

    // =========================================================================
    // Vector 6: PlaybackController Cloud-Transfer Supersede Serial Invariant
    // =========================================================================

    private static void testVector6PlaybackResolveGuards(File srcDir) throws Exception {
        String pbSrc =
                new String(
                        Files.readAllBytes(new File(srcDir, "PlaybackController.java").toPath()),
                        StandardCharsets.UTF_8);
        int offerIdx = pbSrc.indexOf("private static boolean offerCloudTransfer(");
        int resolvePlayerIdx = pbSrc.indexOf("static void resolvePlayer(", offerIdx);
        String offerBody =
                (offerIdx >= 0 && resolvePlayerIdx > offerIdx)
                        ? pbSrc.substring(offerIdx, resolvePlayerIdx)
                        : "";
        int serialCaptureIdx = offerBody.indexOf("serial = a.playbackResolveSerial");
        int cancelInFlightIdx = offerBody.indexOf("cancelInFlightPlaybackResolve(a)");
        int submitIdx =
                cancelInFlightIdx >= 0
                        ? offerBody.indexOf("RequestScope.submit(PLAYER_RESOLVE", cancelInFlightIdx)
                        : -1;
        if (submitIdx < 0 && cancelInFlightIdx >= 0) {
            submitIdx = offerBody.indexOf("PLAYER_RESOLVE.execute", cancelInFlightIdx);
        }
        int rebindIdx =
                cancelInFlightIdx >= 0
                        ? offerBody.indexOf("a.playbackResolveSerial", cancelInFlightIdx)
                        : -1;
        boolean serialReboundAfterCancel =
                cancelInFlightIdx >= 0
                        && submitIdx > cancelInFlightIdx
                        && rebindIdx > cancelInFlightIdx
                        && rebindIdx < submitIdx;
        check(
                serialReboundAfterCancel,
                "V6-A",
                "PlaybackController.offerCloudTransfer rebinds/preserves playbackResolveSerial across cancelInFlightPlaybackResolve(a)");

        String settingsSrc =
                new String(
                        Files.readAllBytes(new File(srcDir, "MobileSettingsScreen.java").toPath()),
                        StandardCharsets.UTF_8);
        String detailSrc =
                new String(
                        Files.readAllBytes(new File(srcDir, "MobileDetailScreen.java").toPath()),
                        StandardCharsets.UTF_8);
        String imgSrc =
                new String(
                        Files.readAllBytes(new File(srcDir, "ImageLoader.java").toPath()),
                        StandardCharsets.UTF_8);
        check(
                pbSrc.contains("stopWeb(a);")
                        && settingsSrc.contains("putBoolean(Prefs.CLOUD_TRANSFER_PROMPTED, true)")
                        && detailSrc.contains("detailReqRef[0].cancel(true)")
                        && imgSrc.contains("if (Cms.isHttp(found))")
                        && imgSrc.contains("RequestScope.onCancel(cancelCall)"),
                "V6-B",
                "WebResolver stopWeb lifecycle, persistent cloud-transfer toggle opt-out, detail timeout cancel(true), and non-poisoning HD poster cache verified");
    }
}
