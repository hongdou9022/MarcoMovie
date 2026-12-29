package com.cloud.movie.tv;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Tracks;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.extractor.ExtractorsFactory;

/** One matched fixture. Control mode leaves both data and extractor factories untouched. */
final class ProbeMedia implements AnalyticsListener {
    final PlaybackTrace trace;
    final int p;
    final ExoPlayer player;
    private LoopbackTrace full;

    ProbeMedia(PlaybackTrace trace, int p, ExoPlayer player) {
        this.trace = trace;
        this.p = p;
        this.player = player;
    }

    ExtractorsFactory attach(Uri fixture, DefaultDataSource.Factory data, ExtractorsFactory extractors) {
        if (trace.control) {
            trace.controlPrepare(p);
            // A later Player.Listener may miss errors if the production listener releases inline.
            player.addAnalyticsListener(this);
            return extractors;
        }
        full = new LoopbackTrace(trace, p, fixture, player, extractors);
        player.addAnalyticsListener(full);
        // Appends to the production HTTP speed listener.
        data.setTransferListener(full);
        return full;
    }

    void detach() {
        player.removeAnalyticsListener(trace.control ? this : full);
    }

    void snapshot(int event) {
        if (full != null) full.snapshot(event);
    }

    boolean matchesTracks(boolean wantsAudio) {
        if (!trace.control && full.requests.get() == 0) return false;
        Tracks tracks = player.getCurrentTracks();
        boolean audio = tracks.containsType(C.TRACK_TYPE_AUDIO);
        boolean selected = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO);
        if (trace.control) trace.controlTracks(p, audio, selected);
        return audio == wantsAudio && selected == wantsAudio;
    }

    // Control only. Keep track evidence even when an error precedes the output gate.
    @Override public void onTracksChanged(EventTime time, Tracks tracks) {
        trace.controlTracks(p, tracks.containsType(C.TRACK_TYPE_AUDIO),
                tracks.isTypeSelected(C.TRACK_TYPE_AUDIO));
    }

    @Override public void onPlayerError(EventTime time, PlaybackException error) {
        // No transfer or extractor observation in this arm. Preserve the error event time values.
        trace.playerError(p, error, -1, -1, time.currentPlaybackPositionMs, time.totalBufferedDurationMs);
    }
}
