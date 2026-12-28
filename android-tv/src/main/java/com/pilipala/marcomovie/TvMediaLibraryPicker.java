package com.pilipala.marcomovie;

import com.pilipala.emby.EmbyLibrary;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** TV library entry points independent of the currently enabled subscription. */
final class TvMediaLibraryPicker {
    private TvMediaLibraryPicker() {}

    static void chooseView(MainActivity a) {
        if (a.privateMode) return;
        new AppDialog.Builder(a)
                .setTitle("片库视图")
                .setItems(
                        new String[] {"媒体库", "订阅片源"},
                        (d, i) -> {
                            if (i == 0) show(a);
                            else SourcePicker.showManageSubscriptions(a);
                        })
                .setNegativeButton("返回", null)
                .show();
    }

    static List<Cms.Site> embySites(List<Cms.Site> activeSites, Set<String> localAccountKeys) {
        LinkedHashMap<String, Cms.Site> sites = new LinkedHashMap<>();
        for (Cms.Site site : activeSites) {
            if (site != null && accountReference(site.api) && !sites.containsKey(site.api)) {
                sites.put(site.api, site);
            }
        }
        int unnamed = 0;
        for (String api : new TreeSet<>(localAccountKeys)) {
            if (!accountReference(api) || sites.containsKey(api)) continue;
            String id = api.substring(EmbyLibrary.PREFIX.length());
            Cms.Site site = new Cms.Site();
            site.key = "emby_" + id;
            site.api = api;
            site.type = 1;
            site.name = "Emby 媒体库 " + (++unnamed);
            sites.put(api, site);
        }
        return new ArrayList<>(sites.values());
    }

    private static boolean accountReference(String api) {
        return api != null
                && api.startsWith(EmbyLibrary.PREFIX)
                && api.length() > EmbyLibrary.PREFIX.length();
    }

    static void show(MainActivity a) {
        if (a.privateMode) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (final FnosAccounts.Account fnosAcct : FnosAccounts.list(a)) {
            final Cms.Site fnosSite = fnosAcct.toSite();
            labels.add("飞牛影视 · " + fnosAcct.displayName());
            actions.add(() -> TvNasWorkspace.enterNasMode(a, fnosSite));
        }
        Set<String> localKeys = a.getSharedPreferences("emby.accounts", 0).getAll().keySet();
        List<Cms.Site> current = a.config == null ? Collections.emptyList() : a.config.sites;
        List<Cms.Site> embyList = embySites(current, localKeys);
        List<Cms.Site> connectedEmbySites = new ArrayList<>();
        for (Cms.Site site : embyList) {
            boolean connected = localKeys.contains(site.api);
            String name = site.name == null || site.name.trim().isEmpty() ? "Emby 媒体库" : site.name;
            if (connected) {
                connectedEmbySites.add(site);
                labels.add(name);
                actions.add(() -> browse(a, site, "", name));
            } else {
                labels.add(name + " · 需重新连接");
                actions.add(
                        () ->
                                EmbyEngine.reconnect(
                                        a,
                                        site,
                                        saved -> {
                                            Cms.Site target = saved != null ? saved : site;
                                            String title =
                                                    target.name == null
                                                                    || target.name.trim().isEmpty()
                                                            ? name
                                                            : target.name;
                                            browse(a, target, "", title);
                                        }));
            }
        }
        Set<String> mounts = new java.util.HashSet<>();
        for (AlistEngine.MountConfig mount : AlistAccounts.list(a)) {
            Cms.Site site = new Cms.Site();
            site.api = mount.apiUri();
            mounts.add(site.api);
            site.key = mount.siteKey();
            site.type = 4;
            site.name = "AList · " + mount.name;
            labels.add(site.name);
            actions.add(() -> browse(a, site, mount.rootPath, site.name));
        }
        for (Cms.Site site : current) {
            if (site != null
                    && site.api != null
                    && site.api.startsWith(AlistEngine.PREFIX)
                    && mounts.add(site.api)) {
                String name = site.name == null || site.name.trim().isEmpty() ? "AList" : site.name;
                labels.add(name + " · 需在电视挂载");
                actions.add(() -> AlistAccounts.openManager(a));
            }
        }
        labels.add("本地与移动硬盘");
        actions.add(
                () ->
                        a.open(
                                new MainActivity.Screen(() -> new TvLocalDriveScreen(a).show()),
                                true));
        labels.add("📱 微信扫码管理 Emby 与 AList（推荐 · 关码不断联）");
        actions.add(() -> TvRemoteConfigDialog.show(a, "sync", a::refresh));
        labels.add("连接飞牛影视 (fnOS)");
        actions.add(
                () ->
                        TvFnosConnectDialog.show(
                                a,
                                null,
                                saved -> {
                                    if (saved != null) {
                                        TvNasWorkspace.enterNasMode(a, saved.toSite());
                                    }
                                }));
        labels.add("连接 Emby（扫码 / 手动配置）");
        actions.add(() -> EmbyEngine.connect(a));
        labels.add("资源库切换（NAS / Marco · 首页双击菜单键）");
        actions.add(() -> TvNasWorkspace.showLibraryModeChooser(a));
        if (!connectedEmbySites.isEmpty()) {
            labels.add("重新连接已有 Emby");
            actions.add(() -> chooseEmbyToReconnect(a, connectedEmbySites));
        }
        labels.add("管理 AList 网盘");
        actions.add(() -> AlistAccounts.openManager(a));
        labels.add("切换到订阅片源");
        actions.add(() -> SourcePicker.showManageSubscriptions(a));
        new AppDialog.Builder(a)
                .setTitle("媒体库")
                .wrapChoices()
                .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .setNegativeButton("返回", null)
                .show();
    }

    private static void chooseEmbyToReconnect(MainActivity a, List<Cms.Site> sites) {
        if (sites.size() == 1) {
            EmbyEngine.reconnect(a, sites.get(0), null);
            return;
        }
        String[] names = new String[sites.size()];
        for (int i = 0; i < sites.size(); i++) {
            Cms.Site s = sites.get(i);
            names[i] = s.name == null || s.name.trim().isEmpty() ? "Emby 媒体库" : s.name;
        }
        new AppDialog.Builder(a)
                .setTitle("选择要重新连接的 Emby")
                .wrapChoices()
                .setItems(names, (d, i) -> EmbyEngine.reconnect(a, sites.get(i), null))
                .setNegativeButton("返回", null)
                .show();
    }

    private static void browse(MainActivity a, Cms.Site site, String root, String title) {
        a.open(new MainActivity.Screen(() -> a.videos(site, root, title, 1, null)), true);
    }
}
