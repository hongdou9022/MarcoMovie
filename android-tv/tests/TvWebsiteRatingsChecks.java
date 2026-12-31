package com.cloud.movie.tv;

import android.view.View;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;

/** Isolated JVM only. OkHttp application interceptor returns synthetic bodies before DNS or sockets. */
public final class TvWebsiteRatingsChecks {
    private static final String TOKEN = "fixture.synthetic.testing.only.abcdefghijklmnopqrstuvwxyz";
    private static final String FILM =
            "{id:27205,title:'盗梦空间',release_date:'2010-07-16',"
                    + "imdb_id:'tt1375666',vote_average:8.372,vote_count:200}";
    private static final String LIST =
            "{id:910010,ids:{tmdb:27205,imdb:'tt1375666'},"
                    + "mediatype:'movie',title:'Inception',year:2010,score:86,ratings:["
                    + "{source:'tmdb',value:83,score:83},{source:'tomatoes',value:86,score:86},"
                    + "{source:'tomatoesaudience',value:99}]}";
    private static final String LABEL = "TMDB 8.4   MDBList 86   烂番茄 86%";
    private static final String MOVIE = "tmdb_type:'movie',tmdb_id:27205";
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        ++checks;
    }

    static JSONObject config(boolean tmdb, boolean mdb) throws Exception {
        JSONObject t = new JSONObject().put("mode", tmdb ? "enabled" : "disabled");
        if (tmdb) t.put("apiKey", TOKEN);
        JSONObject m = new JSONObject().put("mode", mdb ? "enabled" : "disabled");
        if (mdb) m.put("apiKey", "synthetic");
        return new JSONObject(
                        "{schemaVersion:1,revision:14,ratings:{managed:true,douban:true,"
                                + "tmdb:true,mdblist:true,rotten:true}}")
                .put("tmdb", t)
                .put("mdblist", m);
    }

    static Cms.Video video(String fields) throws Exception {
        return Cms.listing("{list:[{vod_name:'盗梦空间',vod_year:'2010',vod_id:'123'," + fields + "}]}")
                .videos
                .get(0);
    }

    static void lookupChecks() throws Exception {
        TvWebsiteMetadata policy = TvWebsiteMetadata.read(config(true, true));
        TvRatingLookup.Target movie = TvRatingLookup.Target.from(video(MOVIE));
        check("27205".equals(movie.tmdb) && "movie".equals(movie.type), "typed CMS identity");
        Cms.Video partial = video("vod_tag:'电影'");
        TvDetailHost.mergeListingFallback(partial, video(MOVIE));
        check("27205".equals(partial.tmdbMovieId), "detail missing provider id inherits listing");
        check(
                !TvDetailHost.sameEdition(partial, video("tmdb_series_id:27205"))
                        && !TvDetailHost.sameEdition(partial, video("tmdb_movie_id:7")),
                "same title and year cannot override conflicting movie or show ids");
        Cms.Video other = video("vod_tag:'电影'");
        TvDetailHost.mergeListingFallback(other, video(MOVIE), false);
        check(other.tmdbMovieId.isEmpty(), "switching sources cannot inherit the last provider id");
        check(
                TvRatingLookup.Target.from(video("tmdb_movie_id:27205,tmdb_series_id:27205"))
                        == null,
                "conflicting typed ids fail closed");
        TvRatingLookup.Transport both =
                (url, auth) -> {
                    if (url.startsWith("https://api.themoviedb.org/3/")) {
                        check(TOKEN.equals(auth) && !url.contains(TOKEN), "Bearer is header only");
                        if (url.contains("/search/multi?")) {
                            check(
                                    url.contains("query=%E7%9B%97%E6%A2%A6%E7%A9%BA%E9%97%B4"),
                                    "UTF-8 search");
                            return new JSONObject(
                                    "{results:[{id:123,title:'盗梦空间',media_type:'movie',"
                                            + "release_date:'2009-01-01'},{id:27205,title:'盗梦空间',media_type:'movie',"
                                            + "release_date:'2010-07-01'},{id:1,media_type:'person',name:'盗梦空间'}]}");
                        }
                        check(url.contains("/movie/27205?language=zh-CN"), "TMDB film endpoint");
                        return new JSONObject(FILM);
                    }
                    check(
                            url.equals("https://api.mdblist.com/tmdb/movie/27205?apikey=synthetic")
                                    && auth.isEmpty(),
                            "independent MDBList authentication and id namespace");
                    return new JSONObject(LIST);
                };
        TvRatingLookup lookup = new TvRatingLookup(policy, both);
        TvRatingLookup.Result direct = lookup.lookup(movie);
        check(
                direct.tmdb == 8.372 && LABEL.equals(direct.playerLabel()),
                "precision retained, direct TMDB beats indirect 83, critic beats audience");
        for (String fields : new String[] {"vod_tag:'电影'", "vod_tmdb_id:27205"}) {
            check(
                    LABEL.equals(
                            lookup.lookup(TvRatingLookup.Target.from(video(fields))).playerLabel()),
                    "fallback by exact title + year, including untyped id");
        }
        TvRatingLookup.Target series =
                TvRatingLookup.Target.from(video("media_type:'show',vod_tmdb_id:27205"));
        JSONObject proxy = config(true, true);
        proxy.getJSONObject("tmdb")
                .put("apiProxy", "https://ratings.invalid/test/3/")
                .put("apiKey", "fixture-legacy-api")
                .put("language", "zh-TW");
        TvRatingLookup seriesClient =
                new TvRatingLookup(
                        TvWebsiteMetadata.read(proxy),
                        (url, auth) -> {
                            check(auth.isEmpty(), "v3 key does not become a Bearer token");
                            if (url.startsWith("https://ratings.invalid/")) {
                                check(
                                        url.equals(
                                                "https://ratings.invalid/test/3/tv/27205?language=zh-TW&api_key=fixture-legacy-api"),
                                        "v3 proxy prefix appears once");
                                return new JSONObject(
                                        "{id:27205,type:'Scripted',vote_average:7.18}");
                            }
                            check(
                                    url.equals(
                                            "https://api.mdblist.com/tmdb/show/27205?apikey=synthetic"),
                                    "MDBList show path uses neither TV nor TMDB proxy");
                            return new JSONObject(
                                    "{id:999,type:'show',tmdb_id:27205,score:75,"
                                            + "ratings:[{source:'tomatoes',value:0}]}");
                        });
        TvRatingLookup.Cache cache = new TvRatingLookup.Cache();
        check(LABEL.equals(cache.get(movie, lookup).playerLabel()), "cache film");
        check(
                "TMDB 7.2   MDBList 75   烂番茄 0%"
                        .equals(cache.get(series, seriesClient).playerLabel()),
                "same numeric id from show cannot collide with film");
        TvWebsiteMetadata onlyMdb = TvWebsiteMetadata.read(config(false, true));
        TvRatingLookup.Result fallback = new TvRatingLookup(onlyMdb, both).lookup(movie);
        check(
                fallback.tmdb == 8.3 && fallback.mdb == 86 && fallback.rotten == 86,
                "MDBList-only supports normalized TMDB fallback");
        TvRatingLookup.Result fromSearch =
                new TvRatingLookup(
                                onlyMdb,
                                (url, auth) -> {
                                    if (url.contains("/search/movie?")) {
                                        check(
                                                url.contains("&year=2010"),
                                                "MDBList title/year search");
                                        return new JSONObject(
                                                "{search:[{id:11,imdb_id:'tt1375666',title:'盗梦空间',"
                                                        + "type:'movie',year:2010}]}");
                                    }
                                    check(
                                            url.contains("/imdb/movie/tt1375666?"),
                                            "search result IMDb route, not MDBList id");
                                    return new JSONObject(LIST);
                                })
                        .lookup(TvRatingLookup.Target.from(video("vod_tag:'电影'")));
        check(fromSearch.mdb == 86, "MDBList without preexisting provider ids");
        TvRatingLookup.Result found =
                new TvRatingLookup(
                                policy,
                                (url, auth) -> {
                                    if (url.contains("/find/tt1375666?external_source=imdb_id"))
                                        return new JSONObject(
                                                "{movie_results:[{id:27205}],tv_results:[]}");
                                    return both.get(url, auth);
                                })
                        .lookup(TvRatingLookup.Target.from(video("vod_imdb_id:'tt1375666'")));
        check(LABEL.equals(found.playerLabel()), "IMDb resolution through TMDB find");
        TvWebsiteMetadata onlyTmdb = TvWebsiteMetadata.read(config(true, false));
        check(
                "TMDB 8.4".equals(new TvRatingLookup(onlyTmdb, both).lookup(movie).playerLabel()),
                "TMDB-only with disabled MDBList");
        check(
                new TvRatingLookup(
                                        policy,
                                        (url, auth) -> {
                                            if (url.contains("themoviedb.org"))
                                                throw new IOException();
                                            return new JSONObject(LIST);
                                        })
                                .lookup(movie)
                                .rotten
                        == 86,
                "TMDB outage independent of MDBList");
        check(
                new TvRatingLookup(
                                        policy,
                                        (url, auth) -> {
                                            if (url.contains("mdblist.com"))
                                                throw new IOException();
                                            return new JSONObject(FILM);
                                        })
                                .lookup(movie)
                                .tmdb
                        == 8.372,
                "MDBList outage independent of TMDB");
        JSONObject flags = config(true, true);
        flags.getJSONObject("ratings").put("tmdb", false).put("mdblist", false);
        check(
                "烂番茄 86%"
                        .equals(
                                new TvRatingLookup(
                                                TvWebsiteMetadata.read(flags),
                                                (url, auth) -> {
                                                    check(
                                                            url.contains("mdblist.com"),
                                                            "disabled TMDB makes no call");
                                                    return new JSONObject(LIST);
                                                })
                                        .lookup(movie)
                                        .playerLabel()),
                "critic-only managed visibility");
        flags.getJSONObject("ratings").put("rotten", false);
        check(
                new TvRatingLookup(
                                TvWebsiteMetadata.read(flags),
                                (url, auth) -> {
                                    throw new AssertionError("unexpected lookup");
                                })
                        .lookup(movie)
                        .playerLabel()
                        .isEmpty(),
                "all three disabled");
        flags.getJSONObject("ratings").put("rotten", "true");
        try {
            TvWebsiteMetadata.read(flags);
            throw new AssertionError("bad switch accepted");
        } catch (IOException expected) {
            ++checks;
        }
        for (String bad :
                new String[] {
                    "{type:'show',score:91}",
                    "{tmdb_id:7,score:91}",
                    "{year:2009,score:91}",
                    "{score:500,ratings:[{source:'tomatoesaudience',value:99}]}"
                }) {
            check(
                    new TvRatingLookup(onlyMdb, (url, auth) -> new JSONObject(bad))
                            .lookup(movie)
                            .playerLabel()
                            .isEmpty(),
                    "wrong type, id, year, audience or range");
        }
        check(
                new TvRatingLookup(
                                policy,
                                (url, auth) -> {
                                    check(url.contains("search/multi"), "no ambiguous detail call");
                                    return new JSONObject(
                                            "{results:[{id:1,media_type:'movie',title:'盗梦空间',year:2010},"
                                                    + "{id:2,media_type:'tv',name:'盗梦空间',year:2010}]}");
                                })
                        .lookup(TvRatingLookup.Target.from(video("vod_tag:''")))
                        .playerLabel()
                        .isEmpty(),
                "ambiguous same-year film/show suppressed");
        check(
                new TvRatingLookup(
                                policy,
                                (url, auth) -> {
                                    check(
                                            url.contains("search/multi"),
                                            "no unqualified guesses across pages");
                                    return new JSONObject(
                                            "{total_pages:2,results:[{id:1,media_type:'movie',title:'盗梦空间'}]}");
                                })
                        .lookup(new TvRatingLookup.Target("", "", "", "盗梦空间", ""))
                        .playerLabel()
                        .isEmpty(),
                "incomplete title-only search suppressed");
        check(
                new TvRatingLookup(
                                onlyTmdb,
                                (url, auth) -> new JSONObject("{id:777,vote_average:9.9}"))
                        .lookup(movie)
                        .playerLabel()
                        .isEmpty(),
                "wrong detail id suppressed");
    }

    static void mdbSearchChecks() throws Exception {
        TvWebsiteMetadata onlyMdb = TvWebsiteMetadata.read(config(false, true));
        String fields = "type_name:'电影',vod_class:'动作,科幻',vod_en:'Inception'";
        Cms.Video listing = video(fields);
        Cms.Video detail = video("vod_class:'动作,科幻'");
        TvDetailHost.mergeListingFallback(detail, listing);
        TvRatingLookup.Target item = TvRatingLookup.Target.from(detail);
        check(
                "movie".equals(item.type)
                        && "Inception".equals(item.originalTitle)
                        && "动作,科幻".equals(detail.genre),
                "category survives genre and detail merge");
        check(
                !item.key().equals(TvRatingLookup.Target.from(video("type_name:'电影'")).key()),
                "title-only cache cannot hide a later original-title match");
        Cms.Video nextSource = video("vod_class:'动作'");
        TvDetailHost.mergeListingFallback(nextSource, listing, false);
        check(
                nextSource.ratingOriginalTitle.isEmpty() && nextSource.ratingType.isEmpty(),
                "foreign title never inherited on source change");
        Cms.Video conflicting = video("type_name:'剧集'");
        TvDetailHost.mergeListingFallback(conflicting, listing);
        check(conflicting.ratingOriginalTitle.isEmpty(), "different category cannot inherit title");
        String chinese =
                "https://api.mdblist.com/search/movie?query=%E7%9B%97%E6%A2%A6%E7%A9%BA%E9%97%B4&year=2010&apikey=synthetic";
        String english =
                "https://api.mdblist.com/search/movie?query=Inception&year=2010&apikey=synthetic";
        String film = "https://api.mdblist.com/tmdb/movie/27205?apikey=synthetic";
        AtomicInteger calls = new AtomicInteger();
        TvRatingLookup client =
                new TvRatingLookup(
                        onlyMdb,
                        (url, auth) -> {
                            int n = calls.incrementAndGet();
                            check(auth.isEmpty(), "MDBList-only transport");
                            if (n == 1) {
                                check(
                                        chinese.equals(url),
                                        "CMS category restricts search to movie");
                                return new JSONObject("{search:[],total:0}");
                            }
                            if (n == 2) {
                                check(
                                        english.equals(url),
                                        "safe original title retry with release year");
                                return new JSONObject(
                                        "{search:["
                                                + "{title:'Inception: Making Of',type:'movie',year:2010,ids:{tmdbid:11}},"
                                                + "{title:'Inception',type:'movie',year:2010,ids:{tmdbid:27205,imdbid:'tt1375666'}},"
                                                + "{title:'Inception Extras',type:'movie',year:2010,ids:{tmdbid:12}}],total:3}");
                            }
                            check(
                                    n == 3 && film.equals(url),
                                    "ids.tmdbid lookup skips same-year companion titles");
                            return new JSONObject(LIST);
                        });
        check(
                "TMDB 8.3   MDBList 86   烂番茄 86%".equals(client.lookup(item).playerLabel())
                        && calls.get() == 3,
                "MDBList-only ratings after translated title misses");
        for (String id : new String[] {"vod_tmdb_id:27205", "vod_imdb_id:'tt1375666'"}) {
            String expected =
                    id.startsWith("vod_tmdb")
                            ? film
                            : "https://api.mdblist.com/imdb/movie/tt1375666?apikey=synthetic";
            TvRatingLookup direct =
                    new TvRatingLookup(
                            onlyMdb,
                            (url, auth) -> {
                                check(
                                        expected.equals(url),
                                        "explicit provider id bypasses both searches");
                                return new JSONObject(LIST);
                            });
            check(
                    direct.lookup(TvRatingLookup.Target.from(video(fields + "," + id))).mdb == 86,
                    "typed direct score");
        }
        TvRatingLookup show =
                new TvRatingLookup(
                        onlyMdb,
                        (url, auth) -> {
                            if (url.contains("/search/show?"))
                                return new JSONObject(
                                        "{total:1,search:[{title:'盗梦空间',year:2010,type:'show',ids:{imdbid:'tt9876543'}}]}");
                            check(
                                    url.contains("/imdb/show/tt9876543?"),
                                    "ids.imdbid and show endpoint");
                            return new JSONObject("{type:'show',ids:{imdb:'tt9876543'},score:70}");
                        });
        check(
                show.lookup(TvRatingLookup.Target.from(video("type_name:'电视剧',vod_class:'动作'"))).mdb
                        == 70,
                "television category preserved independently");
        for (String invalid :
                new String[] {
                    "daomengkongjian",
                    "Daomengkongjian",
                    "Dao Meng Kong Jian",
                    "DaoMengKongJian",
                    "Daomeng-kongjian",
                    "DMKJ",
                    "https://site.invalid/title",
                    "Inception?token=private",
                    "Inception%3Fkey%3Dprivate",
                    "Inception&code=private",
                    "Inception Bearer private",
                    "Inception Cookie private",
                    "Inception\\nPrivate"
                }) {
            TvRatingLookup.Target unsafe =
                    TvRatingLookup.Target.from(
                            video("type_name:'电影',vod_class:'动作',vod_en:'" + invalid + "'"));
            check(unsafe.originalTitle.isEmpty(), "unusable or sensitive slug discarded");
            new TvRatingLookup(
                            onlyMdb,
                            (url, auth) -> {
                                check(chinese.equals(url), "unusable slug never leaves the CMS");
                                return new JSONObject("{search:[],total:0}");
                            })
                    .lookup(unsafe);
        }
        check(
                "Inception"
                        .equals(
                                TvRatingLookup.Target.from(
                                                video(
                                                        "original_title:'Inception',vod_en:'daomengkongjian'"))
                                        .originalTitle),
                "explicit original title preferred over slug");
        TvRatingLookup noGuess =
                new TvRatingLookup(
                        onlyMdb,
                        (url, auth) -> {
                            if (chinese.equals(url)) return new JSONObject("{search:[],total:0}");
                            check(english.equals(url), "no unrelated detail request");
                            return new JSONObject(
                                    "{total:3,search:["
                                            + "{title:'Inception',year:2009,type:'movie',ids:{tmdbid:1}},"
                                            + "{title:'Inception',year:2010,type:'show',ids:{tmdbid:2}},"
                                            + "{title:'Inception II',year:2010,type:'movie',ids:{tmdbid:3}}]}");
                        });
        check(noGuess.lookup(item).playerLabel().isEmpty(), "foreign title never relaxes identity");
        Cms.Video noYear = video(fields);
        noYear.year = "";
        AtomicInteger onlyPrimary = new AtomicInteger();
        TvRatingLookup missing =
                new TvRatingLookup(
                        onlyMdb,
                        (url, auth) -> {
                            check(
                                    !url.contains("Inception"),
                                    "unqualified original-title lookup blocked");
                            onlyPrimary.incrementAndGet();
                            return new JSONObject("{search:[],total:0}");
                        });
        missing.lookup(TvRatingLookup.Target.from(noYear));
        missing.lookup(TvRatingLookup.Target.from(video("vod_en:'Inception'")));
        check(onlyPrimary.get() == 2, "missing year or type makes exactly one lookup per target");
    }

    static void bindingChecks() throws Exception {
        MainActivity host = new MainActivity();
        CloudTvTvStation station = CloudTvTvStation.of(host);
        Thread ui = Thread.currentThread();
        AtomicInteger requests = new AtomicInteger();
        OkHttpClient synthetic =
                new OkHttpClient.Builder()
                        .addInterceptor(
                                chain -> {
                                    Request req = chain.request();
                                    check(Thread.currentThread() != ui, "HTTP runs off UI");
                                    boolean tmdb = "api.themoviedb.org".equals(req.url().host());
                                    if (tmdb)
                                        check(
                                                ("Bearer " + TOKEN)
                                                        .equals(req.header("Authorization")),
                                                "real OkHttp TMDB header");
                                    else
                                        check(
                                                req.header("Authorization") == null
                                                        && "api.mdblist.com"
                                                                .equals(req.url().host())
                                                        && "synthetic"
                                                                .equals(
                                                                        req.url()
                                                                                .queryParameter(
                                                                                        "apikey")),
                                                "MDBList transport");
                                    requests.incrementAndGet();
                                    return new Response.Builder()
                                            .protocol(Protocol.HTTP_1_1)
                                            .request(req)
                                            .code(200)
                                            .message("fixture")
                                            .body(ResponseBody.create(null, tmdb ? FILM : LIST))
                                            .build();
                                })
                        .build();
        Field f = TvTmdbArtworkClient.class.getDeclaredField("tmdbOkClient");
        f.setAccessible(true);
        f.set(null, synthetic);
        View anchor = new View();
        String[] text = {""};
        TvRatingBinding binding =
                new TvRatingBinding(
                        host,
                        anchor,
                        (b, result) -> {
                            check(Thread.currentThread() == ui, "display only on UI");
                            text[0] = result.playerLabel();
                        });
        try {
            Cms.Video item = video(MOVIE);
            binding.bind(item);
            anchor.attach();
            check(text[0].isEmpty() && requests.get() == 0, "direct entry before device settings");
            station.profile = TvWebsiteMetadata.read(config(true, true));
            TvRatingBinding.refresh(host);
            host.awaitWorker();
            host.ui.drain();
            check(
                    LABEL.equals(text[0]) && requests.get() == 2,
                    "late settings populate direct playback");
            anchor.detach();
            anchor.attach();
            host.awaitWorker();
            host.ui.drain();
            check(
                    LABEL.equals(text[0]) && requests.get() == 2,
                    "back and reattach uses warm results");
            TvRatingBinding.refresh(host);
            host.awaitWorker();
            check(requests.get() == 4, "manual refresh replaces even a matching 304 cache");
            binding.bind(video("tmdb_movie_id:7,tmdb_series_id:19"));
            host.ui.drain();
            check(text[0].isEmpty(), "late film callback ignored after rebinding");
            binding.bind(item);
            host.awaitWorker();
            anchor.detach();
            host.ui.drain();
            check(text[0].isEmpty(), "detached callback ignored");
            station.profile = TvWebsiteMetadata.read(config(true, false));
            anchor.attach();
            host.awaitWorker();
            host.ui.drain();
            check(
                    "TMDB 8.4".equals(text[0]) && requests.get() == 5,
                    "new policy at same revision clears cached MDBList");
            TvRatingBinding.refresh(host);
            host.awaitWorker();
            ++station.generation;
            station.profile = TvWebsiteMetadata.EMPTY;
            host.ui.drain();
            check(text[0].isEmpty(), "old account cannot populate the next generation");
        } finally {
            host.artwork.shutdownNow();
        }
    }

    static String source(String name) throws Exception {
        return new String(
                Files.readAllBytes(
                        Paths.get("android-tv/src/main/java/com/cloud/movie/tv/" + name + ".java")),
                "UTF-8");
    }

    public static void main(String[] args) throws Exception {
        lookupChecks();
        mdbSearchChecks();
        bindingChecks();
        check(
                source("PlaybackController").contains("new PlayerChrome(")
                        && source("PlayerChrome").contains("result.playerLabel()")
                        && source("PlayerChrome").contains("!live && video != null"),
                "VOD only player binding");
        check(
                source("TvV17DetailScreen").contains("ratingBinding.bind(resolvedVideo)")
                        && source("MiniDetails").contains("DetailScreen.buildRatingAndCastRow(")
                        && source("DetailScreen").contains("TvRatingBinding.row(")
                        && source("MobileDetailScreen").contains("ratings.bind(v)"),
                "primary, compact and compatibility details wired");
        System.out.println(
                "PASS "
                        + checks
                        + " TV website rating checks, synthetic HTTP and JVM view lifecycle");
    }
}

final class MainActivity extends android.content.Context {
    final ExecutorService artwork = Executors.newSingleThreadExecutor();
    final android.os.Handler ui = new android.os.Handler();

    boolean isFinishing() {
        return false;
    }

    boolean isDestroyed() {
        return false;
    }

    void awaitWorker() throws Exception {
        artwork.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }
}

final class CloudTvTvStation {
    static final CloudTvTvStation INSTANCE = new CloudTvTvStation();

    static CloudTvTvStation of(android.content.Context ignored) {
        return INSTANCE;
    }

    volatile TvWebsiteMetadata profile = TvWebsiteMetadata.EMPTY;
    volatile long generation;

    long generation() {
        return generation;
    }

    TvWebsiteMetadata metadata() {
        return profile;
    }
}
