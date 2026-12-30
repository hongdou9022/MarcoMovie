package com.cloud.movie;

import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Receipt and conflict decisions for the frozen mobile request, independent of storage and UI. */
final class MobileViewingReceipt {
    private MobileViewingReceipt() {}

    interface History {
        JSONObject find(String media) throws Exception;
    }

    interface Member {
        void accept(String key, JSONObject sent) throws Exception;
    }

    // Validate before exposing any delta or advancing this account's cursor.
    static void verify(JSONObject request, JSONObject receipt) throws IOException, JSONException {
        if (!request.getString("batchId").equals(receipt.getString("batchId"))
                || request.getLong("deviceSeq") != receipt.getLong("deviceSeq")
                || receipt.getLong("appliedRevision") < 0) throw new IOException();
    }

    // Only a rejected, optional history pointer can leave a valid progress change to retry.
    static boolean retryProgress(
            int status, JSONObject error, JSONObject request, JSONObject item, History history)
            throws Exception {
        JSONArray sent = request.getJSONArray("operations");
        if (status != 409
                || !"conflict".equals(error.optString("error"))
                || error.optInt("opIndex", -1) != 1
                || !item.has("resumeRevision")
                || !"progress".equals(item.optString("type"))
                || sent.length() != 2) return false;
        JSONObject pointer = sent.getJSONObject(1);
        if (!"history.update".equals(pointer.optString("type"))) return false;
        JSONObject current = history.find(pointer.getString("mediaId"));
        return current == null || current.getLong("_rev") > item.getLong("resumeRevision");
    }

    static void secondaries(JSONArray parts, Member member) throws Exception {
        if (parts == null) return;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.getJSONObject(i);
            member.accept(part.getString("name"), new JSONObject(part.getString("original")));
        }
    }

    static boolean ownsPart(String current, JSONObject sent) throws JSONException {
        return current != null
                && new JSONObject(current).optString("stamp").equals(sent.getString("stamp"));
    }

    // Do not clear a later local choice when an old takeover receipt arrives again.
    static String followUp(String current, JSONObject sent, long revision) throws JSONException {
        if (current == null) return null;
        JSONObject waiting = new JSONObject(current);
        if (!waiting.getString("stamp").equals(sent.getString("stamp"))) return null;
        if (waiting.has("explicit")) waiting.put("awaitingPosition", true);
        waiting.remove("explicit");
        return waiting.put("observed", revision).toString();
    }
}
