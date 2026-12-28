package com.cloud.movie;

import org.json.JSONObject;

/** Validate the exact user-visible V2 row at its frozen account cursor before a destructive command. */
final class MobileHistorySelection {
    static boolean sameTarget(
            JSONObject row,
            JSONObject history,
            String media,
            String edition,
            boolean clearingEpisode) {
        if (!edition.equals(row.optString("cloudEdition", ""))) return false;
        if (history == null
                || media.isEmpty()
                || edition.isEmpty()
                || !media.equals(history.optString("mediaId"))
                || !edition.equals(history.optString("editionId"))) return false;
        if (!row.isNull("cloudMedia") && !media.equals(row.optString("cloudMedia"))) return false;
        return !clearingEpisode
                || (!row.optString("cloudEpisode").isEmpty()
                        && row.optString("cloudEpisode").equals(history.optString("episodeId")));
    }
}
