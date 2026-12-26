package com.cloud.movie.tv;

import android.content.Context;

import com.pilipala.emby.EmbyAccounts;
import com.pilipala.emby.EmbyLibrary;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Descriptive media for one source episode. Never starts a playback session. */
final class TvEpisodeMetadata {
    final String title, overview, stillUrl, clipUrl;
    final List<String> frameUrls;
    final boolean temporarilyUnavailable;
    final String broadcastFacts;
    static final TvEpisodeMetadata EMPTY =
            new TvEpisodeMetadata("", "", "", "", Collections.<String>emptyList());
    private static final Pattern SPECIAL_ID =
            Pattern.compile(
                    "(?i)(?<![a-z0-9])S0+E0*([1-9][0-9]{0,3})(?![0-9a-z]|[-~至]\\s*(?:E)?[0-9])");
    private static final Pattern EPISODE_MARKER =
            Pattern.compile(
                    "(?i)(?:S[0-9]+E[0-9]+|(?:^|[^a-z0-9])EP?\\s*0*[1-9][0-9]*|第\\s*[一二两三四五六七八九十百零〇0-9]+\\s*[集话話]|(?:^|[^0-9])0*[1-9][0-9]{0,2}\\s*[集话話]|(?:^|[\\s._\\[【(-])0*[1-9][0-9]{0,2}\\.(?:4k|2160p|1080p|720p|hdr|dv|sdr|hevc|h265|x265|mp4|mkv|m4v|ts|avi|flv|webm)(?![a-z0-9])|(?:^|[\\s_\\[【(-])0*[1-9][0-9]{0,2}(?:[\\]】)]|\\.(?:mp4|mkv|m4v|ts|avi|flv|webm))?$)");
    private static final Pattern DOUBAN_DATE = Pattern.compile("([0-9]{4}-[01][0-9]-[0-3][0-9])");
    private static final Pattern DOUBAN_MINUTES = Pattern.compile("([1-9][0-9]{0,2})\\s*分钟");
    private static final Pattern TMDB_EMPTY_OVERVIEW =
            Pattern.compile(
                    "(?i)^(?:暂无.{0,12}简介|we don['’]t have an overview|no overview).*");
    private static final String DOUBAN_MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.40";
    private static volatile long tmdbWebUnreachableUntilMs = 0L;
    private static final Pattern PUBLIC_WEB_STILL =
            Pattern.compile(
                    "https?://(?:image|media)\\.themoviedb\\.org/t/p/[^\"'\\s<>]+(/[A-Za-z0-9_-]+\\.(?i:jpe?g|png|webp))");
    private static final Pattern PUBLIC_WEB_EP_HREF =
            Pattern.compile("/tv/([1-9][0-9]{0,9})/season/([0-9]{1,3})/episode/([1-9][0-9]{0,3})(?:[/?#\"']|$)");
    private static final Pattern PUBLIC_WEB_TV_PATH =
            Pattern.compile("/tv/([1-9][0-9]{0,9})(?:-[^/?#]+)?(?:\\?[^#]*)?");
    private static final Pattern COMBINED =
            Pattern.compile("(?i)(?:E|第)\\s*[0-9]+\\s*(?:[-~～至/、+]\\s*(?:E|第)?|E)\\s*[0-9]+");
    private static final Pattern EMBY_ITEM = Pattern.compile("/Videos/([A-Za-z0-9_-]+)/stream$");
    private static final Pattern YEAR = Pattern.compile("(?:19|20)[0-9]{2}");
    private static final Map<String, Timed> CACHE =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, Timed>(48, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, Timed> eldest) {
                            return size() > 48;
                        }
                    });
    private static final SingleFlight<JSONObject> REQUESTS = new SingleFlight<>();

    private static final class Timed {
        final JSONObject value;
        final long expires;

        Timed(JSONObject value, long lifetime) {
            this.value = value;
            expires = (System.nanoTime() / 1_000_000L) + lifetime;
        }
    }

    private TvEpisodeMetadata(
            String title, String overview, String stillUrl, String clipUrl, List<String> frames) {
        this(title, overview, stillUrl, clipUrl, frames, false, "");
    }

    private TvEpisodeMetadata(
            String title,
            String overview,
            String stillUrl,
            String clipUrl,
            List<String> frames,
            boolean temporarilyUnavailable,
            String broadcastFacts) {
        this.broadcastFacts = broadcastFacts;
        this.temporarilyUnavailable = temporarilyUnavailable;
        this.title = title;
        this.overview = overview;
        this.stillUrl = stillUrl;
        this.clipUrl = clipUrl;
        frameUrls = Collections.unmodifiableList(frames);
    }

    static String text(JSONObject item, String field) {
        if (item == null || !(item.opt(field) instanceof String)) return "";
        String value = item.optString(field).trim();
        return "null".equalsIgnoreCase(value) ? "" : value;
    }

    private static String url(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        try {
            URI uri = URI.create(raw);
            if (uri.getHost() != null
                    && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme())
                            || "http".equalsIgnoreCase(uri.getScheme()))) return raw;
        } catch (IllegalArgumentException ignored) {
        }
        return "";
    }

    private static String synopsis(String raw) {
        String cleaned =
                raw.replaceAll("<[^>]{1,512}>", " ")
                        .replace("&nbsp;", " ")
                        .replace("&amp;", "&")
                        .replaceAll("\\s+", " ")
                        .trim();
        return cleaned.length() > 1600 ? cleaned.substring(0, 1600) : cleaned;
    }

    static TvEpisodeMetadata fromSource(Cms.Episode ep) {
        if (ep == null || ep.details == null) return EMPTY;
        JSONObject obj = ep.details;
        String still = url(text(obj, "still_url"));
        if (still.isEmpty()) still = url(text(obj, "thumb"));
        if (still.isEmpty()) still = url(text(obj, "image"));
        if (still.isEmpty()) still = url(text(obj, "pic"));
        List<String> frames = new ArrayList<>();
        JSONArray sequence = obj.optJSONArray("preview_frames");
        if (sequence == null) sequence = obj.optJSONArray("frame_urls");
        if (sequence != null) {
            for (int i = 0; i < Math.min(12, sequence.length()); i++) {
                String next = url(sequence.optString(i, ""));
                if (!next.isEmpty() && !frames.contains(next)) frames.add(next);
            }
        }
        // A source occasionally repeats its main-stream URL in the preview slot.
        String clip = url(text(obj, "preview_clip_url"));
        if (clip.equals(ep.url)) clip = "";
        String plot = text(obj, "overview");
        if (plot.isEmpty()) plot = text(obj, "summary");
        if (plot.isEmpty()) plot = text(obj, "description");
        if (plot.isEmpty()) plot = text(obj, "plot");
        return new TvEpisodeMetadata(text(obj, "title"), synopsis(plot), still, clip, frames)
                .withBroadcastFacts(obj, "air_date", "runtime");
    }

    TvEpisodeMetadata fill(String extraTitle, String extraOverview, String extraStill) {
        return new TvEpisodeMetadata(
                title.isEmpty() ? extraTitle : title,
                overview.isEmpty() ? synopsis(extraOverview) : overview,
                stillUrl.isEmpty() ? url(extraStill) : stillUrl,
                clipUrl,
                frameUrls,
                temporarilyUnavailable,
                broadcastFacts);
    }

    TvEpisodeMetadata withFallback(TvEpisodeMetadata other) {
        if (other == EMPTY) return this;
        TvEpisodeMetadata combined = fill(other.title, other.overview, other.stillUrl);
        return new TvEpisodeMetadata(
                combined.title,
                combined.overview,
                combined.stillUrl,
                clipUrl,
                frameUrls,
                temporarilyUnavailable
                        && (combined.overview.isEmpty() || combined.stillUrl.isEmpty()),
                broadcastFacts.isEmpty() ? other.broadcastFacts : broadcastFacts);
    }

    private boolean complete() {
        return !stillUrl.isEmpty() && !overview.isEmpty();
    }

    /** Season -1 is unresolved. It can only be inferred from a confirmed single-season work. */
    static int[] episodeNumbers(Cms.Episode ep, TvSeriesScraper.ScrapedEpisode scraped) {
        if (ep == null) return null;
        JSONObject obj = ep.details;
        int season = obj == null ? -1 : obj.optInt("season_number", -1);
        int number = obj == null ? -1 : obj.optInt("episode_number", -1);
        if (season < -1 || season > 999 || number > 9999 || number == 0) return null;
        String name = ep.name == null ? "" : ep.name.trim();
        if (COMBINED.matcher(name).find()) return null;
        if (scraped != null
                && (scraped.endEpisodeNumber > scraped.episodeNumber
                        || scraped.isVarietyPeriod
                        || !scraped.partTag.isEmpty()
                        || (!scraped.variantTag.isEmpty()
                                && !isBenignEditionVariant(scraped.variantTag)))) return null;
        if (number > 0 && season >= 0) return new int[] {season, number};
        Matcher special = SPECIAL_ID.matcher(name);
        if (special.find()) return new int[] {0, Integer.parseInt(special.group(1))};
        if (scraped == null || scraped.isSpecial || TvSeriesScraper.isSpecialEpisode(name))
            return null;
        if (number < 1) {
            if (scraped.episodeNumber <= 0
                    || (!scraped.manualOverride && !EPISODE_MARKER.matcher(name).find()))
                return null;
            number = scraped.episodeNumber;
        }
        return new int[] {season >= 0 ? season : scraped.season, number};
    }

    private static boolean isBenignEditionVariant(String tag) {
        if (tag == null || tag.trim().isEmpty()) return true;
        String lower = tag.trim().toLowerCase(Locale.ROOT);
        return lower.contains("完整")
                || lower.contains("未删减")
                || lower.contains("抢先")
                || lower.contains("4k")
                || lower.contains("2160")
                || lower.contains("1080")
                || lower.contains("hdr")
                || lower.contains("杜比")
                || lower.contains("臻彩")
                || lower.contains("国语")
                || lower.contains("粤语")
                || lower.contains("高码")
                || lower.contains("原盘")
                || lower.contains("蓝光");
    }

    private static boolean containsCjk(List<String> names) {
        if (names == null) return false;
        for (String n : names) {
            if (n == null) continue;
            for (int i = 0; i < n.length(); i++) {
                char c = n.charAt(i);
                if (c >= '\u4e00' && c <= '\u9fff') return true;
            }
        }
        return false;
    }

    /** Call on a bounded worker for a visible episode. */
    static TvEpisodeMetadata resolve(
            Context ctx,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode ep,
            TvSeriesScraper.ScrapedEpisode scraped) {
        TvEpisodeMetadata source = fromSource(ep);
        TvEpisodeMetadata remembered = EMPTY;
        TvPublicEpisodeCache.Access access = null;
        if (ctx == null
                || site == null
                || video == null
                || ep == null
                || (!source.stillUrl.isEmpty() && !source.overview.isEmpty())
                || Thread.currentThread().isInterrupted()) return source;
        try {
            if (site.api != null && site.api.startsWith(EmbyLibrary.PREFIX)) {
                return emby(ctx, site, ep, source);
            }
            if (!(ctx instanceof MainActivity)) return source;
            MainActivity a = (MainActivity) ctx;
            if (!externalAllowed(
                    a.privateMode,
                    a.switchingPrivacy,
                    a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                    site)) return source;
            int[] identity = episodeNumbers(ep, scraped);
            if (identity == null) return source;
            List<String> names = lookupNames(video);
            SeriesScrapeStore.OverrideRecord scrapeOverride =
                    SeriesScrapeStore.load(a, site.key, video.id, video.title, video.year);
            if (scrapeOverride != null) {
                if (scrapeOverride.matchedTitle != null
                        && !scrapeOverride.matchedTitle.trim().isEmpty()) {
                    String ovTitle = scrapeOverride.matchedTitle.trim();
                    if (!names.contains(ovTitle)) {
                        List<String> merged = new ArrayList<>(names.size() + 1);
                        merged.add(ovTitle);
                        merged.addAll(names);
                        names = merged;
                    }
                }
                if (scrapeOverride.officialEpisodeTitles != null) {
                    String ovEpTitle = scrapeOverride.officialEpisodeTitles.get(identity[1]);
                    if (ovEpTitle != null && !ovEpTitle.trim().isEmpty()) {
                        source = source.fill(ovEpTitle.trim(), "", "");
                    }
                }
            }
            if (names.isEmpty()
                    && video.tmdbSeriesId.isEmpty()
                    && video.tvmazeSeriesId.isEmpty()
                    && video.tvdbSeriesId.isEmpty()
                    && video.imdbSeriesId.isEmpty()) return source;
            boolean failed = false;
            access =
                    () ->
                            !Thread.currentThread().isInterrupted()
                                    && externalAllowed(
                                            a.privateMode,
                                            a.switchingPrivacy,
                                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                                            site);
            TvPublicEpisodeCache disk =
                    new TvPublicEpisodeCache(
                            a.getCacheDir(), access, video, names, identity[0], identity[1]);
            boolean tmdbEnabled = TvTmdbArtworkClient.hasValidApiKey(a);
            TvWebsiteMetadata website = TvTmdbArtworkClient.website(a);
            TvPublicEpisodeCache tmdbDisk =
                    tmdbEnabled
                            && website.apiProxy.isEmpty()
                            && website.imageProxy.isEmpty()
                            ? disk
                            : null;
            // Only a fresh row in the selected TMDB language may skip that language's lookup.
            // English/other-provider fallbacks remain available below after a lookup is attempted.
            TvEpisodeMetadata preferred =
                    tmdbEnabled
                            ? tmdbDisk == null
                                    ? EMPTY
                                    : tmdbDisk.read("tmdb", website.language, TvPublicEpisodeCache.FRESH)
                            : disk.remembered(false, website.language, TvPublicEpisodeCache.FRESH);
            TvEpisodeMetadata fresh = source.withFallback(preferred);
            if (fresh.complete()) return access.allowed() ? fresh : fromSource(ep);
            remembered =
                    disk.remembered(tmdbDisk != null, website.language, TvPublicEpisodeCache.RETAIN);
            if (tmdbEnabled) {
                try {
                    source = fromTmdb(a, source, video, identity, names, tmdbDisk);
                } catch (java.io.IOException failure) {
                    failed = true;
                }
            }
            if ((source.stillUrl.isEmpty() || source.title.isEmpty() || source.overview.isEmpty())
                    && identity[0] != 0
                    && externalAllowed(
                            a.privateMode,
                            a.switchingPrivacy,
                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                            site)
                    && !Thread.currentThread().isInterrupted()) {
                try {
                    source = fromTmdbPublicWeb(a, source, video, identity, names);
                } catch (java.io.IOException failure) {
                    failed = true;
                }
            }
            if ((source.title.isEmpty() || source.overview.isEmpty())
                    && identity[0] != 0
                    && externalAllowed(
                            a.privateMode,
                            a.switchingPrivacy,
                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                            site)
                    && !Thread.currentThread().isInterrupted()) {
                try {
                    source = fromBangumi(source, video, identity, names);
                } catch (java.io.IOException ignored) {
                }
            }
            boolean preferDoubanFirst = containsCjk(names);
            if (preferDoubanFirst
                    && (source.stillUrl.isEmpty() || source.overview.isEmpty())
                    && identity[0] != 0
                    && externalAllowed(
                            a.privateMode,
                            a.switchingPrivacy,
                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                            site)
                    && !Thread.currentThread().isInterrupted()) {
                try {
                    source = fromDouban(source, video, identity, names);
                } catch (java.io.IOException ignored) {
                }
            }
            if ((source.stillUrl.isEmpty() || source.overview.isEmpty())
                    && identity[0] != 0
                    && externalAllowed(
                            a.privateMode,
                            a.switchingPrivacy,
                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                            site)
                    && !Thread.currentThread().isInterrupted()) {
                try {
                    String bound = video.tmdbSeriesId == null ? "" : video.tmdbSeriesId;
                    if (!video.tvmazeSeriesId.isEmpty()) {
                        source =
                                TvEpisodeMaze.season(
                                        source,
                                        video.tvmazeSeriesId,
                                        identity[0],
                                        identity[1],
                                        "",
                                        disk);
                    } else if (!video.imdbSeriesId.isEmpty() || !video.tvdbSeriesId.isEmpty()) {
                        JSONObject ids =
                                new JSONObject()
                                        .put("id", bound)
                                        .put("imdb_id", video.imdbSeriesId)
                                        .put("tvdb_id", video.tvdbSeriesId);
                        source =
                                TvEpisodeMaze.resolveExternal(
                                        source, ids, bound, identity[0], identity[1], disk);
                    } else if (bound.isEmpty()) {
                        source =
                                TvEpisodeMaze.resolve(
                                        source, video, names, identity[0], identity[1], disk);
                    } else if (bound.matches("[1-9][0-9]{0,9}")
                            && TvTmdbArtworkClient.hasValidApiKey(a)) {
                        JSONObject ids =
                                cached(
                                        "tmdb/external/"
                                                + TvTmdbArtworkClient.getApiBaseUrl(a)
                                                + "/"
                                                + bound,
                                        () ->
                                                TvTmdbArtworkClient.requestEpisodeMetadata(
                                                        a,
                                                        "/tv/" + bound + "/external_ids",
                                                        "zh-CN"));
                        if (ids == null) failed = true;
                        else
                            source =
                                    TvEpisodeMaze.resolveExternal(
                                            source, ids, bound, identity[0], identity[1], disk);
                    }
                } catch (java.io.IOException failure) {
                    failed = true;
                }
            }
            if (!preferDoubanFirst
                    && (source.stillUrl.isEmpty() || source.overview.isEmpty())
                    && identity[0] != 0
                    && externalAllowed(
                            a.privateMode,
                            a.switchingPrivacy,
                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                            site)
                    && !Thread.currentThread().isInterrupted()) {
                try {
                    source = fromDouban(source, video, identity, names);
                } catch (java.io.IOException ignored) {
                }
            }
            if (!externalAllowed(
                    a.privateMode,
                    a.switchingPrivacy,
                    a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                    site)) return fromSource(ep);
            source = source.withFallback(remembered);
            return failed && (source.overview.isEmpty() || source.stillUrl.isEmpty())
                    ? source.failed()
                    : source;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unreachable) {
            return access != null && !access.allowed()
                    ? fromSource(ep)
                    : source.failed().withFallback(remembered);
        }
        return source;
    }

    private TvEpisodeMetadata failed() {
        return new TvEpisodeMetadata(
                title, overview, stillUrl, clipUrl, frameUrls, true, broadcastFacts);
    }

    TvEpisodeMetadata withBroadcastFacts(JSONObject row, String dateKey, String runtimeKey) {
        if (!broadcastFacts.isEmpty()) return this;
        String day = text(row, dateKey);
        String facts = day.matches("[0-9]{4}-[01][0-9]-[0-3][0-9]") ? "首播 " + day : "";
        int minutes = row.optInt(runtimeKey, 0);
        if (minutes > 0 && minutes <= 600)
            facts += (facts.isEmpty() ? "" : " · ") + "片长 " + minutes + " 分钟";
        return withFacts(facts);
    }

    TvEpisodeMetadata withFacts(String facts) {
        if (facts.isEmpty() || !broadcastFacts.isEmpty()) return this;
        return new TvEpisodeMetadata(
                title, overview, stillUrl, clipUrl, frameUrls, temporarilyUnavailable, facts);
    }

    static boolean externalAllowed(
            boolean privateMode, boolean switching, boolean enabled, Cms.Site site) {
        if (privateMode
                || switching
                || !enabled
                || site == null
                || site.api == null
                || "mydrive".equals(site.key)) return false;
        for (String header : site.headers.keySet())
            if (header.equalsIgnoreCase("Authorization")
                    || header.equalsIgnoreCase("Cookie")
                    || header.equalsIgnoreCase("X-Api-Key")) return false;
        String api = site.api.toLowerCase(Locale.ROOT);
        if (api.startsWith("http://") || api.startsWith("https://")) {
            try {
                URI uri = URI.create(api);
                String host = uri.getHost();
                if (host == null
                        || uri.getUserInfo() != null
                        || !host.contains(".")
                        || host.endsWith(".local")
                        || host.endsWith(".lan")
                        || host.matches(
                                "(?:127|10|169[.]254|192[.]168|172[.](?:1[6-9]|2[0-9]|3[01]))[.].*"))
                    return false;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        return !(api.startsWith("alist:")
                || api.startsWith("file:")
                || api.startsWith("local:")
                || api.startsWith("content:")
                || api.startsWith("webdav:")
                || api.startsWith("smb:")
                || api.startsWith(EmbyLibrary.PREFIX)
                || site.key != null && site.key.startsWith("webdav"));
    }

    static List<String> lookupNames(Cms.Video video) {
        List<String> names = new ArrayList<>();
        List<String> raw = new ArrayList<>();
        raw.add(video.title);
        raw.addAll(video.aliases);
        for (String entry : raw) {
            if (entry == null) continue;
            String name = entry.trim();
            if (name.length() < 2
                    || name.length() > 96
                    || name.matches(".*[/\\\\?#@=].*")
                    || name.matches("(?i).*\\.(?:mkv|mp4|strm|m3u8|avi)$")) continue;
            if (TvSeriesScraper.extractSeasonNumber(name) > 0)
                name = TvTmdbArtworkClient.stripSeasonQualifier(name);
            String cleaned = TvSeriesScraper.cleanWorkTitle(name);
            if (!names.contains(name)) names.add(name);
            if (cleaned != null
                    && cleaned.length() >= 2
                    && !cleaned.equals(name)
                    && !names.contains(cleaned)
                    && names.size() < 4) {
                names.add(cleaned);
            }
            if (names.size() >= 4) break;
        }
        return names;
    }

    static String yearOf(String raw) {
        Matcher year = YEAR.matcher(raw == null ? "" : raw);
        return year.find() ? year.group() : "";
    }

    static String tmdbSearchPath(String name, int season, String year) throws Exception {
        String path = "/search/tv?query=" + URLEncoder.encode(name, "UTF-8");
        String y = yearOf(year);
        return y.isEmpty() ? path : path + (season > 1 ? "&year=" : "&first_air_date_year=") + y;
    }

    private static TvEpisodeMetadata fromTmdb(
            Context ctx,
            TvEpisodeMetadata source,
            Cms.Video video,
            int[] identity,
            List<String> names,
            TvPublicEpisodeCache disk)
            throws Exception {
        String id = video.tmdbSeriesId == null ? "" : video.tmdbSeriesId;
        String language = TvTmdbArtworkClient.website(ctx).language;
        int seasonNumber = identity[0];
        if (id.isEmpty()) {
            String videoYear = yearOf(video.year);
            for (String name : names) {
                JSONObject hits =
                        tmdb(ctx, tmdbSearchPath(name, seasonNumber, video.year), language);
                id = exactSeries(hits, name, seasonNumber > 1 ? "" : videoYear);
                if (id.isEmpty() && !videoYear.isEmpty()) {
                    JSONObject broad = tmdb(ctx, tmdbSearchPath(name, seasonNumber, ""), language);
                    id = exactSeries(broad, name, "");
                }
                if (!id.isEmpty()) break;
            }
        }
        if (!id.matches("[1-9][0-9]{0,9}")) return source;
        if (seasonNumber < 0) {
            JSONObject series = tmdb(ctx, "/tv/" + id, language);
            seasonNumber = resolveImplicitTmdbSeason(series, video.year, identity[1]);
            if (seasonNumber < 0) return source;
        }
        String path = "/tv/" + id + "/season/" + seasonNumber;
        String images = TvTmdbArtworkClient.getImageBaseUrl(ctx);
        TvEpisodeMetadata zhRow =
                fromSeason(EMPTY, tmdb(ctx, path, language), id, seasonNumber, identity[1], images);
        if (zhRow == EMPTY) return source;
        if (disk != null) disk.save("tmdb", language, id, seasonNumber, zhRow);
        TvEpisodeMetadata zh = source.withFallback(zhRow);
        if ("en-US".equals(language)) return zh;
        if (!zh.overview.isEmpty() && !zh.stillUrl.isEmpty() && !zh.title.isEmpty()) return zh;
        try {
            TvEpisodeMetadata raw =
                    fromSeason(
                            EMPTY, tmdb(ctx, path, "en-US"), id, seasonNumber, identity[1], images);
            TvEpisodeMetadata en =
                    EMPTY.fill(
                            raw.title,
                            raw.overview.isEmpty() ? "" : "英文简介 · " + raw.overview,
                            raw.stillUrl);
            if (disk != null) disk.save("tmdb", "en-US", id, seasonNumber, en);
            return zh.withFallback(en);
        } catch (java.io.IOException unavailable) {
            return zh.failed();
        }
    }

    static int resolveImplicitTmdbSeason(JSONObject series, String rawYear, int episodeNumber) {
        if (series == null) return -1;
        if (series.optInt("number_of_seasons", -1) == 1) return 1;
        JSONArray seasons = series.optJSONArray("seasons");
        String wantedYear = yearOf(rawYear);
        if (seasons != null && seasons.length() > 0) {
            if (!wantedYear.isEmpty()) {
                int yearMatch = -1;
                for (int i = 0; i < seasons.length(); i++) {
                    JSONObject s = seasons.optJSONObject(i);
                    if (s == null) continue;
                    int sn = s.optInt("season_number", -1);
                    if (sn <= 0) continue;
                    if (text(s, "air_date").startsWith(wantedYear + "-")) {
                        if (yearMatch > 0 && yearMatch != sn) {
                            yearMatch = -1;
                            break;
                        }
                        yearMatch = sn;
                    }
                }
                if (yearMatch > 0) return yearMatch;
            }
            for (int i = 0; i < seasons.length(); i++) {
                JSONObject s = seasons.optJSONObject(i);
                if (s == null) continue;
                if (s.optInt("season_number", -1) == 1) {
                    int count = s.optInt("episode_count", 0);
                    if (count <= 0 || episodeNumber <= count) return 1;
                }
            }
        }
        return series.optInt("number_of_seasons", 0) >= 1 ? 1 : -1;
    }

    private static TvEpisodeMetadata fromTmdbPublicWeb(
            Context ctx,
            TvEpisodeMetadata source,
            Cms.Video video,
            int[] identity,
            List<String> names)
            throws Exception {
        String id = video.tmdbSeriesId == null ? "" : video.tmdbSeriesId;
        String language = TvTmdbArtworkClient.website(ctx).language;
        int seasonNumber = identity[0] < 0 ? 1 : identity[0];
        if (!id.matches("[1-9][0-9]{0,9}")) {
            String wantedYear = yearOf(video.year);
            for (String name : names) {
                okhttp3.HttpUrl searchUrl = tmdbPublicWebUrl("search/tv", name, language);
                JSONObject search =
                        cached(
                                "tmdbweb/" + searchUrl,
                                () -> fetchTmdbPublicWebSearch(searchUrl));
                if (search == null) throw new java.io.IOException("TMDB web search unavailable");
                id = exactSeries(search, name, identity[0] > 1 ? "" : wantedYear);
                if (id.isEmpty() && !wantedYear.isEmpty()) {
                    id = exactSeries(search, name, "");
                }
                if (!id.isEmpty()) break;
            }
        }
        if (!id.matches("[1-9][0-9]{0,9}")) return source;
        final String seriesId = id;
        final int targetSeason = seasonNumber;
        String imageBase = TvTmdbArtworkClient.getImageBaseUrl(ctx);
        okhttp3.HttpUrl seasonUrl =
                tmdbPublicWebUrl("tv/" + seriesId + "/season/" + targetSeason, null, language);
        JSONObject seasonDoc =
                cached(
                        "tmdbweb/" + seasonUrl,
                        () -> fetchTmdbPublicWebSeason(seasonUrl, seriesId, targetSeason));
        if (seasonDoc == null) throw new java.io.IOException("TMDB web season unavailable");
        TvEpisodeMetadata parsed =
                fromSeason(EMPTY, seasonDoc, seriesId, targetSeason, identity[1], imageBase);
        return source.withFallback(parsed);
    }

    static okhttp3.HttpUrl tmdbPublicWebUrl(String path, String query, String language) {
        okhttp3.HttpUrl.Builder url =
                new okhttp3.HttpUrl.Builder()
                        .scheme("https")
                        .host("www.themoviedb.org")
                        .addPathSegments(path)
                        .addQueryParameter("language", language);
        if (query != null) url.addQueryParameter("query", query);
        return url.build();
    }

    private static JSONObject fetchTmdbPublicWebSearch(okhttp3.HttpUrl url) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String html = fetchPublicWebHtml(url);
        if (html == null) return null;
        return parseTmdbPublicWebSearchHtml(html);
    }

    static JSONObject parseTmdbPublicWebSearchHtml(String html) throws Exception {
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(html);
        org.jsoup.nodes.Element results = doc.getElementById("tv_results");
        if (results == null) return null;
        JSONArray items = new JSONArray();
        for (org.jsoup.nodes.Element heading : results.select("a[data-media-type=tv] > h2")) {
            org.jsoup.nodes.Element link = heading.parent();
            Matcher m = PUBLIC_WEB_TV_PATH.matcher(link.attr("href"));
            if (!m.matches()) continue;
            org.jsoup.nodes.Element localizedSpan = heading.selectFirst("span");
            String localized = localizedSpan == null ? heading.text() : localizedSpan.text();
            org.jsoup.nodes.Element originalSpan = heading.selectFirst("span + span");
            String original =
                    originalSpan == null
                            ? ""
                            : originalSpan.text().replaceAll("^\\(|\\)$", "");
            org.jsoup.nodes.Element dateEl = link.nextElementSibling();
            String y = dateEl == null ? "" : yearOf(dateEl.text());
            JSONObject row = new JSONObject();
            row.put("id", Integer.parseInt(m.group(1)));
            row.put("name", localized.trim());
            if (!original.trim().isEmpty()) row.put("original_name", original.trim());
            if (!y.isEmpty()) row.put("first_air_date", y + "-01-01");
            items.put(row);
        }
        return new JSONObject().put("total_pages", 1).put("results", items);
    }

    private static JSONObject fetchTmdbPublicWebSeason(
            okhttp3.HttpUrl url, String seriesId, int seasonNumber) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String html = fetchPublicWebHtml(url);
        if (html == null) return null;
        return parseTmdbPublicWebSeasonHtml(html, seriesId, seasonNumber);
    }

    static JSONObject parseTmdbPublicWebSeasonHtml(
            String html, String seriesId, int seasonNumber) throws Exception {
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(html);
        JSONArray episodes = new JSONArray();
        java.util.Set<Integer> seenEps = new java.util.HashSet<>();
        for (org.jsoup.nodes.Element card : doc.select("div.card, div.episode")) {
            org.jsoup.nodes.Element epLink =
                    card.selectFirst("a[href*=/season/" + seasonNumber + "/episode/]");
            if (epLink == null) continue;
            Matcher m = PUBLIC_WEB_EP_HREF.matcher(epLink.attr("href"));
            if (!m.find()) continue;
            if (!seriesId.equals(m.group(1))) continue;
            int sn = Integer.parseInt(m.group(2));
            int en = Integer.parseInt(m.group(3));
            if (sn != seasonNumber || en <= 0 || !seenEps.add(en)) continue;
            String epTitle = "";
            org.jsoup.nodes.Element titleEl =
                    card.selectFirst("h3 a[href*=/episode/" + en + "], .episode_title a");
            if (titleEl != null) epTitle = titleEl.text().trim();
            if (epTitle.isEmpty()) {
                String attrTitle = epLink.attr("title").trim();
                if (!attrTitle.isEmpty()) epTitle = attrTitle;
            }
            String overview = "";
            org.jsoup.nodes.Element ovEl = card.selectFirst(".overview p, .episode_overview p");
            if (ovEl != null) {
                String rawOv = synopsis(ovEl.text());
                if (!isTmdbPlaceholderOverview(rawOv)) overview = rawOv;
            }
            String airDate = "";
            org.jsoup.nodes.Element dateEl = card.selectFirst("span.date");
            if (dateEl != null) {
                Matcher dm = DOUBAN_DATE.matcher(dateEl.text());
                if (dm.find()) airDate = dm.group(1);
            }
            int runtimeMin = 0;
            org.jsoup.nodes.Element rtEl = card.selectFirst("span.runtime");
            if (rtEl != null) {
                Matcher rm = Pattern.compile("([1-9][0-9]{0,2})").matcher(rtEl.text());
                if (rm.find()) {
                    try {
                        runtimeMin = Integer.parseInt(rm.group(1));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            String stillPath = "";
            for (org.jsoup.nodes.Element img : card.select("img")) {
                String cand = img.attr("data-src");
                if (cand == null || cand.isEmpty()) cand = img.attr("src");
                if (cand == null || cand.isEmpty()) cand = img.attr("srcset");
                if (cand == null || cand.isEmpty()) continue;
                Matcher sm = PUBLIC_WEB_STILL.matcher(cand);
                if (sm.find()) {
                    stillPath = sm.group(1);
                    break;
                }
            }
            JSONObject row = new JSONObject();
            row.put("show_id", Integer.parseInt(seriesId));
            row.put("season_number", seasonNumber);
            row.put("episode_number", en);
            if (!epTitle.isEmpty()) row.put("name", epTitle);
            if (!overview.isEmpty()) row.put("overview", overview);
            if (!stillPath.isEmpty()) row.put("still_path", stillPath);
            if (!airDate.isEmpty()) row.put("air_date", airDate);
            if (runtimeMin > 0) row.put("runtime", runtimeMin);
            episodes.put(row);
        }
        return new JSONObject().put("season_number", seasonNumber).put("episodes", episodes);
    }

    static boolean isTmdbPlaceholderOverview(String text) {
        if (text == null || text.trim().isEmpty()) return true;
        String trimmed = text.trim();
        return TMDB_EMPTY_OVERVIEW.matcher(trimmed).matches()
                || trimmed.contains("请添加内容帮助我们完善数据库")
                || trimmed.contains("help expand our database");
    }

    static okhttp3.Request tmdbPublicWebRequest(okhttp3.HttpUrl url) {
        String language = url.queryParameter("language");
        String acceptLanguage =
                "en-US".equals(language) ? "en-US,en;q=0.9"
                        : "zh-TW".equals(language) ? "zh-TW,zh;q=0.9" : "zh-CN,zh;q=0.9";
        return new okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", Cms.USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", acceptLanguage)
                .build();
    }

    private static String fetchPublicWebHtml(okhttp3.HttpUrl url) throws Exception {
        long now = System.nanoTime() / 1_000_000L;
        if (now < tmdbWebUnreachableUntilMs) return null;
        okhttp3.OkHttpClient client =
                TvTmdbArtworkClient.getTmdbOkHttpClient()
                        .newBuilder()
                        .connectTimeout(2200, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .readTimeout(2800, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .build();
        okhttp3.Request req = tmdbPublicWebRequest(url);
        okhttp3.Call call = client.newCall(req);
        try (okhttp3.Response resp = call.execute()) {
            if (!resp.isSuccessful() || resp.body() == null) return null;
            byte[] bytes = resp.body().bytes();
            if (bytes.length == 0 || bytes.length > 1024 * 1024) return null;
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            tmdbWebUnreachableUntilMs = (System.nanoTime() / 1_000_000L) + 5L * 60_000L;
            return null;
        }
    }

    // ---- China-native Douban episode metadata & official stills fallback ----

    private static TvEpisodeMetadata fromDouban(
            TvEpisodeMetadata source,
            Cms.Video video,
            int[] identity,
            List<String> names)
            throws Exception {
        if (identity[1] <= 0 || names == null || names.isEmpty()) return source;
        String wantedYear = yearOf(video.year);
        String subjectId = "";
        for (String name : names) {
            JSONObject search =
                    cached("douban/search/" + norm(name), () -> fetchDoubanSearch(name));
            if (search == null) continue;
            subjectId = matchDoubanSubject(search, name, identity[0] > 1 ? "" : wantedYear);
            if (subjectId.isEmpty() && !wantedYear.isEmpty()) {
                subjectId = matchDoubanSubject(search, name, "");
            }
            if (!subjectId.isEmpty()) break;
        }
        if (!subjectId.matches("[1-9][0-9]{0,11}")) return source;
        final String sid = subjectId;
        JSONObject detail =
                cached("douban/detail/" + sid, () -> fetchDoubanDetail(sid));
        JSONObject photos =
                cached("douban/photos/" + sid, () -> fetchDoubanPhotos(sid));
        return fromDoubanData(source, detail, photos, identity[1]);
    }

    private static JSONObject fetchDoubanSearch(String query) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String url =
                "https://m.douban.com/rexxar/api/v2/search/weixin?q="
                        + URLEncoder.encode(query, "UTF-8")
                        + "&start=0&count=8";
        String body = fetchJsonText(url, DOUBAN_MOBILE_UA, "https://m.douban.com/search/");
        if (body == null || !body.trim().startsWith("{")) return null;
        JSONObject root = new JSONObject(body);
        JSONArray items = root.optJSONArray("items");
        JSONArray compact = new JSONArray();
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                String targetType = text(item, "target_type");
                JSONObject target = item.optJSONObject("target");
                if (target == null) continue;
                String id = target.optString("id", "").trim();
                String title = text(target, "title");
                if (id.isEmpty() || title.isEmpty()) continue;
                if (!"tv".equalsIgnoreCase(targetType) && !"movie".equalsIgnoreCase(targetType)) {
                    continue;
                }
                JSONObject row = new JSONObject();
                row.put("target_type", targetType.toLowerCase(Locale.ROOT));
                row.put("id", id);
                row.put("title", title);
                row.put("year", text(target, "year"));
                compact.put(row);
            }
        }
        return new JSONObject().put("items", compact);
    }

    static String matchDoubanSubject(JSONObject search, String title, String year) {
        JSONArray items = search == null ? null : search.optJSONArray("items");
        if (items == null || items.length() == 0) return "";
        String target = norm(title);
        String requiredYear = yearOf(year);
        String tvExact = "";
        int tvExactCount = 0;
        String tvFirst = "";
        int tvFirstYear = 0;
        int tvSecondYear = 0;
        String movieFallback = "";
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String t = text(item, "title");
            String stripped =
                    TvSeriesScraper.extractSeasonNumber(t) > 0
                            ? TvTmdbArtworkClient.stripSeasonQualifier(t)
                            : t;
            if (!target.equals(norm(t)) && !target.equals(norm(stripped))) continue;
            String itemYear = yearOf(text(item, "year"));
            if (!requiredYear.isEmpty() && !requiredYear.equals(itemYear)) continue;
            String id = item.optString("id", "").trim();
            if (!id.matches("[1-9][0-9]{0,11}")) continue;
            String type = text(item, "target_type");
            if ("tv".equalsIgnoreCase(type)) {
                tvExactCount++;
                if (tvFirst.isEmpty()) {
                    tvFirst = id;
                    tvFirstYear = parseYearInt(itemYear);
                } else if (tvSecondYear == 0) {
                    tvSecondYear = parseYearInt(itemYear);
                }
                tvExact = id;
            } else if (movieFallback.isEmpty()) {
                movieFallback = id;
            }
        }
        if (tvExactCount == 1) return tvExact;
        if (tvExactCount > 1 && requiredYear.isEmpty()) {
            // Douban ranks the current/popular release first (e.g. 2026 drama ahead of 1987
            // namesake). Accept the lead entry when separated by a decade from older namesakes.
            if (tvFirstYear > 0 && (tvSecondYear == 0 || tvFirstYear - tvSecondYear >= 10)) {
                return tvFirst;
            }
            return "";
        }
        return tvExactCount == 0 ? movieFallback : "";
    }

    private static int parseYearInt(String y) {
        if (y == null || y.length() != 4) return 0;
        try {
            return Integer.parseInt(y);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static JSONObject fetchDoubanDetail(String subjectId) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String url = "https://m.douban.com/rexxar/api/v2/tv/" + subjectId;
        String ref = "https://m.douban.com/movie/subject/" + subjectId + "/";
        String body = fetchJsonText(url, DOUBAN_MOBILE_UA, ref);
        if (body == null || !body.trim().startsWith("{")) return null;
        JSONObject root = new JSONObject(body);
        JSONObject compact = new JSONObject();
        compact.put("intro", synopsis(text(root, "intro")));
        compact.put("episodes_count", root.optInt("episodes_count", 0));
        JSONArray pubdate = root.optJSONArray("pubdate");
        if (pubdate != null && pubdate.length() > 0) {
            Matcher dm = DOUBAN_DATE.matcher(pubdate.optString(0, ""));
            if (dm.find()) compact.put("air_date", dm.group(1));
        }
        JSONArray durations = root.optJSONArray("durations");
        if (durations != null && durations.length() > 0) {
            Matcher mm = DOUBAN_MINUTES.matcher(durations.optString(0, ""));
            if (mm.find()) {
                try {
                    compact.put("runtime", Integer.parseInt(mm.group(1)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return compact;
    }

    private static JSONObject fetchDoubanPhotos(String subjectId) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String url =
                "https://m.douban.com/rexxar/api/v2/tv/"
                        + subjectId
                        + "/photos?start=0&count=30&type=S";
        String ref = "https://m.douban.com/movie/subject/" + subjectId + "/";
        String body = fetchJsonText(url, DOUBAN_MOBILE_UA, ref);
        if (body == null || !body.trim().startsWith("{")) return null;
        JSONObject root = new JSONObject(body);
        JSONArray photos = root.optJSONArray("photos");
        JSONArray landscape = new JSONArray();
        JSONArray fallback = new JSONArray();
        if (photos != null) {
            for (int i = 0; i < photos.length(); i++) {
                JSONObject ph = photos.optJSONObject(i);
                if (ph == null) continue;
                JSONObject img = ph.optJSONObject("image");
                JSONObject variant =
                        img == null
                                ? null
                                : (img.optJSONObject("normal") != null
                                        ? img.optJSONObject("normal")
                                        : img.optJSONObject("large"));
                if (variant == null) continue;
                String rawUrl = normalizeDoubanStillUrl(text(variant, "url"));
                if (rawUrl.isEmpty()) continue;
                int w = variant.optInt("width", 0);
                int h = variant.optInt("height", 0);
                JSONObject row = new JSONObject();
                row.put("url", rawUrl);
                String desc = synopsis(text(ph, "description"));
                if (!desc.isEmpty()) row.put("desc", desc);
                if (w > h) landscape.put(row);
                else fallback.put(row);
            }
        }
        return new JSONObject().put("stills", landscape.length() > 0 ? landscape : fallback);
    }

    static String normalizeDoubanStillUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String cleaned = raw.trim().replace("img9.doubanio.com", "img3.doubanio.com");
        if (cleaned.startsWith("http://")) {
            cleaned = "https://" + cleaned.substring(7);
        }
        if (cleaned.endsWith(".webp") && !cleaned.contains("-sign.doubanio.com")) {
            cleaned = cleaned.substring(0, cleaned.length() - 5) + ".jpg";
        }
        return url(cleaned);
    }

    static TvEpisodeMetadata fromDoubanData(
            TvEpisodeMetadata source, JSONObject detail, JSONObject photos, int episodeNumber) {
        if (detail == null && photos == null) return source;
        String still = "";
        String photoDesc = "";
        JSONArray stills = photos == null ? null : photos.optJSONArray("stills");
        if (stills != null && stills.length() > 0 && episodeNumber > 0) {
            JSONObject pick = stills.optJSONObject((episodeNumber - 1) % stills.length());
            if (pick != null) {
                still = text(pick, "url");
                String desc = text(pick, "desc");
                if (desc.length() >= 8
                        && !desc.contains("剧照")
                        && !desc.contains("海报")
                        && !desc.contains("开机")) {
                    photoDesc = desc;
                }
            }
        }
        String overview = photoDesc;
        if (overview.isEmpty() && detail != null) {
            String intro = text(detail, "intro");
            if (!intro.isEmpty()) {
                overview = "剧情简介 · " + intro;
            }
        }
        TvEpisodeMetadata merged = source.fill("", overview, still);
        if (detail != null) {
            merged = merged.withBroadcastFacts(detail, "air_date", "runtime");
        }
        return merged;
    }

    private static TvEpisodeMetadata fromBangumi(
            TvEpisodeMetadata source,
            Cms.Video video,
            int[] identity,
            List<String> names)
            throws Exception {
        if (identity[1] <= 0) return source;
        String wantedYear = yearOf(video.year);
        String subjectId = "";
        for (String name : names) {
            JSONObject search =
                    cached("bangumi/search/" + norm(name), () -> fetchBangumiSearch(name));
            if (search == null) continue;
            subjectId = matchBangumiSubject(search, name, identity[0] > 1 ? "" : wantedYear);
            if (subjectId.isEmpty() && !wantedYear.isEmpty()) {
                subjectId = matchBangumiSubject(search, name, "");
            }
            if (!subjectId.isEmpty()) break;
        }
        if (!subjectId.matches("[1-9][0-9]{0,9}")) return source;
        final String sid = subjectId;
        JSONObject epDoc =
                cached("bangumi/episodes/" + sid, () -> fetchBangumiEpisodes(sid));
        if (epDoc == null) return source;
        return fromBangumiEpisodes(source, epDoc, identity[1]);
    }

    private static JSONObject fetchBangumiSearch(String query) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        JSONArray combined = new JSONArray();
        for (int type : new int[] {2, 6}) {
            String url =
                    "https://api.bgm.tv/search/subject/"
                            + URLEncoder.encode(query, "UTF-8").replace("+", "%20")
                            + "?type="
                            + type
                            + "&responseGroup=small&max_results=6";
            String body = fetchJsonText(url, "MarcoMovie-AndroidTV/1.0 (episode metadata)");
            if (body == null || !body.trim().startsWith("{")) continue;
            JSONObject root = new JSONObject(body);
            JSONArray list = root.optJSONArray("list");
            if (list == null) continue;
            for (int i = 0; i < list.length(); i++) {
                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;
                JSONObject row = new JSONObject();
                row.put("id", item.optInt("id", 0));
                row.put("name", text(item, "name"));
                row.put("name_cn", text(item, "name_cn"));
                row.put("air_date", text(item, "air_date"));
                combined.put(row);
            }
        }
        return new JSONObject().put("list", combined);
    }

    static String matchBangumiSubject(JSONObject search, String title, String year) {
        JSONArray list = search == null ? null : search.optJSONArray("list");
        if (list == null || list.length() == 0) return "";
        String target = norm(title);
        String requiredYear = yearOf(year);
        String found = "";
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            String n1 = norm(text(item, "name_cn"));
            String n2 = norm(text(item, "name"));
            if (!target.equals(n1) && !target.equals(n2)) continue;
            if (!requiredYear.isEmpty()
                    && !text(item, "air_date").startsWith(requiredYear + "-")) continue;
            String id = item.optString("id", "");
            if (!id.matches("[1-9][0-9]{0,9}")) continue;
            if (!found.isEmpty() && !found.equals(id)) return "";
            found = id;
        }
        return found;
    }

    private static JSONObject fetchBangumiEpisodes(String subjectId) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        String url =
                "https://api.bgm.tv/v0/episodes?subject_id="
                        + URLEncoder.encode(subjectId, "UTF-8")
                        + "&type=0&limit=100";
        String body = fetchJsonText(url, "MarcoMovie-AndroidTV/1.0 (episode metadata)");
        if (body == null || !body.trim().startsWith("{")) return null;
        JSONObject root = new JSONObject(body);
        JSONArray data = root.optJSONArray("data");
        JSONArray rows = new JSONArray();
        if (data != null) {
            for (int i = 0; i < data.length(); i++) {
                JSONObject ep = data.optJSONObject(i);
                if (ep == null) continue;
                int num = (int) Math.round(ep.optDouble("ep", ep.optDouble("sort", 0)));
                if (num <= 0) continue;
                JSONObject row = new JSONObject();
                row.put("ep", num);
                row.put("name_cn", text(ep, "name_cn"));
                row.put("name", text(ep, "name"));
                row.put("desc", synopsis(text(ep, "desc")));
                row.put("airdate", text(ep, "airdate"));
                rows.put(row);
            }
        }
        return new JSONObject().put("rows", rows);
    }

    static TvEpisodeMetadata fromBangumiEpisodes(
            TvEpisodeMetadata source, JSONObject doc, int episodeNumber) {
        JSONArray rows = doc == null ? null : doc.optJSONArray("rows");
        if (rows == null) return source;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optInt("ep", -1) != episodeNumber) continue;
            String title = text(row, "name_cn");
            if (title.isEmpty()) title = text(row, "name");
            String desc = text(row, "desc");
            return source.fill(title, desc, "").withBroadcastFacts(row, "airdate", "duration");
        }
        return source;
    }

    private static String fetchJsonText(String rawUrl, String ua) {
        return fetchJsonText(rawUrl, ua, null);
    }

    private static String fetchJsonText(String rawUrl, String ua, String referer) {
        java.net.HttpURLConnection conn = null;
        try {
            conn = (java.net.HttpURLConnection) new java.net.URL(rawUrl).openConnection();
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Accept", "application/json");
            if (referer != null && !referer.isEmpty()) {
                conn.setRequestProperty("Referer", referer);
            }
            if (conn.getResponseCode() != 200) return null;
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try (java.io.InputStream in = conn.getInputStream()) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 512 * 1024) return null;
                }
            }
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static TvEpisodeMetadata emby(
            Context ctx, Cms.Site site, Cms.Episode ep, TvEpisodeMetadata source) throws Exception {
        String playback = ep.url == null ? "" : ep.url;
        Matcher item = EMBY_ITEM.matcher(URI.create(playback).getPath());
        if (!item.find()) return source;
        EmbyLibrary library = EmbyAccounts.open(ctx, site.api);
        if (library.headersFor(playback).isEmpty()) return source;
        String id = item.group(1);
        JSONObject detail =
                cached("emby/" + library.accountId() + "/" + id, () -> library.detail(id));
        return fromEmbyDetail(source, id, detail);
    }

    static TvEpisodeMetadata fromEmbyDetail(
            TvEpisodeMetadata source, String id, JSONObject detail) {
        JSONArray list = detail == null ? null : detail.optJSONArray("list");
        JSONObject row = list == null ? null : list.optJSONObject(0);
        if (row == null || !id.equals(row.optString("vod_id"))) return source;
        String still = text(row, "vod_pic");
        // The common Emby library also emits a URL for items without a Primary image.
        if (still.contains("tag=#") || still.endsWith("tag=")) still = "";
        return source.fill(text(row, "vod_name"), text(row, "vod_content"), still);
    }

    static String norm(String title) {
        return title.toLowerCase(Locale.ROOT).replaceAll("[\\s·:：_-]+", "");
    }

    static String exactSeries(JSONObject json, String title, String year) {
        JSONArray rows = json == null ? null : json.optJSONArray("results");
        if (rows == null) return "";
        String query = norm(title), found = "";
        Matcher y = YEAR.matcher(year == null ? "" : year);
        String requiredYear = y.find() ? y.group() : "";
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null
                    || (!query.equals(norm(text(row, "name")))
                            && !query.equals(norm(text(row, "original_name"))))) continue;
            if (!requiredYear.isEmpty()
                    && !text(row, "first_air_date").startsWith(requiredYear + "-")) continue;
            String id = row.optString("id");
            if (!id.matches("[1-9][0-9]{0,9}")) continue;
            if (!found.isEmpty() && !id.equals(found)) return "";
            found = id;
        }
        return found;
    }

    static TvEpisodeMetadata fromSeason(
            TvEpisodeMetadata source,
            JSONObject season,
            String seriesId,
            int seasonNumber,
            int episodeNumber,
            String imageBase) {
        if (season == null || season.optInt("season_number", -1) != seasonNumber) return source;
        JSONArray eps = season.optJSONArray("episodes");
        if (eps == null) return source;
        JSONObject match = null;
        for (int i = 0; i < eps.length(); i++) {
            JSONObject row = eps.optJSONObject(i);
            if (row == null
                    || row.optInt("episode_number", -1) != episodeNumber
                    || row.optInt("season_number", -1) != seasonNumber) continue;
            if (row.has("show_id") && !seriesId.equals(row.optString("show_id"))) continue;
            if (match != null) return source;
            match = row;
        }
        if (match == null) return source;
        String path = text(match, "still_path");
        String still =
                path.matches("/[A-Za-z0-9_-]+\\.(?i:jpe?g|png|webp)")
                        ? imageBase + "/t/p/w300" + path
                        : "";
        return source.fill(text(match, "name"), text(match, "overview"), still)
                .withBroadcastFacts(match, "air_date", "runtime");
    }

    private static JSONObject tmdb(Context ctx, String path, String language) throws Exception {
        JSONObject result =
                cached(
                        "tmdb/" + TvTmdbArtworkClient.getApiBaseUrl(ctx) + language + path,
                        () ->
                                compact(
                                        TvTmdbArtworkClient.requestEpisodeMetadata(
                                                ctx, path, language)));
        if (result == null) throw new java.io.IOException("episode metadata unavailable");
        return result;
    }

    /**
     * Discard credits, translations and cast portraits before retaining a season in a 32-bit TV.
     */
    static JSONObject compact(JSONObject json) throws Exception {
        if (json == null) return null;
        String listName = json.has("episodes") ? "episodes" : "results";
        JSONArray rows = json.optJSONArray(listName);
        JSONObject compact =
                new JSONObject(
                        json, new String[] {"number_of_seasons", "season_number", "total_pages"});
        JSONArray rawSeasons = json.optJSONArray("seasons");
        if (rawSeasons != null) {
            JSONArray keptSeasons = new JSONArray();
            for (int i = 0; i < rawSeasons.length(); i++) {
                JSONObject s = rawSeasons.optJSONObject(i);
                if (s == null) continue;
                keptSeasons.put(
                        new JSONObject(
                                s, new String[] {"season_number", "air_date", "episode_count"}));
            }
            compact.put("seasons", keptSeasons);
        }
        if (rows == null) return compact;
        JSONArray items = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            JSONObject keep =
                    new JSONObject(
                            row,
                            new String[] {
                                "id",
                                "show_id",
                                "season_number",
                                "episode_number",
                                "name",
                                "original_name",
                                "first_air_date",
                                "air_date",
                                "runtime",
                                "still_path"
                            });
            String plot = text(row, "overview");
            if (!plot.isEmpty()) keep.put("overview", synopsis(plot));
            items.put(keep);
        }
        return compact.put(listName, items);
    }

    static JSONObject cached(String key, Callable<JSONObject> fetch) throws Exception {
        Timed hit = CACHE.get(key);
        if (hit != null && hit.expires > (System.nanoTime() / 1_000_000L)) return hit.value;
        return REQUESTS.get(
                key,
                () -> {
                    Timed again = CACHE.get(key);
                    if (again != null && again.expires > (System.nanoTime() / 1_000_000L))
                        return again.value;
                    JSONObject value = fetch.call();
                    if (!Thread.currentThread().isInterrupted())
                        CACHE.put(key, new Timed(value, value == null ? 30_000L : 1_800_000L));
                    return value;
                });
    }
}
