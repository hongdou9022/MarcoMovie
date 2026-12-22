// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Same barrage/base and barrage/segment protocol as the bundled engine. All offsets are ms. */
final class MobileDanmuTencent {
    private static final String ROOT = "https://dm.video.qq.com/barrage/";
    private static final Pattern VID = Pattern.compile("[A-Za-z0-9]{11}");
    private static final Pattern PAGE = Pattern.compile(
            "/x/(?:cover/[A-Za-z0-9_-]+|page)/([A-Za-z0-9]{11})\\.html");
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-]{1,64}(?:/[A-Za-z0-9_-]{1,64}){0,3}");
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final long TTL = TimeUnit.MINUTES.toNanos(15);

    interface Loader {
        String get(String url, long timeoutMs, DanmuProvider.CancellationToken token) throws IOException;
    }

    private static final class Entry {
        final String body;
        final long time = System.nanoTime();

        Entry(String body) {
            this.body = body;
        }
    }

    private final Loader loader;
    private final LinkedHashMap<String, Entry> cache = new LinkedHashMap<>(16, .75f, true);
    private final Set<String> active = new HashSet<>();
    private int weight;

    MobileDanmuTencent(Loader loader) {
        this.loader = loader;
    }

    static String vid(String url) {
        if (url == null || url.length() > 4096) return null;
        try {
            URI uri = URI.create(url);
            if (!"v.qq.com".equals(uri.getHost()) || uri.getRawUserInfo() != null
                    || !"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())
                    || uri.getPort() != -1 && uri.getPort() != 443) return null;
            String query = uri.getRawQuery();
            if (query != null) for (String pair : query.split("&")) {
                if (pair.startsWith("vid=")) {
                    String id = pair.substring(4);
                    return VID.matcher(id).matches() ? id : null;
                }
            }
            Matcher path = PAGE.matcher(uri.getRawPath());
            return path.matches() ? path.group(1) : null;
        } catch (IllegalArgumentException badUrl) {
            return null;
        }
    }

    JSONObject window(String url, long start, long end, long deadline,
                      DanmuProvider.CancellationToken token)
            throws IOException, JSONException, InterruptedException {
        String id = vid(url);
        if (id == null || start < 0 || end <= start || end - start > 30000)
            throw new IOException("腾讯弹幕窗口无效");
        JSONObject base = read("base/" + id, true, deadline, token);
        JSONObject index = base.getJSONObject("segment_index");
        long span = base.optLong("segment_span", 30000);
        if (span <= 0 || span > 3600000) span = 30000;
        long duration = 0;
        JSONArray comments = new JSONArray();
        Set<String> seen = new HashSet<>();
        Iterator<String> it = index.keys();
        while (it.hasNext()) {
            JSONObject segment = index.getJSONObject(it.next());
            String name = segment.getString("segment_name");
            long from = segment.getLong("segment_start");
            long to = segment.optLong("segment_end", 0);
            if (to <= from && name.contains("/")) {
                try {
                    to = Long.parseLong(name.substring(name.lastIndexOf('/') + 1));
                } catch (NumberFormatException ignored) {
                    // Some manifests have opaque segment names and specify segment_span.
                }
            }
            if (to <= from || to - from > 3600000) to = from + span;
            duration = Math.max(duration, to);
            if (to <= start || from >= end || !seen.add(name)) continue;
            JSONArray list = read("segment/" + id + "/" + name, false, deadline, token)
                    .getJSONArray("barrage_list");
            for (int i = 0; i < list.length() && comments.length() < 20000; i++) {
                if ((i & 127) == 0) MobileDanmuRuntime.remaining(deadline, token);
                JSONObject item = list.optJSONObject(i);
                if (item == null || !(item.opt("content") instanceof String)) continue;
                long offset = item.optLong("time_offset", -1);
                String content = item.optString("content", "").trim();
                if (offset < start || offset >= end || content.isEmpty()) continue;
                JSONObject style = item.optJSONObject("content_style");
                if (style == null && !item.isNull("content_style")) {
                    try {
                        style = new JSONObject(item.optString("content_style"));
                    } catch (JSONException ignored) {
                        // Broken optional styling does not invalidate the comment.
                    }
                }
                int pos = style == null ? 0 : style.optInt("position");
                comments.put(new JSONObject().put("time", offset / 1000d).put("text", content)
                        .put("mode", pos == 2 ? 2 : pos == 3 ? 1 : 0).put("color", color(style)));
            }
        }
        MobileDanmuRuntime.remaining(deadline, token);
        return new JSONObject().put("success", true).put("durationMs", duration).put("comments", comments);
    }

    private static String color(JSONObject style) {
        if (style == null) return "#FFFFFF";
        JSONArray colors = style.optJSONArray("gradient_colors");
        Object raw = colors != null && colors.length() > 0 ? colors.opt(0) : style.opt("color");
        if (raw == null) return "#FFFFFF";
        String value = raw.toString().trim();
        if (!(raw instanceof Number) && value.matches("#?[0-9a-fA-F]{6}"))
            return "#" + value.replace("#", "").toUpperCase(Locale.ROOT);
        try {
            return String.format(Locale.ROOT, "#%06X", Long.parseLong(value) & 0xffffffL);
        } catch (NumberFormatException badColor) {
            return "#FFFFFF";
        }
    }

    // Share an in-flight segment across prefetch and playback. A cancelled owner never poisons
    // the next request. Waiting clients check their own deadlines and can retry independently.
    private JSONObject read(String key, boolean manifest, long deadline,
                            DanmuProvider.CancellationToken token)
            throws IOException, JSONException, InterruptedException {
        Entry hit;
        synchronized (cache) {
            while (true) {
                long remaining = MobileDanmuRuntime.remaining(deadline, token);
                hit = cache.get(key);
                if (hit != null && System.nanoTime() - hit.time < TTL) break;
                if (hit != null) weight -= cache.remove(key).body.length();
                hit = null;
                if (active.size() < 4 && active.add(key)) break;
                cache.wait(Math.min(remaining, 50));
            }
        }
        if (hit != null) return new JSONObject(hit.body);
        try {
            String body = loader.get(ROOT + key, MobileDanmuRuntime.remaining(deadline, token), token);
            JSONObject value = new JSONObject(body);
            if (manifest) {
                JSONObject index = value.getJSONObject("segment_index");
                if (index.length() > 4096) throw new IOException("腾讯弹幕分段过多");
                Iterator<String> it = index.keys();
                while (it.hasNext()) {
                    JSONObject row = index.getJSONObject(it.next());
                    if (row.optLong("segment_start", -1) < 0
                            || !SEGMENT.matcher(row.optString("segment_name", "")).matches())
                        throw new IOException("腾讯弹幕分段无效");
                }
            } else value.getJSONArray("barrage_list");
            MobileDanmuRuntime.remaining(deadline, token);
            synchronized (cache) {
                cache.put(key, new Entry(body));
                weight += body.length();
                Iterator<Entry> it = cache.values().iterator();
                while (weight > LIMIT || cache.size() > 64) {
                    weight -= it.next().body.length();
                    it.remove();
                }
            }
            return value;
        } finally {
            synchronized (cache) {
                active.remove(key);
                cache.notifyAll();
            }
        }
    }
}
