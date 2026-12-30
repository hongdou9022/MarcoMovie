package com.cloud.movie.tv;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.cloud.movie.tv.RenewFixture.*;

/** Host checks only. No Activity, codec, synthetic rendering event or simulated device verdict. */
public final class RenewChecks {
    private interface Attempt { void run() throws Exception; }

    private static void rejects(Attempt attempt) throws Exception {
        try { attempt.run(); }
        catch (Failure expected) { return; }
        throw new AssertionError("accepted invalid case");
    }

    private static byte[] get(HlsStreamProxy.Playback owner, int id, String range, int expected)
            throws Exception {
        Map<String, String> query = new HashMap<>();
        query.put("sid", owner.session.id);
        query.put("t", Integer.toString(id));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        HlsStreamProxy.handle(id == 0 ? "/hls" : "/seg", "GET", query,
                range == null ? Collections.emptyMap() : Collections.singletonMap("range", range), out);
        String wire = out.toString("ISO-8859-1");
        int end = wire.indexOf("\r\n\r\n");
        check(end > 0 && wire.startsWith("HTTP/1.1 " + expected + " "), "http_" + expected);
        if (expected == 206) check(wire.substring(0, end).contains("Content-Range: bytes 188-563/"), "range");
        return Arrays.copyOfRange(out.toByteArray(), end + 4, out.size());
    }

    private static HlsStreamProxy.Playback open(RenewFixture f, String key) throws Exception {
        String root = HlsStreamProxy.register(f.episode.url, Collections.emptyMap(), false);
        HlsStreamProxy.Playback owner = HlsStreamProxy.attach(root);
        check(owner != null && !owner.ownsSegment(root, 0), "attach");
        String list = new String(get(owner, 0, null, 200), StandardCharsets.UTF_8);
        int n = 0;
        for (String line : list.split("\r?\n")) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String expected = f.base + key + "/" + String.format(java.util.Locale.ROOT, "%03d.ts", n);
            n++;
            check(owner.ownsSegment(line, n) && expected.equals(owner.session.resolveId(n)), "segment_" + n);
        }
        check(n == 90 && list.contains("#EXT-X-ENDLIST"), "vod");
        return owner;
    }

    public static void main(String[] args) throws Exception {
        isolated("local.ct139.tv", "local.ct135renew.probe", "ct135renew");
        rejects(() -> isolated("other", "local.ct135renew.probe", "ct135renew"));
        rejects(() -> isolated("local.ct139.tv", "local.ct135renew.probe", null));
        check(labApi("https://127.0.0.1:19127").equals("http://127.0.0.1:19128/lab/movies")
                && labApi("https://127.0.0.1:19137").equals("http://127.0.0.1:19138/lab/movies"), "lab");
        rejects(() -> labApi("https://127.0.0.1:19137/other"));
        String api = labApi("https://127.0.0.1:19127");
        JSONObject site = new JSONObject().put("key", "ct_lab1").put("name", "测试片库")
                .put("api", api).put("type", 1).put("searchable", 1).put("quickSearch", 1);
        String raw = new JSONObject().put("sites", new JSONArray().put(site)).put("lives", new JSONArray()).toString();
        Cms.Site parsed = Cms.parseConfig(raw, "").sites.get(0);
        check("ct_lab1".equals(parsed.key) && labSite(parsed, api)
                && !labSite(parsed, labApi("https://127.0.0.1:19137")), "lab_catalog");
        parsed.headers.put("X-Extra", "test");
        check(!labSite(parsed, api), "custom_headers");
        check(!seekApproach(null) && !seekApproach("continuous") && seekApproach("seek"), "approach");
        rejects(() -> seekApproach("skip"));
        check(activePlayback(500, -1, 70000) == 500, "buffering_time");
        check(activePlayback(500, 71000, 70000) == 500, "backwards_clock");
        check(activePlayback(500, 10500, 70000) == 60000, "active_threshold");
        check(reached(96000, 2, 3, 3, 96000, 96300), "seek_confirmed");
        check(!reached(96000, 2, 2, 2, 96000, 96000), "stale_seek");
        check(!reached(96000, 2, 3, 2, 96000, 96000), "incomplete_seek");
        check(!reached(96000, 2, 3, 3, 96000, 1200), "not_moved");
        check(!reached(96000, 2, 3, 3, 96000, 125000), "past_failure");
        rejects(() -> reached(96000, 2, 3, 3, 95000, 96000));
        rejects(() -> reached(124000, 2, 3, 3, 124000, 124000));
        resume(90500, 90500, 45, 90550);
        rejects(() -> resume(90500, 90500, 0, 90550));
        rejects(() -> resume(90500, 90500, 45, 0));
        rejects(() -> resume(90500, 120000, 60, 120000));
        rejects(() -> new RenewFixture("bad/path", "403", PORT));
        rejects(() -> new RenewFixture("1234abcd", "401", PORT));
        RenewFixture f = new RenewFixture(args[0], args[1], Integer.parseInt(args[2]));
        f.fresh();
        int expired = FAILED_SEGMENT + 1;
        HlsStreamProxy.Playback old = open(f, "old");
        rejects(f::fresh);
        check(get(old, 1, null, 200)[0] == 0x47, "start");
        get(old, expired, null, f.status);
        get(old, expired, "bytes=188-", f.status);
        rejects(() -> f.confirm(45, 188));
        TvSegmentRecovery gate = new TvSegmentRecovery();
        gate.playing(true, 0);
        gate.playing(false, 59999);
        check(!gate.take(f.status, true, 80000), "paused_time");
        gate.playing(true, 80000);
        String oldUrl = HlsStreamProxy.buildLocalUrl("/seg", old.session.id, expired, false);
        check(!gate.take(f.status, false, 80001) && !gate.take(401, true, 80001)
                && gate.take(f.status, old.ownsSegment(oldUrl, expired), 80001)
                && !gate.take(f.status, true, 80002), "gate");
        old.close();
        HlsStreamProxy.Playback next = open(f, "new");
        check(!old.ownsSegment(oldUrl, expired) && !next.ownsSegment(oldUrl, expired), "stale_owner");
        get(old, expired, null, f.status); // Old URL still fails after the new list is issued.
        check(get(next, 46, null, 200)[0] == 0x47, "resumed");
        byte[] copy = get(next, expired, null, 200);
        byte[] part = get(next, expired, "bytes=188-563", 206);
        check(copy.length % 188 == 0 && copy[0] == 0x47
                && Arrays.equals(part, Arrays.copyOfRange(copy, 188, 564)), "partial");
        get(next, expired, "bytes=99999999-", 416);
        rejects(() -> f.confirm(0, copy.length));
        rejects(() -> f.confirm(45, copy.length - 1));
        System.out.println("PASS host proxy status=" + f.status + " " + f.confirm(45, copy.length));
        next.close();
        MoviePlayer.mediaHttpClient().dispatcher().executorService().shutdown();
    }
}
