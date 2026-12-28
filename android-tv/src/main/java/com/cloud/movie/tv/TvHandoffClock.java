package com.cloud.movie.tv;

/** Local decoder restart position only; never emit a seek or replace remote history with this offset. */
final class TvHandoffClock {
    static int start(
            int current, int previousPoint, boolean change, boolean first, int userPosition) {
        if (userPosition >= 0) return userPosition;
        int p = Math.max(0, current);
        if (!change) return p;
        int back = first ? 5000 : 3000;
        int source = previousPoint >= p && previousPoint - p <= back ? previousPoint : p;
        return Math.max(0, source - back);
    }

    // Only a local automatic rewind gets the original continuation point as a floor.
    static int prerollEnd(int initial, int anchor) {
        return initial >= 0 && anchor > initial && initial == Math.max(0, anchor - 3000)
                ? anchor
                : 0;
    }

    static boolean comparable(long original, long replacement, boolean knownCut) {
        if (!knownCut) return original > 0 && replacement == original;
        if (original <= 0 || replacement <= 0) return true;
        return (double) Math.abs(original - replacement) / original <= .10;
    }

    static boolean acceptsTransfer(Cms.Episode target, int duration) {
        if (target.media == null || duration <= 0 || !target.media.has("_al14OriginDurationMs"))
            return true;
        return target.media.optInt("_al14TransferAnchorMs") < duration
                && comparable(target.media.optInt("_al14OriginDurationMs"), duration, true);
    }

    static int confirmed(Cms.Episode from, Cms.Episode to, int current, int duration) {
        org.json.JSONObject prior = from == null ? null : from.media;
        int base = prior == null ? -1 : prior.optInt("_al14TransferAnchorMs", -1);
        if (to != null && to.media != null) {
            // Keep the last measured duration when a backup failed before preparation.
            int measured =
                    duration > 0 || prior == null
                            ? duration
                            : prior.optInt("_al14OriginDurationMs");
            try {
                to.media.put(
                        "_al14TransferAnchorMs",
                        base >= current && base - current <= 3000 ? base : current);
                to.media.put("_al14OriginDurationMs", measured);
            } catch (org.json.JSONException ignored) {
            }
        }
        return start(current, base, true, false, -1);
    }
}
