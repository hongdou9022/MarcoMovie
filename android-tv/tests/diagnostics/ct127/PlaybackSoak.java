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
    private volatile String rejection = "";

    enum Gate { SESSION, TRACKS, PLAYING, COUNTERS }

    void check(boolean ok, Gate gate) {
        if (ok) return;
        rejection = "CT135 REJECT n=" + (samples + 1) + " gate=" + gate + "\n";
        throw new IllegalStateException();
    }

    String rejection() {
        return rejection;
    }

    private void reject(String gate, long now, long position, int audio, int video, boolean buffering) {
        // A rejected observation must not become the next baseline or enter SAMPLE totals.
        rejection = "CT135 REJECT n=" + (samples + 1) + " gate=" + gate
                + " now=" + now + " position=" + position + " audio=" + audio + " video=" + video
                + " buffering=" + (buffering ? 1 : 0)
                + (samples == 0 ? "" : " elapsedStep=" + (now - lastAt)
                        + " positionStep=" + (position - lastPosition)
                        + " audioStep=" + (audio - lastAudio) + " videoStep=" + (video - lastVideo))
                + "\n";
        throw new IllegalStateException();
    }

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
            reject(complete ? "COMPLETE" : "INVALID", now, position, audio, video, buffering);
        }
        if (samples == 0) {
            startedAt = now;
            basePosition = position;
        } else {
            // Never count a seek, restart or a clock moving over a frozen decoder as playback.
            String gate = null;
            if (now <= lastAt) gate = "CLOCK";
            else if (position <= lastPosition) gate = "POSITION";
            else if (audio <= lastAudio) gate = "AUDIO";
            else if (video <= lastVideo) gate = "VIDEO";
            else if (position - lastPosition > (now - lastAt) + 3000) gate = "JUMP";
            if (gate != null) reject(gate, now, position, audio, video, buffering);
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
