// Compiled separately inside each app's package by test_cloudtv_release.py.
package fixture;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Run the real updater against an isolated package manager, file store and HTTP responses. */
public final class UpgradeChecks {
    private static int count;
    private static final String ABI = System.getProperty("abi");

    static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        count++;
    }

    static class Network implements UpdateManager.Connector {
        final String feedUrl, apkUrl;
        final List<Long> offsets = new ArrayList<>();
        byte[] body;
        JSONObject feed;
        boolean offline, resume;

        Network(JSONObject feed, byte[] body, boolean mobile) throws Exception {
            this.feed = feed;
            this.body = body;
            feedUrl = UpdatePolicy.feeds("preview", mobile)[0];
            apkUrl = feed.getJSONObject("artifacts").getJSONObject(ABI).getString("url");
        }

        public HttpURLConnection open(String address, long offset) throws Exception {
            boolean metadata = feedUrl.equals(address);
            if (!metadata && !apkUrl.equals(address)) throw new AssertionError("unexpected URL");
            if (offline) throw new IOException("offline");
            if (!metadata) offsets.add(offset);
            byte[] bytes = metadata ? feed.toString().getBytes("UTF-8") : body;
            int start = resume ? (int) offset : 0;
            return new HttpURLConnection(new URL(address)) {
                public void connect() {}
                public void disconnect() {}
                public boolean usingProxy() { return false; }
                public int getResponseCode() { return offset == 0 ? 200 : resume ? 206 : 416; }
                public String getHeaderField(String key) {
                    if (start == 0 || !"Content-Range".equals(key)) return null;
                    return "bytes " + start + "-" + (bytes.length - 1) + "/" + bytes.length;
                }
                public int getContentLength() { return bytes.length - start; }
                public InputStream getInputStream() {
                    return new ByteArrayInputStream(bytes, start, bytes.length - start);
                }
            };
        }
    }

    static void idle(UpdateManager manager) throws Exception {
        manager.worker.submit(() -> {}).get(10, TimeUnit.SECONDS);
        check(!manager.busy, "updater did not finish");
    }

    static void reject(Context context, File file, UpdateManager.Release offer, String name)
            throws Exception {
        try {
            UpdateManager.verifyApk(context, file, offer);
            throw new AssertionError("accepted " + name);
        } catch (IOException expected) {
            count++;
        }
    }

    static void intermediateUpgrade(Context ctx, Network net, int code) throws Exception {
        String sha = net.feed.getJSONObject("artifacts").getJSONObject(ABI).getString("sha256");
        File folder = new File(ctx.getCacheDir(), "updates");
        folder.mkdirs();
        File part = new File(folder, "release.part");
        for (boolean match : new boolean[]{false, true}) {
            SharedPreferences state = ctx.getSharedPreferences("intermediate", 0);
            state.edit().putString("channel", "preview").putString("metadata", net.feed.toString())
                    .putInt("installed_code", code - 2).putInt("pending_code", code - 1)
                    .putLong("last_attempt", 1).putString("partial_sha", match ? sha : "obsolete")
                    .putString("download_sha", "obsolete").apply();
            Files.write(part.toPath(), Arrays.copyOf(net.body, 50));
            Files.write(new File(folder, "release.apk").toPath(), new byte[1]);
            UpdateManager manager = new UpdateManager(ctx, state, net);
            try {
                check(manager.available != null && manager.available.code == code
                        && state.contains("metadata"), "intermediate upgrade lost newer offer");
                check(!manager.apk().exists() && !state.contains("download_sha")
                        && !state.contains("pending_code") && !state.contains("last_attempt")
                        && state.getInt("installed_code", 0) == code - 1, "old install still pending");
                if (!match) {
                    check(!part.exists() && !state.contains("partial_sha"), "kept unrelated partial");
                    continue;
                }
                check(part.length() == 50 && sha.equals(state.getString("partial_sha", "")),
                        "intermediate upgrade lost partial");
                net.resume = true;
                manager.download();
                idle(manager);
                check(net.offsets.equals(Arrays.asList(50L)) && manager.ready()
                        && UpdateManager.sha(manager.verifiedDownload(manager.available)).equals(sha),
                        "failed 206 resume after intermediate upgrade");
            } finally {
                manager.setChannel("stable");
                manager.worker.shutdownNow();
                net.offsets.clear();
                net.resume = false;
            }
        }
        SharedPreferences cache = ctx.getSharedPreferences("complete", 0);
        cache.edit().putString("channel", "preview").putString("metadata", net.feed.toString())
                .putInt("installed_code", code - 2).putString("download_sha", sha).apply();
        Files.write(new File(folder, "release.apk").toPath(), net.body);
        UpdateManager restored = new UpdateManager(ctx, cache, net);
        try {
            check(restored.ready() && restored.verifiedDownload(restored.available).isFile()
                    && net.offsets.isEmpty(), "intermediate upgrade lost verified newer APK");
        } finally {
            restored.setChannel("stable");
            restored.worker.shutdownNow();
        }
    }

    static void temporaryPackageFailure(Context ctx, UpdateManager mgr, Network net) throws Exception {
        UpdateManager.Release offer = mgr.available;
        net.offsets.clear();
        for (boolean app : new boolean[]{false, true}) {
            ctx.pm.failAppOnce = app;
            ctx.pm.failPackageOnce = !app;
            try {
                mgr.verifiedDownload(offer);
                throw new AssertionError("returned APK without package state");
            } catch (UpdateManager.PackageStateUnavailable expected) {
                check(mgr.ready() && mgr.available == offer && mgr.prefs.contains("metadata")
                        && offer.sha.equals(mgr.prefs.getString("download_sha", "")), "lost valid APK");
            }
            check(mgr.verifiedDownload(offer).isFile(), "cannot retry install or export");
        }
        mgr.prefs.edit().putInt("pending_code", offer.code).apply();
        ctx.pm.failAppOnce = true;
        UpdateManager cold = new UpdateManager(ctx, ctx.getSharedPreferences("updates", 0), net);
        try {
            check(cold.available == null && !cold.ready() && cold.apk().isFile()
                    && cold.prefs.getInt("pending_code", 0) == offer.code
                    && cold.prefs.contains("metadata") && offer.sha.equals(cold.prefs.getString("download_sha", "")),
                    "cold start invalidated cache or exposed an unchecked APK");
            try {
                cold.verifiedDownload(offer);
                throw new AssertionError("stale offer allowed before recovery");
            } catch (IOException expected) {
                count++;
            }
        } finally {
            cold.worker.shutdownNow();
        }
        UpdateManager retry = new UpdateManager(ctx, ctx.getSharedPreferences("updates", 0), net);
        try {
            check(!retry.prefs.contains("pending_code") && retry.ready()
                    && retry.verifiedDownload(retry.available).isFile() && net.offsets.isEmpty(),
                    "cold start required redownload after transient error");
        } finally {
            retry.worker.shutdownNow();
            mgr.prefs.edit().remove("pending_code").apply();
        }
    }

    static void userData(Context context, boolean mobile, boolean seed) {
        String[][] rows = {
            mobile ? new String[]{"cloudtv_mobile_session", "sealed", "fixture-mobile"}
                   : new String[]{"cloudtv_tv_v2", "session", "fixture-tv"},
            {"movie", "watch_history", "[{\"episode\":3,\"position\":12345}]"},
            mobile ? new String[]{"movie_mobile", "theme_mode", "2"}
                   : new String[]{"movie", "tv_navigation_mode", "1"}
        };
        for (String[] row : rows) {
            SharedPreferences prefs = context.getSharedPreferences(row[0], 0);
            if (seed) prefs.edit().putString(row[1], row[2]).apply();
            else check(row[2].equals(prefs.getString(row[1], "")), "lost " + row[1]);
        }
    }

    public static void main(String[] args) throws Exception {
        JSONObject feed = new JSONObject(new String(Files.readAllBytes(new File(args[0]).toPath()), "UTF-8"));
        File apk = new File(args[1]), otherAbi = new File(args[2]);
        String pkg = UpgradeChecks.class.getPackage().getName();
        boolean mobile = "com.cloud.movie".equals(pkg);
        String edition = mobile ? "mobile" : "tv";
        int code = feed.getInt("versionCode");
        if (args.length == 7) {
            UpdatePolicy.verifyNativeAbi(new File(args[5]), ABI);
            count++;
            try {
                UpdatePolicy.verifyNativeAbi(new File(args[6]), ABI);
                throw new AssertionError("accepted opposite probe split");
            } catch (IOException expected) {
                check("wrong APK split".equals(expected.getMessage()), "wrong reason for probe rejection");
            }
        }
        Context ctx = new Context();
        PackageInfo current = ctx.pm.current, next = ctx.pm.candidate;
        ctx.packageName = current.packageName = next.packageName = pkg;
        current.versionName = "0.0.1";
        current.versionCode = code - 1;
        next.versionName = feed.getString("versionName");
        next.versionCode = code;
        for (PackageInfo info : new PackageInfo[] {current, next}) {
            info.sign(args[3]);
            info.applicationInfo.metaData.put(pkg + ".EDITION", edition);
        }

        userData(ctx, mobile, true);
        byte[] bytes = Files.readAllBytes(apk.toPath());
        Network net = new Network(feed, bytes, mobile);
        intermediateUpgrade(ctx, net, code);
        SharedPreferences prefs = ctx.getSharedPreferences("updates", 0);
        prefs.edit().putString("mode", "notify").putString("channel", "preview").apply();
        UpdateManager unsupported = new UpdateManager(ctx, prefs, net, new String[]{"x86_64"});
        try {
            unsupported.check(true);
            idle(unsupported);
            check(unsupported.available == null && unsupported.message.contains("架构") && net.offsets.isEmpty(), "unsupported processor");
        } finally {
            unsupported.worker.shutdownNow();
        }
        UpdateManager mgr = new UpdateManager(ctx, prefs, net);
        try {
            net.feed = new JSONObject(feed.toString()).put("channel", "stable");
            mgr.check(true);
            idle(mgr);
            check(mgr.available == null && !mgr.ready(), "foreign channel");
            net.feed = new JSONObject(feed.toString()).put("versionCode", Integer.MAX_VALUE);
            mgr.check(true);
            idle(mgr);
            check(mgr.available == null && !UpdatePolicy.newer(Integer.MAX_VALUE, code),
                    "reserved installed-version sentinel offered");
            net.feed = new JSONObject(feed.toString()).put("versionCode", Integer.MAX_VALUE - 1);
            mgr.check(true);
            idle(mgr);
            check(mgr.available != null && mgr.available.code == Integer.MAX_VALUE - 1,
                    "last usable version rejected");
            net.feed = new JSONObject(feed.toString()).put("versionCode", code - 2);
            mgr.check(true);
            idle(mgr);
            check(mgr.available == null && net.offsets.isEmpty(), "rollback offered");
            net.feed = feed;
            mgr.check(true);
            idle(mgr);
            UpdateManager.Release offer = mgr.available;
            check(offer != null && offer.abi.equals(ABI) && net.offsets.isEmpty(), "notify only");
            net.offline = true;
            mgr.check(true);
            idle(mgr);
            check(mgr.available == offer, "lost cached offer offline");
            net.offline = false;

            // All negatives below except the corrupt transfer have an exact matching digest.
            next.packageName = "local.ct58.foreign";
            reject(ctx, apk, offer, "wrong package");
            next.packageName = pkg;
            next.applicationInfo.metaData.put(pkg + ".EDITION", mobile ? "tv" : "mobile");
            reject(ctx, apk, offer, "wrong edition");
            next.applicationInfo.metaData.put(pkg + ".EDITION", edition);
            next.sign(args[4]);
            reject(ctx, apk, offer, "unrelated signer");
            next.sign(args[3]);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                next.versionCodeMajor = 1;
                reject(ctx, apk, offer, "truncated candidate version");
                next.versionCodeMajor = 0;
                current.versionCodeMajor = 1;
                reject(ctx, apk, offer, "truncated installed version");
                check(UpdateManager.installedCode(ctx) == Integer.MAX_VALUE, "unsupported installed version");
                current.versionCodeMajor = 0;
                next.signingInfo.history = new android.content.pm.Signature[]{
                    new android.content.pm.Signature(args[3]), new android.content.pm.Signature(args[4])};
                reject(ctx, apk, offer, "only a past certificate matches");
                next.sign(args[3]);
            }
            current.versionCode = code;
            reject(ctx, apk, offer, "reinstall");
            current.versionCode = code + 1;
            reject(ctx, apk, offer, "downgrade");
            current.versionCode = code - 1;
            JSONObject swapped = new JSONObject(feed.toString());
            swapped.getJSONObject("artifacts").getJSONObject(ABI)
                    .put("size", otherAbi.length()).put("sha256", UpdateManager.sha(otherAbi));
            reject(ctx, otherAbi, new UpdateManager.Release(swapped, "preview", mobile), "wrong split");

            try {
                UpdatePolicy.verifyNativeAbi(new File("relabeled.apk"), ABI);
                throw new AssertionError("accepted relabeled ELF");
            } catch (IOException expected) {
                count++;
            }

            net.body = bytes.clone();
            net.body[0] ^= 1;
            mgr.download();
            idle(mgr);
            File part = new File(mgr.folder(), "release.part");
            check(!mgr.ready() && !mgr.apk().exists() && !part.exists(), "corrupt download promoted");
            net.body = bytes;
            net.offsets.clear();
            ctx.pm.failAppOnce = true;
            mgr.download();
            idle(mgr);
            check(!mgr.ready() && !mgr.apk().exists() && part.length() == offer.size
                    && offer.sha.equals(prefs.getString("partial_sha", "")), "failed to retain unverified part");
            net.offsets.clear();
            ctx.pm.failAppOnce = true;
            mgr.download();
            idle(mgr);
            check(!mgr.ready() && part.length() == offer.size && net.offsets.isEmpty(),
                    "invalidated complete part on retry");
            Files.write(part.toPath(), Arrays.copyOf(bytes, 50));
            prefs.edit().putString("partial_sha", offer.sha).apply();
            mgr.download();
            idle(mgr);
            check(net.offsets.equals(Arrays.asList(50L, 0L)) && mgr.ready(), "416 restart");
            check(mgr.verifiedDownload(offer).isFile(), "valid install or export");
            temporaryPackageFailure(ctx, mgr, net);
            try (RandomAccessFile file = new RandomAccessFile(mgr.apk(), "rw")) {
                file.write(0);
            }
            try {
                mgr.verifiedDownload(offer);
                throw new AssertionError("corruption passed pre-install check");
            } catch (IOException expected) {
                check(!mgr.ready() && !mgr.apk().exists() && mgr.available == offer, "retry stuck");
            }
            mgr.download();
            idle(mgr);
            check(mgr.ready(), "redownload failed");
            check(mgr.setChannel("stable") && mgr.available == null && !mgr.apk().exists()
                    && !prefs.contains("metadata"), "channel kept stale package");
            check(mgr.setChannel("preview"), "cannot restore preview");
            mgr.check(true);
            idle(mgr);
            mgr.download();
            idle(mgr);
            check(mgr.ready(), "missing final download");
            prefs.edit().putInt("pending_code", code).apply();
        } finally {
            mgr.worker.shutdownNow();
        }

        ctx.pm.current = null;
        UpdateManager unreadable = new UpdateManager(ctx, ctx.getSharedPreferences("updates", 0), net);
        try {
            check(unreadable.prefs.getInt("installed_code", 0) == code - 1 && unreadable.apk().exists()
                    && unreadable.prefs.contains("pending_code"), "failed query reported upgrade");
        } finally {
            unreadable.worker.shutdownNow();
            ctx.pm.current = current;
        }

        UpdateManager cancelled = new UpdateManager(ctx, ctx.getSharedPreferences("updates", 0), net);
        try {
            check(cancelled.message.contains("未完成") && cancelled.ready(), "interrupted install");
            userData(ctx, mobile, false);
            Files.write(new File(cancelled.folder(), "release.part").toPath(), new byte[3]);
            cancelled.prefs.edit().putInt("pending_code", code).putString("partial_sha", "old").apply();
        } finally {
            cancelled.worker.shutdownNow();
        }

        // Simulate PackageManager reporting the upgraded version on the next cold start.
        ctx.pm.current = next;
        UpdateManager after = UpdateManager.get(ctx);
        try {
            check(after.message.contains("已升级至 " + next.versionName), "upgrade not recognized");
            check(!after.apk().exists() && !new File(after.folder(), "release.part").exists(),
                    "obsolete APK left behind");
            for (String key : new String[]{"pending_code", "metadata", "partial_sha", "download_sha", "last_attempt"})
                check(!after.prefs.contains(key), "left " + key);
            check(after.channel().equals("preview") && after.mode().equals("notify"), "settings lost");
            userData(ctx, mobile, false);
        } finally {
            after.worker.shutdownNow();
        }
        System.out.println("PASS " + edition + " " + ABI + " API " + android.os.Build.VERSION.SDK_INT
                + " fixture, " + count + " checks");
    }
}
