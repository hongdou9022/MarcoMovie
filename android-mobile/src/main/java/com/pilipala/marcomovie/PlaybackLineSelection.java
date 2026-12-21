package com.pilipala.marcomovie;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative episode matching and bounded line recovery. */
final class PlaybackLineSelection {
    private static final Pattern SEASON_EP = Pattern.compile("(?i)^s(\\d{1,3})e(\\d{1,5})$");
    private static final Pattern EP = Pattern.compile("(?i)^(?:第|ep(?:isode)?\\s*)?(\\d{1,5})(?:集|话|話|期)?$");
    private static final Pattern CN_EP = Pattern.compile("^第[一二三四五六七八九十百零〇]+[集话話期]$");
    private PlaybackLineSelection() {}

    static String episodeKey(String name) {
        if (name == null) return "";
        String s = name.trim().toLowerCase(Locale.ROOT);
        if (s.equals("正片") || s.equals("feature")) return "feature";
        Matcher m = SEASON_EP.matcher(s);
        if (m.matches()) return "s" + Integer.parseInt(m.group(1)) + "e" + Integer.parseInt(m.group(2));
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

    // Display only: a source's E02 may be its third element. Never use this label for identity.
    static String displayLocator(String name, int index, boolean badge) {
        String key = episodeKey(name);
        String raw = name == null ? "" : name.trim();
        if (key.isEmpty() && raw.matches("(?i)E[0-9]{1,5}"))
            key = "e" + Integer.parseInt(raw.substring(1));
        if (key.startsWith("s")) return key.toUpperCase(Locale.ROOT);
        if (key.startsWith("e")) {
            int n = Integer.parseInt(key.substring(1));
            if (n > 0) return badge ? String.format(Locale.ROOT, "E%02d", n) : String.valueOf(n);
        }
        if ("feature".equals(key)) return "正片";
        // An ordinal locator is not an episode number when a source label is opaque.
        return "#" + (index + 1);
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
            if (candidate == null || (candidate.url == null || candidate.url.trim().isEmpty() || "待补链".equals(candidate.url))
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

    static boolean confirmedTransfer(MainActivity a, String oldSite, String oldVod,
            String newSite, String newVod, String oldEpisode, Cms.Line line, Cms.Episode episode) {
        if (!managedCrossSource(oldSite, newSite)) return true;
        if (oldVod == null || newVod == null || episode == null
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
        String key = line.lineId();
        return key == null ? "" : key.trim();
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
            next.media.put("_lineHopCount", (from == null || from.media == null
                    ? 0 : from.media.optInt("_lineHopCount", 0)) + 1);
        } catch (org.json.JSONException ignored) {
        }
    }
}
