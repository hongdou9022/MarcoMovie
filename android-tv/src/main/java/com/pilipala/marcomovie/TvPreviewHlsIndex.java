package com.pilipala.marcomovie;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Public HLS VOD only. Timing comes from the declared durations, including discontinuities. */
final class TvPreviewHlsIndex {
    private static final int MAX_INDEX = 512 * 1024;
    private static final Pattern BANDWIDTH = Pattern.compile("(?:^|,)BANDWIDTH=([0-9]+)(?:,|$)");
    private static final Pattern CODECS = Pattern.compile("(?:^|,)CODECS=\"([^\"]+)\"");
    private static final Pattern KEY_METHOD = Pattern.compile("(?:^|,)METHOD=([^,\\s]+)");
    private static final Pattern KEY_URI = Pattern.compile("(?:^|,)URI=\"([^\"]+)\"");
    private static final Pattern KEY_IV = Pattern.compile("(?:^|,)IV=0[xX]([0-9a-fA-F]+)");
    private static final Pattern MAP_BYTERANGE =
            Pattern.compile("(?:^|,)BYTERANGE=\"([0-9]+)(?:@([0-9]+))?\"");

    static final class Segment {
        final int start, end;
        final URI uri;
        final URI keyUri;
        final byte[] iv;
        final long sequence;
        final URI mapUri;
        final long mapByteRangeOffset;
        final long mapByteRangeLength;
        final long byteRangeOffset;
        final long byteRangeLength;

        Segment(int start, int end, URI uri) {
            this(start, end, uri, null, null, 0L, null, -1L, -1L, -1L, -1L);
        }

        Segment(int start, int end, URI uri, URI keyUri, byte[] iv, long sequence) {
            this(start, end, uri, keyUri, iv, sequence, null, -1L, -1L, -1L, -1L);
        }

        Segment(
                int start,
                int end,
                URI uri,
                URI keyUri,
                byte[] iv,
                long sequence,
                URI mapUri,
                long mapByteRangeOffset,
                long mapByteRangeLength,
                long byteRangeOffset,
                long byteRangeLength) {
            this.start = start;
            this.end = end;
            this.uri = uri;
            this.keyUri = keyUri;
            this.iv = iv;
            this.sequence = sequence;
            this.mapUri = mapUri;
            this.mapByteRangeOffset = mapByteRangeOffset;
            this.mapByteRangeLength = mapByteRangeLength;
            this.byteRangeOffset = byteRangeOffset;
            this.byteRangeLength = byteRangeLength;
        }
    }

    final List<Segment> segments = new ArrayList<>();
    private URI variant;
    private long variantRate = Long.MAX_VALUE;
    private boolean variantHasVideo;
    private boolean playbackMode;

    static URI publicIndex(String address, Map<String, String> headers) {
        if (address == null) return null;
        if (headers != null)
            for (String name : headers.keySet())
                if (!"User-Agent".equalsIgnoreCase(name) && !"Accept".equalsIgnoreCase(name))
                    return null;
        try {
            URI uri = URI.create(address);
            URI checked = TvSeekStoryboard.resolve(uri, address);
            if (checked == null || uri.getRawFragment() != null) return null;
            String path = uri.getPath().toLowerCase(Locale.ROOT);
            return path.endsWith(".m3u8") && !path.contains("/proxy/") && !path.contains("/stream/")
                    ? uri
                    : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Active playback HLS index: permits playback headers, query tokens, proxies, and CDN hosts. */
    static URI playbackIndex(String address, String declaredMime) {
        if (address == null || address.trim().isEmpty()) return null;
        try {
            URI uri = URI.create(address.trim());
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null) {
                return null;
            }
            String lower = address.toLowerCase(Locale.ROOT);
            String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase(Locale.ROOT);
            String mime = declaredMime == null ? "" : declaredMime.toLowerCase(Locale.ROOT);
            if (path.endsWith(".m3u8")
                    || path.contains(".m3u8")
                    || path.endsWith("/hls")
                    || path.contains("/hls/")
                    || lower.contains(".m3u8?")
                    || lower.contains("type=m3u8")
                    || lower.contains("format=m3u8")
                    || mime.contains("mpegurl")
                    || mime.contains("m3u8")) {
                return uri;
            }
            return null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static URI resolvePlaybackUri(URI base, String value) {
        if (base == null || value == null || value.trim().isEmpty()) return null;
        try {
            URI url = base.resolve(value.trim());
            String scheme = url.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || url.getHost() == null
                    || url.getUserInfo() != null) {
                return null;
            }
            return url;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static byte[] parseHexIv(String hex) {
        if (hex == null || hex.isEmpty() || hex.length() > 32) return null;
        String padded = hex;
        while (padded.length() < 32) padded = "0" + padded;
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(padded.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    static TvPreviewHlsIndex load(URI uri, TvPreviewRangeFile.Budget budget) throws IOException {
        return load(uri, budget, false);
    }

    static TvPreviewHlsIndex load(URI uri, TvPreviewRangeFile.Budget budget, boolean playbackMode)
            throws IOException {
        TvPreviewHlsIndex playlist = read(uri, budget, playbackMode);
        if (playlist.variant != null) playlist = read(playlist.variant, budget, playbackMode);
        if (playlist.segments.isEmpty()) throw new IOException("No VOD media playlist");
        playlist.playbackMode = playbackMode;
        return playlist;
    }

    private static TvPreviewHlsIndex read(
            URI uri, TvPreviewRangeFile.Budget budget, boolean playbackMode) throws IOException {
        String doc =
                new String(
                        TvSeekStoryboard.download(
                                uri, playbackMode ? MAX_INDEX : 256 * 1024, budget),
                        StandardCharsets.UTF_8);
        return playbackMode ? parseForPlayback(uri, doc) : parse(uri, doc);
    }

    static TvPreviewHlsIndex parseForPlayback(URI base, String doc) throws IOException {
        TvPreviewHlsIndex list = parseInternal(base, doc, true);
        list.playbackMode = true;
        return list;
    }

    static TvPreviewHlsIndex parse(URI base, String doc) throws IOException {
        return parseInternal(base, doc, false);
    }

    private static TvPreviewHlsIndex parseInternal(URI base, String doc, boolean playbackMode)
            throws IOException {
        TvPreviewHlsIndex list = new TvPreviewHlsIndex();
        int maxLen = playbackMode ? MAX_INDEX : 256 * 1024;
        if (doc.length() > maxLen) throw new IOException("Large HLS index");
        String[] lines = doc.trim().split("\\r?\\n");
        if (!"#EXTM3U".equals(lines[0].replace("\uFEFF", "").trim()))
            throw new IOException("Invalid HLS");
        long timeUs = 0, durationUs = -1, mediaSeq = 0;
        boolean ended = false, master = false, gap = false;
        String attrs = null;
        URI activeKeyUri = null;
        byte[] activeKeyIv = null;
        URI activeMapUri = null;
        long activeMapOffset = -1L;
        long activeMapLength = -1L;
        long pendingRangeLength = -1L;
        long pendingRangeOffset = -1L;
        long lastRangeEnd = 0L;
        URI lastRangeUri = null;
        for (int i = 1; i < lines.length; i++) {
            String s = lines[i].trim();
            if (s.isEmpty()) continue;
            if (s.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                try {
                    mediaSeq = Long.parseLong(s.substring(22).trim());
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            if (s.startsWith("#EXT-X-KEY:")) {
                if ("#EXT-X-KEY:METHOD=NONE".equals(s)) {
                    activeKeyUri = null;
                    activeKeyIv = null;
                    continue;
                }
                if (!playbackMode) throw new IOException("Unsupported HLS timeline");
                String keyAttrs = s.substring(11);
                Matcher mm = KEY_METHOD.matcher(keyAttrs);
                String method = mm.find() ? mm.group(1).trim().toUpperCase(Locale.ROOT) : "";
                if ("NONE".equals(method)) {
                    activeKeyUri = null;
                    activeKeyIv = null;
                    continue;
                }
                if (!"AES-128".equals(method)) throw new IOException("Unsupported HLS encryption");
                Matcher um = KEY_URI.matcher(keyAttrs);
                URI kUri = um.find() ? resolvePlaybackUri(base, um.group(1)) : null;
                if (kUri == null) throw new IOException("Invalid HLS key URI");
                activeKeyUri = kUri;
                Matcher ivm = KEY_IV.matcher(keyAttrs);
                activeKeyIv = ivm.find() ? parseHexIv(ivm.group(1)) : null;
                continue;
            }
            if (s.startsWith("#EXT-X-MAP:")) {
                if (!playbackMode) throw new IOException("Unsupported HLS timeline");
                String mapAttrs = s.substring(11);
                Matcher um = KEY_URI.matcher(mapAttrs);
                URI mUri = um.find() ? resolvePlaybackUri(base, um.group(1)) : null;
                if (mUri == null) throw new IOException("Invalid HLS map URI");
                activeMapUri = mUri;
                Matcher bm = MAP_BYTERANGE.matcher(mapAttrs);
                if (bm.find()) {
                    try {
                        activeMapLength = Long.parseLong(bm.group(1));
                        activeMapOffset = bm.group(2) != null ? Long.parseLong(bm.group(2)) : 0L;
                    } catch (NumberFormatException ignored) {
                        activeMapOffset = -1L;
                        activeMapLength = -1L;
                    }
                } else {
                    activeMapOffset = -1L;
                    activeMapLength = -1L;
                }
                continue;
            }
            if (s.startsWith("#EXT-X-BYTERANGE:")) {
                if (!playbackMode) throw new IOException("Unsupported HLS timeline");
                String br = s.substring(17).trim();
                int at = br.indexOf('@');
                try {
                    if (at >= 0) {
                        pendingRangeLength = Long.parseLong(br.substring(0, at).trim());
                        pendingRangeOffset = Long.parseLong(br.substring(at + 1).trim());
                    } else {
                        pendingRangeLength = Long.parseLong(br);
                        pendingRangeOffset = -1L;
                    }
                } catch (NumberFormatException invalid) {
                    throw new IOException("Invalid HLS byte range");
                }
                continue;
            }
            if (s.startsWith("#EXT-X-SESSION-KEY")
                    || s.startsWith("#EXT-X-BYTERANGE")
                    || s.startsWith("#EXT-X-MAP")
                    || s.startsWith("#EXT-X-I-FRAMES-ONLY")
                    || s.startsWith("#EXT-X-SKIP")
                    || s.startsWith("#EXT-X-PART:"))
                throw new IOException("Unsupported HLS timeline");
            if ("#EXT-X-ENDLIST".equals(s)) {
                ended = true;
                continue;
            }
            if ("#EXT-X-GAP".equals(s)) {
                gap = true;
                continue;
            }
            if (s.startsWith("#EXT-X-STREAM-INF:")) {
                if (attrs != null || !list.segments.isEmpty())
                    throw new IOException("Invalid HLS variant");
                attrs = s.substring(18);
                master = true;
                continue;
            }
            if (s.startsWith("#EXTINF:")) {
                if (master || ended || durationUs != -1)
                    throw new IOException("Invalid HLS duration");
                int comma = s.indexOf(',');
                try {
                    double sec = Double.parseDouble(s.substring(8, comma < 0 ? s.length() : comma));
                    if (!(sec > 0 && sec <= Integer.MAX_VALUE / 1000d))
                        throw new NumberFormatException();
                    durationUs = Math.round(sec * 1_000_000d);
                } catch (NumberFormatException invalid) {
                    throw new IOException("Invalid HLS duration");
                }
                continue;
            }
            if (s.startsWith("#")) continue;
            URI uri;
            try {
                uri =
                        playbackMode
                                ? resolvePlaybackUri(base, s)
                                : TvSeekStoryboard.resolve(base, s);
            } catch (IllegalArgumentException invalid) {
                uri = null;
            }
            if (uri != null && uri.getFragment() != null) uri = null;
            if (attrs != null) {
                if (uri != null) list.considerVariant(attrs, uri);
                attrs = null;
                continue;
            }
            if (ended || durationUs < 1000 || list.segments.size() >= 8192)
                throw new IOException("Invalid HLS segments");
            int start = (int) ((timeUs + 500) / 1000);
            timeUs += durationUs;
            if (timeUs > (long) Integer.MAX_VALUE * 1000)
                throw new IOException("Long HLS playlist");
            long segSeq = mediaSeq + list.segments.size();
            long segRangeOffset = -1L;
            long segRangeLength = -1L;
            if (pendingRangeLength > 0L) {
                segRangeLength = pendingRangeLength;
                if (pendingRangeOffset >= 0L) {
                    segRangeOffset = pendingRangeOffset;
                } else if (uri != null && uri.equals(lastRangeUri)) {
                    segRangeOffset = lastRangeEnd;
                } else {
                    segRangeOffset = 0L;
                }
                lastRangeUri = uri;
                lastRangeEnd = segRangeOffset + segRangeLength;
                pendingRangeLength = -1L;
                pendingRangeOffset = -1L;
            }
            // Keep gaps in the time map. Unsafe or excessively long segments never become a
            // preview.
            list.segments.add(
                    new Segment(
                            start,
                            (int) ((timeUs + 500) / 1000),
                            gap || (!playbackMode && durationUs > 30_000_000) ? null : uri,
                            activeKeyUri,
                            activeKeyIv,
                            segSeq,
                            activeMapUri,
                            activeMapOffset,
                            activeMapLength,
                            segRangeOffset,
                            segRangeLength));
            durationUs = -1;
            gap = false;
        }
        if (durationUs >= 0
                || attrs != null
                || (master ? list.variant == null : !ended || list.segments.isEmpty()))
            throw new IOException("Incomplete or live HLS playlist");
        return list;
    }

    private void considerVariant(String attrs, URI u) {
        Matcher rate = BANDWIDTH.matcher(attrs);
        if (!rate.find()) return;
        long bandwidth;
        try {
            bandwidth = Long.parseLong(rate.group(1));
        } catch (NumberFormatException invalid) {
            return;
        }
        Matcher codecs = CODECS.matcher(attrs);
        boolean hasCodecs = codecs.find();
        String video = hasCodecs ? codecs.group(1).toLowerCase(Locale.ROOT) : "";
        boolean hasVideo =
                attrs.contains("RESOLUTION=")
                        || video.contains("avc")
                        || video.contains("hvc")
                        || video.contains("hev")
                        || video.contains("av01")
                        || video.contains("vp09")
                        || video.contains("mp4v")
                        || video.contains("dvh");
        if (bandwidth <= 0 || hasCodecs && !hasVideo || !hasVideo && variantHasVideo) return;
        if (variant == null || hasVideo && !variantHasVideo || bandwidth < variantRate) {
            variant = u;
            variantRate = bandwidth;
            variantHasVideo = hasVideo;
        }
    }

    Segment at(long ms) {
        int lo = 0, hi = segments.size() - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            Segment s = segments.get(mid);
            if (ms < s.start) hi = mid - 1;
            else if (ms >= s.end) lo = mid + 1;
            else return s.uri == null ? null : s;
        }
        return null;
    }

    boolean matchesPlaybackDuration(int playerMs) {
        int end = segments.get(segments.size() - 1).end;
        if (playerMs <= 0 || end <= 0) return false;
        if (playbackMode) {
            long diff = Math.abs((long) end - playerMs);
            return diff <= Math.max(15_000L, Math.min(180_000L, end / 6));
        }
        // A proxy may have removed ad periods from the playing timeline. Never show an unaligned
        // shot.
        return Math.abs((long) end - playerMs) <= Math.max(1500, Math.min(3000, end / 1000));
    }
}
