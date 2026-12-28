package com.cloud.movie.tv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** Account-scoped, memory-only adapter for the packaged catalog. No website token or video headers. */
final class TvDanmuProvider implements DanmuProvider {
    interface Progress {
        void group(JSONObject snapshot);
    }

    interface Engine {
        default JSONObject search(
                JSONObject args, long timeout, CancellationToken token, Progress progress)
                throws IOException {
            return call("search", args, timeout, token);
        }

        JSONObject call(String method, JSONObject args, long timeout, CancellationToken token)
                throws IOException;

        boolean supportsWindow(String url);

        default void trace(String message) {}
    }

    private static final int WINDOW = 30_000;
    private static final int PER_WINDOW = 600;
    private static final java.util.regex.Pattern RGB =
            java.util.regex.Pattern.compile("#[a-fA-F0-9]{6}");
    private final Engine engine;

    private static final class Slot<T> {
        final long created = System.nanoTime();
        final T value;

        Slot(T value) {
            this.value = value;
        }
    }

    private static final class Recent<T> {
        private final LinkedHashMap<String, Slot<T>> values = new LinkedHashMap<>(16, .75f, true);
        private final int limit;

        Recent(int limit) {
            this.limit = limit;
        }

        synchronized T get(String key) {
            Slot<T> item = values.get(key);
            if (item == null) return null;
            if (System.nanoTime() - item.created > TimeUnit.MINUTES.toNanos(5)) {
                values.remove(key);
                return null;
            }
            return item.value;
        }

        synchronized void clear() {
            values.clear();
        }

        synchronized void put(String key, T value) {
            values.put(key, new Slot<>(value));
            if (values.size() > limit) values.remove(values.keySet().iterator().next());
        }
    }

    private static final class Show {
        final String name, year, origin, id;
        final int episodeCount;

        Show(JSONObject data) {
            episodeCount = data.optInt("episodeCount", 0);
            name = data.optString("animeTitle").trim();
            origin = "builtin:" + data.optString("source").trim();
            id = data.optString("animeId");
            year =
                    TvDanmuMatch.releaseDate(
                            data.optString("startDate", ""), data.optString("year", ""));
        }
    }

    private final Recent<List<Show>> shows = new Recent<>(6);
    private final Recent<List<Candidate>> episodes = new Recent<>(10);

    private static final class Link {
        final String url, tvId, source;

        Link(String url, JSONObject row, String origin) {
            this.url = url;
            this.source = origin;
            String id = row.optString("ctTvId", "");
            tvId =
                    "builtin:iqiyi".equals(origin)
                                    && url.startsWith("https://www.iqiyi.com/")
                                    && id.matches("[1-9][0-9]{0,17}")
                            ? id
                            : "";
        }
    }

    private final Recent<Link> urls = new Recent<>(4096);
    private final Recent<EpisodeSession> sessions = new Recent<>(2);
    // One six-minute segment plus a minute across the boundary on a 32-bit TV.
    private final Recent<List<DanmuItem>> windows = new Recent<>(14);
    private final Set<String> loading = new HashSet<>();
    // An active playback can outlive both the catalog TTL and the session LRU.
    private final Map<EpisodeSession, Link> activeUrls =
            Collections.synchronizedMap(new WeakHashMap<EpisodeSession, Link>());

    TvDanmuProvider(Engine engine) {
        this.engine = engine;
    }

    private JSONObject call(String method, JSONObject args, long timeout, CancellationToken token)
            throws IOException {
        token.throwIfCancelled();
        JSONObject result = engine.call(method, args, timeout, token);
        token.throwIfCancelled();
        if (result == null || !result.optBoolean("success", false))
            throw new IOException("内置弹幕源暂不可用");
        return result;
    }

    private static JSONObject args(Object... values) throws IOException {
        JSONObject object = new JSONObject();
        try {
            for (int i = 0; i < values.length; i += 2)
                object.put((String) values[i], values[i + 1]);
        } catch (JSONException e) {
            throw new IOException("弹幕参数无效");
        }
        return object;
    }

    boolean canReopen(String ref) {
        return sessions.get(ref) != null || urls.get(ref) != null;
    }

    static boolean searchable(String keyword) {
        return keyword != null
                && !keyword.trim().isEmpty()
                && keyword.length() <= 120
                && !keyword.matches(
                        "(?is).*(?:[\\p{Cntrl}/\\\\]|://|\\b(?:file|content|magnet|data):|[?&](?:token|key|auth)=).*");
    }

    private List<Show> search(
            String keyword, int season, CancellationToken token, Progress progress)
            throws IOException {
        token.throwIfCancelled();
        if (!searchable(keyword)) return Collections.emptyList();
        String key = season + "\n" + keyword;
        List<Show> hit = shows.get(key);
        if (hit != null) return hit;
        JSONObject input =
                season > 0 ? args("keyword", keyword, "season", season) : args("keyword", keyword);
        JSONObject response = engine.search(input, 15000, token, progress);
        token.throwIfCancelled();
        if (response == null || !response.optBoolean("success", false))
            throw new IOException("弹幕搜索失败");
        List<Show> data = readShows(response);
        token.throwIfCancelled();
        if (!data.isEmpty()) shows.put(key, data);
        return data;
    }

    private List<Show> readShows(JSONObject response) {
        JSONArray results = response.optJSONArray("animes");
        List<Show> data = new ArrayList<>();
        if (results != null)
            for (int i = 0; i < results.length() && data.size() < 48; i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                Show show = new Show(item);
                if (!show.id.isEmpty() && !show.name.isEmpty()) data.add(show);
            }
        return data;
    }

    static String sourceName(String origin) {
        if ("builtin:tencent".equals(origin)) return "腾讯视频";
        if ("builtin:iqiyi".equals(origin)) return "爱奇艺";
        if ("builtin:youku".equals(origin)) return "优酷";
        if ("builtin:bilibili".equals(origin)) return "哔哩哔哩";
        if ("builtin:360".equals(origin)) return "360 影视";
        return "内置平台";
    }

    @Override
    public List<AnimeHit> searchAnimes(String keyword, CancellationToken token) throws IOException {
        return searchAnimes(keyword, 0, token);
    }

    List<AnimeHit> searchAnimes(String keyword, int preferredYear, CancellationToken token)
            throws IOException {
        if (!searchable(keyword)) throw new IOException("请输入节目名称，不要输入网址或文件路径");
        List<AnimeHit> out = new ArrayList<>(),
                exact = new ArrayList<>(),
                related = new ArrayList<>();
        String wanted = TvDanmuMatch.query(keyword);
        for (Show show : search(keyword, 0, token, null)) {
            String title = TvDanmuMatch.query(show.name);
            if (title.isEmpty()) continue;
            String year =
                    show.year.matches("(?:19|20)[0-9]{2}.*")
                            ? " · " + show.year.substring(0, 4)
                            : "";
            AnimeHit hit =
                    new AnimeHit(
                            show.origin,
                            show.id,
                            title,
                            sourceName(show.origin) + year,
                            show.episodeCount);
            if (!title.equalsIgnoreCase(wanted)) related.add(hit);
            else if (preferredYear > 0 && show.year.startsWith(Integer.toString(preferredYear)))
                out.add(hit);
            else exact.add(hit);
        }
        out.addAll(exact);
        out.addAll(related);
        return out;
    }

    void refresh() {
        shows.clear();
        windows.clear();
    }

    @Override
    public List<Candidate> listEpisodes(String origin, String id, CancellationToken token)
            throws IOException {
        token.throwIfCancelled();
        String key = origin + "\n" + id;
        List<Candidate> cached = episodes.get(key);
        if (cached != null && !cached.isEmpty()) {
            boolean complete = true;
            for (Candidate c : cached) {
                if (urls.get(c.boundEpisodeId) == null) {
                    complete = false;
                    break;
                }
            }
            if (complete) return cached;
        }
        JSONObject data;
        try {
            data = call("detail", args("animeId", id), 6000, token).optJSONObject("bangumi");
        } catch (IOException expired) {
            token.throwIfCancelled();
            // The runtime catalog has an independent byte limit. Re-query on the next attempt.
            shows.clear();
            throw expired;
        }
        JSONArray rows = data == null ? null : data.optJSONArray("episodes");
        if (rows == null) return Collections.emptyList();
        List<Candidate> list = new ArrayList<>();
        Map<String, Link> pending = new LinkedHashMap<>();
        for (int i = 0; i < rows.length() && list.size() < 1000; i++) {
            if ((i & 31) == 0) token.throwIfCancelled();
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String url = row.optString("url", "").trim();
            if (url.isEmpty() || url.length() > 4096) continue;
            String label = row.optString("episodeTitle", "");
            String ref =
                    "builtin:"
                            + UUID.nameUUIDFromBytes(
                                    (origin + "\n" + url).getBytes(StandardCharsets.UTF_8));
            pending.put(ref, new Link(url, row, origin));
            list.add(new Candidate(origin, id, data.optString("animeTitle", ""), ref, label, 1));
        }
        token.throwIfCancelled();
        for (Map.Entry<String, Link> e : pending.entrySet()) urls.put(e.getKey(), e.getValue());
        if (!list.isEmpty()) episodes.put(key, Collections.unmodifiableList(list));
        return list;
    }

    @Override
    public List<Candidate> matchOrSearch(MatchQuery query, CancellationToken token)
            throws IOException {
        return match(query, 0, query.isMovie, token);
    }

    List<Candidate> match(MatchQuery query, int year, boolean movie, CancellationToken token)
            throws IOException {
        return match(query, year, movie, token, null);
    }

    List<Candidate> match(
            MatchQuery query, int year, boolean movie, CancellationToken token, Progress progress)
            throws IOException {
        return select(query, year, movie, token, null, progress);
    }

    // A completed platform may supply a playable window while other searches are still in flight.
    // Never replace the full manual catalog with a partial group.
    Candidate early(
            MatchQuery query, int year, boolean movie, CancellationToken token, JSONObject snapshot)
            throws IOException {
        if (snapshot == null || !snapshot.optBoolean("success", false)) return null;
        List<Candidate> hits = select(query, year, movie, token, snapshot, null);
        if (hits.size() != 1) return null;
        Candidate hit = hits.get(0);
        Link link = urls.get(hit.boundEpisodeId);
        return link != null && engine.supportsWindow(link.url) ? hit : null;
    }

    private List<Candidate> select(
            MatchQuery query,
            int year,
            boolean movie,
            CancellationToken token,
            JSONObject snapshot,
            Progress progress)
            throws IOException {
        token.throwIfCancelled();
        int season = TvDanmuMatch.season(query.title, query.episodeTitle);
        if (season < 0 || (season > 0 && query.seasonNumber > 0 && season != query.seasonNumber))
            return Collections.emptyList();
        if (season == 0) season = Math.max(0, query.seasonNumber);
        if (!searchable(query.title)) return Collections.emptyList();
        String keyword = TvDanmuMatch.query(query.title);
        Map<String, List<Show>> groups = new LinkedHashMap<>();
        List<Show> results =
                snapshot == null ? search(keyword, season, token, progress) : readShows(snapshot);
        for (Show show : results) {
            List<Show> group = groups.get(show.origin);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(show.origin, group);
            }
            group.add(show);
        }
        List<Candidate> matches = new ArrayList<>();
        for (List<Show> group : groups.values()) {
            List<String> names = new ArrayList<>(), years = new ArrayList<>();
            for (Show show : group) {
                names.add(show.name);
                years.add(show.year);
            }
            int index = TvDanmuMatch.series(query.title, season, year, names, years);
            if (index < 0) continue;
            Show show = group.get(index);
            try {
                List<Candidate> choices = listEpisodes(show.origin, show.id, token);
                List<String> labels = new ArrayList<>();
                for (Candidate item : choices)
                    labels.add(TvDanmuMatch.episodeLabel(show.name, item.episodeTitle));
                String wanted = TvDanmuMatch.episodeLabel(query.title, query.episodeTitle);
                int found =
                        TvDanmuMatch.episode(
                                wanted, season, year, labels, movie ? query.title : "");
                if (found < 0) continue;
                Candidate picked = choices.get(found);
                matches.add(
                        new Candidate(
                                show.origin,
                                show.id,
                                show.name,
                                picked.boundEpisodeId,
                                picked.episodeTitle,
                                1));
            } catch (IOException failed) {
                token.throwIfCancelled();
            }
        }
        token.throwIfCancelled();
        return matches;
    }

    Candidate saved(String keyword, String ref, CancellationToken token) throws IOException {
        return saved(keyword, ref, token, null);
    }

    Candidate saved(String keyword, String ref, CancellationToken token, Progress progress)
            throws IOException {
        token.throwIfCancelled();
        Link cached = urls.get(ref);
        if (cached != null) return new Candidate(cached.source, "", keyword, ref, "手动指定", 1);
        return findBound(search(keyword, 0, token, progress), ref, token);
    }

    Candidate earlySaved(String ref, CancellationToken token, JSONObject snapshot)
            throws IOException {
        token.throwIfCancelled();
        if (snapshot == null || !snapshot.optBoolean("success")) return null;
        return findBound(readShows(snapshot), ref, token);
    }

    // Never substitute a similar programme or a different platform for an explicitly pinned item.
    private Candidate findBound(List<Show> list, String ref, CancellationToken token)
            throws IOException {
        for (Show show : list) {
            token.throwIfCancelled();
            try {
                for (Candidate item : listEpisodes(show.origin, show.id, token)) {
                    if (item.boundEpisodeId.equals(ref)) return item;
                }
            } catch (IOException expired) {
                token.throwIfCancelled();
            }
        }
        return null;
    }

    @Override
    public EpisodeSession openSession(String ref, CancellationToken token) throws IOException {
        token.throwIfCancelled();
        EpisodeSession hit = sessions.get(ref);
        if (hit != null) return hit;
        Link link = urls.get(ref);
        if (link == null) throw new IOException("弹幕来源已过期，请重新匹配");
        // The built-in TV path never falls back to downloading an entire episode.
        if (!engine.supportsWindow(link.url)) throw new IOException("该来源不支持按时间加载");
        EpisodeSession session = new EpisodeSession(ref, true, null, null);
        token.throwIfCancelled();
        activeUrls.put(session, link);
        sessions.put(ref, session);
        return session;
    }

    // Only consider the current exact matches. Reopening a dense window must not wait
    // for another origin that failed on the first attempt.
    List<Candidate> cachedFirst(List<Candidate> matches, int index, int minimum) {
        if (matches.size() < 2) return matches;
        for (Candidate match : matches) {
            List<DanmuItem> rows = windows.get(match.boundEpisodeId + "#" + index);
            if (rows == null || rows.size() < minimum || !canReopen(match.boundEpisodeId)) continue;
            if (matches.get(0) == match) break;
            List<Candidate> preferred = new ArrayList<>(matches);
            preferred.remove(match);
            preferred.add(0, match);
            return preferred;
        }
        return matches;
    }

    @Override
    public List<DanmuItem> fetchWindow(EpisodeSession session, int index, CancellationToken token)
            throws IOException {
        token.throwIfCancelled();
        if (index < 0 || index >= 86400000 / WINDOW) return Collections.emptyList();
        String ref = session.boundEpisodeId;
        String key = ref + "#" + index;
        List<DanmuItem> cached = windows.get(key);
        if (cached != null) {
            engine.trace(
                    "phase=provider-window cache=hit window=" + index + " count=" + cached.size());
            return cached;
        }
        // The preview, completed search and renderer can ask for different slices of one
        // platform segment. Only its owner does I/O. Cancellation of a waiter is independent.
        synchronized (loading) {
            while (loading.contains(ref)) {
                token.throwIfCancelled();
                try {
                    loading.wait(40L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new CancelledException("弹幕请求已取消");
                }
            }
            token.throwIfCancelled();
            cached = windows.get(key);
            if (cached != null) {
                engine.trace(
                        "phase=provider-window cache=joined window="
                                + index
                                + " count="
                                + cached.size());
                return cached;
            }
            loading.add(ref);
        }
        try {
            long start = (long) index * WINDOW, end = start + WINDOW;
            int first = index, last = index;
            Link link = activeUrls.get(session);
            if (link == null) throw new IOException("弹幕分段已过期");
            long called = System.nanoTime();
            JSONObject reply =
                    call(
                            "window",
                            args(
                                    "url", link.url, "startMs", start, "endMs", end, "ctTvId",
                                    link.tvId),
                            8000,
                            token);
            long engineNanos = System.nanoTime() - called;
            JSONArray bridge = reply.optJSONArray("comments");
            int bridgeRows = bridge == null ? 0 : bridge.length();
            long parsing = System.nanoTime();
            List<DanmuItem> source = parse(reply, token);
            long parseNanos = System.nanoTime() - parsing;
            long from = reply.optLong("rangeStartMs", -1), to = reply.optLong("rangeEndMs", -1);
            if (from >= 0 && from <= start && to > start && to <= 86400000 && to - from <= 360000) {
                first = (int) ((from + WINDOW - 1) / WINDOW);
                last = Math.max(index, (int) (to / WINDOW) - 1);
            }
            Map<Integer, List<DanmuItem>> slices = new LinkedHashMap<>();
            for (int i = first; i <= last; i++) slices.put(i, new ArrayList<>());
            for (DanmuItem item : source) {
                int at = (int) (item.timeMs / WINDOW);
                if (at > last) break;
                List<DanmuItem> slice = slices.get(at);
                if (slice != null) slice.add(item);
            }
            token.throwIfCancelled();
            for (Map.Entry<Integer, List<DanmuItem>> entry : slices.entrySet()) {
                List<DanmuItem> rows = entry.getValue();
                // A second stride through the bridge sample can erase a sparse middle.
                entry.setValue(
                        rows.size() <= PER_WINDOW
                                ? Collections.unmodifiableList(rows)
                                : DanmuSegmentCache.sampleWindow(
                                        rows, (long) entry.getKey() * WINDOW, PER_WINDOW));
                windows.put(ref + "#" + entry.getKey(), entry.getValue());
            }
            List<DanmuItem> result = slices.get(index);
            engine.trace(
                    "phase=provider-window cache=miss window="
                            + index
                            + " nativeValid="
                            + reply.optLong("nativeValid", -1)
                            + " bridgeRows="
                            + bridgeRows
                            + " parsedRows="
                            + source.size()
                            + " count="
                            + result.size()
                            + " engineNs="
                            + engineNanos
                            + " parseNs="
                            + parseNanos);
            return result;
        } finally {
            synchronized (loading) {
                loading.remove(ref);
                loading.notifyAll();
            }
        }
    }

    private static List<DanmuItem> parse(JSONObject result, CancellationToken token)
            throws IOException {
        JSONArray rows = result.optJSONArray("comments");
        List<DanmuItem> out = new ArrayList<>();
        if (rows == null) return out;
        for (int i = 0; i < rows.length() && out.size() < 6000; i++) {
            if ((i & 63) == 0) token.throwIfCancelled();
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            double seconds = row.optDouble("time", -1);
            String text = row.optString("text", "").trim();
            if (!(seconds >= 0 && seconds < 86400) || text.isEmpty() || text.length() > 500)
                continue;
            int mode = row.optInt("mode", 0);
            String color = row.optString("color", "");
            int rgb = 0xffffff;
            if (RGB.matcher(color).matches()) rgb = Integer.parseInt(color.substring(1), 16);
            else if (row.opt("color") instanceof Number) rgb = row.optInt("color", rgb);
            long when = Math.round(seconds * 1000);
            out.add(
                    new DanmuItem(
                            when + ":" + i, when, mode == 1 ? 4 : mode == 2 ? 5 : 1, rgb, text));
        }
        Collections.sort(out, (a, b) -> Long.compare(a.timeMs, b.timeMs));
        return out;
    }
}
