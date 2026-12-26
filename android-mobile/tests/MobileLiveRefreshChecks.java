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
                        "https://fixture.invalid/list.m3u", headers)
                .groups.get(0).channels.get(0);
    }

    private static void refreshedRequests() throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "fixture");
        headers.put("Referer", "https://fixture.invalid/");
        LiveCatalog.Stream previous = parse("https://fixture.invalid/old.m3u8", headers).streams.get(0);
        LiveCatalog.Stream unchanged = parse(previous.url, headers).streams.get(0);
        check(!MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, unchanged),
                "unchanged catalogue wave keeps an active preview connected");
        LiveCatalog.Stream updated = parse("https://fixture.invalid/new.m3u8", headers).streams.get(0);
        check(MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, updated),
                "same-name channel with a new URL replaces the old preview request");
        headers.put("Referer", "https://fixture.invalid/updated/");
        LiveCatalog.Stream newHeaders = parse(previous.url, headers).streams.get(0);
        check(MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, newHeaders),
                "same URL with updated request headers reconnects");
        unchanged.options.put("inputstream.adaptive.manifest_type", "hls");
        check(MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, unchanged),
                "changed stream media options reconnect");
        unchanged.options.clear();
        unchanged.label = "renamed display label";
        check(!MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, unchanged),
                "display label changes keep the existing playable request");
        check(MobileLivePage.shouldReconnectRefreshedPreview(false, true, previous, unchanged),
                "refresh retries a same-name channel after an offline preview was released");
        check(MobileLivePage.shouldReconnectRefreshedPreview(true, false, previous, unchanged),
                "a removed active channel reconnects to the chosen replacement");
        check(!MobileLivePage.shouldReconnectRefreshedPreview(false, true, previous, null),
                "an absent replacement stream does not request an invalid preview");
        check(MobileLivePage.shouldReconnectRefreshedPreview(true, true, null, unchanged),
                "a valid refreshed stream can replace an absent previous request");
        Map<String, String> reversed = new LinkedHashMap<>();
        reversed.put("Referer", previous.headers.get("Referer"));
        reversed.put("User-Agent", previous.headers.get("User-Agent"));
        LiveCatalog.Stream reordered = parse(previous.url, reversed).streams.get(0);
        check(!MobileLivePage.shouldReconnectRefreshedPreview(true, true, previous, reordered),
                "header map iteration order does not interrupt playback");
    }

    private static MainActivity activity(Map<String, String> stored) throws Exception {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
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
        SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
                MobileLiveRefreshChecks.class.getClassLoader(),
                new Class<?>[] {SharedPreferences.class},
                (self, method, values) -> {
                    if ("getString".equals(method.getName()))
                        return stored.containsKey(values[0]) ? stored.get(values[0]) : values[1];
                    if ("edit".equals(method.getName())) return editor;
                    throw new AssertionError(method.getName());
                });
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field field = unsafeClass.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        MainActivity activity = (MainActivity) unsafeClass.getMethod("allocateInstance", Class.class)
                .invoke(field.get(null), MainActivity.class);
        activity.prefs = prefs;
        return activity;
    }

    private static void failoverMemory(String root) throws Exception {
        List<LiveCatalog.Source> sources = LiveCatalog.sources(
                "{\"lives\":[{\"key\":\"ct_fixture\",\"name\":\"fixture\","
                        + "\"url\":\"https://fixture.invalid/list.m3u\"}]}",
                "https://fixture.invalid/config.json");
        LiveCatalog.Catalog catalog = LiveCatalog.parse(
                "#EXTM3U\n#EXTINF:-1 group-title=\"央视\",CCTV-2\n"
                        + "https://fixture.invalid/failed.m3u8#https://fixture.invalid/healthy.m3u8\n",
                sources.get(0).url, Collections.emptyMap());
        LiveCatalog.Group group = catalog.groups.get(0);
        LiveCatalog.Channel channel = group.channels.get(0);
        Map<String, String> stored = new LinkedHashMap<>();
        MainActivity activity = activity(stored);
        MobileLivePage.saveLastChannel(activity, sources.get(0), group, 0, channel, channel.streams.get(0));
        int fallback = LiveQualityPolicy.nextFailoverStreamIndex(0, channel.streams.size(), 0);
        check(fallback == 1, "failed first stream selects the second candidate");
        MobileLivePage.saveLastChannel(activity, sources.get(0), group, 0, channel, channel.streams.get(fallback));
        MobileLivePage.LiveRelayoutState remembered = MobileLivePage.rememberedChannel(
                stored.get(Prefs.LIVE_LAST_CHANNEL_MAP), sources, sources.get(0));
        Collections.reverse(channel.streams);
        check(remembered != null && remembered.streamIndex == 1
                        && MobileLivePage.resolveRestoredStream(channel, remembered).url.endsWith("healthy.m3u8"),
                "confirmed failover persists the working URL across later stream reordering");
        check("ct_fixture".equals(stored.get(Prefs.LIVE_LAST_SOURCE_URL)),
                "confirmed failover keeps the website source identity");
        String page = new String(Files.readAllBytes(Paths.get(root,
                "android-mobile/src/main/java/com/cloud/movie/MobileLivePage.java")), StandardCharsets.UTF_8);
        int prepared = page.indexOf("mp.setOnPreparedListener(");
        int completion = page.indexOf("mp.setOnCompletionListener(", prepared);
        check(prepared >= 0 && completion > prepared
                        && page.substring(prepared, completion).contains("rememberPreparedPreview.run();"),
                "the production prepared callback records the stream selected by automatic failover");
    }

    public static void main(String[] args) throws Exception {
        refreshedRequests();
        failoverMemory(args[0]);
        System.out.println("MobileLiveRefreshChecks " + passed + " passed");
    }
}
