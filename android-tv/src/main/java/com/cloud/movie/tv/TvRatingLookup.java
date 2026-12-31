package com.cloud.movie.tv;

import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** One video, one immutable device profile. All requests run on the rating worker. */
final class TvRatingLookup {
    interface Transport {
        JSONObject get(String url, String bearer) throws Exception;
    }

    static final class Result {
        static final Result EMPTY = new Result(-1, -1, -1);
        final double tmdb;
        final int mdb, rotten;

        Result(double score, int aggregate, int critics) {
            tmdb = score;
            mdb = aggregate;
            rotten = critics;
        }

        String tmdbLabel() {
            return tmdb > 0 ? String.format(Locale.US, "TMDB %.1f", tmdb) : "";
        }

        String mdbLabel() {
            return mdb >= 0 ? "MDBList " + mdb : "";
        }

        String rottenLabel() {
            return rotten >= 0 ? "烂番茄 " + rotten + "%" : "";
        }

        String playerLabel() {
            StringBuilder out = new StringBuilder();
            for (String part : new String[] {tmdbLabel(), mdbLabel(), rottenLabel()}) {
                if (part.isEmpty()) continue;
                if (out.length() > 0) out.append("   ");
                out.append(part);
            }
            return out.toString();
        }
    }

    static final class Target {
        final String type, tmdb, imdb, title, year, originalTitle;

        Target(String type, String tmdb, String imdb, String title, String year) {
            this(type, tmdb, imdb, title, year, "");
        }

        private Target(
                String type,
                String tmdb,
                String imdb,
                String title,
                String year,
                String originalTitle) {
            this.type = type;
            this.tmdb = tmdb;
            this.imdb = imdb;
            this.title = title == null ? "" : title.trim();
            this.year = year != null && year.trim().matches("[12][0-9]{3}") ? year.trim() : "";
            this.originalTitle = originalTitle;
        }

        static Target from(Cms.Video v) {
            if (!v.tmdbSeriesId.isEmpty() && !v.tmdbMovieId.isEmpty()) return null;
            String type = v.tmdbType, id = v.tmdbId;
            if (!v.tmdbMovieId.isEmpty()) {
                type = "movie";
                id = v.tmdbMovieId;
            } else if (!v.tmdbSeriesId.isEmpty() || !v.imdbSeriesId.isEmpty()) {
                type = "tv";
                if (!v.tmdbSeriesId.isEmpty()) id = v.tmdbSeriesId;
            } else if (type.isEmpty() && !v.ratingType.isEmpty()) {
                type = v.ratingType;
            } else if (type.isEmpty() && id.isEmpty()) {
                if ((v.tag != null && v.tag.contains("电影"))
                        || (v.genre != null && v.genre.contains("电影"))) type = "movie";
                else if (ImmersivePoster.likelySeries(v)) type = "tv";
            }
            if (!id.isEmpty() && !id.matches("[1-9][0-9]{0,9}")) return null;
            if (!v.tmdbId.isEmpty() && !v.tmdbId.equals(id)) return null;
            if (!v.tmdbType.isEmpty() && !v.tmdbType.equals(type)) return null;
            String imdb = v.imdbSeriesId.isEmpty() ? v.imdbId : v.imdbSeriesId;
            if (!imdb.isEmpty() && !imdb.matches("tt[0-9]{5,12}")) return null;
            if (!v.imdbId.isEmpty() && !v.imdbId.equals(imdb)) return null;
            return new Target(type, id, imdb, v.title, v.year, v.ratingOriginalTitle);
        }

        boolean identified() {
            return !type.isEmpty() && (!tmdb.isEmpty() || !imdb.isEmpty());
        }

        String key() {
            return type + ":" + tmdb + ":" + imdb + ":" + year + ":" + originalTitle + ":" + title;
        }
    }

    /** Per profile, never persisted. Completed entries retain neither profile nor request URLs. */
    static final class Cache {
        private static final class Entry {
            final Result value;
            final long expires;

            Entry(Result result, long lifetimeMs) {
                value = result;
                expires = System.nanoTime() + lifetimeMs * 1000000L;
            }
        }

        private final LinkedHashMap<String, Entry> saved = new LinkedHashMap<>();
        private final SingleFlight<Result> pending = new SingleFlight<>();

        Result get(Target target, TvRatingLookup lookup) throws Exception {
            if (target == null) return Result.EMPTY;
            String key = target.key();
            return pending.get(
                    key,
                    () -> {
                        synchronized (saved) {
                            Entry entry = saved.get(key);
                            if (entry != null && entry.expires - System.nanoTime() > 0)
                                return entry.value;
                        }
                        Result result = lookup.lookup(target);
                        TvWebsiteMetadata p = lookup.profile;
                        boolean missing =
                                p.showTmdb && result.tmdb <= 0
                                        || p.showMdb && result.mdb < 0
                                        || p.managed && p.showRotten && result.rotten < 0;
                        synchronized (saved) {
                            saved.put(key, new Entry(result, missing ? 30000 : 600000));
                            if (saved.size() > 64) saved.remove(saved.keySet().iterator().next());
                        }
                        return result;
                    });
        }
    }

    private static final String MDB = "https://api.mdblist.com/";
    private final TvWebsiteMetadata profile;
    private final Transport http;

    TvRatingLookup(TvWebsiteMetadata profile, Transport http) {
        this.profile = profile;
        this.http = http;
    }

    private JSONObject tmdb(String path) {
        try {
            String url =
                    (profile.apiProxy.isEmpty() ? "https://api.themoviedb.org" : profile.apiProxy)
                            + "/3/"
                            + path
                            + (path.contains("?") ? "&" : "?")
                            + "language="
                            + profile.language;
            String token = profile.credential;
            boolean bearer = TvTmdbArtworkClient.isBearerToken(token);
            return http.get(bearer ? url : url + "&api_key=" + token, bearer ? token : "");
        } catch (Exception unavailable) {
            return null; // Never log URLs, tokens or transport exceptions.
        }
    }

    private JSONObject mdb(String path) {
        try {
            return http.get(
                    MDB
                            + path
                            + (path.contains("?") ? "&" : "?")
                            + "apikey="
                            + profile.mdbCredential,
                    "");
        } catch (Exception unavailable) {
            return null;
        }
    }

    private static String field(JSONObject obj, String... keys) {
        if (obj != null)
            for (String key : keys) {
                if (!obj.isNull(key) && !obj.optString(key).trim().isEmpty())
                    return obj.optString(key).trim();
            }
        return "";
    }

    private static String typeOf(JSONObject row) {
        String kind = field(row, "media_type", "mediatype", "type").toLowerCase(Locale.ROOT);
        if ("show".equals(kind) || "series".equals(kind)) return "tv";
        return kind;
    }

    private static String external(JSONObject row, String provider) {
        String value = field(row, provider + "_id", provider + "id");
        // MDBList search returns ids.tmdbid / ids.imdbid, while item details use ids.tmdb /
        // ids.imdb.
        if (value.isEmpty()) value = field(row.optJSONObject("ids"), provider, provider + "id");
        return value;
    }

    private static boolean matchesYear(Target target, JSONObject row, boolean require) {
        if (target.year.isEmpty()) return true;
        String date = field(row, "release_date", "first_air_date", "year");
        return date.isEmpty()
                ? !require
                : date.equals(target.year) || date.startsWith(target.year + "-");
    }

    private static String normalized(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[\\s·:：\\-—]", "");
    }

    // A local CMS id and a top-level MDBList id are never TMDB ids. A title alone
    // must resolve uniquely, across movie/show and remakes, before any score is used.
    private static Target choose(Target input, JSONArray rows, boolean isMdb, String knownType) {
        if (rows == null) return null;
        String title = normalized(input.title);
        Target best = null;
        for (int i = 0; i < rows.length(); ++i) {
            JSONObject r = rows.optJSONObject(i);
            if (r == null) continue;
            String type = knownType.isEmpty() ? typeOf(r) : knownType;
            if (isMdb && type.isEmpty()) type = input.type;
            if (!"movie".equals(type) && !"tv".equals(type)) continue;
            if (!input.type.isEmpty() && !type.equals(input.type)) continue;
            String id = isMdb ? external(r, "tmdb") : field(r, "id");
            String imdb = isMdb ? external(r, "imdb") : input.imdb;
            if (!id.matches("[1-9][0-9]{0,9}")) id = "";
            if (!imdb.matches("tt[0-9]{5,12}")) imdb = "";
            if (!input.tmdb.isEmpty() && !input.tmdb.equals(id)) continue;
            if (!input.imdb.isEmpty() && !input.imdb.equals(imdb)) continue;
            if (id.isEmpty() && imdb.isEmpty()) continue;
            if (!matchesYear(input, r, knownType.isEmpty())) continue;
            if (knownType.isEmpty()
                    && (title.isEmpty()
                            || !(title.equals(normalized(field(r, "title", "name")))
                                    || title.equals(
                                            normalized(
                                                    field(r, "original_title", "original_name"))))))
                continue;
            Target found = new Target(type, id, imdb, input.title, input.year);
            // An ambiguous response must not turn into an apparently unique result on another
            // index.
            if (best != null && !found.key().equals(best.key()))
                throw new IllegalArgumentException("ambiguous rating identity");
            best = found;
        }
        return best;
    }

    private Target find(Target q, boolean useTmdb, boolean useMdb) throws Exception {
        if (!q.tmdb.isEmpty() && !q.type.isEmpty()) return q;
        if (!q.imdb.isEmpty() && useTmdb) {
            JSONObject r = tmdb("find/" + q.imdb + "?external_source=imdb_id");
            if (r != null) {
                Target film = choose(q, r.optJSONArray("movie_results"), false, "movie");
                Target series = choose(q, r.optJSONArray("tv_results"), false, "tv");
                if (film != null && series != null) return null;
                if (film != null || series != null) return film != null ? film : series;
            }
        }
        if (q.identified()) return q;
        if (q.title.isEmpty() || q.title.length() > 180) return null;
        if (useTmdb && q.imdb.isEmpty()) {
            JSONObject r = tmdb("search/multi?query=" + URLEncoder.encode(q.title, "UTF-8"));
            if (r != null) {
                if (q.year.isEmpty() && q.tmdb.isEmpty() && r.optInt("total_pages", 1) > 1)
                    return null;
                Target found = choose(q, r.optJSONArray("results"), false, "");
                if (found != null) return found;
            }
        }
        if (!useMdb) return null;
        String kind = q.type.isEmpty() ? "any" : "tv".equals(q.type) ? "show" : "movie";
        Target match = searchMdb(q, kind);
        if (match != null
                || q.type.isEmpty()
                || q.year.isEmpty()
                || q.originalTitle.isEmpty()
                || normalized(q.title).equals(normalized(q.originalTitle))) return match;
        // Only one exact original-title retry with the same type, year and any known provider id.
        return searchMdb(new Target(q.type, q.tmdb, q.imdb, q.originalTitle, q.year), kind);
    }

    private Target searchMdb(Target q, String kind) throws Exception {
        JSONObject r =
                mdb(
                        "search/"
                                + kind
                                + "?query="
                                + URLEncoder.encode(q.title, "UTF-8")
                                + (q.year.isEmpty() ? "" : "&year=" + q.year));
        JSONArray rows = r == null ? null : r.optJSONArray("search");
        if (rows == null || r.optInt("total", 0) > rows.length())
            throw new IllegalArgumentException("incomplete MDBList search");
        return choose(q, rows, true, "");
    }

    private static double number(JSONObject obj, String key, double max) {
        double v = obj.optDouble(key, -1);
        return v >= 0 && v <= max ? v : -1;
    }

    private static boolean consistent(Target q, JSONObject r, boolean isMdb) {
        if (r == null || !matchesYear(q, r, false)) return false;
        String type = typeOf(r);
        // TMDB series details also have a "type" (e.g. "Scripted"), unrelated to media_type.
        if (!isMdb) type = field(r, "media_type");
        if (!type.isEmpty() && !type.equals(q.type)) return false;
        String id = isMdb ? external(r, "tmdb") : field(r, "id");
        String imdb = external(r, "imdb");
        if (!isMdb && !q.tmdb.equals(id)) return false;
        if (!q.tmdb.isEmpty() && !id.isEmpty() && !q.tmdb.equals(id)) return false;
        return q.imdb.isEmpty() || imdb.isEmpty() || q.imdb.equals(imdb);
    }

    Result lookup(Target input) {
        boolean useTmdb = profile.showTmdb && !profile.credential.isEmpty();
        boolean useMdb =
                (profile.showMdb || profile.showRotten || profile.showTmdb)
                        && !profile.mdbCredential.isEmpty();
        if (input == null || (!useTmdb && !useMdb)) return Result.EMPTY;
        Target q;
        try {
            q = find(input, useTmdb, useMdb);
        } catch (Exception invalid) {
            return Result.EMPTY;
        }
        if (q == null) return Result.EMPTY;
        double tmdb = -1;
        int mdb = -1, rotten = -1;
        if (useTmdb && !q.tmdb.isEmpty()) {
            JSONObject r = tmdb(q.type + "/" + q.tmdb);
            if (consistent(q, r, false)) {
                if (r.optInt("vote_count", 1) > 0) tmdb = number(r, "vote_average", 10);
                String imdb = external(r, "imdb");
                if (q.imdb.isEmpty() && imdb.matches("tt[0-9]{5,12}"))
                    q = new Target(q.type, q.tmdb, imdb, q.title, q.year);
            }
        }
        if (useMdb && (profile.showMdb || profile.showRotten || tmdb <= 0)) {
            String provider = !q.tmdb.isEmpty() ? "tmdb" : "imdb";
            String kind = "tv".equals(q.type) ? "show" : "movie";
            JSONObject r = mdb(provider + "/" + kind + "/" + (!q.tmdb.isEmpty() ? q.tmdb : q.imdb));
            if (consistent(q, r, true)) {
                if (profile.showMdb) mdb = (int) Math.round(number(r, "score", 100));
                JSONArray ratings = r.optJSONArray("ratings");
                for (int i = 0; ratings != null && i < ratings.length(); ++i) {
                    JSONObject rating = ratings.optJSONObject(i);
                    if (rating == null) continue;
                    String source = field(rating, "source");
                    double value = number(rating, "value", 100);
                    double score = number(rating, "score", 100);
                    if (profile.showRotten && "tomatoes".equals(source))
                        rotten = (int) Math.round(value >= 0 ? value : score);
                    if (profile.showTmdb && tmdb <= 0 && "tmdb".equals(source)) {
                        if (value > 0) tmdb = value > 10 ? value / 10 : value;
                        else if (score > 0) tmdb = score / 10;
                    }
                }
            }
        }
        return new Result(tmdb, mdb, rotten);
    }
}
