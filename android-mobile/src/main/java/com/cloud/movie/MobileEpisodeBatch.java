package com.cloud.movie;

import org.json.*;

/** Combine only already-durable playback events. No timer or speculative next episode. */
final class MobileEpisodeBatch {
    // Every secondary contributes one trailing operation. A primary can include a media and bind
    // prefix.
    static String sessionKey(String primary, JSONArray parts, int opIndex, int count)
            throws JSONException {
        int index = parts == null ? -1 : opIndex - (count - parts.length());
        return index < 0 ? primary : parts.getJSONObject(index).getString("name");
    }

    static boolean opening(JSONObject history, JSONObject progress, JSONArray ops, String line) {
        if (!"history".equals(history.optString("type"))
                || !"progress".equals(progress.optString("type"))
                || history.optString("opening").isEmpty()
                || !history.optString("opening").equals(progress.optString("opening"))
                || history.optLong("observed", -1) < 0
                || history.optLong("observed") != progress.optLong("observed", -1)) return false;
        for (JSONObject item : new JSONObject[] {history, progress}) {
            if (item.optString("stamp").isEmpty()
                    || item.has("conflict")
                    || item.has("explicit")
                    || item.has("resumeAnchor")
                    || item.optBoolean("local")
                    || item.optBoolean("remove")
                    || item.optBoolean("seek")
                    || item.isNull("capturedSource")) return false;
        }
        JSONObject a = history.optJSONObject("row"),
                b = progress.optJSONObject("row"),
                h = ops.optJSONObject(ops.length() - 1);
        if (a == null
                || b == null
                || a.has("trialMedia")
                || b.has("trialMedia")
                || a.optLong("position") <= 0
                || a.optString("episode").trim().isEmpty()
                || h == null
                || !"history.update".equals(h.optString("type"))
                || !line.equals(h.optString("lineId"))) return false;
        for (String key :
                new String[] {
                    "site",
                    "id",
                    "episode",
                    "index",
                    "position",
                    "duration",
                    "cloudEdition",
                    "cloudMedia",
                    "title",
                    "mediaYear",
                    "doubanId",
                    "tmdbSeriesId",
                    "tmdbMovieId",
                    "tmdbKey",
                    "originProfile"
                }) if (!a.optString(key).equals(b.optString(key))) return false;
        for (String key :
                new String[] {
                    "capturedSource",
                    "capturedSourceRevision",
                    "capturedMedia",
                    "capturedEpisode",
                    "mapped"
                }) if (!history.optString(key).equals(progress.optString(key))) return false;
        String media = h.optString("mediaId"),
                edition = h.optString("editionId"),
                episode = h.optString("episodeId");
        if (media.isEmpty()
                || edition.isEmpty()
                || episode.isEmpty()
                || !edition.equals(a.optString("cloudEdition"))) return false;
        if (ops.length() == 1) {
            return !h.has("sourceOpIndex")
                    && !h.optString("sourceId").isEmpty()
                    && h.optString("sourceId").equals(history.optString("capturedSource"))
                    && h.optLong("sourceRevision") > 0
                    && h.optLong("sourceRevision") == history.optLong("capturedSourceRevision")
                    && media.equals(history.optString("capturedMedia"))
                    && episode.equals(history.optString("capturedEpisode"));
        }
        if (ops.length() != 3
                || h.optInt("sourceOpIndex", -1) != 1
                || h.has("sourceId")
                || h.has("sourceRevision")
                || history.optBoolean("mapped")
                || !history.optString("capturedSource").isEmpty()
                || history.optLong("capturedSourceRevision", -1) != 0
                || history.has("capturedMedia")
                || history.has("capturedEpisode")
                || !a.optString("cloudMedia").isEmpty()) return false;
        JSONObject create = ops.optJSONObject(0), bind = ops.optJSONObject(1);
        return create != null
                && "media.upsert".equals(create.optString("type"))
                && media.equals(create.optString("mediaId"))
                && create.optLong("baseRevision", -1) == 0
                && bind != null
                && "source.bind".equals(bind.optString("type"))
                && media.equals(bind.optString("mediaId"))
                && bind.optLong("mediaRevision", -1) == 0
                && line.equals(bind.optString("lineId"))
                && a.optString("id").equals(bind.optString("vodId"))
                && edition.equals(bind.optString("editionId"));
    }

    static boolean transition(JSONObject end, JSONObject history, JSONObject begin) {
        if (!"progress.complete".equals(end.optString("type"))
                || !"history.update".equals(history.optString("type"))
                || !"progress.update".equals(begin.optString("type"))
                || !"tick".equals(begin.optString("intent"))
                || begin.optLong("positionMs") <= 0) return false;
        for (String key : new String[] {"mediaId", "sourceId", "editionId"}) {
            String ref = end.optString(key);
            if (ref.isEmpty()
                    || !ref.equals(history.optString(key))
                    || !ref.equals(begin.optString(key))) return false;
        }
        long rev = end.optLong("sourceRevision", 0);
        String a = end.optString("episodeId"), b = begin.optString("episodeId");
        return rev > 0
                && rev == history.optLong("sourceRevision")
                && rev == begin.optLong("sourceRevision")
                && !a.isEmpty()
                && !b.isEmpty()
                && !a.equals(b)
                && b.equals(history.optString("episodeId"));
    }
}
