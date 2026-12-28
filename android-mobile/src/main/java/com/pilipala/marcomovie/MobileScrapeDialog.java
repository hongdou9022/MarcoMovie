// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.text.InputType;
import android.widget.EditText;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/** User-initiated public metadata search only. Never send a playback URL or subscription details. */
final class MobileScrapeDialog {
    private static final OkHttpClient HTTP =
            new OkHttpClient.Builder()
                    .callTimeout(5, TimeUnit.SECONDS)
                    .followRedirects(false)
                    .build();
    private static long latest;
    private final long request;
    private final MainActivity a;
    private final int ticket;
    private final int engineEpoch;
    private final String key;
    private final Cms.Site site;
    private final Cms.Video video;
    private final Runnable update;
    private final JSONObject previous;
    private final boolean scrapeDisabled;
    private final android.view.View anchor;

    private MobileScrapeDialog(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            android.view.View anchor,
            Runnable update) {
        this.a = a;
        this.site = site;
        this.video = video;
        this.update = update;
        this.anchor = anchor;
        ticket = a.generation;
        engineEpoch = a.engineEpoch;
        key = MobileSeriesScrape.key(a, site, video);
        scrapeDisabled = MobileSeriesScrape.isScrapeDisabled(a, site, video);
        previous = scrapeDisabled ? null : MobileSeriesScrape.load(a, site, video);
        request = ++latest;
    }

    static void show(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            android.view.View anchor,
            Runnable update) {
        MobileScrapeDialog dialog = new MobileScrapeDialog(a, site, video, anchor, update);
        if (dialog.key.isEmpty()) {
            a.toast(a.privateMode ? "隐私模式下不联网刮削" : "请等待当前片源加载完成");
            return;
        }
        dialog.open();
    }

    private boolean valid() {
        return latest == request
                && !a.isFinishing()
                && !a.isDestroyed()
                && ticket == a.generation
                && engineEpoch == a.engineEpoch
                && key.equals(anchor.getTag())
                && key.equals(MobileSeriesScrape.key(a, site, video));
    }

    private void open() {
        if (scrapeDisabled) {
            String[] actions = new String[] {"恢复自动刮削", "手动选片绑定"};
            MobileBottomSheet.showPicker(
                    a,
                    "已取消本片刮削",
                    "当前使用片源原始片名、海报与原始分集名称（适合综艺/真人秀）",
                    actions,
                    -1,
                    i -> {
                        if (!valid()) return;
                        if (i == 0) {
                            MobileSeriesScrape.setScrapeDisabled(a, site, video, false);
                            a.toast("已恢复自动刮削");
                            if (update != null) update.run();
                        } else if (i == 1) {
                            prompt();
                        }
                    });
            return;
        }
        if (previous == null) {
            String[] actions = new String[] {"取消本片刮削（恢复原始分集）", "手动选片绑定", "自动匹配绑定"};
            MobileBottomSheet.showPicker(
                    a,
                    "作品刮削与分集显示",
                    "若综艺/特辑自动刮削后找不到期数或分集，可一键取消本片刮削恢复原始列表",
                    actions,
                    -1,
                    i -> {
                        if (!valid()) return;
                        if (i == 0) {
                            MobileSeriesScrape.setScrapeDisabled(a, site, video, true);
                            a.toast("已取消本片刮削，已恢复原始分集列表");
                            if (update != null) update.run();
                        } else if (i == 1) {
                            prompt();
                        } else if (i == 2) {
                            search(EpisodeNameCleaner.cleanSearchTitle(video.title), true);
                        }
                    });
            return;
        }
        final boolean hasEpisodes = previous.has("episodes");
        String[] actions =
                hasEpisodes
                        ? new String[] {"重新选片", "校正分集偏移", "清除手动绑定（恢复默认刮削）", "取消本片刮削（完全禁用并恢复原始分集）"}
                        : new String[] {"重新选片", "清除手动绑定（恢复默认刮削）", "取消本片刮削（完全禁用并恢复原始分集）"};
        MobileBottomSheet.showPicker(
                a,
                "已绑定 · " + label(previous),
                "只影响当前订阅和片源，不改动播放记录",
                actions,
                -1,
                i -> {
                    if (!valid()) return;
                    if (i == 0) {
                        prompt();
                    } else if (hasEpisodes && i == 1) {
                        offset();
                    } else if (i == actions.length - 1) {
                        MobileSeriesScrape.setScrapeDisabled(a, site, video, true);
                        a.toast("已取消本片刮削，已恢复原始分集列表");
                        if (update != null) update.run();
                    } else {
                        new AppDialog.Builder(a)
                                .setTitle("清除本片刮削资料？")
                                .setPositiveButton("清除", (d, w) -> commit(null, true))
                                .setNegativeButton("取消", null)
                                .show();
                    }
                });
    }

    private EditText field(String text) {
        EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setTextColor(MobileTheme.of(a).textPrimary);
        input.setText(text);
        input.setSelection(text.length());
        return input;
    }

    private void offset() {
        EditText input = field(String.valueOf(previous.optInt("offset", 0)));
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        new AppDialog.Builder(a)
                .setTitle("校正分集偏移")
                .setMessage("例如填 1，片源第 2 集将显示官方第 3 集的标题。填 0 恢复。")
                .setView(input)
                .setPositiveButton(
                        "应用",
                        (d, w) -> {
                            try {
                                int n = Integer.parseInt(input.getText().toString().trim());
                                if (n < -999 || n > 999) throw new IllegalArgumentException();
                                JSONObject copy = new JSONObject(previous.toString());
                                copy.put("offset", n);
                                commit(copy, true);
                            } catch (Exception e) {
                                a.toast("请输入 -999 至 999 的整数");
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void prompt() {
        String title = EpisodeNameCleaner.cleanSearchTitle(video.title);
        EditText input = field(previous == null ? title : previous.optString("title", title));
        boolean hasTmdb = TmdbService.isConfigured(a);
        AppDialog.Builder b =
                new AppDialog.Builder(a)
                        .setTitle("作品刮削")
                        .setMessage(
                                hasTmdb
                                        ? "仅将片名发送到 TMDB、豆瓣和 Bangumi。自动匹配要求片名、年份、类型和季数一致且只有一个结果。"
                                        : "仅将片名发送到豆瓣和 Bangumi。自动匹配要求片名、年份、类型和季数一致且只有一个结果。")
                        .setView(input)
                        .setPositiveButton(
                                "手动选片", (d, w) -> search(input.getText().toString().trim(), false))
                        .setNegativeButton("取消", null);
        if (previous == null) b.setNeutralButton("自动匹配", (d, w) -> search(title, true));
        b.show();
    }

    private void search(String query, boolean automatic) {
        if (!valid()) return;
        if (query.isEmpty()
                || query.length() > 120
                || query.contains("://")
                || query.contains("/")
                || query.contains("\\")
                || query.contains("?")
                || query.contains("@")) {
            a.toast("请只输入作品名，不要包含路径或链接");
            return;
        }
        a.toast("正在检索作品…");
        a.worker.execute(
                () -> {
                    if (ticket != a.generation || a.privateMode || engineEpoch != a.engineEpoch)
                        return;
                    List<JSONObject> found = new ArrayList<>();
                    boolean complete = false;
                    try {
                        boolean tmdbEnabled = TmdbService.isConfigured(a);
                        JSONObject tmdbJson = null;
                        if (tmdbEnabled) {
                            tmdbJson = TmdbService.searchMultiSync(a, query);
                            parseTmdb(a, tmdbJson, found);
                        }
                        if (ticket != a.generation || a.privateMode) return;
                        String q = URLEncoder.encode(query, "UTF-8");
                        JSONObject douban =
                                fetch(
                                        "https://m.douban.com/rexxar/api/v2/search/weixin?q="
                                                + q
                                                + "&count=12",
                                        true);
                        parseDouban(douban, found);
                        if (ticket != a.generation || a.privateMode) return;
                        JSONObject bangumi =
                                fetch(
                                        "https://api.bgm.tv/search/subject/"
                                                + q
                                                + "?responseGroup=large&max_results=8",
                                        false);
                        parseBangumi(bangumi, found);
                        boolean doubanBangumiOk =
                                doubanItems(douban) != null
                                        && bangumi != null
                                        && (bangumi.optJSONArray("list") != null
                                                || bangumi.optInt("results", -1) == 0);
                        boolean tmdbOk =
                                tmdbEnabled
                                        && tmdbJson != null
                                        && tmdbJson.optJSONArray("results") != null;
                        complete = doubanBangumiOk || tmdbOk;
                    } catch (Exception ignored) {
                    }
                    final boolean all = complete;
                    a.ui.post(
                            () -> {
                                if (!valid()) return;
                                if (found.isEmpty()) {
                                    a.toast("未找到作品或服务暂不可用，请更换关键词重试");
                                    return;
                                }
                                JSONObject exact =
                                        all ? MobileSeriesScrape.exact(video, found) : null;
                                if (automatic && exact != null) {
                                    hydrate(exact, false);
                                    return;
                                }
                                if (exact != null) {
                                    found.remove(exact);
                                    found.add(0, exact);
                                }
                                String[] labels = new String[found.size()];
                                int selected = -1;
                                for (int i = 0; i < labels.length; i++) {
                                    JSONObject c = found.get(i);
                                    if (previous != null
                                            && previous.optString("provider")
                                                    .equals(c.optString("provider"))
                                            && previous.optString("id").equals(c.optString("id")))
                                        selected = i;
                                    labels[i] = (c == exact ? "精确匹配 · " : "") + label(c);
                                }
                                MobileBottomSheet.showPicker(
                                        a,
                                        "选择正确的作品",
                                        automatic ? "未自动绑定，请确认候选作品" : "可按年份、来源和类型核对",
                                        labels,
                                        selected,
                                        i -> hydrate(found.get(i), true));
                            });
                });
    }

    static String label(JSONObject c) {
        String provider = c.optString("provider");
        String source =
                "tmdb".equals(provider) ? "TMDB" : ("douban".equals(provider) ? "豆瓣" : "Bangumi");
        String kind =
                "movie".equals(c.optString("kind"))
                        ? "电影"
                        : "tv".equals(c.optString("kind")) ? "剧集" : "动画";
        return c.optString("title")
                + " · "
                + c.optString("year")
                + " · "
                + kind
                + " · "
                + source
                + (c.optInt("count") > 0 ? " · " + c.optInt("count") + "集" : "");
    }

    private static JSONObject fetch(String url, boolean douban) {
        Request.Builder request =
                new Request.Builder()
                        .url(url)
                        .header("User-Agent", douban ? Cms.USER_AGENT : "MarcoMovie/Android");
        if (douban) request.header("Referer", "https://m.douban.com/");
        try (Response response = HTTP.newCall(request.build()).execute()) {
            if (response.isSuccessful() && response.body() != null)
                return new JSONObject(Cms.read(response.body().byteStream(), 512 * 1024));
        } catch (Exception ignored) {
        }
        return null;
    }

    private static JSONArray doubanItems(JSONObject json) {
        if (json == null) return null;
        JSONObject subjects = json.optJSONObject("subjects");
        return subjects == null ? json.optJSONArray("items") : subjects.optJSONArray("items");
    }

    static void parseTmdb(MainActivity a, JSONObject json, List<JSONObject> out) throws Exception {
        JSONArray items = json == null ? null : json.optJSONArray("results");
        if (items == null) return;
        for (int i = 0; i < Math.min(items.length(), 10); i++) {
            JSONObject row = items.optJSONObject(i);
            if (row == null) continue;
            String mediaType = row.optString("media_type", "");
            if (!"tv".equals(mediaType) && !"movie".equals(mediaType)) continue;
            boolean tv = "tv".equals(mediaType);
            String title = row.optString(tv ? "name" : "title", "").trim();
            if (title.isEmpty())
                title = row.optString(tv ? "original_name" : "original_title", "").trim();
            String date = row.optString(tv ? "first_air_date" : "release_date", "");
            String year = date.length() >= 4 ? date.substring(0, 4) : "";
            String posterPath = row.optString("poster_path", "");
            String poster =
                    a != null
                            ? TmdbService.imageUrl(a, posterPath, "w500")
                            : (posterPath.isEmpty()
                                    ? ""
                                    : TmdbService.DEFAULT_IMAGE_BASE + "/w500" + posterPath);
            add(
                    out,
                    "tmdb",
                    String.valueOf(row.optInt("id", 0)),
                    mediaType,
                    title,
                    year,
                    poster,
                    row.optString("overview", ""),
                    0);
        }
    }

    static void parseDouban(JSONObject json, List<JSONObject> out) throws Exception {
        JSONArray items = doubanItems(json);
        if (items == null) return;
        for (int i = 0; i < Math.min(items.length(), 12); i++) {
            JSONObject row = items.optJSONObject(i);
            if (row == null) continue;
            JSONObject t = row.optJSONObject("target");
            if (t == null) t = row;
            String type = row.optString("target_type", t.optString("type"));
            if (!"tv".equals(type) && !"movie".equals(type)) continue;
            add(
                    out,
                    "douban",
                    t.optString("id"),
                    type,
                    t.optString("title"),
                    t.optString("year"),
                    t.optString("cover_url"),
                    "",
                    t.optInt("episodes_count"));
        }
    }

    static void parseBangumi(JSONObject json, List<JSONObject> out) throws Exception {
        JSONArray items = json == null ? null : json.optJSONArray("list");
        if (items == null) return;
        for (int i = 0; i < Math.min(items.length(), 8); i++) {
            JSONObject row = items.optJSONObject(i);
            if (row == null || row.optInt("type") != 2 || row.optBoolean("nsfw", false)) continue;
            String name = row.optString("name_cn").trim();
            JSONObject images = row.optJSONObject("images");
            String date = row.optString("air_date");
            int count = row.optInt("eps_count", row.optInt("eps"));
            add(
                    out,
                    "bangumi",
                    row.optString("id"),
                    count > 1 ? "tv" : "anime",
                    name.isEmpty() ? row.optString("name") : name,
                    date.length() >= 4 ? date.substring(0, 4) : "",
                    images == null ? "" : images.optString("large"),
                    row.optString("summary"),
                    count);
        }
    }

    private static void add(
            List<JSONObject> out,
            String provider,
            String id,
            String kind,
            String title,
            String year,
            String poster,
            String synopsis,
            int count)
            throws Exception {
        if (!id.matches("[1-9][0-9]{0,11}") || title.trim().isEmpty() || "null".equals(title))
            return;
        out.add(
                new JSONObject()
                        .put("provider", provider)
                        .put("id", id)
                        .put("kind", kind)
                        .put("title", title.trim())
                        .put("year", year)
                        .put("poster", poster)
                        .put("synopsis", synopsis)
                        .put("count", count));
    }

    static JSONObject episodeOverviews(JSONObject json) throws Exception {
        JSONArray items = json == null ? null : json.optJSONArray("data");
        JSONObject overviews = new JSONObject();
        if (items != null)
            for (int i = 0; i < Math.min(items.length(), 100); i++) {
                JSONObject row = items.optJSONObject(i);
                if (row == null || row.optInt("type", 0) != 0) continue;
                double n = row.optDouble("ep", row.optDouble("sort", 0));
                if (!(n > 0 && n <= 9999 && n == (int) n)) continue;
                String desc = Cms.optSafeString(row, "desc", "").trim();
                if (!desc.isEmpty()) overviews.put(String.valueOf((int) n), desc);
            }
        return overviews;
    }

    static JSONObject episodes(JSONObject json) throws Exception {
        JSONArray items = json == null ? null : json.optJSONArray("data");
        JSONObject titles = new JSONObject();
        if (items != null)
            for (int i = 0; i < Math.min(items.length(), 100); i++) {
                JSONObject row = items.optJSONObject(i);
                if (row == null || row.optInt("type", 0) != 0) continue;
                double n = row.optDouble("ep", row.optDouble("sort", 0));
                if (!(n > 0 && n <= 9999 && n == (int) n)) continue;
                String title = row.optString("name_cn").trim();
                if (title.isEmpty()) title = row.optString("name").trim();
                if (!title.isEmpty()) titles.put(String.valueOf((int) n), title);
            }
        return titles;
    }

    private void hydrate(JSONObject c, boolean manual) {
        if (!valid()) return;
        a.toast("正在获取作品资料…");
        a.worker.execute(
                () -> {
                    if (a == null || a.isFinishing() || a.privateMode) return;
                    try {
                        String id = c.optString("id");
                        String provider = c.optString("provider");
                        if ("tmdb".equals(provider)) {
                            int tmdbId = Integer.parseInt(id);
                            boolean isTv = !"movie".equals(c.optString("kind"));
                            String lang = a.mobilePrefs().getString(Prefs.TMDB_LANGUAGE, "zh-CN");
                            JSONObject detail = TmdbService.fetchDetailSync(a, tmdbId, isTv, lang);
                            if (detail != null) {
                                String overview = detail.optString("overview", "").trim();
                                if (overview.isEmpty() && !"en-US".equalsIgnoreCase(lang)) {
                                    JSONObject enDetail =
                                            TmdbService.fetchDetailSync(a, tmdbId, isTv, "en-US");
                                    if (enDetail != null) {
                                        overview = enDetail.optString("overview", "").trim();
                                    }
                                }
                                if (!overview.isEmpty()) c.put("synopsis", overview);
                                String posterUrl =
                                        TmdbService.imageUrl(
                                                a, detail.optString("poster_path", ""), "w500");
                                if (!posterUrl.isEmpty()) c.put("poster", posterUrl);
                                String backdropUrl =
                                        TmdbService.imageUrl(
                                                a, detail.optString("backdrop_path", ""), "w780");
                                if (!backdropUrl.isEmpty()) c.put("backdrop", backdropUrl);
                                if (isTv) {
                                    int count = detail.optInt("number_of_episodes", 0);
                                    if (count > 0) c.put("count", count);
                                }
                            }
                            if (isTv) {
                                SeasonParser.SeasonMeta sMeta =
                                        SeasonParser.parseSeasonMeta(
                                                video != null && video.title != null
                                                        ? video.title
                                                        : c.optString("title"));
                                int targetSeason = Math.max(1, sMeta.seasonNumber);
                                c.put("season", targetSeason);
                                java.util.Map<Integer, TmdbService.EpisodeStill> epMap =
                                        TmdbService.fetchSeasonEpisodesSync(
                                                a, tmdbId, targetSeason, lang);
                                JSONObject titles = new JSONObject();
                                JSONObject overviews = new JSONObject();
                                JSONObject stills = new JSONObject();
                                for (java.util.Map.Entry<Integer, TmdbService.EpisodeStill> entry :
                                        epMap.entrySet()) {
                                    TmdbService.EpisodeStill ep = entry.getValue();
                                    if (ep == null) continue;
                                    String k = String.valueOf(entry.getKey());
                                    if (ep.name != null && !ep.name.trim().isEmpty()) {
                                        titles.put(k, ep.name.trim());
                                    }
                                    if (ep.overview != null && !ep.overview.trim().isEmpty()) {
                                        overviews.put(k, ep.overview.trim());
                                    }
                                    if (ep.stillUrl != null && !ep.stillUrl.trim().isEmpty()) {
                                        stills.put(k, ep.stillUrl.trim());
                                    }
                                }
                                if (titles.length() > 0) c.put("episodes", titles);
                                if (overviews.length() > 0) c.put("episodeOverviews", overviews);
                                if (stills.length() > 0) c.put("episodeStills", stills);
                            }
                        } else if ("douban".equals(provider)) {
                            JSONObject detail =
                                    fetch(
                                            "https://m.douban.com/rexxar/api/v2/"
                                                    + c.optString("kind")
                                                    + "/"
                                                    + id,
                                            true);
                            if (detail != null) {
                                if (!id.equals(detail.optString("id", id))
                                        || (!manual
                                                && !c.optString("year")
                                                        .equals(
                                                                detail.optString(
                                                                        "year",
                                                                        c.optString("year"))))) {
                                    a.ui.post(
                                            () -> {
                                                if (valid()) a.toast("作品资料不一致，未绑定");
                                            });
                                    return;
                                }
                                c.put("synopsis", detail.optString("intro"));
                                JSONObject pic = detail.optJSONObject("pic");
                                if (pic != null)
                                    c.put("poster", pic.optString("large", c.optString("poster")));
                            }
                            if (!"movie".equals(c.optString("kind"))) {
                                SeasonParser.SeasonMeta dMeta =
                                        SeasonParser.parseSeasonMeta(
                                                video != null && video.title != null
                                                        ? video.title
                                                        : c.optString("title"));
                                int dSeason = Math.max(1, dMeta.seasonNumber);
                                c.put("season", dSeason);
                                java.util.Map<Integer, TmdbService.EpisodeStill> epMap =
                                        fetchKeylessEpisodesSync(
                                                a,
                                                c.optString(
                                                        "title", video != null ? video.title : ""),
                                                c.optString("year", ""),
                                                dSeason);
                                if (!epMap.isEmpty()) {
                                    JSONObject titles = new JSONObject();
                                    JSONObject overviews = new JSONObject();
                                    JSONObject stills = new JSONObject();
                                    for (java.util.Map.Entry<Integer, TmdbService.EpisodeStill> e :
                                            epMap.entrySet()) {
                                        TmdbService.EpisodeStill es = e.getValue();
                                        if (es == null) continue;
                                        String k = String.valueOf(e.getKey());
                                        if (es.name != null && !es.name.isEmpty())
                                            titles.put(k, es.name);
                                        if (es.overview != null && !es.overview.isEmpty())
                                            overviews.put(k, es.overview);
                                        if (es.stillUrl != null && !es.stillUrl.isEmpty())
                                            stills.put(k, es.stillUrl);
                                    }
                                    if (titles.length() > 0) c.put("episodes", titles);
                                    if (overviews.length() > 0)
                                        c.put("episodeOverviews", overviews);
                                    if (stills.length() > 0) c.put("episodeStills", stills);
                                }
                            }
                        } else {
                            java.util.Map<Integer, TmdbService.EpisodeStill> bgmEps =
                                    fetchAllBangumiEpisodesSync(id);
                            JSONObject titles = new JSONObject();
                            JSONObject overviews = new JSONObject();
                            for (java.util.Map.Entry<Integer, TmdbService.EpisodeStill> e :
                                    bgmEps.entrySet()) {
                                TmdbService.EpisodeStill es = e.getValue();
                                if (es == null) continue;
                                String k = String.valueOf(e.getKey());
                                if (es.name != null && !es.name.isEmpty()) titles.put(k, es.name);
                                if (es.overview != null && !es.overview.isEmpty())
                                    overviews.put(k, es.overview);
                            }
                            if (titles.length() > 0) c.put("episodes", titles);
                            if (overviews.length() > 0) c.put("episodeOverviews", overviews);
                        }
                        String posterVal = c.optString("poster");
                        if (!posterVal.startsWith("https://") && !posterVal.startsWith("http://")) {
                            c.remove("poster");
                        }
                    } catch (Exception ignored) {
                        a.ui.post(
                                () -> {
                                    if (valid()) a.toast("获取作品资料失败，未修改");
                                });
                        return;
                    }
                    a.ui.post(
                            () -> {
                                if (!valid()) return;
                                if (!manual) {
                                    commit(c, false);
                                    return;
                                }
                                String synopsis = c.optString("synopsis");
                                new AppDialog.Builder(a)
                                        .setTitle(label(c))
                                        .setMessage(
                                                (synopsis.length() > 150
                                                                ? synopsis.substring(0, 150) + "…"
                                                                : synopsis)
                                                        + (previous == null
                                                                ? "\n绑定后可随时恢复原始资料。"
                                                                : "\n将替换已有绑定及分集校正。"))
                                        .setPositiveButton("确认绑定", (d, w) -> commit(c, true))
                                        .setNegativeButton("取消", null)
                                        .show();
                            });
                });
    }

    private void commit(JSONObject binding, boolean replace) {
        if (!valid()) return;
        if (!MobileSeriesScrape.save(a, key, binding, replace)) {
            a.toast("已有绑定，未自动更改");
            return;
        }
        latest++;
        a.toast(binding == null ? "已恢复片源资料" : "已绑定 · " + binding.optString("title"));
        update.run();
    }

    // ---- Automatic Keyless Episode Subtitle & Synopsis Scraper (Bangumi + TVMaze) ----
    private static final java.util.concurrent.ConcurrentHashMap<
                    String, java.util.Map<Integer, TmdbService.EpisodeStill>>
            AUTO_EPISODE_MEM_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long AUTO_EPISODE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;

    private static String fetchRawText(String url, boolean douban) {
        RequestScope scope = RequestScope.current();
        if (scope != null && scope.cancelled) return null;
        Request.Builder request =
                new Request.Builder()
                        .url(url)
                        .header("User-Agent", douban ? Cms.USER_AGENT : "MarcoMovie/Android");
        if (douban) request.header("Referer", "https://m.douban.com/");
        okhttp3.Call call = HTTP.newCall(request.build());
        final Runnable cancelHook = call::cancel;
        if (scope != null) RequestScope.onCancel(cancelHook);
        try (Response response = call.execute()) {
            if (response.isSuccessful() && response.body() != null) {
                return Cms.read(response.body().byteStream(), 1024 * 1024);
            }
        } catch (Exception ignored) {
        } finally {
            if (scope != null) RequestScope.offCancel(cancelHook);
        }
        return null;
    }

    static java.util.Map<Integer, TmdbService.EpisodeStill> fetchAllBangumiEpisodesSync(
            String subjectId) {
        java.util.Map<Integer, TmdbService.EpisodeStill> out = new java.util.LinkedHashMap<>();
        if (subjectId == null || subjectId.trim().isEmpty()) return out;
        String cleanId = subjectId.trim();
        for (int offset = 0; offset < 400; offset += 100) {
            String raw =
                    fetchRawText(
                            "https://api.bgm.tv/v0/episodes?subject_id="
                                    + cleanId
                                    + "&type=0&limit=100&offset="
                                    + offset,
                            false);
            if (raw == null || raw.trim().isEmpty()) break;
            try {
                JSONObject json = new JSONObject(raw);
                JSONArray items = json.optJSONArray("data");
                if (items == null || items.length() == 0) break;
                for (int i = 0; i < items.length(); i++) {
                    JSONObject row = items.optJSONObject(i);
                    if (row == null || row.optInt("type", 0) != 0) continue;
                    double epVal = row.optDouble("ep", 0);
                    double sortVal = row.optDouble("sort", 0);
                    double n = (epVal > 0 && !Double.isNaN(epVal)) ? epVal : sortVal;
                    if (!(n > 0 && n <= 9999 && n == (int) n)) continue;
                    int epNum = (int) n;
                    String name = Cms.optSafeString(row, "name_cn", "").trim();
                    if (name.isEmpty()) name = Cms.optSafeString(row, "name", "").trim();
                    String desc = Cms.optSafeString(row, "desc", "").trim();
                    String airDate = Cms.optSafeString(row, "airdate", "").trim();
                    int runtimeMin = parseDurationMinutes(Cms.optSafeString(row, "duration", ""));
                    if (!name.isEmpty() || !desc.isEmpty()) {
                        out.put(
                                epNum,
                                new TmdbService.EpisodeStill(
                                        epNum, name, desc, "", airDate, runtimeMin));
                    }
                }
                if (items.length() < 100) break;
            } catch (Exception ignored) {
                break;
            }
        }
        return out;
    }

    private static int parseDurationMinutes(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0;
        String t = raw.trim();
        try {
            if (t.contains(":")) {
                String[] parts = t.split(":");
                if (parts.length == 3) {
                    return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
                }
                if (parts.length == 2) {
                    return Integer.parseInt(parts[0]);
                }
            }
            String digits = t.replaceAll("[^0-9]", "");
            if (!digits.isEmpty()) {
                int v = Integer.parseInt(digits);
                return v > 0 && v < 600 ? v : 0;
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    private static String normalizeScrapeMatchKey(String s) {
        if (s == null) return "";
        return s.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/]+", "");
    }

    private static boolean hasSequelOrSpinoffMarker(String rem) {
        if (rem == null || rem.isEmpty()) return false;
        if (Character.isDigit(rem.charAt(0))) return true;
        String low = rem.toLowerCase(Locale.ROOT);
        String[] markers = {
            "第",
            "季",
            "部",
            "续",
            "剧场版",
            "电影版",
            "番外",
            "特别篇",
            "总集篇",
            "前篇",
            "后篇",
            "完结篇",
            "season",
            "part",
            "ova",
            "oad",
            "special",
            "movie",
            "film",
            "sp",
            "ii",
            "iii",
            "iv",
            "returns",
            "reloaded"
        };
        for (String m : markers) {
            if (low.contains(m)) return true;
        }
        for (int i = 0; i < low.length(); i++) {
            if (Character.isDigit(low.charAt(i))) return true;
        }
        return false;
    }

    static boolean titleMatchesForAutoScrape(String queryTitle, String candidateTitle) {
        String q = normalizeScrapeMatchKey(queryTitle);
        String c = normalizeScrapeMatchKey(candidateTitle);
        if (q.isEmpty() || c.isEmpty()) return false;
        if (q.equals(c)) return true;
        if (Math.min(q.length(), c.length()) < 3) return false;
        if (c.startsWith(q) || q.startsWith(c)) {
            String rem =
                    c.length() > q.length() ? c.substring(q.length()) : q.substring(c.length());
            if (hasSequelOrSpinoffMarker(rem)) return false;
            int diff = rem.length();
            return diff <= Math.max(4, Math.min(q.length(), c.length()) / 2);
        }
        return false;
    }

    static java.util.Map<Integer, TmdbService.EpisodeStill> parseTvMazeEpisodesJson(
            String rawArray, int targetSeason) {
        java.util.Map<Integer, TmdbService.EpisodeStill> out = new java.util.LinkedHashMap<>();
        if (rawArray == null || !rawArray.trim().startsWith("[")) return out;
        try {
            JSONArray arr = new JSONArray(rawArray);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject row = arr.optJSONObject(i);
                if (row == null) continue;
                int s = row.optInt("season", 1);
                if (s != targetSeason) continue;
                int num = row.optInt("number", 0);
                if (num <= 0 || num > 9999) continue;
                String name = Cms.optSafeString(row, "name", "").trim();
                String summary = stripHtmlTags(Cms.optSafeString(row, "summary", ""));
                String airDate = Cms.optSafeString(row, "airdate", "").trim();
                int runtime = row.optInt("runtime", 0);
                JSONObject img = row.optJSONObject("image");
                String still = img != null ? Cms.optSafeString(img, "medium", "").trim() : "";
                if (!still.startsWith("https://") && !still.startsWith("http://")) still = "";
                if (name.isEmpty() && summary.isEmpty() && still.isEmpty()) continue;
                out.put(
                        num,
                        new TmdbService.EpisodeStill(num, name, summary, still, airDate, runtime));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static String stripHtmlTags(String html) {
        if (html == null || html.isEmpty()) return "";
        try {
            return org.jsoup.Jsoup.parse(html)
                    .text()
                    .replace('\u00A0', ' ')
                    .replaceAll("\\s+", " ")
                    .trim();
        } catch (Throwable ignored) {
            return html.replaceAll("<[^>]+>", " ")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\"")
                    .replace("&#39;", "'")
                    .replace("&nbsp;", " ")
                    .replaceAll("\\s+", " ")
                    .trim();
        }
    }

    private static java.io.File autoEpisodeCacheFile(MainActivity a, String cacheKey) {
        if (a == null || a.privateMode || a.getCacheDir() == null) return null;
        java.io.File dir = new java.io.File(a.getCacheDir(), "episode_auto_scrape_v1");
        if (!dir.exists()) dir.mkdirs();
        return new java.io.File(dir, NetdiskCookieSync.sha256(cacheKey) + ".json");
    }

    private static java.util.Map<Integer, TmdbService.EpisodeStill> readAutoEpisodeDiskCache(
            MainActivity a, String cacheKey) {
        java.io.File f = autoEpisodeCacheFile(a, cacheKey);
        if (f == null || !f.isFile()) return null;
        if (System.currentTimeMillis() - f.lastModified() > AUTO_EPISODE_CACHE_TTL_MS) return null;
        try {
            String raw = Cms.read(new java.io.FileInputStream(f), 512 * 1024);
            JSONObject obj = new JSONObject(raw);
            java.util.Map<Integer, TmdbService.EpisodeStill> out = new java.util.LinkedHashMap<>();
            java.util.Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject row = obj.optJSONObject(k);
                if (row == null) continue;
                int num = Integer.parseInt(k);
                out.put(
                        num,
                        new TmdbService.EpisodeStill(
                                num,
                                row.optString("n", ""),
                                row.optString("o", ""),
                                row.optString("s", ""),
                                row.optString("d", ""),
                                row.optInt("r", 0)));
            }
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void writeAutoEpisodeDiskCache(
            MainActivity a, String cacheKey, java.util.Map<Integer, TmdbService.EpisodeStill> map) {
        java.io.File f = autoEpisodeCacheFile(a, cacheKey);
        if (f == null || map == null) return;
        try {
            JSONObject obj = new JSONObject();
            for (java.util.Map.Entry<Integer, TmdbService.EpisodeStill> e : map.entrySet()) {
                TmdbService.EpisodeStill es = e.getValue();
                if (es == null) continue;
                JSONObject row = new JSONObject();
                if (es.name != null && !es.name.isEmpty()) row.put("n", es.name);
                if (es.overview != null && !es.overview.isEmpty()) row.put("o", es.overview);
                if (es.stillUrl != null && !es.stillUrl.isEmpty()) row.put("s", es.stillUrl);
                if (es.airDate != null && !es.airDate.isEmpty()) row.put("d", es.airDate);
                if (es.runtimeMinutes > 0) row.put("r", es.runtimeMinutes);
                obj.put(String.valueOf(e.getKey()), row);
            }
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f)) {
                fos.write(obj.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    static java.util.Map<Integer, TmdbService.EpisodeStill> fetchKeylessEpisodesSync(
            MainActivity a, String rawTitle, String year, int targetSeason) {
        java.util.Map<Integer, TmdbService.EpisodeStill> empty = Collections.emptyMap();
        if (a != null && a.privateMode) return empty;
        if (rawTitle == null || rawTitle.trim().isEmpty()) return empty;
        String cleanTitle = EpisodeNameCleaner.cleanSearchTitle(rawTitle);
        String stripped = SeasonParser.stripSeriesEditionSuffix(cleanTitle);
        if (!stripped.isEmpty()) cleanTitle = stripped;
        if (cleanTitle.isEmpty()) return empty;
        int season = Math.max(1, targetSeason);
        String cacheKey =
                cleanTitle.toLowerCase(Locale.ROOT)
                        + "|"
                        + (year == null ? "" : year)
                        + "|s"
                        + season;

        java.util.Map<Integer, TmdbService.EpisodeStill> memHit =
                AUTO_EPISODE_MEM_CACHE.get(cacheKey);
        if (memHit != null) return memHit;
        java.util.Map<Integer, TmdbService.EpisodeStill> diskHit =
                readAutoEpisodeDiskCache(a, cacheKey);
        if (diskHit != null) {
            AUTO_EPISODE_MEM_CACHE.put(cacheKey, diskHit);
            return diskHit;
        }

        java.util.Map<Integer, TmdbService.EpisodeStill> result = new java.util.LinkedHashMap<>();
        try {
            String encoded = URLEncoder.encode(cleanTitle, "UTF-8");
            // 1. Bangumi (strong Chinese anime / C-drama / J-drama episode titles & synopses)
            String bgmSearchRaw =
                    fetchRawText(
                            "https://api.bgm.tv/search/subject/"
                                    + encoded
                                    + "?responseGroup=large&max_results=8",
                            false);
            if (bgmSearchRaw != null && bgmSearchRaw.trim().startsWith("{")) {
                JSONObject bgmSearch = new JSONObject(bgmSearchRaw);
                JSONArray list = bgmSearch.optJSONArray("list");
                if (list != null) {
                    String bestId = "";
                    for (int i = 0; i < Math.min(list.length(), 8); i++) {
                        JSONObject item = list.optJSONObject(i);
                        if (item == null) continue;
                        int type = item.optInt("type", 0);
                        // 2=Anime, 6=Real/TV drama
                        if (type != 2 && type != 6) continue;
                        if (item.optBoolean("nsfw", false)) continue;
                        int epsCount = item.optInt("eps_count", item.optInt("eps", -1));
                        if (epsCount == 1) continue;
                        String nCn = Cms.optSafeString(item, "name_cn", "").trim();
                        String nRaw = Cms.optSafeString(item, "name", "").trim();
                        String air = Cms.optSafeString(item, "air_date", "").trim();
                        String itemYear = air.length() >= 4 ? air.substring(0, 4) : "";
                        boolean yearOk =
                                year == null
                                        || year.isEmpty()
                                        || itemYear.isEmpty()
                                        || year.equals(itemYear);
                        SeasonParser.SeasonMeta cnMeta = SeasonParser.parseSeasonMeta(nCn);
                        SeasonParser.SeasonMeta rawMeta = SeasonParser.parseSeasonMeta(nRaw);
                        int candSeason =
                                cnMeta.seasonNumber > 1
                                        ? cnMeta.seasonNumber
                                        : (rawMeta.seasonNumber > 1 ? rawMeta.seasonNumber : 1);
                        boolean seasonOk = candSeason == season;
                        String cnBase =
                                !cnMeta.baseTitle.isEmpty()
                                        ? SeasonParser.stripSeriesEditionSuffix(cnMeta.baseTitle)
                                        : nCn;
                        String rawBase =
                                !rawMeta.baseTitle.isEmpty()
                                        ? SeasonParser.stripSeriesEditionSuffix(rawMeta.baseTitle)
                                        : nRaw;
                        if (yearOk
                                && seasonOk
                                && (titleMatchesForAutoScrape(cleanTitle, cnBase)
                                        || titleMatchesForAutoScrape(cleanTitle, rawBase))) {
                            bestId = String.valueOf(item.optInt("id", 0));
                            break;
                        }
                    }
                    if (!bestId.isEmpty() && !"0".equals(bestId)) {
                        result = fetchAllBangumiEpisodesSync(bestId);
                    }
                }
            }

            // 2. TVMaze zero-key fallback (international / English / multi-season TV shows)
            if (result.isEmpty()) {
                String tvmRaw =
                        fetchRawText("https://api.tvmaze.com/search/shows?q=" + encoded, false);
                if (tvmRaw != null && tvmRaw.trim().startsWith("[")) {
                    JSONArray arr = new JSONArray(tvmRaw);
                    int bestShowId = 0;
                    for (int i = 0; i < Math.min(arr.length(), 6); i++) {
                        JSONObject wrap = arr.optJSONObject(i);
                        JSONObject show = wrap != null ? wrap.optJSONObject("show") : null;
                        if (show == null) continue;
                        String showName = Cms.optSafeString(show, "name", "").trim();
                        String premiered = Cms.optSafeString(show, "premiered", "").trim();
                        String showYear = premiered.length() >= 4 ? premiered.substring(0, 4) : "";
                        boolean yearOk =
                                year == null
                                        || year.isEmpty()
                                        || showYear.isEmpty()
                                        || year.equals(showYear);
                        if (yearOk && titleMatchesForAutoScrape(cleanTitle, showName)) {
                            bestShowId = show.optInt("id", 0);
                            break;
                        }
                    }
                    if (bestShowId > 0) {
                        String epsRaw =
                                fetchRawText(
                                        "https://api.tvmaze.com/shows/" + bestShowId + "/episodes",
                                        false);
                        result = parseTvMazeEpisodesJson(epsRaw, season);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (AUTO_EPISODE_MEM_CACHE.size() > 128) AUTO_EPISODE_MEM_CACHE.clear();
        AUTO_EPISODE_MEM_CACHE.put(cacheKey, result);
        if (!result.isEmpty()) {
            writeAutoEpisodeDiskCache(a, cacheKey, result);
        }
        return result;
    }

    static void autoScrapeEpisodesKeylessAsync(
            final MainActivity a,
            final Cms.Video video,
            final TmdbService.Callback<java.util.Map<Integer, TmdbService.EpisodeStill>> callback) {
        if (a == null || a.isFinishing() || a.privateMode || video == null || callback == null) {
            return;
        }
        final TmdbService.SmartDetailQuery smart = TmdbService.buildSmartDetailQuery(video);
        if (smart == null || "movie".equals(smart.preferredType)) return;
        final int ticket = a.generation;
        final TvSearchContext scope = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        a.submitPage(
                () -> {
                    java.util.Map<Integer, TmdbService.EpisodeStill> eps =
                            fetchKeylessEpisodesSync(a, smart.title, smart.year, smart.season);
                    if (eps.isEmpty() && !smart.fallbackTitle.isEmpty()) {
                        eps =
                                fetchKeylessEpisodesSync(
                                        a, smart.fallbackTitle, smart.year, smart.season);
                    }
                    final java.util.Map<Integer, TmdbService.EpisodeStill> finalEps = eps;
                    a.ui.post(
                            () -> {
                                if (a.isFinishing()
                                        || ticket != a.generation
                                        || !scope.matchesSession(a.config, a.privateMode)) {
                                    return;
                                }
                                callback.onResult(finalEps);
                            });
                });
    }
}
