"""Exercise production mobile danmu selection and callback delivery with deterministic queues."""

import os
from pathlib import Path
import subprocess
import tempfile

from java_dependencies import ensure_json_jar
from run_danmu_checks import tool


SRC = Path(__file__).resolve().parents[1] / "src/main/java/com/cloud/movie"

# Compile the app sources unchanged. Only Android, the surrounding activity and the
# packaged runtime are doubles. The match, window parsing and job state are real.
STUBS = {
    "Context.java": """
package android.content;
public class Context { public static final int MODE_PRIVATE = 0; }
""",
    "SharedPreferences.java": """
package android.content;
public class SharedPreferences {
    private final java.util.Map<String,String> values = new java.util.HashMap<>();
    public boolean contains(String k) { return values.containsKey(k); }
    public String getString(String k, String fallback) { return values.getOrDefault(k, fallback); }
    public SharedPreferences edit() { return this; }
    public SharedPreferences remove(String k) { values.remove(k); return this; }
    public SharedPreferences putString(String k, String v) { values.put(k, v); return this; }
    public void apply() {}
}
""",
    "Log.java": """
package android.util;
public class Log {
    public static final int DEBUG = 3;
    public static boolean isLoggable(String key, int level) { return false; }
    public static int d(String key, String message) { return 0; }
}
""",
}

HARNESS = r"""
package com.cloud.movie;
import android.content.*;
import com.cloud.movie.DanmuProvider.CancellationToken;
import com.cloud.movie.DanmuProvider.Candidate;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.Executor;
import org.json.*;

class Cms {
    static class Site { String key = "fixture"; }
    static class Video {
        String id = "42", title = "星海实验室", year = "2026", tmdbMovieId, tmdbSeriesId, genre;
        List<Line> lines = new ArrayList<>();
    }
    static class Line {
        List<Episode> episodes = new ArrayList<>();
        String lineId() { return "line"; }
    }
    static class Episode {
        String name, url;
        Episode(int n) { name = "第" + n + "集"; url = "fixture/" + n; }
    }
}
class LibraryWire { static String label(String value) { return value; } }
class CloudTvManagedSites { static boolean managed(MainActivity a, Cms.Site site) { return true; } }
class CloudTvSession {
    long epoch;
    static CloudTvSession get(MainActivity a) { return a.session; }
    long generation() { return epoch; }
}
class DanmuSettingsPanel {
    static class DanmuConfig {
        List<String> blockRules = Collections.emptyList();
        boolean showScroll=true, showTop=true, showBottom=true;
        boolean enabled = true;
        long timeOffsetMs;
        List<String> serverUrls = new ArrayList<>();
    }
    static DanmuConfig loadConfig(MainActivity a, boolean tv) { return a.config; }
}
class PlaybackControls {
    static DanmuSettingsPanel.DanmuConfig withSubscriptionDanmuServers(
            MainActivity a, Cms.Site s, DanmuSettingsPanel.DanmuConfig c) { return c; }
    static List<String> collectResolvedDanmakuUrls(Object... args) { return Collections.emptyList(); }
}
class Tasks implements Executor {
    final Deque<Runnable> pending = new ArrayDeque<>();
    public void execute(Runnable r) { pending.addLast(r); }
    void post(Runnable r) { execute(r); }
    void drain() { while (!pending.isEmpty()) pending.removeFirst().run(); }
}
class MobileSeriesScrape {
    static JSONObject load(MainActivity a, Cms.Site site, Cms.Video video) { return a.binding; }
}
class MainActivity extends Context {
    JSONObject binding;
    boolean privateMode, switchingPrivacy, previewFirst = true, deliveredEarly, failCatalog;
    int firstCount, secondCount, searches, extraSearches, extraCount;
    int laterFirst = Integer.MIN_VALUE;
    String alternateSuffix = "";
    JSONObject currentInfo = new JSONObject(), alternativeInfo = new JSONObject();
    JSONObject previewWindow = new JSONObject(), currentWindow = new JSONObject(), alternativeWindow = new JSONObject();
    String currentYear = "2026", alternativeYear = "2026", firstLabel = "第1集";
    boolean omitCurrent;
    Runnable beforeSearchReturns;
    boolean variety, mirror, ambiguous;
    final Tasks worker = new Tasks(), ui = new Tasks();
    final SharedPreferences prefs = new SharedPreferences();
    final CloudTvSession session = new CloudTvSession();
    final DanmuSettingsPanel.DanmuConfig config = new DanmuSettingsPanel.DanmuConfig();
    final List<String> requests = Collections.synchronizedList(new ArrayList<>()), replies = new ArrayList<>();
    Context getApplicationContext() { return this; }
    SharedPreferences getSharedPreferences(String key, int mode) { return prefs; }
    boolean isFinishing() { return false; }
    boolean isDestroyed() { return false; }
    boolean isTvDevice() { return false; }
    boolean isLive() { return false; }
    boolean isCast() { return false; }
}
class MobileDanmuHttp { static class Unavailable extends IOException {} }
class MobileDanmuRuntime {
    static boolean supportsWindow(String url) { return true; }
    static JSONObject json(Object... args) {
        JSONObject obj = new JSONObject();
        for (int i=0; i<args.length; i+=2) obj.put((String) args[i], args[i+1]);
        return obj;
    }
    static JSONObject show(String source, int id) {
        return json("animeTitle", "星海实验室", "animeId", id, "source", source, "year", "2026");
    }
    static void checkLocalEvidence(MainActivity a, JSONObject args) {
        for (JSONObject side : Arrays.asList(a.currentInfo, a.alternativeInfo,
                a.previewWindow, a.currentWindow, a.alternativeWindow))
            for (String key : side.keySet())
                if (args.has(key)) throw new AssertionError("Episode evidence sent to the engine: " + key);
    }
    static JSONObject call(Context context, String method, JSONObject args, long timeout,
            CancellationToken token, MobileDanmuProvider.Progress progress) throws IOException {
        if (!"search".equals(method)) throw new AssertionError(method);
        MainActivity a = (MainActivity) context;
        checkLocalEvidence(a, args);
        if (args.optBoolean("ctSupplement")) {
            a.extraSearches++;
            JSONArray other = new JSONArray();
            if (a.extraCount > 0) other.put(show("sohu", 3));
            return json("success", true, "animes", other);
        }
        a.searches++;
        if ("译名".equals(args.getString("keyword")))
            return json("success", true, "animes", new JSONArray());
        if (!"星海实验室".equals(args.getString("keyword"))) throw new AssertionError(args);
        if (progress != null) {
            progress.group(json("success", true, "animes", new JSONArray().put(
                    show("qq", 1).put("year", a.currentYear))));
            if (a.previewFirst) {
                // Complete the preview worker and UI before returning the catalog.
                a.worker.pending.removeLast().run();
                a.ui.drain();
                a.deliveredEarly = !a.replies.isEmpty();
                if (a.beforeSearchReturns != null) a.beforeSearchReturns.run();
            }
        }
        if (a.failCatalog) throw new IOException("catalog timed out after progress");
        JSONArray result = new JSONArray();
        if (!a.omitCurrent) result.put(show("qq", 1).put("year", a.currentYear));
        result.put(show(a.mirror ? "360" : "youku", 2).put("year", a.alternativeYear));
        if (a.ambiguous) result.put(show("qq", 4));
        return json("success", true, "animes", result);
    }
    static JSONObject call(Context context, String method, JSONObject args, long timeout,
            CancellationToken token) throws IOException {
        MainActivity a = (MainActivity) context;
        checkLocalEvidence(a, args);
        if ("detail".equals(method)) {
            int id = args.getInt("animeId");
            String source = id == 3 ? "sohu" : id == 1 || id == 4 || a.mirror ? "qq" : "youku";
            JSONArray episodes = new JSONArray();
            for (int n=1; n<=2; n++) {
                String label = a.variety ? "第3期" + (n == 1 ? "下" : "上")
                        : (n == 1 ? a.firstLabel : "第2集") + (source.equals("youku") ? a.alternateSuffix : "");
                JSONObject episode = json("episodeTitle", label, "url", "https://" + source + ".invalid/" + n);
                JSONObject info = source.equals("youku") ? a.alternativeInfo : a.currentInfo;
                if (n == 1) for (String field : info.keySet()) episode.put(field, info.get(field));
                episodes.put(episode);
            }
            return json("success", true, "bangumi", json("animeTitle", "星海实验室", "episodes", episodes));
        }
        if (!"window".equals(method)) throw new AssertionError(method);
        String url = args.getString("url");
        boolean extra = url.contains("sohu.invalid");
        boolean first = url.startsWith("https://qq.invalid/");
        int start = args.getInt("startMs"), count = extra ? a.extraCount : first ? a.firstCount : a.secondCount;
        if (first && start > 0 && a.laterFirst != Integer.MIN_VALUE) count = a.laterFirst;
        a.requests.add((extra ? "sohu" : first ? "qq" : "youku") + "@" + start);
        if (count < 0) throw new IOException("fixture unavailable");
        JSONArray comments = new JSONArray();
        // A large neighboring slice must not inflate the active 30-second count.
        if (start > 0) for (int i=0; i<50; i++) comments.put(json("time", 1 + i/10.0, "text", "earlier" + i));
        for (int i=0; i<count; i++) comments.put(json("time", start/1000.0 + i/10.0,
                "mode", first ? 1 : 0, "text", (first ? "过滤" : "row") + i));
        JSONObject reply = json("success", true, "comments", comments);
        JSONObject evidence = first ? (start == 0 ? a.previewWindow : a.currentWindow) : a.alternativeWindow;
        for (String key : evidence.keySet()) reply.put(key, evidence.get(key));
        return reply;
    }
}

public class MobileDanmuPlaybackChecks {
    final MainActivity a = new MainActivity();
    final MobileDanmuPlayback playback = new MobileDanmuPlayback(a);
    final Cms.Site site = new Cms.Site();
    final Cms.Video video = new Cms.Video();
    final Cms.Line line = new Cms.Line();
    final Cms.Episode one = new Cms.Episode(1), two = new Cms.Episode(2);

    MobileDanmuPlaybackChecks(int first, int second) {
        a.firstCount = first;
        a.secondCount = second;
        video.lines.add(line);
        line.episodes.addAll(Arrays.asList(one, two));
    }
    static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        System.out.println("PASS " + label);
    }
    CancellationToken attach(Cms.Episode ep) {
        return playback.attach(site, video, line, ep, 61234, a.config, (provider, item, failed) ->
                a.replies.add(item == null ? "missing:" + failed : item.sourceOrigin + "/" + item.episodeTitle));
    }
    boolean pinned() { return playback.keepAutomatic(site, video, one); }
    void finish() { a.worker.drain(); a.ui.drain(); }
    static MobileDanmuPlaybackChecks run(int first, int second) {
        MobileDanmuPlaybackChecks f = new MobileDanmuPlaybackChecks(first, second);
        f.attach(f.one);
        f.finish();
        return f;
    }
    static void selection() {
        MobileDanmuPlaybackChecks rich = run(5, 122);
        check(!rich.a.deliveredEarly && rich.a.replies.equals(Arrays.asList("builtin:youku/第1集"))
                        && rich.a.requests.equals(Arrays.asList("qq@60000", "youku@60000")),
                "Sparse preview waits for the dense alternative in the same playback window");
        check(rich.pinned() && rich.playback.richerThanDirect(61234, 0, 61)
                        && !rich.playback.richerThanDirect(61234, 0, 62),
                "Built-in must at least double the direct count to replace it");
        MobileDanmuPlaybackChecks fast = run(30, 122);
        check(fast.a.deliveredEarly && fast.pinned() && fast.a.requests.equals(Arrays.asList("qq@60000"))
                        && fast.a.replies.equals(Arrays.asList("builtin:qq/第1集")),
                "A dense preview delivers before catalog completion and never delivers twice");
        check(rich.a.extraSearches == 0 && fast.a.extraSearches == 0,
                "No supplemental requests on a dense primary match");
        MobileDanmuPlaybackChecks more = new MobileDanmuPlaybackChecks(2, 3);
        more.a.extraCount = 88;
        more.attach(more.one);
        more.finish();
        check(more.pinned() && more.a.extraSearches == 1 && more.a.searches == 1
                        && more.a.requests.equals(Arrays.asList("qq@60000", "youku@60000", "sohu@60000"))
                        && more.a.replies.equals(Arrays.asList("builtin:sohu/第1集")),
                "Two sparse primary matches use the richer supplemental window exactly once");
        MobileDanmuPlaybackChecks sparse = run(3, 7);
        for (boolean words : new boolean[] {true, false}) {
            MobileDanmuPlaybackChecks blocked = new MobileDanmuPlaybackChecks(65, 42);
            if (words) blocked.a.config.blockRules = Collections.singletonList("过滤");
            else blocked.a.config.showBottom = false;
            blocked.attach(blocked.one);
            blocked.finish();
            check(!blocked.a.deliveredEarly && blocked.a.extraSearches == 0
                            && blocked.a.replies.equals(Arrays.asList("builtin:youku/第1集")),
                    "Blocked and hidden preview rows do not count as usable comments");
            blocked.a.config.blockRules = Collections.emptyList();
            blocked.a.config.showBottom = true;
            blocked.attach(blocked.one);
            blocked.finish();
            check(blocked.a.replies.equals(Arrays.asList("builtin:youku/第1集", "builtin:qq/第1集"))
                            && blocked.a.requests.size() == 2,
                    "After changing filters the same window is reconsidered without another download");
        }
        check(!sparse.a.deliveredEarly && !sparse.pinned()
                        && sparse.a.replies.equals(Arrays.asList("builtin:youku/第1集")),
                "All-sparse catalog keeps its best available window without pinning");
        MobileDanmuPlaybackChecks fallback = run(3, -1);
        check(fallback.a.replies.equals(Arrays.asList("builtin:qq/第1集"))
                        && !fallback.playback.richerThanDirect(61234, 0, 1)
                        && run(4, -1).playback.richerThanDirect(61234, 0, 1),
                "Sparse survives a failed alternative and direct replacement requires at least four");
        check(run(-1, 40).a.replies.equals(Arrays.asList("builtin:youku/第1集"))
                        && run(-1, -1).a.replies.equals(Arrays.asList("missing:true")),
                "Failed preview allows a second source and all failures report unavailability");
        MobileDanmuPlaybackChecks timeout = new MobileDanmuPlaybackChecks(5, 122);
        timeout.a.failCatalog = true;
        timeout.attach(timeout.one);
        timeout.finish();
        check(!timeout.a.deliveredEarly && !timeout.pinned() && timeout.playback.richerThanDirect(61234, 0, 2)
                        && timeout.a.replies.equals(Arrays.asList("builtin:qq/第1集")),
                "Catalog I/O failure preserves the sparse preview and its comparison count");
        MobileDanmuPlaybackChecks late = new MobileDanmuPlaybackChecks(3, 40);
        late.a.previewFirst = false;
        late.attach(late.one);
        late.finish();
        check(late.a.replies.equals(Arrays.asList("builtin:youku/第1集")),
                "Preview worker finishing after catalog selection cannot replace the result");
    }
    static void lifecycle() throws IOException {
        for (String action : Arrays.asList("cancel", "reset", "disable", "hidden", "account", "episode", "year", "label")) {
            MobileDanmuPlaybackChecks f = new MobileDanmuPlaybackChecks(3, 40);
            CancellationToken first = f.attach(f.one);
            f.a.worker.drain();
            if (f.a.ui.pending.size() != 1 || !f.a.replies.isEmpty())
                throw new AssertionError("Expected a single pending UI callback");
            switch (action) {
                case "cancel": f.playback.cancel(f.site, f.video, f.one); break;
                case "reset": f.playback.reset(); break;
                case "disable": f.a.config.enabled = false; break;
                case "hidden": f.a.config.showScroll = f.a.config.showTop = f.a.config.showBottom = false; break;
                case "account": f.a.session.epoch++; break;
                case "year": f.video.year = "2025"; break;
                case "label": f.one.name = "第2集"; break;
                case "episode":
                    Runnable stale = f.a.ui.pending.removeFirst();
                    f.attach(f.two);
                    f.finish();
                    stale.run();
                    break;
            }
            f.finish();
            boolean change = "episode".equals(action);
            check(change ? first.isCancelled() && f.a.replies.equals(Arrays.asList("builtin:youku/第2集"))
                            : f.a.replies.isEmpty(),
                    "Queued callback cannot overwrite after " + action);
        }
        MobileDanmuPlaybackChecks manual = new MobileDanmuPlaybackChecks(3, 40);
        CancellationToken auto = manual.attach(manual.one);
        manual.a.worker.drain();
        Candidate picked = manual.playback.provider().listEpisodes("builtin:qq", "1", auto).get(0);
        manual.playback.bind(manual.site, manual.video, manual.one, manual.video.title, picked);
        manual.playback.attach(manual.site, manual.video, manual.line, manual.one, 61234, manual.a.config,
                (p, item, failed) -> manual.a.replies.add(item.boundEpisodeId));
        manual.finish();
        check(auto.isCancelled() && manual.a.replies.equals(Arrays.asList(picked.boundEpisodeId)),
                "Explicit sparse selection supersedes the pending dense automatic result");
    }
    static void hidden() throws Exception {
        MobileDanmuPlaybackChecks f = new MobileDanmuPlaybackChecks(45, 80);
        f.a.config.showScroll = f.a.config.showTop = f.a.config.showBottom = false;
        f.playback.warm(f.site, f.video, f.line, f.one, 0);
        check(f.attach(f.one) == null && f.a.worker.pending.isEmpty() && f.a.searches == 0
                        && f.a.extraSearches == 0 && f.a.requests.isEmpty() && f.a.config.enabled,
                "All hidden blocks warm, attach and supplement without changing the preference");
        f.a.config.showBottom = true;
        f.attach(f.one);
        f.finish();
        MobileDanmuProvider provider = f.playback.provider();
        Candidate picked = provider.listEpisodes("builtin:qq", "1", new CancellationToken()).get(0);
        f.playback.bind(f.site, f.video, f.one, f.video.title, picked);
        try (DanmuSegmentCache cache = new DanmuSegmentCache(provider, 0L)) {
            cache.setVisibleTypes(false, false, false);
            cache.bindSession(picked.boundEpisodeId);
            cache.onSeekInitiated();
            cache.onSeekSettled(19900);
            cache.onPlaybackTick(19900, true);
            check(cache.awaitIdle(2000) && cache.getCurrentSession() == null && f.a.requests.size() == 1,
                    "A selection made while hidden defers opening and lookahead");
            cache.setVisibleTypes(false, false, true);
            for (int i=0; i<60; i++) cache.onPlaybackTick(103000 + i, true);
            check(cache.awaitIdle(2000) && f.a.requests.equals(Arrays.asList("qq@60000", "qq@90000")),
                    "A single visible type resumes once at the new current window");
            DanmuProvider.EpisodeSession active = cache.getCurrentSession();
            cache.setVisibleTypes(false, false, false);
            cache.onSeekInitiated();
            cache.onSeekSettled(139000);
            cache.onPlaybackTick(139000, true);
            check(cache.awaitIdle(2000) && f.a.requests.size() == 2 && !cache.isWindowCached(4),
                    "Hidden seek to 02:19 does not request comments");
            cache.setVisibleTypes(false, false, true);
            cache.onPlaybackTick(139000, true);
            check(cache.awaitIdle(2000) && f.a.requests.size() == 3 && f.a.requests.get(2).equals("qq@120000")
                            && f.playback.bound(f.site, f.video, f.one) && cache.getCurrentSession() == active
                            && !cache.isWindowCached(5),
                    "At 02:19 the selected track resumes in the current half-minute before lookahead");
            cache.setVisibleTypes(false, false, false);
            cache.onPlaybackTick(110000, true);
            cache.onSeekSettled(150000);
            cache.onPlaybackTick(160000, true);
            check(cache.awaitIdle(2000) && f.a.requests.size() == 3 && f.playback.bound(f.site, f.video, f.one)
                            && cache.getCurrentSession() == active,
                    "Hidden ticks and seeks keep the manual selection and suppress prefetch");
            cache.setVisibleTypes(false, true, false);
            cache.onPlaybackTick(163000, true);
            check(cache.awaitIdle(2000) && f.a.requests.size() == 4 && f.a.requests.get(3).equals("qq@150000")
                            && cache.getCurrentSession() == active,
                    "Restoring an existing selection never reloads its old window");
        }
    }
    static void calibratedWindowAndWarmRetry() {
        for (int offset : new int[]{2000, -2000, -30000}) {
            MobileDanmuPlaybackChecks f = new MobileDanmuPlaybackChecks(45, 110);
            f.a.config.timeOffsetMs = offset;
            int position = offset > 0 ? 29500 : offset == -2000 ? 31000 : 1000;
            f.playback.warm(f.site, f.video, f.line, f.one, position);
            f.playback.attach(f.site, f.video, f.line, f.one, position, f.a.config,
                    (p,item,failed) -> f.a.replies.add(item.episodeTitle));
            f.finish();
            check(f.a.requests.equals(Arrays.asList(offset > 0 ? "qq@30000" : "qq@0"))
                            && f.a.replies.size() == 1 && f.playback.richerThanDirect(position, offset, 5)
                            && !f.playback.richerThanDirect(position + 60000, offset, 5),
                    "Warm, attach and direct comparison use calibrated time, offset=" + offset);
        }
        MobileDanmuPlaybackChecks f = run(-1, 65);
        f.playback.cancel(f.site, f.video, f.one);
        f.a.firstCount = 50;
        f.attach(f.one);
        f.finish();
        check(f.a.requests.equals(Arrays.asList("qq@60000", "youku@60000"))
                        && f.a.replies.equals(Arrays.asList("builtin:youku/第1集", "builtin:youku/第1集")),
                "Warm exact window avoids retrying the previously failed origin");
        f.attach(f.two);
        f.finish();
        check(f.a.requests.size() == 3 && f.a.replies.get(2).equals("builtin:qq/第2集"),
                "A different episode still requests its own window");
    }
    static void catalogueEvidence() {
        MobileDanmuPlaybackChecks changed = run(45, 70);
        changed.video.year = "　２０２５年";
        changed.attach(changed.one);
        changed.finish();
        check(changed.a.replies.equals(Arrays.asList("builtin:qq/第1集", "missing:false"))
                        && !changed.pinned() && changed.a.requests.size() == 1,
                "A changed year invalidates a finished job without fetching the other year's comments");
        MobileDanmuPlaybackChecks mirror = new MobileDanmuPlaybackChecks(3, 45);
        mirror.a.mirror = true;
        mirror.attach(mirror.one);
        mirror.finish();
        check(mirror.a.requests.equals(Arrays.asList("qq@60000"))
                        && mirror.a.replies.equals(Arrays.asList("builtin:qq/第1集")),
                "An exact direct preview and its catalogue mirror load the same sparse window once");
        for (String hint : Arrays.asList("第3期上 2026-10-22", "第3期下 20261022", "第3期上 20261023",
                "第3期上 加更 20261022", "第3期上(一) 20261022", "第3期上 20261022 第4期上",
                "第3期上 20261022 20261023", "第3期上", "conflict", "reused", "wrong-season", "oversized")) {
            MobileDanmuPlaybackChecks f = new MobileDanmuPlaybackChecks(3, 45);
            f.a.variety = true;
            f.one.name = "261022（上）";
            f.video.year = "２０２６年";
            Cms.Line other = new Cms.Line();
            Cms.Episode clue = new Cms.Episode(40);
            clue.name = hint;
            if ("conflict".equals(hint) || "reused".equals(hint)) {
                clue.name = "第3期上 20261022";
                Cms.Episode conflict = new Cms.Episode(30);
                conflict.name = "conflict".equals(hint) ? "第4期上 20261022" : "第3期上 20261029";
                other.episodes.add(conflict);
            }
            if ("wrong-season".equals(hint)) clue.name = "第二季第3期上 20261022";
            if ("oversized".equals(hint)) {
                clue.name = "第3期上 20261022";
                for (int i=0; i<1500; i++) other.episodes.add(clue);
            }
            other.episodes.add(clue);
            f.video.lines.add(other);
            f.attach(f.one);
            f.finish();
            boolean exact = "第3期上 2026-10-22".equals(hint);
            check(f.a.replies.equals(Arrays.asList(exact ? "builtin:youku/第3期上" : "missing:false"))
                            && f.a.searches == 1 && f.a.requests.size() == (exact ? 2 : 0)
                            && "261022（上）".equals(f.one.name),
                    "Date and half use only a unique same-detail issue, preserving the original label " + hint);
            if (exact) {
                clue.name = "第3期下 20261022";
                f.attach(f.one);
                f.finish();
                check(f.a.replies.equals(Arrays.asList("builtin:youku/第3期上", "missing:false"))
                                && f.a.searches == 1 && f.a.requests.size() == 2,
                        "Changed issue evidence cancels reuse without repeating search or fetching a wrong window");
            }
        }
    }
    static void metadataAlias() {
        for (String mode : Arrays.asList("exact", "year", "season", "id", "issue", "genre", "website")) {
            MobileDanmuPlaybackChecks f = new MobileDanmuPlaybackChecks(42, 37);
            f.video.title = "译名";
            f.a.binding = MobileDanmuRuntime.json("id", "7", "provider", "tmdb", "kind", "tv",
                    "title", "星海实验室", "year", "2026");
            if ("year".equals(mode)) f.a.binding.put("year", "2025");
            if ("season".equals(mode)) f.a.binding.put("title", "星海实验室第二季");
            if ("id".equals(mode)) f.video.tmdbSeriesId = "8";
            if ("issue".equals(mode)) f.one.name = "20261022第1期";
            if ("genre".equals(mode)) f.video.genre = "真人秀";
            if ("website".equals(mode)) f.a.binding.put("title", "https://media.invalid/video");
            f.attach(f.one);
            f.finish();
            boolean ok = "exact".equals(mode);
            check(f.a.replies.equals(Arrays.asList(ok ? "builtin:qq/第1集" : "missing:false"))
                            && f.a.searches == (ok ? 2 : 1) && f.a.requests.size() == (ok ? 1 : 0),
                    "Locally bound name only on a regular, consistent match " + mode);
        }
    }

    // The same renderer stays attached across all the clock samples in a test.
    static class Playing extends MobileDanmuPlaybackChecks implements AutoCloseable {
        final DanmuSegmentCache cache = new DanmuSegmentCache(playback.provider(), 0L);
        int position;
        boolean playing = true;
        Candidate original;
        int switches;

        Playing(int current, int alternative) {
            super(45, alternative);
            a.laterFirst = current;
        }
        void start() {
            playback.attach(site, video, line, one, 0, a.config, (p, item, failed) -> {
                a.replies.add(item.sourceOrigin);
                original = item;
                cache.bindSession(item.boundEpisodeId);
                playback.watch(cache, item, site, video, one,
                        w -> playing && MobileDanmuPlayback.windowAt(position, a.config.timeOffsetMs) == w,
                        replacement -> switches++);
                tick(0, true);
            });
            finish();
        }
        void clock(int ms, boolean play) {
            position = ms;
            playing = play;
            cache.onPlaybackTick(ms, play);
            try {
                if (!cache.awaitIdle(2000)) throw new AssertionError("segment cache stalled");
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
        }
        void tick(int ms, boolean play) {
            clock(ms, play);
            a.ui.drain();
            finish();
        }
        boolean unchanged() {
            return switches == 0 && cache.getCurrentSession().boundEpisodeId.equals(original.boundEpisodeId);
        }
        @Override public void close() { cache.close(); }
    }

    static JSONArray fixtures(String path) throws IOException {
        return new JSONArray(new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Paths.get(path)), java.nio.charset.StandardCharsets.UTF_8));
    }

    static void lateDirect() throws Exception {
        try (Playing f = new Playing(0, 0)) {
            f.start();
            f.tick(18500, true);
            check(f.pinned() && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000")),
                    "Prefetching a future empty slice cannot demote a dense active track");
            f.clock(31000, true);
            f.a.ui.drain();
            check(f.pinned(), "A pending search is not a confirmed empty window");
            f.a.worker.drain();
            f.a.ui.drain();
            check(!f.pinned() && f.unchanged() && f.a.requests.contains("youku@30000"),
                    "A45 -> A0/B0 accepts a late direct source without reopening");
            f.tick(1000, true);
            check(f.pinned(), "Returning to dense A protects it against a late direct source");
        }
        try (Playing f = new Playing(2, 80)) {
            f.start();
            f.tick(31000, true);
            check(f.pinned() && f.switches == 1, "A successful dense replacement keeps priority");
        }
        try (Playing f = new Playing(0, 0)) {
            f.a.beforeSearchReturns = () -> {
                f.tick(31000, true);
                check(f.pinned(), "Keep the first track while the full directory is pending");
            };
            f.start();
            f.finish();
            check(!f.pinned(), "A late directory can confirm the empty window");
        }
        for (String change : Arrays.asList("seek", "pause", "closed", "filter")) {
            try (Playing f = new Playing(0, 0)) {
                f.start();
                f.clock(31000, true);
                f.a.ui.drain();
                f.a.worker.drain();
                switch (change) {
                    case "seek": f.cache.onSeekInitiated(); break;
                    case "pause": f.playing = false; break;
                    case "closed": f.cache.close(); break;
                    case "filter": f.cache.setVisibleTypes(true, false, false); break;
                }
                f.a.ui.drain();
                check(f.pinned(), "Ignore stale empty reply after " + change);
            }
        }
        try (Playing f = new Playing(-1, 0)) {
            f.start();
            f.tick(31000, true);
            check(f.pinned() && !f.a.requests.contains("youku@30000"),
                    "Failure to read the current slice is not a confirmed empty window");
        }
        for (String action : Arrays.asList("catalogue-timeout", "unverified-year")) {
            try (Playing f = new Playing(0, 80)) {
                if (action.equals("catalogue-timeout")) f.a.failCatalog = true;
                else f.a.currentYear = "";
                f.start();
                check(f.pinned(), "The dense preview stays protected after " + action);
                f.tick(31000, true);
                check(!f.pinned() && f.unchanged() && !f.a.requests.contains("youku@30000"),
                        "An empty active slice can accept direct comments without automatic reselection after " + action);
            }
        }
    }

    static void windowEvidence(String path) throws Exception {
        JSONObject empty = new JSONObject();
        JSONObject duration = MobileDanmuRuntime.json("durationMs", 1200000);
        JSONObject longer = MobileDanmuRuntime.json("durationMs", 1201000);
        JSONArray cases = new JSONArray()
                .put(MobileDanmuRuntime.json("current", duration, "alternative", empty, "compatible", false))
                .put(MobileDanmuRuntime.json("current", empty, "alternative", duration, "compatible", false))
                .put(MobileDanmuRuntime.json("current", duration, "alternative", longer, "compatible", false))
                .put(MobileDanmuRuntime.json("current", duration, "alternative", duration, "compatible", true))
                .put(MobileDanmuRuntime.json("current", empty, "alternative", empty, "preview", duration, "compatible", false))
                .put(MobileDanmuRuntime.json("current", longer, "alternative", longer, "preview", duration, "compatible", false))
                .put(MobileDanmuRuntime.json("current", longer, "alternative", longer, "catalog", duration, "compatible", false))
                .put(MobileDanmuRuntime.json("current", duration, "alternative", MobileDanmuRuntime.json("durationMs", "1200000.0"), "compatible", true))
                .put(MobileDanmuRuntime.json("current", MobileDanmuRuntime.json("durationMs", 0), "alternative", MobileDanmuRuntime.json("durationMs", 0), "compatible", false))
                .put(MobileDanmuRuntime.json("current", empty, "alternative", duration, "preview", duration, "compatible", true));
        JSONArray shared = fixtures(path);
        for (int n=0; n<shared.length(); n++) cases.put(shared.getJSONObject(n));
        for (int n=0; n<cases.length(); n++) {
            JSONObject row = cases.getJSONObject(n);
            boolean replace = row.getBoolean("compatible");
            try (Playing f = new Playing(2, 80)) {
                f.a.currentWindow = row.getJSONObject("current");
                f.a.alternativeWindow = row.getJSONObject("alternative");
                if (row.has("preview")) f.a.previewWindow = row.getJSONObject("preview");
                if (row.has("catalog")) f.a.currentInfo = f.a.alternativeInfo = row.getJSONObject("catalog");
                f.start();
                f.tick(18500, true);
                f.tick(31000, true);
                check(f.a.deliveredEarly && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000", "youku@30000"))
                                && f.unchanged() == !replace && f.switches == (replace ? 1 : 0)
                                && f.cache.getTotalCachedItemCount() == (replace ? 80 : 47),
                        "Actual window evidence after A45 -> A2/B80 " + row);
            }
        }
        // A different catalogue entry can point to the same page. The slice LRU
        // outlives its session and must keep the timing of the actual response.
        try (Playing f = new Playing(2, 80)) {
            f.a.alternativeWindow = duration;
            MobileDanmuProvider p = f.playback.provider();
            CancellationToken token = new CancellationToken();
            List<Candidate> old = p.listEpisodes("builtin:youku", "5", token);
            DanmuProvider.EpisodeSession previous = p.openSession(old.get(0).boundEpisodeId, token);
            p.fetchWindow(previous, 1, token);
            p.openSession(old.get(1).boundEpisodeId, token);
            for (Candidate episode : p.listEpisodes("builtin:qq", "1", token))
                p.openSession(episode.boundEpisodeId, token);
            f.start();
            f.tick(31000, true);
            check(f.unchanged() && f.a.requests.equals(Arrays.asList("youku@30000", "qq@0", "qq@30000")),
                    "A cached alternate carries its own duration after the original session was evicted");
        }
        try (Playing f = new Playing(2, 80)) {
            f.start();
            f.clock(31000, true);
            f.a.ui.drain();
            f.a.worker.drain();
            f.a.currentWindow = duration;
            f.playback.provider().fetchWindow(f.cache.getCurrentSession(), 2, new CancellationToken());
            f.a.ui.drain();
            check(f.unchanged() && f.a.requests.contains("youku@30000"),
                    "A newly observed duration revokes a queued alternative before the UI switches");
        }
    }

    static void timeline(String path) throws Exception {
        JSONArray cases = fixtures(path);
        if (cases.length() == 0) throw new AssertionError("No timeline cases");
        for (int n=0; n<cases.length(); n++) {
            JSONObject row = cases.getJSONObject(n);
            boolean replace = row.getBoolean("compatible");
            try (Playing f = new Playing(2, 80)) {
                f.a.currentInfo = row.getJSONObject("current");
                f.a.alternativeInfo = row.getJSONObject("alternative");
                f.start();
                check(f.a.deliveredEarly && f.a.replies.equals(Arrays.asList("builtin:qq"))
                                && f.a.requests.equals(Arrays.asList("qq@0")) && f.cache.getTotalCachedItemCount() == 45,
                        "Timeline case " + n + " preserves the first preview");
                f.tick(18500, true);
                f.tick(31000, true);
                List<String> expected = replace ? Arrays.asList("qq@0", "qq@30000", "youku@30000")
                        : Arrays.asList("qq@0", "qq@30000");
                check(f.a.requests.equals(expected) && f.unchanged() == !replace
                                && f.switches == (replace ? 1 : 0)
                                && f.cache.getTotalCachedItemCount() == (replace ? 80 : 47),
                        "Timeline case " + n + " through production episode selection " + row);
            }
        }
        for (String action : Arrays.asList("unknown-year", "no-catalogue-years", "no-alternative-year",
                "no-episode-number", "date-only", "unknown-half", "removed", "rejected-year", "changed-timeline")) {
            try (Playing f = new Playing(2, 80)) {
                switch (action) {
                    case "unknown-year": f.video.year = f.a.currentYear = f.a.alternativeYear = null; break;
                    case "no-catalogue-years": f.a.currentYear = f.a.alternativeYear = null; break;
                    case "no-alternative-year": f.a.alternativeYear = null; break;
                    case "no-episode-number": f.one.name = f.a.firstLabel = "正片"; break;
                    case "date-only": f.one.name = f.a.firstLabel = "20261022"; break;
                    case "unknown-half": f.a.alternateSuffix = "下"; break;
                }
                f.a.beforeSearchReturns = () -> {
                    // A is already playing the second window while the remaining groups load.
                    f.tick(31000, true);
                    if ("removed".equals(action)) f.a.omitCurrent = true;
                    if ("rejected-year".equals(action)) f.a.currentYear = "2025";
                    if ("changed-timeline".equals(action)) {
                        // A second detail group carries the same episode URL with a new
                        // intro marker. The full result must still confirm the original page.
                        f.a.currentInfo.put("introMs", 30000);
                        try {
                            f.playback.provider().listEpisodes("builtin:qq", "4", new CancellationToken());
                        } catch (IOException ex) { throw new AssertionError(ex); }
                    }
                };
                f.start();
                f.finish();
                check(f.a.deliveredEarly && f.unchanged() && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000")),
                        "Preserve the preview without querying B after " + action);
            }
        }
        MobileDanmuPlaybackChecks initial = new MobileDanmuPlaybackChecks(2, 80);
        initial.a.currentInfo.put("version", "v1");
        initial.a.alternativeInfo.put("version", "v2");
        initial.attach(initial.one);
        initial.finish();
        check(initial.a.replies.equals(Arrays.asList("builtin:youku/第1集")),
                "Timing compatibility constrains only replacement of an already playing track");
    }

    static void continuous(String path) throws Exception {
        JSONArray cases = fixtures(path);
        for (int n=0; n<cases.length(); n++) {
            JSONObject row = cases.getJSONObject(n);
            int current = row.getInt("current"), alternative = row.getInt("alternative");
            boolean replace = row.getBoolean("replace");
            try (Playing f = new Playing(current, alternative)) {
                f.start();
                check(f.a.deliveredEarly && f.a.requests.equals(Arrays.asList("qq@0"))
                                && f.a.replies.equals(Arrays.asList("builtin:qq")),
                        "The first 45 rows do not wait for the rest of the catalogue");
                f.tick(18500, true);
                f.tick(29999, true);
                f.tick(30001, false);
                check(f.unchanged() && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000"))
                                && f.a.extraSearches == 0,
                        "Lookahead and pause cannot trigger reselection");
                for (int i=0; i<20; ++i) f.tick(30050+i, true);
                check(MobileDanmuPlayback.shouldReplace(current, alternative) == replace
                                && f.unchanged() == !replace && f.switches == (replace ? 1 : 0)
                                && f.cache.getTotalCachedItemCount() == (replace ? alternative : 45+current)
                                && f.a.requests.size() == (current < 30 ? 3 : 2) && f.a.searches == 1,
                        "One bind through the shared current-window case " + row);
                if (replace) {
                    for (DanmuProvider.DanmuItem comment : f.cache.visibleWindowSnapshot(30060))
                        if (!comment.text.startsWith("row")) throw new AssertionError("mixed tracks");
                }
            }
        }
        try (Playing f = new Playing(2, 80)) {
            f.a.beforeSearchReturns = () -> {
                f.tick(18500, true);
                f.tick(30010, true);
                check(f.unchanged() && f.a.requests.size() == 2, "Keep playing A while the directory is pending");
            };
            f.start();
            f.finish();
            check(f.switches == 1 && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000", "youku@30000"))
                            && f.a.searches == 1 && f.a.extraSearches == 0,
                    "A late B joins the current sparse window without another attach, search or download");
        }
        try (Playing f = new Playing(2, 1)) {
            f.a.extraCount = 80;
            f.start();
            f.tick(31000, true);
            check(f.switches == 1 && f.a.extraSearches == 1
                            && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000", "youku@30000", "sohu@30000")),
                    "Try known alternatives before expanding a sparse catalogue once");
        }
        try (Playing f = new Playing(2, 80)) {
            f.a.beforeSearchReturns = () -> {
                f.a.beforeSearchReturns = null;
                f.cache.setVisibleTypes(false, false, false);
                f.playback.hide(f.site, f.video, f.one);
                f.tick(19900, true);
                f.tick(31000, true);
            };
            f.start();
            check(f.unchanged() && f.a.searches == 1 && f.a.requests.equals(Arrays.asList("qq@0")),
                    "Hiding a preview interrupts its still-running catalogue without discarding A");
            f.cache.setVisibleTypes(true, true, true);
            f.tick(31000, true);
            f.tick(31010, true);
            check(f.switches == 1 && f.a.searches == 2 && f.a.extraSearches == 0
                            && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000", "youku@30000")),
                    "An interrupted catalogue resumes once at the current sparse window");
        }
        try (Playing f = new Playing(2, -1)) {
            f.start();
            f.tick(31000, true);
            f.tick(73000, true);
            check(f.unchanged() && f.a.extraSearches == 1
                            && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000", "youku@30000", "qq@60000")),
                    "An unavailable alternative backs off across a rapid jump, without repeating catalogue probes");
        }
        try (Playing f = new Playing(2, 80)) {
            f.start();
            f.a.config.timeOffsetMs = 2500;
            f.cache.setTimeOffsetMs(2500);
            f.clock(27900, true);
            f.a.ui.drain();
            f.clock(47900, true);
            check(f.a.requests.equals(Arrays.asList("qq@0", "qq@30000")),
                    "New lookahead cannot claim the network ahead of a current comparison");
            f.finish();
            check(f.switches == 1 && f.a.requests.get(2).equals("youku@30000"),
                    "The actual current window includes the configured time offset");
        }
        try (Playing f = new Playing(2, 80)) {
            f.start();
            f.clock(31000, true);
            f.a.ui.drain();
            f.cache.onSeekInitiated();
            f.finish();
            check(f.unchanged() && f.a.requests.equals(Arrays.asList("qq@0", "qq@30000")),
                    "Seeking cancels a queued check before it makes any request");
            f.cache.onSeekSettled(31000);
            f.tick(31000, true);
            check(f.switches == 1 && f.a.requests.size() == 3,
                    "A check cancelled before it began can run after the seek settles");
        }
    }

    static void guarded() throws Exception {
        for (String action : Arrays.asList("seek", "pause", "episode", "hidden", "private", "account",
                "manual", "custom", "close", "block")) {
            try (Playing f = new Playing(2, 80)) {
                f.start();
                f.clock(31000, true);
                f.a.ui.drain();
                f.a.worker.drain();
                check(!f.a.ui.pending.isEmpty() && f.a.requests.size() == 3, "Hold the slow comparison reply");
                switch (action) {
                    case "seek": f.cache.onSeekInitiated(); f.cache.onSeekSettled(133000); break;
                    case "pause": f.playing = false; break;
                    case "episode": f.attach(f.two); break;
                    case "hidden": f.cache.setVisibleTypes(false, false, false); break;
                    case "private": f.a.privateMode = true; break;
                    case "account": f.a.session.epoch++; break;
                    case "manual": f.playback.bind(f.site, f.video, f.one, f.video.title, f.original); break;
                    case "custom": f.a.config.serverUrls.add("user"); break;
                    case "close": f.cache.close(); break;
                    case "block": f.cache.setBlockFilter(DanmuProvider.BlockFilter.compile(Arrays.asList("row"))); break;
                }
                f.a.ui.drain();
                check(f.unchanged(), "A slow comparison cannot overwrite after " + action);
            }
        }
        for (String action : Arrays.asList("offset", "edition", "manual", "mirror", "ambiguous", "hidden")) {
            try (Playing f = new Playing(2, 80)) {
                switch (action) {
                    case "offset": f.a.alternativeInfo.put("offsetMs", 1234); break;
                    case "edition": f.a.alternateSuffix = " 电视版"; break;
                    case "manual":
                        Candidate item = f.playback.provider().listEpisodes("builtin:qq", "1", new CancellationToken()).get(0);
                        f.playback.bind(f.site, f.video, f.one, f.video.title, item);
                        break;
                    case "mirror": f.a.mirror = true; break;
                    case "ambiguous": f.a.ambiguous = true; break;
                }
                f.start();
                if ("hidden".equals(action)) f.cache.setVisibleTypes(false, false, false);
                f.tick(32000, true);
                check(f.unchanged() && !f.a.requests.contains("youku@30000")
                                && (!"hidden".equals(action) || f.a.requests.size() == 1 && f.a.extraSearches == 0),
                        "Do not fetch an ineligible alternate after " + action);
            }
        }
        for (boolean block : new boolean[]{true, false}) {
            try (Playing f = new Playing(2, 80)) {
                f.start();
                if (block) f.cache.setBlockFilter(DanmuProvider.BlockFilter.compile(Arrays.asList("row")));
                else f.cache.setVisibleTypes(false, false, true);
                f.tick(31000, true);
                check(f.unchanged(), "A candidate with 80 unavailable rows cannot win");
                f.cache.onSeekSettled(31000);
                f.tick(31000, true);
                check(f.unchanged() && f.a.extraSearches == 1 && f.a.requests.size() == 3,
                        "Repeated ticks and seeks do not repeat checks for the same filter");
                f.cache.setBlockFilter(DanmuProvider.BlockFilter.EMPTY);
                f.cache.setVisibleTypes(true, true, true);
                f.tick(31001, true);
                check(f.switches == 1 && f.a.requests.size() == 3,
                        "Changing the filter compares the cached candidate without another download");
            }
        }
        try (Playing f = new Playing(45, 7)) {
            f.start();
            f.cache.setVisibleTypes(true, true, false);
            f.tick(31000, true);
            check(f.switches == 1 && f.cache.getTotalCachedItemCount() == 7,
                    "A physically dense track with zero enabled rows can take a usable sparse replacement");
        }
    }

    public static void main(String[] args) throws Exception {
        continuous(args[0]);
        lateDirect();
        windowEvidence(args[1]);
        timeline(args[1]);
        guarded();
        hidden();
        metadataAlias();
        selection();
        lifecycle();
        calibratedWindowAndWarmRetry();
        catalogueEvidence();
        System.out.println("ALL MOBILE DANMU PLAYBACK CHECKS PASSED");
    }
}
"""


def main() -> None:
    jar = str(ensure_json_jar())
    sources = [SRC / name for name in (
        "DanmuProvider.java", "DanmuSegmentCache.java", "MobileDanmuMatch.java",
        "MobileDanmuProvider.java", "MobileDanmuPlayback.java",
    )]
    with tempfile.TemporaryDirectory(prefix="mobile-danmu-playback-") as output:
        for name, body in {**STUBS, "MobileDanmuPlaybackChecks.java": HARNESS}.items():
            path = Path(output) / name
            path.write_text(body, encoding="utf8")
            sources.append(path)
        subprocess.run([
            tool("javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options",
            "-cp", jar, "-d", output, *map(str, sources),
        ], check=True, timeout=60)
        subprocess.run([
            tool("java"), "-Dfile.encoding=UTF-8", "-cp", output + os.pathsep + jar,
            "com.cloud.movie.MobileDanmuPlaybackChecks",
            str(Path(__file__).resolve().parents[2] / "scripts/fixtures/ct125/reselection.json"),
            str(Path(__file__).resolve().parents[2] / "scripts/fixtures/ct125/timeline.json"),
        ], check=True, timeout=30)


if __name__ == "__main__":
    main()
