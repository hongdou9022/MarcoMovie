// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A reversible display overlay. The provider's video, episode names and URLs always
 * remain unchanged so corrections cannot migrate a bookmark or retarget playback.
 */
final class MobileSeriesScrape {
    private static final Pattern NORMALIZE_SEP_PATTERN = Pattern.compile("[\\s·:：._-]+");
    private static final Pattern EXPLICIT_SEASON_TAIL_PATTERN =
            Pattern.compile(
                    "(?i).*?(第\\s*[一二三四五六七八九十百零两0-9]+\\s*季|season\\s*[0-9]+|s[0-9]{1,2})[)）\\]】]?\\s*$");
    private static final Pattern YEAR_4DIGIT_PATTERN = Pattern.compile("(19|20)[0-9]{2}");
    private static final Pattern POSITIVE_ID_PATTERN = Pattern.compile("[1-9][0-9]*");
    private static final Pattern SPECIAL_EP_PATTERN =
            Pattern.compile("(?i).*(预告|花絮|彩蛋|特辑|番外|先导|特别篇|SP[0-9]+|OVA|PV).*");
    private static final Pattern EPISODE_LABEL_PATTERN =
            Pattern.compile(
                    "(?i)^(?:S([0-9]{1,2})\\s*[._ -]?E|(?:第([一二三四五六七八九十百零两0-9]+)季)?第|EP?\\s*)?([一二三四五六七八九十百零两0-9]{1,4})(?:[集话]|(?=[\\s·:：._-]|$)).*$");

    private static final class CachedKey {
        final String subscription;
        final String site;
        final String id;
        final String title;
        final String uuidKey;

        CachedKey(String subscription, String site, String id, String title, String uuidKey) {
            this.subscription = subscription;
            this.site = site;
            this.id = id;
            this.title = title;
            this.uuidKey = uuidKey;
        }
    }

    private static final class CachedSeason {
        final String input;
        final int result;

        CachedSeason(String input, int result) {
            this.input = input;
            this.result = result;
        }
    }

    private static volatile CachedKey cachedKey;
    private static volatile CachedSeason cachedSeason;

    private MobileSeriesScrape() {}

    static String key(String subscription, String site, String id, String title) {
        if (site == null
                || site.trim().isEmpty()
                || id == null
                || id.trim().isEmpty()
                || title == null
                || title.trim().isEmpty()) return "";
        CachedKey snap = cachedKey;
        if (snap != null
                && Objects.equals(subscription, snap.subscription)
                && site.equals(snap.site)
                && id.equals(snap.id)
                && title.equals(snap.title)) {
            return snap.uuidKey;
        }
        String raw = new JSONArray().put(subscription).put(site).put(id).put(title).toString();
        String computed = UUID.nameUUIDFromBytes(raw.getBytes(StandardCharsets.UTF_8)).toString();
        cachedKey = new CachedKey(subscription, site, id, title, computed);
        return computed;
    }

    static String key(MainActivity a, Cms.Site site, Cms.Video video) {
        if (a == null || a.privateMode || site == null || video == null) return "";
        return key(
                a.prefs.getString(Prefs.ACTIVE_SUBSCRIPTION_ID, ""),
                site.key,
                video.id,
                video.title == null || video.title.trim().isEmpty()
                        ? ""
                        : new JSONArray()
                                .put(video.title)
                                .put(video.year == null ? "" : video.year.trim())
                                .toString());
    }

    private static SharedPreferences store(MainActivity a) {
        return a.getSharedPreferences("mobile_series_overlays_v1", Context.MODE_PRIVATE);
    }

    static boolean isDisabledBinding(JSONObject obj) {
        return obj != null && obj.optBoolean("disabled", false);
    }

    static JSONObject createDisabledBinding() {
        try {
            return new JSONObject().put("disabled", true);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static JSONObject loadRaw(MainActivity a, Cms.Site site, Cms.Video video) {
        String k = key(a, site, video);
        if (k.isEmpty()) return null;
        try {
            String raw = store(a).getString(k, null);
            return raw == null ? null : new JSONObject(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    static boolean isScrapeDisabled(MainActivity a, Cms.Site site, Cms.Video video) {
        return isDisabledBinding(loadRaw(a, site, video));
    }

    static boolean setScrapeDisabled(
            MainActivity a, Cms.Site site, Cms.Video video, boolean disabled) {
        String k = key(a, site, video);
        if (k.isEmpty() || a == null || a.privateMode) return false;
        if (disabled) {
            return save(a, k, createDisabledBinding(), true);
        }
        JSONObject cur = loadRaw(a, site, video);
        if (isDisabledBinding(cur)) {
            return save(a, k, null, true);
        }
        return true;
    }

    static JSONObject load(MainActivity a, Cms.Site site, Cms.Video video) {
        JSONObject parsed = loadRaw(a, site, video);
        return isDisabledBinding(parsed) ? null : parsed;
    }

    static boolean save(MainActivity a, String k, JSONObject binding, boolean replace) {
        if (k.isEmpty() || a.privateMode) return false;
        SharedPreferences prefs = store(a);
        if (!replace && prefs.contains(k)) return false;
        if (binding == null) prefs.edit().remove(k).apply();
        else prefs.edit().putString(k, binding.toString()).apply();
        return true;
    }

    static String normalized(String title) {
        return NORMALIZE_SEP_PATTERN
                .matcher(EpisodeNameCleaner.cleanSearchTitle(title))
                .replaceAll("")
                .toLowerCase(Locale.ROOT);
    }

    static int season(String title) {
        if (title != null) {
            CachedSeason snap = cachedSeason;
            if (snap != null && title.equals(snap.input)) {
                return snap.result;
            }
        }
        String text = EpisodeNameCleaner.cleanSearchTitle(title);
        int res;
        if (!EXPLICIT_SEASON_TAIL_PATTERN.matcher(text).matches()) {
            res = 0;
        } else {
            SeasonParser.SeasonMeta parsed = SeasonParser.parseSeasonMeta(text);
            res = parsed.explicit ? parsed.seasonNumber : -1;
        }
        if (title != null) {
            cachedSeason = new CachedSeason(title, res);
        }
        return res;
    }

    static String kind(Cms.Video v) {
        TmdbService.StrictDetailQuery query = TmdbService.strictDetailQuery(v);
        return query == null ? "" : query.type;
    }

    static JSONObject exact(Cms.Video v, List<JSONObject> candidates) {
        String title = normalized(v.title),
                kind = kind(v),
                year = v.year == null ? "" : v.year.trim();
        if (title.isEmpty()
                || kind.isEmpty()
                || !YEAR_4DIGIT_PATTERN.matcher(year).matches()
                || season(v.title) < 0) return null;
        JSONObject match = null;
        for (JSONObject c : candidates) {
            if (!title.equals(normalized(c.optString("title")))
                    || !kind.equals(c.optString("kind"))
                    || !year.equals(c.optString("year"))
                    || season(v.title) != season(c.optString("title"))
                    || !POSITIVE_ID_PATTERN.matcher(c.optString("id")).matches()) continue;
            if ("bangumi".equals(c.optString("provider")) && c.optInt("count") <= 1) return null;
            if (match != null
                    && (!match.optString("id").equals(c.optString("id"))
                            || !match.optString("provider").equals(c.optString("provider"))))
                return null;
            match = c;
        }
        return match;
    }

    static String episodeTitle(
            MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode episode) {
        if (episode == null || video == null) return "";
        return episodeTitle(load(a, site, video), video.title, episode.name);
    }

    static String episodeTitle(JSONObject binding, String work, String raw) {
        return lookupEpisodeField(binding, "episodes", work, raw);
    }

    static String episodeOverview(JSONObject binding, String work, String raw) {
        return lookupEpisodeField(binding, "episodeOverviews", work, raw);
    }

    private static String lookupEpisodeField(
            JSONObject binding, String fieldKey, String work, String raw) {
        if (binding == null
                || isDisabledBinding(binding)
                || raw == null
                || !"tv".equals(binding.optString("kind"))) return "";
        JSONObject values = binding.optJSONObject(fieldKey);
        if (values == null) return "";
        String label = raw.trim();
        if (SPECIAL_EP_PATTERN.matcher(label).matches()) return "";
        // Never use the visible row index: the user may have reversed, filtered or offset the line.
        Matcher m = EPISODE_LABEL_PATTERN.matcher(label);
        if (!m.matches()) return "";
        int requested = season(binding.optString("title"));
        if (requested == 0) requested = season(work);
        if (requested < 0) return "";
        String explicit = m.group(1) != null ? m.group(1) : m.group(2);
        if (explicit != null
                && EpisodeNameCleaner.parseChineseInt(explicit, 0) != Math.max(1, requested))
            return "";
        int ep = EpisodeNameCleaner.parseChineseInt(m.group(3), 0);
        if (ep <= 0) return "";
        int target = ep + binding.optInt("offset", 0);
        return target <= 0 ? "" : Cms.optSafeString(values, String.valueOf(target), "").trim();
    }
}
