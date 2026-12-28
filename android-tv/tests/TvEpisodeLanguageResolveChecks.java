package com.cloud.movie.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real resolve/cache/source parsing; only Android context and the TMDB network boundary are fake. */
public final class TvEpisodeLanguageResolveChecks {
    private static int passed;

    private static void expect(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        passed++;
    }

    private static Cms.Video video(String id) {
        Cms.Video video = new Cms.Video();
        video.id = "fixture-" + id;
        video.title = "Language fixture " + id;
        video.tmdbSeriesId = id;
        return video;
    }

    private static TvEpisodeMetadata resolve(MainActivity a, Cms.Video video) throws Exception {
        Cms.Site site = new Cms.Site();
        site.key = "fixture";
        site.api = "https://media.example.invalid/api";
        Cms.Episode ep = new Cms.Episode();
        ep.name = "S00E01";
        ep.url = "https://media.example.invalid/episode.mp4";
        ep.details = new JSONObject().put("season_number", 0).put("episode_number", 1);
        return TvEpisodeMetadata.resolve(a, site, video, ep, null);
    }

    private static MainActivity english(File root, String id) throws Exception {
        MainActivity a = new MainActivity(new File(root, id));
        TvTmdbArtworkClient.calls.clear();
        TvTmdbArtworkClient.profile = profile("en-US");
        TvTmdbArtworkClient.mode = "complete";
        TvEpisodeMetadata english = resolve(a, video(id));
        expect(
                english.overview.equals("English episode plot")
                        && english.stillUrl.endsWith("/english.jpg")
                        && TvTmdbArtworkClient.calls.equals(Collections.singletonList("en-US")),
                "first English lookup really resolves and persists a complete English episode");
        return a;
    }

    static TvWebsiteMetadata profile(String language) throws Exception {
        return TvWebsiteMetadata.read(
                new JSONObject()
                        .put("schemaVersion", 1)
                        .put("revision", 1)
                        .put(
                                "tmdb",
                                new JSONObject()
                                        .put("mode", "enabled")
                                        .put("apiKey", "fixture-key-not-a-secret")
                                        .put("language", language)));
    }

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        MainActivity a = english(root, "8101");
        TvTmdbArtworkClient.profile = profile("zh-TW");
        TvEpisodeMetadata traditional = resolve(a, video("8101"));
        expect(
                TvTmdbArtworkClient.calls.size() == 2
                        && TvTmdbArtworkClient.calls.get(1).equals("zh-TW")
                        && traditional.overview.equals("繁體劇情")
                        && traditional.stillUrl.endsWith("/traditional.jpg"),
                "a complete English cache must not suppress the first traditional lookup");
        TvEpisodeMetadata repeated = resolve(a, video("8101"));
        expect(
                TvTmdbArtworkClient.calls.size() == 2 && repeated.overview.equals("繁體劇情"),
                "a fresh complete selected-language cache still avoids another lookup");

        a = english(root, "8102");
        TvTmdbArtworkClient.profile = profile("zh-TW");
        TvTmdbArtworkClient.mode = "failure";
        TvEpisodeMetadata fallback = resolve(a, video("8102"));
        expect(
                TvTmdbArtworkClient.calls.size() == 2
                        && TvTmdbArtworkClient.calls.get(1).equals("zh-TW")
                        && fallback.overview.equals("English episode plot")
                        && fallback.stillUrl.endsWith("/english.jpg"),
                "failed selected-language lookup retains the verified English fallback");

        a = english(root, "8103");
        TvTmdbArtworkClient.profile = profile("zh-TW");
        TvTmdbArtworkClient.mode = "partial";
        TvEpisodeMetadata partial = resolve(a, video("8103"));
        expect(
                TvTmdbArtworkClient.calls.size() == 2
                        && partial.overview.equals("繁體劇情")
                        && partial.stillUrl.endsWith("/english.jpg"),
                "successful selected-language text can fill its missing artwork from English");

        a = english(root, "8104");
        Cms.Video fourth = video("8104");
        TvPublicEpisodeCache cache =
                new TvPublicEpisodeCache(
                        a.getCacheDir(),
                        () -> true,
                        fourth,
                        Collections.singletonList(fourth.title),
                        0,
                        1);
        cache.save("tmdb", "zh-TW", "8104", 0, TvEpisodeMetadata.EMPTY.fill("", "先前不完整的繁體劇情", ""));
        TvTmdbArtworkClient.profile = profile("zh-TW");
        TvTmdbArtworkClient.mode = "complete";
        TvEpisodeMetadata refreshed = resolve(a, fourth);
        expect(
                TvTmdbArtworkClient.calls.size() == 2
                        && refreshed.overview.equals("繁體劇情")
                        && refreshed.stillUrl.endsWith("/traditional.jpg"),
                "an incomplete selected-language row plus complete English still attempts the selected language");
        a = english(root, "8105");
        Cms.Video fifth = video("8105");
        cache =
                new TvPublicEpisodeCache(
                        a.getCacheDir(),
                        () -> true,
                        fifth,
                        Collections.singletonList(fifth.title),
                        0,
                        1);
        cache.save("tmdb", "zh-TW", "8105", 0, TvEpisodeMetadata.EMPTY.fill("", "先前不完整的繁體劇情", ""));
        TvTmdbArtworkClient.profile = profile("zh-TW");
        TvTmdbArtworkClient.mode = "failure";
        TvEpisodeMetadata retained = resolve(a, fifth);
        expect(
                TvTmdbArtworkClient.calls.size() == 2
                        && retained.overview.equals("先前不完整的繁體劇情")
                        && retained.stillUrl.endsWith("/english.jpg"),
                "an outage keeps partial selected-language text and fills only its missing English artwork");
        System.out.println(
                "TV real resolve language checks: " + passed + " passed; no network or device");
    }
}

class MainActivity extends Context {
    boolean privateMode, switchingPrivacy;
    final SharedPreferences prefs;
    private final File cache;

    MainActivity(File cache) {
        this.cache = cache;
        prefs =
                (SharedPreferences)
                        Proxy.newProxyInstance(
                                SharedPreferences.class.getClassLoader(),
                                new Class<?>[] {SharedPreferences.class},
                                (proxy, method, args) -> {
                                    if (method.getName().startsWith("get")
                                            && args != null
                                            && args.length == 2) return args[1];
                                    if (method.getName().equals("contains")) return false;
                                    throw new AssertionError(
                                            "unexpected Android preference operation: "
                                                    + method.getName());
                                });
    }

    public File getCacheDir() {
        return cache;
    }

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return prefs;
    }
}

final class TvTmdbArtworkClient {
    static final String DEFAULT_IMAGE_BASE = "https://image.tmdb.org";
    static TvWebsiteMetadata profile;
    static String mode;
    static final List<String> calls = new ArrayList<>();

    static TvWebsiteMetadata website(Context ctx) {
        return profile;
    }

    static boolean hasValidApiKey(Context ctx) {
        return true;
    }

    static String getApiBaseUrl(Context ctx) {
        return "https://metadata.example.invalid";
    }

    static String getImageBaseUrl(Context ctx) {
        return DEFAULT_IMAGE_BASE;
    }

    static String stripSeasonQualifier(String title) {
        return title;
    }

    static okhttp3.OkHttpClient getTmdbOkHttpClient() {
        throw new AssertionError("unexpected real HTTP fallback");
    }

    static JSONObject requestEpisodeMetadata(Context ctx, String path, String language)
            throws Exception {
        calls.add(language);
        if (mode.equals("failure")) throw new IOException("controlled metadata outage");
        String id = path.split("/")[2];
        boolean english = language.equals("en-US");
        JSONObject episode =
                new JSONObject()
                        .put("show_id", id)
                        .put("season_number", 0)
                        .put("episode_number", 1)
                        .put("name", english ? "English title" : "繁體標題")
                        .put("overview", english ? "English episode plot" : "繁體劇情");
        if (!mode.equals("partial") || english)
            episode.put("still_path", english ? "/english.jpg" : "/traditional.jpg");
        return new JSONObject()
                .put("season_number", 0)
                .put("episodes", new JSONArray().put(episode));
    }
}
