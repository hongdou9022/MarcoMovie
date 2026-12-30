package com.cloud.movie.tv;

import org.json.JSONException;
import org.json.JSONObject;

/** Build one TV operation for an already verified source, season and cut. */
final class TvViewingEvent {
    final JSONObject operation;
    final String conflict;
    final boolean follow;

    private TvViewingEvent(JSONObject operation, boolean follow, String conflict) {
        this.operation = operation;
        this.follow = follow;
        this.conflict = conflict;
    }

    private static TvViewingEvent hold(String reason) {
        return new TvViewingEvent(null, false, reason);
    }

    private static final TvViewingEvent UNCHANGED = new TvViewingEvent(null, false, null);

    static TvViewingEvent favorite(String media, long revision, boolean remove)
            throws JSONException {
        String type = remove ? "favorite.remove" : "favorite.add";
        return new TvViewingEvent(LibraryWire.op(type, media, revision), false, null);
    }

    static TvViewingEvent history(
            String media,
            String line,
            String edition,
            String episode,
            boolean remove,
            JSONObject source,
            JSONObject previous,
            long revision)
            throws JSONException {
        if (remove) {
            JSONObject op =
                    LibraryWire.op("history.remove", media, revision).put("clearProgress", false);
            return new TvViewingEvent(op, false, null);
        }
        if (previous != null
                && episode.equals(previous.optString("episodeId"))
                && edition.equals(previous.optString("editionId", "main"))
                && (source == null
                        || source.getString("sourceId").equals(previous.optString("sourceId")))
                && line.equals(previous.optString("lineId"))
                && !previous.optBoolean("hidden")) return UNCHANGED;
        JSONObject op =
                LibraryWire.op("history.update", media, revision)
                        .put("lineId", line)
                        .put("editionId", edition)
                        .put("episodeId", episode);
        return new TvViewingEvent(op, false, null);
    }

    static TvViewingEvent progress(
            String media,
            String edition,
            String episode,
            JSONObject edit,
            JSONObject previous,
            JSONObject source,
            String session,
            String checkpointScope)
            throws JSONException {
        JSONObject row = edit.getJSONObject("row");
        String intent = "tick";
        if (previous == null) {
            session = LibraryWire.uuid();
        } else if (edit.has("explicit")) {
            intent = edit.getString("explicit");
            if (previous.optBoolean("completed") && !"restart".equals(intent))
                return hold("已完成的剧集必须明确选择重新播放");
            session = LibraryWire.uuid();
        } else if (LibraryWire.isTerminalReplay(previous, row, session, source, edit)) {
            return UNCHANGED;
        } else if (previous.optBoolean("completed") && !LibraryWire.complete(row)) {
            return hold("该集已完成，需确认重播");
        } else if (!session.equals(previous.getString("playSessionId"))) {
            // Only the exact bookmark selected by this TV can reclaim a different session.
            if (!session.isEmpty() && !LibraryWire.tvCanResume(checkpointScope, previous, edit))
                return hold("其他设备已接管");
            session = LibraryWire.uuid();
            intent = "takeover";
        } else {
            long position = row.optLong("position"), last = previous.getLong("positionMs");
            if (edit.optBoolean("seek") && position != last) {
                intent = "seek";
            } else if (position < last) {
                return hold("位置回退需确认");
            } else if (position == last
                    && LibraryWire.complete(row) == previous.optBoolean("completed")) {
                return UNCHANGED;
            }
        }
        long revision = previous == null ? 0 : previous.getLong("_rev");
        JSONObject op =
                LibraryWire.play(media, edition, episode, row, previous, revision, session, intent);
        return new TvViewingEvent(op, "takeover".equals(intent), null);
    }
}
