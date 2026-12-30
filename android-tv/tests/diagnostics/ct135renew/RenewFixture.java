package com.cloud.movie.tv;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;

/** Closed set of routes, synthetic catalog item and independent origin evidence. */
final class RenewFixture {
    static final int PORT = 18135, FAILED_SEGMENT = 62, SEGMENT_MS = 2000;
    final String run, base;
    final int status;
    final Cms.Video video;
    final Cms.Line line;
    final Cms.Episode episode;

    static final class Failure extends IllegalStateException {
        Failure(String reason) { super(reason); }
    }

    static void check(boolean ok, String reason) {
        if (!ok) throw new Failure(reason);
    }

    static void isolated(String target, String probe, String consent) {
        check("local.ct139.tv".equals(target) && "local.ct135renew.probe".equals(probe)
                && "ct135renew".equals(consent), "isolation");
    }

    static String labApi(String service) {
        if ("https://127.0.0.1:19127".equals(service)) return "http://127.0.0.1:19128/lab/movies";
        if ("https://127.0.0.1:19137".equals(service)) return "http://127.0.0.1:19138/lab/movies";
        throw new Failure("lab_origin");
    }

    static boolean labSite(Cms.Site site, String api) {
        // Cms.parseConfig supplies this header even when the published site has no headers.
        return site.type == 1 && site.supported() && api.equals(site.api) && !site.requiresParser
                && site.headers.size() == 1 && Cms.USER_AGENT.equals(site.headers.get("User-Agent"));
    }

    static long activePlayback(long played, long since, long now) {
        return played + (since < 0 ? 0 : Math.max(0, now - since));
    }

    static boolean seekApproach(String value) {
        check(value == null || "continuous".equals(value) || "seek".equals(value), "approach");
        return "seek".equals(value);
    }

    static boolean reached(int target, long before, long issued, long done, int actualTarget, int position) {
        check(target >= 94000 && target <= 98000, "seek_target");
        if (issued <= before || issued != done) return false;
        check(actualTarget == target, "seek_changed");
        return position >= target - SEGMENT_MS && position <= target + 3 * SEGMENT_MS;
    }

    static void resume(long failedAt, int hint, int firstNew, long frameAt) {
        check(failedAt >= 59000 && failedAt <= (FAILED_SEGMENT + 1) * SEGMENT_MS
                && Math.abs(failedAt - hint) <= 1500 && firstNew > 0 && firstNew <= FAILED_SEGMENT
                && Math.abs(firstNew * SEGMENT_MS - hint) <= 2 * SEGMENT_MS
                && Math.abs(frameAt - hint) <= 2 * SEGMENT_MS, "resume_position");
    }

    RenewFixture(String run, String code, int port) throws Exception {
        check(run != null && run.matches("[a-f0-9]{8}"), "run");
        check("403".equals(code) || "404".equals(code), "status");
        this.run = run;
        status = Integer.parseInt(code);
        base = "http://127.0.0.1:" + port + "/" + run + "/" + code + "/";
        String url = base + "index.m3u8";
        JSONObject item = new JSONObject().put("vod_id", "ct135renew-" + run)
                .put("vod_name", "分片续期 " + run).put("vod_play_from", "联测")
                .put("vod_play_url", "第01集$" + url);
        video = Cms.listing(new JSONObject().put("list", new JSONArray().put(item)).toString()).videos.get(0);
        line = video.lines.get(0);
        episode = line.episodes.get(0);
        check(video.id.equals("ct135renew-" + run) && video.lines.size() == 1 && line.episodes.size() == 1
                && url.equals(episode.url) && Cms.isDirectStreamUrl(episode.url) && !renewed(), "catalog");
    }

    boolean renewed() {
        return episode.media.optBoolean("_segmentRenewed", false);
    }

    JSONObject proof() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(base + "proof").openConnection(Proxy.NO_PROXY);
        c.setConnectTimeout(3000);
        c.setReadTimeout(3000);
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        try {
            check(c.getResponseCode() == 200, "proof_http");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[1024];
                for (int n; (n = in.read(buf)) != -1;) {
                    check(bytes.size() + n <= 4096, "proof_size");
                    bytes.write(buf, 0, n);
                }
            }
            JSONObject p = new JSONObject(bytes.toString("UTF-8"));
            check(run.equals(p.getString("run")) && status == p.getInt("status"), "proof_identity");
            return p;
        } finally {
            c.disconnect();
        }
    }

    void fresh() throws Exception {
        JSONObject p = proof();
        check(p.getInt("oldLists") == 0 && p.getInt("newLists") == 0 && p.getInt("failed") == 0
                && p.getInt("firstOld") == -1 && p.getInt("firstNew") == -1, "origin_reused");
    }

    String confirm(int firstNew, long recoveredBytes) throws Exception {
        JSONObject p = proof();
        check(p.getInt("oldLists") > 0 && p.getInt("newLists") > 0 && p.getInt("firstOld") == 0
                && p.getInt("failed") > 0 && firstNew > 0 && firstNew <= FAILED_SEGMENT
                && p.getInt("firstNew") == firstNew && recoveredBytes > 0
                && p.getLong("recoveredBytes") == recoveredBytes, "origin_chain");
        return "origin oldLists=" + p.getInt("oldLists") + " failedGets=" + p.getInt("failed")
                + " newLists=" + p.getInt("newLists") + " firstNew=" + firstNew
                + " recoveredBytes=" + recoveredBytes;
    }
}
