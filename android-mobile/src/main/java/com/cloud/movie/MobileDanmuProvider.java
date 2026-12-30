package com.cloud.movie;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.*;

/** Account-scoped, memory-only adapter for the packaged catalog. No website token or video headers. */
final class MobileDanmuProvider implements DanmuProvider {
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

        Show(JSONObject data) {
            name = data.optString("animeTitle").trim();
            origin = "builtin:" + data.optString("source").trim();
            id = data.optString("animeId");
            year =
                    MobileDanmuMatch.releaseDate(
                            data.optString("startDate", ""), data.optString("year", ""));
        }

        Candidate summary() {
            return new Candidate(origin, id, name, "", "", 0);
        }
    }

    private final Recent<List<Show>> shows = new Recent<>(10);
    private final Recent<List<Candidate>> episodes = new Recent<>(20);

    private static final class Link {
        private static final String[] TIMING_FIELDS = {
            "version",
            "edition",
            "timeline",
            "timelineId",
            "offsetMs",
            "offset",
            "offsetSec",
            "timeOffsetMs",
            "durationMs",
            "durationSec",
            "duration",
            "intro",
            "introMs",
            "introSec",
            "introDurationMs"
        };
        final String url, tvId;
        final Map<String, String> timing;
        volatile Map<String, String> windowTiming = Collections.emptyMap();

        Link(String url, JSONObject row, String origin) {
            this.url = url;
            timing = timing(row);
            String id = row.optString("ctTvId", "");
            tvId =
                    "builtin:iqiyi".equals(origin)
                                    && url.startsWith("https://www.iqiyi.com/")
                                    && id.matches("[1-9][0-9]{0,17}")
                            ? id
                            : "";
        }

        // Preserve units. Missing on both sides is allowed, malformed explicit values are not.
        static Map<String, String> timing(JSONObject row) {
            Map<String, String> tags = null;
            for (String field : TIMING_FIELDS) {
                if (!row.has(field)) continue;
                Object raw = row.opt(field);
                if (!(raw instanceof Number || raw instanceof String)) return null;
                String value = raw.toString().trim();
                if (value.isEmpty() || value.length() > 128) return null;
                if (field.startsWith("duration")
                        || field.startsWith("intro")
                        || field.startsWith("offset")
                        || field.equals("timeOffsetMs")) {
                    try {
                        java.math.BigDecimal n = new java.math.BigDecimal(value);
                        if ((field.startsWith("duration") && n.signum() <= 0)
                                || (field.startsWith("intro") && n.signum() < 0)) return null;
                        value = n.stripTrailingZeros().toString();
                    } catch (NumberFormatException | ArithmeticException invalid) {
                        return null;
                    }
                }
                if (tags == null) tags = new HashMap<>();
                tags.put(field, value);
            }
            return tags == null ? Collections.emptyMap() : Collections.unmodifiableMap(tags);
        }

        // A later slice (including prefetch) may add evidence, never erase a conflict.
        synchronized void observe(Map<String, String> next) {
            if (windowTiming == null || windowTiming.equals(next)) return;
            if (next == null || windowTiming.isEmpty()) {
                windowTiming = next;
            } else if (!next.isEmpty()) {
                Map<String, String> merged = new HashMap<>(windowTiming);
                for (Map.Entry<String, String> field : next.entrySet()) {
                    String previous = merged.put(field.getKey(), field.getValue());
                    if (previous != null && !previous.equals(field.getValue())) {
                        windowTiming = null;
                        return;
                    }
                }
                windowTiming = Collections.unmodifiableMap(merged);
            }
        }
    }

    private final Recent<Link> urls = new Recent<>(8192);
    // A playing job owns only its verified pages, even after the five-minute
    // catalogue LRU expires. Manual and approximate matches never enter this map.
    private final Map<Candidate, Link> verified =
            Collections.synchronizedMap(new WeakHashMap<Candidate, Link>());
    private final Recent<EpisodeSession> sessions = new Recent<>(3);

    private static final class Slice {
        final List<DanmuItem> rows;
        final Link source;

        Slice(List<DanmuItem> rows, Link source) {
            this.rows = rows;
            this.source = source;
        }
    }

    // Two complete six-minute segments, or twelve one-minute segments.
    private final Recent<Slice> windows = new Recent<>(24);
    // A static document follows the active episode, not the five-minute catalogue
    // timer. Keep only the latest one, without extending the lifetime of its session.
    private final Map<EpisodeSession, List<DanmuItem>> documents =
            Collections.synchronizedMap(new WeakHashMap<EpisodeSession, List<DanmuItem>>());
    private final Set<String> loading = new HashSet<>();
    // An active playback can outlive both the catalog TTL and the session LRU.
    private final Map<EpisodeSession, Link> activeUrls =
            Collections.synchronizedMap(new WeakHashMap<EpisodeSession, Link>());

    MobileDanmuProvider(Engine engine) {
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
            for (int i = 0; i < results.length() && data.size() < 60; i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                Show show = new Show(item);
                if (!show.id.isEmpty() && !show.name.isEmpty()) data.add(show);
            }
        return data;
    }

    List<Candidate> programs(String keyword, CancellationToken token) throws IOException {
        return programs(keyword, token, false);
    }

    // Opening the picker is cheap. A deliberate search can replace an incomplete catalogue
    // without invalidating a playing session or another title after a network failure.
    List<Candidate> programs(String keyword, CancellationToken token, boolean refresh)
            throws IOException {
        return programs(keyword, token, refresh, null);
    }

    interface FirstPrograms {
        void ready(List<Candidate> rows);
    }

    List<Candidate> programs(
            String keyword, CancellationToken token, boolean refresh, FirstPrograms first)
            throws IOException {
        List<Candidate> out = new ArrayList<>();
        IOException failure = null;
        for (boolean extra : new boolean[] {false, true}) {
            try {
                for (Show show : search(keyword, 0, token, null, refresh, extra))
                    out.add(show.summary());
            } catch (IOException unavailable) {
                token.throwIfCancelled();
                failure = unavailable;
            }
            // Keep the visible order stable. Only append after this independent snapshot.
            if (!extra && first != null && !out.isEmpty()) first.ready(new ArrayList<>(out));
        }
        token.throwIfCancelled();
        if (out.isEmpty() && failure != null) throw failure;
        return out;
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
        for (int i = 0; i < rows.length() && list.size() < 1500; i++) {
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
        return match(query, 0, false, token);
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
            Link link = verified.get(item);
            if (link == null) link = urls.get(item.boundEpisodeId);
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
        int season = MobileDanmuMatch.season(query.title, query.episodeTitle);
        if (season < 0 || (season > 0 && query.seasonNumber > 0 && season != query.seasonNumber))
            return Collections.emptyList();
        if (season == 0) season = query.seasonNumber;
        if (!searchable(query.title)) return Collections.emptyList();
        String keyword = MobileDanmuMatch.query(query.title);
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
        Map<String, Candidate> pages = new LinkedHashMap<>();
        String wanted = MobileDanmuMatch.episodeLabel(query.title, query.episodeTitle);
        for (List<Show> group : groups.values()) {
            List<String> names = new ArrayList<>(), years = new ArrayList<>();
            for (Show show : group) {
                names.add(show.name);
                years.add(show.year);
            }
            int index = MobileDanmuMatch.series(query.title, season, year, names, years, wanted);
            if (index < 0) continue;
            Show show = group.get(index);
            try {
                List<Candidate> choices = listEpisodes(show.origin, show.id, token);
                List<String> labels = new ArrayList<>();
                // Keep the original indices for manual selection. Identical rows can repeat,
                // but a single page labelled as two episodes cannot key two distinct windows.
                Map<String, String> seen = new HashMap<>();
                Set<String> conflicts = new HashSet<>();
                MobileDanmuMatch.EpisodeLabels clean =
                        new MobileDanmuMatch.EpisodeLabels(show.name);
                for (Candidate item : choices) {
                    if ((labels.size() & 31) == 0) token.throwIfCancelled();
                    String label = clean.clean(item.episodeTitle);
                    String prior = seen.put(item.boundEpisodeId, label);
                    if (prior != null && !prior.equals(label)) conflicts.add(item.boundEpisodeId);
                    labels.add(label.equals(prior) ? "" : label);
                }
                int expected = season > 0 ? season : MobileDanmuMatch.season(show.name, "");
                int found =
                        MobileDanmuMatch.episode(
                                wanted, expected, year, labels, movie ? query.title : "");
                if (found < 0) continue;
                Candidate picked = choices.get(found);
                if (conflicts.contains(picked.boundEpisodeId)) continue;
                // A direct catalogue and 360 can point to the same page. Keep source-specific
                // references in the picker, but compare its current window only once.
                Link link = urls.get(picked.boundEpisodeId);
                if (link == null) continue;
                String page = pageKey(link.url);
                Candidate prior = pages.get(page);
                if (prior == null || "builtin:360".equals(prior.sourceOrigin)) {
                    Candidate hit =
                            new Candidate(
                                    show.origin,
                                    show.id,
                                    show.name,
                                    picked.boundEpisodeId,
                                    picked.episodeTitle,
                                    1);
                    pages.put(page, hit);
                    if (!movie
                            && link.timing != null
                            && year > 0
                            && year == MobileDanmuMatch.releaseYear(show.name, show.year)
                            && engine.supportsWindow(link.url)
                            && MobileDanmuMatch.sameEdition(
                                    query.title,
                                    query.episodeTitle,
                                    show.name,
                                    picked.episodeTitle,
                                    year)) verified.put(hit, link);
                }
            } catch (IOException failed) {
                token.throwIfCancelled();
            }
        }
        token.throwIfCancelled();
        return new ArrayList<>(pages.values());
    }

    Candidate saved(String keyword, String ref, CancellationToken token) throws IOException {
        token.throwIfCancelled();
        if (urls.get(ref) != null)
            return new Candidate("builtin:manual", "", keyword, ref, "手动指定", 1);
        IOException failure = null;
        for (boolean extra : new boolean[] {false, true}) {
            try {
                Candidate hit =
                        findBound(search(keyword, 0, token, null, false, extra), ref, token);
                if (hit != null) return hit;
            } catch (IOException failed) {
                token.throwIfCancelled();
                failure = failed;
            }
        }
        if (failure != null) throw failure;
        return null;
    }

    private Candidate findBound(List<Show> list, String ref, CancellationToken token)
            throws IOException {
        for (Show program : list) {
            token.throwIfCancelled();
            try {
                for (Candidate item : listEpisodes(program.origin, program.id, token)) {
                    if (item.boundEpisodeId.equals(ref)) return item;
                }
            } catch (IOException failed) {
                token.throwIfCancelled();
            }
        }
        return null;
    }

    boolean canReopen(String ref) {
        return sessions.get(ref) != null || urls.get(ref) != null;
    }

    boolean verified(Candidate item) {
        return verified.containsKey(item);
    }

    // An early exact group may later become ambiguous. The complete automatic
    // selection must still contain the same show, episode page and timing.
    boolean confirmed(Candidate current, List<Candidate> matches) {
        Link link = verified.get(current);
        if (link == null || matches == null) return false;
        for (Candidate item : matches) {
            if (item == current) return true;
            if (!current.boundEpisodeId.equals(item.boundEpisodeId)
                    || !current.animeId.equals(item.animeId)) continue;
            Link complete = verified.get(item);
            if (complete != null && complete.timing.equals(link.timing)) return true;
        }
        return false;
    }

    boolean comparable(Candidate current, Candidate other) {
        Link a = verified.get(current), b = verified.get(other);
        return a != null
                && b != null
                && !pageKey(a.url).equals(pageKey(b.url))
                && a.timing.equals(b.timing);
    }

    // The platform may report duration or edition only when reading the comments.
    // Compare actual sessions after both reads, including conflicting catalogue values.
    boolean aligned(Candidate selected, EpisodeSession current, EpisodeSession alternative) {
        Link expected = verified.get(selected);
        Link left = activeUrls.get(current), right = activeUrls.get(alternative);
        if (expected == null
                || left == null
                || right == null
                || !selected.boundEpisodeId.equals(current.boundEpisodeId)
                || !expected.timing.equals(left.timing)
                || !expected.timing.equals(right.timing)) return false;
        Map<String, String> observed = left.windowTiming;
        if (observed == null || !observed.equals(right.windowTiming)) return false;
        for (Map.Entry<String, String> field : observed.entrySet()) {
            String catalog = expected.timing.get(field.getKey());
            if (catalog != null && !catalog.equals(field.getValue())) return false;
        }
        return true;
    }

    EpisodeSession openVerified(Candidate item, CancellationToken token) throws IOException {
        Link link = verified.get(item);
        if (link == null) throw new IOException("弹幕来源已失效");
        token.throwIfCancelled();
        urls.put(item.boundEpisodeId, link);
        return openSession(item.boundEpisodeId, token);
    }

    @Override
    public EpisodeSession openSession(String ref, CancellationToken token) throws IOException {
        token.throwIfCancelled();
        EpisodeSession hit = sessions.get(ref);
        if (hit != null) return hit;
        Link link = urls.get(ref);
        if (link == null) throw new IOException("弹幕来源已过期，请重新匹配");
        String url = link.url;
        boolean windowed = engine.supportsWindow(url);
        List<DanmuItem> items = null;
        if (!windowed) {
            long called = System.nanoTime();
            JSONObject full = call("comments", args("url", url), 22000, token);
            long parsing = System.nanoTime();
            items = parse(full, token);
            long parsed = System.nanoTime();
            JSONArray rows = full.optJSONArray("comments");
            engine.trace(
                    "phase=provider-full bridgeRows="
                            + (rows == null ? 0 : rows.length())
                            + " parsedRows="
                            + items.size()
                            + " engineNs="
                            + (parsing - called)
                            + " parseNs="
                            + (parsed - parsing));
            if (items.isEmpty()) throw new IOException("该来源暂无可用弹幕");
        }
        EpisodeSession session = new EpisodeSession(ref, windowed, null, items);
        token.throwIfCancelled();
        if (windowed) activeUrls.put(session, link);
        sessions.put(ref, session);
        return session;
    }

    // Only consider the current exact matches. Reopening a dense window must not wait
    // for another origin that failed on the first attempt.
    List<Candidate> cachedFirst(List<Candidate> matches, int index, int minimum) {
        if (matches.size() < 2) return matches;
        for (Candidate match : matches) {
            Slice slice = windows.get(match.boundEpisodeId + "#" + index);
            if (slice == null || slice.rows.size() < minimum) continue;
            if (sessions.get(match.boundEpisodeId) == null) {
                // A slice can outlive its full episode. Reopening that URL would download
                // the whole file before the already cached slice could be displayed.
                Link link = urls.get(match.boundEpisodeId);
                if (link == null || !engine.supportsWindow(link.url)) continue;
            }
            if (matches.get(0) == match) break;
            List<Candidate> preferred = new ArrayList<>(matches);
            preferred.remove(match);
            preferred.add(0, match);
            return preferred;
        }
        return matches;
    }

    // A cached slice can outlive its session and a catalogue refresh for the same URL.
    private List<DanmuItem> cachedRows(EpisodeSession session, String key) {
        Slice slice = windows.get(key);
        if (slice == null) return null;
        Link active = activeUrls.get(session);
        if (active != null && active != slice.source) {
            active.observe(
                    slice.source != null && Objects.equals(active.timing, slice.source.timing)
                            ? slice.source.windowTiming
                            : null);
        }
        return slice.rows;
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
        List<DanmuItem> cached = cachedRows(session, key);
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
            cached = cachedRows(session, key);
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
            long engineNanos = 0, parseNanos = 0;
            long nativeValid = -1;
            int bridgeRows = 0;
            List<DanmuItem> source =
                    session.segmented ? documents.get(session) : session.preloadComments;
            if (session.segmented && source == null) {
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
                engineNanos = System.nanoTime() - called;
                nativeValid = reply.optLong("nativeValid", -1);
                JSONArray rows = reply.optJSONArray("comments");
                bridgeRows = rows == null ? 0 : rows.length();
                long parsing = System.nanoTime();
                source = parse(reply, token);
                parseNanos = System.nanoTime() - parsing;
                // An explicit empty file also covers the episode. A failed,
                // missing or malformed response must remain retryable.
                if (reply.optBoolean("completeEpisode", false)) {
                    if (rows == null || (bridgeRows > 0 && source.isEmpty()))
                        throw new IOException("弹幕文件内容无效");
                    token.throwIfCancelled();
                    synchronized (documents) {
                        documents.clear();
                        documents.put(session, source);
                    }
                }
                link.observe(Link.timing(reply));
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
            Link sourceLink = activeUrls.get(session);
            for (Map.Entry<Integer, List<DanmuItem>> entry : slices.entrySet()) {
                entry.setValue(DanmuSegmentCache.boundWindowItems(entry.getValue()));
                windows.put(ref + "#" + entry.getKey(), new Slice(entry.getValue(), sourceLink));
            }
            List<DanmuItem> result = slices.get(index);
            if (session.segmented) {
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
            } else {
                engine.trace(
                        "phase=provider-window cache=local window="
                                + index
                                + " count="
                                + result.size());
            }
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
        for (int i = 0; i < rows.length() && out.size() < 20000; i++) {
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
