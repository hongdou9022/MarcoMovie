package com.cloud.movie;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/** Synthetic website metadata only. No network, Android device, or user preferences. */
public final class MobileLibraryMetadataChecks {
    private static int passed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        passed++;
    }

    private static MobileWebsiteMetadata profile(String language) throws Exception {
        return MobileWebsiteMetadata.read(
                new JSONObject()
                        .put("schemaVersion", 1)
                        .put("revision", 3)
                        .put(
                                "tmdb",
                                new JSONObject()
                                        .put("mode", "enabled")
                                        .put("apiKey", "fixture-metadata-key-123")
                                        .put("language", language))
                        .put("mdblist", new JSONObject().put("mode", "disabled"))
                        .put(
                                "ratings",
                                new JSONObject()
                                        .put("managed", true)
                                        .put("douban", true)
                                        .put("tmdb", true)
                                        .put("mdblist", false)
                                        .put("rotten", false)));
    }

    private static Cms.Video video(int index) {
        Cms.Video row = new Cms.Video();
        row.id = "fixture-" + index;
        row.title = "English title " + index;
        row.poster = "https://images.example.invalid/" + index + ".jpg";
        row.remarks = "complete";
        row.year = "2026";
        row.area = "US";
        row.genre = "drama";
        row.description = "English whole-work synopsis " + index;
        row.actor = "Actor " + index;
        row.director = "Director " + index;
        row.action = "detail";
        row.tag = "movie";
        row.doubanScore = "8.0";
        row.doubanId = "douban-" + index;
        row.tmdbSeriesId = "";
        row.tmdbMovieId = String.valueOf(index + 1);
        return row;
    }

    private static List<Cms.Video> rows() {
        List<Cms.Video> result = new ArrayList<>();
        for (int i = 0; i < 6; i++) result.add(video(i));
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void visibleCachePolicy() throws Exception {
        Field field = MobileCuratedDiscovery.class.getDeclaredField("CACHE");
        field.setAccessible(true);
        Map<String, MobileCuratedDiscovery.CacheEntry> cache =
                (Map<String, MobileCuratedDiscovery.CacheEntry>) field.get(null);
        MobileCuratedDiscovery.ModuleSpec studio = MobileCuratedDiscovery.moduleById("marvel");
        MobileCuratedDiscovery.ModuleSpec chart =
                MobileCuratedDiscovery.moduleById("weekly_trending");
        MobileCuratedDiscovery.CacheEntry oldStudio = cache.get(studio.id);
        MobileCuratedDiscovery.CacheEntry oldChart = cache.get(chart.id);
        List<Cms.Video> englishRows = rows(), traditionalRows = rows();
        traditionalRows.get(0).title = "繁體中文片名";
        traditionalRows.get(0).description = "繁體中文作品簡介";
        MobileCuratedDiscovery.CacheEntry english =
                new MobileCuratedDiscovery.CacheEntry(100L, englishRows, "en-US");
        MobileCuratedDiscovery.CacheEntry traditional =
                new MobileCuratedDiscovery.CacheEntry(100L, traditionalRows, "zh-TW");
        try {
            check(
                    MobileCuratedDiscovery.displayModule(studio, english, true, "en-US")
                            == englishRows,
                    "display uses authorized current-language studio text");
            check(
                    MobileCuratedDiscovery.displayModule(studio, english, true, "zh-TW")
                            == studio.seedItems,
                    "display falls back locally when the website changes language");
            check(
                    MobileCuratedDiscovery.displayModule(studio, english, false, "en-US")
                            == studio.seedItems,
                    "disabled metadata displays the bundled catalog without a fetch");
            check(
                    MobileCuratedDiscovery.displayModule(studio, null, true, "en-US")
                            == studio.seedItems,
                    "cache miss displays the bundled catalog without a fetch");
            cache.put(studio.id, english);
            check(
                    MobileCuratedDiscovery.peekModule(studio) == studio.seedItems
                            && MobileCuratedDiscovery.peekById(studio.id) == studio.seedItems,
                    "no-context studio display never exposes a cached account language");
            check(
                    cache.get(studio.id) == english,
                    "no-context internal peek does not evict an active account cache");
            check(
                    MobileCuratedDiscovery.peekModule(studio, true, "en-US") == englishRows,
                    "real cache read accepts English while website selects English");
            check(
                    MobileCuratedDiscovery.peekModule(studio, true, "zh-TW") == studio.seedItems
                            && !cache.containsKey(studio.id),
                    "real cache read evicts English before displaying Traditional Chinese offline");
            check(
                    MobileCuratedDiscovery.peekModule(studio, true, "en-US") == studio.seedItems,
                    "switching back offline cannot resurrect the evicted English cache");
            cache.put(studio.id, english);
            check(
                    MobileCuratedDiscovery.peekModule(studio, false, "en-US") == studio.seedItems
                            && !cache.containsKey(studio.id),
                    "real cache read evicts studio additions when metadata is disabled");
            cache.put(studio.id, english);
            check(
                    MobileCuratedDiscovery.peekModule((MainActivity) null, studio)
                                    == studio.seedItems
                            && !cache.containsKey(studio.id),
                    "context entry with no authorized metadata applies the same local policy");
            cache.put(studio.id, traditional);
            check(
                    MobileCuratedDiscovery.peekModule(studio, true, "zh-TW") == traditionalRows,
                    "new Traditional Chinese cache becomes visible after replacement");
            cache.put(studio.id, new MobileCuratedDiscovery.CacheEntry(100L, englishRows));
            check(
                    MobileCuratedDiscovery.peekModule(studio, true, "zh-CN") == studio.seedItems
                            && !cache.containsKey(studio.id),
                    "untagged legacy studio text is not guessed to be Simplified Chinese");
            cache.put(chart.id, english);
            check(
                    MobileCuratedDiscovery.peekModule(chart, false, "zh-TW") == englishRows
                            && cache.get(chart.id) == english,
                    "public chart caches remain independent of website metadata policy");
            check(
                    MobileCuratedDiscovery.moduleUpdated(english, traditional),
                    "same timestamp and row count still notify for a language replacement");
            check(
                    MobileCuratedDiscovery.moduleUpdated(english, null)
                            && MobileCuratedDiscovery.moduleUpdated(null, traditional),
                    "eviction and insertion notify a visible policy change");
            check(
                    !MobileCuratedDiscovery.moduleUpdated(english, english)
                            && !MobileCuratedDiscovery.moduleUpdated(null, null),
                    "unchanged cache identity does not issue another notification");
        } finally {
            if (oldStudio == null) cache.remove(studio.id);
            else cache.put(studio.id, oldStudio);
            if (oldChart == null) cache.remove(chart.id);
            else cache.put(chart.id, oldChart);
        }
    }

    private static String homepageFingerprint(List<Cms.Video> items) throws Exception {
        Method method =
                MobileCuratedSection.class.getDeclaredMethod(
                        "buildCuratedRenderFingerprint",
                        boolean.class,
                        boolean.class,
                        boolean.class,
                        List[].class);
        method.setAccessible(true);
        return (String)
                method.invoke(null, new Object[] {true, true, false, new List<?>[] {items}});
    }

    private static void visibleContentChanges() throws Exception {
        List<Cms.Video> original = rows();
        String initial = MobileCuratedDiscovery.moduleFingerprint(original);
        String initialHome = homepageFingerprint(original);
        check(
                initial.equals(MobileCuratedDiscovery.moduleFingerprint(rows()))
                        && initialHome.equals(homepageFingerprint(rows()))
                        && !MobileCuratedWallScreen.needsContentRefresh(initial, rows()),
                "equivalent row copies keep the current home and wall rendering");
        for (String field :
                new String[] {
                    "id",
                    "title",
                    "poster",
                    "remarks",
                    "year",
                    "area",
                    "genre",
                    "description",
                    "actor",
                    "director",
                    "action",
                    "tag",
                    "doubanScore",
                    "doubanId",
                    "tmdbSeriesId",
                    "tmdbMovieId"
                }) {
            List<Cms.Video> changed = rows();
            // The fifth item lies beyond the previous home fingerprint's four-row probe.
            Cms.Video fifth = changed.get(4);
            Cms.Video.class.getField(field).set(fifth, "新内容:" + field);
            check(
                    MobileCuratedWallScreen.needsContentRefresh(initial, changed),
                    "same-count wall redraw observes fifth-row " + field);
            check(
                    !initialHome.equals(homepageFingerprint(changed)),
                    "homepage fingerprint observes fifth-row " + field);
        }
        List<Cms.Video> shorter = rows();
        shorter.remove(shorter.size() - 1);
        check(
                MobileCuratedWallScreen.needsContentRefresh(initial, shorter),
                "wall redraw accepts fewer rows, including policy fallback");
        check(
                MobileCuratedWallScreen.needsContentRefresh(
                                initial, Collections.<Cms.Video>emptyList())
                        && !MobileCuratedWallScreen.needsContentRefresh(initial, null),
                "explicit empty result refreshes while absent result is ignored");
        List<Cms.Video> reordered = rows();
        Collections.swap(reordered, 0, 5);
        check(
                MobileCuratedWallScreen.needsContentRefresh(initial, reordered)
                        && !initialHome.equals(homepageFingerprint(reordered)),
                "same-size reordered content refreshes both consumers");
        // Resolved posters and metadata may update a retained Cms.Video instance in place.
        original.get(4).title = "繁體片名";
        original.get(4).description = "繁體整劇簡介";
        check(
                MobileCuratedWallScreen.needsContentRefresh(initial, original)
                        && !initialHome.equals(homepageFingerprint(original)),
                "saved fingerprints detect in-place localization without list replacement");
        Cms.Video first = video(0), second = video(0);
        first.id = "ab";
        first.title = "c";
        second.id = "a";
        second.title = "bc";
        check(
                !MobileCuratedDiscovery.moduleFingerprint(Collections.singletonList(first))
                        .equals(
                                MobileCuratedDiscovery.moduleFingerprint(
                                        Collections.singletonList(second))),
                "field lengths distinguish otherwise ambiguous concatenation");
        first = video(0);
        second = video(0);
        first.poster = "Aa";
        second.poster = "BB";
        check(
                first.poster.hashCode() == second.poster.hashCode()
                        && !MobileCuratedDiscovery.moduleFingerprint(
                                        Collections.singletonList(first))
                                .equals(
                                        MobileCuratedDiscovery.moduleFingerprint(
                                                Collections.singletonList(second))),
                "poster hash collisions cannot hide an image change");
        check(
                MobileCuratedDiscovery.moduleFingerprint(null)
                        .equals(
                                MobileCuratedDiscovery.moduleFingerprint(
                                        Collections.<Cms.Video>emptyList())),
                "null and empty module inputs are stable");
    }

    public static void main(String[] args) throws Exception {
        for (String language : new String[] {"zh-CN", "zh-TW", "en-US"}) {
            MobileWebsiteMetadata metadata = profile(language);
            String list = MobileCuratedDiscovery.studioPath("/discover/movie", metadata.language);
            String detail = MobileCuratedDiscovery.studioPath("/movie/87", metadata.language);
            check(
                    ("language=" + language).equals(new URI(list).getQuery())
                            && ("language=" + language).equals(new URI(detail).getQuery()),
                    "list and whole-work detail use the same website language: " + language);
            check("/movie/87".equals(new URI(detail).getPath()), "work ID is preserved");
            MobileCuratedDiscovery.CacheEntry cache =
                    new MobileCuratedDiscovery.CacheEntry(
                            1L, Collections.<Cms.Video>emptyList(), metadata.language);
            check(cache.inLanguage(metadata.language), "same-language cache stays reusable");
            for (String changed : new String[] {"zh-CN", "zh-TW", "en-US"}) {
                if (!changed.equals(language))
                    check(
                            !cache.inLanguage(changed),
                            "changed website language invalidates shelf cache");
            }
        }
        check(
                "/movie/87?language=zh-CN"
                                .equals(MobileCuratedDiscovery.studioPath("/movie/87", null))
                        && "/movie/87?language=zh-CN"
                                .equals(
                                        MobileCuratedDiscovery.studioPath(
                                                "/movie/87", "en-US&api_key=unexpected")),
                "absent or unrecognized metadata cannot add query parameters");
        check(
                !new MobileCuratedDiscovery.CacheEntry(1L, Collections.<Cms.Video>emptyList())
                        .inLanguage("zh-CN"),
                "legacy untagged cache must be refreshed");
        visibleCachePolicy();
        visibleContentChanges();
        System.out.println(
                "PASS mobile library metadata language and display (" + passed + " assertions)");
    }
}
