package com.cloud.movie;

/** Host-JVM checks for late EPG results after channel, source and page changes. */
public final class MobileLiveEpgSessionChecks {
    private static int passed;

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        passed++;
        System.out.println("PASS " + label);
    }

    private static LiveCatalog.Channel channel(String name) {
        LiveCatalog.Channel channel = new LiveCatalog.Channel();
        channel.name = name;
        LiveCatalog.Stream stream = new LiveCatalog.Stream();
        stream.url = "https://fixture.invalid/" + name + ".m3u8";
        channel.streams.add(stream);
        return channel;
    }

    private static boolean current(
            LiveSession requested,
            LiveCatalog.Channel channel,
            int ticket,
            LiveSession active,
            int generation) {
        return current(
                requested,
                channel,
                ticket,
                requested != null ? requested.epgRequestToken.get() : 0L,
                active,
                generation);
    }

    private static boolean current(
            LiveSession requested,
            LiveCatalog.Channel channel,
            int ticket,
            long requestToken,
            LiveSession active,
            int generation) {
        return LiveController.isCurrentEpgRequest(
                requested, channel, ticket, requestToken, active, generation);
    }

    public static void main(String[] args) {
        LiveCatalog.Source source = new LiveCatalog.Source();
        source.url = "https://fixture.invalid/list.m3u";
        LiveCatalog.Catalog catalog = new LiveCatalog.Catalog();
        LiveCatalog.Group group = new LiveCatalog.Group();
        group.name = "fixture";
        LiveCatalog.Channel first = channel("CCTV-1");
        LiveCatalog.Channel second = channel("CCTV-2");
        group.channels.add(first);
        group.channels.add(second);
        catalog.groups.add(group);
        LiveSession requested = LiveSession.forChannel(source, catalog, first);

        check(
                LiveController.isCurrentLiveChoice(requested, first, requested)
                        && requested.step(1) == 1
                        && requested.step(-1) == 1,
                "current channel owns the picker and stepping wraps in catalogue order");
        requested.index = requested.step(1);
        check(
                !LiveController.isCurrentLiveChoice(requested, first, requested)
                        && LiveController.isCurrentLiveChoice(requested, second, requested)
                        && requested.step(1) == 0,
                "switch to CCTV-2 rejects the old line choice and wraps back to CCTV-1");
        requested.index = 0;
        check(
                current(requested, first, 7, requested, 7),
                "current channel accepts its completed EPG request");
        requested.index = 1;
        check(
                !current(requested, first, 7, requested, 7),
                "channel switch rejects an old channel result before UI delivery");
        requested.index = 0;
        check(
                !current(requested, first, 7, requested, 8),
                "returning to the same channel on a new page rejects the old result");
        check(
                !current(requested, first, 7, null, 7),
                "leaving live playback rejects a result without a current session");

        LiveSession refreshed = LiveSession.forChannel(source, catalog, first);
        check(
                !current(requested, first, 7, refreshed, 7),
                "a refreshed session rejects an old request even with identical source and channel");
        check(
                current(refreshed, first, 7, refreshed, 7),
                "a refreshed session can request its own guide");

        // A result can be current when the worker ends and stale when the UI queue runs.
        check(
                current(requested, first, 7, requested, 7),
                "worker completion can precede a source change");
        check(
                !current(requested, first, 7, refreshed, 8),
                "queued UI delivery rechecks both source session and page generation");
        check(
                refreshed.epgGuide == null,
                "a rejected request leaves the new session guide untouched");

        LiveCatalog.Channel replacement = channel("CCTV-1");
        check(
                !current(requested, replacement, 7, requested, 7),
                "same-name same-URL replacement is not the originally requested channel");
        requested.index = -1;
        check(
                !current(requested, first, 7, requested, 7),
                "an unselected session rejects a late result");
        requested.index = requested.channels.size();
        check(
                !current(requested, first, 7, requested, 7),
                "an out-of-range selection rejects a late result without throwing");
        check(
                !current(null, first, 7, null, 7) && !current(refreshed, null, 7, refreshed, 7),
                "missing request targets are rejected");

        requested.index = 0;
        long firstRequest = requested.epgRequestToken.incrementAndGet();
        check(
                current(requested, first, 7, firstRequest, requested, 7),
                "the first same-channel EPG request can complete");
        long repeatedRequest = requested.epgRequestToken.incrementAndGet();
        check(
                repeatedRequest > firstRequest
                        && !current(requested, first, 7, firstRequest, requested, 7)
                        && current(requested, first, 7, repeatedRequest, requested, 7),
                "repeating EPG on the same channel accepts only the latest request");

        // Worker completion does not reserve a UI result. A later click supersedes it.
        boolean queuedSuccessWasCurrent =
                current(requested, first, 7, repeatedRequest, requested, 7);
        Runnable queuedSuccess =
                () -> {
                    if (current(requested, first, 7, repeatedRequest, requested, 7))
                        requested.epgGuide = new LiveEpgService.Guide();
                };
        long nextRequest = requested.epgRequestToken.incrementAndGet();
        queuedSuccess.run();
        check(
                queuedSuccessWasCurrent
                        && !current(requested, first, 7, repeatedRequest, requested, 7)
                        && requested.epgGuide == null,
                "a success queued before another same-channel click cannot reopen the guide");
        boolean queuedFailureWasCurrent = current(requested, first, 7, nextRequest, requested, 7);
        int[] shownFailures = {0};
        Runnable queuedFailure =
                () -> {
                    if (current(requested, first, 7, nextRequest, requested, 7)) shownFailures[0]++;
                };
        long latestRequest = requested.epgRequestToken.incrementAndGet();
        queuedFailure.run();
        check(
                queuedFailureWasCurrent
                        && !current(requested, first, 7, nextRequest, requested, 7)
                        && current(requested, first, 7, latestRequest, requested, 7)
                        && shownFailures[0] == 0,
                "an error queued before another click cannot show a stale failure");

        long cachedGuideAction = requested.epgRequestToken.incrementAndGet();
        check(
                !current(requested, first, 7, latestRequest, requested, 7)
                        && current(requested, first, 7, cachedGuideAction, requested, 7),
                "a synchronous cached-guide action supersedes an older background result");
        long noGuideAction = requested.epgRequestToken.incrementAndGet();
        check(
                !current(requested, first, 7, cachedGuideAction, requested, 7)
                        && current(requested, first, 7, noGuideAction, requested, 7),
                "a synchronous no-guide action also invalidates an older request");
        System.out.println("MobileLiveEpgSessionChecks " + passed + " passed");
    }
}
