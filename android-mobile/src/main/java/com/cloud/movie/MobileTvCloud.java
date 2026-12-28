package com.cloud.movie;

import android.content.SharedPreferences;
import java.io.IOException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Website actions always use the opening session. LAN pairing and credentials stay on the device. */
final class MobileTvCloud {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final String ROOT = "/api/v2/";

    private interface Network<T> {
        T run(CloudTvSession s, long generation) throws Exception;
    }

    private interface Result<T> {
        void ready(T result);
    }

    private static boolean current(MainActivity a, long generation) {
        return !a.isDestroyed()
                && !a.isFinishing()
                && !a.privateMode
                && CloudTvSession.get(a).generation() == generation;
    }

    private static <T> void job(
            MainActivity a, long gen, String error, Network<T> work, Result<T> done) {
        if (!current(a, gen)) return;
        CloudTvSession s = CloudTvSession.get(a);
        if (s.username().isEmpty()) {
            a.toast("请先登录 CloudTV 网站账号");
            return;
        }
        IO.execute(
                () -> {
                    try {
                        s.assertGeneration(gen);
                        if (a.privateMode) return;
                        T result = work.run(s, gen);
                        a.runOnUiThread(
                                () -> {
                                    if (current(a, gen)) done.ready(result);
                                });
                    } catch (Exception unavailable) {
                        a.runOnUiThread(
                                () -> {
                                    if (current(a, gen)) a.toast(error);
                                });
                    }
                });
    }

    static void approve(MainActivity a, String raw) {
        CloudTvSession s = CloudTvSession.get(a);
        long gen = s.generation();
        if (!current(a, gen)) return;
        if (s.username().isEmpty()) {
            a.toast("请先在手机或平板登录 CloudTV");
            return;
        }
        final String origin;
        try {
            origin = s.service();
        } catch (Exception signedOut) {
            a.toast("请重新登录网站账号");
            return;
        }
        boolean local = raw != null && raw.startsWith("cloudtv://login?host=");
        if (local) a.toast("正在连接电视…");
        job(
                a,
                gen,
                "网站授权失败，请检查账号和网络后刷新电视登录码",
                (session, g) -> {
                    if (!current(a, g) || !origin.equals(session.service()))
                        throw new IOException();
                    final String ticket;
                    try {
                        ticket = MobileMarcoClient.loginTicket(raw, origin);
                    } catch (MobileMarcoClient.ConnectFailure
                            | java.net.SocketTimeoutException unavailable) {
                        return "无法连接电视，请确认两端在同一局域网并刷新登录码";
                    } catch (Exception invalid) {
                        return local ? "电视登录码无效或已过期，请在电视刷新后重试" : "登录码无效，请确认电视使用同一网站";
                    }
                    // A slow TV can reply after the user has signed out and signed back in.
                    if (!current(a, g) || !origin.equals(session.service()))
                        throw new IOException();
                    session.call(
                                    g,
                                    "POST",
                                    ROOT + "auth/tv/approve",
                                    new JSONObject().put("ticket", ticket),
                                    null,
                                    null)
                            .ok();
                    return "已授权电视登录 " + session.username();
                },
                a::toast);
    }

    private static SharedPreferences names(MainActivity a) {
        return a.getSharedPreferences("cloudtv_tv_labels", 0);
    }

    // Runs on the remote's I/O queue after a pinned, authenticated LAN exchange.
    static void bind(MainActivity a, long gen, JSONObject grant, String label) throws Exception {
        CloudTvSession s = CloudTvSession.get(a);
        s.assertGeneration(gen);
        if (a.privateMode) throw new IOException();
        String tv = grant.getString("tvId"), code = grant.getString("code");
        String key = s.owner() + "." + tv;
        if (!tv.matches("[a-zA-Z0-9_-]{1,128}") || !code.matches("[a-f0-9]{64}"))
            throw new IOException();
        CloudTvSession.Reply response =
                s.call(
                        gen,
                        "POST",
                        ROOT + "lan-pairs",
                        new JSONObject().put("code", code).put("tvId", tv),
                        null,
                        null);
        response.ok();
        if (!tv.equals(response.json().getString("tvId"))) throw new IOException();
        names(a).edit().putString(key, label).apply();
    }

    static void send(MainActivity a, JSONObject page) {
        targets(a, page);
    }

    static void manage(MainActivity a) {
        targets(a, null);
    }

    private static void targets(MainActivity a, JSONObject page) {
        long gen = CloudTvSession.get(a).generation();
        boolean remove = page == null;
        job(
                a,
                gen,
                "无法获取配对电视，请检查网站连接",
                (s, g) -> {
                    String owner = s.owner();
                    CloudTvSession.Reply r = s.call(g, "GET", ROOT + "lan-pairs", null, null, null);
                    r.ok();
                    JSONArray rows = new JSONArray(r.body);
                    ArrayList<Target> result = new ArrayList<>();
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject row = rows.getJSONObject(i);
                        String tv = row.getString("tvId"), pair = row.getString("pairId");
                        if (!pair.matches("[a-zA-Z0-9_-]{1,128}")
                                || !tv.matches("[a-zA-Z0-9_-]{1,128}")) continue;
                        String key = owner + "." + tv;
                        String label =
                                names(a).getString(key, "Android TV")
                                        + " · "
                                        + tv.substring(Math.max(0, tv.length() - 6));
                        result.add(new Target(tv, pair, key, label));
                    }
                    return result;
                },
                list -> {
                    if (list.isEmpty()) {
                        a.toast("暂无远程电视，请在同一局域网内扫码配对，或在遥控器中选择「关联远程」");
                        return;
                    }
                    String[] labels = new String[list.size()];
                    for (int i = 0; i < labels.length; i++) labels[i] = list.get(i).label;
                    new MobileWebsiteDialog(a)
                            .setTitle(remove ? "管理远程配对" : "远程推送到电视")
                            .setItems(
                                    labels,
                                    (d, index) -> {
                                        if (!current(a, gen)) return;
                                        Target t = list.get(index);
                                        String detail =
                                                remove
                                                        ? "解除后不再向此电视远程推送，局域网遥控不受影响。"
                                                        : page.optString("title")
                                                                + " · "
                                                                + page.optString("episodeId")
                                                                + "\n电视启动或点击「获取推送」时收取。新推送会覆盖前一条，24 小时有效。";
                                        new MobileWebsiteDialog(a)
                                                .setTitle(t.label)
                                                .setMessage(detail)
                                                .setNegativeButton("取消", null)
                                                .setPositiveButton(
                                                        remove ? "解除远程配对" : "发送",
                                                        (q, w) -> submit(a, gen, t, page))
                                                .show();
                                    })
                            .setNegativeButton("关闭", null)
                            .show();
                });
    }

    private static void submit(MainActivity a, long gen, Target t, JSONObject page) {
        if (page == null) {
            job(
                    a,
                    gen,
                    "解除失败，请刷新配对列表后重试",
                    (s, g) -> {
                        s.call(g, "DELETE", ROOT + "pairs/" + t.pair, null, null, null).ok();
                        names(a).edit().remove(t.key).apply();
                        return true;
                    },
                    ok -> a.toast("已解除远程配对"));
            return;
        }
        job(
                a,
                gen,
                "远程推送未确认，请检查网站连接和配对状态",
                (s, g) -> {
                    JSONObject body =
                            new JSONObject()
                                    .put("messageId", UUID.randomUUID().toString())
                                    .put("targetDeviceId", t.tv)
                                    .put("page", page);
                    CloudTvSession.Reply reply =
                            s.call(g, "POST", ROOT + "pushes", body, null, null);
                    reply.ok();
                    return reply.json().getString("status");
                },
                status -> a.toast("已发送到服务器，等待电视收取"));
    }

    private static final class Target {
        final String tv, pair, key, label;

        Target(String tv, String pair, String key, String label) {
            this.tv = tv;
            this.pair = pair;
            this.key = key;
            this.label = label;
        }
    }
}
