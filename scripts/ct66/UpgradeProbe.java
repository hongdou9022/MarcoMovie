// Compiled inside ONE module's Java namespace. The manifest always targets the random test ID.
package fixture;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public final class UpgradeProbe extends Instrumentation {
    private static final String ABI = "arm64-v8a";
    private static final int CUT = 131072;
    private static final boolean MOBILE = UpgradeData.MOBILE;
    private static final String URL_APK = UpdatePolicy.artifact("1.0.3", MOBILE, ABI);
    private String phase;
    private Context app;
    private SharedPreferences prefs;
    private File target;
    private String installer = "none";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args.getString("phase");
        start();
    }

    static void check(boolean ok, String key) {
        if (!ok) throw new AssertionError(key);
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            app = getTargetContext();
            check(app.getPackageName().matches("local\\.ct66\\.(mobile|tv)\\.p[0-9a-f]{16}")
                    && app.getPackageName().equals(getContext().getPackageName())
                    && (app.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0,
                    "host_identity");
            int version = UpdateManager.installedCode(app);
            int expected = "seed".equals(phase) ? 1 : "final".equals(phase) || "restart".equals(phase) ? 3 : 2;
            check(version == expected && ("1.0." + version).equals(UpdateManager.installedVersion(app)),
                    "installed_version");
            prefs = app.getSharedPreferences("updates", 0);
            target = new File(app.getFilesDir(), "target.apk");
            checkData("seed".equals(phase));
            exercise();
            checkData(false);
            check(prefs.edit().putString("ct66_last", phase).commit(), "flush");
            result.putString("ct66", "ok_" + phase + "_" + installer);
        } catch (Throwable error) {
            String kind = error instanceof AssertionError ? error.getMessage() : error.getClass().getSimpleName();
            result.putString("ct66", "fail_" + (kind != null && kind.matches("[a-zA-Z0-9_]+") ? kind : "check"));
        }
        finish(Activity.RESULT_OK, result);
    }

    private void checkData(boolean seed) throws Exception {
        String site = UpgradeData.account(app, seed);
        SharedPreferences library = app.getSharedPreferences(Prefs.FILE, 0);
        if (seed) {
            WatchHistory.Entry entry = new WatchHistory.Entry();
            entry.site = site;
            entry.title = "CT66";
            entry.id = "series";
            entry.line = "A";
            entry.episode = "第4集";
            entry.index = 3;
            entry.position = 284000;
            entry.duration = 3188000;
            entry.updated = System.currentTimeMillis();
            check(library.edit().putString(Prefs.WATCH_HISTORY, WatchHistory.upsert("[]", entry)).commit(),
                    "history_seed");
        }
        List<WatchHistory.Entry> entries = WatchHistory.read(library.getString(Prefs.WATCH_HISTORY, "[]"));
        check(entries.size() == 1, "history_count");
        WatchHistory.Entry row = entries.get(0);
        check(site.equals(row.site) && "series".equals(row.id) && row.index == 3
                && "第4集".equals(row.episode) && row.duration == 3188000 && row.resume() == 284000,
                "resume_position");
    }

    private File extract(String name) throws Exception {
        File file = new File(app.getFilesDir(), name + ".apk");
        try (InputStream in = app.getAssets().open(file.getName());
             OutputStream out = new FileOutputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
        }
        return file;
    }

    private JSONObject feed(File file, int code) throws Exception {
        JSONObject blob = new JSONObject().put("size", file.length())
                .put("sha256", UpdateManager.sha(file)).put("url", URL_APK);
        return new JSONObject().put("schema", 2).put("platform", UpdatePolicy.platform(MOBILE))
                .put("channel", "preview").put("versionCode", code).put("versionName", "1.0.3")
                .put("minSdk", 23).put("artifacts", new JSONObject().put(ABI, blob));
    }

    private void reject(File file, int code, String reason) throws Exception {
        UpdateManager.Release offer = new UpdateManager.Release(feed(file, code), "preview", MOBILE);
        try {
            UpdateManager.verifyApk(app, file, offer);
            throw new AssertionError("accepted_invalid_candidate");
        } catch (IOException expected) {
            check(reason.equals(expected.getMessage()), "unexpected_rejection");
        }
    }

    private void exercise() throws Exception {
        Loopback network = new Loopback();
        boolean seed = "seed".equals(phase);
        if (seed) {
            check(!prefs.contains("installed_code"), "dirty_install");
            check(prefs.edit().putString("channel", "preview").putString("mode", "off").commit(),
                    "update_settings_seed");
            extract("target");
            reject(target, 4, "package identity or compatibility");
            // Older package parsers expose only the low versionCode.
            if (android.os.Build.VERSION.SDK_INT >= 28)
                reject(extract("major"), 3, "package identity or compatibility");
            reject(extract("foreign"), 3, "signer");
        }
        if ("recover".equals(phase)) {
            check("lost".equals(prefs.getString("ct66_last", ""))
                    && prefs.getInt("pending_code", 0) == 3, "missing_pending_before_cold_start");
        }
        // Only the transfer phases need the local connector. Result dispatch uses the same
        // singleton as the production UpdateScreen, initialized before we set pending_code.
        UpdateManager manager = seed || "resume".equals(phase)
                ? new UpdateManager(app, prefs, network) : UpdateManager.get(app);
        try {
            File partial = new File(manager.folder(), "release.part");
            check(prefs.contains("channel") && "preview".equals(manager.channel())
                    && "off".equals(manager.mode()), "settings");
            if (seed) {
                manager.check(true);
                idle(manager);
                check(manager.available != null && manager.available.code == 3, "feed");
                manager.download();
                idle(manager);
                check(network.offsets.equals(Arrays.asList(0L, (long) CUT)) && !manager.ready()
                        && partial.length() == CUT && manager.available.sha.equals(prefs.getString("partial_sha", "")),
                        "interrupted");
            } else if ("resume".equals(phase)) {
                check("seed".equals(prefs.getString("ct66_last", "")) && manager.available != null
                        && partial.length() == CUT && !prefs.contains("last_attempt"), "intermediate");
                manager.download();
                idle(manager);
                check(network.offsets.equals(Collections.singletonList((long) CUT))
                        && network.ranged && !partial.exists() && !prefs.contains("partial_sha"), "range");
                verified(manager);
            } else if ("callback".equals(phase)) {
                verified(manager);
                MainActivity receiver = receiver();
                check(!prefs.contains("pending_code") && prefs.edit().putInt("pending_code", 3).commit(),
                        "callback_setup");
                FutureTask<Void> dispatch = new FutureTask<>(() -> {
                    receiver.onActivityResult(UpdateScreen.INSTALL, Activity.RESULT_CANCELED, null);
                    return null;
                });
                runOnMainSync(dispatch);
                dispatch.get();
                checkReturned(manager);
            } else if ("lost".equals(phase)) {
                // Independent fault injection: the process ends with no Activity result at all.
                verified(manager);
                check(prefs.edit().putInt("pending_code", 3).commit(), "interrupted_handoff");
            } else if ("cancel".equals(phase) || "retry".equals(phase)) {
                verified(manager);
                check(!prefs.contains("pending_code"), "stale_pending");
                check(prefs.edit().putInt("pending_code", 3).commit(), "pending");
                handoff(manager);
                check(UpdateManager.installedCode(app) == 2, "unexpected_install");
                verified(manager);
            } else if ("recover".equals(phase)) {
                check(manager.message.contains("未完成") && !prefs.contains("pending_code"), "cancel_recovery");
                verified(manager);
            } else if ("final".equals(phase) || "restart".equals(phase)) {
                check(manager.available == null && !manager.ready() && !manager.apk().exists()
                        && !partial.exists() && manager.message.contains("已升级至 1.0.3"), "target_cleanup");
                for (String key : new String[]{"metadata", "last_attempt", "pending_code", "download_sha", "partial_sha"})
                    check(!prefs.contains(key), "stale_cache");
                check(prefs.getInt("installed_code", 0) == 3, "target_code");
                if ("restart".equals(phase)) check("final".equals(prefs.getString("ct66_last", "")), "relaunch");
            } else throw new AssertionError("unknown_phase");
        } finally {
            manager.worker.shutdownNow();
        }
    }

    private void verified(UpdateManager manager) throws Exception {
        check(manager.ready() && UpdateManager.sha(manager.verifiedDownload(manager.available))
                .equals(UpdateManager.sha(target)), "verified_download");
    }

    private static void idle(UpdateManager manager) throws Exception {
        manager.worker.submit(() -> {}).get(30, TimeUnit.SECONDS);
        check(!manager.busy, "worker");
    }

    // Supply only a base context. Do not start the catalog, background sync or real account UI.
    private MainActivity receiver() throws Exception {
        FutureTask<MainActivity> create = new FutureTask<>(() -> {
            MainActivity host = new MainActivity();
            host.attachBaseContext(app);
            host.formFactor = MOBILE ? TvLayoutPolicy.FORM_PHONE : TvLayoutPolicy.FORM_TV;
            return host;
        });
        runOnMainSync(create);
        return create.get();
    }

    private void checkReturned(UpdateManager manager) throws Exception {
        check(!prefs.contains("pending_code") && UpdateManager.installedCode(app) == 2,
                "result_did_not_clear_pending");
        boolean blocked = !MOBILE && !UpdateScreen.canRequestPackageInstallsCompat(app);
        check(manager.message.contains(blocked ? "系统未完成安装" : "原版本继续保留"), "result_message");
        verified(manager);
    }

    // Test the real provider and the system UI separately from the update screen's permission gate.
    // Cancel only this activity's own request. No taps, global Back, grants or settings changes.
    public static final class Handoff extends Activity {
        final CountDownLatch returned = new CountDownLatch(1);
        MainActivity receiver;
        volatile int result = Integer.MIN_VALUE;
        @Override protected void onActivityResult(int request, int code, Intent data) {
            if (request == UpdateScreen.INSTALL) {
                receiver.onActivityResult(request, code, data);
                result = code;
                returned.countDown();
            }
        }
    }

    private String observation = "no_window";

    private AccessibilityNodeInfo installerWindow(UiAutomation ui) {
        if (MOBILE) return ui.getRootInActiveWindow();
        // On TV the accessibility-active root can stay on the calling activity
        // while input focus has already moved to the installer dialog.
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.isFocused() && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION)
                return window.getRoot();
        }
        return null;
    }

    private boolean cancelInstaller(UiAutomation ui, Handoff activity, String handler) {
        AccessibilityNodeInfo root = installerWindow(ui);
        if (root == null) return false;
        if (!handler.contentEquals(String.valueOf(root.getPackageName()))) {
            observation = "other_window";
            return false;
        }
        observation = "system_dialog";
        // The installer must be on top of our own task, or identify our fixture by its label.
        boolean own = !root.findAccessibilityNodeInfosByText("CT66").isEmpty();
        ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        for (ActivityManager.AppTask task : am.getAppTasks()) {
            ActivityManager.RecentTaskInfo info = task.getTaskInfo();
            if (info.id == activity.getTaskId() && info.topActivity != null
                    && handler.equals(info.topActivity.getPackageName())) own = true;
        }
        if (!own) return false;
        observation = "our_dialog";
        for (String negative : new String[]{"取消", "Cancel"}) {
            for (AccessibilityNodeInfo button : root.findAccessibilityNodeInfosByText(negative)) {
                if (negative.equalsIgnoreCase(String.valueOf(button.getText()))
                        && handler.contentEquals(String.valueOf(button.getPackageName()))
                        && button.isEnabled() && button.isVisibleToUser() && button.isClickable()) {
                    observation = "negative_button";
                    return button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                }
            }
        }
        return false;
    }

    private void handoff(UpdateManager manager) throws Exception {
        Intent intent = UpdateScreen.viewInstallIntent();
        ResolveInfo handler = app.getPackageManager().resolveActivity(intent, 0);
        if (handler == null || !"com.android.packageinstaller".equals(handler.activityInfo.packageName)
                || (handler.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
            installer = "unavailable";
            return;
        }
        boolean allowed = UpdateScreen.canRequestPackageInstallsCompat(app);
        intent.setPackage(handler.activityInfo.packageName);
        Handoff activity = (Handoff) startActivitySync(new Intent(app, Handoff.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            activity.receiver = receiver();
            UiAutomation ui = android.os.Build.VERSION.SDK_INT >= 24
                    ? getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) : getUiAutomation();
            if (!MOBILE) {
                AccessibilityServiceInfo info = ui.getServiceInfo();
                check(info != null, "missing_window_service");
                info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                ui.setServiceInfo(info);
            }
            waitForIdleSync();
            runOnMainSync(() -> activity.startActivityForResult(intent, UpdateScreen.INSTALL));
            boolean clicked = false;
            for (int i = 0; i < 40 && !activity.returned.await(250, TimeUnit.MILLISECONDS); i++) {
                if (cancelInstaller(ui, activity, handler.activityInfo.packageName)) {
                    clicked = true;
                    break;
                }
            }
            boolean returned = activity.returned.await(3, TimeUnit.SECONDS);
            check(activity.result != Activity.RESULT_OK, "unexpected_success");
            if (returned) checkReturned(manager);
            installer = (allowed ? "allowed_" : "restricted_")
                    + (!returned ? "timeout_" + observation : !clicked ? "returned"
                        : activity.result == Activity.RESULT_CANCELED ? "cancelled" : "negative");
        } finally {
            runOnMainSync(activity::finishAndRemoveTask);
        }
    }

    /** Single-use loopback sockets. Only the fixture's in-process connector knows their ports. */
    private final class Loopback implements UpdateManager.Connector {
        final List<Long> offsets = new ArrayList<>();
        volatile boolean ranged;

        @Override public HttpURLConnection open(String address, long offset) throws Exception {
            boolean index = UpdatePolicy.feeds("preview", MOBILE)[0].equals(address);
            check(index || URL_APK.equals(address), "unexpected_source");
            boolean cut = "seed".equals(phase);
            if (!index) {
                offsets.add(offset);
                if (cut && offset > 0) throw new IOException("offline");
            }
            byte[] metadata = index ? feed(target, 3).toString().getBytes("UTF-8") : null;
            InetAddress host = InetAddress.getByName("127.0.0.1");
            ServerSocket listener = new ServerSocket(0, 1, host);
            listener.setSoTimeout(10000);
            URL url = new URL("http", host.getHostAddress(), listener.getLocalPort(), "/fixture");
            Thread server = new Thread(() -> {
                try (ServerSocket local = listener; Socket socket = local.accept()) {
                    socket.setSoTimeout(10000);
                    BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), "US-ASCII"));
                    boolean range = false;
                    for (String line; (line = in.readLine()) != null && !line.isEmpty();)
                        if (line.equalsIgnoreCase("Range: bytes=" + offset + "-")) range = true;
                    if (range != (offset > 0)) return;
                    ranged = range;
                    long size = index ? metadata.length : target.length();
                    String headers = range ? "206 Partial Content\r\nContent-Range: bytes " + offset
                            + "-" + (size - 1) + "/" + size : "200 OK";
                    OutputStream out = socket.getOutputStream();
                    out.write(("HTTP/1.1 " + headers + "\r\nConnection: close\r\nContent-Length: "
                            + (size - offset) + "\r\n\r\n").getBytes("US-ASCII"));
                    if (index) out.write(metadata);
                    else try (RandomAccessFile source = new RandomAccessFile(target, "r")) {
                        source.seek(offset);
                        byte[] buffer = new byte[32768];
                        long end = cut ? CUT : size;
                        while (source.getFilePointer() < end) {
                            int n = source.read(buffer, 0, (int) Math.min(buffer.length, end - source.getFilePointer()));
                            if (n <= 0) throw new EOFException();
                            out.write(buffer, 0, n);
                        }
                    }
                    out.flush();
                } catch (IOException ignored) {
                    // The client validates the exact number of bytes, offset and final digest.
                }
            }, "ct66-loopback");
            server.setDaemon(true);
            server.start();
            HttpURLConnection response = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
            response.setInstanceFollowRedirects(false);
            response.setConnectTimeout(10000);
            response.setReadTimeout(10000);
            if (offset > 0) response.setRequestProperty("Range", "bytes=" + offset + "-");
            return response;
        }
    }
}
