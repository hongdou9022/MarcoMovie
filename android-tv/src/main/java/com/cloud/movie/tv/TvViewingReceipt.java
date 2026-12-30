package com.cloud.movie.tv;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Resolve a TV response against the exact stored flight, including any episode transition. */
final class TvViewingReceipt {
    interface HistoryLookup {
        JSONObject current(String media) throws Exception;
    }

    interface Member {
        void accept(String name, JSONObject original) throws Exception;
    }

    final JSONObject request, item;
    final String name;
    private final JSONArray parts;

    TvViewingReceipt(JSONObject flight) throws JSONException {
        request = flight.getJSONObject("request");
        item = flight.getJSONObject("item");
        name = flight.getString("name");
        parts = flight.optJSONArray("secondaries");
    }

    void verify(JSONObject receipt) throws IOException, JSONException {
        if (!request.getString("batchId").equals(receipt.getString("batchId"))
                || request.getLong("deviceSeq") != receipt.getLong("deviceSeq")
                || receipt.getLong("appliedRevision") < 0) throw new IOException();
    }

    boolean combined() {
        return parts != null;
    }

    void secondaries(Member member) throws Exception {
        if (parts == null) return;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.getJSONObject(i);
            member.accept(part.getString("name"), new JSONObject(part.getString("original")));
        }
    }

    // A new title can also begin with media.upsert and source.bind before the playback items.
    String sessionKey(int operationCount, int index) throws JSONException {
        return TvOpeningBatch.sessionKey(name, parts, operationCount, index);
    }

    // Only the appended history pointer was rejected. Recheck the progress with its original
    // baseline.
    boolean retryProgress(int status, JSONObject error, HistoryLookup lookup) throws Exception {
        JSONArray sent = request.getJSONArray("operations");
        if (!item.has("tvStart")
                || !"progress".equals(item.optString("type"))
                || status != 409
                || !"conflict".equals(error.optString("error"))
                || error.optInt("opIndex", -1) != 1
                || sent.length() != 2) return false;
        JSONObject pointer = sent.getJSONObject(1);
        if (!"history.update".equals(pointer.optString("type"))) return false;
        JSONObject card = lookup.current(pointer.getString("mediaId"));
        return card == null || card.getLong("_rev") > item.getLong("tvStart");
    }

    static boolean ownsPart(String stored, JSONObject original) throws JSONException {
        return stored != null
                && new JSONObject(stored).optString("stamp").equals(original.getString("stamp"));
    }

    String followUp(String stored, long revision) throws JSONException {
        if (stored == null) return null;
        JSONObject pending = new JSONObject(stored);
        if (!pending.getString("stamp").equals(item.getString("stamp"))) return null;
        if (pending.has("explicit")) pending.put("awaitingPosition", true);
        pending.remove("explicit");
        return pending.put("observed", revision).toString();
    }
}
