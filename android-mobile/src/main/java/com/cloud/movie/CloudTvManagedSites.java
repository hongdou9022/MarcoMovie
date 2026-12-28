package com.cloud.movie;

import java.util.WeakHashMap;

/** Identity attaches to the actual parsed object and login generation, never an arbitrary ct_ prefix. */
final class CloudTvManagedSites {
    private static final class Stamp {
        final String owner;
        final long gen;

        Stamp(String s, long g) {
            owner = s;
            gen = g;
        }
    }

    private static final WeakHashMap<Cms.Site, Stamp> sites = new WeakHashMap<>();

    static synchronized void remember(String scope, Cms.Site site, long gen) {
        if (sites.containsKey(site)) return;
        if (!scope.matches("[a-f0-9]{64}") || !site.key.startsWith("ct_")) return;
        site.key = "ct@" + scope + "@" + site.key;
        sites.put(site, new Stamp(scope, gen));
    }

    static synchronized String wireKey(Cms.Site site) {
        Stamp st = sites.get(site);
        if (st == null) return "";
        String p = "ct@" + st.owner + "@";
        return site.key.startsWith(p) ? site.key.substring(p.length()) : "";
    }

    static synchronized boolean matchesPublished(Cms.Site site, String key) {
        if (site == null || key == null || key.isEmpty() || !sites.containsKey(site)) return false;
        if (key.equals(wireKey(site))) return true;
        for (String alias : site.alternateKeys) if (key.equals(alias)) return true;
        return false;
    }

    static synchronized boolean matchesStored(Cms.Site site, String stored) {
        if (site == null || stored == null) return false;
        if (stored.equals(site.key)) return true;
        Stamp stamp = sites.get(site);
        if (stamp == null || site.alternateKeys.length == 0) return false;
        String prefix = "ct@" + stamp.owner + "@";
        return stored.startsWith(prefix)
                && matchesPublished(site, stored.substring(prefix.length()));
    }

    static synchronized boolean tagged(Cms.Site site) {
        return sites.containsKey(site);
    }

    static boolean managed(MainActivity a, Cms.Site site) {
        Stamp p;
        synchronized (CloudTvManagedSites.class) {
            p = sites.get(site);
        }
        if (p == null || a.privateMode) return false;
        try {
            if (!p.owner.equals(CloudTvSession.get(a).owner())
                    || p.gen != CloudTvSession.get(a).generation()
                    || a.config == null) return false;
            if (site.ownerConfig == a.config) return true;
            for (Cms.Site known : a.config.sites)
                if (known == site
                        || (known.key.equals(site.key)
                                && java.util.Objects.equals(known.api, site.api)
                                && known.type == site.type)) return true;
        } catch (Exception revoked) {
        }
        return false;
    }

    private static final WeakHashMap<Cms.Site, Cms.Config> liveConfigs = new WeakHashMap<>();

    static synchronized void rememberLive(MainActivity a, Cms.Site s) {
        if (a != null && !a.privateMode && !a.isDestroyed() && a.config != null)
            liveConfigs.put(s, a.config);
    }

    static synchronized boolean live(MainActivity a, Cms.Site s) {
        return a != null
                && !a.privateMode
                && !a.isDestroyed()
                && a.config != null
                && liveConfigs.get(s) == a.config;
    }

    static boolean playable(MainActivity a, Cms.Site s) {
        return managed(a, s) || live(a, s) || independent(s);
    }

    static boolean independent(Cms.Site s) {
        if (s == null) return false;
        String api = s.api == null ? "" : s.api;
        return api.startsWith("emby://account/")
                || api.startsWith("alist://mount/")
                || api.startsWith("cloudlib://")
                || ("local_drive".equals(s.key) && "local://drive".equals(api))
                || (("cast".equals(s.key) || "download".equals(s.key)) && api.isEmpty());
    }

    // Only a website-declared remote JAR can enter the native CSP pipeline.
    // Never resolve a missing plug-in from a former local subscription.
    static String cspIssue(Cms.Site site) {
        if (!CspEngine.eligible(site)) return "暂不支持此插件类型";
        if (site.isExtTooLarge()) return "扩展参数过大";
        if (site.jar == null || site.jar.isEmpty()) return "网站未下发插件地址";
        String[] parts = site.jar.split("(?i);md5;", -1);
        if (parts.length > 2 || (parts.length == 2 && !parts[1].matches("[0-9a-fA-F]{32}")))
            return "插件 MD5 格式错误";
        String invalid = "插件地址无效";
        try {
            java.net.URI uri = new java.net.URI(parts[0]);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    && !"http".equalsIgnoreCase(uri.getScheme())) return "插件需要 HTTP 或 HTTPS 地址";
            String authority = uri.getRawAuthority();
            if (authority == null || authority.indexOf('@') >= 0) return invalid;
            // URI.getHost() may be null for a valid internationalized domain.
            // Check the same ASCII host as CspEngine.obtain, without rewriting the signed catalog.
            if (uri.getHost() == null) {
                String[] hostPort = authority.split(":", 2);
                if (hostPort.length > 1 && !hostPort[1].matches("[0-9]{1,5}")) return invalid;
                String host = java.net.IDN.toASCII(hostPort[0], java.net.IDN.USE_STD3_ASCII_RULES);
                uri = new java.net.URI(Cms.normalizeHttp(parts[0]));
                if (!host.equalsIgnoreCase(uri.getHost())) return invalid;
            }
            if (uri.getUserInfo() != null || uri.getPort() == 0 || uri.getPort() > 65535)
                return invalid;
            if ("http".equalsIgnoreCase(uri.getScheme()) && parts.length != 2)
                return "HTTP 插件缺少 MD5 校验";
            return "";
        } catch (Exception malformed) {
            return invalid;
        }
    }

    static boolean csp(Cms.Site site) {
        return cspIssue(site).isEmpty();
    }

    static SourceEngine managedEngine(MainActivity a, Cms.Site site) throws Exception {
        if (!tagged(site)) {
            if (independent(site)) return null;
            throw new java.io.IOException("此来源不属于当前网站目录");
        }
        if (!managed(a, site)) throw new java.io.IOException("托管来源已退出、下架或账号已切换");
        if (HttpT4Engine.eligible(site)) return new HttpT4Engine(site);
        if ((site.type == 0 || site.type == 1) && site.supported()) return new JsonCmsEngine(site);
        if (csp(site) && a.config.sites.contains(site)) {
            if (!a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true))
                throw new java.io.IOException("此线路需要启用 CSP 引擎");
            // SourceController owns the per-account engine queue and checks its epoch again.
            return null;
        }
        throw new java.io.IOException("此线路所需运行时不受支持");
    }
}
