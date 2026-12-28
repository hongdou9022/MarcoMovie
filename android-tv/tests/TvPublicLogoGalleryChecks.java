package com.pilipala.marcomovie;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class TvPublicLogoGalleryChecks {
    private static final String CDN = "https://image.tmdb.org/t/p/";
    private static final String EN = "Everytime";
    private static final String ZH = "每时每刻";
    private static final String ZH_TITLE = film("movie", 111, ZH, EN, "2026");

    private static String film(String type, int id, String local, String original, String year) {
        return "<div><a data-media-type='"
                + type
                + "' href='/"
                + type
                + "/"
                + id
                + "-test?language=zh-CN'><h2><span>"
                + local
                + "</span><span> ("
                + original
                + ")</span></h2></a><span class=release_date>"
                + year
                + " 年</span></div>";
    }

    private static String card(String language, String region, String path, String alt) {
        return "<li><div class=image_content><a class=image href='"
                + path
                + "'><img alt='"
                + alt
                + "'></a></div><input data-kind=title_logo data-language='"
                + language
                + "' data-region='"
                + region
                + "'></li>";
    }

    private static String gallery(String cards) {
        return "<section class=user_images><div class=results><ul class='images logos'>"
                + cards
                + "</ul></div></section>";
    }

    private static void expect(String expected, String actual) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    private static class Site {
        String hits = ZH_TITLE;
        String chinese = gallery("");
        String english = gallery("");
        String mainland = gallery("");
        String redirect = "";
        int status = 200;
        List<HttpUrl> requests = new ArrayList<>();
        final OkHttpClient client =
                new OkHttpClient.Builder()
                        .addInterceptor(
                                chain -> {
                                    Request req = chain.request();
                                    requests.add(req.url());
                                    String p = req.url().encodedPath();
                                    String body = chinese;
                                    if (p.startsWith("/search/")) {
                                        body =
                                                "<div id='"
                                                        + p.substring(8)
                                                        + "_results'>"
                                                        + hits
                                                        + "</div>";
                                    } else if ("en"
                                            .equals(req.url().queryParameter("image_language"))) {
                                        body = english;
                                    } else if ("CN"
                                            .equals(req.url().queryParameter("image_region"))) {
                                        body = mainland;
                                    }
                                    Response.Builder response =
                                            new Response.Builder()
                                                    .request(req)
                                                    .protocol(Protocol.HTTP_1_1)
                                                    .code(status)
                                                    .message("Fixture")
                                                    .body(
                                                            ResponseBody.create(
                                                                    MediaType.parse("text/html"),
                                                                    body));
                                    if (!redirect.isEmpty())
                                        response.addHeader("Location", redirect);
                                    return response.build();
                                })
                        .build();

        String lookup(String title, boolean tv) {
            return TvPublicLogoGallery.find(title, "2026", tv, client);
        }
    }

    static void offline() {
        Site s = new Site();
        String cn = card("zh", "CN", CDN + "original/simplified.png", ZH);
        String tw = card("zh", "TW", CDN + "original/traditional.png", ZH);
        String zh = card("zh", "", CDN + "original/chinese.png", ZH);
        String en = card("en", "US", CDN + "original/english.png", EN);
        s.chinese = gallery(tw + zh + en + cn);
        expect(CDN + "w500/simplified.png", s.lookup(ZH, false));
        s.chinese = gallery(tw + zh);
        expect(CDN + "w500/chinese.png", s.lookup(ZH, false));
        s.chinese = gallery(tw);
        expect(CDN + "w500/traditional.png", s.lookup(ZH, false));
        s.chinese +=
                "<a href='/movie/111/images/logos?language=zh-CN&amp;image_language=zh&amp;image_region=CN'>中国</a>";
        s.mainland = gallery(cn);
        expect(CDN + "w500/simplified.png", s.lookup(ZH, false));
        s.chinese =
                gallery(
                        en
                                + card("ja", "JP", CDN + "original/jp.png", ZH)
                                + card("zh", "CN", "https://fixture.invalid/fake.png", ZH)
                                + card(
                                        "zh",
                                        "CN",
                                        "https://image.tmdb.org.fixture.invalid/t/p/original/fake.png",
                                        ZH)
                                + card("zh", "CN", CDN + "original/poster.jpg", ZH)
                                + cn.replace("title_logo", "poster"));
        s.english = gallery(en);
        expect("", s.lookup(ZH, false));
        expect("", s.lookup(EN, false)); // Mainland catalogue uses a translated title.
        s.hits = film("movie", 112, EN, EN, "2026");
        expect(CDN + "w500/english.png", s.lookup(EN, false));
        s.english = gallery(en.replace("Everytime", "A Different Film"));
        expect("", s.lookup(EN, false));
        s.chinese = gallery(cn);
        s.hits = film("movie", 111, ZH, EN, "1996") + ZH_TITLE;
        expect(CDN + "w500/simplified.png", s.lookup(ZH, false));
        s.hits += film("movie", 112, ZH, EN, "2026");
        expect("", s.lookup(ZH, false));
        s.hits = film("movie", 111, ZH + "2", EN, "2026");
        expect("", s.lookup(ZH, false));
        s.hits = ZH_TITLE;
        expect("", s.lookup(ZH, true));
        s.hits = film("tv", 113, ZH, EN, "2026");
        expect(CDN + "w500/simplified.png", s.lookup(ZH, true));
        s.hits = ZH_TITLE;
        s.status = 429;
        expect(null, s.lookup(ZH, false));
        s.status = 200;
        expect(CDN + "w500/simplified.png", s.lookup(ZH, false));
        s.chinese = "<html>Retry later</html>";
        expect(null, s.lookup(ZH, false));
        s.status = 302;
        s.redirect = "https://fixture.invalid/logos";
        int before = s.requests.size();
        expect(null, s.lookup(ZH, false));
        if (s.requests.size() != before + 1)
            throw new AssertionError("Cross-host redirect followed");

        // TMDB 2026 HTML: BCP-47 data-language="zh-CN" on <li data-image-kind="title_logo">,
        // dark-UI light-ink preference (.checkerboard_dark), and TV Season-2+ parent fallback.
        Site tmdb2026 = new Site();
        String darkInkCard =
                "<li class='card compact ok' data-image-kind='title_logo'"
                        + " data-image-url='"
                        + CDN
                        + "original/dark_ink.png' data-image-width='1317' data-image-height='525'"
                        + " data-language='zh-CN'><div class='image_content checkerboard false'>"
                        + "<a class='image' href='"
                        + CDN
                        + "original/dark_ink.png'><img alt='大王别慌张'></a></div></li>";
        String lightInkCard =
                "<li class='card compact ok' data-image-kind='title_logo'"
                        + " data-image-url='"
                        + CDN
                        + "original/light_ink.png' data-image-width='1317' data-image-height='525'"
                        + " data-language='zh-CN'><div class='image_content checkerboard"
                        + " checkerboard_dark false'><a class='image' href='"
                        + CDN
                        + "original/light_ink.png'><img alt='大王别慌张'></a></div></li>";
        tmdb2026.hits = film("tv", 247291, "大王别慌张", "The Great Nobody", "2024");
        tmdb2026.chinese = gallery(darkInkCard + lightInkCard);
        expect(
                CDN + "w500/light_ink.png",
                TvPublicLogoGallery.find("大王别慌张2", "2026", true, tmdb2026.client));
        expect(
                CDN + "w500/light_ink.png",
                TvPublicLogoGallery.find("大王别慌张 第二季", "2026", true, tmdb2026.client));
        // Future reboot or unrelated old show must NEVER match Season 2 parent fallback.
        tmdb2026.hits = film("tv", 247292, "大王别慌张", "The Great Nobody", "2027");
        expect("", TvPublicLogoGallery.find("大王别慌张2", "2026", true, tmdb2026.client));
        tmdb2026.hits = film("tv", 247293, "大王别慌张", "The Great Nobody", "2005");
        expect("", TvPublicLogoGallery.find("大王别慌张2", "2026", true, tmdb2026.client));
        // Movie sequels must NOT steal Part 1's ClearLogo, and franchise titles must NOT match
        // specific installments.
        tmdb2026.hits = film("movie", 301, "流浪地球", "The Wandering Earth", "2019");
        expect("", TvPublicLogoGallery.find("流浪地球2", "2023", false, tmdb2026.client));
        tmdb2026.hits = film("movie", 302, "哈利波特与魔法石", "Harry Potter 1", "2001");
        expect("", TvPublicLogoGallery.find("哈利波特", "2001", false, tmdb2026.client));

        // TMDB 2026 search card DOM (<div data-object-id=...>) & collectGalleryLogos zh-CN rank
        tmdb2026.hits =
                "<div class='comp:media-card tight' data-object-id='65d9b00b'>"
                        + "<a data-media-type='tv' href='/tv/247291?language=zh-CN'><h2><span>大王别慌张</span></h2></a>"
                        + "<span class='release_date'>2024 年 02 月 24 日</span>"
                        + "<p>熊猫小仙玲玲的爆笑故事。</p></div>";
        List<TvPublicLogoGallery.WebSearchHit> searchHits =
                TvPublicLogoGallery.searchPublicWorks("大王别慌张", tmdb2026.client);
        if (searchHits.isEmpty() || !"247291".equals(searchHits.get(0).tmdbId))
            throw new AssertionError("TMDB 2026 data-object-id search card not parsed");
        List<TvPublicLogoGallery.LogoChoice> choices =
                TvPublicLogoGallery.listLogoCandidatesById("tv", "247291", tmdb2026.client);
        if (choices.size() < 2
                || !"zh".equals(choices.get(0).language)
                || !"CN".equals(choices.get(0).region)
                || choices.get(0).rank != 50
                || choices.get(0).width != 1317)
            throw new AssertionError("TMDB 2026 BCP-47 zh-CN logo metadata not parsed");

        // Adversarial QA regressions (P1-1..P1-6):
        // P1-1: BCP-47 script subtags (zh-Hans, zh-Hant, zh-Hans-CN, zh-Hant-TW)
        String[] hans = TvPublicLogoGallery.parseLanguageAndRegion("zh-Hans", "");
        String[] hant = TvPublicLogoGallery.parseLanguageAndRegion("zh-Hant", "");
        String[] hansSg = TvPublicLogoGallery.parseLanguageAndRegion("zh-Hans-SG", "");
        String[] hantHk = TvPublicLogoGallery.parseLanguageAndRegion("zh-Hant-HK", "");
        if (!"zh".equals(hans[0])
                || !"CN".equals(hans[1])
                || !"zh".equals(hant[0])
                || !"TW".equals(hant[1])
                || !"SG".equals(hansSg[1])
                || !"HK".equals(hantHk[1]))
            throw new AssertionError("BCP-47 script subtags not parsed accurately");

        // P1-2 & P1-3: Preserve uppercase English acronyms & strip bracketed TV seasons cleanly
        if (!"CCTV".equals(TvPublicLogoGallery.stripTvSeasonQualifier("CCTV"))
                || !"MATRIX".equals(TvPublicLogoGallery.stripTvSeasonQualifier("MATRIX"))
                || !"GEN V".equals(TvPublicLogoGallery.stripTvSeasonQualifier("GEN V"))
                || !"大王别慌张".equals(TvPublicLogoGallery.stripTvSeasonQualifier("大王别慌张（第二季）"))
                || !"Silo".equals(TvPublicLogoGallery.stripTvSeasonQualifier("Silo (Season 2)")))
            throw new AssertionError("stripTvSeasonQualifier corrupted acronym or left brackets");

        // P1-4: Movie sequel "流浪地球 第二部" without year must NOT steal Part 1 ClearLogo
        tmdb2026.hits = film("movie", 301, "流浪地球", "The Wandering Earth", "2019");
        expect("", TvPublicLogoGallery.find("流浪地球 第二部", "", false, tmdb2026.client));

        // P1-5: Chinese TMDB-2026 card without img[alt] still resolves via data-image-url
        tmdb2026.hits = film("tv", 247291, "大王别慌张", "The Great Nobody", "2024");
        tmdb2026.chinese =
                gallery(
                        "<li class='card' data-image-kind='title_logo' data-language='zh-Hans-CN'"
                                + " data-image-url='"
                                + CDN
                                + "original/no_alt_cn.png'></li>");
        expect(
                CDN + "w500/no_alt_cn.png",
                TvPublicLogoGallery.find("大王别慌张（第二季）", "2026", true, tmdb2026.client));

        // P1-6: Nested / poster-only data-object-id before heading card must not poison seenCardIds
        tmdb2026.hits =
                "<div data-object-id='wrap'><div data-object-id='poster_only'>"
                        + "<a data-media-type='tv' href='/tv/247291?language=zh-CN'><img src='/t/p/w94/p.jpg'></a></div>"
                        + "<div class='comp:media-card tight' data-object-id='65d9b00b'>"
                        + "<a data-media-type='tv' href='/tv/247291?language=zh-CN'><h2><span>大王别慌张</span></h2></a>"
                        + "<span class='release_date'>2024 年 02 月 24 日</span><p>简介</p></div></div>";
        List<TvPublicLogoGallery.WebSearchHit> nestedHits =
                TvPublicLogoGallery.searchPublicWorks("大王别慌张", tmdb2026.client);
        if (nestedHits.size() != 1 || !"247291".equals(nestedHits.get(0).tmdbId))
            throw new AssertionError("Nested data-object-id poisoned seenCardIds");

        System.out.println(
                "Public title-logo matching, languages, CDN restrictions and retry checks passed.");
    }

    static void live() throws Exception {
        OkHttpClient.Builder client = new OkHttpClient.Builder();
        String proxy = System.getenv("HTTPS_PROXY");
        if (proxy != null && !proxy.isEmpty()) {
            URI uri = new URI(proxy);
            client.proxy(
                    new Proxy(
                            Proxy.Type.HTTP,
                            new InetSocketAddress(
                                    uri.getHost(), uri.getPort() > 0 ? uri.getPort() : 80)));
        }
        OkHttpClient http = client.build();
        try {
            for (String title : new String[] {"可能的爱", ZH, "VIVANT"}) {
                boolean series = "VIVANT".equals(title);
                String url =
                        TvPublicLogoGallery.find(title, series ? "2023" : "2026", series, http);
                if (url == null || url.isEmpty())
                    throw new AssertionError("No public logo for " + title);
                try (Response img =
                        http.newCall(new Request.Builder().url(url).build()).execute()) {
                    if (!img.isSuccessful() || img.body() == null)
                        throw new AssertionError("Image unavailable");
                    java.awt.image.BufferedImage decoded =
                            javax.imageio.ImageIO.read(img.body().byteStream());
                    if (decoded == null
                            || !decoded.getColorModel().hasAlpha()
                            || decoded.getWidth() <= decoded.getHeight())
                        throw new AssertionError("Invalid logo bitmap");
                    System.out.println(
                            title
                                    + " "
                                    + decoded.getWidth()
                                    + "x"
                                    + decoded.getHeight()
                                    + " "
                                    + url);
                }
            }
        } finally {
            http.connectionPool().evictAll();
            http.dispatcher().executorService().shutdown();
        }
    }

    public static void main(String[] args) throws Exception {
        offline();
        if (args.length == 1 && "--live".equals(args[0])) live();
    }
}
