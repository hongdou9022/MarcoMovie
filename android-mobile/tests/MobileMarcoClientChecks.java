package com.cloud.movie;

import com.cloud.movie.tv.MobileMarcoTvHarness;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

public final class MobileMarcoClientChecks {
    private static int count;

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        count++;
    }

    public static void main(String[] args) throws Exception {
        try (MobileMarcoTvHarness tv = new MobileMarcoTvHarness()) {
            String qr = tv.pairUri();
            MobileMarcoClient.Device device = MobileMarcoClient.pair(qr, "test", true);
            check(device.credential.length() == 43, "pair credential");
            try {
                MobileMarcoClient.pair(qr, "replay", true);
                throw new AssertionError("pair replay");
            } catch (java.io.IOException expected) {
                count++;
            }
            MobileMarcoClient.Device wrong =
                    new MobileMarcoClient.Device(
                            device.id,
                            device.host,
                            device.port,
                            (device.fingerprint.charAt(0) == '0' ? "1" : "0")
                                    + device.fingerprint.substring(1),
                            device.clientId,
                            device.credential,
                            device.label);
            int before = tv.frames();
            try {
                MobileMarcoClient.command(wrong, "state", MobileMarcoClient.map());
                throw new AssertionError("pin mismatch");
            } catch (MobileMarcoClient.ConnectFailure expected) {
                count++;
            }
            check(tv.frames() == before, "pin mismatch never sends business frames");
            tv.input();
            Map<String, Object> text =
                    MobileMarcoClient.command(
                            device,
                            "text.commit",
                            MobileMarcoClient.map("text", "流浪地球 🚀", "submit", false));
            check(
                    "流浪地球 🚀".equals(text.get("lastCommittedText"))
                            && "流浪地球 🚀".equals(tv.lastText()),
                    "text revision and UTF-8");
            // A new TLS session uses the current focus revision after the first commit.
            MobileMarcoClient.command(
                    device, "text.commit", MobileMarcoClient.map("text", "second", "submit", true));
            check("second".equals(tv.lastText()), "reconnect and updated focus revision");
            tv.player();
            Map<String, Object> play =
                    MobileMarcoClient.command(
                            device, "media.command", MobileMarcoClient.map("op", "play"));
            check(Boolean.TRUE.equals(play.get("playing")), "play");
            Map<String, Object> seek =
                    MobileMarcoClient.command(
                            device,
                            "media.command",
                            MobileMarcoClient.map("op", "seekDelta", "value", 10000));
            check(((Number) seek.get("positionMs")).intValue() == 10000, "seek");
            MobileMarcoClient.command(
                    device, "media.selectEpisode", MobileMarcoClient.map("episodeIndex", 2));
            check(
                    ((Number) ((Map<?, ?>) tv.state().get("mediaState")).get("episodeIndex"))
                                    .intValue()
                            == 2,
                    "current state revision for episode");
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<Future<Boolean>> results = new ArrayList<>();
                for (int i = 0; i < 18; i++)
                    results.add(
                            pool.submit(
                                    () -> {
                                        MobileMarcoClient.command(
                                                device,
                                                "nav.step",
                                                MobileMarcoClient.map("dir", "up"));
                                        return true;
                                    }));
                for (Future<Boolean> result : results)
                    check(result.get(20, TimeUnit.SECONDS), "concurrent command");
            } finally {
                pool.shutdownNow();
            }
            Map<String, Object> state =
                    MobileMarcoClient.command(device, "state", MobileMarcoClient.map());
            check("player".equals(state.get("surface")), "reconnect state");
            try {
                MobileMarcoClient.command(
                        device,
                        "text.commit",
                        MobileMarcoClient.map("text", "bad", "submit", true));
                throw new AssertionError("unsupported surface");
            } catch (java.io.IOException expected) {
                count++;
            }
        }
        System.out.println("PASS MobileMarcoClientChecks (" + count + " checks)");
    }
}
