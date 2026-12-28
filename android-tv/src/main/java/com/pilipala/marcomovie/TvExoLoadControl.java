package com.pilipala.marcomovie;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.DefaultAllocator;

/** Allows a larger, still heap-bounded read-ahead for demanding progressive movies. */
final class TvExoLoadControl extends DefaultLoadControl {
    private static final int MIB = 1024 * 1024;
    private final int baseBytes;
    private final int memoryClassMb;
    private final boolean lowRam;
    volatile boolean progressiveVod;
    volatile boolean localFile;
    volatile boolean parkedForReuse;
    volatile StartupTransferRate startupRate;
    private volatile long selectedBps;
    private long durationUs;
    private final androidx.media3.common.Timeline.Period moviePeriod =
            new androidx.media3.common.Timeline.Period();
    private boolean demandingVideo;
    private volatile int selectedBytes;
    private volatile Allocator selectedAllocator;

    TvExoLoadControl(MoviePlayer.LoadControlProfile profile, int memoryClassMb, boolean lowRam) {
        super(
                new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
                profile.minBufferMs,
                profile.minBufferMs,
                profile.maxBufferMs,
                profile.maxBufferMs,
                profile.startBufferMs,
                profile.startBufferMs,
                profile.rebufferMs,
                profile.rebufferMs,
                C.LENGTH_UNSET,
                profile.prioritizeTimeOverSize,
                profile.prioritizeTimeOverSize,
                0,
                false);
        this.baseBytes = profile.targetBufferBytes;
        this.memoryClassMb = memoryClassMb;
        this.lowRam = lowRam;
    }

    @Override
    protected int calculateTargetBufferBytes(
            Parameters parameters, ExoTrackSelection[] selections) {
        selectedAllocator = getAllocator(parameters.playerId);
        demandingVideo = false;
        selectedBps = 0;
        durationUs = C.TIME_UNSET;
        if (progressiveVod) {
            boolean allTrackRatesKnown = true;
            durationUs = movieDurationUs(parameters);
            for (ExoTrackSelection selection : selections) {
                if (selection == null) continue;
                int type = selection.getTrackGroup().type;
                if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_VIDEO) continue;
                Format format = selection.getSelectedFormat();
                if (type == C.TRACK_TYPE_VIDEO)
                    demandingVideo |= isDemandingVideo(format.width, format.height, format.bitrate);
                if (format.bitrate > 0) selectedBps += format.bitrate;
                else allTrackRatesKnown = false;
            }
            if (!allTrackRatesKnown) selectedBps = -1;
        }
        Runtime heap = Runtime.getRuntime();
        long used = heap.totalMemory() - heap.freeMemory();
        long headroom = Math.min(heap.maxMemory(), (long) memoryClassMb * MIB) - used;
        int target = targetBytes(baseBytes, demandingVideo, memoryClassMb, lowRam, headroom);
        selectedBytes = clampToLiveHeadroom(target, memoryClassMb, lowRam, headroom);
        return selectedBytes;
    }

    boolean canReadLargeChunks() {
        return !lowRam && memoryClassMb >= 256;
    }

    int getAllocatedBufferBytes() {
        Allocator allocator = selectedAllocator;
        if (allocator == null) return -1;
        try {
            return allocator.getTotalBytesAllocated();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    int getTargetBufferBytes() {
        int current = selectedBytes;
        return current > 0 ? current : baseBytes;
    }

    long getSelectedTracksBitrateBps() {
        return selectedBps;
    }

    static boolean isDemandingVideo(int width, int height, int bitrate) {
        return width >= 3840 || height >= 2160 || bitrate >= 32_000_000;
    }

    static int targetBytes(int base, boolean demanding, int heapMb, boolean lowRam, long headroom) {
        if (!demanding || lowRam || heapMb < 256) return base;
        long budget = Math.min(96L, heapMb / 4) * MIB;
        return (int) Math.max(base, Math.min(budget, headroom / 3));
    }

    /**
     * Dynamic live-heap safety clamp for 128–192MB TVs: when available Java heap headroom is tight
     * during playback startup (e.g. 128MB MiTV4 API 23 with search/home structures resident), caps
     * ExoPlayer's allocator target to half the remaining headroom (floor 4 MiB) to prevent OOM/LMK
     * kills without reducing the buffer when headroom is healthy.
     */
    static int clampToLiveHeadroom(
            int targetBytes, int heapMb, boolean lowRam, long headroomBytes) {
        if (targetBytes <= 4 * MIB) return targetBytes;
        if (!(lowRam || (heapMb > 0 && heapMb <= 192))) return targetBytes;
        if (headroomBytes <= 0L) return Math.min(targetBytes, 6 * MIB);
        long safeHalf = Math.max(4L * MIB, headroomBytes / 2L);
        return (int) Math.min(targetBytes, safeHalf);
    }

    @Override
    public boolean shouldContinueLoading(Parameters parameters) {
        if (parkedForReuse) return false;
        return super.shouldContinueLoading(parameters);
    }

    @Override
    public boolean shouldStartPlayback(Parameters p) {
        if (!super.shouldStartPlayback(p)) return false;
        // Never deadlock Media3's stuck-player watchdog: if LoadControl has stopped fetching
        // (e.g. byte cap reached during deep seek on a 4K progressive cloud stream), allow
        // playback to start immediately instead of holding indefinitely for 5s rebuffer reserve.
        if (!shouldContinueLoading(p)) {
            StartupTransferRate rate = startupRate;
            if (rate != null) rate.abandon();
            return true;
        }
        StartupTransferRate rate = startupRate;
        if (!progressiveVod || !demandingVideo || p.playbackSpeed > 1f) {
            if (rate != null) rate.abandon();
            return true;
        }
        long playoutUs =
                Util.getPlayoutDurationForMediaDuration(p.bufferedDurationUs, p.playbackSpeed);
        Allocator allocator = selectedAllocator;
        int allocated = allocator != null ? allocator.getTotalBytesAllocated() : 0;
        boolean normal =
                hasMovieReserve(localFile, p.rebuffering, playoutUs, allocated, selectedBytes);
        if (rate == null) return normal;
        if (normal || p.rebuffering || p.playbackPositionUs != 0) {
            rate.abandon();
            return normal;
        }
        // Some progressive sources first publish duration after tracks. Consult the refreshed
        // timeline when needed, without carrying any data across source changes.
        if (durationUs <= 0) durationUs = movieDurationUs(p);
        if (rate.sustained(
                android.os.SystemClock.elapsedRealtime(), playoutUs, durationUs, selectedBps)) {
            rate.abandon();
            AppLog.i(
                    "TvExoLoadControl",
                    "Sustained UHD transfer, initial reserve " + playoutUs / 1000 + " ms");
            return true;
        }
        return false;
    }

    private long movieDurationUs(Parameters parameters) {
        int index = parameters.timeline.getIndexOfPeriod(parameters.mediaPeriodId.periodUid);
        return index == C.INDEX_UNSET
                ? C.TIME_UNSET
                : parameters.timeline.getPeriod(index, moviePeriod).getDurationUs();
    }

    void finishInitialTransfer() {
        StartupTransferRate rate = startupRate;
        if (rate != null) rate.abandon();
    }

    static boolean hasMovieReserve(
            boolean localFile, boolean rebuffering, long playoutUs, int allocated, int target) {
        // The standard start threshold is sufficient for a file on disk. Keep the longer
        // recovery threshold if the storage actually stalls. Network-backed content URIs
        // and loopback streaming proxies still need the network startup reserve.
        if (localFile && !rebuffering) return true;
        // LoadControl may already have stopped fetching at its byte limit on small heaps.
        return playoutUs >= (rebuffering ? 5_000_000L : 2_000_000L)
                || (target > 0 && allocated >= target);
    }
}
