package com.cloud.movie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/** Website credentials never enter the legacy sync map. Only the explicitly selected
 * site's Pan adapter receives a revocable loopback reference for an individual drive. */
final class MobileWebsiteDriveAccess {
    private static final String PREFIX = "website-";
    static final String ROUTE = "_ct_pan";
    private static final String[] PAN_KEYS = {
        "quark", "uc", "baidu", "ali", "115", "189", "139", "123", "thunder", "pikpak"
    };

    static boolean managed(MainActivity a, String drive) {
        return a != null && !a.privateMode && CloudTvSession.get(a).drives().has(drive);
    }

    static boolean readOnly(MainActivity a, String drive) {
        if (!managed(a, drive)) return false;
        a.toast("该凭证由网站管理，请在网站修改后刷新");
        return true;
    }

    private static boolean eligible(MainActivity a, Cms.Site site) {
        return a != null
                && !a.privateMode
                && !a.switchingPrivacy
                && !a.isFinishing()
                && !a.isDestroyed()
                && site != null
                && a.config != null
                && a.config.sites.contains(site)
                && CloudTvManagedSites.managed(a, site)
                && CspEngine.eligible(site)
                && MobileWebsiteSources.allowed(site)
                && !AccountPanel.isLikelyConfigCenterSite(site)
                && !NetdiskCookieSync.usesWexPreferences(site);
    }

    private static String scope(MainActivity a, Cms.Site site) {
        // A managed CloudTV catalog deliberately has no legacy subscription URL.
        Cms.Config cfg = site.ownerConfig == null ? a.config : site.ownerConfig;
        String jar =
                site.jar == null || site.jar.trim().isEmpty()
                        ? (cfg == null ? "" : cfg.spider)
                        : site.jar;
        return NetdiskStore.sha256Hex(site.key + "\n" + site.api + "\n" + jar + "\n" + site.ext);
    }

    static void chooseSite(MainActivity a, String drive) {
        if (!managed(a, drive)) return;
        MobileWebsiteDrives profile = CloudTvSession.get(a).drives();
        List<Cms.Site> sites = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        if (a.config != null)
            for (Cms.Site site : a.config.sites) {
                if (!eligible(a, site)) continue;
                sites.add(site);
                labels.add(
                        site.name
                                + (profile.granted(scope(a, site), drive) != null ? " · 已授权" : ""));
            }
        if (sites.isEmpty()) {
            a.toast("当前没有可授权的插件线路");
            return;
        }
        new MobileWebsiteDialog(a)
                .setTitle("选择授权线路")
                .setItems(
                        labels.toArray(new String[0]),
                        (d, i) -> {
                            Cms.Site site = sites.get(i);
                            String key = scope(a, site);
                            boolean allowed = profile.granted(key, drive) != null;
                            String name = NetdiskCookieSync.displayNameForDrive(drive);
                            new MobileWebsiteDialog(a)
                                    .setTitle((allowed ? "撤销授权" : "授权第三方插件") + " · " + site.name)
                                    .setMessage(
                                            allowed
                                                    ? "撤销后该线路不能再读取网站的"
                                                            + name
                                                            + "凭证。已经提供给第三方的内容无法收回。"
                                                    : "将向「"
                                                            + site.name
                                                            + "」的第三方插件提供网站的"
                                                            + name
                                                            + "凭证。插件可以读取或保存凭证，请只授权可信线路。仅支持兼容的 Pan 插件，"
                                                            + "其他线路、其他设备或重启后须重新授权。")
                                    .setNegativeButton("取消", null)
                                    .setPositiveButton(
                                            allowed ? "撤销" : "仅授权此线路",
                                            (dialog, which) -> {
                                                if (!eligible(a, site)
                                                        || profile != CloudTvSession.get(a).drives()
                                                        || !key.equals(scope(a, site))) return;
                                                if (allowed) profile.revoke(key, drive);
                                                else if (profile.grant(key, drive).isEmpty())
                                                    return;
                                                SourceController.evictSiteEngine(a, site.key);
                                                a.toast(allowed ? "已撤销授权" : "已授权，请重新打开该线路");
                                            })
                                    .show();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    static final class PanGrant {
        final JSONObject pointers = new JSONObject();
        private final String loaderScope;
        private final String site;
        private final MobileWebsiteDrives profile;

        boolean valid() {
            return !loaderScope.isEmpty() && loaderScope.equals(profile.grantSignature(site));
        }

        PanGrant(MobileWebsiteDrives profile, String site, int port) throws Exception {
            this.site = site;
            this.profile = profile;
            loaderScope = profile.grantSignature(site);
            for (String drive : PAN_KEYS) {
                String ticket = profile.granted(site, drive);
                if (ticket == null) continue;
                String value =
                        NetdiskCookieSync.normalizeCredentialValue(drive, profile.value(drive));
                JSONObject entry =
                        NetdiskCookieSync.panAuthorizedExt(
                                PREFIX + ticket, Collections.singletonMap(drive, value), port);
                if (entry == null) continue;
                String path = NetdiskCookieSync.SCOPED_ACCOUNT_PATH + PREFIX + ticket + "/" + drive;
                profile.onRevoke(
                        site, drive, ticket, () -> NetdiskCookieSync.revokeFileGrant(path));
                String field = entry.keys().next();
                pointers.put(field, entry.getString(field));
            }
        }

        String loaderId(String sha) {
            return NetdiskStore.sha256Hex(sha + "/" + loaderScope);
        }

        boolean acceptsRoute(MainActivity a, String route) {
            if (route == null
                    || !route.equals(loaderId("proxy"))
                    || !valid()
                    || a == null
                    || a.privateMode
                    || a.config == null
                    || profile != CloudTvSession.get(a).drives()) return false;
            for (Cms.Site current : a.config.sites) {
                if (eligible(a, current) && site.equals(scope(a, current))) return true;
            }
            return false;
        }

        // Only URLs returned for playback may reach this loader via /proxy. Ordinary
        // proxy requests and untrusted metadata never get a turn on an authorized loader.
        String routePlayer(String result) throws Exception {
            if (!valid()) throw new java.io.IOException("线路授权已失效");
            JSONObject root = new JSONObject(result);
            route(root, 0);
            return root.toString();
        }

        private Object route(Object value, int depth) throws Exception {
            if (depth > 8) return value;
            if (value instanceof JSONObject) {
                JSONObject obj = (JSONObject) value;
                for (java.util.Iterator<String> it = obj.keys(); it.hasNext(); ) {
                    String field = it.next();
                    Object before = obj.get(field);
                    Object after = route(before, depth + 1);
                    if (after != before) obj.put(field, after);
                }
            } else if (value instanceof org.json.JSONArray) {
                org.json.JSONArray array = (org.json.JSONArray) value;
                for (int i = 0; i < array.length(); i++) {
                    Object before = array.get(i);
                    Object after = route(before, depth + 1);
                    if (after != before) array.put(i, after);
                }
            } else if (value instanceof String && ProxyAddress.isSourceProxy((String) value)) {
                String url = ProxyAddress.rewrite((String) value);
                int hash = url.indexOf('#');
                String base = hash < 0 ? url : url.substring(0, hash);
                return base
                        + (base.contains("?") ? "&" : "?")
                        + ROUTE
                        + "="
                        + loaderId("proxy")
                        + (hash < 0 ? "" : url.substring(hash));
            }
            return value;
        }

        JSONObject apply(Object ext) throws Exception {
            JSONObject target =
                    ext == null || ext.toString().trim().isEmpty()
                            ? new JSONObject()
                            : new JSONObject(ext.toString());
            for (java.util.Iterator<String> it = pointers.keys(); it.hasNext(); ) {
                String field = it.next();
                target.put(field, pointers.getString(field));
            }
            return target;
        }
    }

    static PanGrant forAdapter(MainActivity a, Cms.Site declaration, int port) {
        if (port <= 0 || !eligible(a, declaration)) return null;
        try {
            PanGrant grant =
                    new PanGrant(CloudTvSession.get(a).drives(), scope(a, declaration), port);
            return grant.pointers.length() == 0 || !grant.valid() ? null : grant;
        } catch (Exception unavailable) {
            return null;
        }
    }

    static Map<String, String> authorized(MainActivity a, String pointer) {
        if (a == null || a.config == null || a.privateMode || !pointer.startsWith(PREFIX))
            return Collections.emptyMap();
        MobileWebsiteDrives profile = CloudTvSession.get(a).drives();
        for (Cms.Site site : a.config.sites) {
            if (!eligible(a, site)) continue;
            String key = scope(a, site);
            for (String drive : PAN_KEYS) {
                String ticket = profile.granted(key, drive);
                if (ticket == null || !pointer.equals(PREFIX + ticket)) continue;
                String value =
                        NetdiskCookieSync.normalizeCredentialValue(drive, profile.value(drive));
                if (!value.isEmpty() && ticket.equals(profile.granted(key, drive)))
                    return Collections.singletonMap(drive, value);
            }
        }
        return Collections.emptyMap();
    }

    static boolean allowed(MainActivity a, Cms.Site site, String drive) {
        return managed(a, drive)
                && eligible(a, site)
                && CloudTvSession.get(a).drives().granted(scope(a, site), drive) != null;
    }

    static boolean websitePointer(String value) {
        return value.startsWith(PREFIX);
    }
}
