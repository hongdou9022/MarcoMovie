package com.pilipala.marcomovie;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;

public final class TvFeedbackChecks {
    static int count;

    static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        count++;
        System.out.println("PASS " + label);
    }

    static String classify(String text, String mime) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        return MediaContentProbe.classify(b, b.length, mime);
    }

    static boolean eq(Object a, Object b) {
        return Objects.equals(a, b);
    }

    public static void main(String[] args) throws Exception {
        Path assets = Paths.get(args[0], "android-tv/src/main/assets/search");
        check(
                TvSearchSourceGrid.pages(16) == 1
                        && TvSearchSourceGrid.pages(214) == 14
                        && TvSearchSourceGrid.turn(0, 214, -1) == 208
                        && TvSearchSourceGrid.turn(211, 214, 1) == 3,
                "source picker wraps from the first page to the last and back");
        check(
                TvSearchSourceGrid.move(3, 40, 1) == 19
                        && TvSearchSourceGrid.move(16, 40, -1) == 0
                        && TvSearchSourceGrid.move(15, 17, 4) == 16
                        && TvSearchSourceGrid.move(3, 6, 4) == 5,
                "source picker handles page edges and partial rows");
        for (int count = 1; count <= 214; count++) {
            BitSet seen = new BitSet(count);
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            queue.add(0);
            while (!queue.isEmpty()) {
                int index = queue.remove();
                if (seen.get(index)) continue;
                seen.set(index);
                for (int step : new int[] {-4, -1, 1, 4}) {
                    int next = TvSearchSourceGrid.move(index, count, step);
                    if (next < 0 || next >= count) throw new AssertionError("empty source slot");
                    if (!seen.get(next)) queue.add(next);
                }
            }
            if (seen.cardinality() != count)
                throw new AssertionError("inaccessible source " + count);
        }
        check(true, "D-pad can reach every result source for each list size 1 to 214");
        PhoneticSearchIndex index =
                new PhoneticSearchIndex(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")),
                        Files.newInputStream(assets.resolve("pinyin-phrases.dict.yaml")),
                        Files.newInputStream(assets.resolve("title-phrases.txt")));
        check(
                index.suggestTitles("DLDL", 6).get(0).equals("斗罗大陆"),
                "uppercase initials suggest actual title");
        check(
                index.suggestTitles("douluodalu", 6).get(0).equals("斗罗大陆"),
                "full pinyin exact ranking");
        check(index.suggestTitles("斗罗", 6).contains("斗罗大陆"), "Chinese partial title");
        index.learn("流浪地球2");
        index.learn("长安十二时辰");
        index.learn("Batman 2022");
        check(index.suggestTitles("lldq2", 6).contains("流浪地球2"), "initials preserve digits");
        check(
                index.suggestTitles("changanshiershichen", 6).contains("长安十二时辰"),
                "polyphonic title suggestion");
        check(index.suggestTitles("bat", 6).contains("Batman 2022"), "English title suggestion");
        check(
                index.suggestTitles("zzzzzzzz", 6).isEmpty(),
                "unknown initials do not invent movies");
        check(
                index.suggestTitles("", 6).isEmpty() && index.suggestTitles("dl", 0).isEmpty(),
                "no empty-query or zero-budget suggestions");
        for (int i = 0; i < 20; i++) index.learn("斗罗大陆" + i);
        check(index.suggestTitles("dl", 99).size() == 8, "suggestions have hard upper bound");
        check(index.searchTerms("DLDL").contains("DLDL"), "remote literal query preserved");
        index.learnHotTitles(Arrays.asList("长安的荔枝", "生万物"));
        check(
                index.suggestTitles("cadlz", 8).contains("长安的荔枝")
                        && index.suggestTitles("sww", 8).contains("生万物"),
                "trending hot titles match Chinese initials for fast search suggestions");
        PhoneticSearchIndex privateSession = index.newSession(false);
        privateSession.learnHotTitles(Collections.singletonList("隐秘热剧测试"));
        check(
                !privateSession.suggestTitles("ymrj", 8).contains("隐秘热剧测试"),
                "private search session never ingests trending hot titles");
        PhoneticSearchIndex ranked = index.newSession(true);
        check(
                ranked.suggestTitles("ZL2", 8, true).get(0).equals("战狼2")
                        && ranked.suggestTitles("ZL", 5, true).contains("战狼"),
                "offline initials support numbered sequels and the base title");
        ranked.learnHotTitles(Arrays.asList("追龙2", "战狼2", "战狼", "镇魂街", "折腰"));
        check(
                ranked.suggestTitles("Z", 5, true).get(0).equals("追龙2"),
                "one initial follows chart rank, not length or dictionary order");
        check(
                ranked.suggestTitles("ZL", 5, true).get(0).equals("追龙2")
                        && ranked.suggestTitles("ZL2", 5, true).get(0).equals("追龙2")
                        && ranked.expand("ZL2").get(0).equals("追龙2"),
                "chart order breaks ties for base initials, sequels and query expansion");

        // Round 7 P2: Numeric-initials strong CJK sequel matching vs literal English/numeric
        // preservation
        ranked.learn("庆余年2");
        ranked.learn("速度与激情10");
        ranked.learn("战狼2024");
        check(
                ranked.isStrongNumericInitialsMatch("战狼2", "zl2")
                        && ranked.isStrongNumericInitialsMatch("流浪地球2", "lldq2")
                        && ranked.isStrongNumericInitialsMatch("庆余年2", "qyn2")
                        && ranked.isStrongNumericInitialsMatch("速度与激情10", "sdyjq10")
                        && !ranked.isStrongNumericInitialsMatch("Batman 2022", "bat2")
                        && !ranked.isStrongNumericInitialsMatch("F1", "f1")
                        && !ranked.isStrongNumericInitialsMatch("A24", "a24")
                        && !ranked.isStrongNumericInitialsMatch("战狼2024", "zl2"),
                "strong numeric-initials matcher accepts exact CJK sequel hits and rejects English/partial/non-sequel hits");

        PinyinKeyboardModel kb =
                new PinyinKeyboardModel(
                        Files.newInputStream(assets.resolve("pinyin-characters.tsv")));
        kb.input("z");
        kb.input("l");
        kb.mode(PinyinKeyboardModel.Mode.NUMBERS);
        boolean keptOriginOn123 = kb.hasPinyinOrigin() && "zl".equals(kb.query());
        kb.input("2");
        boolean keptOriginOnZl2 = kb.hasPinyinOrigin() && "zl2".equals(kb.query());
        PinyinKeyboardModel.Snapshot snap = kb.snapshot();
        kb.clear();
        boolean clearedOnEmpty = !kb.hasPinyinOrigin();
        kb.restore(snap);
        boolean restoredOrigin = kb.hasPinyinOrigin() && "zl2".equals(kb.query());
        kb.mode(PinyinKeyboardModel.Mode.LETTERS);
        boolean clearedOnLetters = !kb.hasPinyinOrigin();
        kb.clear();
        kb.mode(PinyinKeyboardModel.Mode.PINYIN);
        kb.input("z");
        kb.input("l");
        kb.input("2");
        boolean keptOriginOnDirectDigit = kb.hasPinyinOrigin() && "zl2".equals(kb.query());
        kb.set("zl2");
        boolean clearedOnRemoteSet = !kb.hasPinyinOrigin();
        kb.clear();
        kb.mode(PinyinKeyboardModel.Mode.NUMBERS);
        kb.input("0");
        kb.input("0");
        kb.input("7");
        boolean directNumbersFalse = !kb.hasPinyinOrigin() && "007".equals(kb.query());
        check(
                keptOriginOn123
                        && keptOriginOnZl2
                        && clearedOnEmpty
                        && restoredOrigin
                        && clearedOnLetters
                        && keptOriginOnDirectDigit
                        && clearedOnRemoteSet
                        && directNumbersFalse,
                "PinyinKeyboardModel accurately tracks pinyin-origin across 123 transition, hardware digits, LETTERS override, remote set, and snapshots");
        List<String> zhRanked = ranked.suggestTitles("ZH", 8, true);
        check(
                zhRanked.contains("镇魂街")
                        && (!zhRanked.contains("折腰")
                                || zhRanked.indexOf("镇魂街") < zhRanked.indexOf("折腰"))
                        && (!zhRanked.contains("招魂")
                                || zhRanked.indexOf("招魂") < zhRanked.indexOf("镇魂街")),
                "exact full-initials outrank hot prefixes, and matched initials outrank an incomplete syllable");
        check(
                ranked.suggestTitles("ZL2", 5, true, Arrays.asList("战狼2", "战狼200"))
                                .get(0)
                                .equals("战狼2")
                        && !ranked.titles.containsKey("战狼200")
                        && ranked.suggestTitles("ZL2", 5, true).get(0).equals("追龙2"),
                "public recency reranks matches without importing history or changing the index");
        ranked.learnHotTitles(Arrays.asList("战狼2", "追龙2", "追龙", "战栗黑洞"));
        check(
                ranked.suggestTitles("ZL2", 5, true).get(0).equals("战狼2")
                        && !ranked.hotTitles.containsKey("折腰"),
                "new chart order replaces stale popularity");
        List<String> matches = ranked.suggestTitles("ZL", 8, true);
        check(
                matches.contains("战狼")
                        && matches.contains("战栗黑洞")
                        && matches.indexOf("战狼") < matches.indexOf("战栗黑洞")
                        && ranked.suggestTitles("ZL", 5, true).contains("战狼"),
                "exact initials beat longer popular prefixes");
        check(
                privateSession
                        .suggestTitles("ZL2", 5, true, Collections.singletonList("追龙2"))
                        .equals(privateSession.suggestTitles("ZL2", 5, true)),
                "private session ignores public recency");
        PhoneticSearchIndex busy = index.newSession(true);
        for (int i = 0; i < 2050; i++) busy.learn("电影" + i);
        check(
                busy.titles.size() == 2000
                        && busy.suggestTitles("ZL2", 5).contains("战狼2")
                        && !busy.titles.containsKey("电影0")
                        && busy.titles.containsKey("电影2049"),
                "large learned catalogs evict old learned rows but keep offline suggestions");
        check(
                TvReadingScrollPolicy.step(600, 24, 48) == 552,
                "prose keeps two lines of reading context");
        check(TvReadingScrollPolicy.step(600, 48, 48) == 480, "larger text adjusts prose step");
        check(TvReadingScrollPolicy.step(20, 48, 48) == 20, "small viewport remains bounded");
        check(TvReadingScrollPolicy.step(0, 24, 48) == 0, "unlaid-out viewport does not jump");
        check(
                MediaContentProbe.disguisedPath("/a.ISO")
                        && MediaContentProbe.disguisedPath("/b.mp3"),
                "suspicious suffixes receive bounded probe");
        check(
                !MediaContentProbe.disguisedPath("/real.mp4"),
                "ordinary video path keeps fast prepare");
        check(
                eq(
                        classify("\ufeff#EXTM3U\n#EXT-X-VERSION:3\n", "application/octet-stream"),
                        MediaContentProbe.HLS),
                "HLS content overrides octet-stream and filename");
        check(
                eq(
                        classify(
                                "<?xml version=\"1.0\"?>\n<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\">",
                                "audio/mpeg"),
                        MediaContentProbe.DASH),
                "DASH root overrides audio MIME");
        check(
                classify("<html><body><MPD>login</MPD></body></html>", "application/dash+xml")
                        == null,
                "HTML containing MPD is not DASH");
        check(
                classify("{\"error\":401}", "application/x-mpegURL") == null,
                "JSON authentication failure is not HLS");
        check(
                eq(classify("\0\0\0\030ftypisom\0\0\0\0", "audio/mpeg"), "video/mp4"),
                "MP4 magic beats MP3 MIME");
        check(
                eq(classify("RIFF0000WAVEfmt ", "video/mp4"), "audio/wav"),
                "real audio remains audio");
        check(
                eq(classify("ID3\004\0\0\0\0\0\0", "audio/mpeg"), MediaContentProbe.BINARY),
                "ID3 remains player-sniffed, not forced video");
        check(
                MediaContentProbe.classify(new byte[512], 512, "application/x-iso9660-image")
                        == null,
                "ISO system area is not mislabeled video");
        check(
                classify("#EXTM3UX fake", "application/octet-stream") == null,
                "HLS magic requires delimiter");
        byte[] ebml = {(byte) 0x1a, 0x45, (byte) 0xdf, (byte) 0xa3};
        check(
                eq(MediaContentProbe.classify(ebml, 4, "audio/mpeg"), "video/x-matroska"),
                "Matroska magic wins misleading MIME");
        check(
                MediaContentProbe.needsSignature("/proxy", "第1集", "影片.IsO", null)
                        && MediaContentProbe.needsSignature("/file/hash", "EP01.ISO ", "", "hls")
                        && MediaContentProbe.needsSignature(
                                "/file/hash", "第1集", "", "application/x-iso9660-image")
                        && !MediaContentProbe.needsSignature(
                                "/proxy", "Episode ISO", "film.mkv", "video/x-matroska"),
                "extensionless proxy URLs use the original file name or ISO MIME to select a probe");
        byte[] manifest = "#EXTM3U\n#EXT-X-ENDLIST\n".getBytes(StandardCharsets.UTF_8);
        check(
                eq(
                        MediaContentProbe.probeFile(new java.io.ByteArrayInputStream(manifest)),
                        MediaContentProbe.HLS),
                "local HLS with ISO suffix selects the HLS parser");
        java.io.ByteArrayInputStream disc = new java.io.ByteArrayInputStream(new byte[4096]);
        check(
                MediaContentProbe.probeFile(disc) == null
                        && disc.available() == 4096 - MediaContentProbe.MAX_BYTES,
                "unknown local disc data is bounded and retains native extraction");
        network();
        System.out.println("TOTAL " + count);
    }

    static void network() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger(), cross = new AtomicInteger();
        List<String> ranges = new ArrayList<>(), auth = new ArrayList<>();
        server.createContext(
                "/",
                exchange -> {
                    requests.incrementAndGet();
                    String p = exchange.getRequestURI().getPath();
                    ranges.add(exchange.getRequestHeaders().getFirst("Range"));
                    auth.add(exchange.getRequestHeaders().getFirst("Authorization"));
                    if (p.equals("/redirect")) {
                        exchange.getResponseHeaders().set("Location", "/video.iso");
                        exchange.sendResponseHeaders(302, -1);
                        exchange.close();
                        return;
                    }
                    if (p.equals("/cross")) {
                        exchange.getResponseHeaders()
                                .set(
                                        "Location",
                                        "http://localhost:"
                                                + server.getAddress().getPort()
                                                + "/secret");
                        exchange.sendResponseHeaders(302, -1);
                        exchange.close();
                        return;
                    }
                    if (p.equals("/secret")) cross.incrementAndGet();
                    byte[] body =
                            "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-ENDLIST\n"
                                    .getBytes(StandardCharsets.UTF_8);
                    int code =
                            p.equals("/unauthorized") ? 401 : p.equals("/range-error") ? 416 : 206;
                    exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                    exchange.getResponseHeaders()
                            .set(
                                    "Content-Range",
                                    p.equals("/wrong-offset")
                                            ? "bytes 100-142/500"
                                            : "bytes 0-" + (body.length - 1) + "/" + body.length);
                    exchange.sendResponseHeaders(code, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        server.start();
        try {
            String root = "http://127.0.0.1:" + server.getAddress().getPort();
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Authorization", "Bearer synthetic-test");
            headers.put("Referer", root + "/catalogue");
            check(
                    eq(
                            MediaContentProbe.probe(
                                    new URL(root + "/video.iso?filename=wrong.mpd"),
                                    headers,
                                    "test",
                                    null),
                            MediaContentProbe.HLS),
                    "real HTTP probe ignores misleading query suffix");
            check(
                    ranges.get(0).equals("bytes=0-511")
                            && auth.get(0).equals("Bearer synthetic-test"),
                    "bounded Range and authentication preserved");
            check(!headers.containsKey("Range"), "caller headers not mutated");
            check(
                    eq(
                            MediaContentProbe.probe(
                                    new URL(root + "/redirect"), headers, "test", null),
                            MediaContentProbe.HLS),
                    "same-origin redirect reaches content");
            check(
                    MediaContentProbe.probe(new URL(root + "/cross"), headers, "test", null) == null
                            && cross.get() == 0,
                    "cross-origin probe does not forward credentials");
            check(
                    MediaContentProbe.probe(new URL(root + "/unauthorized"), headers, "test", null)
                            == null,
                    "HTTP authentication error deferred to real loader");
            check(
                    MediaContentProbe.probe(new URL(root + "/range-error"), headers, "test", null)
                            == null,
                    "416 not retried as full download");
            check(
                    MediaContentProbe.probe(new URL(root + "/wrong-offset"), headers, "test", null)
                            == null,
                    "nonzero Content-Range cannot impersonate header");
            headers.put("range", "bytes=8-20");
            int before = requests.get();
            check(
                    MediaContentProbe.probe(new URL(root + "/video.iso"), headers, "test", null)
                                    == null
                            && before == requests.get(),
                    "signed nonzero Range untouched and unprobed");
            headers.remove("range");
            RequestScope cancelled = new RequestScope();
            cancelled.cancel();
            before = requests.get();
            check(
                    MediaContentProbe.probe(
                                            new URL(root + "/video.iso"),
                                            headers,
                                            "test",
                                            cancelled)
                                    == null
                            && before == requests.get(),
                    "cancelled probe makes no request");
        } finally {
            server.stop(0);
        }
    }
}
