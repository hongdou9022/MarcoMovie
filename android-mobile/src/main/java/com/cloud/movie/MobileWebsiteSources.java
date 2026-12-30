package com.cloud.movie;

import android.content.SharedPreferences;

/** The active catalogue is supplied only by the signed-in station; no legacy restore or import fallback. */
final class MobileWebsiteSources {
    static boolean websiteOnly() {
        return true;
    }

    static void account(MainActivity a) {
        CloudTvMobilePanel.show(a);
    }

    static String unavailableReason(Cms.Site s) {
        if (s == null) return "线路不存在";
        if (HttpT4Engine.eligible(s) || s.supported()) return "";
        if (s.type == 3) return CloudTvManagedSites.cspIssue(s);
        if (s.isExtTooLarge()) return "扩展参数过大";
        if (s.type == 0 || s.type == 1 || s.type == 4) return "线路接口无效";
        return "暂不支持此线路类型";
    }

    static boolean allowed(Cms.Site s) {
        return unavailableReason(s).isEmpty();
    }

    private static String scope(MainActivity a) {
        try {
            return a.privateMode ? "" : CloudTvSession.get(a).owner();
        } catch (Exception noSession) {
            return "";
        }
    }

    private static SharedPreferences state(MainActivity a) {
        return a.getSharedPreferences("cloudtv_mobile_selection", 0);
    }

    static String selected(MainActivity a) {
        String k = scope(a);
        return k.isEmpty() ? "" : state(a).getString(k, "");
    }

    static boolean valid(MainActivity a, Cms.Site site) {
        return !a.privateMode && a.config != null && a.config.sites.contains(site) && allowed(site);
    }

    // Managed selections live outside the legacy preference file. Do not restore the failed
    // site from that second file (or a renamed copy) during a cache/network refresh.
    static String startupSelection(
            Cms.Config cfg, String owner, long gen, String prior, String skipped) {
        if (cfg == null) return "";
        cfg.depots = new org.json.JSONArray();
        String next = "";
        for (Cms.Site site : cfg.sites) {
            CloudTvManagedSites.remember(owner, site, gen);
            if (!allowed(site)
                    || (!skipped.isEmpty() && CloudTvManagedSites.matchesStored(site, skipped)))
                continue;
            if (next.isEmpty() || CloudTvManagedSites.matchesStored(site, prior)) next = site.key;
        }
        return next;
    }

    static String retrySite(Cms.Config cfg, String skipped) {
        if (cfg != null && skipped != null && !skipped.isEmpty()) {
            for (Cms.Site site : cfg.sites) {
                if (CloudTvManagedSites.matchesStored(site, skipped) && allowed(site))
                    return site.key;
            }
        }
        return "";
    }

    static void install(MainActivity a, String owner, long gen, Cms.Config cfg, String label) {
        if (a.privateMode || !owner.equals(scope(a)) || gen != CloudTvSession.get(a).generation())
            return;
        String prior = selected(a);
        String skipped = a.prefs.getString(Prefs.RECOVERED_SKIP_SITE, "");
        String next = startupSelection(cfg, owner, gen, prior, skipped);
        if (!prior.equals(next)) state(a).edit().putString(owner, next).apply();
        boolean changed =
                a.config != null
                        && (cfg == null || !java.util.Objects.equals(a.config.raw, cfg.raw));
        if (cfg != null) {
            cfg.liveOwner = owner;
            cfg.liveGeneration = gen;
        }
        boolean liveChanged = changed || (a.config == null && cfg != null);
        a.config = cfg;
        a.configOrigin = "";
        a.cloudCatalogLabel = label;
        if (changed) {
            if (a.player != null
                    && a.cloudPlayingManaged
                    && !CloudTvManagedSites.playable(a, a.cloudPlayingSite)) a.releasePlayer();
            a.closeEngines();
        }
        if (liveChanged) LiveController.onWebsiteSourcesChanged(a);
    }

    static void activate(MainActivity a, Cms.Config cfg, Cms.Site site, long gen) {
        String owner = scope(a);
        if (owner.isEmpty()
                || gen != CloudTvSession.get(a).generation()
                || cfg != a.config
                || !valid(a, site)) {
            a.toast("此线路已更新，请重新选择");
            return;
        }
        if (CloudTvManagedSites.matchesStored(
                site, a.prefs.getString(Prefs.RECOVERED_SKIP_SITE, ""))) {
            a.prefs.edit().remove(Prefs.RECOVERED_SKIP_SITE).apply();
        }
        state(a).edit().putString(owner, site.key).apply();
        // The account screen can be above the settings tab. Activating a site
        // must select Home as well as persist the preference.
        a.back.clear();
        MobileShell.syncFromRootTab(MobileRootShell.TAB_HOME);
        MobileRootShell.openTab(a, MobileRootShell.TAB_HOME);
    }

    static void choose(MainActivity a) {
        String owner = scope(a);
        if (owner.isEmpty()) {
            account(a);
            return;
        }
        long gen = CloudTvSession.get(a).generation();
        Cms.Config cfg = a.config;
        if (cfg != null && cfg.sites.isEmpty()) {
            a.toast("仅有直播源，请打开直播页");
            return;
        }
        if (cfg == null) {
            a.toast(a.cloudCatalogLabel.isEmpty() ? "尚无可用缓存，连接网站后可重试" : a.cloudCatalogLabel);
            account(a);
            return;
        }
        String[] names = new String[cfg.sites.size()];
        int current = -1;
        String selected = selected(a);
        for (int i = 0; i < names.length; i++) {
            Cms.Site s = cfg.sites.get(i);
            String issue = unavailableReason(s);
            names[i] = s.name + (issue.isEmpty() ? "" : "（" + issue + "）");
            if (s.key.equals(selected)) current = i;
        }
        new MobileWebsiteDialog(a)
                .setTitle(
                        "网站线路" + (a.cloudCatalogLabel.isEmpty() ? "" : " · " + a.cloudCatalogLabel))
                .setSingleChoiceItems(
                        names,
                        current,
                        (d, i) -> {
                            if (!owner.equals(scope(a))
                                    || gen != CloudTvSession.get(a).generation()
                                    || a.config != cfg) {
                                d.dismiss();
                                return;
                            }
                            Cms.Site site = cfg.sites.get(i);
                            String issue = unavailableReason(site);
                            if (!issue.isEmpty()) {
                                a.toast(issue);
                                return;
                            }
                            d.dismiss();
                            activate(a, cfg, site, gen);
                        })
                .setNegativeButton("关闭", null)
                .show();
    }
}
