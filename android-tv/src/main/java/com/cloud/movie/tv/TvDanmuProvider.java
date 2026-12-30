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
    private static final String[] TIMING_FIELDS = {
        "edition",
        "version",
        "timeline",
        "timelineId",
        "duration",
        "durationMs",
        "durationSec",
        "offset",
        "offsetMs",
        "offsetSec",
        "timeOffsetMs",
        "intro",
        "introMs",
        "introSec",
        "introDurationMs"
    };

    // Missing on both sides is allowed; an invalid explicit field is never evidence.
    // Keep the unit in the key. In particular, never guess what a bare duration means.
    private static Map<String, String> timing(JSONObject row) {
        Map<String, String> result = null;
        for (String key : TIMING_FIELDS) {
            if (!row.has(key)) continue;
            Object raw = row.opt(key);
            if (!(raw instanceof String || raw instanceof Number)) return null;
            String value = raw.toString().trim();
            if (value.isEmpty() || value.length() > 128) return null;
            if (key.startsWith("duration")
                    || key.startsWith("intro")
                    || key.startsWith("offset")
                    || key.equals("timeOffsetMs")) {
                try {
                    java.math.BigDecimal n = new java.math.BigDecimal(value);
                    if ((key.startsWith("duration") && n.signum() <= 0)
                            || (key.startsWith("intro") && n.signum() < 0)) return null;
                    value = n.stripTrailingZeros().toString();
                } catch (NumberFormatException | ArithmeticException invalid) {
                    return null;
                }
            }
            if (result == null) result = new HashMap<>();
            result.put(key, value);
        }
        return result == null ? Collections.emptyMap() : Collections.unmodifiableMap(result);
    }

    private static final class Link {
        final String url, tvId, source;
        final Map<String, String> catalogTiming;
        volatile Map<String, String> windowTiming = Collections.emptyMap();

        Link(String url, JSONObject row, String origin) {
            this.url = url;
            this.source = origin;
            catalogTiming = timing(row);
            String id = row.optString("ctTvId", "");
            tvId =
                    "builtin:iqiyi".equals(origin)
                                    && url.startsWith("https://www.iqiyi.com/")
                                    && id.matches("[1-9][0-9]{0,17}")
                            ? id
                            : "";
        }

        // A later empty slice or prefetch cannot erase evidence from the mounted preview.
        void observeWindow(JSONObject reply) {
            Map<String, String> known = windowTiming;
            if (known == null) return;
            Map<String, String> next = timing(reply);
            if (next == null || known.isEmpty()) {
                windowTiming = next;
            } else if (!next.isEmpty() && !next.equals(known)) {
                Map<String, String> merged = new HashMap<>(known);
                for (Map.Entry<String, String> entry : next.entrySet()) {
                    String prior = merged.put(entry.getKey(), entry.getValue());
                    if (prior != null && !prior.equals(entry.getValue())) {
                        windowTiming = null;
                        return;
                    }
                }
                windowTiming = Collections.unmodifiableMap(merged);
            }
        }
    }

    private final Recent<Link> urls = new Recent<>(4096);
    private final Recent<EpisodeSession> sessions = new Recent<>(2);
    // One six-minute segment plus a minute across the boundary on a 32-bit TV.
    private final Recent<List<DanmuItem>> windows = new Recent<>(14);
    // A static document follows the active episode, not the five-minute catalogue
    // timer. Keep only the latest one, without extending the lifetime of its session.
    private final Map<EpisodeSession, List<DanmuItem>> documents =
            Collections.synchronizedMap(new WeakHashMap<EpisodeSession, List<DanmuItem>>());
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

    private static boolean sameEdition(Candidate current, Candidate alternative) {
        return current.catalogYear > 0
                && current.catalogYear == alternative.catalogYear
                && current.timing != null
                && current.timing.equals(alternative.timing)
                && TvDanmuMatch.sameTimeline(
                        current.animeTitle,
                        current.episodeTitle,
                        alternative.animeTitle,
                        alternative.episodeTitle,
                        current.catalogYear);
    }

    static boolean confirms(Candidate current, List<Candidate> complete) {
        for (Candidate match : complete) {
            if (current.boundEpisodeId.equals(match.boundEpisodeId))
                return sameEdition(current, match);
        }
        return false;
    }

    boolean sameTimeline(Candidate current, Candidate alternative) {
        Link left = urls.get(current.boundEpisodeId), right = urls.get(alternative.boundEpisodeId);
        return left != null
                && right != null
                && !pageKey(left.url).equals(pageKey(right.url))
                && sameEdition(current, alternative);
    }

    // A window reader can add duration or alignment information after selection.
    // Compare only after both actual sessions have returned their current slices.
    boolean aligned(EpisodeSession current, EpisodeSession alternative, Candidate selected) {
        Link left = activeUrls.get(current), right = activeUrls.get(alternative);
        if (left == null
                || right == null
                || selected.timing == null
                || !selected.timing.equals(left.catalogTiming)
                || !selected.timing.equals(right.catalogTiming)) return false;
        Map<String, String> observed = left.windowTiming;
        if (observed == null || !observed.equals(right.windowTiming)) return false;
        for (Map.Entry<String, String> entry : observed.entrySet()) {
            String expected = selected.timing.get(entry.getKey());
            if (expected != null && !expected.equals(entry.getValue())) return false;
        }
        return true;
    }

    static boolean searchable(String keyword) {
        return keyword != null
                && !keyword.trim().isEmpty()
                && keyword.length() <= 120
                && !keyword.matches(
                        "(?is).*(?:[\\p{Cntrl}/\\\\]|://|\\b(?:file|content|magnet|data):|[?&](?:token|key|auth)=).*");
    }

    private List<Show> search(
            String keyword,
            int season,
            CancellationToken token,
            Progress progress,
            boolean refresh,
            boolean extra)
            throws IOException {
        token.throwIfCancelled();
        if (!searchable(keyword)) return Collections.emptyList();
        String key = (extra ? "extra" : Integer.toString(season)) + "\n" + keyword;
        List<Show> hit = refresh ? null : shows.get(key);
        if (hit != null) return hit;
        JSONObject input =
                extra
                        ? args("keyword", keyword, "ctSupplement", true)
                        : season > 0
                                ? args("keyword", keyword, "season", season)
                                : args("keyword", keyword);
        JSONObject response = engine.search(input, extra ? 5000 : 15000, token, progress);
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
        if ("builtin:imgo".equals(origin) || "builtin:mgtv".equals(origin)) return "芒果TV";
        if ("builtin:bilibili".equals(origin)) return "哔哩哔哩";
        if ("builtin:360".equals(origin)) return "360 影视";
        if ("builtin:sohu".equals(origin)) return "搜狐视频";
        if ("builtin:leshi".equals(origin)) return "乐视视频";
        if ("builtin:migu".equals(origin)) return "咪咕视频";
        if ("builtin:hanjutv".equals(origin)) return "韩剧TV";
        if ("builtin:renren".equals(origin)) return "人人视频";
        if ("builtin:aiyifan".equals(origin)) return "爱壹帆";
        if ("builtin:douban-tencent".equals(origin)) return "豆瓣 · 腾讯视频";
        if ("builtin:douban-iqiyi".equals(origin)) return "豆瓣 · 爱奇艺";
        if ("builtin:douban-youku".equals(origin)) return "豆瓣 · 优酷";
        if ("builtin:douban-bilibili".equals(origin)) return "豆瓣 · 哔哩哔哩";
        return "内置平台";
    }

    @Override
    public List<AnimeHit> searchAnimes(String keyword, CancellationToken token) throws IOException {
        return searchAnimes(keyword, 0, token);
    }

    List<AnimeHit> searchAnimes(String keyword, int preferredYear, CancellationToken token)
            throws IOException {
        return searchAnimes(keyword, preferredYear, token, null);
    }

    interface FirstHits {
        void ready(List<AnimeHit> rows);
    }

    List<AnimeHit> searchAnimes(
            String keyword, int preferredYear, CancellationToken token, FirstHits first)
            throws IOException {
        if (!searchable(keyword)) throw new IOException("请输入节目名称，不要输入网址或文件路径");
        List<AnimeHit> out = new ArrayList<>(),
                exact = new ArrayList<>(),
                related = new ArrayList<>();
        String wanted = TvDanmuMatch.query(keyword);
        IOException failure = null;
        for (boolean extra : new boolean[] {false, true}) {
            List<Show> batch;
            try {
                batch = search(keyword, 0, token, null, false, extra);
            } catch (IOException unavailable) {
                token.throwIfCancelled();
                failure = unavailable;
                continue;
            }
            for (Show show : batch) {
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
            // Publish only rows guaranteed to stay at the front after ranking.
            // A later exact result can still outrank a spin-off or remake.
            List<AnimeHit> prefix = preferredYear > 0 ? out : exact;
            if (!extra && first != null && !prefix.isEmpty()) first.ready(new ArrayList<>(prefix));
        }
        token.throwIfCancelled();
        out.addAll(exact);
        out.addAll(related);
        if (out.isEmpty() && failure != null) throw failure;
        return out;
    }

    void refresh() {
        shows.clear();
        windows.clear();
        documents.clear();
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
            Link link = new Link(url, row, origin);
            pending.put(ref, link);
            list.add(
                    new Candidate(
                            origin,
                            id,
                            data.optString("animeTitle", ""),
                            ref,
                            label,
                            1,
                            0,
                            link.catalogTiming));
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
        IOException failure = null;
        try {
            List<Candidate> primary = select(query, year, movie, token, null, progress, false);
            if (!primary.isEmpty()) return primary;
        } catch (IOException failed) {
            token.throwIfCancelled();
            failure = failed;
        }
        List<Candidate> extra = select(query, year, movie, token, null, progress, true);
        if (extra.isEmpty() && failure != null) throw failure;
        return extra;
    }

    // Probe the remaining platforms only for an automatic sparse or failed window.
    // Never retry a page just because it appeared in a second catalogue.
    List<Candidate> more(
            MatchQuery query,
            int year,
            boolean movie,
            CancellationToken token,
            List<Candidate> previous)
            throws IOException {
        token.throwIfCancelled();
        Set<String> tried = new HashSet<>();
        for (Candidate item : previous) {
            Link link = urls.get(item.boundEpisodeId);
            if (link != null) tried.add(pageKey(link.url));
        }
        List<Candidate> out = new ArrayList<>();
        for (Candidate item : select(query, year, movie, token, null, null, true)) {
            Link link = urls.get(item.boundEpisodeId);
            if (link != null && tried.add(pageKey(link.url))) out.add(item);
        }
        return out;
    }

    private static final String YOUKU = "https://v.youku.com/";
    private static final java.util.regex.Pattern VIDEO_ID =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,128}(?:=|%3[Dd]){0,2}");

    // 360 supplies the same Youku VID in a query with escaped padding and referral
    // fields. Never collapse a URL containing a second VID or another content selector.
    static String pageKey(String url) {
        if (!url.startsWith(YOUKU) || url.indexOf('#') >= 0) return url;
        String[] parts = url.substring(YOUKU.length()).split("\\?", 2);
        String path = parts[0], id = null;
        if (path.startsWith("v_show/id_") && path.endsWith(".html")) {
            id = path.substring("v_show/id_".length(), path.length() - 5);
        } else if (!path.equals("video")) return url;
        if (parts.length == 2)
            for (String field : parts[1].split("&", -1)) {
                if (field.startsWith("vid=") && id == null) id = field.substring(4);
                else if (!field.startsWith("refer=")
                        && !field.startsWith("tpa=")
                        && !field.startsWith("from=")) return url;
            }
        if (id == null || !VIDEO_ID.matcher(id).matches()) return url;
        return "youku:" + id.replace("%3D", "=").replace("%3d", "=");
    }

    // A completed platform may supply a playable window while other searches are still in flight.
    // Never replace the full manual catalog with a partial group.
    Candidate early(
            MatchQuery query, int year, boolean movie, CancellationToken token, JSONObject snapshot)
            throws IOException {
        if (snapshot == null || !snapshot.optBoolean("success", false)) return null;
        List<Candidate> hits = select(query, year, movie, token, snapshot, null, false);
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
            Progress progress,
            boolean extra)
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
                snapshot == null
                        ? search(keyword, season, token, progress, false, extra)
                        : readShows(snapshot);
        for (Show show : results) {
            List<Show> group = groups.get(show.origin);
            if (group == null) {
                group = new ArrayList<>();
                groups.put(show.origin, group);
            }
            group.add(show);
        }
        // Compare distinct pages, not directory entries. A duplicate from the 360
        // catalogue must not consume one of the TV's three window attempts.
        Map<String, Candidate> pages = new LinkedHashMap<>();
        String wanted = TvDanmuMatch.episodeLabel(query.title, query.episodeTitle);
        for (List<Show> group : groups.values()) {
            List<String> names = new ArrayList<>(), years = new ArrayList<>();
            for (Show show : group) {
                names.add(show.name);
                years.add(show.year);
            }
            int index = TvDanmuMatch.series(query.title, season, year, names, years, wanted);
            if (index < 0) continue;
            Show show = group.get(index);
            try {
                List<Candidate> choices = listEpisodes(show.origin, show.id, token);
                List<String> labels = new ArrayList<>();
                Map<String, Candidate> seen = new HashMap<>();
                Set<String> conflicts = new HashSet<>();
                Set<String> timingConflicts = new HashSet<>();
                for (Candidate item : choices) {
                    if ((labels.size() & 31) == 0) token.throwIfCancelled();
                    String label = TvDanmuMatch.episodeLabel(show.name, item.episodeTitle);
                    Candidate earlier = seen.put(item.boundEpisodeId, item);
                    String prior =
                            earlier == null
                                    ? null
                                    : TvDanmuMatch.episodeLabel(show.name, earlier.episodeTitle);
                    if (earlier != null && !Objects.equals(earlier.timing, item.timing))
                        timingConflicts.add(item.boundEpisodeId);
                    if (prior != null && !prior.equals(label)) conflicts.add(item.boundEpisodeId);
                    labels.add(label.equals(prior) ? "" : label);
                }
                int expected = season > 0 ? season : TvDanmuMatch.season(show.name, "");
                int found =
                        TvDanmuMatch.episode(
                                wanted, expected, year, labels, movie ? query.title : "");
                if (found < 0) continue;
                Candidate picked = choices.get(found);
                if (conflicts.contains(picked.boundEpisodeId)) continue;
                Link link = urls.get(picked.boundEpisodeId);
                if (link == null) continue;
                String page = pageKey(link.url);
                Candidate prior = pages.get(page);
                if (prior == null || "builtin:360".equals(prior.sourceOrigin))
                    pages.put(
                            page,
                            new Candidate(
                                    show.origin,
                                    show.id,
                                    show.name,
                                    picked.boundEpisodeId,
                                    picked.episodeTitle,
                                    1,
                                    TvDanmuMatch.releaseYear(show.name, show.year),
                                    timingConflicts.contains(picked.boundEpisodeId)
                                            ? null
                                            : picked.timing));
            } catch (IOException failed) {
                token.throwIfCancelled();
            }
        }
        token.throwIfCancelled();
        return new ArrayList<>(pages.values());
    }

    Candidate saved(String keyword, String ref, CancellationToken token) throws IOException {
        return saved(keyword, ref, token, null);
    }

    Candidate saved(String keyword, String ref, CancellationToken token, Progress progress)
            throws IOException {
        token.throwIfCancelled();
        Link cached = urls.get(ref);
        if (cached != null) return new Candidate(cached.source, "", keyword, ref, "手动指定", 1);
        IOException failure = null;
        for (boolean extra : new boolean[] {false, true}) {
            try {
                Candidate hit =
                        findBound(search(keyword, 0, token, progress, false, extra), ref, token);
                if (hit != null) return hit;
            } catch (IOException failed) {
                token.throwIfCancelled();
                failure = failed;
            }
        }
        if (failure != null) throw failure;
        return null;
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
        // Use the bounded window bridge only. Static feeds return a sampled
        // document once, without invoking the legacy full-episode method.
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

    // The platform reader coalesces all windows behind one owner per episode.
    @Override
    public boolean supportsParallelWindows() {
        return false;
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
            long engineNanos = 0, parseNanos = 0, nativeValid = -1;
            int bridgeRows = 0;
            List<DanmuItem> source = documents.get(session);
            if (source == null) {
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
                link.observeWindow(reply);
                engineNanos = System.nanoTime() - called;
                JSONArray bridge = reply.optJSONArray("comments");
                bridgeRows = bridge == null ? 0 : bridge.length();
                long parsing = System.nanoTime();
                source = parse(reply, token);
                nativeValid = reply.optLong("nativeValid", -1);
                parseNanos = System.nanoTime() - parsing;
                // An explicit empty file also covers the episode. A failed,
                // missing or malformed response must remain retryable.
                if (reply.optBoolean("completeEpisode", false)) {
                    if (bridge == null || (bridgeRows > 0 && source.isEmpty()))
                        throw new IOException("弹幕文件内容无效");
                    token.throwIfCancelled();
                    synchronized (documents) {
                        documents.clear();
                        documents.put(session, source);
                    }
                }
                long from = reply.optLong("rangeStartMs", -1), to = reply.optLong("rangeEndMs", -1);
                if (from >= 0
                        && from <= start
                        && to > start
                        && to <= 86400000
                        && to - from <= 360000) {
                    first = (int) ((from + WINDOW - 1) / WINDOW);
                    last = Math.max(index, (int) (to / WINDOW) - 1);
                }
            }
            Map<Integer, List<DanmuItem>> slices = new LinkedHashMap<>();
            for (int i = first; i <= last; i++) slices.put(i, new ArrayList<>());
            // Parsed rows are sorted. A late seek into a static file should not
            // walk the entire prefix of the episode on every cache miss.
            int low = 0, high = source.size();
            long begin = (long) first * WINDOW;
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (source.get(mid).timeMs < begin) low = mid + 1;
                else high = mid;
            }
            for (int i = low; i < source.size(); i++) {
                DanmuItem item = source.get(i);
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
                            + nativeValid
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
