package com.cloud.movie;

import android.net.ConnectivityManager;
import android.net.Network;
import com.pilipala.source.PlaybackRouteStats;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** CT-91. Real journal and metrics with a controllable Android connection and player thread. */
final class MobileRouteIoChecks {
    private static final MainActivity a = new MainActivity();
    private static final Cms.Site site = new Cms.Site("ct@one@ct_test");
    private static final Cms.Video video = new Cms.Video();
    private static final Cms.Line sd = new Cms.Line("sd"), hd = new Cms.Line("hd");
    private static final Thread ui = Thread.currentThread();
    private static int passed;

    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
        passed++;
    }

    private static final class Player extends MoviePlayer {
        boolean released;

        Player() {
            super(300, 2160);
        }

        void guard() {
            if (released || Thread.currentThread() != ui) throw new AssertionError("player access");
        }

        @Override
        long getRouteSessionId() {
            guard();
            return routeSession;
        }

        @Override
        long getFirstFrameMs() {
            guard();
            return delay;
        }

        @Override
        int getCurrentPosition() {
            guard();
            return pos;
        }

        @Override
        boolean isPlaying() {
            guard();
            return true;
        }

        @Override
        JSONObject decoderDiagnostics() {
            guard();
            return super.decoderDiagnostics()
                    .put("video_bitrate", 500)
                    .put("bandwidth_estimate_bps", 400);
        }

        @Override
        int getVideoWidth() {
            guard();
            return super.getVideoWidth();
        }

        @Override
        int getVideoHeight() {
            guard();
            return super.getVideoHeight();
        }

        @Override
        double getSpeed() {
            guard();
            return super.getSpeed();
        }
    }

    private static void drain() throws Exception {
        // A verification that detects a missed notification schedules a second job.
        for (int i = 0; i < 2; i++) MobileLineJournal.background(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static void gate() {
        ConnectivityManager.release = new CountDownLatch(1);
        ConnectivityManager.entered = new CountDownLatch(1);
    }

    private static void blocked() throws Exception {
        check(ConnectivityManager.entered.await(3, TimeUnit.SECONDS), "system read started");
    }

    private static void resume() throws Exception {
        ConnectivityManager.entered = null;
        ConnectivityManager.release.countDown();
        drain();
    }

    private static void notifyChange(String id) {
        String previous = a.network.id;
        a.network.id = id;
        if (a.receiver != null) a.receiver.onReceive(a, new android.content.Intent());
        else if (id == null) a.network.callback.onLost(new Network(previous));
        else a.network.callback.onAvailable(new Network(id));
    }

    private static void sample(Player p, int outcome) {
        MobileLineJournal.observe(a, p, site.key, video.id, hd, "正片", outcome);
    }

    private static String net() {
        return MobileLineJournal.network(a);
    }

    private static JSONArray rows(String token) {
        return MobileLineJournal.review(a, site, token);
    }

    private static MobileSearchStats.Row searchRow(MobileSearchStats stats) throws Exception {
        FutureTask<MobileSearchStats.Row> task =
                new FutureTask<>(() -> stats.review(Collections.singletonList(site)).get(0));
        MobileSearchStats.background(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    public static void main(String[] args) throws Exception {
        if ("denied".equals(args[0])) {
            a.network.deny = true;
            a.denyReceiver = true;
            MobileRouteConnection.start(a);
            drain();
            check(net() == null, "registration denied without reusing a network");
            a.network.deny = false;
            MobileRouteConnection.resume();
            drain();
            check(net() != null && ConnectivityManager.uiCalls == 0, "foreground retry");
            System.out.println("PASS CT91 unavailable registration and retry (" + passed + ")");
            return;
        }
        boolean vendor = "vendor".equals(args[0]);
        int api = android.os.Build.VERSION.SDK_INT = vendor ? 24 : Integer.parseInt(args[0]);
        a.network.deny = vendor;
        a.config = new Cms.Config();
        a.config.sites.add(site);
        video.lines.add(sd);
        video.lines.add(hd);
        gate();
        MobileRouteConnection.start(a);
        MobileRouteConnection.start(a);
        blocked();
        Player unknown = new Player();
        sample(unknown, 1);
        check(
                net() == null && SourcePreferences.lineIndex(a, site, video) == 0,
                "unresolved connection leaves original order, UI does not wait for registration");
        resume();
        boolean broadcast = api == 23 || vendor;
        check(broadcast == (a.receiver != null) && net() != null, "connection observer active");
        if (vendor) {
            for (int i = 0; i < 5; i++) MobileRouteConnection.resume();
            drain();
            check(
                    a.network.registrations == 1 && a.registrations == 1,
                    "one dynamic fallback, no re-registration");
        }
        String first = net();
        if (api >= 24)
            check(
                    MobileLineJournal.bucket(first).equals(LibraryWire.label("boot:42:1:false:A")),
                    "unchanged CT40 boot and connection bucket");
        sample(unknown, 1);
        drain();
        check(rows(first).length() == 0, "cold sample never retroactively assigned");

        // Hold the writer in a Binder read while the UI ranks, releases and accepts 23 results.
        gate();
        Player player = new Player();
        sample(player, 1);
        blocked();
        for (int i = 0; i < 100; i++) sample(player, 1);
        player.released = true;
        check(SourcePreferences.lineIndex(a, site, video) == 0, "ranking cannot wait on writer");
        check(
                new MobileLineJournal.Sites(a).priority(site) == 50,
                "site ranking cannot wait on writer");
        MobileSearchStats search = new MobileSearchStats(a);
        for (int i = 0; i < 23; i++) check(search.current(), "UI search acceptance");
        FutureTask<Boolean> fetch =
                new FutureTask<>(
                        () -> {
                            search.measure(site, () -> "{\"list\":[]}");
                            return search.take(site).counted(SearchCoordinator.Outcome.EMPTY)
                                    == SearchCoordinator.Outcome.EMPTY;
                        });
        new Thread(fetch, "fixture-search").start();
        check(fetch.get(2, TimeUnit.SECONDS), "a blocked system read cannot stall search dispatch");
        check(
                ConnectivityManager.release.getCount() == 1
                        && a.uiPrefs == 0
                        && a.stats.mainScans == 0,
                "no UI route discovery or preference scan");
        resume();
        JSONArray firstRows = rows(first);
        check(
                firstRows.length() == 1
                        && firstRows.getJSONArray(0).getInt(3) == 80
                        && firstRows.getJSONArray(0).getInt(6) == 2160,
                "one immutable frame after release");
        check(
                SourcePreferences.lineIndex(a, site, video) == 1
                        && new MobileLineJournal.Sites(a).priority(site) > 50,
                "published selection scores");
        String key =
                "r2."
                        + MobileLineJournal.bucket(first)
                        + "."
                        + LibraryWire.label(site.key)
                        + ".site";
        check(a.stats.contains(key), "generation excluded from persisted key");

        search.accept(site, SearchCoordinator.Outcome.RESULT, 55, true);
        MobileSearchStats.Row saved = searchRow(search);
        check(
                saved.hits == 1
                        && saved.key.equals(
                                LibraryWire.label(
                                        "one\n"
                                                + MobileLineJournal.bucket(first)
                                                + "\n"
                                                + site.key)),
                "CT75 stable search key");
        Player pending = new Player();
        pending.pos = 0;
        sample(pending, 1);
        MobileLineJournal.Sites priorOrder = new MobileLineJournal.Sites(a);
        check(priorOrder.priority(site) > 50, "warm source score");

        // Change the physical connection after capture, without delivering the callback.
        gate();
        sample(new Player(), 0);
        blocked();
        MobileLineJournal.searched(a, site, video, first, 100);
        MobileLineJournal.unresolved(a, site, video, hd, hd.episodes.get(0), first);
        a.network.id = "B";
        resume();
        String second = net();
        check(
                second != null
                        && !MobileLineJournal.bucket(first)
                                .equals(MobileLineJournal.bucket(second)),
                "worker discovers delayed notification");
        check(
                rows(first).length() == 1
                        && rows(second).length() == 0
                        && SourcePreferences.lineIndex(a, site, video) == 0,
                "no success/failure/search crosses networks");
        check(priorOrder.priority(site) == 50, "a late match cannot use an old connection score");
        check(
                !search.current() && searchRow(new MobileSearchStats(a)).total() == 0,
                "network-specific searches");
        sample(new Player(), 1);
        drain();
        check(rows(second).length() == 1, "new player on second connection");

        // A callback during refresh invalidates the result before publication.
        gate();
        notifyChange("C");
        blocked();
        check(net() == null, "invalidate before callback worker returns");
        notifyChange("A");
        resume();
        check(
                !first.equals(net())
                        && MobileLineJournal.bucket(first).equals(MobileLineJournal.bucket(net())),
                "A-B-A retains scores but invalidates original tickets");
        pending.pos = 1250;
        sample(pending, 1);
        MobileLineJournal.searched(a, site, video, first, 100);
        MobileLineJournal.unresolved(a, site, video, hd, hd.episodes.get(0), first);
        search.accept(site, SearchCoordinator.Outcome.FAILED, 1, false);
        MobileLineJournal.background(() -> MobileLineJournal.reset(a, site, first)).get();
        drain();
        check(
                rows(net()).length() == 1
                        && !search.current()
                        && searchRow(new MobileSearchStats(a)).total() == 1,
                "pending frame and old search rejected");

        Player retry = new Player();
        sample(retry, 0);
        sample(retry, 1);
        sample(retry, 2);
        sample(retry, 2);
        drain();
        JSONObject report = PlaybackRouteStats.summary(rows(net()), System.currentTimeMillis());
        check(
                report.getInt("wins") == 2
                        && report.getInt("failures") == 1
                        && report.getInt("stalls") == 1,
                "retry and stall deduplication");
        String beforeReset = net();
        MobileLineJournal.background(() -> MobileLineJournal.reset(a, site, beforeReset)).get();
        sample(retry, 1);
        drain();
        check(
                rows(net()).length() == 0
                        && rows(second).length() == 1
                        && SourcePreferences.lineIndex(a, site, video) == 0
                        && searchRow(new MobileSearchStats(a)).total() == 1,
                "reset current connection only, no replay");
        retry.routeSession++;
        sample(retry, 1);
        drain();
        check(rows(net()).length() == 1, "new prepare samples again");

        gate();
        sample(new Player(), 0);
        blocked();
        CloudTvSession.user.owner = "";
        CloudTvSession.user.epoch++;
        check(SourcePreferences.lineIndex(a, site, video) == 0, "signed out");
        CloudTvSession.user.owner = "one";
        CloudTvSession.user.epoch++;
        resume();
        check(rows(net()).length() == 1, "logout and login invalidate queued observation");
        a.privateMode = true;
        sample(new Player(), 1);
        check(
                !new MobileSearchStats(a).current()
                        && SourcePreferences.lineIndex(a, site, video) == 0,
                "private search and selection");
        a.privateMode = false;
        drain();
        check(rows(net()).length() == 1, "private observation excluded");

        // Search writer must also reject a connection change that precedes notification.
        MobileSearchStats beforeWrite = new MobileSearchStats(a);
        gate();
        beforeWrite.accept(site, SearchCoordinator.Outcome.FAILED, 1, false);
        blocked();
        a.network.id = "C";
        resume();
        FutureTask<Boolean> barrier = new FutureTask<>(() -> true);
        MobileSearchStats.background(barrier);
        barrier.get(5, TimeUnit.SECONDS);
        drain();
        if (!broadcast) check(net() == null, "default callback has not confirmed C");
        notifyChange("C");
        drain();
        check(searchRow(new MobileSearchStats(a)).total() == 0, "no queued search borrowed by C");
        notifyChange("A");
        drain();
        check(searchRow(new MobileSearchStats(a)).total() == 1, "no stale search added on A");

        a.network.metered = true;
        if (broadcast) notifyChange("A");
        else
            a.network.callback.onCapabilitiesChanged(
                    new Network("A"), new android.net.NetworkCapabilities());
        drain();
        check(net() != null && rows(net()).length() == 0, "metered transition");
        if (!broadcast) {
            a.network.callback.onAvailable(new Network("B"));
            drain();
            check(net() == null, "cached system answer A cannot override announcement B");
            a.network.id = "B";
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (net() == null && System.nanoTime() < end) Thread.sleep(10);
            String confirmed = net();
            check(
                    confirmed != null
                            && MobileLineJournal.bucket(confirmed)
                                    .equals(LibraryWire.label("boot:42:1:true:B")),
                    "B recovered without resume or further notification");
            a.network.callback.onCapabilitiesChanged(
                    new Network("A"), new android.net.NetworkCapabilities());
            drain();
            check(confirmed.equals(net()), "late A capabilities cannot invalidate B");
            a.network.callback.onLost(new Network("A"));
            drain();
            check(confirmed.equals(net()), "late A loss cannot clear B");
        }
        a.network.switchDuringRead = "C";
        notifyChange("B");
        drain();
        check(net() == null, "inconsistent network reads cannot form a hybrid bucket");
        if (!broadcast) {
            a.network.callback.onLost(new Network("B"));
            a.network.id = "B";
            // Wait past the pending retry on the same queue. A late OS answer alone
            // cannot resurrect the lost connection or cause a fresh Binder read.
            int reads = a.network.reads;
            CountDownLatch afterRetry = new CountDownLatch(1);
            MobileLineJournal.retryConnection(afterRetry::countDown, 200);
            check(
                    afterRetry.await(3, TimeUnit.SECONDS)
                            && reads == a.network.reads
                            && net() == null,
                    "lost connection cancels pending retry");
        }
        notifyChange(null);
        drain();
        check(net() == null && !new MobileSearchStats(a).current(), "offline");
        check(
                ConnectivityManager.uiCalls == 0
                        && a.network.uiMetadata == 0
                        && a.uiPrefs == 0
                        && a.stats.mainScans == 0,
                "zero UI service calls and route file reads");
        System.out.println(
                "PASS CT91 mobile fixture API "
                        + api
                        + (vendor ? " fallback" : "")
                        + " ("
                        + passed
                        + "), UI calls=0 prefs=0");
    }
}
