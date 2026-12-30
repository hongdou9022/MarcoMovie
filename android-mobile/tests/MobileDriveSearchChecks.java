package com.cloud.movie;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Synthetic responses only, never requests a share or reads credentials. */
public final class MobileDriveSearchChecks {
    private static int count;

    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
        count++;
    }

    private static Cms.Site site(String name, String api) {
        Cms.Site s = new Cms.Site();
        s.name = name;
        s.api = api;
        return s;
    }

    private static Cms.Video video(String id, String remarks) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = "剧集";
        v.remarks = remarks;
        return v;
    }

    private static Cms.Line line(String name, String url) {
        Cms.Line l = new Cms.Line();
        l.name = name;
        Cms.Episode e = new Cms.Episode();
        e.name = "正片";
        e.url = url;
        l.episodes.add(e);
        return l;
    }

    private static String share(String host) throws Exception {
        return new URI("https", host, "/s/fixture", null).toString();
    }

    private static boolean show(Cms.Site site, Cms.Video video, String... configured) {
        MobileDriveSearch search = new MobileDriveSearch(Arrays.asList(configured)::contains);
        return !search.filter(site, Collections.singletonList(video)).isEmpty();
    }

    public static void main(String[] args) throws Exception {
        Cms.Site ordinary = site("二小 · 采集", "csp_ErXiao");
        Cms.Site pool = site("四盘聚合", "csp_Wogg");
        Cms.Site quark = site("夸克", "csp_Quark");
        Cms.Video plain = video("123", "更新至115集");
        check(show(ordinary, plain), "unrelated ordinary source");
        check(!show(pool, plain) && show(pool, plain, "uc"), "generic pan source");
        check(!show(pool, plain, "uc_tv", "bili"), "acceleration and Bili are not drive logins");
        check(!show(quark, plain, "uc") && show(quark, plain, "quark"), "site provider");
        check(
                show(site("夸克网盘", "alist://library"), plain)
                        && show(site("UC网盘", "emby://library"), plain),
                "independent libraries");
        check(show(ordinary, video("x", "SUCCESS 123集")), "ASCII and episode boundaries");
        check(!show(ordinary, video("x", "UC网盘"), "uc_tv"), "UC TV alone");
        check(show(ordinary, video("x", "夸克 / UC"), "uc"), "multiple providers in remarks");
        check(show(ordinary, video("x", "夸克 / UC"), "quark"), "first provider in remarks");
        check(!show(ordinary, video("x", "夸克 / UC"), "ali"), "wrong provider in remarks");
        check(show(ordinary, video("x", "天翼云盘"), "189"), "China Telecom alias");
        for (String number : new String[] {"115", "123", "139", "189"}) {
            check(
                    show(ordinary, video("x", "更新至 " + number))
                            && show(ordinary, video("x", "HD " + number + "分钟")),
                    "counts are not providers: " + number);
            Cms.Video numeric = video("x", "");
            numeric.lines.add(line(number, "opaque"));
            check(
                    !show(ordinary, numeric) && show(ordinary, numeric, number),
                    "numeric drive line: " + number);
        }
        check(show(pool, video("x", "直链秒播")), "direct label on aggregator");
        check(!show(site("普通站点", "csp_123"), plain), "numeric provider in adapter");
        Cms.Video label = video("v", "高清");
        label.title = "剧集【百度网盘】";
        check(!show(ordinary, label) && show(ordinary, label, "baidu"), "provider badge");
        label.title = "阿里巴巴与四十大盗";
        check(show(ordinary, label), "ordinary film title is not a drive label");
        String[][] providers = {
            {"quark", "pan.quark.cn"}, {"uc", "drive.uc.cn"}, {"ali", "alipan.com"},
            {"baidu", "pan.baidu.com"}, {"115", "115.com"}, {"189", "cloud.189.cn"},
            {"139", "yun.139.com"}, {"123", "123pan.com"}, {"thunder", "pan.xunlei.com"},
            {"pikpak", "mypikpak.com"}, {"guangya", "guangyapan.com"}
        };
        for (String[] pair : providers) {
            String key = pair[0], link = share(pair[1]);
            Cms.Video hit = video(link, "高清");
            check(!show(ordinary, hit) && show(ordinary, hit, key), key + " by id");
            hit = video("v", "高清");
            hit.lines.add(line("另一条", link));
            check(!show(ordinary, hit) && show(ordinary, hit, key), key + " by line");
        }
        Cms.Video multi = video("push://" + share("pan.quark.cn"), "百度");
        check(!show(pool, multi, "baidu") && show(pool, multi, "quark"), "share beats label");
        multi.lines.add(line("夸克", share("drive.uc.cn")));
        check(show(pool, multi, "uc") && !show(pool, multi, "quark"), "episode overrides label");
        multi.lines.add(line("百度网盘", "opaque"));
        check(show(pool, multi, "baidu") && !show(pool, multi, "ali"), "any configured line");
        multi.lines.add(line("正片", "https://example.test/video.m3u8"));
        check(show(pool, multi) && multi.lines.size() == 3, "mixed direct route preserved");
        check(show(quark, video("https://example.test/video.mp4", "夸克")), "direct media id");
        Cms.Video onlyFrom =
                Cms.listing(
                                "{\"list\":[{\"vod_id\":\"v\",\"vod_name\":\"剧集\","
                                        + "\"vod_play_from\":\"UC$$$天翼云盘\"}]}")
                        .videos
                        .get(0);
        check(
                !show(ordinary, onlyFrom, "quark")
                        && show(ordinary, onlyFrom, "uc")
                        && show(ordinary, onlyFrom, "189"),
                "source name without episodes");
        List<Cms.Video> original =
                Collections.unmodifiableList(
                        Arrays.asList(video("a", "百度"), plain, video("b", "百度"), multi));
        AtomicInteger reads = new AtomicInteger();
        List<Cms.Video> filtered =
                new MobileDriveSearch(
                                key -> {
                                    reads.incrementAndGet();
                                    return false;
                                })
                        .filter(ordinary, original);
        check(
                filtered.equals(Arrays.asList(plain, multi)) && original.size() == 4,
                "stable order and original list retained");
        check(reads.get() == 1, "one readiness check per drive per result page");
        System.out.println("PASS mobile drive search (" + count + ")");
    }
}
