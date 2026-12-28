package com.cloud.movie.tv;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/** Exercises real provider request construction without opening sockets or using user credentials. */
public final class TvPersonalDrivesChecks {
    static int count, calls;

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        count++;
    }

    static final class Fixture extends HttpURLConnection {
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();

        Fixture(URL url) {
            super(url);
        }

        @Override
        public void connect() {}

        @Override
        public void disconnect() {}

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public OutputStream getOutputStream() {
            return sent;
        }

        @Override
        public int getResponseCode() {
            return 200;
        }

        @Override
        public InputStream getInputStream() {
            calls++;
            String path = url.getPath();
            check(!getInstanceFollowRedirects(), "personal requests stay on provider");
            check("fixture=value".equals(getRequestProperty("Cookie")), "fixture attached");
            check(!url.toString().contains("fixture"), "no cookie in address");
            String reply;
            if (path.endsWith("/sort")) {
                check("GET".equals(method) && sent.size() == 0, "read only list");
                check(url.getQuery().contains("pdir_fid=folder%26A&_page=2"), "parent and page");
                reply =
                        "{\"metadata\":{\"_total\":101},\"data\":{\"list\":["
                                + "{\"fid\":\"A\",\"file_name\":\"目录\",\"file_type\":0},"
                                + "{\"fid\":\"B\",\"file_name\":\"视频.MKV\",\"size\":42},"
                                + "{\"fid\":\"B\",\"file_name\":\"duplicate.mp4\"},"
                                + "{\"fid\":\"C\",\"file_name\":\"封面.jpg\"},"
                                + "{\"fid\":null,\"file_name\":\"bad.mp4\"}]}}";
            } else {
                check(
                        "/1/clouddrive/file/download".equals(path) && "POST".equals(method),
                        "personal playback never transfers, deletes or creates a folder");
                check(
                        "{\"fids\":[\"B\"]}"
                                .equals(new String(sent.toByteArray(), StandardCharsets.UTF_8)),
                        "requested file");
                reply =
                        "{\"data\":[{\"fid\":\"B\",\"size\":42,"
                                + "\"download_url\":\"https://example.test/fixture.mkv\"}]}";
            }
            return new ByteArrayInputStream(reply.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(
                protocol -> {
                    if (!"https".equals(protocol)) return null;
                    return new URLStreamHandler() {
                        @Override
                        protected URLConnection openConnection(URL url) {
                            return new Fixture(url);
                        }
                    };
                });
        Set<String> keys = new HashSet<>();
        TvPersonalDrives.Directory none = key -> null;
        List<AlistEngine.MountConfig> empty = Collections.emptyList();
        check(TvPersonalDrives.collect(keys, none, empty).isEmpty(), "nothing configured");
        keys.add("uc_tv");
        check(
                TvPersonalDrives.collect(keys, none, empty).isEmpty(),
                "acceleration alone is not UC");
        AlistEngine.MountConfig mount =
                new AlistEngine.MountConfig(
                        "mount", "家庭", "https://example.test", "/videos", "", "", "", "");
        List<TvPersonalDrives.Entry> list =
                TvPersonalDrives.collect(keys, none, Arrays.asList(mount, mount));
        check(
                list.size() == 1
                        && "mount".equals(list.get(0).mountId)
                        && "AList · 家庭".equals(list.get(0).label),
                "AList-only device");
        keys.addAll(Arrays.asList("quark", "uc", "baidu"));
        list = TvPersonalDrives.collect(keys, none, Arrays.asList(mount));
        check(
                list.size() == 3
                        && "quark".equals(list.get(0).key)
                        && "uc".equals(list.get(1).key)
                        && list.get(2).mountId != null,
                "native drives and mount, no login-only plugin");
        Cms.Site plugin = new Cms.Site();
        plugin.api = "csp_MyDrive";
        check(TvPersonalDrives.personalSite(plugin), "personal directory plugin");
        list = TvPersonalDrives.collect(keys, key -> "baidu".equals(key) ? plugin : null, empty);
        check(list.size() == 3 && list.get(2).plugin == plugin, "explicit plugin grant");
        check(
                "files"
                        .equals(
                                TvPersonalDrives.rootFolder(
                                        "{\"class\":[{\"type_id\":\"files\",\"type_name\":\"我的百度网盘\"}]}",
                                        "baidu")),
                "honor personal category");
        check(
                TvPersonalDrives.rootFolder(
                                "{\"list\":[{\"vod_id\":\"login\",\"vod_name\":\"百度扫码\",\"vod_tag\":\"action\"}]}",
                                "baidu")
                        .isEmpty(),
                "no login actions");
        check(
                !TvPersonalDrives.parsePage(new JSONObject("{\"data\":{\"list\":[]}}"), 1).more,
                "empty folder does not page indefinitely");
        for (String drive : new String[] {"quark", "uc"}) {
            TvCloudShareResolver.AccessGuard guard = TvCloudShareResolver.leaseGuard(() -> true);
            JSONObject folder =
                    TvCloudShareResolver.listPersonalFolder(
                            drive, "fixture=value", "folder&A", 2, guard);
            TvPersonalDrives.Page page = TvPersonalDrives.parsePage(folder, 2);
            check(
                    page.more
                            && page.items.size() == 2
                            && page.items.get(0).folder
                            && !page.items.get(1).folder
                            && page.items.get(1).size == 42,
                    "directory + playable item with paging");
            String url =
                    TvCloudShareResolver.playPersonalFile(drive, "fixture=value", "B", 42, guard);
            check(
                    url.startsWith(ProxyAddress.base() + "/proxy?do=" + TvCloudShareResolver.ACTION)
                            && !url.contains("fixture")
                            && !url.contains("example.test"),
                    "loopback lease only");
            check(
                    TvCloudShareResolver.isActiveLeaseUrl(url)
                            && !TvCloudShareResolver.isActiveLeaseUrl(url + "bad")
                            && !TvCloudShareResolver.isActiveLeaseUrl(
                                    "https://example.test/" + url),
                    "only a registered local playback lease is direct");
            try {
                TvCloudShareResolver.playPersonalFile(drive, "fixture=value", "B", 43, guard);
                throw new AssertionError("size mismatch");
            } catch (IOException expected) {
                check(!expected.getMessage().contains("fixture"), "size mismatch rejected");
            }
            TvCloudShareResolver.clearAllLeases();
            check(!TvCloudShareResolver.isActiveLeaseUrl(url), "closed session no longer plays");
            int before = calls;
            try {
                TvCloudShareResolver.listPersonalFolder(drive, "fixture=value", "0", 1, guard);
                throw new AssertionError("expired grant");
            } catch (IOException expected) {
                check(calls == before, "revoked lease makes no request");
            }
        }
        System.out.println("PASS " + count + " TV personal drive checks");
    }
}
