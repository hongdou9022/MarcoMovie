package com.cloud.movie;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

/** All account and provider credentials are throwaway fixtures. No network, storage or plug-ins. */
public final class MobileWebsiteDriveChecks {
    private static int checks;

    private static void check(boolean result, String label) {
        if (!result) throw new AssertionError(label);
        checks++;
    }

    private static MobileWebsiteDrives website(JSONObject drives) throws Exception {
        return MobileWebsiteDrives.read(
                new JSONObject()
                        .put("schemaVersion", 1)
                        .put("revision", 3)
                        .put("drives", drives)
                        .toString(),
                "rev-3");
    }

    private static void testMineFiles() throws Exception {
        NetdiskStore.MemoryStore local = new NetdiskStore.MemoryStore();
        List<AlistEngine.MountConfig> none = Collections.emptyList();
        check(MobileDriveFiles.entries(local, none).isEmpty(), "Mine hides unconfigured drives");
        MobileWebsiteDrives plugins =
                website(
                        new JSONObject()
                                .put("uc_tv", "website-accelerator-only")
                                .put("115", "plugin-credential"));
        check(
                MobileDriveFiles.entries(NetdiskStore.personalStore(local, plugins), none)
                        .isEmpty(),
                "accelerator and plugin credentials cannot browse personal files");
        AlistEngine.MountConfig guest =
                new AlistEngine.MountConfig(
                        "one", "影视", "https://example.test", "/movie", "", "", "", "");
        AlistEngine.MountConfig mounted =
                new AlistEngine.MountConfig(
                        "two",
                        "音乐",
                        "https://example.test",
                        "/music",
                        "",
                        "",
                        "private-fixture",
                        "");
        List<AlistEngine.MountConfig> mounts =
                AlistAccounts.parseMounts(
                        AlistAccounts.serializeMounts(Arrays.asList(guest, mounted)));
        List<MobileDriveFiles.Entry> entries = MobileDriveFiles.entries(local, mounts);
        check(
                entries.size() == 2
                        && "one".equals(entries.get(0).mountId)
                        && "two".equals(entries.get(1).mountId)
                        && "AList · 音乐".equals(entries.get(1).title)
                        && entries.get(0).provider == null,
                "AList alone enables Mine with distinct direct targets and no credential text");
        check(
                NetdiskStore.setCredential(local, "quark", "__pus=local-quark", "")
                        && NetdiskStore.setCredential(local, "uc", "__puus=local-uc", ""),
                "local fallback fixtures");
        NetdiskStore.setOrder(local, Arrays.asList("uc", "quark", "baidu", "ali"));
        MobileWebsiteDrives managed =
                website(
                        new JSONObject()
                                .put("quark", "__pus=website-quark")
                                .put("baidu", "BDUSS=website-baidu-cookie")
                                .put("ali", "{\"refresh_token\":\"website-ali-refresh\"}"));
        NetdiskStore.KeyValueStore store = NetdiskStore.personalStore(local, managed);
        entries = MobileDriveFiles.entries(store, mounts);
        check(
                entries.size() == 6
                        && "uc".equals(entries.get(0).provider)
                        && "quark".equals(entries.get(1).provider)
                        && "baidu".equals(entries.get(2).provider)
                        && "ali".equals(entries.get(3).provider)
                        && entries.get(3).mountId == null
                        && "one".equals(entries.get(4).mountId),
                "website order and local fallback yield unique browseable drives before AList");
        managed.clear();
        check(
                MobileDriveFiles.entries(store, none).isEmpty(),
                "revoked website overlay cannot list the previous account's files");
        NetdiskStore.clearCredential(local, "quark");
        NetdiskStore.clearCredential(local, "uc");
        check(
                MobileDriveFiles.entries(local, none).isEmpty(),
                "clearing every authorization removes the Mine action");
    }

    private static void testOverlay() throws Exception {
        NetdiskStore.MemoryStore empty = new NetdiskStore.MemoryStore();
        MobileWebsiteDrives onlyTv = website(new JSONObject().put("uc_tv", "website-token-only"));
        NetdiskStore.KeyValueStore tvView = NetdiskStore.personalStore(empty, onlyTv);
        check(
                NetdiskStore.hasUcTvCredential(tvView)
                        && !NetdiskStore.isLoggedIn(tvView, "uc")
                        && NetdiskStore.loggedInCount(tvView) == 0,
                "CT-31 UC TV alone cannot authorize personal UC");
        check(
                NetdiskStore.setUcTvCredential(empty, "local-tv-only-token", "", "", 0L)
                        && !NetdiskStore.isLoggedIn(empty, "uc"),
                "CT-31 local UC TV alone is not ordinary UC");
        check(
                AccountPanel.observedDrive("UC TV 已配置") == null
                        && AccountPanel.observedDrive("UC_Token 已登录") == null
                        && "uc".equals(AccountPanel.observedDrive("优汐 已登录")),
                "CT-31 plugin TV token badges cannot mark ordinary UC signed in");
        MobileWebsiteDrives ordinary = website(new JSONObject().put("uc", "__puus=ordinary-uc"));
        NetdiskStore.KeyValueStore combined = NetdiskStore.personalStore(empty, ordinary);
        check(
                NetdiskStore.isLoggedIn(combined, "uc")
                        && NetdiskStore.hasUcTvCredential(combined)
                        && !NetdiskStore.isLoggedIn(empty, "uc"),
                "CT-31 ordinary website UC and local TV can coexist");
        NetdiskStore.MemoryStore local = new NetdiskStore.MemoryStore();
        String q = "__pus=local-quark";
        String uc = "__puus=local-uc";
        String ali = "ali_token=local-refresh-token";
        check(NetdiskStore.setCredential(local, "quark", q, ""), "seed quark");
        check(NetdiskStore.setCredential(local, "uc", uc, ""), "seed uc");
        check(NetdiskStore.setCredential(local, "ali", ali, ""), "seed ali");
        MobileWebsiteDrives p =
                website(
                        new JSONObject()
                                .put("quark", "__pus=website-quark")
                                .put("baidu", "BDUSS=website-baidu-cookie")
                                .put("ali", "{\"refresh_token\":\"website-ali-refresh\"}")
                                .put("uc_tv", "{\"refresh_token\":\"website-uctv-refresh\"}"));
        NetdiskStore.KeyValueStore view = NetdiskStore.personalStore(local, p);
        PersonalNetdiskLibrary library = new PersonalNetdiskLibrary(view, null, null);
        Method require =
                PersonalNetdiskLibrary.class.getDeclaredMethod("requireCredential", String.class);
        require.setAccessible(true);
        check(
                "__pus=website-quark".equals(require.invoke(library, "quark")),
                "native website priority");
        check(uc.equals(require.invoke(library, "uc")), "local fallback");
        check(
                "BDUSS=website-baidu-cookie".equals(require.invoke(library, "baidu")),
                "website only");
        check("ali_token=website-ali-refresh".equals(require.invoke(library, "ali")), "ali JSON");
        check("website-uctv-refresh".equals(NetdiskStore.getUcTvRefreshToken(view)), "UC TV JSON");
        check(
                NetdiskStore.setCredential(view, "ali", "ali_token=rotated-refresh-token", ""),
                "rotate");
        check(
                NetdiskStore.setUcTvCredential(view, "rotated-uctv-token", "", "", 0L),
                "rotate UC TV");
        NetdiskStore.KeyValueStore second = NetdiskStore.personalStore(local, p);
        check(
                "ali_token=rotated-refresh-token".equals(NetdiskStore.getCredential(second, "ali")),
                "rotated token shared only inside same login");
        check(
                "rotated-uctv-token".equals(NetdiskStore.getUcTvRefreshToken(second)),
                "rotated UC TV");
        check(ali.equals(NetdiskStore.getCredential(local, "ali")), "no local overwrite");
        check(NetdiskStore.getUcTvRefreshToken(local).isEmpty(), "no local UC TV write");
        check(NetdiskStore.getCredential(local, "baidu").isEmpty(), "no local baidu write");
        p.clear();
        check(NetdiskStore.getCredential(view, "quark").isEmpty(), "stale library lost access");
        NetdiskStore.setCredential(view, "quark", "__pus=outdated-write", "");
        check(
                q.equals(NetdiskStore.getCredential(local, "quark")),
                "old task cannot write locally");
        NetdiskStore.KeyValueStore fresh =
                NetdiskStore.personalStore(local, MobileWebsiteDrives.empty());
        check(
                q.equals(NetdiskStore.getCredential(fresh, "quark")),
                "logout restores local credential");
        check(
                ali.equals(NetdiskStore.getCredential(fresh, "ali")),
                "logout restores local ali token");
    }

    private static void testGrants() throws Exception {
        String site = NetdiskStore.sha256Hex("site-one");
        String other = NetdiskStore.sha256Hex("site-two");
        MobileWebsiteDrives p =
                website(
                        new JSONObject()
                                .put("115", "website-drive-cookie")
                                .put("uc_tv", "website-uctv-token")
                                .put("quark", "__puus=website-quark"));
        check(
                p.grant(site, "uc_tv").isEmpty() && p.grant(site, "ali").isEmpty(),
                "unsupported grant");
        check(p.grant("", "115").isEmpty(), "no wildcard grant");
        String ticket = p.grant(site, "115");
        check(!ticket.isEmpty() && p.granted(other, "115") == null, "site isolation");
        MobileWebsiteDriveAccess.PanGrant pan =
                new MobileWebsiteDriveAccess.PanGrant(p, site, 9876);
        check(pan.valid() && pan.pointers.length() == 1, "only selected drive");
        check(
                !pan.pointers.toString().contains("website-drive-cookie"),
                "no raw plug-in credentials");
        URI pointer = URI.create(pan.pointers.getString("115"));
        String key = pointer.getRawQuery().substring("grant=".length());
        check(
                "127.0.0.1".equals(pointer.getHost())
                        && pointer.getPath().endsWith("/website-" + ticket + "/115"),
                "opaque loopback link");
        check(
                !NetdiskCookieSync.hasFileGrant(pointer.getPath(), null)
                        && !NetdiskCookieSync.hasFileGrant(pointer.getPath(), "wrong"),
                "unauthorized denied");
        check(NetdiskCookieSync.hasFileGrant(pointer.getPath(), key), "valid grant");
        check(
                !NetdiskCookieSync.hasFileGrant(pointer.getPath().replace("/115", "/quark"), key),
                "grant cannot be reused for another drive");
        JSONObject routed =
                new JSONObject(
                        pan.routePlayer(
                                new JSONObject()
                                        .put("url", "proxy://do=play&v=1")
                                        .put(
                                                "qualities",
                                                new org.json.JSONArray()
                                                        .put("https://cdn.example/file")
                                                        .put("http://127.0.0.1:9978/proxy?do=next"))
                                        .toString()));
        check(
                routed.getString("url").contains("_ct_pan=" + pan.loaderId("proxy"))
                        && routed.getJSONArray("qualities").getString(1).contains("_ct_pan="),
                "only local playback links receive a routing capability");
        check(
                routed.getJSONArray("qualities").getString(0).equals("https://cdn.example/file")
                        && !pan.acceptsRoute(null, "wrong")
                        && !pan.acceptsRoute(null, null),
                "do not expose a routing token externally");
        p.revoke(site, "115");
        check(
                !pan.valid() && !NetdiskCookieSync.hasFileGrant(pointer.getPath(), key),
                "revoke link");
        check(!ticket.equals(p.grant(site, "115")), "reauthorization is fresh");
        MobileWebsiteDriveAccess.PanGrant renewed =
                new MobileWebsiteDriveAccess.PanGrant(p, site, 9876);
        check(!pan.loaderId("jar").equals(renewed.loaderId("jar")), "no loader reuse after revoke");
        URI next = URI.create(renewed.pointers.getString("115"));
        p.clear();
        check(
                !renewed.valid()
                        && !NetdiskCookieSync.hasFileGrant(
                                next.getPath(), next.getRawQuery().substring("grant=".length())),
                "logout revokes active link");
    }

    private static PersonalNetdiskLibrary.PlayVariant media(String url, boolean proxy) {
        return new PersonalNetdiskLibrary.PlayVariant(
                "video", url, Collections.singletonMap("Cookie", "__puus=website-quark"), proxy);
    }

    private static void testMedia() throws Exception {
        List<PersonalNetdiskLibrary.PlayVariant> variants =
                PersonalNetdiskLibrary.websiteVariants(
                        "quark",
                        Arrays.asList(
                                media("http://dl.quark.cn/file", true),
                                media("https://dl.quark.cn/file", true),
                                media("https://dl.quark.cn/hls", false)));
        check(
                variants.size() == 2 && variants.get(0).headers.containsKey("Cookie"),
                "HTTPS primary");
        check(variants.get(1).headers.isEmpty(), "no Cookie in quality JSON");
        check(
                PersonalNetdiskLibrary.websiteVariants(
                                "quark",
                                Collections.singletonList(
                                        media("https://dl.quark.cn.evil.test/file", true)))
                        .get(0)
                        .headers
                        .isEmpty(),
                "unrecognized CDN never receives Cookie");
        check(
                !CloudMediaProxy.isSameVendorCloudRedirect(
                        URI.create("https://dl.uc.cn/file"),
                        URI.create("https://dl.uc.cn.evil.test/file")),
                "unsafe redirect");
        PersonalNetdiskLibrary.Endpoints endpoints = new PersonalNetdiskLibrary.Endpoints();
        check(
                endpoints.ucTvTokenUrl.startsWith("https://")
                        && endpoints.ucTvApiBase.startsWith("https://"),
                "UC TV endpoints are HTTPS");
    }

    public static void main(String[] args) throws Exception {
        testMineFiles();
        testOverlay();
        testGrants();
        testMedia();
        for (String key : new String[] {"bili", "local", "unknown"}) {
            try {
                website(new JSONObject().put(key, "sensitive-fixture"));
                throw new AssertionError("unexpected drive");
            } catch (IOException denied) {
                check(
                        !denied.toString().contains("sensitive-fixture")
                                && denied.getCause() == null,
                        "redacted parse error");
            }
        }
        MobileWebsiteMetadata empty = MobileWebsiteMetadata.read(null);
        check(
                !empty.ratings
                        && !empty.douban
                        && empty.tmdbKey.isEmpty()
                        && empty.listKey.isEmpty(),
                "no local metadata or badge fallback");
        System.out.println("Mobile website drive checks passed: " + checks);
    }
}
