package com.cloud.movie;

/** Local decoder restart position only; never emit a seek or replace remote history with this offset. */
final class MobileTransferClock {
    static int start(
            int current, int previousPoint, boolean change, boolean first, int userPosition) {
        int delay = first ? 5000 : 3000;
        if (userPosition >= 0) return userPosition;
        if (!change) return Math.max(0, current);
        int anchor = current;
        if (previousPoint >= 0
                && current >= Math.max(0, previousPoint - delay)
                && current <= previousPoint) anchor = previousPoint;
        return Math.max(0, anchor - delay);
    }

    static int resumeFloor(int position, int previous) {
        if (previous <= 0 || position < 0 || position >= previous) return 0;
        return position == start(previous, -1, true, false, -1) ? previous : 0;
    }

    static boolean comparable(long original, long replacement, boolean knownCut) {
        if (!knownCut) return original > 0 && original == replacement;
        return original <= 0
                || replacement <= 0
                || (double) Math.abs(original - replacement) / original <= .10;
    }

    static boolean acceptsTransfer(Cms.Episode episode, int duration) {
        if (episode.media == null || !episode.media.has("_al14OriginDurationMs")) return true;
        int anchor = episode.media.optInt("_al14TransferAnchorMs", 0);
        return (duration <= 0 || anchor < duration)
                && comparable(episode.media.optInt("_al14OriginDurationMs"), duration, true);
    }

    static int confirmed(Cms.Episode from, Cms.Episode to, int current, int duration) {
        int anchor = current;
        if (from != null && from.media != null) {
            int previous = from.media.optInt("_al14TransferAnchorMs", -1);
            if (previous >= current && previous - current <= 3000) anchor = previous;
            // A failed intermediate decoder may never have reported its duration.
            if (duration <= 0) duration = from.media.optInt("_al14OriginDurationMs", 0);
        }
        if (to != null && to.media != null) {
            try {
                to.media.put("_al14TransferAnchorMs", anchor);
                to.media.put("_al14OriginDurationMs", duration);
            } catch (org.json.JSONException ignored) {
            }
        }
        return start(current, anchor, true, false, -1);
    }
}
