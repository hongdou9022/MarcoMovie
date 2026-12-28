package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import java.io.IOException;
import java.net.URI;
import java.util.Map;

/** Decode the leading sync frame of a bounded MPEG-TS segment, without starting playback. */
final class TvHlsFramePreview {
    private static final int MAX_PREFIX = 768 * 1024;
    private static final int PLAYBACK_FAST_PREFIX = 512 * 1024;
    private static final int PLAYBACK_MAX_PREFIX = 1536 * 1024;
    private static final int MAX_INIT_MAP_BYTES = 192 * 1024;
    private final URI uri;
    final String userAgent;
    private final boolean playbackMode;
    private volatile TvPreviewHlsIndex index;
    private volatile boolean preferSoftwareDecoder;
    private URI cachedKeyUri;
    private byte[] cachedKeyBytes;
    private URI cachedMapUri;
    private long cachedMapOffset = -1L;
    private long cachedMapLength = -1L;
    private byte[] cachedMapBytes;

    private TvHlsFramePreview(URI uri, String userAgent, boolean playbackMode) {
        this.uri = uri;
        this.userAgent = userAgent;
        this.playbackMode = playbackMode;
        // Never allocate hardware MediaMetadataRetriever while main TV video playback is active.
        this.preferSoftwareDecoder = playbackMode;
    }

    static TvHlsFramePreview from(String url, Map<String, String> headers) {
        URI uri = TvPreviewHlsIndex.publicIndex(url, headers);
        if (uri == null) return null;
        String ua = extractUserAgent(headers);
        if (ua != null && (ua.length() > 512 || ua.contains("\r") || ua.contains("\n")))
            return null;
        return new TvHlsFramePreview(uri, ua, false);
    }

    static TvHlsFramePreview forPlayback(
            String url, Map<String, String> headers, String declaredMime) {
        URI uri = TvPreviewHlsIndex.playbackIndex(url, declaredMime);
        if (uri == null) return null;
        String ua = extractUserAgent(headers);
        if (ua != null && (ua.length() > 512 || ua.contains("\r") || ua.contains("\n"))) ua = null;
        return new TvHlsFramePreview(uri, ua, true);
    }

    private static String extractUserAgent(Map<String, String> headers) {
        if (headers == null) return null;
        for (Map.Entry<String, String> field : headers.entrySet()) {
            if ("User-Agent".equalsIgnoreCase(field.getKey())) return field.getValue();
        }
        return null;
    }

    boolean ready() {
        return index != null;
    }

    void prepare(TvPreviewRangeFile.Budget budget) throws IOException {
        if (index == null) {
            TvPreviewHlsIndex result = TvPreviewHlsIndex.load(uri, budget, playbackMode);
            if (!budget.active()) throw new IOException("Preview cancelled");
            index = result;
        }
    }

    int startAt(long ms, int playerDuration) {
        if (!index.matchesPlaybackDuration(playerDuration)) return -1;
        long clamped = Math.max(0L, Math.min(ms, Math.max(0, durationMs() - 1)));
        TvPreviewHlsIndex.Segment s = index.at(clamped);
        return s == null ? -1 : s.start;
    }

    int durationMs() {
        return index.segments.get(index.segments.size() - 1).end;
    }

    boolean matchesDuration(int duration) {
        return index.matchesPlaybackDuration(duration);
    }

    Bitmap frame(long ms, TvPreviewRangeFile.Budget budget) throws IOException {
        return frame(ms, budget, null);
    }

    Bitmap frame(long ms, TvPreviewRangeFile.Budget budget, TvSeekPerf perf) throws IOException {
        prepare(budget);
        if (ms < 0) ms = Math.min(45000, index.segments.get(index.segments.size() - 1).end / 12);
        TvPreviewHlsIndex.Segment part = index.at(ms);
        if (part == null) return null;
        long started = android.os.SystemClock.uptimeMillis();
        int initialBytes =
                playbackMode
                        ? (part.byteRangeLength > 0L ? PLAYBACK_MAX_PREFIX : PLAYBACK_FAST_PREFIX)
                        : MAX_PREFIX;
        byte[] rawBytes = downloadSegmentPrefix(part, initialBytes, budget);
        if (budget.cancelled()) throw new IOException("Preview cancelled");
        Bitmap decoded = decodeSegmentPayload(part, rawBytes, budget, perf, started);
        if (decoded != null) return decoded;
        // 4K HEVC/high-bitrate HLS segments may need >512 KiB to contain the first complete
        // keyframe. Retry once with the expanded 1.5 MiB prefix when the initial read was capped.
        if (playbackMode
                && part.byteRangeLength <= 0L
                && rawBytes.length >= PLAYBACK_FAST_PREFIX
                && !budget.cancelled()) {
            byte[] expandedBytes = downloadSegmentPrefix(part, PLAYBACK_MAX_PREFIX, budget);
            if (!budget.cancelled() && expandedBytes.length > rawBytes.length) {
                Bitmap expandedFrame =
                        decodeSegmentPayload(part, expandedBytes, budget, perf, started);
                if (expandedFrame != null) return expandedFrame;
            }
        }
        throw new IOException("Preview decoder frame");
    }

    private byte[] downloadSegmentPrefix(
            TvPreviewHlsIndex.Segment part, int maxBytes, TvPreviewRangeFile.Budget budget)
            throws IOException {
        return part.byteRangeLength > 0L
                ? TvSeekStoryboard.download(
                        part.uri,
                        maxBytes,
                        budget,
                        true,
                        part.byteRangeOffset,
                        part.byteRangeLength)
                : TvSeekStoryboard.download(part.uri, maxBytes, budget, true);
    }

    private Bitmap decodeSegmentPayload(
            TvPreviewHlsIndex.Segment part,
            byte[] rawBytes,
            TvPreviewRangeFile.Budget budget,
            TvSeekPerf perf,
            long started)
            throws IOException {
        final byte[] decrypted = decryptIfNeeded(part, rawBytes, budget);
        final byte[] mediaBytes;
        final int offset;
        final int size;
        if (part.mapUri != null) {
            byte[] initBytes = loadInitMap(part, budget);
            mediaBytes = new byte[initBytes.length + decrypted.length];
            System.arraycopy(initBytes, 0, mediaBytes, 0, initBytes.length);
            System.arraycopy(decrypted, 0, mediaBytes, initBytes.length, decrypted.length);
            offset = 0;
            size = mediaBytes.length;
        } else {
            int first = HlsStreamProxy.findTsSyncOffset(decrypted, decrypted.length);
            if (decrypted.length - first < 3 * 188
                    || decrypted[first] != 0x47
                    || decrypted[first + 188] != 0x47
                    || decrypted[first + 376] != 0x47) throw new IOException("HLS segment format");
            mediaBytes = decrypted;
            offset = first;
            size = (decrypted.length - first) / 188 * 188;
        }
        if (perf != null)
            perf.report(TvSeekPerf.Event.SEGMENT, "ts_ready", part.start, part.end, started, 0, 0);
        if (budget.cancelled()) throw new IOException("Preview cancelled");
        // Primary: pure-CPU FFmpeg 7.1 single-keyframe memory decoder (handles 4K/10-bit HEVC,
        // H.264, open-GOP CRA, MPEG-TS non-zero PTS, and fMP4 with zero VPU contention).
        if (TvFfmpegFrameExtractor.isAvailable()) {
            Bitmap ffFrame =
                    TvFfmpegFrameExtractor.decodeMemory(
                            mediaBytes,
                            offset,
                            size,
                            TvFfmpegFrameExtractor.DEFAULT_MAX_W,
                            TvFfmpegFrameExtractor.DEFAULT_MAX_H,
                            budget::cancelled);
            if (ffFrame != null) {
                preferSoftwareDecoder = true;
                return ffFrame;
            }
        }
        MediaDataSource source =
                new MediaDataSource() {
                    @Override
                    public int readAt(long pos, byte[] out, int off, int len) {
                        if (pos < 0 || pos >= size || budget.cancelled()) return -1;
                        int n = Math.min(len, size - (int) pos);
                        System.arraycopy(mediaBytes, offset + (int) pos, out, off, n);
                        return n;
                    }

                    @Override
                    public long getSize() {
                        return size;
                    }

                    @Override
                    public void close() {}
                };
        try {
            if (!preferSoftwareDecoder) {
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(source);
                    // Mid-movie MPEG-TS segments carry non-zero PTS (e.g. 1800s). Requesting -1L
                    // decodes the first available sync keyframe regardless of PTS offset.
                    Bitmap frame = TvSeekFramePreview.decodeStill(r, -1L);
                    if (frame != null) return frame;
                } catch (RuntimeException ignored) {
                } finally {
                    try {
                        r.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (budget.cancelled()) throw new IOException("Preview cancelled");
            Bitmap swFrame =
                    TvSoftwareFrameExtractor.decodeFromDataSource(
                            source, -1L, 256, 144, budget::cancelled);
            if (swFrame != null) {
                preferSoftwareDecoder = true;
                return swFrame;
            }
            return null;
        } finally {
            source.close();
        }
    }

    private byte[] loadInitMap(TvPreviewHlsIndex.Segment part, TvPreviewRangeFile.Budget budget)
            throws IOException {
        if (cachedMapBytes != null
                && part.mapUri.equals(cachedMapUri)
                && part.mapByteRangeOffset == cachedMapOffset
                && part.mapByteRangeLength == cachedMapLength) {
            return cachedMapBytes;
        }
        byte[] downloaded =
                part.mapByteRangeLength > 0L
                        ? TvSeekStoryboard.download(
                                part.mapUri,
                                MAX_INIT_MAP_BYTES,
                                budget,
                                true,
                                part.mapByteRangeOffset,
                                part.mapByteRangeLength)
                        : TvSeekStoryboard.download(part.mapUri, MAX_INIT_MAP_BYTES, budget, false);
        if (downloaded == null || downloaded.length == 0) {
            throw new IOException("Empty HLS init segment");
        }
        cachedMapUri = part.mapUri;
        cachedMapOffset = part.mapByteRangeOffset;
        cachedMapLength = part.mapByteRangeLength;
        cachedMapBytes = downloaded;
        return downloaded;
    }

    private byte[] decryptIfNeeded(
            TvPreviewHlsIndex.Segment part, byte[] input, TvPreviewRangeFile.Budget budget)
            throws IOException {
        if (part.keyUri == null) return input;
        if (input == null || input.length < 16) throw new IOException("Encrypted HLS too small");
        byte[] key = cachedKeyBytes;
        if (key == null || !part.keyUri.equals(cachedKeyUri)) {
            byte[] downloaded = TvSeekStoryboard.download(part.keyUri, 64, budget, false);
            if (downloaded.length != 16) throw new IOException("Invalid AES-128 key");
            cachedKeyUri = part.keyUri;
            cachedKeyBytes = downloaded;
            key = downloaded;
        }
        byte[] iv = part.iv;
        if (iv == null) {
            iv = new byte[16];
            long seq = part.sequence;
            for (int i = 15; i >= 8; i--) {
                iv[i] = (byte) (seq & 0xffL);
                seq >>>= 8;
            }
        }
        int aligned = (input.length / 16) * 16;
        try {
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(
                    javax.crypto.Cipher.DECRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(key, "AES"),
                    new javax.crypto.spec.IvParameterSpec(iv));
            return cipher.doFinal(input, 0, aligned);
        } catch (Exception err) {
            throw new IOException("HLS preview decrypt failed", err);
        }
    }
}
