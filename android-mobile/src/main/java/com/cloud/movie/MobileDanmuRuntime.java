// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.content.Context;
import java.io.IOException;
import java.net.URI;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Mobile-only, process-local adapter for the APK's fixed danmu engine. Worker threads only. */
final class MobileDanmuRuntime {
    private static final Semaphore VM = new Semaphore(1, true);
    // A current window must not queue behind the other search origins, including a stalled one.
    private static final Semaphore WINDOW_VM = new Semaphore(1, true);
    private static final MobileDanmuTencent QQ = new MobileDanmuTencent(MobileDanmuHttp::get);
    private static final Catalog CATALOG = new Catalog();

    interface Progress {
        /** On the search worker. Queue any HTTP/first-window work on a separate worker. */
        void group(JSONObject snapshot);
    }

    // No authority supplied by the catalogue is ever fetched as an arbitrary URL.
    private static final java.util.regex.Pattern EXTRA_PAGE =
            java.util.regex.Pattern.compile(
                    "https://"
                            + "(?:webapi\\.miguvideo\\.com/gateway/live_barrage/videox/barrage/v2/list/"
                            + "[1-9][0-9]{0,17}/[1-9][0-9]{0,17}"
                            + "|tv\\.sohu\\.com/item/[1-9][0-9]{0,17}\\.html\\?vid=[1-9][0-9]{0,17}"
                            + "|www\\.le\\.com/ptv/vplay/[1-9][0-9]{0,17}\\.html"
                            + "|static-dm\\.qwdjapp\\.com/v1/produce/danmu/EPISODE/[1-9][0-9]{0,17}"
                            + "|hxqapi\\.hiyun\\.tv/api/danmu/playItem/list\\?(?:pid=[\\w-]{1,92}(?:&eid=[\\w-]{1,92})?|eid=[\\w-]{1,92})"
                            + "|www\\.yfsp\\.tv/play/[\\w-]{1,80}\\?id=[\\w-]{1,80}&videoId=[1-9][0-9]{0,17}&videoType=[0-9]{1,3})");

    static boolean supportsWindow(String url) {
        if (MobileDanmuTencent.vid(url) != null) return true;
        String safe = episodeUrl(url);
        if (safe == null || safe.contains("/combine?") || safe.matches(".*@%?-?\\d+(?:\\.\\d+)?$"))
            return false;
        if (EXTRA_PAGE.matcher(safe).matches()) return true;
        String host = URI.create(safe).getHost();
        return "www.iqiyi.com".equals(host)
                || "www.bilibili.com".equals(host)
                || "v.youku.com".equals(host)
                || "www.mgtv.com".equals(host);
    }

    private static boolean direct(String origin) {
        return "tencent".equals(origin)
                || "iqiyi".equals(origin)
                || "bilibili".equals(origin)
                || "youku".equals(origin)
                || "imgo".equals(origin)
                || "sohu".equals(origin)
                || "migu".equals(origin)
                || "leshi".equals(origin)
                || "hanjutv".equals(origin)
                || "renren".equals(origin)
                || "aiyifan".equals(origin);
    }

    // 360 escapes the padding in /video?vid=...%3D%3D. Youku's metadata GET decodes it,
    // but the engine copies the raw VID into the comment JSON, selecting a different feed.
    // Normalize only at playback so the catalogue URL and existing manual bindings stay stable.
    static String youkuWindowUrl(String url) throws IOException {
        URI page = URI.create(url);
        if (!"v.youku.com".equals(page.getHost())) return url;
        String path = page.getRawPath();
        String vid = null;
        if ("/video".equals(path) && page.getRawQuery() != null) {
            for (String field : page.getRawQuery().split("&")) {
                if (!field.startsWith("vid=")) continue;
                if (vid != null) throw new IOException("优酷视频编号重复");
                vid = field.substring(4);
            }
        } else if (path.startsWith("/v_show/id_") && path.endsWith(".html") && path.contains("%")) {
            vid = path.substring("/v_show/id_".length(), path.length() - ".html".length());
        }
        if (vid == null) return url;
        vid = vid.replaceAll("(?i)%3d", "=");
        if (!vid.matches("[A-Za-z0-9_-]{1,128}={0,2}")) throw new IOException("优酷视频编号无效");
        return "https://v.youku.com/v_show/id_" + vid + ".html";
    }

    static JSONObject call(
            Context context,
            String method,
            JSONObject params,
            long timeoutMs,
            DanmuProvider.CancellationToken token)
            throws IOException {
        return call(context, method, params, timeoutMs, token, null);
    }

    static JSONObject call(
            Context context,
            String method,
            JSONObject params,
            long timeoutMs,
            DanmuProvider.CancellationToken token,
            Progress progress)
            throws IOException {
        if (token == null || params == null || timeoutMs <= 0) throw new IOException("参数无效");
        token.throwIfCancelled();
        long deadline =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.min(45000, timeoutMs));
        try {
            if ("detail".equals(method)) return CATALOG.detail(params.optLong("animeId"));
            JSONObject input = new JSONObject();
            if ("search".equals(method)) {
                String key = params.optString("keyword", "").trim();
                if (key.isEmpty() || key.length() > 160 || key.contains("://"))
                    throw new IOException("搜索词无效");
                input.put("keyword", key);
                if (params.optBoolean("ctSupplement", false)) input.put("ctSupplement", true);
                int season = params.optInt("season");
                if (season > 0 && season <= 9999) input.put("season", season);
            } else if ("comments".equals(method) || "window".equals(method)) {
                String url = episodeUrl(params.optString("url", ""));
                if (url == null) throw new IOException("不支持的弹幕来源");
                if ("comments".equals(method)
                        && (EXTRA_PAGE.matcher(url).matches()
                                || "www.mgtv.com".equals(URI.create(url).getHost())))
                    throw new IOException("该内置来源仅支持按分段加载");
                MobileDanmuHttp.requireAvailable(url);
                if ("window".equals(method)) {
                    long start = params.optLong("startMs", -1);
                    long end = params.optLong("endMs", -1);
                    if (start < 0 || end <= start || end - start > 30000L || !supportsWindow(url))
                        throw new IOException("无效的弹幕分段");
                    if (MobileDanmuTencent.vid(url) != null)
                        return QQ.window(url, start, end, deadline, token);
                    input.put("startMs", start).put("endMs", end);
                    String tvId = params.optString("ctTvId", "");
                    if ("www.iqiyi.com".equals(URI.create(url).getHost())
                            && tvId.matches("[1-9][0-9]{0,17}")) input.put("ctTvId", tvId);
                    url = youkuWindowUrl(url);
                }
                input.put(
                        "url",
                        url); // Never resolve process-local episode IDs against another query.
            } else throw new IOException("不支持的弹幕操作");
            Semaphore lane = "window".equals(method) ? WINDOW_VM : VM;
            while (!lane.tryAcquire(
                    Math.min(50, remaining(deadline, token)), TimeUnit.MILLISECONDS)) {
                token.throwIfCancelled();
            }
            try {
                SearchProgress early =
                        progress != null && "search".equals(method)
                                ? new SearchProgress(progress, token)
                                : null;
                JSONObject result =
                        MobileDanmuScript.run(context, method, input, deadline, token, early);
                remaining(deadline, token);
                if ("search".equals(method) && result.optBoolean("success"))
                    return early == null ? CATALOG.store(result) : early.complete(result);
                return result;
            } finally {
                lane.release();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new DanmuProvider.CancelledException("弹幕请求已取消");
        } catch (IOException failure) {
            throw failure;
        } catch (Exception | LinkageError error) {
            token.throwIfCancelled();
            throw new IOException("内置弹幕处理失败");
        }
    }

    /** Only this search can reuse temporary IDs from its own early, immutable detail snapshots. */
    static final class SearchProgress {
        private final Map<String, Long> ids = new HashMap<>();
        private final DanmuProvider.CancellationToken token;
        private final Progress callback;
        private final java.util.Set<String> delivered = new java.util.HashSet<>();

        SearchProgress(Progress callback, DanmuProvider.CancellationToken token) {
            this.callback = callback;
            this.token = token;
        }

        void emit(String json) {
            if (callback == null || token.isCancelled()) return;
            Progress listener = callback;
            try {
                JSONObject group = new JSONObject(json);
                JSONArray rows = group.getJSONArray("animes");
                if (!group.optBoolean("success") || rows.length() == 0 || rows.length() > 60)
                    return;
                String origin = rows.getJSONObject(0).optString("source");
                if (!direct(origin) || delivered.contains(origin)) return;
                int episodeCount = 0;
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    if (!origin.equals(row.optString("source"))) return;
                    int count = row.getJSONArray("__episodes").length();
                    if (count == 0 || count > 1500) return;
                    episodeCount += count;
                }
                complete(group);
                // Never make an early selection on a truncated or filtered subset of the group.
                JSONArray ready = group.getJSONArray("animes");
                if (ready.length() != rows.length()) return;
                for (int i = 0; i < ready.length(); i++)
                    episodeCount -= ready.getJSONObject(i).getInt("episodeCount");
                if (!token.isCancelled() && episodeCount == 0 && delivered.add(origin))
                    listener.group(group);
            } catch (Exception ignored) {
                // A preview or its consumer may fail without rejecting the complete search.
            }
        }

        JSONObject complete(JSONObject result) throws JSONException {
            return CATALOG.store(result, ids);
        }
    }

    static long remaining(long deadline, DanmuProvider.CancellationToken token) throws IOException {
        token.throwIfCancelled();
        long ms = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (ms <= 0) throw new IOException("弹幕请求超时");
        return ms;
    }

    private static String episodeUrl(String url) {
        if (url == null || url.length() > 4096) return null;
        if (EXTRA_PAGE.matcher(url).matches()) return url;
        try {
            boolean upgraded = url.startsWith("http://");
            if (upgraded) url = "https://" + url.substring(7);
            URI uri = URI.create(url);
            if (!"https".equals(uri.getScheme())
                    || uri.getRawUserInfo() != null
                    || uri.getPort() != -1 && uri.getPort() != 443) return null;
            String host = uri.getHost();
            // A Mango page only identifies a collection and video. Never fetch the page.
            if ("www.mgtv.com".equals(host)) {
                if (upgraded
                        || !host.equals(uri.getRawAuthority())
                        || uri.getRawQuery() != null
                        || uri.getRawFragment() != null) return null;
                return uri.getRawPath().matches("/b/[1-9][0-9]{0,17}/[1-9][0-9]{0,17}\\.html")
                        ? url
                        : null;
            }
            return "v.qq.com".equals(host)
                            || "v.youku.com".equals(host)
                            || "www.iqiyi.com".equals(host)
                            || "www.bilibili.com".equals(host)
                    ? url
                    : null;
        } catch (IllegalArgumentException badUrl) {
            return null;
        }
    }

    /** IDs from the original engine may be reused across different queries. Never expose those IDs. */
    static final class Catalog {
        private static final int LIMIT = 3 * 1024 * 1024;
        private final LinkedHashMap<Long, String> items = new LinkedHashMap<>(64, .75f, true);
        private int weight;
        private long nextId = System.currentTimeMillis();

        JSONObject store(JSONObject result) throws JSONException {
            return store(result, null);
        }

        private synchronized JSONObject store(JSONObject result, Map<String, Long> ids)
                throws JSONException {
            JSONArray rows = result.optJSONArray("animes");
            JSONArray published = new JSONArray();
            int added = 0;
            for (int i = 0; rows != null && i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                JSONArray episodes = row.optJSONArray("__episodes");
                row.remove("__episodes");
                JSONArray links = new JSONArray();
                for (int j = 0; episodes != null && j < episodes.length(); j++) {
                    JSONObject item = episodes.optJSONObject(j);
                    if (item == null) continue;
                    String url = episodeUrl(item.optString("url", ""));
                    if (url != null) links.put(item.put("url", url));
                }
                if (links.length() == 0) continue;
                String origin = row.optString("source");
                String key =
                        ids != null && direct(origin) && !row.optString("animeId").isEmpty()
                                ? origin + "/" + row.optString("animeId")
                                : null;
                Long prior = key == null ? null : ids.get(key);
                long id = prior == null ? ++nextId : prior;
                row.put("animeId", id).put("episodeCount", links.length());
                String json = new JSONObject(row.toString()).put("episodes", links).toString();
                if (added + json.length() > LIMIT / 2) continue;
                if (prior == null || !json.equals(items.get(id))) {
                    if (prior != null) {
                        id = ++nextId;
                        row.put("animeId", id);
                        json = new JSONObject(row.toString()).put("episodes", links).toString();
                    }
                    items.put(id, json);
                    weight += json.length();
                    if (key != null) ids.put(key, id);
                }
                added += json.length();
                published.put(row);
            }
            Iterator<String> it = items.values().iterator();
            while (weight > LIMIT || items.size() > 640) {
                weight -= it.next().length();
                it.remove();
            }
            return result.put("animes", published);
        }

        synchronized JSONObject detail(long id) throws JSONException, IOException {
            String snapshot = items.get(id);
            if (snapshot == null) throw new IOException("弹幕搜索结果已过期，请重新搜索");
            return new JSONObject().put("success", true).put("bangumi", new JSONObject(snapshot));
        }
    }
}
