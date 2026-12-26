package com.cloud.movie;

/** Detaches callbacks before releasing an engine. Live handoffs detach callbacks only. */
final class PlaybackEngineCleanup {
    private PlaybackEngineCleanup() {}

    private static void detach(Runnable action) {
        try {
            action.run();
        } catch (Throwable ignored) {
            // A partially initialized engine may reject a listener setter.
            // Continue detaching the remaining listeners.
        }
    }

    static void detachListeners(MoviePlayer player) {
        if (player == null) return;
        detach(() -> player.setOnPreparedListener(null));
        detach(() -> player.setOnCompletionListener(null));
        detach(() -> player.setOnVideoSizeChangedListener(null));
        detach(() -> player.setOnErrorListener(null));
        detach(() -> player.setOnHdrChangedListener(null));
        detach(() -> player.setOnBufferingListener(null));
        detach(() -> player.setOnTextTracksChangedListener(null));
        detach(() -> player.setOnAudioTracksChangedListener(null));
        detach(() -> player.setSubtitleListener(null));
        detach(() -> player.setCuesListener(null));
        detach(() -> player.setOnSeekPositionListener(null));
    }

    static void release(MoviePlayer player) {
        if (player == null) return;
        MobileVodRecovery.dispose(player);
        detachListeners(player);
        detach(() -> player.setSurface(null));
        player.release();
    }
}
