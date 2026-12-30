package com.cloud.movie;

import android.content.SharedPreferences;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** CT-42 host checks for refreshed preview requests and confirmed failover memory. */
public final class MobileLiveRefreshChecks {
    private static int passed;

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        passed++;
        System.out.println("PASS " + label);
    }

    private static LiveCatalog.Channel parse(String url, Map<String, String> headers)
            throws Exception {
        return LiveCatalog.parse(
                        "#EXTM3U\n#EXTINF:-1 group-title=\"央视\",CCTV-2\n" + url + "\n",
                        "https://fixture.invalid/list.m3u",
                        headers)
                .groups
                .get(0)
                .channels
                .get(0);
    }

    private static void refreshedRequests() throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "fixture");
        headers.put("Referer", "https://fixture.invalid/");
        LiveCatalog.Stream previous =
                parse("https://fixture.invalid/old.m3u8", headers).streams.get(0);
        LiveCatalog.Stream unchanged = parse(previous.url, headers).streams.get(0);
        check(
                !MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, unchanged),
                "unchanged catalogue wave keeps an active preview connected");
        LiveCatalog.Stream updated =
                parse("https://fixture.invalid/new.m3u8", headers).streams.get(0);
        check(
                MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, updated),
                "same-name channel with a new URL replaces the old preview request");
        headers.put("Referer", "https://fixture.invalid/updated/");
        LiveCatalog.Stream newHeaders = parse(previous.url, headers).streams.get(0);
        check(
                MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, newHeaders),
                "same URL with updated request headers reconnects");
        unchanged.options.put("inputstream.adaptive.manifest_type", "hls");
        check(
                MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, unchanged),
                "changed stream media options reconnect");
        unchanged.options.clear();
        unchanged.label = "renamed display label";
        check(
                !MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, unchanged),
                "display label changes keep the existing playable request");
        check(
                MobileLivePage.shouldReconnectRefreshedPreview(false, true, previous, unchanged),
                "refresh retries a same-name channel after an offline preview was released");
        check(
                MobileLivePage.shouldReconnectRefreshedPreview(true, false, previous, unchanged),
                "a removed active channel reconnects to the chosen replacement");
        check(
                !MobileLivePage.shouldReconnectRefreshedPreview(false, true, previous, null),
                "an absent replacement stream does not request an invalid preview");
        check(
                MobileLivePage.shouldReconnectRefreshedPreview(true, true, null, unchanged),
                "a valid refreshed stream can replace an absent previous request");
        Map<String, String> reversed = new LinkedHashMap<>();
        reversed.put("Referer", previous.headers.get("Referer"));
        reversed.put("User-Agent", previous.headers.get("User-Agent"));
        LiveCatalog.Stream reordered = parse(previous.url, reversed).streams.get(0);
        check(
                !MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, reordered),
                "header map iteration order does not interrupt playback");
    }

    private static MainActivity activity(Map<String, String> stored) throws Exception {
        SharedPreferences.Editor editor =
                (SharedPreferences.Editor)
                        Proxy.newProxyInstance(
                                MobileLiveRefreshChecks.class.getClassLoader(),
                                new Class<?>[] {SharedPreferences.Editor.class},
                                (self, method, values) -> {
                                    if ("putString".equals(method.getName())) {
                                        stored.put((String) values[0], (String) values[1]);
                                        return self;
                                    }
                                    if ("apply".equals(method.getName())) return null;
                                    throw new AssertionError(method.getName());
                                });
        SharedPreferences prefs =
                (SharedPreferences)
                        Proxy.newProxyInstance(
                                MobileLiveRefreshChecks.class.getClassLoader(),
                                new Class<?>[] {SharedPreferences.class},
                                (self, method, values) -> {
                                    if ("getString".equals(method.getName()))
                                        return stored.containsKey(values[0])
                                                ? stored.get(values[0])
                                                : values[1];
                                    if ("edit".equals(method.getName())) return editor;
                                    throw new AssertionError(method.getName());
                                });
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field field = unsafeClass.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        MainActivity activity =
                (MainActivity)
                        unsafeClass
                                .getMethod("allocateInstance", Class.class)
                                .invoke(field.get(null), MainActivity.class);
        activity.prefs = prefs;
        return activity;
    }

    private static void failoverMemory(String root) throws Exception {
        List<LiveCatalog.Source> sources =
                LiveCatalog.sources(
                        "{\"lives\":[{\"key\":\"ct_fixture\",\"name\":\"fixture\","
                                + "\"url\":\"https://fixture.invalid/list.m3u\"}]}",
                        "https://fixture.invalid/config.json");
        LiveCatalog.Catalog catalog =
                LiveCatalog.parse(
                        "#EXTM3U\n#EXTINF:-1 group-title=\"央视\",CCTV-2\n"
                                + "https://fixture.invalid/failed.m3u8#https://fixture.invalid/healthy.m3u8\n",
                        sources.get(0).url,
                        Collections.emptyMap());
        LiveCatalog.Group group = catalog.groups.get(0);
        LiveCatalog.Channel channel = group.channels.get(0);
        Map<String, String> stored = new LinkedHashMap<>();
        MainActivity activity = activity(stored);
        MobileLivePage.saveLastChannel(
                activity, sources.get(0), group, 0, channel, channel.streams.get(0));
        int fallback = LiveQualityPolicy.nextFailoverStreamIndex(0, channel.streams.size(), 0);
        check(fallback == 1, "failed first stream selects the second candidate");
        MobileLivePage.saveLastChannel(
                activity, sources.get(0), group, 0, channel, channel.streams.get(fallback));
        MobileLivePage.LiveRelayoutState remembered =
                MobileLivePage.rememberedChannel(
                        stored.get(Prefs.LIVE_LAST_CHANNEL_MAP), sources, sources.get(0));
        Collections.reverse(channel.streams);
        check(
                remembered != null
                        && remembered.streamIndex == 1
                        && MobileLivePage.resolveRestoredStream(channel, remembered)
                                .url
                                .endsWith("healthy.m3u8"),
                "confirmed failover persists the working URL across later stream reordering");
        check(
                "ct_fixture".equals(stored.get(Prefs.LIVE_LAST_SOURCE_URL)),
                "confirmed failover keeps the website source identity");
        LiveSession session = LiveSession.forChannel(sources.get(0), catalog, channel);
        activity.liveSession = session;
        Cms.Episode old = new Cms.Episode();
        old.media.put("live", true).put("_liveAttemptId", 11);
        session.beginTune(11, channel, channel.streams.get(1));
        long guideToken = session.epgRequestToken.get();
        Cms.Episode fresh = new Cms.Episode();
        fresh.media.put("live", true).put("_liveAttemptId", 12);
        session.beginTune(12, channel, channel.streams.get(0));
        String before = stored.get(Prefs.LIVE_LAST_CHANNEL_MAP);
        check(
                !LiveController.isCurrentEpgRequest(session, channel, 7, guideToken, session, 7)
                        && !LiveController.rememberPreparedLive(activity, old, 0)
                        && !LiveController.rememberPreparedLive(activity, fresh, 1)
                        && before.equals(stored.get(Prefs.LIVE_LAST_CHANNEL_MAP)),
                "late prepare, same-channel retune and a failed line preserve the previous memory");
        check(
                LiveController.rememberPreparedLive(activity, fresh, 0)
                        && MobileLivePage.readLastChannelState(activity, sources, session.source)
                                        .streamIndex
                                == 0,
                "the accepted prepared line alone replaces the last channel");
        fresh.media.put("catchupReplay", true);
        check(
                !LiveController.rememberPreparedLive(activity, fresh, 0),
                "replay cannot become live memory");
        fresh.media.remove("catchupReplay");
        LiveController.onWebsiteSourcesChanged(activity);
        check(
                activity.liveSession == null
                        && !LiveController.rememberPreparedLive(activity, fresh, 0),
                "disabled subscription revokes queued prepare");
        String page =
                new String(
                        Files.readAllBytes(
                                Paths.get(
                                        root,
                                        "android-mobile/src/main/java/com/cloud/movie/MobileLivePage.java")),
                        StandardCharsets.UTF_8);
        int prepared = page.indexOf("mp.setOnPreparedListener(");
        int completion = page.indexOf("mp.setOnCompletionListener(", prepared);
        check(
                prepared >= 0
                        && completion > prepared
                        && page.substring(prepared, completion)
                                .contains("rememberPreparedPreview.run();"),
                "the production prepared callback records the stream selected by automatic failover");
    }

    private static void progressiveMemory() throws Exception {
        List<LiveCatalog.Source> sources =
                LiveCatalog.sources(
                        "{\"lives\":[{\"key\":\"ct_progressive\",\"url\":\"https://fixture.invalid/live\"}]}",
                        "https://fixture.invalid/config.json");
        LiveCatalog.Source source = sources.get(0);
        LiveCatalog.Catalog complete =
                LiveCatalog.parse(
                        "#EXTM3U\n#EXTINF:-1 group-title=\"央视\",A\n"
                                + "https://fixture.invalid/a.m3u8#https://fixture.invalid/a2.m3u8\n"
                                + "#EXTINF:-1 group-title=\"央视\",B\n"
                                + "https://fixture.invalid/b.m3u8#https://fixture.invalid/b2.m3u8\n",
                        source.url,
                        Collections.emptyMap());
        LiveCatalog.Group group = complete.groups.get(0);
        LiveCatalog.Channel first = group.channels.get(0), remembered = group.channels.get(1);
        Map<String, String> stored = new LinkedHashMap<>();
        MainActivity activity = activity(stored);
        MobileLivePage.saveLastChannel(
                activity, source, group, 0, remembered, remembered.streams.get(0));
        String original = stored.get(Prefs.LIVE_LAST_CHANNEL_MAP);
        MobileLivePage.LiveRelayoutState target =
                MobileLivePage.rememberedChannel(original, sources, source);
        MobileLivePage.PreviewChannelMemory memory = new MobileLivePage.PreviewChannelMemory();
        memory.reset(target);
        check(
                !MobileLivePage.rememberPreparedPreviewChannel(
                                activity,
                                memory,
                                false,
                                source,
                                group,
                                0,
                                first,
                                first.streams.get(0))
                        && original.equals(stored.get(Prefs.LIVE_LAST_CHANNEL_MAP)),
                "first-wave temporary A prepared does not overwrite remembered B");
        check(
                !MobileLivePage.rememberPreparedPreviewChannel(
                                activity,
                                memory,
                                false,
                                source,
                                group,
                                0,
                                first,
                                first.streams.get(1))
                        && original.equals(stored.get(Prefs.LIVE_LAST_CHANNEL_MAP)),
                "temporary A automatic failover still preserves B after UI scroll restore completes");
        LiveCatalog.Channel alias = parse(target.streamUrl, Collections.emptyMap());
        alias.name = "A alias";
        check(
                !memory.mayRemember(alias, false),
                "a different channel sharing B's URL cannot confirm remembered B");
        LiveCatalog.Catalog shared = new LiveCatalog.Catalog();
        LiveCatalog.Group firstGroup = new LiveCatalog.Group();
        firstGroup.name = "央视";
        firstGroup.channels.add(alias);
        LiveCatalog.Group movedGroup = new LiveCatalog.Group();
        movedGroup.name = "updated";
        movedGroup.channels.add(remembered);
        shared.groups.add(firstGroup);
        shared.groups.add(movedGroup);
        check(
                MobileLivePage.resolveRestoredChannel(shared, 0, target) == remembered
                        && !MobileLivePage.matchesRememberedPreview(target, alias),
                "later B in another group wins over temporary A sharing the old stream URL");
        check(
                !memory.mayRemember(first, false),
                "a temporary A player cannot be handed over under B's protected resize snapshot");
        for (int scroll : new int[] {0, 120}) {
            MobileLivePage.LiveRelayoutState temporary =
                    new MobileLivePage.LiveRelayoutState(
                            source.selectionKey(),
                            0,
                            0,
                            "央视",
                            "A",
                            scroll,
                            scroll + 10,
                            0,
                            "央视",
                            "A",
                            first.streams.get(0).url,
                            0);
            MobileLivePage.LiveRelayoutState captured =
                    MobileLivePage.protectPendingChannelMemory(temporary, memory);
            check(
                    "B".equals(captured.channelName)
                            && target.streamUrl.equals(captured.streamUrl)
                            && captured.groupScrollY == scroll
                            && captured.channelScrollY == scroll + 10
                            && "A".equals(captured.filterQuery),
                    "phone/tablet relayout preserves pending B independently of temporary preview and scroll "
                            + scroll);
        }
        check(
                memory.pendingTarget() == target
                        && !memory.mayRemember(first, false)
                        && "B"
                                .equals(
                                        MobileLivePage.rememberedChannel(
                                                        stored.get(Prefs.LIVE_LAST_CHANNEL_MAP),
                                                        sources,
                                                        source)
                                                .channelName),
                "final wave without B and leaving the page retain the original remembered target");
        check(
                MobileLivePage.rememberPreparedPreviewChannel(
                                activity,
                                memory,
                                false,
                                source,
                                group,
                                0,
                                remembered,
                                remembered.streams.get(1))
                        && memory.pendingTarget() == null
                        && MobileLivePage.rememberedChannel(
                                        stored.get(Prefs.LIVE_LAST_CHANNEL_MAP), sources, source)
                                .streamUrl
                                .endsWith("b2.m3u8"),
                "later matching B can confirm and persist its working fallback stream");
        memory.reset(target);
        check(
                MobileLivePage.rememberPreparedPreviewChannel(
                                activity,
                                memory,
                                true,
                                source,
                                group,
                                0,
                                first,
                                first.streams.get(1))
                        && memory.pendingTarget() == null
                        && "A"
                                .equals(
                                        MobileLivePage.rememberedChannel(
                                                        stored.get(Prefs.LIVE_LAST_CHANNEL_MAP),
                                                        sources,
                                                        source)
                                                .channelName),
                "explicit channel or line choice permits A and clears deferred B");
        MobileLivePage.LiveRelayoutState selected =
                new MobileLivePage.LiveRelayoutState(
                        source.selectionKey(),
                        0,
                        0,
                        "",
                        "",
                        0,
                        0,
                        0,
                        "",
                        "A",
                        first.streams.get(1).url,
                        1);
        check(
                MobileLivePage.protectPendingChannelMemory(selected, memory) == selected,
                "explicit fullscreen or relayout retains the user's selected A");
        memory.reset(
                new MobileLivePage.LiveRelayoutState(
                        "ct_other",
                        0,
                        0,
                        "",
                        "",
                        0,
                        0,
                        0,
                        "",
                        "D",
                        "https://fixture.invalid/d.m3u8",
                        0));
        check(
                !memory.mayRemember(first, false) && !memory.mayRemember(remembered, false),
                "switching source resets the pending target to that source's D");
    }

    private static void refreshedStallDeadline(String root) throws Exception {
        MobileLivePage.PreviewStallClock clock = new MobileLivePage.PreviewStallClock();
        clock.begin(true, 1000L);
        check(
                clock.remainingMs(10_000L, 4000L) == 7000L,
                "connect stall records the initial deadline even with one stream");
        clock.begin(true, 6000L);
        check(
                clock.remainingMs(10_000L, 6000L) == 5000L,
                "catalogue refresh preserves the original remaining connect timeout");
        clock.begin(true, 11_001L);
        check(
                clock.remainingMs(10_000L, 11_001L) == 0L,
                "a fallback added after the deadline can run immediately");
        clock.clear();
        clock.begin(false, 20_000L);
        clock.begin(false, 23_000L);
        check(
                clock.remainingMs(10_000L, 23_000L) == 7000L,
                "repeated buffer notifications and refreshes do not extend one buffer stall");
        clock.clear();
        clock.begin(false, 30_000L);
        check(
                clock.remainingMs(10_000L, 30_000L) == 10_000L,
                "recovered playback starts a new independent stall window");
        LiveCatalog.Channel old =
                LiveCatalog.parse(
                                "#EXTM3U\n#EXTINF:-1,A\nhttps://fixture.invalid/a.m3u8#https://fixture.invalid/old-b.m3u8\n",
                                "https://fixture.invalid/list",
                                Collections.emptyMap())
                        .groups
                        .get(0)
                        .channels
                        .get(0);
        LiveCatalog.Channel latest =
                LiveCatalog.parse(
                                "#EXTM3U\n#EXTINF:-1,A\nhttps://fixture.invalid/a.m3u8#https://fixture.invalid/new-c.m3u8\n",
                                "https://fixture.invalid/list",
                                Collections.emptyMap())
                        .groups
                        .get(0)
                        .channels
                        .get(0);
        int next = LiveQualityPolicy.nextFailoverStreamIndex(0, latest.streams.size(), 0);
        check(
                latest.streams.get(next).url.endsWith("new-c.m3u8")
                        && !latest.streams.get(next).url.equals(old.streams.get(1).url),
                "refreshed candidates select new C rather than removed old B");
        String page =
                new String(
                        Files.readAllBytes(
                                Paths.get(
                                        root,
                                        "android-mobile/src/main/java/com/cloud/movie/MobileLivePage.java")),
                        StandardCharsets.UTF_8);
        int armer = page.indexOf("final LiveStallWatchdogArmer armPreviewStallWatchdog");
        int refresh = page.indexOf("final Runnable refreshPreviewStallWatchdog", armer);
        String watchdog = page.substring(armer, refresh);
        check(
                watchdog.contains(
                                "triggerPreviewFailover.trigger(curChannel[0], curStream[0], reason)")
                        && watchdog.contains("previewStallClock.remainingMs("),
                "production timeout reads the current catalogue and schedules the original deadline");
    }

    public static void main(String[] args) throws Exception {
        refreshedRequests();
        failoverMemory(args[0]);
        progressiveMemory();
        refreshedStallDeadline(args[0]);
        System.out.println("MobileLiveRefreshChecks " + passed + " passed");
    }
}
