package com.cloud.movie;

import java.net.URI;
import java.util.Collections;
import org.json.JSONObject;

/** Synthetic website metadata only. No network, Android device, or user preferences. */
public final class MobileLibraryMetadataChecks {
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        passed++;
    }

    private static MobileWebsiteMetadata profile(String language) throws Exception {
        return MobileWebsiteMetadata.read(new JSONObject()
                .put("schemaVersion", 1).put("revision", 3)
                .put("tmdb", new JSONObject().put("mode", "enabled")
                        .put("apiKey", "fixture-metadata-key-123")
                        .put("language", language))
                .put("mdblist", new JSONObject().put("mode", "disabled"))
                .put("ratings", new JSONObject().put("managed", true)
                        .put("douban", true).put("tmdb", true)
                        .put("mdblist", false).put("rotten", false)));
    }

    public static void main(String[] args) throws Exception {
        for (String language : new String[] {"zh-CN", "zh-TW", "en-US"}) {
            MobileWebsiteMetadata metadata = profile(language);
            String list = MobileCuratedDiscovery.studioPath("/discover/movie", metadata.language);
            String detail = MobileCuratedDiscovery.studioPath("/movie/87", metadata.language);
            check(("language=" + language).equals(new URI(list).getQuery())
                            && ("language=" + language).equals(new URI(detail).getQuery()),
                    "list and whole-work detail use the same website language: " + language);
            check("/movie/87".equals(new URI(detail).getPath()), "work ID is preserved");
            MobileCuratedDiscovery.CacheEntry cache = new MobileCuratedDiscovery.CacheEntry(
                    1L, Collections.<Cms.Video>emptyList(), metadata.language);
            check(cache.inLanguage(metadata.language), "same-language cache stays reusable");
            for (String changed : new String[] {"zh-CN", "zh-TW", "en-US"}) {
                if (!changed.equals(language))
                    check(!cache.inLanguage(changed), "changed website language invalidates shelf cache");
            }
        }
        check("/movie/87?language=zh-CN".equals(MobileCuratedDiscovery.studioPath("/movie/87", null))
                        && "/movie/87?language=zh-CN".equals(
                                MobileCuratedDiscovery.studioPath("/movie/87", "en-US&api_key=unexpected")),
                "absent or unrecognized metadata cannot add query parameters");
        check(!new MobileCuratedDiscovery.CacheEntry(1L, Collections.<Cms.Video>emptyList())
                        .inLanguage("zh-CN"), "legacy untagged cache must be refreshed");
        System.out.println("PASS mobile library metadata language (" + passed + " assertions)");
    }
}
