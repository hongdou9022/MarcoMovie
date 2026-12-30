package com.cloud.movie.tv;

/** Progress of one uninterrupted local playback, sampled on the application thread. */
final class PlaybackSoak {
    private final PlaybackTrace trace;
    private final long goalMs;
    private long startedAt = -1;
    private long basePosition, lastPosition, lastAt;
    private int lastAudio, lastVideo;
    private int samples, bufferingSamples;
    private boolean complete;
    private String callbacks;

    PlaybackSoak(int seconds, PlaybackTrace trace) {
        if (seconds < 1 || seconds > 86400) throw new IllegalArgumentException();
        this.trace = trace;
        goalMs = seconds * 1000L;
    }

    long timeoutMs() {
        return goalMs + Math.max(60_000L, goalMs / 4);
    }

    long nextDelayMs() {
        long progress = Math.min(lastAt - startedAt, lastPosition - basePosition);
        return Math.min(30_000L, Math.max(1_000L, goalMs - progress));
    }

    boolean record(long now, long position, int audio, int video) {
        return record(now, position, audio, video, false);
    }

    boolean record(long now, long position, int audio, int video, boolean buffering) {
        if (complete || now < 0 || position < 0 || audio < 0 || video < 0) {
            throw new IllegalStateException();
        }
        if (samples == 0) {
            startedAt = now;
            basePosition = position;
        } else {
            // Never count a seek, restart or a clock moving over a frozen decoder as playback.
            if (now <= lastAt || position <= lastPosition || audio <= lastAudio || video <= lastVideo
                    || position - lastPosition > (now - lastAt) + 3000) {
                throw new IllegalStateException();
            }
        }
        samples++;
        if (buffering) bufferingSamples++;
        lastAt = now;
        lastPosition = position;
        lastAudio = audio;
        lastVideo = video;
        complete = !buffering && now - startedAt >= goalMs && position - basePosition >= goalMs;
        callbacks = trace.soakSample(now, complete);
        return complete;
    }

    String report() {
        return "CT135 SAMPLE n=" + samples + " elapsed=" + (lastAt - startedAt)
                + " advanced=" + (lastPosition - basePosition) + " position=" + lastPosition
                + " audio=" + lastAudio + " video=" + lastVideo
                + " sampledBuffering=" + bufferingSamples + " complete=" + (complete ? 1 : 0)
                + "\nCT135 BUFFERING n=" + samples
                + " wallMinusMediaMs=" + ((lastAt - startedAt) - (lastPosition - basePosition))
                + " " + callbacks;
    }
}
