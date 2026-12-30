package com.cloud.movie.tv;

import java.io.IOException;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.cloud.movie.tv.SwitchFixture.*;

public final class SwitchChecks {
    private static int count;

    private static void ok(boolean value) {
        if (!value) throw new AssertionError("case " + count);
        count++;
    }

    interface Test { void run() throws Exception; }
    private static void reject(Test test) throws Exception {
        try { test.run(); throw new AssertionError("accepted " + count); }
        catch (IllegalStateException | IOException expected) { count++; }
    }

    public static void main(String[] args) throws Exception {
        ok(readyForSeek(true, true, false, false));
        ok(!readyForSeek(false, true, false, true));
        reject(() -> readyForSeek(false, false, false, true));
        reject(() -> readyForSeek(false, true, true, true));
        reject(() -> readyForSeek(false, true, false, false));
        String run = "000abc13";
        isolated(TARGET, PROBE, "ct135switch", "seed", run);
        isolated(TARGET, PROBE, "ct135switch", "resume", run);
        reject(() -> isolated("com.cloud.movie.tv", PROBE, "ct135switch", "seed", run));
        reject(() -> isolated(TARGET, "other", "ct135switch", "seed", run));
        reject(() -> isolated(TARGET, PROBE, "", "seed", run));
        reject(() -> isolated(TARGET, PROBE, "ct135switch", "other", run));
        reject(() -> new SwitchFixture("000abc13&x"));
        SwitchFixture f = new SwitchFixture(run);
        ok(CloudTvManagedSites.independent(f.site) && !f.site.supported());
        ok(new JSONObject(f.player(A, f.a1.url)).getString("url").equals(f.a1.url));
        ok(new JSONObject(f.player(A, f.a2.url)).getString("url").equals(f.a2.url));
        ok(new JSONObject(f.player(B, f.b2.url)).getString("url").equals(f.b2.url));
        reject(() -> f.player(A, f.b2.url));
        reject(() -> f.player(B, f.b2.url + "&extra"));
        reject(() -> f.player(A, f.a1.url.replace("18127", "18128")));
        ok(f.requests == 3);
        for (Cms.Episode ep : new Cms.Episode[]{f.a1, f.a2, f.b2}) {
            String flag = ep == f.b2 ? B : A;
            Cms.Episode resolved = PlaybackController.pluginEpisode(f.site, ep,
                    new JSONObject(f.player(flag, ep.url)));
            ok(Cms.isMedia(resolved.url) && f.address(ep).equals(LocalProxy.rewrite(resolved.url))
                    && resolved.headers.isEmpty() && resolved.name.equals(ep.name));
        }
        ok(f.target(f.first, f.a2, 612340).episode == f.b2);
        reject(() -> f.target(f.first, f.a1, 612340));
        reject(() -> f.target(f.first, f.a2, 0));

        // Only this host test creates stored JSON. The instrumentation reads app data.
        JSONObject record = new JSONObject().put("site", SITE).put("id", f.video.id)
                .put("title", f.video.title).put("line", B).put("episode", TWO).put("index", 0)
                .put("position", 812345).put("duration", LONG_MS).put("updated", 1800000000100L);
        List<WatchHistory.Entry> entries = WatchHistory.read(new JSONArray().put(record).toString());
        WatchHistory.Entry saved = f.find(entries);
        String witness = f.receipt(101, saved);
        SwitchFixture fresh = new SwitchFixture(run);
        ok(fresh.verify(witness, 202, fresh.find(entries)).episode == fresh.b2);
        TvCrossSourceHistoryMerger.EpisodeResumeMatch match =
                TvCrossSourceHistoryMerger.findBestBookmarkForEpisode(entries, fresh.site, fresh.video,
                        fresh.second, fresh.b2, 0, "", "", "", true);
        ok(match != null && !match.fromCrossSource && match.resumePositionMs == 812345);
        reject(() -> fresh.verify(witness, 101, saved));
        reject(() -> fresh.verify(witness + "0", 202, saved));
        reject(() -> fresh.verify(witness, 202, null));
        reject(() -> new SwitchFixture("123abcde").verify(witness, 202, saved));
        saved.position++;
        reject(() -> fresh.verify(witness, 202, saved));
        saved.position--;
        saved.line = A;
        reject(() -> fresh.verify(witness, 202, saved));
        saved.line = B;
        saved.episode = ONE;
        reject(() -> fresh.verify(witness, 202, saved));
        saved.episode = TWO;
        saved.position = LONG_MS;
        reject(() -> fresh.verify(witness, 202, saved));

        Progress p = new Progress();
        for (int missing = 0; missing < 4; missing++)
            ok(!p.sample(missing != 0, missing != 1, missing != 2, missing != 3, 802000, 800000, 800000, 1, 1, 2000));
        ok(!p.sample(true,true,true,true,802000,800000,800000,1,0,2000));
        ok(!p.sample(true,true,true,true,802000,800000,0,1,1,2000));
        ok(!p.sample(true,true,true,true,802000,800000,800000,0,0,2000));
        ok(!p.sample(true,true,true,true,8000,800000,800000,1,1,2000));
        ok(p.start == -1);
        ok(!p.sample(true,true,true,true,802000,800000,800000,1,1,2000));
        ok(!p.sample(true,true,true,true,802000,800000,800000,1,1,3000));
        ok(p.sample(true,true,true,true,803000,800000,800000,1,1,4000));
        reject(() -> new Progress().sample(true,true,true,true,802000,0,800000,1,1,2000));
        reject(() -> new Progress().sample(true,true,true,true,940000,800000,800000,1,1,2000));
        System.out.println("PASS ct135switch host " + count + " checks");
    }
}
