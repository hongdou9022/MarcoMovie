package com.cloud.movie.tv;

import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Prepares a pushed program against the TV's own published catalog. */
final class CloudTvTvPages {
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final String[] fields = {
        "kind", "title", "query", "lineId", "vodId", "groupId", "episodeId", "positionMs"
    };

    static TvPushPage parse(JSONObject json) throws Exception {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : fields)
            if (json.has(key) && !json.isNull(key)) values.put(key, json.get(key));
        return TvPushPage.parse(values);
    }

    static final class Prepared {
        TvPushPage page;
        Cms.Site site;
        Cms.Video video;
        Cms.Line line;
        Cms.Episode episode;
        long generation;
        String fallback;
    }

    static Prepared prepare(MainActivity a, TvPushPage page) throws Exception {
        return prepare(a, page, CloudTvTvStation.of(a).generation());
    }

    static Prepared prepare(MainActivity a, TvPushPage page, long generation) throws Exception {
        Prepared result = new Prepared();
        result.page = page;
        if (!"vod".equals(page.kind)) return result;
        CloudTvTvStation station = CloudTvTvStation.of(a);
        result.generation = generation;
        if (station.generation() != generation) throw new IllegalStateException("账号已切换");
        try {
            // A LAN push can still use a valid account catalog when the website is offline.
            Cms.Config catalog = a.config;
            if (catalog != null)
                for (Cms.Site site : catalog.sites) {
                    if (("ct_" + page.lineId).equals(CloudTvManagedSites.wireKey(site))
                            && CloudTvManagedSites.managed(a, site)) {
                        result.site = site;
                        break;
                    }
                }
            if (result.site == null) throw new IllegalArgumentException();
            station.assertGeneration(result.generation);
            Cms.Listing listing =
                    Cms.listing(SourceController.engine(a, result.site).detail(page.vodId));
            for (Cms.Video v : listing.videos)
                if (page.vodId.equals(v.id)) {
                    result.video = v;
                    break;
                }
            if (result.video == null) throw new IllegalArgumentException();
            if (!page.groupId.isEmpty() || !page.episodeId.isEmpty()) {
                for (Cms.Line l : result.video.lines) {
                    if (!page.groupId.isEmpty() && !page.groupId.equals(l.name)) continue;
                    if (!page.episodeId.isEmpty()) {
                        for (Cms.Episode e : l.episodes)
                            if (page.episodeId.equals(e.name)) {
                                if (result.episode != null) throw new IllegalArgumentException();
                                result.line = l;
                                result.episode = e;
                            }
                    }
                }
                if (result.line == null || (!page.episodeId.isEmpty() && result.episode == null))
                    throw new IllegalArgumentException();
            }
            station.assertGeneration(result.generation);
        } catch (Exception unavailable) {
            if (station.generation() != result.generation) throw new IllegalStateException("账号已切换");
            if (page.title.isEmpty()) throw unavailable;
            result.fallback = page.title;
        }
        return result;
    }

    static void receive(MainActivity a, TvPushPage page) {
        long generation = CloudTvTvStation.of(a).generation();
        io.execute(
                () -> {
                    Prepared prepared;
                    try {
                        prepared = prepare(a, page, generation);
                    } catch (Exception unavailable) {
                        a.runOnUiThread(() -> a.toast("无法打开推送的节目"));
                        return;
                    }
                    a.runOnUiThread(
                            () -> {
                                if (a.isFinishing()
                                        || a.isDestroyed()
                                        || !a.foreground
                                        || a.privateMode) return;
                                if (a.player == null) {
                                    open(a, prepared);
                                    return;
                                }
                                new TvWebsiteDialog(a)
                                        .setTitle("收到页面推送")
                                        .setMessage(page.title.isEmpty() ? page.query : page.title)
                                        .setNegativeButton("取消", null)
                                        .setPositiveButton("打开", (d, w) -> open(a, prepared))
                                        .show();
                            });
                });
    }

    static boolean open(MainActivity a, Prepared prepared) {
        if (a.isFinishing() || a.isDestroyed() || !a.foreground || a.privateMode) return false;
        TvPushPage page = prepared.page;
        try {
            if ("vod".equals(page.kind)
                    && CloudTvTvStation.of(a).generation() != prepared.generation) return false;
            if (prepared.fallback != null) {
                a.toast("当前目录没有此线路，请按标题搜索");
                a.openSearch(prepared.fallback);
            } else if ("search".equals(page.kind)) {
                a.openSearch(page.query);
            } else if ("vod".equals(page.kind)) {
                CloudTvTvStation.of(a).assertGeneration(prepared.generation);
                if (!CloudTvManagedSites.managed(a, prepared.site)) return false;
                a.open(
                        new MainActivity.Screen(
                                () ->
                                        TvDetailHost.showPush(
                                                a,
                                                prepared.site,
                                                prepared.video,
                                                prepared.line,
                                                prepared.episode,
                                                page.positionMs)),
                        true);
            } else return false;
            return true;
        } catch (Exception failure) {
            a.toast("无法打开推送的页面");
            return false;
        }
    }
}
