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
    private String lastSite, lastLine, lastMime, lastLanguage;
    private int lastWidth, lastHeight, lastChannels;
    private double lastRate;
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
        String siteName = site == null ? "" : site.name;
        String lineName = line == null ? "" : line.name;
        if (owner != null && prepared) {
            try {
                JSONObject info = owner.decoderDiagnostics();
                if (info == null) info = new JSONObject();
                int width = info.optInt("width"), height = info.optInt("height");
                if (width <= 0 || height <= 0) {
                    width = owner.getVideoWidth();
                    height = owner.getVideoHeight();
                }
                updateLabels(
                        siteName,
                        lineName,
                        width,
                        height,
                        info.optString("video_mime"),
                        info.optDouble("frame_rate", 0),
                        info.optString("audio_language"),
                        info.optInt("channels", info.optInt("audio_channels")));
                if (!resolution.isEmpty()) nextRead = now + 8000;
                return true;
            } catch (RuntimeException ignored) {
                // A released engine can be replaced while a line change is pending.
            }
        }
        lastMime = null;
        station = WatchSpecs.source(siteName, lineName);
        summary = station;
        resolution = "";
        return true;
    }

    // Poll and rebind on schedule even when the displayed fields have not changed.
    // A missing or failed player clears lastMime so the next good read rebuilds the labels.
    private void updateLabels(
            String site,
            String line,
            int width,
            int height,
            String mime,
            double rate,
            String language,
            int channels) {
        if (lastMime != null
                && lastMime.equals(mime)
                && lastWidth == width
                && lastHeight == height
                && lastChannels == channels
                && Double.compare(lastRate, rate) == 0
                && java.util.Objects.equals(lastSite, site)
                && java.util.Objects.equals(lastLine, line)
                && java.util.Objects.equals(lastLanguage, language)) return;
        station = WatchSpecs.source(site, line);
        resolution = WatchSpecs.resolution(width, height);
        summary = WatchSpecs.summary(station, resolution, mime, rate, language, channels);
        lastSite = site;
        lastLine = line;
        lastWidth = width;
        lastHeight = height;
        lastMime = mime;
        lastRate = rate;
        lastLanguage = language;
        lastChannels = channels;
    }

    void invalidate() {
        nextRead = 0;
    }
}
