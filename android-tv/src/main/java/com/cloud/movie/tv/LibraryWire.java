package com.cloud.movie.tv;

import java.util.*;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;
import org.json.*;

/** v1 uses the published line ID. Never export a local account key, URL or player metadata. */
final class LibraryWire {
    // Refresh checks every cached card. Reuse the patterns, never the matchers.
    private static final Pattern UNSAFE = Pattern.compile("(?s).*[\\x00-\\x1f\\x7f\\\\/?#&=:@|].*");
    private static final Pattern SEASON = Pattern.compile("(?i)s[0-9]{1,3}e[0-9]{1,5}");
    private static final Pattern NUMBER =
            Pattern.compile("(?i)(?:第|ep(?:isode)?\\s*)?[0-9]{1,5}[集话話期]?");
    private static final Pattern NON_DIGIT = Pattern.compile("[^0-9]");

    static String uuid() {
        return UUID.randomUUID().toString();
    }

    static String line(String site, String owner) {
        String prefix = "ct@" + owner + "@ct_";
        return !owner.isEmpty() && site.startsWith(prefix) ? site.substring(prefix.length()) : "";
    }

    static boolean safe(String text, int limit) {
        return !text.isEmpty()
                && text.equals(text.trim())
                && text.getBytes(StandardCharsets.UTF_8).length <= limit
                && !UNSAFE.matcher(text).matches();
    }

    static String label(String s) {
        return UUID.nameUUIDFromBytes(s.getBytes(StandardCharsets.UTF_8)).toString();
    }

    static String episode(JSONObject row) {
        String name = row.optString("episode").trim();
        if (name.equals("正片") || name.equals("feature")) return "feature";
        if (SEASON.matcher(name).matches()) return name.toLowerCase(Locale.ROOT);
        if (NUMBER.matcher(name).matches()) {
            String number = NON_DIGIT.matcher(name).replaceAll("");
            return "ep-" + Integer.parseInt(number);
        }
        // Unknown season. No chronology inferred from an array index across different sites.
        return localEpisode(row.optString("id"), name, row.optInt("index"));
    }

    static String localEpisode(String id, String name, int index) {
        return "local-" + label(id + "\n" + name.trim() + "\n" + index);
    }

    static JSONObject op(String type, String media, long rev) throws JSONException {
        return new JSONObject().put("type", type).put("mediaId", media).put("baseRevision", rev);
    }

    static void create(JSONArray ops, String id, String line, JSONObject row) throws JSONException {
        String title = row.optString("title").trim();
        if (title.isEmpty()
                || title.length() > 160
                || title.contains("://")
                || title.matches("(?s).*[\\p{Cntrl}].*"))
            throw new JSONException("invalid media title");
        JSONObject ids = new JSONObject();
        int season = row.optInt("confirmedSeason");
        String year = row.optString("mediaYear"), douban = row.optString("doubanId");
        boolean known =
                season > 0
                        && season <= 999
                        && year.matches("(19|20)[0-9]{2}")
                        && douban.matches("[0-9]{5,12}");
        if (known) ids.put("douban", douban);
        ops.put(
                op("media.upsert", id, 0)
                        .put("title", title)
                        .put("mediaType", known ? "series" : "other")
                        .put(
                                "year",
                                year.matches("(19|20)[0-9]{2}")
                                        ? (Object) Integer.valueOf(year)
                                        : JSONObject.NULL)
                        .put("season", known ? (Object) season : JSONObject.NULL)
                        .put("externalIds", ids));
        ops.put(
                op("source.bind", id, 0)
                        .put("lineId", line)
                        .put("vodId", row.getString("id"))
                        .put("editionId", "main")
                        .put("matchType", "confirmed"));
    }

    static JSONObject batch(long cursor, long seq, JSONArray ops) throws JSONException {
        JSONObject b =
                new JSONObject()
                        .put("schemaVersion", 1)
                        .put("cursor", cursor)
                        .put("operations", ops);
        if (ops.length() > 0) b.put("deviceSeq", seq).put("batchId", uuid());
        return b;
    }

    static boolean complete(JSONObject row) {
        long d = row.optLong("duration");
        return d > 0 && row.optLong("position") >= d - Math.min(5000, d / 20);
    }

    // Fold only trailing clock updates for this completed playback. Explicit seek/restart,
    // another writer or an alternate source must retain normal conflict/intent handling.
    static boolean isTerminalReplay(
            JSONObject saved,
            JSONObject sample,
            String activeSession,
            JSONObject bound,
            JSONObject change) {
        if (change.has("explicit")
                || change.optBoolean("seek")
                || saved == null
                || !saved.optBoolean("completed")) return false;
        if (activeSession.length() == 0
                || !activeSession.equals(saved.optString("playSessionId"))
                || !complete(sample)) return false;
        long duration = sample.optLong("duration");
        if (duration <= 0
                || duration != saved.optLong("durationMs", -1)
                || saved.optLong("positionMs") > sample.optLong("position")) return false;
        if (bound == null) return saved.isNull("sourceId");
        return !saved.isNull("sourceId")
                && saved.optString("sourceId").equals(bound.optString("sourceId"))
                && bound.optLong("_rev", 0) > 0
                && bound.optLong("_rev") == saved.optLong("sourceRevision", -1);
    }

    // A TV resume can supersede a previous local session only at the checkpoint
    // selected for that bookmark, never after another writer moves it.
    static String tvCheckpoint(String scope, JSONObject saved, long rev) {
        if (rev < 1 || saved.optLong("positionMs") <= 0 || saved.optBoolean("completed")) return "";
        String progress = saved.optString("progressId"), session = saved.optString("playSessionId");
        if (progress.isEmpty() || session.isEmpty()) return "";
        return label(
                scope
                        + "\n"
                        + progress
                        + "\n"
                        + session
                        + "\n"
                        + rev
                        + "\n"
                        + saved.optLong("positionMs"));
    }

    static boolean tvCanResume(String scope, JSONObject saved, JSONObject request) {
        if (request.has("conflict") || request.optBoolean("local")) return false;
        String expected = tvCheckpoint(scope, saved, saved.optLong("_rev"));
        return !expected.isEmpty() && expected.equals(request.optString("tvCheckpoint"));
    }

    static int seconds(int advertised) {
        return advertised == 60 ? 60 : 90;
    }

    static JSONObject play(
            String media,
            String edition,
            String episode,
            JSONObject row,
            JSONObject previous,
            long base,
            String session,
            String intent)
            throws JSONException {
        boolean takeover = "takeover".equals(intent), restart = "restart".equals(intent);
        long position =
                takeover
                        ? previous.getLong("positionMs")
                        : restart ? 0 : Math.max(0, row.optLong("position"));
        long duration = takeover ? previous.optLong("durationMs") : row.optLong("duration");
        String type =
                restart
                        ? "progress.restart"
                        : !takeover && complete(row) ? "progress.complete" : "progress.update";
        JSONObject p =
                op(type, media, base)
                        .put("editionId", edition)
                        .put("episodeId", episode)
                        .put("positionMs", duration > 0 ? Math.min(position, duration) : position)
                        .put("durationMs", duration > 0 ? (Object) duration : JSONObject.NULL)
                        .put("playSessionId", session)
                        .put(
                                "sessionSeq",
                                previous == null || takeover || restart
                                        ? 1
                                        : previous.getLong("sessionSeq") + 1);
        if (type.equals("progress.update")) p.put("intent", intent);
        return p;
    }
}
