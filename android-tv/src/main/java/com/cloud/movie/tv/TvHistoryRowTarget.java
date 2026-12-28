package com.cloud.movie.tv;

import org.json.JSONObject;

/** Validate the exact user-visible V2 row at its frozen account cursor before a destructive command. */
final class TvHistoryRowTarget {
    static boolean matchesRow(
            JSONObject row,
            JSONObject history,
            String media,
            String edition,
            boolean clearingEpisode) {
        if (!edition.equals(row.optString("cloudEdition", ""))) return false;
        if (history == null || media.length() == 0 || edition.length() == 0) return false;
        String selectedMedia = row.optString("cloudMedia", "");
        if (!selectedMedia.isEmpty() && !selectedMedia.equals(media)) return false;
        if (!media.equals(history.optString("mediaId", ""))
                || !edition.equals(history.optString("editionId", ""))) return false;
        if (!clearingEpisode) return true;
        String canonical = row.optString("cloudEpisode", "");
        return !canonical.isEmpty() && canonical.equals(history.optString("episodeId", ""));
    }
}
