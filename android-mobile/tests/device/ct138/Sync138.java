// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.res.AssetManager;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.UUID;
import org.json.JSONObject;

/** Self-instrumentation. Only the worker thread opens this package's own synthetic data. */
public final class Sync138 extends Instrumentation {
    private static final String PACKAGE = "local.ct138.mobile";
    private String phase, run, stage = "start";
    private Sampler sampler;
    private long openUs;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        phase = args == null ? "run" : args.getString("phase", "run");
        run = args == null ? null : args.getString("run");
        start();
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private void log(String text) {
        Bundle packet = new Bundle();
        packet.putString("stream", "SYNC138 " + text + "\n");
        sendStatus(1, packet);
    }

    private static long now() { return SystemClock.elapsedRealtimeNanos(); }
    private static long micros(long since) { return (now() - since) / 1000L; }

    // Sample file lengths together. Individual file highs are not additive.
    private static final class Sampler extends Thread {
        final String[] names = {"db", "wal", "shm", "journal", "xml", "backup"};
        final File[] files;
        final long[] maxima = new long[names.length], last = new long[names.length];
        volatile boolean done;
        long samples, maxTotal, maxDbGroup, lastNs, maxGapNs;

        Sampler(File db, File prefs) {
            super("ct138-file-lengths");
            files = new File[]{db, new File(db + "-wal"), new File(db + "-shm"),
                    new File(db + "-journal"), prefs, new File(prefs + ".bak")};
        }

        synchronized void sample() {
            long stamp = now();
            if (lastNs != 0) maxGapNs = Math.max(maxGapNs, stamp - lastNs);
            lastNs = stamp;
            samples++;
            long total = 0;
            for (int i = 0; i < files.length; i++) {
                last[i] = files[i].length();
                maxima[i] = Math.max(maxima[i], last[i]);
                total += last[i];
                if (i == 3) maxDbGroup = Math.max(maxDbGroup, total);
            }
            maxTotal = Math.max(maxTotal, total);
        }

        private JSONObject lengths(long[] values) throws Exception {
            JSONObject out = new JSONObject();
            for (int i = 0; i < names.length; i++) out.put(names[i], values[i]);
            return out;
        }

        synchronized JSONObject checkpoint() throws Exception {
            sample();
            return lengths(last);
        }

        @Override public void run() {
            while (!done) {
                sample();
                SystemClock.sleep(5);
            }
        }

        JSONObject finishSampling() throws Exception {
            done = true;
            join();
            sample();
            return new JSONObject().put("samples", samples).put("maxGapUs", maxGapNs / 1000)
                    .put("maxByFile", lengths(maxima)).put("dbGroupPeak", maxDbGroup)
                    .put("combinedPeak", maxTotal).put("closed", lengths(last));
        }
    }

    private static byte[] digest(ViewingLibrary v) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(v.historyText().getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        return md.digest(v.favoriteText().getBytes(StandardCharsets.UTF_8));
    }

    private void step(ViewingLibrary v, String name) throws Exception {
        stage = name + "-merge";
        boolean full = name.equals("snapshot"), retry = name.equals("replay");
        long before = v.counters()[0];
        long start = now();
        v.merge(full);
        long mergeUs = micros(start);
        long[] writes = v.counters();
        // The fixture has distinct page keys. Each contributes one TEMP insertion.
        long mainChanges = writes[0] - before - (full ? 90000 : 2);
        stage = name + "-project";
        start = now();
        v.renderCards();
        long projectUs = micros(start);
        stage = name + "-validate";
        JSONObject sizes = sampler.checkpoint();
        JSONObject result = v.validate(full)
                .put("phase", name).put("mergeUs", mergeUs).put("projectUs", projectUs)
                .put("mainChanges", mainChanges).put("lastInsert", writes[1])
                .put("files", sizes).put("storage", v.storage());
        log("STEP " + result);
        require(mainChanges == (full ? 90000 : retry ? 0 : 2)
                && writes[1] == (full ? 90000 : retry ? 0 : 1), "SQLite mutation counts");
    }

    private void series(ViewingLibrary v, File marker) throws Exception {
        stage = "asset";
        try (BufferedReader source = new BufferedReader(new InputStreamReader(
                getContext().getAssets().open("snapshot.ndjson", AssetManager.ACCESS_STREAMING),
                StandardCharsets.UTF_8))) {
            v.snapshotInput = source;
            step(v, "snapshot");
            require(v.pagesRead == 900 && source.readLine() == null, "900 snapshot pages");
        } finally {
            v.snapshotInput = null;
        }
        step(v, "delta");
        byte[] expected = digest(v);
        stage = "restore-cursor";
        v.restoreOldCursor();
        step(v, "replay");
        require(v.pulls == 2 && Arrays.equals(expected, digest(v)), "replayed projection changed");
        stage = "seal";
        try (FileOutputStream file = new FileOutputStream(marker);
             DataOutputStream saved = new DataOutputStream(file)) {
            saved.writeInt(Process.myPid());
            saved.write(expected);
            saved.flush();
            file.getFD().sync();
        }
    }

    private void cold(ViewingLibrary v, byte[] expected) throws Exception {
        stage = "cold-durable";
        long start = now();
        JSONObject persisted = v.validate(false);
        require(Arrays.equals(expected, digest(v)), "durable projection changed");
        long checkUs = micros(start);
        stage = "cold-project";
        start = now();
        v.renderCards();
        long projectUs = micros(start);
        v.validate(false);
        require(Arrays.equals(expected, digest(v)) && v.pagesRead == 0 && v.pulls == 0,
                "cold reprojection changed");
        log("STEP " + persisted.put("phase", "cold").put("verifyUs", checkUs)
                .put("projectUs", projectUs).put("files", sampler.checkpoint())
                .put("storage", v.storage()).put("matchesBeforeAndAfter", true));
    }

    private void execute() throws Exception {
        Context app = getTargetContext();
        require(PACKAGE.equals(app.getPackageName()) && PACKAGE.equals(getContext().getPackageName()),
                "self instrumentation only");
        boolean cold = "cold".equals(phase);
        require(cold || ("run".equals(phase) && run == null), "invalid phase");
        if (!cold) run = UUID.randomUUID().toString().replace("-", "");
        require(run != null && run.matches("[0-9a-f]{32}"), "run id");
        File root = app.getNoBackupFilesDir();
        File dir = new File(root, "ct138_" + run);
        File db = new File(dir, "library-" + run + run + ".db");
        File xml = new File(app.getApplicationInfo().dataDir, "shared_prefs/" + dir.getName() + ".xml");
        File marker = new File(dir, "complete.bin");
        byte[] expected = new byte[32];
        if (cold) {
            stage = "cold-marker";
            require(dir.isDirectory() && marker.isFile() && db.isFile() && xml.isFile(), "run not sealed");
            try (DataInputStream input = new DataInputStream(new FileInputStream(marker))) {
                require(input.readInt() != Process.myPid(), "same process");
                input.readFully(expected);
                require(input.read() == -1, "unexpected marker");
            }
        } else {
            require(dir.mkdir() && !xml.exists() && !new File(xml + ".bak").exists(), "fresh sandbox");
        }
        log("START phase=" + phase + " run=" + run + " pid=" + Process.myPid()
                + " api=" + android.os.Build.VERSION.SDK_INT + " heapLimit=" + Runtime.getRuntime().maxMemory());
        stage = "open";
        sampler = new Sampler(db, xml);
        sampler.start();
        try {
            long start = now();
            try (ViewingLibrary v = ViewingLibrary.connect(app, dir, run, cold)) {
                openUs = micros(start);
                require(db.isFile(), "unexpected db path");
                log("OPEN us=" + openUs);
                if (cold) cold(v, expected);
                else series(v, marker);
            }
        } finally {
            log("STORAGE " + sampler.finishSampling());
        }
        require(db.length() > 0 && xml.length() > 0, "missing durable files");
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        boolean ok = false;
        try {
            execute();
            ok = true;
            result.putString("stream", "SYNC138 COMPLETE phase=" + phase + " run=" + run + "\n");
        } catch (Throwable failure) {
            while (failure.getCause() != null && failure.getCause() != failure) failure = failure.getCause();
            String where = "";
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (frame.getClassName().startsWith("com.cloud.movie.")) {
                    where = frame.getMethodName() + "#" + frame.getLineNumber();
                    break;
                }
            }
            String reason = failure instanceof AssertionError ? " " + failure.getMessage() : "";
            result.putString("stream", "SYNC138 FAIL stage=" + stage + " " + where + " "
                    + failure.getClass().getSimpleName() + reason + "\n");
        }
        finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
}
