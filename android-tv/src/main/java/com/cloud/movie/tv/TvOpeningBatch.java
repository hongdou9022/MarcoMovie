package com.cloud.movie.tv;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Pair the TV history pointer with the first real frame stored by the same editor. */
final class TvOpeningBatch {
    private TvOpeningBatch() {}

    private static boolean clean(JSONObject edit) {
        return !edit.optString("stamp").isEmpty()
                && !edit.optBoolean("local")
                && !edit.has("conflict")
                && !edit.has("explicit")
                && !edit.optBoolean("remove")
                && !edit.optBoolean("seek");
    }

    static JSONObject firstTick(JSONArray ops, JSONObject history, JSONObject progress)
            throws JSONException {
        String opening = history.optString("tvOpening");
        if (opening.isEmpty()
                || !opening.equals(progress.optString("tvOpening"))
                || !"history".equals(history.optString("type"))
                || !"progress".equals(progress.optString("type"))
                || !clean(history)
                || !clean(progress)) return null;
        long observed = history.optLong("observed", -1);
        if (observed < 0 || progress.optLong("observed", -1) != observed) return null;

        JSONObject h = history.getJSONObject("row"), p = progress.getJSONObject("row");
        if (p.has("trialMedia")
                || h.has("trialMedia")
                || LibraryWire.complete(p)
                || p.optLong("position") <= 0
                || p.optLong("position") != h.optLong("position")
                || p.optLong("duration") != h.optLong("duration")
                || !LibraryWire.episode(h).equals(LibraryWire.episode(p))) return null;
        for (String key : new String[] {"site", "id", "episode", "cloudEdition", "cloudMedia"})
            if (!h.optString(key).equals(p.optString(key))) return null;

        if (ops.length() != 1 && ops.length() != 3) return null;
        JSONObject pointer = ops.getJSONObject(ops.length() - 1);
        if (!"history.update".equals(pointer.optString("type"))
                || observed != pointer.optLong("observedRevision", -1)) return null;
        String media = pointer.getString("mediaId"), edition = pointer.getString("editionId");
        String episode = pointer.getString("episodeId");
        if (media.isEmpty()
                || episode.isEmpty()
                || !edition.equals(p.optString("cloudEdition", "main"))
                || (p.has("cloudMedia") && !media.equals(p.optString("cloudMedia")))) return null;

        JSONObject tick =
                LibraryWire.play(media, edition, episode, p, null, 0, LibraryWire.uuid(), "tick")
                        .put("observedRevision", observed);
        if (ops.length() == 1) {
            String source = pointer.optString("sourceId");
            long revision = pointer.optLong("sourceRevision");
            if (source.isEmpty() || revision <= 0 || pointer.has("sourceOpIndex")) return null;
            for (JSONObject edit : new JSONObject[] {history, progress}) {
                if (!source.equals(edit.optString("capturedSource"))
                        || revision != edit.optLong("capturedSourceRevision")
                        || !media.equals(edit.optString("sampleMedia"))
                        || !episode.equals(edit.optString("sampleTarget"))) return null;
            }
            return tick.put("sourceId", source).put("sourceRevision", revision);
        }

        // For a new title the server resolves both references to this batch's single binding.
        JSONObject created = ops.getJSONObject(0), bind = ops.getJSONObject(1);
        if (!"media.upsert".equals(created.optString("type"))
                || !"source.bind".equals(bind.optString("type"))
                || !media.equals(created.optString("mediaId"))
                || !media.equals(bind.optString("mediaId"))
                || created.optLong("baseRevision", -1) != 0
                || bind.optLong("baseRevision", -1) != 0
                || pointer.optLong("baseRevision", -1) != 0
                || pointer.optInt("sourceOpIndex", -1) != 1
                || pointer.has("sourceId")
                || !edition.equals(bind.optString("editionId"))
                || !bind.getString("lineId").equals(pointer.optString("lineId"))
                || !bind.getString("vodId").equals(p.getString("id"))
                || !history.optString("capturedSource").isEmpty()
                || !progress.optString("capturedSource").isEmpty()) return null;
        return tick.put("sourceOpIndex", 1);
    }

    static String sessionKey(String first, JSONArray parts, int count, int index)
            throws JSONException {
        if (parts == null) return first;
        int part = index - (count - parts.length());
        return part < 0 ? first : parts.getJSONObject(part).getString("name");
    }
}
