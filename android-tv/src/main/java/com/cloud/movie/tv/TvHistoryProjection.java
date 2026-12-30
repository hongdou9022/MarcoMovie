package com.cloud.movie.tv;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Per-refresh TV history decisions. Mapped owner cards and ordinary source keys stay separate. */
final class TvHistoryProjection {
    private static final Pattern NUMBER = Pattern.compile("ep-[0-9]+");
    private final String owner, progressPrefix;
    private final Map<String, ?> snapshot;
    private final TvManagedResumeBindings index;
    private final TvManagedResumeBindings.Blocked exclusions;
    private final Set<String> waitingCards = new HashSet<>();
    private final Set<String> pendingProgress = new HashSet<>();
    private final Map<String, JSONObject> otherEpisodes = new HashMap<>();
    private final Map<String, JSONObject> deferred = new HashMap<>();

    TvHistoryProjection(
            Map<String, ?> snapshot,
            String pending,
            String owner,
            TvManagedResumeBindings index,
            TvManagedResumeBindings.Blocked exclusions,
            Map<String, JSONObject> history)
            throws JSONException {
        this.owner = owner;
        this.progressPrefix = pending + "progress.";
        this.snapshot = snapshot;
        this.index = index;
        this.exclusions = exclusions;
        for (String name : snapshot.keySet()) {
            if (!name.startsWith(progressPrefix)) continue;
            JSONObject intent = new JSONObject((String) snapshot.get(name));
            String card = intent.optString("ownerCard");
            if (!card.isEmpty()) {
                waitingCards.add(card);
                continue;
            }
            String ref = name.substring(0, name.lastIndexOf('.'));
            JSONObject other = otherEpisodeHistory(intent, owner, index, exclusions, history);
            if (other == null) pendingProgress.add(ref);
            else otherEpisodes.put(ref, other);
        }
    }

    // A local checkpoint from another process cannot override a newer peer or a deletion.
    boolean preserve(
            JSONObject sample,
            boolean current,
            JSONObject history,
            JSONObject progress,
            long ownAck,
            String canonical,
            String ref)
            throws JSONException {
        if (!current) {
            if (history == null
                    || progress == null
                    || !canonical.equals(history.optString("episodeId"))
                    || !sample.getJSONObject("row")
                            .optString("cloudEdition", "main")
                            .equals(history.optString("editionId", "main"))) return false;
            long rev = progress.optLong("_rev");
            if (rev > sample.optLong("observed") && rev != ownAck) return false;
        }
        if (sample.has("ownerCard")) waitingCards.add(sample.getString("ownerCard"));
        else pendingProgress.add(ref);
        return true;
    }

    boolean waiting(String media) {
        return waitingCards.contains(media);
    }

    boolean hasPendingProgress() {
        return !pendingProgress.isEmpty();
    }

    boolean blocks(String label) {
        return pendingProgress.contains(progressPrefix + label);
    }

    boolean keepLocal(JSONObject row, boolean local) throws JSONException {
        String media = row.optString("cloudMedia");
        if (otherEpisodes.isEmpty() && pendingProgress.isEmpty()) return local || waiting(media);
        String site = row.optString("site"), vod = row.optString("id");
        String ref = progressPrefix + LibraryWire.label(site + "\n" + vod);
        JSONObject other = otherEpisodes.get(ref);
        if (other != null && !sameHistoryEpisode(row, other)) {
            String ep = LibraryWire.episode(row);
            boolean projected =
                    NUMBER.matcher(ep).matches()
                            && ep.equals(row.optString("cloudEpisode"))
                            && other.optString("mediaId").equals(media)
                            && "main".equals(row.optString("cloudEdition", "main"))
                            && row.optString("cloudMapping").isEmpty();
            if (!projected || snapshot.containsKey(ref + "." + ep)) pendingProgress.add(ref);
        }
        if (local || waiting(media) || pendingProgress.contains(ref)) {
            if (!otherEpisodes.isEmpty()) {
                if (media.isEmpty()
                        && "main".equals(row.optString("cloudEdition", "main"))
                        && row.optString("cloudMapping").isEmpty())
                    media =
                            index.activeMedia(
                                    LibraryWire.line(site, owner) + "\n" + vod + "\nmain",
                                    "",
                                    exclusions);
                // An already visible row suppresses a fallback regardless of binding order.
                if (!media.isEmpty()) deferred.put(media, null);
            }
            return true;
        }
        if (other != null) {
            String target = other.getString("mediaId");
            if (!deferred.containsKey(target)) deferred.put(target, row);
        }
        return false;
    }

    JSONObject fallback(String media) {
        return deferred.get(media);
    }

    static void displayEpisode(JSONObject row, String episode) throws JSONException {
        row.put("cloudEpisode", episode);
        boolean local = episode.startsWith("local-");
        if ((row.has("episode") || local) && LibraryWire.episode(row).equals(episode)) return;
        String label =
                NUMBER.matcher(episode).matches()
                        ? "第" + episode.substring(3) + "集"
                        : local ? "" : episode;
        row.put("episode", label).put("index", 0).put("line", "");
    }

    // Only a verified plain binding can establish that the remote episode is unrelated.
    static JSONObject otherEpisodeHistory(
            JSONObject edit,
            String owner,
            TvManagedResumeBindings index,
            TvManagedResumeBindings.Blocked blocked,
            Map<String, JSONObject> history) {
        if (!edit.has("conflict")
                || edit.optBoolean("local")
                || edit.optBoolean("remove")
                || edit.has("ownerCard")
                || !"progress".equals(edit.optString("type"))) return null;
        JSONObject row = edit.optJSONObject("row");
        if (row == null || !"main".equals(row.optString("cloudEdition", "main"))) return null;
        String line = LibraryWire.line(row.optString("site"), owner), id = row.optString("id");
        if (line.isEmpty() || id.isEmpty()) return null;
        String media =
                index.activeMedia(
                        line + "\n" + id + "\nmain", edit.optString("capturedSource"), blocked);
        if (media.isEmpty()
                || !media.equals(edit.optString("sampleMedia", media))
                || !media.equals(row.optString("cloudMedia", media))) return null;
        JSONObject cloud = history.get(media);
        if (cloud == null
                || !line.equals(cloud.optString("lineId"))
                || !media.equals(cloud.optString("mediaId"))
                || !"main".equals(cloud.optString("editionId", "main"))) return null;
        String pending = LibraryWire.episode(row), remote = cloud.optString("episodeId");
        if (!pending.equals(edit.optString("sampleTarget", pending))
                || pending.equals(remote)
                || !NUMBER.matcher(pending).matches()
                || !NUMBER.matcher(remote).matches()) return null;
        return cloud;
    }

    static boolean sameHistoryEpisode(JSONObject row, JSONObject cloud) {
        String localMedia = row.optString("cloudMedia");
        return (localMedia.isEmpty() || localMedia.equals(cloud.optString("mediaId")))
                && "main".equals(row.optString("cloudEdition", "main"))
                && row.optString("cloudMapping").isEmpty()
                && LibraryWire.episode(row).equals(cloud.optString("episodeId"));
    }
}
