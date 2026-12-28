package com.cloud.movie.tv;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative episode matching and bounded line recovery. */
final class PlaybackLineSelection {
    private static final Pattern SEASON_EP = Pattern.compile("(?i)^s(\\d{1,3})e(\\d{1,5})$");
    private static final Pattern EP =
            Pattern.compile("(?i)^(?:第|ep(?:isode)?\\s*)?(\\d{1,5})(?:集|话|話|期)?$");
    private static final Pattern CN_EP = Pattern.compile("^第[一二三四五六七八九十百零〇]+[集话話期]$");

    private PlaybackLineSelection() {}

    private static final Pattern HEAVY_TRACK =
            Pattern.compile(
                    "(?i)(?<!\\d)(?:[48]\\s*k|2160p?|4320p?|uhd|hevc|[hx][. ]?265|av1\\b|hdr|dolby[ -]?vision)|杜比视界|原盘");

    /** Stable partition of already ranked alternatives after an actual decoder failure. */
    static java.util.List<Cms.Line> decoderOrder(java.util.List<Cms.Line> ranked, boolean failed) {
        if (!failed || ranked == null || ranked.size() < 2) return ranked;
        java.util.List<Cms.Line> first = new java.util.ArrayList<>(),
                later = new java.util.ArrayList<>();
        for (Cms.Line line : ranked) {
            boolean heavy =
                    line != null && line.name != null && HEAVY_TRACK.matcher(line.name).find();
            (heavy ? later : first).add(line);
        }
        first.addAll(later);
        return first;
    }

    static String episodeKey(String name) {
        if (name == null) return "";
        String s = name.trim().toLowerCase(Locale.ROOT);
        if (s.equals("正片") || s.equals("feature")) return "feature";
        Matcher m = SEASON_EP.matcher(s);
        if (m.matches())
            return "s" + Integer.parseInt(m.group(1)) + "e" + Integer.parseInt(m.group(2));
        m = EP.matcher(s);
        if (m.matches()) {
            int n = Integer.parseInt(m.group(1));
            return n > 0 ? "e" + n : "";
        }
        if (CN_EP.matcher(s).matches()) {
            int n = HistoryResumeMatcher.extractEpisodeNumber(s);
            return n > 0 ? "e" + n : "";
        }
        return "";
    }

    static boolean sameEpisode(String first, String second) {
        String key = episodeKey(first);
        return !key.isEmpty() && key.equals(episodeKey(second));
    }

    static Cms.Episode matching(Cms.Line target, Cms.Episode original) {
        if (target == null || original == null || target.episodes == null) return null;
        String key = episodeKey(original.name);
        if (key.isEmpty()) return null;
        Cms.Episode result = null;
        for (Cms.Episode candidate : target.episodes) {
            if (candidate == null
                    || (candidate.url == null
                            || candidate.url.trim().isEmpty()
                            || "待补链".equals(candidate.url))
                    || !key.equals(episodeKey(candidate.name))) continue;
            if (result != null) return null;
            result = candidate;
        }
        return result;
    }

    static boolean managedCrossSource(String oldSite, String newSite) {
        if (oldSite == null || newSite == null || oldSite.equals(newSite)) return false;
        return oldSite.startsWith("ct@") || newSite.startsWith("ct@");
    }

    static boolean confirmedTransfer(
            MainActivity a,
            String oldSite,
            String oldVod,
            String newSite,
            String newVod,
            String oldEpisode,
            Cms.Line line,
            Cms.Episode episode) {
        // A site can list multiple editions under different VOD IDs.
        boolean differentVod =
                oldSite != null
                        && oldSite.startsWith("ct@")
                        && oldSite.equals(newSite)
                        && !java.util.Objects.equals(oldVod, newVod);
        if (!managedCrossSource(oldSite, newSite) && !differentVod) return true;
        if (oldVod == null
                || newVod == null
                || episode == null
                || !sameEpisode(oldEpisode, episode.name)) return false;
        String key = episodeKey(oldEpisode);
        int matches = 0;
        if (line == null || line.episodes == null) return false;
        for (Cms.Episode e : line.episodes)
            if (e != null && key.equals(episodeKey(e.name))) matches++;
        return matches == 1 && ViewingLibrary.sameMedia(a, oldSite, oldVod, newSite, newVod);
    }

    static String lineKey(Cms.Line line) {
        if (line == null) return "";
        String key = line.name;
        return key == null ? "" : key.trim();
    }

    // TV-only sibling recovery. These labels never qualify as global episode IDs.
    private static final Pattern FEATURE_STREAM =
            Pattern.compile(
                    "(?:hd|bd|dvd|4k|720p|1080p|2160p|蓝光|超清|高清|正片)(?:国语|普通话|粤语|英语|中字|双语|中英双字)?");
    private static final Pattern SPECIAL_LINE =
            Pattern.compile(
                    "(?i)花絮|预告|特[别別]篇|番外|片段|片花|先导|特辑|解说|彩蛋|删减|加长|导演剪辑|导演版|精简版|剪辑版|director['’]?s?[ ._-]+cut|extended[ ._-]+cut|teaser|preview|trailer");

    static boolean regularLine(Cms.Line line) {
        return line != null && regularLabel(line.name);
    }

    static boolean regularLabel(String raw) {
        return !SPECIAL_LINE.matcher(String.valueOf(raw)).find()
                && !SPECIAL_LINE.matcher(TvSeriesScraper.cleanLineDisplayName(raw)).find();
    }

    // Compare the original labels before TV display cleanup can hide the edition.
    static boolean compatibleLabels(String saved, String current) {
        if (saved != null && saved.equalsIgnoreCase(current)) return true;
        return !SPECIAL_LINE.matcher(String.valueOf(saved)).find()
                && !SPECIAL_LINE.matcher(String.valueOf(current)).find();
    }

    private static String streamLabel(Cms.Line line) {
        if (line == null
                || line.episodes == null
                || line.episodes.size() != 1
                || lineKey(line).isEmpty()
                || SPECIAL_LINE.matcher(line.name).find()) return "";
        Cms.Episode only = line.episodes.get(0);
        if (only == null
                || only.name == null
                || only.url == null
                || only.url.trim().isEmpty()
                || "待补链".equals(only.url.trim())) return "";
        String descriptor = only.name.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        if (descriptor.endsWith("版")) descriptor = descriptor.substring(0, descriptor.length() - 1);
        return FEATURE_STREAM.matcher(descriptor).matches() ? descriptor : "";
    }

    // Ordinals alone cannot disambiguate two season-specific lines of the same video.
    static boolean sameLineEdition(String from, String to, String episode) {
        if (!regularLabel(from) || !regularLabel(to)) return false;
        int source = HistoryResumeMatcher.extractExplicitLineSeasonNumber(from);
        int target = HistoryResumeMatcher.extractExplicitLineSeasonNumber(to);
        int explicit = HistoryResumeMatcher.extractSeasonNumber(episode);
        return explicit > 0
                ? (source <= 0 || source == explicit) && (target <= 0 || target == explicit)
                : source == target;
    }

    static Cms.Episode matchBackup(
            Cms.Video video, Cms.Line current, Cms.Episode original, Cms.Line backup) {
        if (video == null
                || current == null
                || backup == null
                || backup == current
                || !video.lines.contains(backup)
                || !video.lines.contains(current)) return null;
        if (original == null || !sameLineEdition(current.name, backup.name, original.name))
            return null;
        Cms.Episode exact = matching(backup, original);
        // A fresh detail may reconstruct the selected object between decoder attempts.
        if (exact != null) return matching(current, original) == null ? null : exact;
        String label = streamLabel(current);
        if (label.isEmpty()
                || lineKey(current).equals(lineKey(backup))
                || current.episodes.get(0) != original
                || !label.equals(streamLabel(backup))) return null;
        return backup.episodes.get(0);
    }

    static Set<String> tried(Cms.Episode episode, Cms.Line active) {
        Set<String> names = new HashSet<>();
        String key = lineKey(active);
        if (!key.isEmpty()) names.add(key);
        if (episode != null && episode.media != null) {
            org.json.JSONArray a = episode.media.optJSONArray("_triedLines");
            if (a != null) for (int i = 0; i < a.length(); i++) names.add(a.optString(i, ""));
        }
        return names;
    }

    static void markHop(Cms.Episode from, Cms.Line current, Cms.Episode next) {
        if (next == null || next.media == null) return;
        Set<String> names = tried(from, current);
        org.json.JSONArray arr = new org.json.JSONArray();
        for (String name : names) if (!name.isEmpty()) arr.put(name);
        try {
            next.media.put("_triedLines", arr);
            next.media.put(
                    "_lineHopCount",
                    (from == null || from.media == null ? 0 : from.media.optInt("_lineHopCount", 0))
                            + 1);
        } catch (org.json.JSONException ignored) {
        }
    }
}
