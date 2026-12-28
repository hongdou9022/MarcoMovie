package com.cloud.movie;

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

    // Same durable playback already crossed its natural end. The final callback can advance
    // the clock by a few ms, but it is not a second completion intent.
    static boolean sameFinishedPlayback(
            JSONObject previous,
            JSONObject row,
            String session,
            JSONObject source,
            JSONObject edit) {
        if (previous == null
                || !previous.optBoolean("completed")
                || !complete(row)
                || session.isEmpty()
                || !session.equals(previous.optString("playSessionId"))
                || edit.has("explicit")
                || edit.optBoolean("seek")) return false;
        if (row.optLong("duration", 0) <= 0
                || previous.optLong("durationMs", -1) != row.optLong("duration")
                || row.optLong("position") < previous.optLong("positionMs")) return false;
        return source == null
                ? previous.isNull("sourceId")
                : source.optString("sourceId").equals(previous.optString("sourceId"))
                        && source.optLong("_rev", -1) > 0
                        && source.optLong("_rev", -1) == previous.optLong("sourceRevision", -2);
    }

    // Only the playback that actually resumed this cloud checkpoint may reclaim it.
    static String resumeAnchor(String key, long revision, JSONObject progress) {
        if (revision <= 0
                || progress.optBoolean("completed")
                || progress.optLong("positionMs") <= 0
                || progress.optString("progressId").isEmpty()
                || progress.optString("playSessionId").isEmpty()) return "";
        return label(
                key
                        + "\n"
                        + progress.optString("progressId")
                        + "\n"
                        + revision
                        + "\n"
                        + progress.optString("playSessionId")
                        + "\n"
                        + progress.optLong("positionMs"));
    }

    static boolean resumedByPlayer(String key, JSONObject progress, JSONObject edit) {
        String anchor = edit.optString("resumeAnchor");
        return !anchor.isEmpty()
                && !edit.optBoolean("local")
                && !edit.has("conflict")
                && anchor.equals(resumeAnchor(key, progress.optLong("_rev"), progress));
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
