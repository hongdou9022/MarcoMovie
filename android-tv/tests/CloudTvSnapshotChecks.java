package com.cloud.movie.tv;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.json.JSONObject;

public final class CloudTvSnapshotChecks {
    private static int passed;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (passed + 1));
        passed++;
    }

    private static String fixture(String folder, String name) throws Exception {
        return new String(
                Files.readAllBytes(Paths.get(folder, name + ".json")), StandardCharsets.UTF_8);
    }

    private static void reject(CloudTvSnapshot old, int code, String body, String tag, long rev) {
        try {
            CloudTvSnapshot.receive(old, code, body, tag, rev);
            throw new AssertionError("accepted invalid response " + code);
        } catch (Exception expected) {
            check(
                    (expected instanceof CloudTvSnapshot.AccessDenied)
                            == (code == 401 || code == 403));
            check((expected instanceof CloudTvSnapshot.Unavailable) == (code == 503));
        }
    }

    public static void main(String[] args) throws Exception {
        String raw = fixture(args[0], "compatible");
        String tag = "\"abc\"";
        CloudTvSnapshot initial = CloudTvSnapshot.receive(null, 200, raw, tag, 19);
        check(initial.count == new JSONObject(raw).getJSONArray("sites").length());
        check(CloudTvSnapshot.receive(initial, 304, "", tag, 19) == initial);
        CloudTvSnapshot inherited = CloudTvSnapshot.receive(initial, 304, "", tag, 3);
        check(inherited.raw.equals(raw) && inherited.revision == 3);
        CloudTvSnapshot disk =
                new CloudTvSnapshot(
                        new JSONObject(new String(inherited.encode(), StandardCharsets.UTF_8)));
        check(disk.revision == 3 && tag.equals(disk.etag) && raw.equals(disk.raw));
        check(CloudTvSnapshot.receive(disk, 304, "", tag, 4).revision == 4);
        String aliases = "{\"sites\":[{\"key\":\"ct_a\",\"ctAlternates\":[\"ct_b\"]}]}";
        check(CloudTvSnapshot.receive(null, 200, aliases, tag, 4).count == 1);
        String a = "{\"sites\":[{\"key\":\"ct_a\",\"type\":3,\"api\":\"alpha\",\"jar\":\"one\"}]}";
        String b = a.replace("ct_a\"", "ct_b\",\"ctAlternates\":[\"ct_a\"]");
        CloudTvSnapshot before = CloudTvSnapshot.receive(null, 200, a, tag, 5);
        CloudTvSnapshot match = CloudTvSnapshot.receive(before, 200, b, tag, 6);
        check(match.playableRaw.equals(b));
        check(!CloudTvSnapshot.receive(null, 200, b, tag, 6).playableRaw.contains("ctAlternates"));
        for (String changed :
                new String[] {
                    b.replace("alpha", "beta"),
                    b.replace("one", "two"),
                    b.replace("\"type\":3", "\"type\":4"),
                    b.replace("\"type\":3", "\"type\":3,\"ext\":\"changed\"")
                }) {
            CloudTvSnapshot moved = CloudTvSnapshot.receive(before, 200, changed, tag, 6);
            check(moved.raw.equals(changed) && !moved.playableRaw.contains("ctAlternates"));
        }
        CloudTvSnapshot cached =
                new CloudTvSnapshot(
                        new JSONObject(new String(match.encode(), StandardCharsets.UTF_8)));
        check(cached.playableRaw.equals(b));
        check(CloudTvSnapshot.receive(cached, 304, "", tag, 7).playableRaw.equals(b));
        CloudTvSnapshot reused =
                CloudTvSnapshot.receive(before, 200, a.replace("alpha", "beta"), tag, 6);
        check(
                !CloudTvSnapshot.receive(reused, 200, b.replace("alpha", "beta"), tag, 7)
                        .playableRaw
                        .contains("ctAlternates"));
        check(CloudTvSnapshot.receive(before, 200, b, tag, 6).playableRaw.equals(b));
        reject(null, 200, aliases.replace("ct_b", "ct_a"), tag, 4);
        reject(null, 200, aliases.replace("ct_b", "ct_other@ct_b"), tag, 4);
        reject(null, 200, aliases.replace("ct_b", "ct_b\",\"ct_b"), tag, 4);
        reject(null, 304, "", tag, 3);
        reject(disk, 304, "", "\"other\"", 3);
        reject(disk, 503, "", null, 0);
        reject(disk, 401, "", null, 0);
        reject(disk, 403, "", null, 0);
        check(disk.savedAt > 0 && disk.savedAt == inherited.savedAt);
        reject(disk, 200, raw, null, 1);
        reject(disk, 200, raw, tag, 0);
        reject(disk, 200, fixture(args[0], "invalid"), tag, 4);
        reject(disk, 200, "{\"sites\":[{\"key\":\"ct_x\"},{\"key\":\"ct_x\"}]}", tag, 4);
        reject(disk, 200, "{\"sites\":[{\"key\":\"local\"}]}", tag, 4);
        reject(disk, 200, "{\"sites\":[{\"key\":\"ct_\"}]}", tag, 4);
        String live =
                "{\"key\":\"ct_tv\",\"name\":\"TV\",\"url\":\"https://media.example.invalid/channels.m3u\"}";
        String liveOnly = "{\"sites\":[],\"lives\":[" + live + "]}";
        CloudTvSnapshot tv = CloudTvSnapshot.receive(disk, 200, liveOnly, tag, 4);
        check(tv.count == 0 && tv.liveCount == 1 && !tv.empty());
        check(CloudTvSnapshot.receive(tv, 304, "", tag, 4) == tv);
        check(CloudTvSnapshot.receive(tv, 200, "{\"sites\":[],\"lives\":[]}", tag, 5).empty());
        reject(disk, 200, liveOnly.replace("https://", "file://"), tag, 4);
        reject(disk, 200, liveOnly.replace("channels.m3u", "file?token=a"), tag, 4);
        reject(disk, 200, liveOnly.replace("ct_tv", "local"), tag, 4);
        reject(
                disk,
                200,
                liveOnly.replace("\"sites\":[]", "\"sites\":[{\"key\":\"ct_tv\"}]"),
                tag,
                4);
        reject(disk, 200, liveOnly.replace(live, live + "," + live), tag, 4);
        check(disk.revision == 3 && raw.equals(disk.raw));
        check(
                CloudTvSnapshot.receive(disk, 200, fixture(args[0], "empty"), "\"empty\"", 5).count
                        == 0);
        System.out.println("CloudTV snapshot checks passed: " + passed);
    }
}
