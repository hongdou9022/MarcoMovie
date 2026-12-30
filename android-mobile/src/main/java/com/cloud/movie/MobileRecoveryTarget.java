package com.cloud.movie;

import java.util.List;
import java.util.Set;

/** A matching episode on a permitted alternate line, in the host's existing preference order. */
final class MobileRecoveryTarget {
    final Cms.Line line;
    final Cms.Episode episode;

    private MobileRecoveryTarget(Cms.Line line, Cms.Episode episode) {
        this.line = line;
        this.episode = episode;
    }

    interface Eligibility {
        boolean allows(Cms.Line line, Cms.Episode episode);
    }

    static MobileRecoveryTarget first(
            Cms.Line current,
            Cms.Episode selected,
            Set<String> tried,
            List<Cms.Line> ranked,
            Eligibility eligibility) {
        for (Cms.Line line : ranked) {
            if (line == null
                    || line == current
                    || tried.contains(PlaybackLineSelection.lineKey(line))) continue;
            Cms.Episode match = PlaybackLineSelection.sibling(line, current, selected);
            if (match != null && eligibility.allows(line, match)) {
                return new MobileRecoveryTarget(line, match);
            }
        }
        return null;
    }

    static MobileRecoveryTarget afterError(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line current,
            Cms.Episode failed,
            Cms.Episode selected) {
        return first(
                current,
                selected,
                PlaybackLineSelection.tried(failed, current),
                MobileLineJournal.ranked(a, site, video, current, selected, video.lines),
                (line, episode) -> PlaybackController.canAutoHopToLine(a, site, line, episode));
    }

    // Invoked only once the stall timer has rechecked ownership, pause and seek state.
    // The inline journal ranks by selection, fullscreen by resolved media. Both match
    // siblings against the selection, which may differ from the resolved episode.
    static MobileRecoveryTarget afterStall(
            MainActivity a,
            MoviePlayer player,
            Cms.Site site,
            Cms.Video video,
            Cms.Line current,
            Cms.Episode resolved,
            Cms.Episode selected,
            Cms.Episode rankBy) {
        if (!MobileVodRecovery.budget(resolved, android.os.SystemClock.elapsedRealtime(), false)
                || video == null
                || video.lines == null
                || current == null) return null;
        Set<String> tried = PlaybackLineSelection.tried(resolved, current);
        MobileLineJournal.observe(a, player, site.key, video.id, current, resolved.name, 2);
        return first(
                current,
                selected,
                tried,
                MobileLineJournal.ranked(a, site, video, current, rankBy, video.lines),
                (line, episode) -> PlaybackController.canAutoHopToLine(a, site, line, episode));
    }

    void markHop(Cms.Episode from, Cms.Line current) {
        PlaybackLineSelection.markHop(from, current, episode);
        MobileVodRecovery.mark(episode);
    }

    int commitStallHop(MoviePlayer player, Cms.Episode from, Cms.Line current) {
        markHop(from, current);
        return MobileTransferClock.confirmed(
                from, episode, player.getCurrentPosition(), player.getDuration());
    }
}
