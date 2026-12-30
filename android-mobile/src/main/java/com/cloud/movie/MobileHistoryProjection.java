package com.cloud.movie;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Local history ownership for one refresh. Never writes preferences or queues a sample. */
final class MobileHistoryProjection {
    private static final Pattern NUMBER = Pattern.compile("ep-[0-9]+");
    private final Map<String, ?> snapshot;
    private final String owner, progressPrefix;
    private final ManagedResumeBindings index;
    private final ManagedResumeBindings.Blocked blocked;
    private final Set<String> pendingProgress = new HashSet<>(), waitingMedia = new HashSet<>();
    private final Map<String, JSONObject> otherEpisodes = new HashMap<>();
    // A null value means another local card for this media is already visible.
    private final Map<String, JSONObject> fallback = new HashMap<>();

    MobileHistoryProjection(
            Map<String, ?> snapshot,
            String pending,
            String owner,
            ManagedResumeBindings index,
            ManagedResumeBindings.Blocked blocked,
            Map<String, JSONObject> history)
            throws JSONException {
        this.snapshot = snapshot;
        this.owner = owner;
        this.index = index;
        this.blocked = blocked;
        progressPrefix = pending + "progress.";
        for (Map.Entry<String, ?> item : snapshot.entrySet()) {
            String name = item.getKey();
            if (!name.startsWith(progressPrefix)) continue;
            JSONObject intent = new JSONObject((String) item.getValue());
            if (intent.optBoolean("mapped")) {
                waitingMedia.add(intent.getString("capturedMedia"));
            } else {
                String ref = name.substring(0, name.lastIndexOf('.'));
                JSONObject other = otherEpisodeHistory(intent, owner, index, blocked, history);
                if (other == null) pendingProgress.add(ref);
                else otherEpisodes.put(ref, other);
            }
        }
    }

    // A receipt for our own history anchor can postdate the timer sample.
    boolean preserve(
            JSONObject sample,
            boolean current,
            JSONObject history,
            JSONObject progress,
            long ownAck,
            String episode,
            String media,
            String ref) {
        long revision = progress == null ? -1 : progress.optLong("_rev");
        boolean peerAdvanced = revision > sample.optLong("observed") && revision != ownAck;
        if (!current
                && (history == null
                        || progress == null
                        || peerAdvanced
                        || !progress.optString("editionId", "main")
                                .equals(history.optString("editionId", "main"))
                        || !episode.equals(history.optString("episodeId")))) return false;
        if (media != null && sample.optBoolean("mapped")) waitingMedia.add(media);
        else pendingProgress.add(ref);
        return true;
    }

    boolean waiting(String media) {
        return waitingMedia.contains(media);
    }

    boolean hasPendingProgress() {
        return !pendingProgress.isEmpty();
    }

    boolean blocks(String label) {
        return pendingProgress.contains(progressPrefix + label);
    }

    boolean keepLocal(JSONObject row, boolean keep) throws JSONException {
        String site = row.optString("site"), id = row.optString("id");
        String media = row.optString("cloudMedia");
        if (otherEpisodes.isEmpty() && pendingProgress.isEmpty()) return keep || waiting(media);
        String ref = progressPrefix + LibraryWire.label(site + "\n" + id);
        JSONObject other = otherEpisodes.get(ref);
        if (other != null && !sameHistoryEpisode(row, other)) {
            // A previously projected E5 can advance to E6 despite a dispute on E4.
            String local = LibraryWire.episode(row);
            if (!NUMBER.matcher(local).matches()
                    || !local.equals(row.optString("cloudEpisode"))
                    || !other.optString("mediaId").equals(media)
                    || !"main".equals(row.optString("cloudEdition", "main"))
                    || !row.optString("cloudMapping").isEmpty()
                    || snapshot.containsKey(ref + "." + local)) pendingProgress.add(ref);
        }
        if (keep || waiting(media) || pendingProgress.contains(ref)) {
            if (!otherEpisodes.isEmpty()) {
                if (media.isEmpty()
                        && "main".equals(row.optString("cloudEdition", "main"))
                        && row.optString("cloudMapping").isEmpty())
                    media =
                            index.activeMedia(
                                    LibraryWire.line(site, owner) + "\n" + id + "\nmain",
                                    "",
                                    blocked);
                if (!media.isEmpty()) fallback.put(media, null);
            }
            return true;
        }
        if (other != null && !fallback.containsKey(other.getString("mediaId")))
            fallback.put(other.getString("mediaId"), row);
        return false;
    }

    JSONObject fallback(String media) {
        return fallback.get(media);
    }

    static void displayEpisode(JSONObject row, String episode) throws JSONException {
        row.put("cloudEpisode", episode);
        if ((!row.has("episode") && !episode.startsWith("local-"))
                || !LibraryWire.episode(row).equals(episode)) {
            String title =
                    NUMBER.matcher(episode).matches()
                            ? "第" + episode.substring(3) + "集"
                            : episode.startsWith("local-") ? "" : episode;
            row.put("episode", title).put("index", 0).put("line", "");
        }
    }

    // Only a verified plain binding can establish that the remote episode is unrelated.
    static JSONObject otherEpisodeHistory(
            JSONObject edit,
            String owner,
            ManagedResumeBindings index,
            ManagedResumeBindings.Blocked blocked,
            Map<String, JSONObject> history) {
        if (!edit.has("conflict")
                || edit.optBoolean("local")
                || edit.optBoolean("remove")
                || edit.has("mapped")
                || !"progress".equals(edit.optString("type"))) return null;
        JSONObject row = edit.optJSONObject("row");
        if (row == null || !"main".equals(row.optString("cloudEdition", "main"))) return null;
        String line = LibraryWire.line(row.optString("site"), owner), id = row.optString("id");
        if (line.isEmpty() || id.isEmpty()) return null;
        String media =
                index.activeMedia(
                        line + "\n" + id + "\nmain", edit.optString("capturedSource"), blocked);
        if (media.isEmpty()
                || !media.equals(edit.optString("capturedMedia", media))
                || !media.equals(row.optString("cloudMedia", media))) return null;
        JSONObject cloud = history.get(media);
        if (cloud == null
                || !line.equals(cloud.optString("lineId"))
                || !media.equals(cloud.optString("mediaId"))
                || !"main".equals(cloud.optString("editionId", "main"))) return null;
        String pending = LibraryWire.episode(row), remote = cloud.optString("episodeId");
        if (!pending.equals(edit.optString("capturedEpisode", pending))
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
