package com.cloud.movie.tv;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Binds an explicitly paired LAN client to the current TV account without sharing credentials. */
final class CloudTvLanBridge {
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static final Object flushLock = new Object();
    // Accessed under the short UI revocation lock, never held across network or disk I/O.
    private static long revocation;

    private static SharedPreferences prefs(MainActivity a) {
        return a.getSharedPreferences("cloudtv_tv_lan_links", 0);
    }

    private static boolean clientId(String id) {
        return MarcoRemoteCodec.isValidUuid(id);
    }

    static JSONObject issue(MainActivity a, String client, String requestedServer)
            throws Exception {
        WorkerPreferences.requireWorker();
        if (!clientId(client) || a.privateMode || !a.foreground)
            throw new IllegalArgumentException();
        CloudTvTvStation s = CloudTvTvStation.of(a);
        long gen = s.generation();
        String origin = CloudTvTvStation.checkedOrigin(requestedServer);
        if (!origin.equals(s.service())) throw new IllegalArgumentException();
        final long before;
        synchronized (CloudTvLanBridge.class) {
            before = revocation;
        }
        synchronized (flushLock) {
            if (!flush(a, gen)) throw new IllegalStateException();
            String suffix = s.accountScope() + "." + client, link = "link." + suffix;
            JSONObject reply =
                    s.api(
                                    gen,
                                    "lan-pair-tickets",
                                    "POST",
                                    new JSONObject().put("clientId", client),
                                    null)
                            .object();
            s.assertGeneration(gen);
            long expires = reply.getLong("expiresAt");
            SharedPreferences p = prefs(a);
            boolean previous = p.getBoolean(link, false), issued = false;
            try {
                if (!WorkerPreferences.persist(p.edit().putBoolean(link, true)))
                    throw new java.io.IOException("无法保存配对信息");
                s.assertGeneration(gen);
                synchronized (CloudTvLanBridge.class) {
                    if (before != revocation
                            || !p.getBoolean(link, false)
                            || !a.foreground
                            || a.privateMode
                            || System.currentTimeMillis() >= expires)
                        throw new java.io.IOException("配对已撤销或过期");
                    JSONObject ticket =
                            new JSONObject()
                                    .put("code", reply.getString("code"))
                                    .put("expiresAt", expires)
                                    .put("tvId", reply.getString("tvId"));
                    issued = true;
                    return ticket;
                }
            } finally {
                // Even a failed commit may have updated memory. Preserve an older
                // successful link unless its owner revoked it while we were writing.
                if (!issued)
                    synchronized (CloudTvLanBridge.class) {
                        if (!previous || p.getBoolean("revoke." + suffix, false))
                            p.edit().remove(link).apply();
                    }
            }
        }
    }

    /** Local revocation is immediate. Offline cloud revocation is retained for the same account. */
    static void revoke(MainActivity a, String client) {
        if (!clientId(client)) return;
        boolean queued = false;
        synchronized (CloudTvLanBridge.class) {
            revocation++;
            SharedPreferences p = prefs(a);
            SharedPreferences.Editor edit = p.edit();
            for (String key : p.getAll().keySet())
                if (key.startsWith("link.") && key.endsWith("." + client)) {
                    String scope = key.substring(5, key.length() - client.length() - 1);
                    edit.remove(key).putBoolean("revoke." + scope + "." + client, true);
                    queued = true;
                }
            if (queued) edit.apply();
        }
        if (queued) {
            CloudTvTvReceiver.cancelForPairRevocation(a);
            a.runOnUiThread(() -> a.toast("旧配对已失效，联网后将解除对应云授权"));
            retry(a);
        }
    }

    static boolean hasPending(MainActivity a, long gen) throws Exception {
        CloudTvTvStation s = CloudTvTvStation.of(a);
        s.assertGeneration(gen);
        String prefix = "revoke." + s.accountScope() + ".";
        for (String key : prefs(a).getAll().keySet()) if (key.startsWith(prefix)) return true;
        return false;
    }

    static boolean flush(MainActivity a, long gen) throws Exception {
        WorkerPreferences.requireWorker();
        synchronized (flushLock) {
            CloudTvTvStation s = CloudTvTvStation.of(a);
            s.assertGeneration(gen);
            String prefix = "revoke." + s.accountScope() + ".";
            ArrayList<String> pending = new ArrayList<>();
            for (String key : prefs(a).getAll().keySet())
                if (key.startsWith(prefix)) pending.add(key);
            if (pending.isEmpty()) return true;
            // A UI revocation updates memory immediately. Finish its disk write
            // before contacting the server or accepting a new push.
            if (!WorkerPreferences.persist(prefs(a).edit()))
                throw new java.io.IOException("无法保存配对状态");
            for (String key : pending) {
                String client = key.substring(prefix.length());
                if (!clientId(client)) continue;
                s.api(gen, "lan-pairs/" + client, "DELETE", null, null).ok();
                s.assertGeneration(gen);
                synchronized (CloudTvLanBridge.class) {
                    prefs(a).edit().remove(key).apply();
                }
            }
            return !hasPending(a, gen);
        }
    }

    static void retry(MainActivity a) {
        io.execute(
                () -> {
                    try {
                        CloudTvTvStation s = CloudTvTvStation.of(a);
                        flush(a, s.generation());
                    } catch (Exception offlineOrSignedOut) {
                        /* retry after an account connection */
                    }
                });
    }

    private static synchronized long revision() {
        return revocation;
    }

    static String phoneLabel(MainActivity a, TvPairNotes notes, String scope, String id) {
        // A remote-only record is never matched by name or by its visible suffix.
        if (notes != null
                && notes.owns(scope)
                && prefs(a).getBoolean("link." + scope + "." + id, false)) {
            MarcoRemoteServer.PairedClient c = notes.find(id);
            if (c != null) return notes.label(c);
        }
        return "手机 · " + TvPairNotes.tail(id);
    }

    static void show(MainActivity a) {
        CloudTvTvStation s = CloudTvTvStation.of(a);
        long gen = s.generation();
        io.execute(
                () -> {
                    try {
                        if (!flush(a, gen)) throw new IllegalStateException();
                        String scope = s.accountScope();
                        long before = revision();
                        JSONArray rows = s.api(gen, "lan-pairs", "GET", null, null).array();
                        a.runOnUiThread(
                                () -> {
                                    if (a.isDestroyed()
                                            || a.isFinishing()
                                            || a.privateMode
                                            || gen != s.generation()) return;
                                    if (before != revision()) {
                                        a.toast("配对已变更，请重新打开");
                                        return;
                                    }
                                    TvPairNotes notes =
                                            a.marcoRemote == null
                                                    ? null
                                                    : a.marcoRemote.pairNotes();
                                    ArrayList<String> ids = new ArrayList<>(),
                                            labels = new ArrayList<>();
                                    for (int i = 0; i < rows.length(); i++) {
                                        JSONObject row = rows.optJSONObject(i);
                                        String id = row == null ? "" : row.optString("clientId");
                                        if (!clientId(id)) continue;
                                        ids.add(id);
                                        labels.add(phoneLabel(a, notes, scope, id));
                                    }
                                    if (ids.isEmpty()) {
                                        a.toast("暂无云配对设备");
                                        return;
                                    }
                                    new TvWebsiteDialog(a)
                                            .setTitle("云配对设备")
                                            .setItems(
                                                    labels.toArray(new String[0]),
                                                    (d, i) -> {
                                                        String id = ids.get(i);
                                                        if (gen != s.generation() || a.privateMode)
                                                            return;
                                                        if (before != revision()) {
                                                            a.toast("配对已变更，请重新打开");
                                                            return;
                                                        }
                                                        new TvWebsiteDialog(a)
                                                                .setTitle("解除云配对")
                                                                .setMessage(
                                                                        "解除「"
                                                                                + labels.get(i)
                                                                                + "」的云配对？解除后不能远程推送，局域网遥控和本机备注保留。")
                                                                .setNegativeButton("取消", null)
                                                                .setPositiveButton(
                                                                        "解除",
                                                                        (q, j) ->
                                                                                io.execute(
                                                                                        () -> {
                                                                                            try {
                                                                                                synchronized (
                                                                                                        flushLock) {
                                                                                                    if (before
                                                                                                            != revision()) {
                                                                                                        feedback(
                                                                                                                a,
                                                                                                                s,
                                                                                                                gen,
                                                                                                                "配对已变更，请重新打开");
                                                                                                        return;
                                                                                                    }
                                                                                                    s.api(
                                                                                                                    gen,
                                                                                                                    "lan-pairs/"
                                                                                                                            + id,
                                                                                                                    "DELETE",
                                                                                                                    null,
                                                                                                                    null)
                                                                                                            .ok();
                                                                                                    s
                                                                                                            .assertGeneration(
                                                                                                                    gen);
                                                                                                    synchronized (
                                                                                                            CloudTvLanBridge
                                                                                                                    .class) {
                                                                                                        revocation++;
                                                                                                        prefs(
                                                                                                                        a)
                                                                                                                .edit()
                                                                                                                .remove(
                                                                                                                        "link."
                                                                                                                                + scope
                                                                                                                                + "."
                                                                                                                                + id)
                                                                                                                .apply();
                                                                                                    }
                                                                                                }
                                                                                                feedback(
                                                                                                        a,
                                                                                                        s,
                                                                                                        gen,
                                                                                                        "已解除云配对");
                                                                                            } catch (
                                                                                                    Exception
                                                                                                            failed) {
                                                                                                feedback(
                                                                                                        a,
                                                                                                        s,
                                                                                                        gen,
                                                                                                        "解除失败，请联网后重试");
                                                                                            }
                                                                                        }))
                                                                .show();
                                                    })
                                            .show();
                                });
                    } catch (Exception failed) {
                        feedback(a, s, gen, "无法获取云配对设备");
                    }
                });
    }

    private static void feedback(MainActivity a, CloudTvTvStation s, long gen, String text) {
        a.runOnUiThread(
                () -> {
                    if (!a.isDestroyed()
                            && !a.isFinishing()
                            && !a.privateMode
                            && gen == s.generation()) a.toast(text);
                });
    }
}
