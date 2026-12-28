package com.pilipala.marcomovie;

import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.text.Normalizer;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read the language and region attached to each title logo in TMDB's public gallery. */
final class TvPublicLogoGallery {
    private static final String HOST = "www.themoviedb.org";
    private static final String CDN = "https://image.tmdb.org/t/p/";
    private static final String MEDIA_CDN = "https://media.themoviedb.org/t/p/";
    private static final Pattern ORIGINAL =
            Pattern.compile(
                    "(?:"
                            + Pattern.quote(CDN + "original/")
                            + "|"
                            + Pattern.quote(MEDIA_CDN + "original/")
                            + ")([A-Za-z0-9_-]{1,100}\\.png)");
    private static final Pattern ORIGINAL_RASTER =
            Pattern.compile(
                    "(?:"
                            + Pattern.quote(CDN + "original/")
                            + "|"
                            + Pattern.quote(MEDIA_CDN + "original/")
                            + ")([A-Za-z0-9_-]{1,100}\\.(?:jpg|jpeg|png|webp))");
    private static final Pattern TITLE_INTERPUNCT = Pattern.compile("[·・•‧∙:：\\-—–'’\"“”!?！？,，、]+");
    private static final Pattern CJK_SPACE_CJK =
            Pattern.compile("([\\u4e00-\\u9fff])\\s+([\\u4e00-\\u9fff])");
    private static final Pattern SIZE_DIMS =
            Pattern.compile("([1-9][0-9]{2,4})\\s*[x×X]\\s*([1-9][0-9]{2,4})");
    private static final Pattern TITLE_PATH =
            Pattern.compile("/(movie|tv)/([1-9][0-9]{0,9})(?:-[^/?#]+)?(?:\\?[^#]*)?");
    private static final Pattern YEAR = Pattern.compile("(?<![0-9])(?:18|19|20)[0-9]{2}(?![0-9])");
    private static final int MAX_HTML = 768 * 1024;
    private static final java.util.Map<String, String[]> TEXTLESS_ART_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<String, String[]>(128, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                java.util.Map.Entry<String, String[]> eldest) {
                            return size() > 128;
                        }
                    });

    private TvPublicLogoGallery() {}

    /** null means retryable, empty means a completed lookup without an eligible logo. */
    static String find(String title, String year, boolean likelyTvSeries) {
        return find(title, year, likelyTvSeries, TvTmdbArtworkClient.getTmdbOkHttpClient());
    }

    static String find(String title, String year, boolean tv, OkHttpClient client) {
        Candidate candidate = findCandidate(title, year, tv, client);
        return candidate == null ? null : candidate.url;
    }

    static Candidate findCandidate(String title, String year, boolean tv) {
        return findCandidate(title, year, tv, TvTmdbArtworkClient.getTmdbOkHttpClient());
    }

    private static final Pattern CN_SEASON_QUALIFIER_LOCAL =
            Pattern.compile("[\\s·:：\\-—]*第\\s*[一二三四五六七八九十百零〇\\d]+\\s*[季部]");
    private static final Pattern CN_FIRST_INSTALLMENT_ONLY =
            Pattern.compile("[\\s·:：\\-—]*第\\s*[一1]\\s*[季部]");
    private static final Pattern EN_SEASON_QUALIFIER_LOCAL =
            Pattern.compile("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*\\d+\\b|\\bS0?\\d{1,2}\\b)");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("[（(\\[【]\\s*[)）\\]】]");
    private static final Pattern TRAILING_TV_SEASON_DIGIT =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·:：\\-—]{0,28}?[\\u4e00-\\u9fa5A-Za-z])\\s*([2-9])\\s*$");
    private static final Pattern TRAILING_TV_SEASON_ROMAN_CJK =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·:：\\-—]{0,28}?[\\u4e00-\\u9fa5])\\s*(VIII|VII|III|IX|IV|VI|II|V)\\s*$");
    private static final Pattern TRAILING_TV_SEASON_ROMAN_LATIN =
            Pattern.compile(
                    "^([A-Za-z][A-Za-z\\s·:：\\-—]{0,28}?[A-Za-z])[\\s·:：\\-—]+(VIII|VII|III|IX|IV|VI|II)\\s*$");

    private static boolean containsCjkLocal(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '\u4e00' && ch <= '\u9fff') return true;
        }
        return false;
    }

    private static String cleanupStrippedTitle(String working, String fallback) {
        String cleaned = EMPTY_BRACKETS.matcher(working).replaceAll(" ");
        cleaned = cleaned.replaceAll("[\\s·:：\\-—]+$", "").replaceAll("\\s{2,}", " ").trim();
        return cleaned.length() >= 2 ? cleaned : fallback;
    }

    private static String stripSeasonQualifierLocal(String title) {
        if (title == null) return "";
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return "";
        String working = CN_SEASON_QUALIFIER_LOCAL.matcher(trimmed).replaceAll(" ");
        working = EN_SEASON_QUALIFIER_LOCAL.matcher(working).replaceAll(" ");
        return cleanupStrippedTitle(working, trimmed);
    }

    private static String stripFirstInstallmentOnlyLocal(String title) {
        if (title == null) return "";
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return "";
        String working = CN_FIRST_INSTALLMENT_ONLY.matcher(trimmed).replaceAll(" ");
        return cleanupStrippedTitle(working, trimmed);
    }

    /**
     * Strips TV season qualifiers including Chinese/English season markers and trailing season
     * numerals (e.g. {@code "大王别慌张2"} -> {@code "大王别慌张"}, {@code "庆余年（第二季）"} -> {@code
     * "庆余年"}) strictly for parent TV series lookups on TMDB where all seasons share one series ID.
     */
    static String stripTvSeasonQualifier(String title) {
        if (title == null) return "";
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return "";
        String working = SearchVariants.normalizeUnicodeRoman(trimmed);
        working = stripSeasonQualifierLocal(working);
        Matcher trail = TRAILING_TV_SEASON_DIGIT.matcher(working);
        if (!trail.matches()) trail = TRAILING_TV_SEASON_ROMAN_CJK.matcher(working);
        if (!trail.matches()) trail = TRAILING_TV_SEASON_ROMAN_LATIN.matcher(working);
        if (trail.matches()) {
            String base = trail.group(1).replaceAll("[\\s·:：\\-—]+$", "").trim();
            if (base.length() >= 2 && !base.matches("(?i).*(?:1080|720|2160|4k)$")) {
                working = base;
            }
        }
        return working.length() >= 2 ? working : trimmed;
    }

    /**
     * Splits TMDB's 2026 BCP-47 {@code data-language="zh-CN"} / {@code "zh-Hans-CN"} / {@code
     * "zh-Hant-TW"} / {@code "en-US"} attributes as well as legacy {@code data-language="zh"
     * data-region="CN"} pairs into normalized {@code [lang, region]}.
     */
    static String[] parseLanguageAndRegion(String rawLanguage, String rawRegion) {
        String rawLang = rawLanguage == null ? "" : rawLanguage.trim();
        String reg = rawRegion == null ? "" : rawRegion.trim().toUpperCase(Locale.ROOT);
        if (rawLang.isEmpty()) {
            return new String[] {"", reg};
        }
        String[] parts = rawLang.split("[-_]");
        String baseLang = parts[0].trim().toLowerCase(Locale.ROOT);
        String script = "";
        for (int i = 1; i < parts.length; i++) {
            String sub = parts[i].trim();
            if (sub.isEmpty()) continue;
            if (reg.isEmpty() && sub.matches("[A-Za-z]{2}")) {
                reg = sub.toUpperCase(Locale.ROOT);
            } else if (script.isEmpty() && sub.matches("[A-Za-z]{4}")) {
                script = sub.toLowerCase(Locale.ROOT);
            }
        }
        if (reg.isEmpty() && ("zh".equals(baseLang) || "cn".equals(baseLang))) {
            if ("hans".equals(script)) reg = "CN";
            else if ("hant".equals(script)) reg = "TW";
        }
        return new String[] {baseLang, reg};
    }

    private static Match resolveWorkWithSeasonFallback(
            Session web,
            Document initialSearch,
            String type,
            String title,
            String target,
            String year)
            throws IOException {
        Match work = matchSearch(initialSearch, type, target, year);
        if (work != null) return work;
        if ("tv".equals(type)) {
            String tvBase = stripTvSeasonQualifier(title);
            String tvBaseKey = titleKey(tvBase);
            if (!tvBase.isEmpty() && !tvBaseKey.equals(target) && tvBaseKey.length() >= 2) {
                work = matchTvParentSeriesSearch(initialSearch, tvBaseKey, year);
                if (work != null) return work;
                Document baseSearch =
                        web.get(
                                page("search/tv", "zh-CN")
                                        .addQueryParameter("query", tvBase)
                                        .build());
                return matchTvParentSeriesSearch(baseSearch, tvBaseKey, year);
            }
            return null;
        }
        // For movies, only strip explicit first-part qualifier ("第一部"/"第1部") so sequels such
        // as "流浪地球 第二部" / "封神第二部" never steal Part 1's ClearLogo when year is absent.
        String firstPartStripped = stripFirstInstallmentOnlyLocal(title);
        if (!firstPartStripped.isEmpty()
                && !titleKey(firstPartStripped).equals(target)
                && containsCjkLocal(firstPartStripped)) {
            Document baseSearch =
                    web.get(
                            page("search/" + type, "zh-CN")
                                    .addQueryParameter("query", firstPartStripped)
                                    .build());
            return matchSearch(baseSearch, type, titleKey(firstPartStripped), year);
        }
        return null;
    }

    private static Candidate findCandidate(
            String rawTitle, String rawYear, boolean tv, OkHttpClient client) {
        String title = TvTitleNormalizer.normalizeTitleForBackdrop(rawTitle);
        String year = TvTitleNormalizer.extractYearFallback(rawYear, rawTitle);
        String target = titleKey(title);
        if (target.isEmpty() || target.length() > 200) return Candidate.EMPTY;
        String type = tv ? "tv" : "movie";
        try {
            Session web = new Session(client);
            Document search =
                    web.get(
                            page("search/" + type, "zh-CN")
                                    .addQueryParameter("query", title)
                                    .build());
            Match work = resolveWorkWithSeasonFallback(web, search, type, title, target, year);
            if (work == null) return Candidate.EMPTY;
            Candidate chinese = chinese(web, type, work.id);
            if (!chinese.url.isEmpty()) return chinese;
            String enTarget = tv ? titleKey(stripTvSeasonQualifier(title)) : target;
            if (!englishName(enTarget) || !enTarget.equals(titleKey(work.localized)))
                return Candidate.EMPTY;
            // The English edition supplies an independent release title; its logo's alt text
            // belongs to this work even when the production's spoken language is not English.
            Document en = web.get(gallery(type, work.id, "en-US", "en").build());
            return select(en, true, enTarget);
        } catch (IOException unavailable) {
            return null;
        }
    }

    static String findSimplifiedLogoById(String mediaType, String tmdbId) {
        if (!("tv".equals(mediaType) || "movie".equals(mediaType))
                || tmdbId == null
                || !tmdbId.matches("[1-9][0-9]{0,9}")) return "";
        try {
            Candidate result =
                    chinese(
                            new Session(TvTmdbArtworkClient.getTmdbOkHttpClient()),
                            mediaType,
                            tmdbId);
            return result.simplified ? result.url : "";
        } catch (IOException unavailable) {
            return null;
        }
    }

    static String findTextlessPoster(String rawTitle, String rawYear, boolean tv) {
        String[] pair =
                findTextlessPosterAndBackdrop(
                        rawTitle, rawYear, tv, TvTmdbArtworkClient.getTmdbOkHttpClient());
        return pair == null ? "" : pair[0];
    }

    static String findTextlessBackdrop(String rawTitle, String rawYear, boolean tv) {
        String[] pair =
                findTextlessPosterAndBackdrop(
                        rawTitle, rawYear, tv, TvTmdbArtworkClient.getTmdbOkHttpClient());
        return pair == null ? "" : pair[1];
    }

    /**
     * Resolves high-resolution textless ({@code image_language=xx}, "无语言/高清无字") poster ({@code
     * w780}) and backdrop ({@code w1280}) from TMDB's public gallery even when no TMDB API key is
     * configured. Returns {@code [posterUrl, backdropUrl]} or {@code null} on transient failure.
     */
    static String[] findTextlessPosterAndBackdrop(
            String rawTitle, String rawYear, boolean tv, OkHttpClient client) {
        String title = TvTitleNormalizer.normalizeTitleForBackdrop(rawTitle);
        String year = TvTitleNormalizer.extractYearFallback(rawYear, rawTitle);
        String target = titleKey(title);
        if (target.isEmpty() || target.length() > 200) return new String[] {"", ""};
        String type = tv ? "tv" : "movie";
        String cacheKey = type + "#" + target + "#" + year;
        String[] cached = TEXTLESS_ART_CACHE.get(cacheKey);
        if (cached != null) return cached;
        try {
            Session web = new Session(client);
            Document search =
                    web.get(
                            page("search/" + type, "zh-CN")
                                    .addQueryParameter("query", title)
                                    .build());
            Match work = resolveWorkWithSeasonFallback(web, search, type, title, target, year);
            if (work == null && !year.isEmpty()) {
                work = matchSearch(search, type, target, "");
            }
            if (work == null) {
                String[] empty = new String[] {"", ""};
                TEXTLESS_ART_CACHE.put(cacheKey, empty);
                return empty;
            }
            String posterUrl = "";
            try {
                Document posterDoc =
                        web.get(
                                page(type + "/" + work.id + "/images/posters", "zh-CN")
                                        .addQueryParameter("image_language", "xx")
                                        .build());
                String posterFile = selectBestGalleryRasterFile(posterDoc, "posters", false);
                if (!posterFile.isEmpty()) {
                    posterUrl = CDN + "w780/" + posterFile;
                }
            } catch (IOException ignored) {
            }
            String backdropUrl = "";
            try {
                Document backdropDoc =
                        web.get(
                                page(type + "/" + work.id + "/images/backdrops", "zh-CN")
                                        .addQueryParameter("image_language", "xx")
                                        .build());
                String backdropFile = selectBestGalleryRasterFile(backdropDoc, "backdrops", true);
                if (!backdropFile.isEmpty()) {
                    backdropUrl = CDN + "w1280/" + backdropFile;
                }
            } catch (IOException ignored) {
            }
            String[] resolved = new String[] {posterUrl, backdropUrl};
            TEXTLESS_ART_CACHE.put(cacheKey, resolved);
            return resolved;
        } catch (IOException unavailable) {
            return null;
        }
    }

    static String selectBestGalleryRasterFile(Document doc, String listClass, boolean landscape) {
        if (doc == null) return "";
        Element panel = doc.selectFirst("section.user_images .results");
        Element root = panel != null ? panel : doc;
        String bestFile = "";
        int bestScore = Integer.MIN_VALUE;
        for (Element card : root.select("ul.images." + listClass + " > li")) {
            Element source = card.selectFirst(".image_content > a.image[href]");
            if (source == null) source = card.selectFirst("a[href*=/t/p/original/]");
            if (source == null) continue;
            Matcher path = ORIGINAL_RASTER.matcher(source.attr("href"));
            if (!path.matches()) continue;
            int w = 0;
            int h = 0;
            Matcher dm = SIZE_DIMS.matcher(card.text());
            if (dm.find()) {
                try {
                    w = Integer.parseInt(dm.group(1));
                    h = Integer.parseInt(dm.group(2));
                } catch (NumberFormatException ignored) {
                }
            }
            if (w > 0 && w < (landscape ? 960 : 500)) continue;
            if (w > 0 && h > 0) {
                if (landscape && w <= h) continue;
                if (!landscape && w >= h) continue;
            }
            int score = 100;
            if (landscape) {
                if (w >= 1920) score += 80;
                else if (w >= 1280) score += 50;
            } else {
                if (w >= 1400) score += 80;
                else if (w >= 1000) score += 60;
                else if (w >= 680) score += 30;
            }
            if (score > bestScore) {
                bestScore = score;
                bestFile = path.group(1);
                if (score >= 180) break;
            }
        }
        return bestFile;
    }

    private static Candidate chinese(Session web, String type, String id) throws IOException {
        Document doc = web.get(gallery(type, id, "zh-CN", "zh").build());
        Candidate best = select(doc, false, "");
        if (best.simplified) return best;
        // A busy gallery may paginate the Chinese group before its first mainland entry.
        for (String region : new String[] {"CN", "SG"}) {
            if (doc.selectFirst("a[href*=image_region=" + region + "]") == null) continue;
            Candidate regional =
                    select(
                            web.get(
                                    gallery(type, id, "zh-CN", "zh")
                                            .addQueryParameter("image_region", region)
                                            .build()),
                            false,
                            "");
            if (regional.simplified) return regional;
        }
        return best;
    }

    private static HttpUrl.Builder page(String path, String locale) {
        return new HttpUrl.Builder()
                .scheme("https")
                .host(HOST)
                .addPathSegments(path)
                .addQueryParameter("language", locale);
    }

    private static HttpUrl.Builder gallery(String type, String id, String locale, String lang) {
        return page(type + "/" + id + "/images/logos", locale)
                .addQueryParameter("image_language", lang);
    }

    private static final class Match {
        final String id;
        final String localized;

        Match(String id, String localized) {
            this.id = id;
            this.localized = localized;
        }
    }

    private static Match matchSearch(Document doc, String type, String title, String year)
            throws IOException {
        Element results = doc.getElementById(type + "_results");
        if (results == null) throw new IOException("Unrecognized TMDB search page");
        String wantedYear = yearIn(year);
        Match match = null;
        for (Element heading : results.select("a[data-media-type] > h2")) {
            Element link = heading.parent();
            Matcher path = TITLE_PATH.matcher(link.attr("href"));
            if (!type.equals(link.attr("data-media-type"))
                    || !path.matches()
                    || !type.equals(path.group(1))) continue;
            Element localizedSpan = heading.selectFirst("span");
            String localized = localizedSpan == null ? heading.text() : localizedSpan.text();
            Element originalSpan = heading.selectFirst("span + span");
            String original =
                    originalSpan == null ? "" : originalSpan.text().replaceAll("^\\(|\\)$", "");
            if (!title.equals(titleKey(localized)) && !title.equals(titleKey(original))) continue;
            Element date = link.nextElementSibling();
            if (!wantedYear.isEmpty()
                    && (date == null
                            || !date.hasClass("release_date")
                            || !wantedYear.equals(yearIn(date.text())))) continue;
            if (match != null && !match.id.equals(path.group(2))) return null;
            match = new Match(path.group(2), localized);
        }
        // The next page could contain another identically named work.
        if (match != null
                && wantedYear.isEmpty()
                && results.selectFirst(".pagination a, a[rel=next], [data-next-page]") != null)
            return null;
        return match;
    }

    /**
     * Matches a TV season query's stripped base title (e.g. {@code "大王别慌张2"} (2026) -> {@code
     * "大王别慌张"} (2024)) against its unique parent TV series on TMDB. Enforces exact title equality
     * and bounds parent premiere year to {@code [seasonYear - 12, seasonYear]} so unrelated older
     * shows or future reboots never collide.
     */
    private static Match matchTvParentSeriesSearch(
            Document doc, String parentTitleKey, String seasonYear) throws IOException {
        Element results = doc.getElementById("tv_results");
        if (results == null) throw new IOException("Unrecognized TMDB search page");
        String wantedYearStr = yearIn(seasonYear);
        int wantedYearInt = 0;
        if (!wantedYearStr.isEmpty()) {
            try {
                wantedYearInt = Integer.parseInt(wantedYearStr);
            } catch (NumberFormatException ignored) {
            }
        }
        Match match = null;
        for (Element heading : results.select("a[data-media-type] > h2")) {
            Element link = heading.parent();
            Matcher path = TITLE_PATH.matcher(link.attr("href"));
            if (!"tv".equals(link.attr("data-media-type"))
                    || !path.matches()
                    || !"tv".equals(path.group(1))) continue;
            Element localizedSpan = heading.selectFirst("span");
            String localized = localizedSpan == null ? heading.text() : localizedSpan.text();
            Element originalSpan = heading.selectFirst("span + span");
            String original =
                    originalSpan == null ? "" : originalSpan.text().replaceAll("^\\(|\\)$", "");
            if (!parentTitleKey.equals(titleKey(localized))
                    && !parentTitleKey.equals(titleKey(original))) continue;
            if (wantedYearInt > 0) {
                Element date = link.nextElementSibling();
                if (date == null || !date.hasClass("release_date")) continue;
                String itemYearStr = yearIn(date.text());
                if (itemYearStr.isEmpty()) continue;
                int itemYearInt;
                try {
                    itemYearInt = Integer.parseInt(itemYearStr);
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (itemYearInt > wantedYearInt || (wantedYearInt - itemYearInt) > 12) continue;
            }
            if (match != null && !match.id.equals(path.group(2))) return null;
            match = new Match(path.group(2), localized);
        }
        if (match != null
                && wantedYearInt <= 0
                && results.selectFirst(".pagination a, a[rel=next], [data-next-page]") != null)
            return null;
        return match;
    }

    static String titleKey(String raw) {
        if (raw == null) return "";
        String norm =
                Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).trim();
        norm = TITLE_INTERPUNCT.matcher(norm).replaceAll(" ");
        norm = norm.replaceAll("\\s+", " ").trim();
        // Remove whitespace strictly between CJK characters so "哈利·波特" and "哈利波特" match
        // identically without fusing distinct English words.
        String prev;
        do {
            prev = norm;
            norm = CJK_SPACE_CJK.matcher(norm).replaceAll("$1$2");
        } while (!norm.equals(prev));
        return norm;
    }

    private static String yearIn(String raw) {
        Matcher m = YEAR.matcher(raw == null ? "" : raw);
        return m.find() ? m.group() : "";
    }

    private static boolean englishName(String key) {
        if (key.matches("[0-9][0-9 :./-]*")) return true;
        boolean latin = false;
        for (int offset = 0; offset < key.length(); ) {
            int c = key.codePointAt(offset);
            offset += Character.charCount(c);
            if (!Character.isLetter(c)) continue;
            if (c < 'a' || c > 'z') return false;
            latin = true;
        }
        return latin;
    }

    static final class Candidate {
        private static final Candidate EMPTY = new Candidate(0, "");
        private final int rank;
        final boolean simplified;
        final String url;

        Candidate(int rank, String url) {
            this.rank = rank;
            this.simplified = rank == 3;
            this.url = url;
        }
    }

    static final class LogoChoice {
        final String url;
        final String language;
        final String region;
        final int width;
        final int height;
        final int rank;

        LogoChoice(String url, String language, String region, int width, int height, int rank) {
            this.url = url == null ? "" : url;
            this.language = language == null ? "" : language;
            this.region = region == null ? "" : region;
            this.width = width;
            this.height = height;
            this.rank = rank;
        }

        String label() {
            String langTag;
            String l = language.toLowerCase(Locale.ROOT);
            String r = region.toUpperCase(Locale.ROOT);
            if ("zh".equals(l) || "cn".equals(l)) {
                if ("CN".equals(r) || "SG".equals(r)) langTag = "简体中文 · " + r;
                else if ("TW".equals(r) || "HK".equals(r) || "MO".equals(r))
                    langTag = "繁体中文 · " + r;
                else langTag = "中文";
            } else if ("en".equals(l)) {
                langTag = r.isEmpty() ? "英文 · EN" : ("英文 · " + r);
            } else if ("ja".equals(l)) {
                langTag = "日文 · JA";
            } else if ("ko".equals(l)) {
                langTag = "韩文 · KO";
            } else if (l.isEmpty()) {
                langTag = "无语言标签";
            } else {
                langTag = l.toUpperCase(Locale.ROOT) + (r.isEmpty() ? "" : " · " + r);
            }
            if (width > 0 && height > 0) {
                return langTag + "  (" + width + "×" + height + ")";
            }
            return langTag;
        }
    }

    static final class WebSearchHit {
        final String mediaType;
        final String tmdbId;
        final String title;
        final String originalTitle;
        final String year;
        final String posterUrl;
        final String overview;

        WebSearchHit(
                String mediaType,
                String tmdbId,
                String title,
                String originalTitle,
                String year,
                String posterUrl,
                String overview) {
            this.mediaType = mediaType;
            this.tmdbId = tmdbId;
            this.title = title;
            this.originalTitle = originalTitle;
            this.year = year;
            this.posterUrl = posterUrl;
            this.overview = overview;
        }
    }

    static java.util.List<WebSearchHit> searchPublicWorks(String rawQuery) {
        return searchPublicWorks(rawQuery, TvTmdbArtworkClient.getTmdbOkHttpClient());
    }

    static java.util.List<WebSearchHit> searchPublicWorks(String rawQuery, OkHttpClient client) {
        java.util.List<WebSearchHit> out = new java.util.ArrayList<>();
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty() || query.length() > 160 || client == null) return out;
        Session web = new Session(client);
        for (String type : new String[] {"movie", "tv"}) {
            try {
                Document doc =
                        web.get(
                                page("search/" + type, "zh-CN")
                                        .addQueryParameter("query", query)
                                        .build());
                Element results = doc.getElementById(type + "_results");
                if (results == null) continue;
                int added = 0;
                java.util.LinkedHashSet<String> seenCardIds = new java.util.LinkedHashSet<>();
                for (Element card :
                        results.select(".card.v4.tight, div.card, div[data-object-id]")) {
                    // Skip outer containers wrapping nested result cards so metadata never mixes.
                    if (card.selectFirst("div.card, div[data-object-id]") != null
                            && card.selectFirst("div.card, div[data-object-id]") != card) {
                        continue;
                    }
                    Element heading = card.selectFirst("a[data-media-type] > h2");
                    if (heading == null) continue;
                    Element link = heading.parent();
                    if (link == null || !link.hasAttr("href")) continue;
                    Matcher path = TITLE_PATH.matcher(link.attr("href"));
                    if (!type.equals(link.attr("data-media-type"))
                            || !path.matches()
                            || !type.equals(path.group(1))) continue;
                    Element localizedSpan = heading.selectFirst("span");
                    String localized =
                            localizedSpan == null
                                    ? heading.text().trim()
                                    : localizedSpan.text().trim();
                    Element originalSpan = heading.selectFirst("span + span");
                    String original =
                            originalSpan == null
                                    ? ""
                                    : originalSpan.text().replaceAll("^\\(|\\)$", "").trim();
                    if (localized.isEmpty()) continue;
                    if (!seenCardIds.add(path.group(2))) continue;
                    Element date = card.selectFirst(".release_date");
                    String year = date == null ? "" : yearIn(date.text());
                    String poster = "";
                    Element img = card.selectFirst("img[src], img[data-src]");
                    if (img != null) {
                        String rawImg = img.hasAttr("src") ? img.attr("src") : img.attr("data-src");
                        if (rawImg != null && rawImg.startsWith("/t/p/")) {
                            poster = "https://image.tmdb.org" + rawImg;
                        } else if (rawImg != null
                                && (rawImg.startsWith("https://image.tmdb.org/")
                                        || rawImg.startsWith("https://media.themoviedb.org/"))) {
                            poster = rawImg;
                        }
                    }
                    Element ov = card.selectFirst(".overview p");
                    if (ov == null) ov = card.selectFirst("p");
                    String overview = ov == null ? "" : ov.text().trim();
                    out.add(
                            new WebSearchHit(
                                    type,
                                    path.group(2),
                                    localized,
                                    original,
                                    year,
                                    poster,
                                    overview));
                    if (++added >= 5) break;
                }
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    static java.util.List<LogoChoice> listLogoCandidatesById(String mediaType, String tmdbId) {
        return listLogoCandidatesById(mediaType, tmdbId, TvTmdbArtworkClient.getTmdbOkHttpClient());
    }

    static java.util.List<LogoChoice> listLogoCandidatesById(
            String mediaType, String tmdbId, OkHttpClient client) {
        java.util.List<LogoChoice> out = new java.util.ArrayList<>();
        if (!("tv".equals(mediaType) || "movie".equals(mediaType))
                || tmdbId == null
                || !tmdbId.matches("[1-9][0-9]{0,9}")
                || client == null) return out;
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        Session web = new Session(client);
        String[][] queries = {
            {"zh-CN", "zh", "CN"},
            {"zh-CN", "zh", ""},
            {"en-US", "en", ""}
        };
        for (String[] q : queries) {
            try {
                HttpUrl.Builder b = gallery(mediaType, tmdbId, q[0], q[1]);
                if (!q[2].isEmpty()) b.addQueryParameter("image_region", q[2]);
                Document doc = web.get(b.build());
                collectGalleryLogos(doc, q[1], seen, out);
            } catch (IOException ignored) {
            }
        }
        java.util.Collections.sort(
                out,
                (a, b) -> {
                    int r = Integer.compare(b.rank, a.rank);
                    if (r != 0) return r;
                    return Integer.compare(b.width, a.width);
                });
        return out;
    }

    private static String extractOriginalLogoFile(Element card, Element primarySource) {
        if (primarySource != null) {
            Matcher m = ORIGINAL.matcher(primarySource.attr("href"));
            if (m.matches()) return m.group(1);
        }
        Element fallbackLink = card.selectFirst("a[href*=/t/p/original/]");
        if (fallbackLink != null) {
            Matcher m = ORIGINAL.matcher(fallbackLink.attr("href"));
            if (m.matches()) return m.group(1);
        }
        String attrUrl = card.attr("data-image-url");
        if (attrUrl != null && !attrUrl.isEmpty()) {
            Matcher m = ORIGINAL.matcher(attrUrl);
            if (m.matches()) return m.group(1);
        }
        return "";
    }

    static void collectGalleryLogos(
            Document doc,
            String fallbackLang,
            java.util.Set<String> seen,
            java.util.List<LogoChoice> out) {
        if (doc == null) return;
        Element panel = doc.selectFirst("section.user_images .results");
        if (panel == null) return;
        for (Element card : panel.select("ul.images.logos > li")) {
            String kindAttr = card.attr("data-image-kind");
            Element tag = card.selectFirst("input[data-kind=title_logo][data-language]");
            if (tag == null && !kindAttr.isEmpty() && !"title_logo".equalsIgnoreCase(kindAttr))
                continue;
            Element source = card.selectFirst(".image_content > a.image[href]");
            String file = extractOriginalLogoFile(card, source);
            if (file.isEmpty()) continue;
            String rawLang;
            String rawRegion;
            if (tag != null) {
                rawLang = tag.attr("data-language");
                rawRegion = tag.attr("data-region");
            } else {
                rawLang = card.attr("data-language");
                if (rawLang.isEmpty()) rawLang = card.attr("data-image-language");
                if (rawLang.isEmpty()) rawLang = fallbackLang;
                rawRegion = card.attr("data-region");
            }
            String[] langReg = parseLanguageAndRegion(rawLang, rawRegion);
            String language = langReg[0];
            String region = langReg[1];
            int w = 0;
            int h = 0;
            try {
                String attrW = card.attr("data-image-width").trim();
                String attrH = card.attr("data-image-height").trim();
                if (!attrW.isEmpty() && !attrH.isEmpty()) {
                    w = Integer.parseInt(attrW);
                    h = Integer.parseInt(attrH);
                }
            } catch (NumberFormatException ignored) {
            }
            if (w <= 0 || h <= 0) {
                Matcher dm = SIZE_DIMS.matcher(card.text());
                if (dm.find()) {
                    try {
                        w = Integer.parseInt(dm.group(1));
                        h = Integer.parseInt(dm.group(2));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            String url = CDN + "w500/" + file;
            if (!seen.add(url)) continue;
            int rank = computeChoiceRank(language, region);
            out.add(new LogoChoice(url, language, region, w, h, rank));
        }
    }

    static int computeChoiceRank(String language, String region) {
        String l = language == null ? "" : language.toLowerCase(Locale.ROOT);
        String r = region == null ? "" : region.toUpperCase(Locale.ROOT);
        if ("zh".equals(l) || "cn".equals(l)) {
            if ("CN".equals(r) || "SG".equals(r)) return 50;
            if ("TW".equals(r) || "HK".equals(r) || "MO".equals(r)) return 30;
            return 40;
        }
        if ("en".equals(l)) return 20;
        if (l.isEmpty()) return 15;
        return 10;
    }

    private static Candidate select(Document doc, boolean english, String name) throws IOException {
        Element panel = doc.selectFirst("section.user_images .results");
        if (panel == null) throw new IOException("Unrecognized TMDB gallery");
        Candidate best = Candidate.EMPTY;
        boolean bestDarkBgReady = false;
        for (Element card : panel.select("ul.images.logos > li")) {
            Element tag = card.selectFirst("input[data-kind=title_logo][data-language]");
            String cardKind = card.attr("data-image-kind");
            String rawLang;
            String rawRegion;
            if (tag != null) {
                rawLang = tag.attr("data-language");
                rawRegion = tag.attr("data-region");
            } else if ("title_logo".equalsIgnoreCase(cardKind)) {
                rawLang = card.attr("data-language");
                if (rawLang.isEmpty()) {
                    rawLang = card.attr("data-image-language");
                }
                rawRegion = card.attr("data-region");
            } else {
                continue;
            }
            String[] langReg = parseLanguageAndRegion(rawLang, rawRegion);
            String language = langReg[0];
            String region = langReg[1];
            Element source = card.selectFirst(".image_content > a.image[href]");
            String file = extractOriginalLogoFile(card, source);
            if (file.isEmpty()) continue;
            int rank;
            if (english) {
                Element image =
                        source != null
                                ? source.selectFirst("img[alt]")
                                : card.selectFirst("img[alt]");
                if (image == null
                        || !"en".equals(language)
                        || !name.equals(titleKey(image.attr("alt")))) continue;
                rank = 1;
            } else {
                if (!"zh".equals(language)) continue;
                if ("CN".equals(region) || "SG".equals(region)) rank = 3;
                else if ("TW".equals(region) || "HK".equals(region) || "MO".equals(region))
                    rank = 1;
                else rank = 2;
            }
            boolean darkBgReady = card.selectFirst(".checkerboard_dark") != null;
            if (rank > best.rank || (rank == best.rank && darkBgReady && !bestDarkBgReady)) {
                // TMDB's 500px rendition retains PNG transparency and avoids decoding a 4K
                // original; among equal-rank logos, prefer light-ink logos designed for dark UI.
                best = new Candidate(rank, CDN + "w500/" + file);
                bestDarkBgReady = darkBgReady;
            }
        }
        return best;
    }

    private static final class Session {
        final OkHttpClient client;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);

        Session(OkHttpClient configured) {
            client =
                    configured
                            .newBuilder()
                            .followRedirects(false)
                            .followSslRedirects(false)
                            .build();
        }

        Document get(HttpUrl url) throws IOException {
            for (int hop = 0; hop < 3; hop++) {
                RequestScope.checkCurrent();
                if (!url.isHttps()
                        || !HOST.equals(url.host())
                        || url.port() != 443
                        || !url.username().isEmpty()
                        || !url.password().isEmpty()
                        || deadline - System.nanoTime() <= 0)
                    throw new IOException("TMDB lookup unavailable");
                Call call =
                        client.newCall(
                                new Request.Builder()
                                        .url(url)
                                        .header("Accept", "text/html")
                                        .header("Accept-Language", "zh-CN,en;q=0.5")
                                        .build());
                call.timeout().deadlineNanoTime(deadline);
                Runnable cancel = call::cancel;
                RequestScope.onCancel(cancel);
                try (Response response = call.execute()) {
                    if (response.isRedirect()) {
                        String location = response.header("Location");
                        HttpUrl next = location == null ? null : url.resolve(location);
                        if (next == null) throw new IOException("Invalid TMDB redirect");
                        url = next;
                        continue;
                    }
                    if (!response.isSuccessful())
                        throw new IOException("TMDB HTTP " + response.code());
                    ResponseBody body = response.body();
                    if (body == null
                            || body.contentLength() > MAX_HTML
                            || body.source().request(MAX_HTML + 1L))
                        throw new IOException("Invalid TMDB response size");
                    RequestScope.checkCurrent();
                    return Jsoup.parse(body.string());
                } finally {
                    RequestScope.offCancel(cancel);
                }
            }
            throw new IOException("Too many TMDB redirects");
        }
    }
}
