package com.cloud.movie;

import android.content.SharedPreferences;
import android.view.Gravity;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** LAN pairing, remote control and page sending. LAN credentials are independent of the website account. */
final class MobileTvRemote {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final String PREFS = "cloudtv_mobile_lan_remote", KEY = "sealed_devices";

    private MobileTvRemote() {}

    private interface Work {
        void run() throws Exception;
    }

    private static void run(MainActivity a, Work work) {
        IO.execute(
                () -> {
                    try {
                        work.run();
                    } catch (Exception e) {
                        message(a, e.getMessage() == null ? "无法连接电视" : e.getMessage());
                    }
                });
    }

    private static void message(MainActivity a, String text) {
        a.runOnUiThread(
                () -> {
                    if (!a.isFinishing() && !a.isDestroyed()) a.toast(text);
                });
    }

    private static boolean usable(MainActivity a) {
        return !a.isFinishing() && !a.isDestroyed() && !a.privateMode;
    }

    private static SharedPreferences prefs(MainActivity a) {
        return a.getSharedPreferences(PREFS, 0);
    }

    private static List<MobileMarcoClient.Device> devices(MainActivity a) {
        ArrayList<MobileMarcoClient.Device> result = new ArrayList<>();
        String sealed = prefs(a).getString(KEY, "");
        if (sealed.isEmpty()) return result;
        try {
            JSONArray rows = new JSONArray(SecureStorage.decrypt(sealed));
            for (int i = 0; i < rows.length(); i++) {
                JSONObject j = rows.getJSONObject(i);
                result.add(
                        new MobileMarcoClient.Device(
                                j.getString("id"),
                                j.getString("host"),
                                j.getInt("port"),
                                j.getString("fp"),
                                j.getString("clientId"),
                                j.getString("credential"),
                                j.optString("label", "电视")));
            }
        } catch (Exception ignored) {
            /* Key unavailable. Pair again to restore access. */
        }
        return result;
    }

    private static void save(MainActivity a, List<MobileMarcoClient.Device> list) throws Exception {
        JSONArray rows = new JSONArray();
        for (MobileMarcoClient.Device d : list)
            rows.put(
                    new JSONObject()
                            .put("id", d.id)
                            .put("host", d.host)
                            .put("port", d.port)
                            .put("fp", d.fingerprint)
                            .put("clientId", d.clientId)
                            .put("credential", d.credential)
                            .put("label", d.label));
        String cipher = SecureStorage.encrypt(rows.toString());
        if (cipher == null
                || cipher.isEmpty()
                || !WorkerPreferences.persist(prefs(a).edit().putString(KEY, cipher)))
            throw new IllegalStateException("无法安全保存配对，请检查设备安全存储");
    }

    private static void remember(MainActivity a, MobileMarcoClient.Device d) throws Exception {
        List<MobileMarcoClient.Device> list = devices(a);
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).id.equals(d.id)) list.remove(i);
        list.add(d);
        save(a, list);
    }

    private static MobileMarcoClient.Device current(MainActivity a, MobileMarcoClient.Device d)
            throws Exception {
        for (MobileMarcoClient.Device saved : devices(a))
            if (saved.id.equals(d.id)
                    && saved.clientId.equals(d.clientId)
                    && saved.fingerprint.equals(d.fingerprint)) return saved;
        throw new IllegalStateException("电视配对已移除");
    }

    private static Map<String, Object> perform(
            MainActivity a,
            MobileMarcoClient.Device original,
            String type,
            Map<String, Object> payload)
            throws Exception {
        MobileMarcoClient.Device d = current(a, original);
        try {
            return MobileMarcoClient.command(d, type, payload);
        } catch (MobileMarcoClient.ConnectFailure lost) {
            int attempts = 0;
            for (MobileTvLanDiscovery.Endpoint ep :
                    MobileTvLanDiscovery.find(a, d.id, d.fingerprint)) {
                if (++attempts > 3) break;
                if (d.host.equals(ep.host) && d.port == ep.port) continue;
                MobileMarcoClient.Device next =
                        new MobileMarcoClient.Device(
                                d.id,
                                ep.host,
                                ep.port,
                                d.fingerprint,
                                d.clientId,
                                d.credential,
                                d.label);
                try {
                    // Verify the previously pinned certificate and the paired identity before
                    // saving the address.
                    MobileMarcoClient.command(next, "state", MobileMarcoClient.map());
                } catch (Exception untrusted) {
                    continue;
                }
                current(a, d);
                remember(a, next);
                return MobileMarcoClient.command(next, type, payload);
            }
            throw lost;
        }
    }

    static void scanPair(MainActivity a) {
        scanPair(a, null);
    }

    private static void scanPair(MainActivity a, JSONObject page) {
        if (!usable(a)) return;
        MobileQrScannerDialog.showTv(
                a,
                false,
                raw -> {
                    if (raw != null && raw.startsWith("marco-remote://pair/v1?"))
                        confirmPair(a, raw, page);
                    else a.toast("请扫描电视遥控配对码");
                });
    }

    static void scanLogin(MainActivity a) {
        if (!usable(a)) return;
        if (CloudTvSession.get(a).username().isEmpty()) {
            a.toast("请先登录网站账号");
            return;
        }
        MobileQrScannerDialog.showTv(
                a,
                true,
                raw -> {
                    if (raw != null && raw.startsWith("cloudtv://login?"))
                        MobileTvCloud.approve(a, raw);
                    else a.toast("请扫描电视登录码");
                });
    }

    private static void confirmPair(MainActivity a, String raw, JSONObject page) {
        if (!usable(a)) return;
        try {
            MobileMarcoCodec.PairingUri p = MobileMarcoCodec.parsePairingUri(raw, false);
            EditText name = new EditText(a);
            name.setSingleLine(true);
            name.setText("电视 · " + p.host);
            new MobileWebsiteDialog(a)
                    .setTitle("配对电视")
                    .setMessage("请在电视上确认此手机的遥控权限。")
                    .setView(name)
                    .setNegativeButton("取消", null)
                    .setPositiveButton(
                            "配对",
                            (dialog, which) -> {
                                String label = name.getText().toString().trim();
                                if (label.isEmpty()) label = "电视 · " + p.host;
                                final String display =
                                        label.length() > 48 ? label.substring(0, 48) : label;
                                message(a, "请在电视上确认配对");
                                run(
                                        a,
                                        () -> {
                                            MobileMarcoClient.Device d =
                                                    MobileMarcoClient.pair(raw, display);
                                            remember(a, d);
                                            message(a, "电视已配对");
                                            bindIfSignedIn(a, d, false);
                                            a.runOnUiThread(
                                                    () -> {
                                                        if (!usable(a)) return;
                                                        if (page == null) show(a);
                                                        else sendLan(a, d, page);
                                                    });
                                        });
                            })
                    .show();
        } catch (Exception invalid) {
            a.toast("电视配对码无效");
        }
    }

    private static void bindIfSignedIn(MainActivity a, MobileMarcoClient.Device d, boolean notify) {
        try {
            CloudTvSession s = CloudTvSession.get(a);
            if (s.username().isEmpty() || a.privateMode) {
                if (notify) message(a, "请先登录网站账号");
                return;
            }
            long gen = s.generation();
            String server = s.service();
            Map<String, Object> result =
                    perform(a, d, "cloud.pair", MobileMarcoClient.map("server", server));
            s.assertGeneration(gen);
            MobileTvCloud.bind(a, gen, new JSONObject(result), d.label);
            if (notify) message(a, "已关联远程推送");
        } catch (Exception failed) {
            message(a, "局域网配对仍可使用，远程关联失败，请稍后在遥控器中重试");
        }
    }

    static void show(MainActivity a) {
        if (!usable(a)) return;
        IO.execute(
                () -> {
                    List<MobileMarcoClient.Device> list = devices(a);
                    a.runOnUiThread(
                            () -> {
                                if (usable(a)) showDevices(a, list);
                            });
                });
    }

    private static void showDevices(MainActivity a, List<MobileMarcoClient.Device> list) {
        String[] names = new String[list.size() + 3];
        for (int i = 0; i < list.size(); i++) names[i] = list.get(i).label;
        names[list.size()] = "扫码配对电视";
        names[list.size() + 1] = "管理远程配对";
        names[list.size() + 2] = "扫码登录电视";
        new MobileWebsiteDialog(a)
                .setTitle("电视遥控器")
                .setItems(
                        names,
                        (dialog, i) -> {
                            if (i < list.size()) controls(a, list.get(i));
                            else if (i == list.size()) scanPair(a);
                            else if (i == list.size() + 1) MobileTvCloud.manage(a);
                            else scanLogin(a);
                        })
                .setNegativeButton("关闭", null)
                .show();
    }

    private static void command(
            MainActivity a, MobileMarcoClient.Device d, String type, Object... args) {
        Map<String, Object> payload = MobileMarcoClient.map(args);
        run(a, () -> perform(a, d, type, payload));
    }

    private static void key(
            MainActivity a,
            MobileWebsiteDialog panel,
            LinearLayout row,
            String title,
            Runnable action) {
        Button b = new Button(panel.getContext());
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(a.dp(48));
        b.setPadding(a.dp(4), a.dp(6), a.dp(4), a.dp(6));
        b.setSingleLine(false);
        b.setText(title);
        b.setOnClickListener(
                v -> {
                    if (panel.isShowing()) action.run();
                    else panel.dismiss();
                });
        row.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private static LinearLayout row(MainActivity a, LinearLayout parent) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER);
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private static void controls(MainActivity a, MobileMarcoClient.Device d) {
        MobileWebsiteDialog panel = new MobileWebsiteDialog(a);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
        LinearLayout r = row(a, box);
        key(a, panel, r, "↑", () -> command(a, d, "nav.step", "dir", "up"));
        r = row(a, box);
        key(a, panel, r, "←", () -> command(a, d, "nav.step", "dir", "left"));
        key(a, panel, r, "确认", () -> command(a, d, "nav.action", "action", "confirm"));
        key(a, panel, r, "→", () -> command(a, d, "nav.step", "dir", "right"));
        r = row(a, box);
        key(a, panel, r, "↓", () -> command(a, d, "nav.step", "dir", "down"));
        r = row(a, box);
        key(a, panel, r, "返回", () -> command(a, d, "nav.action", "action", "back"));
        key(a, panel, r, "菜单", () -> command(a, d, "nav.action", "action", "menu"));
        key(a, panel, r, "设置", () -> command(a, d, "nav.action", "action", "settings"));
        r = row(a, box);
        key(a, panel, r, "播放", () -> command(a, d, "media.command", "op", "play"));
        key(a, panel, r, "暂停", () -> command(a, d, "media.command", "op", "pause"));
        key(
                a,
                panel,
                r,
                "快退",
                () -> command(a, d, "media.command", "op", "seekDelta", "value", -10000));
        key(
                a,
                panel,
                r,
                "快进",
                () -> command(a, d, "media.command", "op", "seekDelta", "value", 10000));
        r = row(a, box);
        key(a, panel, r, "文字输入", () -> textInput(a, d));
        key(a, panel, r, "打开搜索", () -> search(a, d));
        r = row(a, box);
        key(a, panel, r, "关联远程", () -> run(a, () -> bindIfSignedIn(a, d, true)));
        key(
                a,
                panel,
                r,
                "移除本机配对",
                () ->
                        new MobileWebsiteDialog(a)
                                .setTitle("移除本机配对？")
                                .setMessage("移除后需重新扫码配对。远程配对可在管理远程配对中单独解除。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton(
                                        "移除",
                                        (x, y) ->
                                                run(
                                                        a,
                                                        () -> {
                                                            List<MobileMarcoClient.Device> list =
                                                                    devices(a);
                                                            for (int i = list.size() - 1;
                                                                    i >= 0;
                                                                    i--)
                                                                if (list.get(i).id.equals(d.id))
                                                                    list.remove(i);
                                                            save(a, list);
                                                            message(a, "已移除本机配对");
                                                        }))
                                .show());
        panel.setTitle(d.label).setView(box).setNegativeButton("关闭", null).show();
    }

    private static void textInput(MainActivity a, MobileMarcoClient.Device d) {
        EditText input = new EditText(a);
        input.setHint("输入电视当前文本框内容");
        new MobileWebsiteDialog(a)
                .setTitle("文字输入")
                .setView(input)
                .setNegativeButton("取消", null)
                .setNeutralButton(
                        "填入",
                        (x, y) ->
                                command(
                                        a,
                                        d,
                                        "text.commit",
                                        "text",
                                        input.getText().toString(),
                                        "submit",
                                        false))
                .setPositiveButton(
                        "发送并提交",
                        (x, y) ->
                                command(
                                        a,
                                        d,
                                        "text.commit",
                                        "text",
                                        input.getText().toString(),
                                        "submit",
                                        true))
                .show();
    }

    private static boolean validPage(JSONObject page) {
        if (page == null) return false;
        String kind = page.optString("kind", "");
        if ("search".equals(kind)) {
            String q = page.optString("query", "").trim();
            return !q.isEmpty() && q.length() <= 80;
        }
        if ("vod".equals(kind)) {
            String line = page.optString("lineId", ""), vod = page.optString("vodId", "");
            return !line.isEmpty()
                    && !vod.isEmpty()
                    && vod.length() <= 512
                    && page.optString("title", "").length() <= 200
                    && page.optString("groupId", "").length() <= 200
                    && page.optString("episodeId", "").length() <= 200;
        }
        return false;
    }

    private static void search(MainActivity a, MobileMarcoClient.Device d) {
        MobileWebsiteDialog dialog = new MobileWebsiteDialog(a);
        EditText input = new EditText(dialog.getContext());
        input.setSingleLine(true);
        input.setHint("输入搜索词");
        dialog.setTitle("打开电视搜索")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("打开", null)
                .show();
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                .setOnClickListener(
                        v -> {
                            if (!dialog.isShowing()) return;
                            String query = input.getText().toString().trim();
                            if (query.length() > 80) {
                                input.setError("搜索词不能超过 80 字");
                                input.requestFocus();
                                return;
                            }
                            dialog.dismiss();
                            command(
                                    a,
                                    d,
                                    "page.open",
                                    "page",
                                    MobileMarcoClient.map("kind", "search", "query", query));
                        });
    }

    private static void sendLan(MainActivity a, MobileMarcoClient.Device d, JSONObject page) {
        if (!validPage(page)) {
            a.toast("页面信息无效");
            return;
        }
        run(
                a,
                () -> {
                    Map<String, Object> body =
                            MobileMarcoCodec.decodeStrictJsonObject(
                                    page.toString().getBytes("UTF-8"));
                    perform(a, d, "page.open", MobileMarcoClient.map("page", body));
                    message(a, "已推送至电视");
                });
    }

    /** Shows locally paired TVs, including a way to pair another TV. */
    static void sendPage(MainActivity a, JSONObject page) {
        if (!usable(a)) return;
        if (!validPage(page)) {
            a.toast("页面信息无效");
            return;
        }
        IO.execute(
                () -> {
                    List<MobileMarcoClient.Device> list = devices(a);
                    a.runOnUiThread(
                            () -> {
                                if (usable(a)) showPageTargets(a, page, list);
                            });
                });
    }

    private static void showPageTargets(
            MainActivity a, JSONObject page, List<MobileMarcoClient.Device> list) {
        String[] names = new String[list.size() + 1];
        for (int i = 0; i < list.size(); i++) names[i] = list.get(i).label + " · 局域网";
        names[list.size()] = "扫码配对电视";
        new MobileWebsiteDialog(a)
                .setTitle("推送到电视")
                .setItems(
                        names,
                        (x, i) -> {
                            if (i < list.size()) sendLan(a, list.get(i), page);
                            else scanPair(a, page);
                        })
                .setNegativeButton("取消", null)
                .show();
    }
}
