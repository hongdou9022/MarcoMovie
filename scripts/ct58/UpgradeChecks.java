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
        boolean offline;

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
            return new HttpURLConnection(new URL(address)) {
                public void connect() {}
                public void disconnect() {}
                public boolean usingProxy() { return false; }
                public int getResponseCode() { return offset > 0 ? 416 : 200; }
                public int getContentLength() { return bytes.length; }
                public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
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
            Files.write(part.toPath(), Arrays.copyOf(bytes, 50));
            prefs.edit().putString("partial_sha", offer.sha).apply();
            mgr.download();
            idle(mgr);
            check(net.offsets.equals(Arrays.asList(50L, 0L)) && mgr.ready(), "416 restart");
            check(mgr.verifiedDownload(offer).isFile(), "valid install or export");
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
