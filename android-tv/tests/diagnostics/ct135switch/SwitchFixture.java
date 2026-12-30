package com.cloud.movie.tv;

import java.io.IOException;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only the catalog is synthetic. Playback and history stay in the target application. */
final class SwitchFixture implements SourceEngine {
    static final String TARGET = "local.ct139.tv";
    static final String PROBE = "local.ct135switch.probe";
    static final String SITE = "download";
    static final String A = "CT甲线", B = "CT乙线";
    static final String ONE = "第01集", TWO = "第02集";
    static final int LONG_MS = 135 * 60 * 1000;
    final String run, json;
    final Cms.Site site = new Cms.Site();
    final Cms.Video video;
    final Cms.Line first, second;
    final Cms.Episode a1, a2, b2;
    volatile int requests;

    static final class Failure extends IllegalStateException {
        Failure(String reason) { super(reason); }
    }

    static void check(boolean ok, String reason) {
        if (!ok) throw new Failure(reason);
    }

    static boolean readyForSeek(boolean playing, boolean intent, boolean suppressed, boolean buffering) {
        check(intent && !suppressed, "seek_paused");
        check(playing || buffering, "seek_inactive");
        return playing;
    }

    static void isolated(String target, String probe, String consent, String phase, String run) {
        check(TARGET.equals(target) && PROBE.equals(probe) && "ct135switch".equals(consent), "isolation");
        check("seed".equals(phase) || "resume".equals(phase), "phase");
        check(validRun(run), "run");
    }

    private static boolean validRun(String run) {
        return run != null && run.matches("[0-9a-f]{8}");
    }

    SwitchFixture(String run) throws Exception {
        check(validRun(run), "run");
        this.run = run;
        site.key = SITE;
        site.api = "";
        site.name = "CT135";
        String from = A + "$$$" + B;
        String urls = ONE + "$" + url("A1") + "#" + TWO + "$" + url("A2") + "$$$"
                + TWO + "$" + url("B2") + "#" + ONE + "$" + url("B1");
        JSONObject item = new JSONObject().put("vod_id", "ct135switch-" + run)
                .put("vod_name", "联调样片 " + run).put("vod_play_from", from).put("vod_play_url", urls);
        json = new JSONObject().put("list", new JSONArray().put(item)).toString();
        video = Cms.listing(json).videos.get(0);
        check(("ct135switch-" + run).equals(video.id) && video.lines.size() == 2, "catalog");
        first = video.lines.get(0);
        second = video.lines.get(1);
        a1 = first.episodes.get(0);
        a2 = first.episodes.get(1);
        b2 = second.episodes.get(0); // Same episode, deliberately different index.
        check(A.equals(first.name) && B.equals(second.name) && ONE.equals(a1.name)
                && TWO.equals(a2.name) && TWO.equals(b2.name) && url("A1").equals(a1.url)
                && url("A2").equals(a2.url) && url("B2").equals(b2.url), "catalog_order");
    }

    private String url(String mark) {
        String file = mark.endsWith("1") ? "ct127-a.mp4" : "ct135-long.mp4";
        return "http://127.0.0.1:18127/" + file + "?ct135=" + run + "-" + mark;
    }

    String address(Cms.Episode ep) {
        if (ep == a1) return url("A1");
        if (ep == a2) return url("A2");
        check(ep == b2, "episode");
        return url("B2");
    }

    @Override public synchronized String player(String flag, String id) throws Exception {
        if (!(A.equals(flag) && (url("A1").equals(id) || url("A2").equals(id))
                || B.equals(flag) && url("B2").equals(id))) throw new IOException("fixture_only");
        requests++;
        return new JSONObject().put("parse", 0).put("url", id).toString();
    }

    @Override public String detail(String id) throws IOException {
        if (!video.id.equals(id)) throw new IOException("fixture_only");
        return json;
    }

    @Override public String home() { return json; }
    @Override public String category(String id, int page) { return json; }
    @Override public String search(String query, int page) { return "{\"list\":[]}"; }
    @Override public boolean requiresExternalRuntime() { return false; }

    TvInPlayerSourceSwitcher.TargetResolution target(Cms.Line from, Cms.Episode ep, int position) {
        TvInPlayerSourceSwitcher.TargetResolution to = TvInPlayerSourceSwitcher.resolveInPlaceSourceTarget(
                video.title, video, B, from, ep, null, null, position);
        check(from == first && ep == a2 && to != null && to.line == second && to.episode == b2
                && to.resumePosMs == position && position >= 600000, "line_match");
        return to;
    }

    WatchHistory.Entry find(List<WatchHistory.Entry> history) {
        WatchHistory.Entry saved = null;
        for (WatchHistory.Entry e : history) {
            if (!SITE.equals(e.site) || !video.id.equals(e.id)) continue;
            check(saved == null, "duplicate_history");
            saved = e;
        }
        return saved;
    }

    HistoryResumeMatcher.EpisodeMatch match(WatchHistory.Entry saved) {
        check(saved != null && SITE.equals(saved.site) && video.id.equals(saved.id)
                && video.title.equals(saved.title) && B.equals(saved.line) && TWO.equals(saved.episode)
                && saved.index == 0 && longClip(saved.duration) && saved.updated > 0
                && saved.position >= 780000 && saved.resume() == saved.position, "history_identity");
        HistoryResumeMatcher.EpisodeMatch pick = HistoryResumeMatcher.matchHistoryEpisode(video, saved);
        check(pick != null && pick.line == second && pick.episode == b2, "history_match");
        return pick;
    }

    static boolean longClip(int duration) {
        return duration >= LONG_MS - 3000 && duration <= LONG_MS + 3000;
    }

    String receipt(int pid, WatchHistory.Entry saved) {
        match(saved);
        return run + "-" + pid + "-" + saved.position + "-" + saved.duration + "-" + saved.updated;
    }

    HistoryResumeMatcher.EpisodeMatch verify(String receipt, int pid, WatchHistory.Entry saved) {
        check(receipt != null && receipt.matches("[0-9a-f]{8}-[1-9][0-9]{0,8}-[0-9]{6,7}-[0-9]{7}-[0-9]{13}"),
                "receipt_format");
        int previous = Integer.parseInt(receipt.split("-")[1]);
        check(previous != pid, "same_process");
        check(receipt.equals(receipt(previous, saved)), "history_changed");
        return match(saved);
    }

    /** Two actual clock readings, independent of the toolbar's predicted seek time. */
    static final class Progress {
        int start = -1, end;
        boolean sample(boolean frame, boolean audio, boolean video, boolean playing, int position,
                int expected, int seekTarget, long seekCount, long completed, long elapsed) {
            if (!frame || !audio || !video || !playing || completed != seekCount
                    || position <= 0 || position < expected - 1000) return false;
            if (expected > 0 && (seekCount == 0 || seekTarget != expected)) return false;
            check(expected != 0 || seekCount == 0, "unexpected_resume");
            // Allow the clock to run while the observer is descheduled.
            check(position <= expected + 2 * elapsed + 3000, "position_ahead");
            if (start < 0) start = position;
            end = position;
            return end - start >= 1000;
        }
    }
}
