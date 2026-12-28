package com.cloud.movie.tv;

import android.os.SystemClock;
import org.json.JSONObject;

/** One snapshot per open player. Never poll a decoder for each timeline tick. */
final class WatchStreamInfo {
    private long nextRead;
    private MoviePlayer owner;
    private Cms.Line line;
    private Cms.Episode episode;
    private boolean prepared;
    String station = "", resolution = "", summary = "";

    boolean update(MainActivity a, Cms.Site site) {
        long now = SystemClock.uptimeMillis();
        if (owner == a.player
                && line == a.activeLine
                && episode == a.activeEpisode
                && prepared == a.prepared
                && now < nextRead) return false;
        owner = a.player;
        line = a.activeLine;
        episode = a.activeEpisode;
        prepared = a.prepared;
        nextRead = now + 2500;
        station = WatchSpecs.source(site == null ? "" : site.name, line == null ? "" : line.name);
        summary = station;
        resolution = "";
        if (owner != null && prepared) {
            try {
                JSONObject info = owner.decoderDiagnostics();
                if (info == null) info = new JSONObject();
                int width = info.optInt("width"), height = info.optInt("height");
                if (width <= 0 || height <= 0) {
                    width = owner.getVideoWidth();
                    height = owner.getVideoHeight();
                }
                resolution = WatchSpecs.resolution(width, height);
                summary =
                        WatchSpecs.summary(
                                station,
                                resolution,
                                info.optString("video_mime"),
                                info.optDouble("frame_rate", 0),
                                info.optString("audio_language"),
                                info.optInt("channels", info.optInt("audio_channels")));
                if (!resolution.isEmpty()) nextRead = now + 8000;
            } catch (RuntimeException ignored) {
                // A released engine can be replaced while a line change is pending.
            }
        }
        return true;
    }

    void invalidate() {
        nextRead = 0;
    }
}
