package com.cloud.movie;

import org.json.JSONException;
import org.json.JSONObject;

/** One resolved outbox item. No operation means either a duplicate or a retained conflict. */
final class MobileViewingEvent {
    final JSONObject operation;
    final String conflict;
    final boolean follow;

    private MobileViewingEvent(JSONObject operation, String conflict, boolean follow) {
        this.operation = operation;
        this.conflict = conflict;
        this.follow = follow;
    }

    private static MobileViewingEvent skip(String conflict) {
        return new MobileViewingEvent(null, conflict, false);
    }

    static MobileViewingEvent card(
            String kind,
            boolean remove,
            String media,
            String line,
            String edition,
            String episode,
            JSONObject source,
            JSONObject old,
            long rev)
            throws JSONException {
        JSONObject op;
        if ("favorite".equals(kind)) {
            op = LibraryWire.op(remove ? "favorite.remove" : "favorite.add", media, rev);
        } else if (remove) {
            op = LibraryWire.op("history.remove", media, rev).put("clearProgress", false);
        } else {
            // A line can carry multiple versions and multiple bindings for the same episode.
            if (old != null
                    && !old.optBoolean("hidden")
                    && episode.equals(old.optString("episodeId"))
                    && line.equals(old.optString("lineId"))
                    && edition.equals(old.optString("editionId", "main"))
                    && (source == null
                            || source.getString("sourceId").equals(old.optString("sourceId")))) {
                return skip(null);
            }
            op =
                    LibraryWire.op("history.update", media, rev)
                            .put("lineId", line)
                            .put("editionId", edition)
                            .put("episodeId", episode);
        }
        return new MobileViewingEvent(op, null, false);
    }

    static MobileViewingEvent progress(
            JSONObject edit,
            JSONObject old,
            JSONObject source,
            String media,
            String edition,
            String episode,
            String session,
            String anchorKey)
            throws JSONException {
        JSONObject row = edit.getJSONObject("row");
        String intent = "tick";
        if (old == null) {
            session = LibraryWire.uuid();
        } else if (edit.has("explicit")) {
            intent = edit.getString("explicit");
            if (old.optBoolean("completed") && !"restart".equals(intent)) {
                return skip("已完成的剧集必须明确选择重新播放");
            }
            session = LibraryWire.uuid();
        } else if (LibraryWire.sameFinishedPlayback(old, row, session, source, edit)) {
            return skip(null);
        } else if (old.optBoolean("completed") && !LibraryWire.complete(row)) {
            return skip("该集已完成，需确认重播");
        } else if (!session.equals(old.getString("playSessionId"))) {
            if (!session.isEmpty() && !LibraryWire.resumedByPlayer(anchorKey, old, edit)) {
                return skip("其他设备已接管");
            }
            session = LibraryWire.uuid();
            intent = "takeover";
        } else {
            long position = row.optLong("position"), previous = old.getLong("positionMs");
            if (edit.optBoolean("seek") && position != previous) intent = "seek";
            else if (position < previous) return skip("位置回退需确认");
            else if (position == previous
                    && LibraryWire.complete(row) == old.optBoolean("completed")) return skip(null);
        }
        // Takeover sends the peer position first. Only its receipt releases the local position.
        JSONObject op =
                LibraryWire.play(
                        media,
                        edition,
                        episode,
                        row,
                        old,
                        old == null ? 0 : old.getLong("_rev"),
                        session,
                        intent);
        return new MobileViewingEvent(op, null, "takeover".equals(intent));
    }
}
