package com.pilipala.marcomovie;

import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.Button;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** TV-only destructive actions. The source list stays open behind the confirmation. */
final class TvLiveSourceManager {
    private TvLiveSourceManager() {}

    static void showSubscriptions(MainActivity a, Runnable onChanged) {
        List<LiveCatalog.Source> sources = LiveController.subscriptionFeeds(a);
        if (sources.isEmpty()) {
            a.toast("当前订阅没有自带直播源");
            return;
        }
        Set<String> original =
                new LinkedHashSet<>(
                        a.prefs.getStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, Collections.emptySet()));
        Set<String> draft = new LinkedHashSet<>(original);
        Set<String> listed = new LinkedHashSet<>();
        LinearLayout rows = a.vertical();
        for (LiveCatalog.Source feed : sources) {
            String id = LiveController.liveFeedId(feed);
            if (!listed.add(id)) continue;
            String label =
                    TvLiveGuideLayout.safeName(feed.owner, "当前订阅")
                            + "  ·  "
                            + TvLiveGuideLayout.safeName(feed.name, "直播源 " + listed.size());
            TvLivePill choice = new TvLivePill(a, " ", null, "feed-" + id, () -> {});
            choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            Runnable bind =
                    () -> {
                        boolean disabled = draft.contains(id);
                        choice.label.setText((disabled ? "已停用" : "已启用") + "    " + label);
                        choice.setIdle(disabled ? TvLiveStyle.ROW : TvLiveStyle.ROW_SELECTED);
                    };
            bind.run();
            choice.setOnClickListener(
                    v -> {
                        if (!draft.remove(id)) draft.add(id);
                        bind.run();
                    });
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(-1, a.dp(TvLiveStyle.PILL_HEIGHT));
            lp.bottomMargin = a.dp(8);
            rows.addView(choice, lp);
        }
        new AppDialog.Builder(a)
                .live()
                .setTitle("订阅自带直播源")
                .setMessage("按确定启用或停用。停用只影响直播，不会删除点播订阅。")
                .setView(rows)
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "保存",
                        (d, which) -> {
                            if (original.equals(draft)) return;
                            Set<String> next =
                                    new LinkedHashSet<>(
                                            a.prefs.getStringSet(
                                                    Prefs.TV_DISABLED_LIVE_FEEDS,
                                                    Collections.emptySet()));
                            for (String id : listed) {
                                if (draft.contains(id) == original.contains(id)) continue;
                                if (draft.contains(id)) next.add(id);
                                else next.remove(id);
                            }
                            a.prefs.edit().putStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, next).apply();
                            LiveController.invalidateFeedCache();
                            onChanged.run();
                        })
                .show();
    }

    static List<LiveQualityPolicy.CustomLiveSource> custom(SharedPreferences prefs) {
        return LiveQualityPolicy.parseCustomSources(
                prefs.getString(Prefs.LIVE_SOURCES_JSON, ""),
                prefs.getString(Prefs.LIVE_URL, ""),
                prefs.getString(Prefs.LIVE_NAME, ""));
    }

    static void show(MainActivity a, List<LiveQualityPolicy.CustomLiveSource> saved) {
        show(a, saved, a::refresh);
    }

    static void show(
            MainActivity a, List<LiveQualityPolicy.CustomLiveSource> saved, Runnable onChanged) {
        LinearLayout list = a.vertical();
        AppDialog manager =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("管理自定义直播源")
                        .setView(list)
                        .setNegativeButton("返回", null)
                        .create();
        for (int i = 0; i <= saved.size(); i++) {
            final int index = i;
            boolean all = index == saved.size();
            String name =
                    all
                            ? "全部自定义直播源"
                            : TvLiveGuideLayout.safeName(
                                    saved.get(index).name, "自定义源 " + (index + 1));
            String label = all ? "清空全部自定义直播源" : "移除";
            TvLivePill choice =
                    new TvLivePill(
                            a,
                            label,
                            null,
                            "live-remove-" + index,
                            () -> {
                                new AppDialog.Builder(a)
                                        .live()
                                        .setTitle(all ? "清空全部自定义直播源？" : "移除「" + name + "」？")
                                        .setMessage("订阅自带的直播源、收藏和观看记录不会被删除。")
                                        .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                                        .setNegativeButton("取消", null)
                                        .setPositiveButton(
                                                all ? "确认清空" : "确认移除",
                                                (dialog, which) -> {
                                                    if (!manager.isShowing() || a.isFinishing())
                                                        return;
                                                    if (!removeIfUnchanged(a.prefs, saved, index)) {
                                                        a.toast("直播源已变化，请重新选择");
                                                    } else {
                                                        LiveController.clearCatalogCache();
                                                        a.toast(all ? "已清空自定义直播源" : "已移除：" + name);
                                                    }
                                                    manager.dismiss();
                                                    onChanged.run();
                                                })
                                        .show();
                            });
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(-1, a.dp(TvLiveStyle.PILL_HEIGHT));
            lp.topMargin = all ? a.dp(12) : a.dp(8);
            if (all) {
                list.addView(choice, lp);
            } else {
                LinearLayout row = a.row();
                row.setBaselineAligned(false);
                TvLivePill edit =
                        new TvLivePill(
                                a,
                                "编辑  ·  " + name,
                                null,
                                "live-edit-" + index,
                                () -> edit(a, manager, saved, index, name, onChanged));
                edit.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                row.addView(edit, new LinearLayout.LayoutParams(0, -1, 1f));
                LinearLayout.LayoutParams remove = new LinearLayout.LayoutParams(a.dp(88), -1);
                remove.leftMargin = a.dp(12);
                row.addView(choice, remove);
                list.addView(row, lp);
            }
        }
        manager.show();
    }

    private static void edit(
            MainActivity a,
            AppDialog manager,
            List<LiveQualityPolicy.CustomLiveSource> saved,
            int index,
            String label,
            Runnable onChanged) {
        LiveQualityPolicy.CustomLiveSource original = saved.get(index);
        boolean remote = Cms.isHttp(original.url);
        LinearLayout fields = a.vertical();
        EditText name = new EditText(a);
        name.setTag("live-edit-name");
        name.setSingleLine(true);
        name.setHint("直播源名称");
        name.setText(label);
        fields.addView(TvQrInputHelper.wrap(a, name, "直播源名称"));
        EditText url = new EditText(a);
        if (remote) {
            a.gap(fields, 12);
            url.setTag("live-edit-url");
            url.setSingleLine(true);
            url.setHint("新网址，留空保持原地址");
            url.setInputType(
                    android.text.InputType.TYPE_CLASS_TEXT
                            | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            fields.addView(TvQrInputHelper.wrap(a, url, "替换直播源网址"));
        }
        a.gap(fields, 12);
        EditText uaInput = new EditText(a);
        uaInput.setTag("live-edit-ua");
        uaInput.setSingleLine(true);
        uaInput.setHint("自定义 User-Agent（选填，留空默认，如 APTV/1.4 或 OkHttp/4.12）");
        uaInput.setText(original.userAgent);
        fields.addView(TvQrInputHelper.wrap(a, uaInput, "直播源 User-Agent"));
        AppDialog editor =
                new AppDialog.Builder(a)
                        .live()
                        .setTitle("编辑直播源")
                        .setMessage(
                                remote
                                        ? "新网址验证通过后才会替换原地址；可为该源单独指定 User-Agent。"
                                        : "本地文件可以修改显示名称与请求 User-Agent。")
                        .setView(fields)
                        .setNegativeButton("取消", null)
                        .setPositiveButton("保存", null)
                        .create();
        editor.show();
        Button save = editor.getButton(DialogInterface.BUTTON_POSITIVE);
        save.setOnClickListener(
                v -> {
                    String title = TvLiveGuideLayout.safeName(name.getText().toString(), "");
                    if (title.isEmpty()) {
                        a.toast("请输入名称，不要包含网址或账号");
                        return;
                    }
                    String customUa =
                            LiveQualityPolicy.sanitizeCustomUserAgent(uaInput.getText().toString());
                    String rawAddr = remote ? url.getText().toString().trim() : "";
                    String[] splitAddr = LiveQualityPolicy.splitLiveUrlAndInlineUa(rawAddr);
                    String address = splitAddr[0];
                    if (customUa.isEmpty() && !splitAddr[1].isEmpty()) {
                        customUa = splitAddr[1];
                    }
                    final String resolvedUa = customUa;
                    if (address.isEmpty() || address.equals(original.url)) {
                        commitEdit(
                                a,
                                manager,
                                editor,
                                saved,
                                index,
                                title,
                                original.url,
                                resolvedUa,
                                onChanged);
                        return;
                    }
                    LiveCatalog.Source probe = new LiveCatalog.Source();
                    try {
                        probe.url = Cms.normalizeHttp(address);
                        if (!Cms.isHttp(address) || !Cms.isHttp(probe.url))
                            throw new IllegalArgumentException();
                    } catch (Exception invalid) {
                        a.toast("请输入有效的 HTTP 或 HTTPS 地址");
                        return;
                    }
                    for (LiveQualityPolicy.CustomLiveSource other : saved) {
                        if (other != original && probe.url.equals(other.url)) {
                            a.toast("此网址已添加，请检查后重试");
                            return;
                        }
                    }
                    probe.name = title;
                    probe.origin = probe.url;
                    probe.headers.put(
                            "User-Agent", resolvedUa.isEmpty() ? Cms.USER_AGENT : resolvedUa);
                    save.setEnabled(false);
                    save.setText("验证中…");
                    editor.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus();
                    a.worker.execute(
                            () -> {
                                boolean accepted = validateReplacement(probe);
                                a.ui.post(
                                        () -> {
                                            if (!manager.isShowing()
                                                    || !editor.isShowing()
                                                    || a.isFinishing()) return;
                                            save.setEnabled(true);
                                            save.setText("保存");
                                            if (!accepted) {
                                                a.toast("无法读取频道，原地址未更改");
                                                return;
                                            }
                                            String latestRawAddr =
                                                    LiveQualityPolicy.splitLiveUrlAndInlineUa(
                                                            url.getText().toString().trim())[0];
                                            if (!address.equals(latestRawAddr)
                                                    || !title.equals(
                                                            name.getText().toString().trim())) {
                                                a.toast("输入已更新，请重新保存");
                                                return;
                                            }
                                            commitEdit(
                                                    a,
                                                    manager,
                                                    editor,
                                                    saved,
                                                    index,
                                                    title,
                                                    probe.url,
                                                    resolvedUa,
                                                    onChanged);
                                        });
                            });
                });
    }

    static boolean validateReplacement(LiveCatalog.Source probe) {
        try {
            return LiveCatalog.load(probe).channelCount() > 0;
        } catch (Exception failure) {
            return false;
        }
    }

    private static void commitEdit(
            MainActivity a,
            AppDialog manager,
            AppDialog editor,
            List<LiveQualityPolicy.CustomLiveSource> saved,
            int index,
            String name,
            String url,
            String userAgent,
            Runnable onChanged) {
        if (!manager.isShowing() || !editor.isShowing() || a.isFinishing()) return;
        String oldUrl = saved.get(index).url;
        if (!editIfUnchanged(a.prefs, saved, index, name, url, userAgent)) {
            a.toast("直播源已变化，请重新选择");
        } else {
            if (!a.privateMode && !oldUrl.equals(url)) {
                LiveLineMemory memory = LiveController.lineMemory(a);
                if (memory.lastChannel(url).isEmpty()) {
                    memory.rememberChannel(url, memory.lastChannel(oldUrl));
                }
                memory.migrateSourceScope(oldUrl, url);
            }
            LiveController.clearCatalogCache();
            a.toast("直播源已更新");
        }
        editor.dismiss();
        manager.dismiss();
        onChanged.run();
    }

    static boolean editIfUnchanged(
            SharedPreferences prefs,
            List<LiveQualityPolicy.CustomLiveSource> saved,
            int index,
            String name,
            String url) {
        String existingUa =
                (saved != null && index >= 0 && index < saved.size())
                        ? saved.get(index).userAgent
                        : "";
        return editIfUnchanged(prefs, saved, index, name, url, existingUa);
    }

    static boolean editIfUnchanged(
            SharedPreferences prefs,
            List<LiveQualityPolicy.CustomLiveSource> saved,
            int index,
            String name,
            String url,
            String userAgent) {
        if (index < 0
                || index >= saved.size()
                || url == null
                || url.trim().isEmpty()
                || TvLiveGuideLayout.safeName(name, "").isEmpty()
                || !unchanged(prefs, saved)) return false;
        String old = saved.get(index).url;
        if (!url.equals(old) && (!Cms.isHttp(old) || !Cms.isHttp(url))) return false;
        for (int i = 0; i < saved.size(); i++) {
            if (i != index && url.equals(saved.get(i).url)) return false;
        }
        List<LiveQualityPolicy.CustomLiveSource> next = new ArrayList<>(saved);
        next.set(index, new LiveQualityPolicy.CustomLiveSource(name, url, userAgent));
        SharedPreferences.Editor editor = prefs.edit();
        if (old.equals(prefs.getString(Prefs.LIVE_LAST_SOURCE_URL, ""))) {
            editor.putString(Prefs.LIVE_LAST_SOURCE_URL, url);
        }
        write(editor, next);
        return true;
    }

    /** Refuse stale confirmation (e.g. QR import completed while the dialog was visible). */
    static boolean removeIfUnchanged(
            SharedPreferences prefs, List<LiveQualityPolicy.CustomLiveSource> saved, int index) {
        if (index < 0 || index > saved.size() || saved.isEmpty()) return false;
        if (!unchanged(prefs, saved)) return false;
        List<LiveQualityPolicy.CustomLiveSource> next = new ArrayList<>(saved);
        if (index == saved.size()) next.clear();
        else next.remove(index);
        write(prefs.edit(), next);
        return true;
    }

    private static boolean unchanged(
            SharedPreferences prefs, List<LiveQualityPolicy.CustomLiveSource> saved) {
        List<LiveQualityPolicy.CustomLiveSource> current = custom(prefs);
        if (current.size() != saved.size()) return false;
        for (int i = 0; i < saved.size(); i++) {
            if (!saved.get(i).url.equals(current.get(i).url)
                    || !saved.get(i).name.equals(current.get(i).name)
                    || !saved.get(i).userAgent.equals(current.get(i).userAgent)) return false;
        }
        return true;
    }

    private static void write(
            SharedPreferences.Editor editor, List<LiveQualityPolicy.CustomLiveSource> next) {
        if (next.isEmpty()) {
            editor.remove(Prefs.LIVE_SOURCES_JSON).remove(Prefs.LIVE_URL).remove(Prefs.LIVE_NAME);
        } else {
            editor.putString(Prefs.LIVE_SOURCES_JSON, LiveQualityPolicy.encodeCustomSources(next))
                    .putString(Prefs.LIVE_URL, next.get(0).url)
                    .putString(Prefs.LIVE_NAME, next.get(0).name);
        }
        editor.apply();
    }
}
