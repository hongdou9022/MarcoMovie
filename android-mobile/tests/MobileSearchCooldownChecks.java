package com.cloud.movie;

import android.content.SharedPreferences;
import com.cloud.movie.MobileSearchPage.Route;
import com.cloud.movie.MobileSearchPage.SearchSession;
import com.cloud.movie.MobileSearchPage.SiteBatch;
import com.cloud.movie.SearchCoordinator.Outcome;
import com.cloud.movie.SearchCoordinator.Runner;
import com.pilipala.catpaw.CatPawHost.DrpySourceException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** CT-74. Real coordinator, page session, ordering and persisted stats. No engine or device. */
public final class MobileSearchCooldownChecks {
    private static final Object CONFIG = new Object();
    private static final MainActivity.Screen OWNER = new MainActivity.Screen(() -> {});
    private static final Runner FAIL =
            (site, query) -> {
                throw new IOException("fixture");
            };
    private static final Runner EMPTY = (site, query) -> Collections.emptyList();
    private static final Runner HIT =
            (site, query) -> {
                Cms.Video v = new Cms.Video();
                v.id = site.key;
                v.title = query;
                return Collections.singletonList(v);
            };
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static Cms.Site site(String key) {
        Cms.Site site = new Cms.Site();
        site.key = key;
        site.type = 1;
        site.api = "https://fixture.invalid/";
        return site;
    }

    // Inspect the actual persisted cooldown fields without touching Android storage.
    private static JSONObject stats(Cms.Site site) {
        JSONObject[] snapshot = {new JSONObject()};
        ClassLoader loader = MobileSearchCooldownChecks.class.getClassLoader();
        Object editor =
                Proxy.newProxyInstance(
                        loader,
                        new Class<?>[] {SharedPreferences.Editor.class},
                        (proxy, method, args) -> {
                            if ("apply".equals(method.getName())) return null;
                            if (!"putString".equals(method.getName())
                                    || !"mobile_site_search_stats_v1".equals(args[0]))
                                throw new AssertionError("unexpected preference write");
                            snapshot[0] = new JSONObject((String) args[1]);
                            return proxy;
                        });
        SharedPreferences prefs =
                (SharedPreferences)
                        Proxy.newProxyInstance(
                                loader,
                                new Class<?>[] {SharedPreferences.class},
                                (proxy, method, args) -> {
                                    if ("edit".equals(method.getName())) return editor;
                                    throw new AssertionError(method.getName());
                                });
        MobileSearchPage.persistSiteStatsIfDue(prefs, false, true);
        JSONObject row = snapshot[0].optJSONObject(site.key);
        return row == null ? new JSONObject() : row;
    }

    private static int failures(Cms.Site site) {
        return stats(site).optInt("f", 0);
    }

    // Queue callbacks like Handler.post so a test can hold one across a new query or stop.
    private static final class Query implements AutoCloseable {
        final SearchSession session;
        final SearchCoordinator coordinator;
        final BlockingQueue<SiteBatch> pending = new LinkedBlockingQueue<>();

        Query(String term, Runner fetch, long timeout, Cms.Site... sites) {
            long token = MobileSearchPage.beginResolution();
            session = MobileSearchPage.startSession(token, term, false, CONFIG, 1, 5, sites.length);
            session.bind(OWNER, token, 5, () -> {});
            // The synthetic runner stands in for an acquired engine, after the real cache gate.
            java.util.Map<Cms.Site, MobileSearchStats.Request> started =
                    new java.util.concurrent.ConcurrentHashMap<>();
            coordinator =
                    new SearchCoordinator(
                            session.cachedRunner(
                                    (site, query) -> {
                                        started.put(site, new MobileSearchStats.Request());
                                        return fetch.search(site, query);
                                    }),
                            (s, v, o) ->
                                    pending.add(new SiteBatch(session, s, v, o, started.remove(s))),
                            timeout,
                            10000,
                            32);
            session.coordinator = coordinator;
            coordinator.start(Arrays.asList(sites), term);
        }

        SiteBatch take() throws Exception {
            SiteBatch result = pending.poll(5, TimeUnit.SECONDS);
            check(result != null, "missing coordinator callback");
            return result;
        }

        public void close() {
            coordinator.close();
        }
    }

    private static boolean deliver(SiteBatch result) {
        return MobileSearchPage.deliverRouteBatch(
                result, OWNER, Route.VISIBLE, false, CONFIG, 1, 5);
    }

    private static SiteBatch run(Cms.Site site, String term, Runner fetch, Outcome expected)
            throws Exception {
        try (Query q = new Query(term, fetch, 5000, site)) {
            SiteBatch result = q.take();
            check(
                    result.outcome == expected,
                    term + ": " + result.outcome + " expected " + expected);
            check(deliver(result) && q.session.isComplete(), "current result accepted");
            check(
                    q.session.unavailableCount()
                            == (expected == Outcome.RESULT || expected == Outcome.EMPTY ? 0 : 1),
                    "one UI outcome per site");
            return result;
        }
    }

    private static void cooldown() throws Exception {
        Cms.Site a = site("preferred"), b = site("healthy");
        SiteBatch first = run(a, "one", FAIL, Outcome.FAILED);
        check(
                failures(a) == 1
                        && MobileSearchPage.siteSearchTier(a, a.key, null, first.finishedAtMs) == 0,
                "one IOException leaves preferred site first");
        check(
                !deliver(first) && failures(a) == 1 && first.session.unavailableCount() == 1,
                "reposting the same batch cannot replay the failure");
        SiteBatch second = run(a, "two", FAIL, Outcome.FAILED);
        long t = second.finishedAtMs;
        check(failures(a) == 2 && stats(a).getLong("t") == t, "two exceptions, two failures");
        check(
                MobileSearchPage.siteSearchTier(a, a.key, null, t) == 4
                        && MobileSearchPage.siteSearchTier(a, a.key, null, t + 119999) == 4
                        && MobileSearchPage.siteSearchTier(a, a.key, null, t + 120000) == 0,
                "cooldown expires at 120 seconds");
        List<Cms.Site> ordered =
                MobileSearchPage.orderSitesForFastSearch(Arrays.asList(a, b), a.key, null, false);
        check(ordered.equals(Arrays.asList(b, a)), "cooling site still participates");
        run(
                a,
                "verify",
                (s, q) -> {
                    throw new DrpySourceException("drpy_verification_required", "fixture");
                },
                Outcome.VERIFICATION_REQUIRED);
        run(
                a,
                "typed",
                (s, q) -> {
                    throw new SearchCoordinator.VerificationRequiredException();
                },
                Outcome.VERIFICATION_REQUIRED);
        check(
                failures(a) == 2 && stats(a).getLong("t") == t && !stats(a).has("e"),
                "verification neither extends nor clears cooldown");
        try (Query q = new Query("recover", HIT, 5000, b, a)) {
            SiteBatch x = q.take(), y = q.take();
            check(
                    x.site != y.site
                            && deliver(x)
                            && deliver(y)
                            && q.session.siteCounts().size() == 2,
                    "both sites return hits");
            check(
                    failures(a) == 0
                            && !stats(a).has("t")
                            && MobileSearchPage.siteSearchTier(a, a.key, null, t) == 0,
                    "success immediately restores preferred tier");
        }
        long ema = stats(a).getLong("e");
        run(a, "fail", FAIL, Outcome.FAILED);
        SiteBatch cached = run(a, "recover", FAIL, Outcome.RESULT);
        check(
                cached.elapsedMs < 0 && failures(a) == 1 && stats(a).getLong("e") == ema,
                "cache hit is not a new success");
        run(a, "miss", EMPTY, Outcome.EMPTY);
        check(failures(a) == 0 && !stats(a).has("t"), "valid empty response resets failures");
        run(
                a,
                "miss",
                (s, q) -> {
                    throw new DrpySourceException("drpy_source_response", "fixture");
                },
                Outcome.FAILED);
        check(failures(a) == 1, "empty was not cached and ordinary engine error counted once");
    }

    private static final class Blocked implements Runner {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch returned = new CountDownLatch(1);
        final Runner late;

        Blocked(Runner late) {
            this.late = late;
        }

        public List<Cms.Video> search(Cms.Site site, String term) throws Exception {
            entered.countDown();
            try {
                while (release.getCount() != 0) {
                    try {
                        if (!release.await(5, TimeUnit.SECONDS))
                            throw new AssertionError("blocked");
                    } catch (InterruptedException ignored) {
                        // Simulate a source that does not cooperate with cancellation.
                    }
                }
                return late.search(site, term);
            } finally {
                returned.countDown();
            }
        }

        void finish(Cms.Site site) throws Exception {
            release.countDown();
            check(returned.await(5, TimeUnit.SECONDS), "late worker returned");
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (SearchCoordinator.isSiteWedged(site.key) && System.nanoTime() < until)
                Thread.sleep(5);
            check(!SearchCoordinator.isSiteWedged(site.key), "coordinator released late worker");
        }
    }

    private static void timeout(Runner late) throws Exception {
        Cms.Site a = site(late == HIT ? "lateHit" : "lateError");
        Cms.Site b = site("other" + a.key);
        Blocked blocked = new Blocked(late);
        try (Query q =
                new Query(
                        "deadline",
                        (s, term) -> (s == a ? blocked : HIT).search(s, term),
                        300,
                        a,
                        b)) {
            check(blocked.entered.await(5, TimeUnit.SECONDS), "timeout source started");
            SiteBatch x = q.take(), y = q.take();
            SiteBatch timed = x.site == a ? x : y;
            SiteBatch good = x.site == a ? y : x;
            check(
                    timed.outcome == Outcome.TIMEOUT
                            && timed.elapsedMs >= 0
                            && deliver(timed)
                            && failures(a) == 1,
                    "deadline counted once");
            if (late == HIT) {
                // Leave the query active, as it would be with another source still pending.
                blocked.finish(a);
                check(
                        deliver(good)
                                && q.session.siteCounts().size() == 1
                                && q.session.siteCounts().containsKey(b.key),
                        "late hit ignored, other source kept");
            } else {
                check(deliver(good), "healthy source accepted");
                SiteBatch busy = run(a, "retry", HIT, Outcome.BUSY);
                check(busy.elapsedMs < 0 && failures(a) == 1, "undispatched busy request ignored");
                blocked.finish(a);
            }
            check(
                    q.pending.isEmpty() && failures(a) == 1 && !stats(a).has("e"),
                    "late return cannot double-count or recover");
        } finally {
            blocked.release.countDown();
        }
        run(a, "deadline", EMPTY, Outcome.EMPTY);
        check(failures(a) == 0, "fresh response after deadline, no stale cache");
    }

    private static void cancel(boolean stop) throws Exception {
        Cms.Site a = site(stop ? "stop" : "cancel");
        Blocked blocked = new Blocked(stop ? FAIL : HIT);
        try (Query old = new Query("cancelled", blocked, 5000, a)) {
            check(blocked.entered.await(5, TimeUnit.SECONDS), "cancel source started");
            if (stop) {
                check(old.session.stop(), "explicit stop");
            } else {
                MobileSearchPage.onPageExit();
                check(old.session.cancelled, "exit cancels coordinator");
            }
            run(a, "new", stop ? HIT : FAIL, stop ? Outcome.RESULT : Outcome.FAILED);
            blocked.finish(a);
            check(
                    old.pending.poll(100, TimeUnit.MILLISECONDS) == null
                            && failures(a) == (stop ? 0 : 1),
                    "cancelled job never changes newer result");
        } finally {
            blocked.release.countDown();
        }
    }

    private static void queued() throws Exception {
        Cms.Site a = site("queued");
        try (Query old = new Query("same", HIT, 5000, a)) {
            SiteBatch hit = old.take();
            check(
                    !MobileSearchPage.deliverRouteBatch(
                                    hit, OWNER, Route.VISIBLE, false, CONFIG, 2, 5)
                            && !MobileSearchPage.deliverRouteBatch(
                                    hit, OWNER, Route.VISIBLE, false, CONFIG, 1, 6)
                            && !MobileSearchPage.deliverRouteBatch(
                                    hit, OWNER, Route.VISIBLE, false, new Object(), 1, 5)
                            && !MobileSearchPage.deliverRouteBatch(
                                    hit, OWNER, Route.VISIBLE, true, CONFIG, 1, 5)
                            && stats(a).length() == 0,
                    "context changes rejected before writes");
            run(a, "same", FAIL, Outcome.FAILED);
            check(
                    !deliver(hit) && failures(a) == 1 && !stats(a).has("e"),
                    "queued hit cannot recover newer failure");
        }
        try (Query old = new Query("same", FAIL, 5000, a)) {
            SiteBatch failure = old.take();
            check(
                    failure.outcome == Outcome.FAILED && failures(a) == 1,
                    "no stale cache or premature failure write");
            run(a, "same", HIT, Outcome.RESULT);
            check(
                    !deliver(failure) && failures(a) == 0,
                    "queued failure cannot cool newer success");
        }
        try (Query q = new Query("detail", FAIL, 5000, a)) {
            SiteBatch failure = q.take();
            check(
                    MobileSearchPage.deliverRouteBatch(
                                    failure, OWNER, Route.UNDER_DETAIL, false, CONFIG, 1, 6)
                            && failures(a) == 1
                            && q.session.isComplete(),
                    "current search under its detail page can still finish");
        }
        try (Query old = new Query("stopped", FAIL, 5000, a)) {
            SiteBatch failure = old.take();
            check(
                    old.session.stop() && !deliver(failure) && failures(a) == 1,
                    "stop after final callback but before UI delivery");
        }
    }

    public static void main(String[] args) throws Exception {
        cooldown();
        timeout(HIT);
        timeout(FAIL);
        cancel(true);
        cancel(false);
        queued();
        System.out.println("PASS CT-74 mobile search cooldown / " + checks + " assertions");
    }
}
