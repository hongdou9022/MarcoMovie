package com.cloud.movie.tv;

import org.json.JSONObject;

/** Two decoded TV episodes on one witnessed timeline; a selection or zero-offset seek is not a start. */
final class TvActualTransition {
    private static boolean equalField(String name, JSONObject a, JSONObject b, JSONObject c) {
        String value = a.optString(name);
        return value.length() > 0
                && value.equals(b.optString(name))
                && value.equals(c.optString(name));
    }

    static boolean accepts(JSONObject closed, JSONObject pointer, JSONObject opened) {
        if (opened.optLong("positionMs", 0L) < 1L || !"tick".equals(opened.optString("intent")))
            return false;
        if (!"progress.complete".equals(closed.optString("type"))
                || !"history.update".equals(pointer.optString("type"))
                || !"progress.update".equals(opened.optString("type"))) return false;
        long sourceVersion = pointer.optLong("sourceRevision");
        if (sourceVersion <= 0
                || closed.optLong("sourceRevision") != sourceVersion
                || opened.optLong("sourceRevision") != sourceVersion) return false;
        String to = opened.optString("episodeId"), from = closed.optString("episodeId");
        return from.length() > 0
                && to.length() > 0
                && !from.equals(to)
                && to.equals(pointer.optString("episodeId"))
                && equalField("sourceId", closed, pointer, opened)
                && equalField("mediaId", closed, pointer, opened)
                && equalField("editionId", closed, pointer, opened);
    }
}
