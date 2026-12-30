package com.cloud.movie;

import com.cloud.movie.DanmuProvider.CancelledException;
import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.Candidate;
import com.cloud.movie.DanmuProvider.DanmuItem;
import com.cloud.movie.DanmuProvider.EpisodeSession;
import com.cloud.movie.DanmuProvider.MatchQuery;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pure JVM integration checks. No Android runtime, external accounts, media files or network. */
public final class MobileDanmuProviderChecks {
    private static int assertions;
    private static final String TITLE = "星海实验室";
    private static final MatchQuery FIRST = new MatchQuery(TITLE, "第一集", 91, 240);
    private static final MatchQuery SECOND = new MatchQuery(TITLE, "第2集", 92, 240);
    private static final int PER_WINDOW = 150;
    private static final int WINDOWS = 8;
    private static final JSONObject[] PARTS = new JSONObject[WINDOWS];
    private static final JSONObject WHOLE;

    // Exactly the same objects feed each 30-second slice and the complete episode in reverse order.
    static {
        JSONArray all = new JSONArray();
        for (int w = WINDOWS - 1; w >= 0; w--) {
            JSONArray rows = new JSONArray();
            for (int j = PER_WINDOW - 1; j >= 0; j--) {
                int n = w * PER_WINDOW + j;
                JSONObject row =
                        json(
                                "time",
                                n / 5.0,
                                "text",
                                "合成弹幕" + n,
                                "mode",
                                n % 3,
                                "color",
                                n % 2 == 0 ? "#abcdef" : 0x124578);
                all.put(row);
                rows.put(row);
            }
            PARTS[w] = json("success", true, "comments", rows);
        }
        WHOLE = json("success", true, "comments", all);
    }

    private static JSONObject json(Object... pairs) {
        JSONObject result = new JSONObject();
        for (int n = 0; n < pairs.length; n += 2) result.put((String) pairs[n], pairs[n + 1]);
        return result;
    }

    private static JSONObject show(String source, int id) {
        return json(
                "animeTitle", TITLE, "source", source, "animeId", id, "startDate", "2026-04-08");
    }

    private static final class Fixture implements MobileDanmuProvider.Engine {
        final MobileDanmuProvider provider = new MobileDanmuProvider(this);
        final JSONArray shows = new JSONArray().put(show("qq", 1)).put(show("youku", 2));
        int searches, details, windows, full;
        long firstStart = -1;
        String lastUrl = "";
        String cancelAt = "";
        boolean failFirstDetail, ambiguousEpisode, cancelMidList;
        boolean repeatRow, sharedUrl, mirror, firstSeason;
        JSONObject fullResponse = WHOLE;
        JSONObject firstWindow = PARTS[0];
        JSONObject segment;
        boolean failWindow;
        java.util.concurrent.CountDownLatch entered, resume;

        @Override
        public JSONObject search(
                JSONObject args,
                long timeout,
                CancellationToken token,
                MobileDanmuProvider.Progress progress)
                throws IOException {
            if (args.optBoolean("ctSupplement"))
                return json("success", true, "animes", new JSONArray());
            if (progress != null)
                progress.group(json("success", true, "animes", new JSONArray().put(show("qq", 1))));
            return call("search", args, timeout, token);
        }

        @Override
        public boolean supportsWindow(String url) {
            return url.startsWith("https://qq.invalid/");
        }

        private JSONObject episode(String source, int number) {
            return json(
                    "episodeTitle",
                    "【" + source + "】 第" + number + "集",
                    "url",
                    "https://" + source + ".invalid/" + number);
        }

        @Override
        public synchronized JSONObject call(
                String method, JSONObject args, long timeout, CancellationToken token)
                throws IOException {
            token.throwIfCancelled();
            if (timeout <= 0) throw new AssertionError("Missing deadline");
            JSONObject result;
            switch (method) {
                case "search":
                    searches++;
                    if (!TITLE.equals(args.getString("keyword"))) throw new AssertionError(args);
                    result = json("success", true, "animes", shows);
                    break;
                case "detail":
                    details++;
                    int id = args.getInt("animeId");
                    if (failFirstDetail && id == 1)
                        throw new IOException("simulated detail failure");
                    String source = id == 1 || mirror ? "qq" : "youku";
                    JSONArray episodes =
                            new JSONArray() {
                                @Override
                                public JSONObject optJSONObject(int index) {
                                    if (cancelMidList && index == 1) token.cancel();
                                    return super.optJSONObject(index);
                                }
                            };
                    JSONObject one = episode(source, 1);
                    if (firstSeason) one.put("episodeTitle", "S01E01");
                    if (sharedUrl) one.put("url", "https://" + source + ".invalid/2");
                    episodes.put(episode(source, 2)).put(one);
                    if (repeatRow) episodes.put(new JSONObject(one.toString()));
                    if (ambiguousEpisode)
                        episodes.put(episode(source, 1).put("url", "https://qq.invalid/extra"));
                    result =
                            json(
                                    "success",
                                    true,
                                    "bangumi",
                                    json("animeTitle", TITLE, "episodes", episodes));
                    break;
                case "comments":
                    full++;
                    lastUrl = args.getString("url");
                    if (supportsWindow(lastUrl)) throw new AssertionError("Whole-episode fallback");
                    result = fullResponse;
                    break;
                case "window":
                    windows++;
                    lastUrl = args.getString("url");
                    int start = args.getInt("startMs");
                    if (!supportsWindow(lastUrl)
                            || start % 30000 != 0
                            || args.getLong("endMs") != start + 30000L)
                        throw new AssertionError(args);
                    if (firstStart < 0) firstStart = start;
                    if (failWindow)
                        throw new DanmuProvider.HttpStatusException(429, "fixture", 60000);
                    if (entered != null) {
                        entered.countDown();
                        try {
                            if (!resume.await(3, java.util.concurrent.TimeUnit.SECONDS))
                                throw new AssertionError();
                        } catch (InterruptedException cancelled) {
                            throw new IOException(cancelled);
                        }
                    }
                    result =
                            segment != null
                                    ? segment
                                    : start == 0 ? firstWindow : PARTS[start / 30000];
                    break;
                default:
                    throw new AssertionError("Unexpected Engine method " + method);
            }
            // A late successful reply must be dropped when the caller left while waiting.
            if (cancelAt.equals(method)) {
                cancelAt = "";
                token.cancel();
            }
            return result;
        }

        List<Candidate> matches(MatchQuery q) throws IOException {
            return provider.match(q, 2026, false, new CancellationToken());
        }

        int calls() {
            return searches + details + windows + full;
        }

        String counts() {
            return searches + "/" + details + "/" + windows + "/" + full;
        }
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        ++assertions;
        System.out.println("PASS: " + what);
    }

    private interface Action {
        void run() throws IOException;
    }

    private static void cancelled(Action action, String what) throws IOException {
        try {
            action.run();
            throw new AssertionError(what);
        } catch (CancelledException expected) {
            check(true, what);
        }
    }

    private static void currentWindowBeforePrefetch() throws Exception {
        Fixture f = new Fixture();
        String ref = f.matches(FIRST).get(0).boundEpisodeId;
        try (DanmuSegmentCache cache = new DanmuSegmentCache(f.provider, 0)) {
            cache.bindSession(ref);
            check(cache.awaitIdle(3000), "Cold session ready before resuming playback");
            // A late resume is already past the 60% threshold. Do not queue two
            // contenders on the built-in provider's single reader for this episode.
            cache.onPlaybackTick(139000, true);
            check(
                    cache.awaitIdle(3000)
                            && f.windows == 1
                            && f.firstStart == 120000
                            && cache.isWindowCached(4)
                            && !cache.isWindowCached(5),
                    "Current segment owns the reader on a cold resume");
            cache.onPlaybackTick(139040, false);
            check(cache.awaitIdle(3000) && f.windows == 1, "Pause suppresses deferred lookahead");
            cache.onPlaybackTick(139080, true);
            check(
                    cache.awaitIdle(3000) && f.windows == 2 && cache.isWindowCached(5),
                    "First playing frame after the current segment starts lookahead");
            cache.onSeekInitiated();
            cache.onSeekSettled(19000);
            cache.onPlaybackTick(19000, true);
            check(
                    cache.awaitIdle(3000) && cache.isWindowCached(0),
                    "Seek into a cold late segment always loads the target");
            cache.onPlaybackTick(19040, true);
            check(
                    cache.awaitIdle(3000) && cache.isWindowCached(1) && f.windows == 4,
                    "Seek still prefetches the following segment exactly once");
        }
    }

    private static void matchAndResume() throws Exception {
        Fixture f = new Fixture();
        List<Candidate> choices = f.matches(FIRST);
        check(
                choices.size() == 2
                        && choices.get(0).sourceOrigin.equals("builtin:qq")
                        && choices.get(1).sourceOrigin.equals("builtin:youku")
                        && f.counts().equals("1/2/0/0"),
                "One search returns distinct platform candidates without fetching comments");
        String first = choices.get(0).boundEpisodeId;
        check(
                first.startsWith("builtin:")
                        && !first.contains("https:")
                        && !first.equals(choices.get(1).boundEpisodeId),
                "References are opaque and platform scoped");
        try (DanmuSegmentCache cache = new DanmuSegmentCache(f.provider)) {
            cache.bindSession(first);
            cache.onPlaybackTick(123000, false);
            check(
                    cache.awaitIdle(3000)
                            && f.firstStart == 120000
                            && f.windows == 1
                            && cache.isWindowCached(4)
                            && !cache.isWindowCached(0)
                            && f.lastUrl.equals("https://qq.invalid/1"),
                    "Resume goes straight to [120s,150s), independent of playlist position");
            cache.onPlaybackTick(139000, true);
            check(
                    cache.awaitIdle(3000) && f.windows == 2 && cache.isWindowCached(5),
                    "Playing past the prefetch threshold loads only the next window");
            String second = f.matches(SECOND).get(0).boundEpisodeId;
            cache.bindSession(second);
            cache.onPlaybackTick(123000, false);
            check(
                    cache.awaitIdle(3000)
                            && !second.equals(first)
                            && f.counts().equals("1/2/3/0")
                            && f.lastUrl.equals("https://qq.invalid/2"),
                    "Episode change reuses the catalog but loads the new episode's window");
            cache.bindSession(first);
            cache.onPlaybackTick(123000, false);
            check(
                    cache.awaitIdle(3000) && f.windows == 3 && cache.isWindowCached(4),
                    "Switching back uses a warm session and window");
        }
    }

    private static void manualAndConservativeMatch() throws IOException {
        CancellationToken t = new CancellationToken();
        Fixture f = new Fixture();
        List<Candidate> programs = f.provider.programs(TITLE, t);
        Candidate selected = programs.get(1);
        List<Candidate> episodes =
                f.provider.listEpisodes(selected.sourceOrigin, selected.animeId, t);
        String ref = episodes.get(0).boundEpisodeId;
        check(
                f.provider.saved(TITLE, ref, t).boundEpisodeId.equals(ref) && f.calls() == 2,
                "Manual selection resolves immediately from the session");
        Fixture fresh = new Fixture();
        try {
            fresh.provider.openSession(ref, t);
            throw new AssertionError("Another provider reused the URL map");
        } catch (IOException expected) {
            check(fresh.calls() == 0, "Another account has no cached URL, session or comments");
        }
        Candidate saved = fresh.provider.saved(TITLE, ref, t);
        check(
                saved != null
                        && saved.boundEpisodeId.equals(ref)
                        && saved.episodeTitle.contains("第2集")
                        && fresh.counts().equals("1/2/0/0"),
                "Cold manual restore requires a matching reference in the new catalog");
        check(
                fresh.provider.saved(TITLE, "builtin:absent", t) == null && fresh.calls() == 3,
                "Missing saved reference never falls back to the first episode");
        check(
                f.matches(new MatchQuery(TITLE, "第1集 预告", 1, 240)).isEmpty()
                        && f.matches(new MatchQuery(TITLE, "未编号", 1, 240)).isEmpty()
                        && f.provider.match(FIRST, 2025, false, t).isEmpty(),
                "Preview, unnumbered label and wrong release year cannot auto-bind");
        Fixture partialCatalog = new Fixture();
        int before = partialCatalog.provider.programs(TITLE, t).size();
        partialCatalog.shows.put(show("360", 5));
        check(
                partialCatalog.provider.programs(TITLE, t).size() == before
                        && partialCatalog.calls() == 1,
                "Opening the picker reuses the current catalogue");
        check(
                partialCatalog.provider.programs(TITLE, t, true).size() == before + 1
                        && partialCatalog.provider.programs(TITLE, t).size() == before + 1
                        && partialCatalog.calls() == 2,
                "An explicit mobile search replaces an incomplete catalogue without waiting five minutes");
        Fixture release = new Fixture();
        release.shows.put(0, show("qq", 1).put("startDate", " ").put("year", "2025"));
        release.shows.put(1, show("youku", 2).put("startDate", "N/A").put("year", 2026));
        List<Candidate> dated = release.matches(FIRST);
        check(
                dated.size() == 1
                        && dated.get(0).sourceOrigin.equals("builtin:youku")
                        && release.details == 1,
                "Blank or unknown start date cannot hide an explicit conflicting release year");
        Fixture wide = new Fixture();
        wide.shows.put(0, show("qq", 1).put("startDate", "２０２５年"));
        wide.shows.put(1, show("youku", 2).put("startDate", "　2025-03-01").put("year", 2026));
        check(
                wide.matches(FIRST).isEmpty() && wide.details == 0,
                "Full-width date and leading ideographic space preserve year rejection before detail");
        Fixture exactYear = new Fixture();
        exactYear.shows.put(0, show("qq", 1).put("startDate", "　２０２６年"));
        exactYear.shows.put(show("qq", 3).put("startDate", "N/A"));
        check(
                exactYear.matches(FIRST).size() == 2,
                "Normalized release still breaks the tie with an undated same-title result");
        Fixture ambiguity = new Fixture();
        ambiguity.shows.put(show("qq", 3));
        List<Candidate> unique = ambiguity.matches(FIRST);
        check(
                unique.size() == 1
                        && unique.get(0).sourceOrigin.equals("builtin:youku")
                        && ambiguity.details == 1,
                "Ambiguity excludes only the affected platform");
        Fixture duplicate = new Fixture();
        duplicate.ambiguousEpisode = true;
        check(duplicate.matches(FIRST).isEmpty(), "Duplicate episode labels do not auto-bind");
        Fixture broken = new Fixture();
        broken.failFirstDetail = true;
        List<Candidate> remaining = broken.matches(FIRST);
        check(
                remaining.size() == 1 && remaining.get(0).sourceOrigin.equals("builtin:youku"),
                "One failing platform does not hide a valid alternative");
        Fixture unsafe = new Fixture();
        check(
                unsafe.provider.programs("https://example.invalid/path", t).isEmpty()
                        && unsafe.provider.programs("sample?token=demo", t).isEmpty()
                        && unsafe.provider
                                .matchOrSearch(new MatchQuery("file:/movie", "第1集", 1, 0), t)
                                .isEmpty()
                        && unsafe.calls() == 0,
                "URL, path and credential-like query never reach Engine");
    }

    private static void automaticCatalogues() throws IOException {
        CancellationToken token = new CancellationToken();
        Fixture repeated = new Fixture();
        repeated.repeatRow = true;
        check(
                repeated.matches(FIRST).size() == 2
                        && repeated.provider.listEpisodes("builtin:qq", "1", token).size() == 3,
                "An identical URL and label is one automatic choice without changing the picker");
        Fixture shared = new Fixture();
        shared.sharedUrl = true;
        check(
                shared.matches(FIRST).isEmpty()
                        && shared.matches(SECOND).isEmpty()
                        && shared.details == 2
                        && shared.windows == 0,
                "One URL labelled as two episodes cannot silently reuse the wrong window");
        Fixture mirror = new Fixture();
        mirror.mirror = true;
        mirror.shows.put(1, show("360", 2));
        List<Candidate> results = mirror.matches(FIRST);
        check(
                results.size() == 1
                        && results.get(0).sourceOrigin.equals("builtin:qq")
                        && mirror.provider.programs(TITLE, token).size() == 2,
                "An aggregator mirroring the direct URL adds no second automatic request");
        Fixture reversed = new Fixture();
        reversed.mirror = true;
        reversed.shows.put(0, show("360", 2)).put(1, show("qq", 1));
        List<Candidate> reverseHits = reversed.matches(FIRST);
        check(
                reverseHits.size() == 1 && reverseHits.get(0).sourceOrigin.equals("builtin:qq"),
                "The direct preview keeps its reference even when the mirror is listed first");
        Fixture first = new Fixture();
        first.firstSeason = true;
        first.shows.put(0, show("qq", 1).put("animeTitle", TITLE + " 第一季"));
        check(
                first.matches(FIRST).size() == 1
                        && first.matches(FIRST).get(0).sourceOrigin.equals("builtin:qq"),
                "The exact-year first-season alias applies to the selected show's own S01E01");
        Fixture season = new Fixture();
        MatchQuery explicit = new MatchQuery(TITLE, "S01E01", 2, 240);
        check(
                season.matches(explicit).size() == 2
                        && season.provider.match(explicit, 0, false, token).isEmpty()
                        && season.matches(new MatchQuery(TITLE, "第1部第1集", 1, 240)).isEmpty()
                        && season.matches(new MatchQuery(TITLE, "S02E01", 1, 240)).isEmpty(),
                "Only an explicit first season in the filename can use the same-year base catalogue");
        Fixture decorated = new Fixture();
        MatchQuery q =
                new MatchQuery(
                        "【4K HDR】《" + TITLE + "》（2026）【更新至02集】", TITLE + " - ０１.1080P.mkv", 2, 240);
        check(
                decorated.matches(q).size() == 2
                        && decorated.matches(SECOND).size() == 2
                        && decorated.counts().equals("1/2/0/0"),
                "A decorated title shares one search with the clean name and ignores playlist position");
    }

    private static void varietyCatalog() throws IOException {
        String title = "后会友期";
        List<String> clues =
                Arrays.asList(
                        "20261022(第1期)",
                        "20261022(第2期)",
                        "20261023(抢鲜版)",
                        "20261023(加更版)",
                        "20261029(第3期上)",
                        "20261029第3期下",
                        "20261030加更版第2期");
        check(
                MobileDanmuMatch.withIssue(title, "20261022", 2026, clues) == null,
                "A date with two different issues cannot qualify a partial catalogue");
        String[][] labels = {
            {"第1期", "20261022第1期", "20261022(第1期)", "第20261022期第01期", "2026-10-22 第1期 正片"},
            {"第2期", "20261022第2期", "20261022(第2期)"},
            {"第3期上", "20261029第3期上", "20261029(第3期上)", "20261029上"},
            {"第3期下", "20261029第3期下", "20261029(第3期下)", "261029下"}
        };
        // CT-136: vary the two same-day captions independently, including mixed catalogues.
        for (int captions = 0; captions < 4; captions++) {
            String[] catalogue = {
                (captions & 1) == 0 ? "2026-10-22 第1期" : "【imgo】 2026-10-22 第1期：再见朋友！出发前采",
                (captions & 2) == 0 ? "2026-10-22 第2期" : "【imgo】 2026-10-22 第2期：朋友再见！尴尬",
                (captions & 1) == 0 ? "2026-10-29 第3期上" : "【imgo】 2026-10-29 第3期上：话需讲清楚",
                (captions & 2) == 0 ? "2026-10-29 第3期下" : "【imgo】 2026-10-29 第3期下：这一刻我等了好久"
            };
            int[] calls = new int[2];
            MobileDanmuProvider source =
                    new MobileDanmuProvider(
                            new MobileDanmuProvider.Engine() {
                                public boolean supportsWindow(String url) {
                                    return true;
                                }

                                public JSONObject call(
                                        String method,
                                        JSONObject args,
                                        long timeout,
                                        CancellationToken token) {
                                    if ("search".equals(method)) {
                                        if (args.optBoolean("ctSupplement"))
                                            return json("success", true, "animes", new JSONArray());
                                        calls[0]++;
                                        check(
                                                title.equals(args.getString("keyword")),
                                                "The search keyword excludes episode hints");
                                        return json(
                                                "success",
                                                true,
                                                "animes",
                                                new JSONArray()
                                                        .put(
                                                                show("imgo", 1)
                                                                        .put(
                                                                                "animeTitle",
                                                                                title
                                                                                        + "(2026)【综艺】from imgo")));
                                    }
                                    if (!"detail".equals(method)) throw new AssertionError(method);
                                    calls[1]++;
                                    JSONArray episodes = new JSONArray();
                                    for (int i = catalogue.length - 1; i >= 0; --i)
                                        episodes.put(
                                                json(
                                                        "episodeTitle",
                                                        catalogue[i],
                                                        "url",
                                                        "page" + i));
                                    return json(
                                            "success",
                                            true,
                                            "bangumi",
                                            json("animeTitle", title, "episodes", episodes));
                                }
                            });
            CancellationToken token = new CancellationToken();
            MatchQuery day = new MatchQuery(title, "20261022", 1, 0);
            JSONObject group =
                    json(
                            "success",
                            true,
                            "animes",
                            new JSONArray()
                                    .put(
                                            show("imgo", 1)
                                                    .put(
                                                            "animeTitle",
                                                            title + "(2026)【综艺】from imgo")));
            check(
                    source.early(day, 2026, false, token, group) == null
                            && source.match(day, 2026, false, token).isEmpty(),
                    "A bare date cannot pick the issue without a caption, captions=" + captions);
            List<Candidate> manual = source.listEpisodes("builtin:imgo", "1", token);
            check(
                    manual.size() == catalogue.length
                            && manual.get(2).episodeTitle.equals(catalogue[1])
                            && manual.get(3).episodeTitle.equals(catalogue[0]),
                    "Ambiguity preserves both manual choices in the source order");
            for (int i = 0; i < labels.length; i++)
                for (String label : labels[i]) {
                    String query = MobileDanmuMatch.withIssue(title, label, 2026, clues);
                    List<Candidate> result =
                            source.match(new MatchQuery(title, query, 90, 0), 2026, false, token);
                    check(
                            result.size() == 1 && result.get(0).episodeTitle.equals(catalogue[i]),
                            title + " " + label + " -> " + catalogue[i]);
                }
            for (String label :
                    Arrays.asList(
                            "1",
                            "2",
                            "20261022上",
                            "20261022-01",
                            "20261029",
                            "第3期",
                            "20261023(抢鲜版)",
                            "20261023(加更版)",
                            "20261030加更版第2期",
                            "第3期上(二)",
                            "第3期上 花絮")) {
                String query = MobileDanmuMatch.withIssue(title, label, 2026, clues);
                check(
                        source.match(new MatchQuery(title, query, 1, 0), 2026, false, token)
                                .isEmpty(),
                        "Ambiguous or different edition cannot take a regular issue " + label);
            }
            check(
                    calls[0] == 1 && calls[1] == 1,
                    "All date and issue aliases use one search and catalogue");
        }
        check(
                MobileDanmuMatch.episode(
                                "20261029(第3期上)", 0, 2026, Arrays.asList("第3期下", "第3期上：相聚"))
                        == 1,
                "Captioned issue-only upper half fallback");
        check(
                MobileDanmuMatch.episode(
                                "20261022第1期", 0, 2026, Arrays.asList("第1期", "第2期 20261022"))
                        == 0,
                "Two issues can share a broadcast day");
    }

    private static void fullEpisodeAndParsing() throws IOException {
        Fixture f = new Fixture();
        CancellationToken t = new CancellationToken();
        List<Candidate> choices = f.matches(FIRST);
        EpisodeSession whole = f.provider.openSession(choices.get(1).boundEpisodeId, t);
        check(
                !whole.segmented
                        && whole.preloadComments.size() == WINDOWS * PER_WINDOW
                        && f.lastUrl.equals("https://youku.invalid/1"),
                "Full mode loads all comments exactly once on opening");
        List<DanmuItem> rows = f.provider.fetchWindow(whole, 4, t);
        check(
                rows.size() == PER_WINDOW
                        && rows.get(0).timeMs == 120000
                        && rows.get(PER_WINDOW - 1).timeMs == 149800
                        && rows.get(0).mode == 1
                        && rows.get(1).mode == 4
                        && rows.get(2).mode == 5
                        && rows.get(0).rgbColor == 0xabcdef
                        && rows.get(1).rgbColor == 0x124578,
                "Unsorted times, placement, RGB strings and numbers map to one half-open window");
        check(
                f.provider.fetchWindow(whole, 5, t).get(0).timeMs == 150000
                        && f.provider.fetchWindow(whole, -1, t).isEmpty()
                        && f.provider.openSession(whole.boundEpisodeId, t) == whole
                        && f.counts().equals("1/2/0/1"),
                "Other full-episode windows and reopens are local");
        EpisodeSession segmented = f.provider.openSession(choices.get(0).boundEpisodeId, t);
        List<DanmuItem> direct = f.provider.fetchWindow(segmented, 4, t);
        check(
                direct.size() == rows.size()
                        && direct.get(0).text.equals(rows.get(0).text)
                        && direct.get(PER_WINDOW - 1).timeMs == rows.get(PER_WINDOW - 1).timeMs,
                "Windowed and whole-episode branches yield matching boundaries and text");
        Fixture bad = new Fixture();
        bad.fullResponse =
                json(
                        "success",
                        true,
                        "comments",
                        new JSONArray()
                                .put(json("time", -1, "text", "negative"))
                                .put(json("time", 90000, "text", "outside"))
                                .put(json("time", 1.5, "text", "   "))
                                .put(json("time", 2.125, "text", " valid ", "color", "unknown")));
        String id = bad.matches(FIRST).get(1).boundEpisodeId;
        List<DanmuItem> valid = bad.provider.openSession(id, t).preloadComments;
        check(
                valid.size() == 1
                        && valid.get(0).text.equals("valid")
                        && valid.get(0).timeMs == 2125
                        && valid.get(0).rgbColor == 0xffffff,
                "Invalid times and empty messages are skipped, bad colour defaults to white");
    }

    private static void warmPriorityAfterEviction() throws IOException {
        Fixture f = new Fixture();
        CancellationToken t = new CancellationToken();
        List<Candidate> hits = f.matches(FIRST);
        Candidate segmented = hits.get(0), full = hits.get(1);
        EpisodeSession saved = f.provider.openSession(full.boundEpisodeId, t);
        List<DanmuItem> slice = f.provider.fetchWindow(saved, 0, t);
        check(
                f.provider.cachedFirst(hits, 0, 30).get(0) == full && hits.get(0) == segmented,
                "Live full session may be preferred without mutating the catalog");
        f.provider.openSession(segmented.boundEpisodeId, t);
        for (Candidate other : f.matches(SECOND)) f.provider.openSession(other.boundEpisodeId, t);
        check(
                f.provider.fetchWindow(saved, 0, t) == slice
                        && f.provider.canReopen(full.boundEpisodeId),
                "Full session evicted while its URL and first slice remain cached");
        int downloads = f.full;
        Candidate chosen = f.provider.cachedFirst(hits, 0, 30).get(0);
        f.provider.fetchWindow(f.provider.openSession(chosen.boundEpisodeId, t), 0, t);
        check(
                chosen == segmented && f.full == downloads && f.windows == 1,
                "An evicted full episode never jumps ahead of the recovered segmented origin");
        // Evict the segmented session too. A segmented URL can still reopen without any download.
        for (Candidate other : f.matches(SECOND)) f.provider.openSession(other.boundEpisodeId, t);
        f.provider.openSession(full.boundEpisodeId, t);
        int before = f.calls();
        List<Candidate> reversed = Arrays.asList(f.matches(SECOND).get(0), segmented);
        Candidate hot = f.provider.cachedFirst(reversed, 0, 30).get(0);
        f.provider.fetchWindow(f.provider.openSession(hot.boundEpisodeId, t), 0, t);
        check(
                hot == segmented && before == f.calls(),
                "A warm segmented URL survives session eviction");
    }

    private static void cancellation() throws IOException {
        Fixture f = new Fixture();
        CancellationToken t = new CancellationToken();
        f.cancelAt = "search";
        cancelled(() -> f.matches(FIRST), "Late cancelled search cannot return results");
        f.cancelAt = "detail";
        cancelled(() -> f.matches(FIRST), "Late cancelled detail stops the remaining platforms");
        List<Candidate> choices = f.matches(FIRST);
        check(f.counts().equals("2/3/0/0"), "Only complete catalog responses are reused");
        String channel = choices.get(0).boundEpisodeId;
        String full = choices.get(1).boundEpisodeId;
        EpisodeSession session = f.provider.openSession(channel, t);
        f.cancelAt = "window";
        cancelled(
                () -> f.provider.fetchWindow(session, 4, new CancellationToken()),
                "Cancelled window reply is dropped");
        f.cancelAt = "comments";
        cancelled(
                () -> f.provider.openSession(full, new CancellationToken()),
                "Cancelled full episode cannot publish a session");
        f.provider.fetchWindow(session, 4, t);
        f.provider.openSession(full, t);
        check(f.counts().equals("2/3/2/2"), "Cancelled windows and full sessions retry on demand");
        CancellationToken stopped = new CancellationToken();
        stopped.cancel();
        cancelled(
                () -> f.provider.openSession(full, stopped), "Warm session respects cancellation");
        cancelled(
                () -> f.provider.fetchWindow(session, 4, stopped),
                "Warm window respects cancellation");
        cancelled(
                () -> f.provider.saved(TITLE, channel, stopped),
                "Warm manual selection respects cancellation");

        Fixture partial = new Fixture();
        partial.cancelMidList = true;
        String firstRef = f.matches(SECOND).get(0).boundEpisodeId;
        cancelled(
                () -> partial.provider.listEpisodes("builtin:qq", "1", new CancellationToken()),
                "Cancellation during detail parsing stops the entire episode list");
        try {
            partial.provider.openSession(firstRef, t);
            throw new AssertionError("Partial URL list leaked an episode reference");
        } catch (IOException expected) {
            check(
                    partial.calls() == 1,
                    "No partial episode URL is published before list completion");
        }
    }

    private static void metadataReuse() throws Exception {
        for (String id : Arrays.asList("12345", "bad/path", "0", "1234567890123456789")) {
            MobileDanmuProvider provider =
                    new MobileDanmuProvider(
                            new MobileDanmuProvider.Engine() {
                                @Override
                                public boolean supportsWindow(String url) {
                                    return true;
                                }

                                @Override
                                public JSONObject call(
                                        String method,
                                        JSONObject args,
                                        long timeout,
                                        CancellationToken token) {
                                    switch (method) {
                                        case "search":
                                            return json(
                                                    "success",
                                                    true,
                                                    "animes",
                                                    new JSONArray()
                                                            .put(show("iqiyi", 1))
                                                            .put(show("360", 2)));
                                        case "detail":
                                            return json(
                                                    "success",
                                                    true,
                                                    "bangumi",
                                                    json(
                                                            "animeTitle",
                                                            TITLE,
                                                            "episodes",
                                                            new JSONArray()
                                                                    .put(
                                                                            json(
                                                                                    "episodeTitle",
                                                                                    "第1集",
                                                                                    "ctTvId",
                                                                                    id,
                                                                                    "url",
                                                                                    "https://www.iqiyi.com/v_test"
                                                                                            + args
                                                                                                    .optInt(
                                                                                                            "animeId")
                                                                                            + ".html"))));
                                        case "window":
                                            boolean direct =
                                                    args.getString("url").endsWith("test1.html");
                                            check(
                                                    args.optString("ctTvId")
                                                            .equals(
                                                                    direct && id.equals("12345")
                                                                            ? id
                                                                            : ""),
                                                    "Only a direct iQIYI page may reuse its valid episode ID");
                                            return PARTS[0];
                                        default:
                                            throw new AssertionError();
                                    }
                                }
                            });
            CancellationToken t = new CancellationToken();
            List<Candidate> results = provider.match(FIRST, 2026, false, t);
            if (results.size() != 2) throw new AssertionError();
            for (Candidate c : results)
                provider.fetchWindow(provider.openSession(c.boundEpisodeId, t), 0, t);
        }
    }

    private static void platformSegments() throws Exception {
        CancellationToken t = new CancellationToken();
        for (int span : new int[] {60000, 360000}) {
            Fixture f = new Fixture();
            EpisodeSession session =
                    f.provider.openSession(f.matches(FIRST).get(0).boundEpisodeId, t);
            f.segment =
                    json(
                            "success",
                            true,
                            "comments",
                            WHOLE.getJSONArray("comments"),
                            "rangeStartMs",
                            0,
                            "rangeEndMs",
                            span);
            int last = span / 30000 - 1;
            f.provider.fetchWindow(session, last, t);
            check(
                    f.firstStart == last * 30000L
                            && f.provider.fetchWindow(session, 0, t).size() == PER_WINDOW
                            && f.provider.fetchWindow(session, 1, t).get(0).timeMs == 30000L
                            && f.windows == 1,
                    "One native segment covers even a backward seek, span=" + span);
            if (span == 60000) {
                f.segment = null;
                check(
                        f.provider.fetchWindow(session, 2, t).get(0).timeMs == 60000L
                                && f.windows == 2,
                        "The first uncovered window needs a new segment");
            } else {
                check(
                        f.provider.fetchWindow(session, 10, t).isEmpty() && f.windows == 1,
                        "Empty covered slices also reuse the native segment");
            }
        }
        for (long end : new long[] {59999, 360001}) {
            Fixture f = new Fixture();
            EpisodeSession session =
                    f.provider.openSession(f.matches(FIRST).get(0).boundEpisodeId, t);
            f.firstWindow =
                    json(
                            "success",
                            true,
                            "comments",
                            PARTS[0].getJSONArray("comments"),
                            "rangeStartMs",
                            0,
                            "rangeEndMs",
                            end);
            f.provider.fetchWindow(session, 0, t);
            check(
                    f.provider.fetchWindow(session, 1, t).size() == PER_WINDOW && f.windows == 2,
                    "Partial and oversize ranges never mark extra windows as complete");
        }
        Fixture failure = new Fixture();
        String ref = failure.matches(FIRST).get(0).boundEpisodeId;
        try (DanmuSegmentCache cache = new DanmuSegmentCache(failure.provider)) {
            failure.failWindow = true;
            cache.bindSession(ref);
            cache.onPlaybackTick(1000, false);
            check(
                    cache.awaitIdle(3000) && failure.windows == 1 && !cache.isWindowCached(0),
                    "A rejected request is not an empty cached window");
            for (int frame = 0; frame < 200; ++frame) cache.onPlaybackTick(1000 + frame, true);
            check(
                    cache.awaitIdle(3000) && failure.windows == 1,
                    "Ticks respect the retry interval");
            failure.failWindow = false;
            cache.onPlaybackTick(62000, false);
            check(
                    cache.awaitIdle(3000) && failure.windows == 2 && cache.isWindowCached(2),
                    "Another window is independent of the failed window");
            cache.bindSession(ref);
            cache.onPlaybackTick(1000, false);
            check(
                    cache.awaitIdle(3000) && failure.windows == 3 && cache.isWindowCached(0),
                    "Rebind clears per-window retry state");
        }
    }

    private static void sharedSegment() throws Exception {
        Fixture f = new Fixture();
        CancellationToken owner = new CancellationToken(), dropped = new CancellationToken();
        EpisodeSession session =
                f.provider.openSession(f.matches(FIRST).get(0).boundEpisodeId, owner);
        f.segment =
                json(
                        "success",
                        true,
                        "comments",
                        WHOLE.getJSONArray("comments"),
                        "rangeStartMs",
                        0,
                        "rangeEndMs",
                        60000);
        f.entered = new java.util.concurrent.CountDownLatch(1);
        f.resume = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(3);
        try {
            Future<List<DanmuItem>> primary =
                    pool.submit(() -> f.provider.fetchWindow(session, 1, owner));
            if (!f.entered.await(1, java.util.concurrent.TimeUnit.SECONDS))
                throw new AssertionError();
            Future<List<DanmuItem>> other =
                    pool.submit(() -> f.provider.fetchWindow(session, 0, owner));
            Future<List<DanmuItem>> waiter =
                    pool.submit(() -> f.provider.fetchWindow(session, 0, dropped));
            dropped.cancel();
            try {
                waiter.get(1, java.util.concurrent.TimeUnit.SECONDS);
                throw new AssertionError();
            } catch (java.util.concurrent.ExecutionException expected) {
                check(
                        expected.getCause() instanceof CancelledException,
                        "A cancelled waiter exits independently");
            }
            f.resume.countDown();
            check(
                    primary.get().get(0).timeMs == 30000L
                            && other.get().get(0).timeMs == 0
                            && f.windows == 1,
                    "Concurrent slices share one fetch and keep separate time ranges");
        } finally {
            f.resume.countDown();
            pool.shutdownNow();
        }
    }

    private static void denseWindows() throws IOException {
        Fixture f = new Fixture();
        JSONArray rows = new JSONArray();
        for (int i = 2999; i >= 0; i--) rows.put(json("time", i / 100.0, "text", "row " + i));
        f.firstWindow = f.fullResponse = json("success", true, "comments", rows);
        CancellationToken t = new CancellationToken();
        for (Candidate option : f.matches(FIRST)) {
            EpisodeSession session = f.provider.openSession(option.boundEpisodeId, t);
            List<DanmuItem> window = f.provider.fetchWindow(session, 0, t);
            check(
                    window.size() == DanmuSegmentCache.MAX_WINDOW_ITEMS
                            && window.get(0).timeMs == 0
                            && window.get(750).timeMs >= 15000
                            && window.get(window.size() - 1).timeMs == 29990,
                    "Dense window covers the full interval after sorting: " + option.sourceOrigin);
        }
    }

    // JVM-only timings, intentionally no synthetic sleep. 'detail' is a catalog lookup.
    private static List<DanmuItem> load(Fixture f, MatchQuery q, int platform, int window)
            throws IOException {
        CancellationToken token = new CancellationToken();
        Candidate candidate = f.matches(q).get(platform);
        EpisodeSession session = f.provider.openSession(candidate.boundEpisodeId, token);
        return f.provider.fetchWindow(session, window, token);
    }

    private static final int WARMUP = 4;
    private static final int SAMPLES = 15;

    private static final class Sample {
        final String name, expected;
        final long[] nanos = new long[SAMPLES];

        Sample(String name, String expected) {
            this.name = name;
            this.expected = expected;
        }

        void measure(int iteration, Fixture f, MatchQuery query, int platform, int index)
                throws IOException {
            int searches = f.searches, details = f.details, windows = f.windows, full = f.full;
            long start = System.nanoTime();
            List<DanmuItem> rows = load(f, query, platform, index);
            long elapsed = System.nanoTime() - start;
            String actual =
                    (f.searches - searches)
                            + "/"
                            + (f.details - details)
                            + "/"
                            + (f.windows - windows)
                            + "/"
                            + (f.full - full);
            if (!expected.equals(actual)
                    || rows.size() != PER_WINDOW
                    || rows.get(0).timeMs != index * 30000L)
                throw new AssertionError(name + " unexpected counts/results " + actual);
            if (iteration >= 0) nanos[iteration] = elapsed;
        }

        void report() {
            Arrays.sort(nanos);
            System.out.printf(
                    Locale.ROOT,
                    "SYNTHETIC %-18s p50=%8.3f ms  calls=%s%n",
                    name,
                    nanos[SAMPLES / 2] / 1e6,
                    expected);
        }
    }

    private static void timings() throws IOException {
        Sample[] runs = {
            new Sample("window-cold", "1/2/1/0"),
            new Sample("window-warm", "0/0/0/0"),
            new Sample("episode-switch", "0/0/1/0"),
            new Sample("next-window", "0/0/1/0"),
            new Sample("full-cold", "1/2/0/1"),
            new Sample("full-warm", "0/0/0/0"),
            new Sample("full-next-window", "0/0/0/0"),
        };
        for (int i = -WARMUP; i < SAMPLES; i++) {
            Fixture windows = new Fixture();
            runs[0].measure(i, windows, FIRST, 0, 4);
            runs[1].measure(i, windows, FIRST, 0, 4);
            runs[2].measure(i, windows, SECOND, 0, 4);
            runs[3].measure(i, windows, SECOND, 0, 5);
            Fixture whole = new Fixture();
            runs[4].measure(i, whole, FIRST, 1, 4);
            runs[5].measure(i, whole, FIRST, 1, 4);
            runs[6].measure(i, whole, FIRST, 1, 5);
        }
        System.out.println(
                "SYNTHETIC JVM only: match + open + fetch, in-memory Engine, no HTTP or rendering.");
        System.out.println(
                "1200 rows / 240s, 150 per 30s; 4 warmups, 15 samples; calls=search/detail/window/comments.");
        for (Sample run : runs) run.report();
    }

    private static void earlyGroup() throws IOException {
        Fixture f = new Fixture();
        CancellationToken token = new CancellationToken();
        Candidate[] hit = new Candidate[1];
        List<Candidate> results =
                f.provider.match(
                        FIRST,
                        2026,
                        false,
                        token,
                        snapshot -> {
                            try {
                                hit[0] = f.provider.early(FIRST, 2026, false, token, snapshot);
                                EpisodeSession first =
                                        f.provider.openSession(hit[0].boundEpisodeId, token);
                                check(
                                        f.searches == 0
                                                && f.provider.fetchWindow(first, 0, token).size()
                                                        == PER_WINDOW,
                                        "The completed group can render before the other origins return");
                            } catch (IOException e) {
                                throw new AssertionError(e);
                            }
                        });
        check(
                f.provider.programs(TITLE, token).size() == 2
                        && results.size() == 2
                        && hit[0].boundEpisodeId.equals(results.get(0).boundEpisodeId)
                        && f.counts().equals("1/2/1/0"),
                "Early match keeps all manual choices and shares the original request");
        JSONObject ambiguous =
                json(
                        "success",
                        true,
                        "animes",
                        new JSONArray().put(show("qq", 1)).put(show("qq", 3)));
        check(
                f.provider.early(FIRST, 2026, false, token, ambiguous) == null,
                "An ambiguous group may not deliver a provisional match");
        JSONObject whole = json("success", true, "animes", new JSONArray().put(show("youku", 2)));
        check(
                f.provider.early(FIRST, 2026, false, token, whole) == null,
                "Whole-episode downloads are not started by an early group");
        token.cancel();
        cancelled(
                () -> f.provider.early(FIRST, 2026, false, token, whole),
                "Cancelled groups cannot publish");
    }

    private static void supplementaryCatalog() throws Exception {
        String path = "https://v.youku.com/";
        String page = path + "v_show/id_example==.html";
        String id = MobileDanmuProvider.pageKey(page);
        check(
                id.equals(
                                MobileDanmuProvider.pageKey(
                                        path + "video?vid=example%3D%3d&refer=x&tpa=y"))
                        && id.equals(MobileDanmuProvider.pageKey(page + "?tpa=x&from=y&refer=z")),
                "Youku path and 360 referral alias consume one probe");
        for (String other :
                Arrays.asList(
                        "video?vid=example==&vid=other",
                        "video?vid=example==&part=2",
                        "video?vid=other==",
                        "v_show/id_example==.html?vid=other",
                        "video?vid=example==#extra"))
            check(
                    !id.equals(MobileDanmuProvider.pageKey(path + other)),
                    "Do not merge ambiguous pages");
        int[] calls = new int[4];
        boolean[] failed = new boolean[2];
        boolean[] emptyFile = new boolean[1];
        boolean[] malformed = new boolean[1];
        boolean[] exactPrimary = new boolean[1];
        MobileDanmuProvider.Engine engine =
                new MobileDanmuProvider.Engine() {
                    public boolean supportsWindow(String url) {
                        return true;
                    }

                    public JSONObject call(
                            String method, JSONObject args, long timeout, CancellationToken token)
                            throws IOException {
                        if ("search".equals(method)) {
                            boolean extra = args.optBoolean("ctSupplement");
                            calls[extra ? 1 : 0]++;
                            if (failed[extra ? 1 : 0]) throw new IOException("unavailable catalog");
                            JSONArray shows = new JSONArray();
                            if (extra) shows.put(show("renren", 8));
                            else
                                shows.put(
                                        show("iqiyi", 7)
                                                .put(
                                                        "animeTitle",
                                                        exactPrimary[0] ? TITLE : TITLE + "番外"));
                            return json("success", true, "animes", shows);
                        }
                        if ("detail".equals(method)) {
                            calls[2]++;
                            JSONArray episodes =
                                    new JSONArray()
                                            .put(
                                                    json(
                                                            "episodeTitle",
                                                            "第1集",
                                                            "url",
                                                            "https://episode.invalid/"
                                                                    + args.getString("animeId")));
                            return json(
                                    "success",
                                    true,
                                    "bangumi",
                                    json("animeTitle", TITLE, "episodes", episodes));
                        }
                        if (!"window".equals(method)) throw new AssertionError(method);
                        calls[3]++;
                        if (malformed[0]) return json("success", true, "completeEpisode", true);
                        if (emptyFile[0])
                            return json(
                                    "success",
                                    true,
                                    "comments",
                                    new JSONArray(),
                                    "completeEpisode",
                                    true);
                        return json(
                                "success",
                                true,
                                "comments",
                                WHOLE.getJSONArray("comments"),
                                "completeEpisode",
                                true);
                    }
                };
        CancellationToken token = new CancellationToken();
        MobileDanmuProvider p = new MobileDanmuProvider(engine);
        List<Candidate> matches = p.match(FIRST, 2026, false, token);
        check(
                matches.size() == 1
                        && "builtin:renren".equals(matches.get(0).sourceOrigin)
                        && Arrays.equals(calls, new int[] {1, 1, 1, 0}),
                "Only exact episodes supplement a miss");
        check(
                p.more(FIRST, 2026, false, token, matches).isEmpty() && calls[1] == 1,
                "Do not probe the same supplemental page twice");
        String ref = matches.get(0).boundEpisodeId;
        EpisodeSession session = p.openSession(ref, token);
        for (int w : new int[] {4, 1, 0, 7, 1}) {
            if (w == 0) {
                // Expire unrelated catalogue and window LRUs while playback still owns the episode.
                for (String field :
                        Arrays.asList("shows", "episodes", "urls", "sessions", "windows")) {
                    java.lang.reflect.Field lru = MobileDanmuProvider.class.getDeclaredField(field);
                    lru.setAccessible(true);
                    Object cache = lru.get(p);
                    java.lang.reflect.Method clear = cache.getClass().getDeclaredMethod("clear");
                    clear.setAccessible(true);
                    clear.invoke(cache);
                }
            }
            List<DanmuItem> rows = p.fetchWindow(session, w, token);
            check(
                    rows.size() == PER_WINDOW && rows.get(0).timeMs == w * 30000L && calls[3] == 1,
                    "Exact slice on a seek in a single document");
        }
        emptyFile[0] = true;
        MobileDanmuProvider empty = new MobileDanmuProvider(engine);
        EpisodeSession blank =
                empty.openSession(
                        empty.match(FIRST, 2026, false, token).get(0).boundEpisodeId, token);
        check(
                empty.fetchWindow(blank, 0, token).isEmpty()
                        && empty.fetchWindow(blank, 99, token).isEmpty()
                        && calls[3] == 2,
                "Do not download the same confirmed empty file on every seek");
        emptyFile[0] = false;
        MobileDanmuProvider retry = new MobileDanmuProvider(engine);
        EpisodeSession retried =
                retry.openSession(
                        retry.match(FIRST, 2026, false, token).get(0).boundEpisodeId, token);
        malformed[0] = true;
        try {
            retry.fetchWindow(retried, 1, token);
            throw new AssertionError("A missing comment array is not a valid empty episode");
        } catch (IOException expected) {
            malformed[0] = false;
        }
        check(
                retry.fetchWindow(retried, 1, token).size() == PER_WINDOW,
                "Retry the same window after bad data");
        failed[0] = true;
        MobileDanmuProvider fresh = new MobileDanmuProvider(engine);
        Candidate rebound = fresh.saved(TITLE, ref, token);
        check(
                rebound != null
                        && ref.equals(rebound.boundEpisodeId)
                        && fresh.match(FIRST, 2026, false, token).size() == 1,
                "Primary outage cannot mask a valid pinned source or exact automatic match");
        failed[0] = false;
        failed[1] = true;
        MobileDanmuProvider offline = new MobileDanmuProvider(engine);
        check(
                offline.programs(TITLE, token).size() == 1,
                "Manual primary choices survive a supplemental outage");
        failed[1] = false;
        check(
                offline.programs(TITLE, token).size() == 2,
                "Transient failure cannot poison manual retry");
        MobileDanmuProvider streaming = new MobileDanmuProvider(engine);
        exactPrimary[0] = true;
        int beforeExtra = calls[1];
        List<List<Candidate>> early = new ArrayList<>();
        List<Candidate> done =
                streaming.programs(
                        TITLE,
                        token,
                        false,
                        rows -> {
                            check(
                                    calls[1] == beforeExtra,
                                    "The picker can respond before supplemental network I/O");
                            early.add(rows);
                        });
        check(
                early.size() == 1
                        && early.get(0).size() == 1
                        && done.size() == 2
                        && early.get(0).get(0) == done.get(0)
                        && calls[1] == beforeExtra + 1,
                "The final picker only appends to the published prefix");
        CancellationToken dismiss = new CancellationToken();
        cancelled(
                () -> streaming.programs(TITLE, dismiss, true, rows -> dismiss.cancel()),
                "Closing the picker after first results must cancel the supplement");
        check(calls[1] == beforeExtra + 1, "Dismissed pickers do not start a new search");
        token.cancel();
        cancelled(
                () -> p.more(FIRST, 2026, false, token, matches),
                "Cancelled supplement cannot publish");
    }

    public static void main(String[] args) throws Exception {
        supplementaryCatalog();
        earlyGroup();
        matchAndResume();
        currentWindowBeforePrefetch();
        manualAndConservativeMatch();
        automaticCatalogues();
        varietyCatalog();
        fullEpisodeAndParsing();
        warmPriorityAfterEviction();
        cancellation();
        metadataReuse();
        platformSegments();
        sharedSegment();
        denseWindows();
        timings();
        System.out.println(
                "ALL MOBILE DANMU PROVIDER CHECKS PASSED (" + assertions + " assertions)");
    }
}
