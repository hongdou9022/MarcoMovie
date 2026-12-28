package com.cloud.movie.tv;

import java.util.HashMap;
import java.util.Map;

/** Built in the library writer. Read-only once published with the completed projection. */
final class TvManagedResumeBindings {
    interface Blocked {
        boolean excludes(String sourceId);
    }

    private final String owner;
    private final long generation;
    private final Map<String, String> media = new HashMap<>();
    private final Map<String, String> sources = new HashMap<>();

    TvManagedResumeBindings(String owner, long generation) {
        this.owner = owner;
        this.generation = generation;
    }

    boolean current(String owner, long generation) {
        return this.owner.equals(owner) && this.generation == generation;
    }

    // A ref shared by multiple scopes cannot prove a whole-work binding.
    void add(String ref, String work, String sourceId, boolean plain) {
        if (!plain
                || media.containsKey(ref)
                || work == null
                || work.isEmpty()
                || sourceId == null
                || sourceId.isEmpty()) {
            media.put(ref, "");
            sources.remove(ref);
            return;
        }
        media.put(ref, work);
        sources.put(ref, sourceId);
    }

    String activeMedia(String ref, String expectedSource, Blocked blocked) {
        String work = media.get(ref), source = sources.get(ref);
        if (work == null || work.isEmpty() || source == null || blocked.excludes(source)) return "";
        return expectedSource.isEmpty() || expectedSource.equals(source) ? work : "";
    }

    boolean canBorrow(
            String target,
            String candidate,
            String expectedMedia,
            String edition,
            String episode,
            String mapping,
            Blocked blocked) {
        if (!"main".equals(edition)
                || mapping == null
                || !mapping.isEmpty()
                || episode == null
                || episode.startsWith("local-")
                || target.equals(candidate)) return false;
        String work = media.get(target);
        if (work == null || work.isEmpty() || !work.equals(media.get(candidate))) return false;
        if (expectedMedia != null
                && !expectedMedia.isEmpty()
                && !expectedMedia.equals(media.get(target))) return false;
        // A local dispute or unlink can land after publication and before the next network sync.
        return !blocked.excludes(sources.get(target)) && !blocked.excludes(sources.get(candidate));
    }
}
