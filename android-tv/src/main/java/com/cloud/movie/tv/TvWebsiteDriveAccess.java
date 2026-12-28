package com.cloud.movie.tv;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/** Bridge from the current account to native share resolution or a single explicitly selected Pan plugin. */
final class TvWebsiteDriveAccess {
    static TvWebsiteDrives profile(MainActivity a) {
        if (a == null || a.privateMode || a.switchingPrivacy || a.isFinishing() || a.isDestroyed())
            return TvWebsiteDrives.EMPTY;
        return CloudTvTvStation.of(a).drives();
    }

    private static boolean current(
            MainActivity a, Cms.Config cfg, Cms.Site site, TvWebsiteDrives profile) {
        return profile != TvWebsiteDrives.EMPTY
                && profile(a) == profile
                && cfg != null
                && cfg == a.config
                && site != null
                && cfg.sites.contains(site)
                && CloudTvManagedSites.managed(a, site);
    }

    static void updatePlaybackDrives(MainActivity a, Cms.Site site, Set<String> available) {
        TvWebsiteDrives credentials = profile(a);
        credentials.updatePlaybackDrives(
                available, a != null && current(a, a.config, site, credentials) ? site : null);
    }

    static CspEngine.WebsiteGrant plugin(MainActivity a, Cms.Config cfg, Cms.Site site) {
        TvWebsiteDrives credentials = profile(a);
        long issued = credentials.grantGeneration();
        if (!credentials.granted(site) || !current(a, cfg, site, credentials)) return null;
        return new CspEngine.WebsiteGrant() {
            @Override
            public boolean valid() {
                return current(a, cfg, site, credentials)
                        && credentials.granted(site)
                        && issued == credentials.grantGeneration();
            }

            @Override
            public JSONObject panExt(int port) throws Exception {
                return valid() ? credentials.panExt(site, port) : null;
            }
        };
    }

    static String take(MainActivity a, String token, int port) {
        TvWebsiteDrives credentials = profile(a);
        if (port != ProxyAddress.port || credentials == TvWebsiteDrives.EMPTY) return null;
        return credentials.consume(token, port, site -> current(a, a.config, site, credentials));
    }

    static String player(MainActivity a, Cms.Site site, String flag, String id) throws Exception {
        TvWebsiteDrives credentials = profile(a);
        Cms.Config cfg = a.config;
        if (credentials.size() > 0 && current(a, cfg, site, credentials)) {
            String drive = TvCloudShareResolver.detectDriveFromLineName(flag);
            String cookie = credentials.direct(drive);
            if (cookie != null && ("quark".equals(drive) || "uc".equals(drive))) {
                TvCloudShareResolver.AccessGuard guard = () -> current(a, cfg, site, credentials);
                SourceController.ensureProxy(a, cfg);
                if (!guard.isCurrent()) throw new IOException("网站网盘配置已变更");
                try {
                    String result =
                            "quark".equals(drive)
                                    ? TvCloudShareResolver.resolveQuarkSharePlayerJson(
                                            a,
                                            cfg,
                                            site,
                                            TvCloudShareResolver.parseQuarkShareSpec(id),
                                            cookie,
                                            flag,
                                            guard)
                                    : TvCloudShareResolver.resolveUcSharePlayerJson(
                                            a,
                                            cfg,
                                            site,
                                            id,
                                            cookie,
                                            credentials.direct("uc_tv"),
                                            guard);
                    if (!guard.isCurrent()) throw new IOException();
                    if (result != null && !result.isEmpty()) return result;
                } catch (Exception failure) {
                    throw new IOException("网站网盘直连失败，请检查网站凭证或切换线路");
                }
            }
        }
        return a.engine(site).player(flag, id);
    }

    static boolean showManaged(MainActivity a, AccountPanel.DriveSpec drive, Runnable refresh) {
        TvWebsiteDrives profile = profile(a);
        String key = drive.key;
        if (!profile.has(key)) return false;
        if ("uc_tv".equals(key)) {
            a.toast(profile.has("uc") ? "网站已配置 UC 和 TV 加速" : "TV 加速不能单独登录，请在网站配置普通 UC");
            return true;
        }
        Cms.Config cfg = a.config;
        List<Cms.Site> sites = new ArrayList<>();
        if (cfg != null)
            for (Cms.Site s : cfg.sites)
                if (current(a, cfg, s, profile) && CloudTvManagedSites.csp(s)) sites.add(s);
        String[] labels = new String[sites.size() + 1];
        Cms.Site selected = profile.selected(key);
        labels[0] = "不授权插件";
        int checked = 0;
        for (int i = 0; i < sites.size(); i++) {
            Cms.Site s = sites.get(i);
            labels[i + 1] = s.name + " · " + s.api;
            if (s == selected) checked = i + 1;
        }
        new TvWebsiteDialog(a)
                .setTitle(drive.providerName + " · 网站管理")
                .setSingleChoiceItems(
                        labels,
                        checked,
                        (dialog, which) -> {
                            if (profile(a) != profile || a.config != cfg) {
                                dialog.dismiss();
                                return;
                            }
                            dialog.dismiss();
                            if (which == 0) {
                                profile.grant(key, null);
                                a.closeEngines();
                                if (refresh != null) refresh.run();
                                a.toast("已撤销该网盘的插件授权");
                                return;
                            }
                            Cms.Site target = sites.get(which - 1);
                            new TvWebsiteDialog(a)
                                    .setTitle("授权给「" + target.name + "」？")
                                    .setMessage(
                                            "第三方插件将能获取此账号的"
                                                    + drive.providerName
                                                    + "凭证。请仅选择可信线路。仅支持 Pan 兼容插件，授权限本次会话。"
                                                    + "撤销后插件已读取的信息无法收回。")
                                    .setPositiveButton(
                                            "仅授权此线路",
                                            (d, w) -> {
                                                if (!current(a, cfg, target, profile)) return;
                                                profile.grant(key, target);
                                                a.closeEngines();
                                                if (refresh != null) refresh.run();
                                                a.toast("已选择「" + target.name + "」，下次加载时供兼容插件读取");
                                            })
                                    .setNegativeButton("取消", null)
                                    .show();
                        })
                .setNegativeButton("关闭", null)
                .show();
        return true;
    }
}
