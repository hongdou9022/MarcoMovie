package com.cloud.movie.tv;

import android.content.Probe;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;

/** Runs on the simulated player/UI thread with the real TV journal and its two IO queues. */
final class TvRouteIoChecks {
    private static final MainActivity a = new MainActivity();
    private static final Cms.Site site = new Cms.Site("ct@owner@ct_fixture");
    private static final Cms.Site other = new Cms.Site("ct@owner@ct_other");
    private static final Cms.Line sd = new Cms.Line("A"), hd = new Cms.Line("B");
    private static final Cms.Video video = new Cms.Video();
    private static int passed;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        passed++;
    }

    private static void flush() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        TvSearchStats.background(done::countDown);
        if (!done.await(5, TimeUnit.SECONDS)) throw new AssertionError("search queue");
        // A rejected write can itself request a refresh.
        for (int i = 0; i < 2; i++) TvRouteHistory.background(() -> {}).get(5, TimeUnit.SECONDS);
        a.ui.drain();
    }

    private static void blocked() throws Exception {
        check(Probe.entered.await(3, TimeUnit.SECONDS), "entered " + Probe.block);
    }

    private static void release() throws Exception {
        Probe.block = null;
        Probe.release.countDown();
        flush();
    }

    private static void change(String id) {
        a.network.connection = id;
        if (a.receiver != null) a.receiver.onReceive(a, null);
        else a.network.callback.onAvailable(new Network(id));
    }

    // No second notification. Wait for an independent service read, not a
    // particular sleep duration or an opportunistic read made by a UI call.
    private static void catchUp(String id) throws Exception {
        Probe.hold("info");
        a.network.connection = id;
        blocked();
        release();
        if (TvRouteHistory.network(a) == null) { // the handle can have changed mid-query
            Probe.hold("info");
            blocked();
            release();
        }
        check(TvRouteHistory.network(a) != null, "service caught up without a second callback");
    }

    private static void sample(MoviePlayer p, int outcome) {
        TvRouteHistory.sample(a, p, site.key, video.id, hd, "正片", outcome);
    }

    private static int count(String net) {
        return TvRouteHistory.review(a, site, net).length();
    }

    private static int best() {
        return SourcePreferences.lineIndex(a, site, video);
    }

    private static void openReset() throws Exception {
        AppDialog.select = null;
        TvRouteScores.show(a);
        flush();
        check(AppDialog.select != null, "visible site");
        AppDialog.select.accept(null, 0);
        AppDialog.neutral.accept(null, 0);
    }

    private static void search(TvSearchStats stats) throws Exception {
        stats.begin(site).fetch(() -> "{}");
        stats.accept(site, SearchCoordinator.Outcome.RESULT, true);
    }

    private static long searchCount() throws Exception {
        long[] n = {-1};
        TvSearchStats stats = new TvSearchStats(a);
        TvSearchStats.background(
                () -> n[0] = stats.review(Collections.singletonList(site)).get(0).count());
        flush();
        return n[0];
    }

    public static void main(String[] args) throws Exception {
        Build.VERSION.SDK_INT = Integer.parseInt(args[0]);
        a.network.rejectCallback = Build.VERSION.SDK_INT == 26;
        Probe.ui = Thread.currentThread();
        Probe.defaults = a.prefs;
        a.config = new Cms.Config();
        a.config.sites.add(site);
        video.lines.add(sd);
        video.lines.add(hd);

        Probe.hold(Build.VERSION.SDK_INT >= 24 ? "boot" : "scan");
        TvRouteNetwork.start(a);
        blocked();
        MoviePlayer uncertain = new MoviePlayer(300, 1080);
        sample(uncertain, 1);
        check(
                best() == 0 && !new TvSearchStats(a).current(),
                "no connection assumed during startup");
        TvRouteScores.show(a);
        release();
        String wifi = TvRouteHistory.network(a);
        check(wifi != null, "initial connection");
        check(
                (a.receiver != null) == (Build.VERSION.SDK_INT == 23 || a.network.rejectCallback),
                "legacy or fallback receiver");
        TvRouteNetwork.start(a);
        sample(uncertain, 1);
        flush();
        check(
                count(wifi) == 0 && a.network.registrations == 1,
                "no guessed frame or repeated listener");

        MoviePlayer player = new MoviePlayer(300, 2160);
        Probe.hold("info");
        sample(player, 1);
        blocked();
        for (int i = 0; i < 100; i++) {
            sample(player, 1);
            if (best() != 0 || !new TvSearchStats(a).current())
                throw new AssertionError("blocked UI");
        }
        TvRouteScores.show(a);
        release();
        check(count(wifi) == 1 && best() == 1, "one real success, HD selected");
        JSONArray rows = TvRouteHistory.review(a, site, wifi);
        check(rows.getJSONObject(0).getInt("pixels") == 2160, "player metrics on original thread");
        TvRouteHistory.Sites ranking = new TvRouteHistory.Sites(a);
        ArrayList<Cms.Site> sites = new ArrayList<>(Arrays.asList(other, site));
        ranking.prioritize(sites);
        check(sites.get(0) == site, "measured site first");

        if (a.network.callback != null) {
            a.network.callback.onAvailable(
                    new Network("wifi-two")); // service still reports wifi-one
            flush();
            boolean oldPublished = wifi.equals(TvRouteHistory.network(a));
            MoviePlayer uncertainSwitch = new MoviePlayer(400, 720);
            sample(uncertainSwitch, 1);
            flush();
            System.out.println(
                    "early callback: A visible=" + oldPublished + ", A rows=" + count(wifi));
            if ("before".equals(args[1])) {
                check(oldPublished && count(wifi) == 2, "reproduce mistaken assignment to A");
                return;
            }
            check(
                    !oldPublished && TvRouteHistory.network(a) == null && count(wifi) == 1,
                    "callback B cannot re-publish or append to old A");
            check(
                    best() == 0 && !new TvSearchStats(a).current(),
                    "unknown suppresses ranking and search");
            a.network.callback.onLost(new Network("wifi-one"));
            a.network.callback.onCapabilitiesChanged(
                    new Network("wifi-one"), new NetworkCapabilities());
            flush();
            check(TvRouteHistory.network(a) == null, "late A events cannot cancel pending B");
            catchUp("wifi-two");
            String b = TvRouteHistory.network(a);
            check(!wifi.equals(b), "confirmed B");
            sample(uncertainSwitch, 1);
            TvSearchStats valid = new TvSearchStats(a);
            a.network.callback.onLost(new Network("wifi-one"));
            a.network.callback.onCapabilitiesChanged(
                    new Network("wifi-one"), new NetworkCapabilities());
            flush();
            check(
                    valid.current() && count(b) == 0,
                    "obsolete callbacks and uncertain frame ignored");
            a.network.callback.onLost(new Network("wifi-two"));
            flush();
            check(
                    TvRouteHistory.network(a) == null && !valid.current(),
                    "lost B cannot publish stale B");
            catchUp("wifi-three");
            check(
                    !b.equals(TvRouteHistory.network(a)),
                    "new default despite missing available notification");
            change("wifi-one");
            flush();
            TvSearchStats beforeRoundTrip = new TvSearchStats(a);
            Probe.hold("info");
            a.network.callback.onAvailable(new Network("wifi-two"));
            blocked();
            change("wifi-one");
            release();
            check(
                    wifi.equals(TvRouteHistory.network(a)) && !beforeRoundTrip.current(),
                    "quick switch back supersedes pending B but never revives pre-switch scopes");
            a.network.callback.onAvailable(new Network("wifi-two"));
            a.network.callback.onLost(new Network("wifi-two"));
            flush();
            check(
                    TvRouteHistory.network(a) == null,
                    "unconfirmed B lost, stale A still cannot return");
            a.network.connection = "wifi-two";
            a.network.callback.onLost(new Network("wifi-one"));
            flush();
            check(TvRouteHistory.network(a) == null, "obsolete loss cannot resurrect B");
            change("wifi-one");
            flush();
            if (Build.VERSION.SDK_INT == 24) {
                a.network.reads = new CountDownLatch(5);
                a.network.callback.onAvailable(new Network("wifi-two"));
                check(
                        a.network.reads.await(5, TimeUnit.SECONDS),
                        "initial read plus four bounded retries");
                flush();
                a.network.reads = new CountDownLatch(1);
                for (int i = 0; i < 100; i++) {
                    if (TvRouteHistory.network(a) != null)
                        throw new AssertionError("old default after retry cap");
                }
                check(
                        !a.network.reads.await(2200, TimeUnit.MILLISECONDS),
                        "no busy polling after retry cap");
                a.network.reads = null;
                a.network.connection = "wifi-two";
                Probe.hold("info");
                check(TvRouteHistory.network(a) == null, "demand restarts read without waiting");
                blocked();
                release();
                check(
                        b.equals(TvRouteHistory.network(a)),
                        "recovered after an extended service delay");
                change("wifi-one");
                flush();
            }
            player.routeSession++;
            ranking = new TvRouteHistory.Sites(a);
            check(ranking.priority(site) > 50, "A score restored for the next preparation");
        }

        Probe.hold("prefs");
        sample(player, 2);
        blocked();
        a.network.connection = "wifi-two"; // system switched, notification has not arrived
        release();
        String second = TvRouteHistory.network(a);
        check(
                second != null && !wifi.equals(second) && best() == 0,
                "worker corrected stale connection");
        check(count(wifi) == 1 && count(second) == 0, "no stall reassigned or appended");
        check(ranking.priority(site) == 50, "old selection invalidated");

        MoviePlayer pending = new MoviePlayer(300, 1080);
        pending.pos = 0;
        sample(pending, 1);
        TvSearchStats oldSearch = new TvSearchStats(a);
        Probe.hold("info");
        sample(new MoviePlayer(400, 720), 1);
        blocked();
        change("wifi-one");
        check(
                TvRouteHistory.network(a) == null && !oldSearch.current(),
                "callback invalidates immediately");
        change("wifi-two");
        release();
        pending.pos = 1200;
        sample(pending, 1);
        flush();
        check(
                !oldSearch.current() && count(second) == 0,
                "A-B-A revoked pending and queued observations");

        Probe.hold("info");
        sample(new MoviePlayer(300, 1080), 1);
        blocked();
        a.network.connection = "wifi-one"; // changed between network handle reads
        release();
        check(
                wifi.equals(TvRouteHistory.network(a)) && count(wifi) == 1 && count(second) == 0,
                "torn read discarded, earlier buckets retained");

        TvSearchStats stats = new TvSearchStats(a);
        search(stats);
        flush();
        check(searchCount() == 1, "ordinary search recorded");
        Probe.hold("info");
        search(stats);
        blocked();
        change("wifi-two");
        release();
        check(searchCount() == 0, "search switched before persistence");
        change("wifi-one");
        flush();
        check(searchCount() == 1, "only original search retained");

        Probe.hold("info");
        TvRouteHistory.unresolved(a, site, video, hd, hd.episodes.get(0), wifi);
        blocked();
        CloudTvTvStation.station.signedIn = false;
        CloudTvTvStation.station.epoch++;
        release();
        check(!new TvSearchStats(a).current() && best() == 0, "logout hides scores");
        CloudTvTvStation.station.signedIn = true;
        CloudTvTvStation.station.epoch++;
        check(count(wifi) == 1, "logout revoked pending parser failure");

        Probe.hold("info");
        TvRouteHistory.searched(a, site, video, wifi, 123);
        blocked();
        a.privateMode = true;
        release();
        check(
                best() == 0 && !new TvSearchStats(a).current(),
                "private mode hides search and route");
        a.privateMode = false;
        check(count(wifi) == 1, "privacy change revoked search");
        TvRouteHistory.searched(a, site, video, wifi, 321);
        flush();
        check(count(wifi) == 2, "matching pre-search recorded independently");

        openReset();
        a.network.connection = "wifi-two";
        AppDialog.positive.accept(null, 0);
        flush();
        check(count(wifi) == 2, "stale confirmation before callback cannot clear");
        change("wifi-one");
        flush();
        openReset();
        AppDialog.positive.accept(null, 0);
        flush();
        sample(player, 1);
        flush();
        check(
                count(wifi) == 0 && best() == 0 && searchCount() == 1,
                "reset only VOD, no frame replay");
        player.routeSession++;
        sample(player, 0);
        flush();
        check(
                !TvRouteHistory.prioritize(a, site, video, hd.episodes.get(0), video.lines)
                        .contains(hd),
                "failed episode excluded from recovery");
        sample(player, 1);
        flush();
        check(
                count(wifi) == 2
                        && TvRouteHistory.prioritize(
                                        a, site, video, hd.episodes.get(0), video.lines)
                                .contains(hd),
                "retry on same preparation restores route");

        a.network.metered = true;
        if (a.receiver != null) change("wifi-one");
        else
            a.network.callback.onCapabilitiesChanged(
                    new Network("wifi-one"), new NetworkCapabilities());
        flush();
        check(!wifi.equals(TvRouteHistory.network(a)) && best() == 0, "metered bucket separate");
        a.network.offline = true;
        if (a.receiver != null) change("wifi-one");
        else a.network.callback.onLost(new Network("wifi-one"));
        flush();
        check(TvRouteHistory.network(a) == null && !new TvSearchStats(a).current(), "offline");
        a.network.offline = false;
        a.network.fail = true;
        change("wifi-three");
        flush();
        check(TvRouteHistory.network(a) == null && best() == 0, "network access unavailable");
        a.network.fail = false;
        change("wifi-one");
        flush();
        check(TvRouteHistory.network(a) != null, "new event revives observations");
        check(Probe.calls.isEmpty(), "unexpected UI calls " + Probe.calls);
        System.out.println(
                "PASS CT90 SDK "
                        + args[0]
                        + " ("
                        + passed
                        + "), UI system/route store calls "
                        + Probe.calls);
    }
}
