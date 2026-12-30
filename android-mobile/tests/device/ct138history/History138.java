// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Process;
import java.io.File;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Two separate am instrument invocations. The probe never edits or flushes preferences itself. */
public final class History138 extends Instrumentation {
    private static final String TARGET = "local.ct139.mobile", PROBE = "local.ct138history.probe";
    private static final int SAMPLE = 19037, SEEK = 60037, LAST = SEEK + 1500, DURATION = 300000;
    private String run, phase, receipt, stage = "arguments";

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args != null) {
            run = args.getString("run");
            phase = args.getString("phase");
            receipt = args.getString("receipt");
        }
        start();
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static Bundle result(String line) {
        Bundle out = new Bundle();
        out.putString("stream", "HISTORY138 " + line + "\n");
        return out;
    }

    private static boolean absent(File file) {
        return !file.exists() && !new File(file + ".bak").exists();
    }

    private int check(MainActivity a, SharedPreferences raw, String site, String id,
                      int position, long stamp) throws Exception {
        require(raw.getAll().size() == 2 && !raw.getBoolean(WatchHistory.CORRUPTED_PREF, true),
                "unexpected preferences");
        JSONArray rows = new JSONArray(raw.getString(Prefs.WATCH_HISTORY, "[]"));
        require(rows.length() == 1, "card count");
        JSONObject row = rows.getJSONObject(0);
        require(site.equals(row.getString("site")) && id.equals(row.getString("id")), "wrong run or writer");
        require(position == row.getLong("position"), "readMs=" + row.getLong("position"));
        require(stamp == row.getLong("updated"), "wrong timestamp");
        List<WatchHistory.Entry> visible = a.watchHistory();
        require(visible.size() == 1, "scoped count");
        WatchHistory.Entry e = visible.get(0);
        require(site.equals(e.site) && id.equals(e.id) && e.updated == stamp
                && "route-1".equals(e.lineId) && "E04".equals(e.episode) && e.index == 3
                && e.cloudMedia.isEmpty() && e.cloudMapping.isEmpty(), "scoped identity");
        require(e.position == position && e.resume() == position && e.duration == DURATION, "resume");
        return e.resume();
    }

    private void execute() throws Exception {
        Context target = getTargetContext();
        require(PROBE.equals(getContext().getPackageName()) && TARGET.equals(target.getPackageName())
                && TARGET.equals(Application.getProcessName())
                && Process.myUid() == target.getApplicationInfo().uid, "isolated target only");
        boolean write = "write".equals(phase);
        require(run != null && run.matches("[0-9a-f]{32}"), "run");
        int pid = Process.myPid();
        long start = Process.getStartElapsedRealtime(), stamp;
        if (write) {
            require(receipt == null, "unexpected receipt");
            stamp = System.currentTimeMillis();
            receipt = run + "-" + pid + "-" + start + "-" + stamp;
        } else {
            require("resume".equals(phase) && receipt != null
                    && receipt.matches(run + "-[1-9][0-9]{0,8}-[1-9][0-9]{0,14}-[1-9][0-9]{12}"), "receipt");
            String[] parts = receipt.split("-");
            require(Integer.parseInt(parts[1]) != pid && Long.parseLong(parts[2]) < start, "same or older process");
            stamp = Long.parseLong(parts[3]);
        }

        stage = "sandbox";
        File dir = new File(target.getDataDir(), "shared_prefs");
        String file = Prefs.FILE + "_ct138_" + run;
        File xml = new File(dir, file + ".xml");
        require(absent(new File(dir, Prefs.FILE + ".xml"))
                && absent(new File(dir, "cloudtv_mobile_session.xml")), "nonempty target");
        if (write) require(absent(xml), "reused run");
        // Capture both files before Android gets a chance to recover an interrupted write.
        long bytes = xml.isFile() ? xml.length() : -1;
        boolean backup = new File(xml + ".bak").exists();
        SharedPreferences raw = target.getSharedPreferences(file, Context.MODE_PRIVATE);
        if (write) {
            require(raw.getAll().isEmpty(), "nonempty test file");
        } else if (bytes <= 0 || backup) {
            JSONArray rows = new JSONArray(raw.getString(Prefs.WATCH_HISTORY, "[]"));
            JSONObject row = rows.optJSONObject(0);
            long recovered = row != null && ("fixture-" + run).equals(row.optString("site"))
                    && ("vod-" + receipt).equals(row.optString("id")) ? row.optLong("position", -1) : -1;
            throw new AssertionError("incomplete file bytes=" + bytes + " backup=" + backup + " readMs=" + recovered);
        }

        stage = "activity";
        // Initialize the signed-out owner from the verified empty target. Construct the real
        // Activity on its looper without launching onboarding, sources or player services.
        CloudTvSession.get(target);
        FutureTask<MainActivity> create = new FutureTask<>(MainActivity::new);
        runOnMainSync(create);
        MainActivity a = create.get();
        a.prefs = MobileScopedLibrary.wrap(a, raw);
        String site = "fixture-" + run, id = "vod-" + receipt;
        String tag = " receipt=" + receipt + " pid=" + pid + " start=" + start;
        if (!write) {
            stage = "disk";
            int resumed = check(a, raw, site, id, LAST, stamp);
            finish(Activity.RESULT_OK, result("RESUME" + tag + " index=3 resumeMs=" + resumed));
            return;
        }

        WatchHistory.Persistence store = a.historyPersistence();
        WatchHistory.Entry e = WatchHistory.buildPlaybackEntry(site, id, "CT138", "", "route",
                "route-1", "", "E04", "", 3, SAMPLE, DURATION, stamp - 2, null);
        stage = "sample";
        WatchHistory.enqueueUpsert(store, e, false).get(15, TimeUnit.SECONDS);
        check(a, raw, site, id, SAMPLE, e.updated);
        stage = "seek";
        e.position = SEEK;
        e.updated = stamp - 1;
        WatchHistory.enqueueUpsert(store, e, true).get(15, TimeUnit.SECONDS);
        check(a, raw, site, id, SEEK, e.updated);

        stage = "exit";
        e.position = LAST;
        e.updated = stamp;
        Bundle done = result("WRITE" + tag + " sampleMs=" + SAMPLE + " seekMs=" + SEEK + " expectedMs=" + LAST);
        // Terminate this isolated writer immediately after delivering the result. Normally
        // Android terminates it as part of finish(); do not rely on a subsequent am command.
        // No XML read, additional preference edit, status IPC, queue barrier or grace period.
        WatchHistory.enqueueUpsert(store, e, true).get(15, TimeUnit.SECONDS);
        finish(Activity.RESULT_OK, done);
        Process.killProcess(pid);
    }

    @Override public void onStart() {
        try {
            execute();
        } catch (Throwable t) {
            while (t.getCause() != null && t.getCause() != t) t = t.getCause();
            String reason = t instanceof AssertionError ? " " + t.getMessage() : "";
            finish(Activity.RESULT_CANCELED, result("FAIL stage=" + stage + " " + t.getClass().getSimpleName() + reason));
        }
    }
}
