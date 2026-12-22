package com.cloud.movie;

import android.graphics.Bitmap;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.text.Cue;
import androidx.media3.common.util.Consumer;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.text.SubtitleDecoderFactory;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SimpleSubtitleDecoder;
import androidx.media3.extractor.text.Subtitle;
import androidx.media3.extractor.text.SubtitleDecoder;
import androidx.media3.extractor.text.SubtitleParser;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * Full-spec Blu-ray HDMV PGS ({@code application/pgs}) subtitle parser for Media3.
 *
 * <p>Stock Media3 {@code PgsParser} keeps only a single {@code CueBuilder} buffer, reads only the
 * first {@code composition_object}'s {@code (x, y)} in {@code PCS (0x16)}, overwrites bitmap data
 * when multiple {@code ODS (0x15)} objects appear in one Display Set, and discards all objects and
 * palettes after every {@code END (0x80)}. On Blu-ray tracks with simultaneous top lyrics and
 * bottom dialogue, that causes lyrics to either wipe out dialogue (missing epoch cache on {@code
 * composition_state == 0x00}) or teleport to the dialogue's bottom coordinates.
 *
 * <p>This parser maintains per-epoch {@code PDS} palettes, {@code ODS} objects (including
 * multi-fragment reassembly), {@code WDS} windows, and all {@code PCS} composition objects (with
 * optional cropping), emitting every active subtitle object simultaneously at its exact coordinates.
 */
public final class MultiObjectPgsParser implements SubtitleParser {
    public static final int CUE_REPLACEMENT_BEHAVIOR = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE;

    static final int SEGMENT_PDS = 0x14;
    static final int SEGMENT_ODS = 0x15;
    static final int SEGMENT_PCS = 0x16;
    static final int SEGMENT_WDS = 0x17;
    static final int SEGMENT_END = 0x80;

    static final int COMPOSITION_STATE_NORMAL = 0x00;
    static final int COMPOSITION_STATE_ACQUISITION_POINT = 0x40;
    static final int COMPOSITION_STATE_EPOCH_START = 0x80;

    private static final int INFLATE_HEADER = 0x78;
    private static final int MAX_CACHED_OBJECTS = 128;
    private static final int MAX_CACHED_PALETTES = 32;
    private static final long MAX_BITMAP_PIXELS = 3840L * 2160L;

    /** Pure-JVM decoded PGS subtitle object for unit testing without Android Bitmap stubs. */
    static final class DecodedCue {
        final int objectId;
        final int x;
        final int y;
        final int width;
        final int height;
        final int planeWidth;
        final int planeHeight;
        final int[] pixels;

        DecodedCue(
                int objectId,
                int x,
                int y,
                int width,
                int height,
                int planeWidth,
                int planeHeight,
                int[] pixels) {
            this.objectId = objectId;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.planeWidth = planeWidth;
            this.planeHeight = planeHeight;
            this.pixels = pixels;
        }
    }

    /** Pure-JVM decoded PGS display set emitted at an {@code END (0x80)} segment. */
    static final class DecodedDisplaySet {
        final long ptsUs;
        final List<DecodedCue> cues;

        DecodedDisplaySet(long ptsUs, List<DecodedCue> cues) {
            this.ptsUs = ptsUs;
            this.cues = cues;
        }
    }

    private static final class CompositionObject {
        final int objectId;
        final int windowId;
        final boolean cropped;
        final int x;
        final int y;
        final int cropX;
        final int cropY;
        final int cropWidth;
        final int cropHeight;

        CompositionObject(
                int objectId,
                int windowId,
                boolean cropped,
                int x,
                int y,
                int cropX,
                int cropY,
                int cropWidth,
                int cropHeight) {
            this.objectId = objectId;
            this.windowId = windowId;
            this.cropped = cropped;
            this.x = x;
            this.y = y;
            this.cropX = cropX;
            this.cropY = cropY;
            this.cropWidth = cropWidth;
            this.cropHeight = cropHeight;
        }
    }

    private static final class PgsObject {
        int width;
        int height;
        byte[] rleData;
        int rleExpected;
        int rleWritten;
        boolean complete;
    }

    private static final class WindowDef {
        final int x;
        final int y;
        final int width;
        final int height;

        WindowDef(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }
    }

    private final ParsableByteArray buffer = new ParsableByteArray();
    private final Map<Integer, int[]> palettes = new LinkedHashMap<>();
    private final Map<Integer, PgsObject> objects = new LinkedHashMap<>();
    private final Map<Integer, WindowDef> windows = new LinkedHashMap<>();

    private int planeWidth;
    private int planeHeight;
    private int activePaletteId;
    private boolean paletteUpdateOnly;
    private boolean hasPendingDisplaySet;
    private List<CompositionObject> activeCompositionObjects = Collections.emptyList();

    /** Creates a {@link SubtitleParser.Factory} that routes {@code application/pgs} here. */
    public static SubtitleParser.Factory createSubtitleParserFactory() {
        final DefaultSubtitleParserFactory delegate = new DefaultSubtitleParserFactory();
        return new SubtitleParser.Factory() {
            @Override
            public boolean supportsFormat(Format format) {
                if (format != null && MimeTypes.APPLICATION_PGS.equals(format.sampleMimeType)) {
                    return true;
                }
                return delegate.supportsFormat(format);
            }

            @Override
            public int getCueReplacementBehavior(Format format) {
                if (format != null && MimeTypes.APPLICATION_PGS.equals(format.sampleMimeType)) {
                    return CUE_REPLACEMENT_BEHAVIOR;
                }
                return delegate.getCueReplacementBehavior(format);
            }

            @Override
            public SubtitleParser create(Format format) {
                if (format != null && MimeTypes.APPLICATION_PGS.equals(format.sampleMimeType)) {
                    return new MultiObjectPgsParser();
                }
                return delegate.create(format);
            }
        };
    }

    /** Creates a {@link SubtitleDecoderFactory} that routes raw PGS tracks here as well. */
    public static SubtitleDecoderFactory createSubtitleDecoderFactory() {
        return new SubtitleDecoderFactory() {
            @Override
            public boolean supportsFormat(Format format) {
                if (format != null && MimeTypes.APPLICATION_PGS.equals(format.sampleMimeType)) {
                    return true;
                }
                return SubtitleDecoderFactory.DEFAULT.supportsFormat(format);
            }

            @Override
            public SubtitleDecoder createDecoder(Format format) {
                if (format != null && MimeTypes.APPLICATION_PGS.equals(format.sampleMimeType)) {
                    final MultiObjectPgsParser parser = new MultiObjectPgsParser();
                    return new SimpleSubtitleDecoder("MultiObjectPgsDecoder") {
                        @Override
                        protected Subtitle decode(byte[] data, int length, boolean reset) {
                            if (reset) {
                                parser.reset();
                            }
                            return parser.parseToLegacySubtitle(data, 0, length);
                        }
                    };
                }
                return SubtitleDecoderFactory.DEFAULT.createDecoder(format);
            }
        };
    }

    @Override
    public int getCueReplacementBehavior() {
        return CUE_REPLACEMENT_BEHAVIOR;
    }

    @Override
    public void reset() {
        palettes.clear();
        objects.clear();
        windows.clear();
        planeWidth = 0;
        planeHeight = 0;
        activePaletteId = 0;
        paletteUpdateOnly = false;
        hasPendingDisplaySet = false;
        activeCompositionObjects = Collections.emptyList();
    }

    @Override
    public void parse(
            byte[] data,
            int offset,
            int length,
            OutputOptions outputOptions,
            Consumer<CuesWithTiming> output) {
        List<DecodedDisplaySet> displaySets = parseToDecodedDisplaySets(data, offset, length);
        for (int i = 0; i < displaySets.size(); i++) {
            DecodedDisplaySet ds = displaySets.get(i);
            List<Cue> cues;
            if (ds.cues.isEmpty()) {
                cues = Collections.emptyList();
            } else {
                cues = new ArrayList<>(ds.cues.size());
                for (int j = 0; j < ds.cues.size(); j++) {
                    DecodedCue dc = ds.cues.get(j);
                    Bitmap bitmap =
                            Bitmap.createBitmap(
                                    dc.pixels, dc.width, dc.height, Bitmap.Config.ARGB_8888);
                    cues.add(
                            new Cue.Builder()
                                    .setBitmap(bitmap)
                                    .setPosition((float) dc.x / dc.planeWidth)
                                    .setPositionAnchor(Cue.ANCHOR_TYPE_START)
                                    .setLine((float) dc.y / dc.planeHeight, Cue.LINE_TYPE_FRACTION)
                                    .setLineAnchor(Cue.ANCHOR_TYPE_START)
                                    .setSize((float) dc.width / dc.planeWidth)
                                    .setBitmapHeight((float) dc.height / dc.planeHeight)
                                    .build());
                }
            }
            output.accept(new CuesWithTiming(cues, ds.ptsUs, C.TIME_UNSET));
        }
    }

    /**
     * Parses a raw (or zlib-compressed, or {@code .sup} PG-framed) PGS packet into decoded display
     * sets without invoking Android {@link Bitmap} APIs.
     */
    List<DecodedDisplaySet> parseToDecodedDisplaySets(byte[] data, int offset, int length) {
        if (data == null || length <= 0 || offset < 0 || offset + length > data.length) {
            return Collections.emptyList();
        }
        byte[] payload = maybeInflate(data, offset, length);
        int pos = (payload == data) ? offset : 0;
        int limit = (payload == data) ? (offset + length) : payload.length;
        buffer.reset(payload, limit);
        buffer.setPosition(pos);

        List<DecodedDisplaySet> out = new ArrayList<>();
        long currentPtsUs = C.TIME_UNSET;

        while (buffer.bytesLeft() >= 3) {
            // Optional 10-byte Blu-ray .sup file header: 'P', 'G', uint32 pts90k, uint32 dts90k
            if (isSupSegmentHeader(buffer)) {
                buffer.skipBytes(2);
                long pts90k = buffer.readUnsignedInt();
                buffer.skipBytes(4); // dts
                currentPtsUs = (pts90k * 1000L) / 90L;
            }
            if (buffer.bytesLeft() < 3) break;

            int sectionType = buffer.readUnsignedByte();
            int sectionLength = buffer.readUnsignedShort();
            int nextSectionPosition = buffer.getPosition() + sectionLength;
            if (nextSectionPosition > buffer.limit()) {
                buffer.setPosition(buffer.limit());
                break;
            }

            switch (sectionType) {
                case SEGMENT_PCS:
                    parsePcsSection(buffer, sectionLength);
                    break;
                case SEGMENT_WDS:
                    parseWdsSection(buffer, sectionLength);
                    break;
                case SEGMENT_PDS:
                    parsePdsSection(buffer, sectionLength);
                    break;
                case SEGMENT_ODS:
                    parseOdsSection(buffer, sectionLength);
                    break;
                case SEGMENT_END:
                    if (hasPendingDisplaySet) {
                        out.add(new DecodedDisplaySet(currentPtsUs, buildCurrentDecodedCues()));
                        hasPendingDisplaySet = false;
                        paletteUpdateOnly = false;
                    }
                    break;
                default:
                    break;
            }
            buffer.setPosition(nextSectionPosition);
        }
        return out;
    }

    private static boolean isSupSegmentHeader(ParsableByteArray buf) {
        if (buf.bytesLeft() < 13) return false;
        byte[] raw = buf.getData();
        int p = buf.getPosition();
        if (raw[p] != 'P' || raw[p + 1] != 'G') return false;
        int segType = raw[p + 10] & 0xFF;
        return segType == SEGMENT_PDS
                || segType == SEGMENT_ODS
                || segType == SEGMENT_PCS
                || segType == SEGMENT_WDS
                || segType == SEGMENT_END;
    }

    private byte[] maybeInflate(byte[] data, int offset, int length) {
        if (length <= 0 || (data[offset] & 0xFF) != INFLATE_HEADER) {
            return data;
        }
        Inflater inf = new Inflater();
        inf.setInput(data, offset, length);
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(length * 2, 256));
        byte[] chunk = new byte[1024];
        try {
            while (!inf.finished()) {
                int count = inf.inflate(chunk);
                if (count > 0) {
                    baos.write(chunk, 0, count);
                } else if (inf.needsDictionary() || inf.needsInput()) {
                    break;
                }
            }
            return baos.size() > 0 ? baos.toByteArray() : data;
        } catch (Exception ignored) {
            return data;
        } finally {
            inf.end();
        }
    }

    private void parsePcsSection(ParsableByteArray buf, int sectionLength) {
        if (sectionLength < 11) return;
        int startPos = buf.getPosition();
        int endPos = startPos + sectionLength;

        int width = buf.readUnsignedShort();
        int height = buf.readUnsignedShort();
        buf.skipBytes(1); // frame_rate
        buf.skipBytes(2); // composition_number
        int compositionState = buf.readUnsignedByte();
        boolean palUpdate = (buf.readUnsignedByte() & 0x80) != 0;
        int paletteId = buf.readUnsignedByte();
        int numObjects = buf.readUnsignedByte();

        if (compositionState == COMPOSITION_STATE_EPOCH_START) {
            palettes.clear();
            objects.clear();
            windows.clear();
            activeCompositionObjects = Collections.emptyList();
        }

        if (width > 0 && height > 0) {
            planeWidth = width;
            planeHeight = height;
        }
        activePaletteId = paletteId;
        paletteUpdateOnly = palUpdate;
        hasPendingDisplaySet = true;

        if (numObjects == 0) {
            if (!palUpdate) {
                activeCompositionObjects = Collections.emptyList();
            }
            return;
        }

        List<CompositionObject> parsed = new ArrayList<>(numObjects);
        for (int i = 0; i < numObjects; i++) {
            if (buf.getPosition() + 8 > endPos) break;
            int objectId = buf.readUnsignedShort();
            int windowId = buf.readUnsignedByte();
            int croppedFlag = buf.readUnsignedByte();
            int x = buf.readUnsignedShort();
            int y = buf.readUnsignedShort();
            boolean cropped = (croppedFlag & 0x40) != 0;
            int cropX = 0;
            int cropY = 0;
            int cropW = 0;
            int cropH = 0;
            if (cropped) {
                if (buf.getPosition() + 8 > endPos) break;
                cropX = buf.readUnsignedShort();
                cropY = buf.readUnsignedShort();
                cropW = buf.readUnsignedShort();
                cropH = buf.readUnsignedShort();
            }
            parsed.add(
                    new CompositionObject(
                            objectId, windowId, cropped, x, y, cropX, cropY, cropW, cropH));
        }
        activeCompositionObjects = parsed;
    }

    private void parseWdsSection(ParsableByteArray buf, int sectionLength) {
        if (sectionLength < 1) return;
        int endPos = buf.getPosition() + sectionLength;
        int numWindows = buf.readUnsignedByte();
        for (int i = 0; i < numWindows; i++) {
            if (buf.getPosition() + 9 > endPos) break;
            int windowId = buf.readUnsignedByte();
            int x = buf.readUnsignedShort();
            int y = buf.readUnsignedShort();
            int w = buf.readUnsignedShort();
            int h = buf.readUnsignedShort();
            windows.put(windowId, new WindowDef(x, y, w, h));
        }
    }

    private void parsePdsSection(ParsableByteArray buf, int sectionLength) {
        if (sectionLength < 2 || (sectionLength - 2) % 5 != 0) return;
        int paletteId = buf.readUnsignedByte();
        buf.skipBytes(1); // palette_version_number

        int[] clut = palettes.get(paletteId);
        if (clut == null) {
            clut = new int[256];
            if (palettes.size() >= MAX_CACHED_PALETTES) {
                Iterator<Integer> it = palettes.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            palettes.put(paletteId, clut);
        }

        int entryCount = (sectionLength - 2) / 5;
        for (int i = 0; i < entryCount; i++) {
            int index = buf.readUnsignedByte();
            int y = buf.readUnsignedByte();
            int cr = buf.readUnsignedByte();
            int cb = buf.readUnsignedByte();
            int a = buf.readUnsignedByte();
            int r = (int) (y + (1.402 * (cr - 128)));
            int g = (int) (y - (0.34414 * (cb - 128)) - (0.71414 * (cr - 128)));
            int b = (int) (y + (1.772 * (cb - 128)));
            clut[index] =
                    (a << 24)
                            | (Util.constrainValue(r, 0, 255) << 16)
                            | (Util.constrainValue(g, 0, 255) << 8)
                            | Util.constrainValue(b, 0, 255);
        }
    }

    private void parseOdsSection(ParsableByteArray buf, int sectionLength) {
        if (sectionLength < 4) return;
        int objectId = buf.readUnsignedShort();
        buf.skipBytes(1); // object_version_number
        int sequenceFlag = buf.readUnsignedByte();
        boolean firstInSequence = (sequenceFlag & 0x80) != 0;
        boolean lastInSequence = (sequenceFlag & 0x40) != 0;
        int remaining = sectionLength - 4;

        PgsObject obj;
        if (firstInSequence) {
            if (remaining < 7) return;
            int dataLength = buf.readUnsignedInt24();
            if (dataLength < 4) return;
            int width = buf.readUnsignedShort();
            int height = buf.readUnsignedShort();
            remaining -= 7;
            if (width <= 0 || height <= 0 || (long) width * height > MAX_BITMAP_PIXELS) {
                return;
            }
            int expectedRle = dataLength - 4;
            obj = new PgsObject();
            obj.width = width;
            obj.height = height;
            obj.rleExpected = expectedRle;
            obj.rleData = new byte[Math.max(expectedRle, remaining)];
            obj.rleWritten = 0;
            obj.complete = lastInSequence;
            // Refresh insertion order and cap cache size.
            objects.remove(objectId);
            if (objects.size() >= MAX_CACHED_OBJECTS) {
                Iterator<Integer> it = objects.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            objects.put(objectId, obj);
        } else {
            obj = objects.get(objectId);
            if (obj == null) return;
            if (lastInSequence) {
                obj.complete = true;
            }
        }

        if (remaining > 0) {
            int needed = obj.rleWritten + remaining;
            if (needed > obj.rleData.length) {
                // Guard against misreported object_data_length without OOM.
                int maxCap = Math.min(Math.max(needed, obj.rleData.length * 2), 8 * 1024 * 1024);
                if (needed > maxCap) {
                    remaining = Math.max(0, maxCap - obj.rleWritten);
                }
                if (remaining > 0 && obj.rleWritten + remaining > obj.rleData.length) {
                    obj.rleData = Arrays.copyOf(obj.rleData, obj.rleWritten + remaining);
                }
            }
            if (remaining > 0) {
                buf.readBytes(obj.rleData, obj.rleWritten, remaining);
                obj.rleWritten += remaining;
            }
        }
        if (obj.rleExpected > 0 && obj.rleWritten >= obj.rleExpected) {
            obj.complete = true;
        }
    }

    private List<DecodedCue> buildCurrentDecodedCues() {
        if (planeWidth <= 0 || planeHeight <= 0 || activeCompositionObjects.isEmpty()) {
            return Collections.emptyList();
        }
        int[] palette = palettes.get(activePaletteId);
        if (palette == null) {
            return Collections.emptyList();
        }

        List<DecodedCue> result = new ArrayList<>(activeCompositionObjects.size());
        for (int i = 0; i < activeCompositionObjects.size(); i++) {
            CompositionObject comp = activeCompositionObjects.get(i);
            PgsObject obj = objects.get(comp.objectId);
            if (obj == null
                    || !obj.complete
                    || obj.width <= 0
                    || obj.height <= 0
                    || obj.rleWritten <= 0) {
                continue;
            }
            int rleLen =
                    obj.rleExpected > 0
                            ? Math.min(obj.rleWritten, obj.rleExpected)
                            : obj.rleWritten;
            int[] fullPixels = decodeRle(obj.rleData, rleLen, obj.width, obj.height, palette);
            int outW = obj.width;
            int outH = obj.height;
            int[] outPixels = fullPixels;

            if (comp.cropped) {
                int sx = Util.constrainValue(comp.cropX, 0, obj.width);
                int sy = Util.constrainValue(comp.cropY, 0, obj.height);
                int cw = Util.constrainValue(comp.cropWidth, 0, obj.width - sx);
                int ch = Util.constrainValue(comp.cropHeight, 0, obj.height - sy);
                if (cw <= 0 || ch <= 0) continue;
                int[] croppedPixels = new int[cw * ch];
                for (int row = 0; row < ch; row++) {
                    System.arraycopy(
                            fullPixels, (sy + row) * obj.width + sx, croppedPixels, row * cw, cw);
                }
                outW = cw;
                outH = ch;
                outPixels = croppedPixels;
            }

            // Respect optional WDS clipping only when window is validly defined and actually clips.
            WindowDef win = windows.get(comp.windowId);
            int outX = comp.x;
            int outY = comp.y;
            if (win != null && win.width > 0 && win.height > 0) {
                int clipLeft = Math.max(outX, win.x);
                int clipTop = Math.max(outY, win.y);
                int clipRight = Math.min(outX + outW, win.x + win.width);
                int clipBottom = Math.min(outY + outH, win.y + win.height);
                if (clipRight <= clipLeft || clipBottom <= clipTop) {
                    // Some non-standard muxers write dummy WDS bounds outside comp rect; keep raw
                    // object rather than dropping valid subtitles.
                } else if (clipLeft > outX
                        || clipTop > outY
                        || clipRight < outX + outW
                        || clipBottom < outY + outH) {
                    int cw = clipRight - clipLeft;
                    int ch = clipBottom - clipTop;
                    int sx = clipLeft - outX;
                    int sy = clipTop - outY;
                    int[] clipped = new int[cw * ch];
                    for (int row = 0; row < ch; row++) {
                        System.arraycopy(
                                outPixels, (sy + row) * outW + sx, clipped, row * cw, cw);
                    }
                    outX = clipLeft;
                    outY = clipTop;
                    outW = cw;
                    outH = ch;
                    outPixels = clipped;
                }
            }

            result.add(
                    new DecodedCue(
                            comp.objectId,
                            outX,
                            outY,
                            outW,
                            outH,
                            planeWidth,
                            planeHeight,
                            outPixels));
        }
        return result;
    }

    static int[] decodeRle(byte[] rle, int rleLength, int width, int height, int[] palette) {
        int[] pixels = new int[width * height];
        int x = 0;
        int y = 0;
        int pos = 0;
        while (pos < rleLength && y < height) {
            int b = rle[pos++] & 0xFF;
            if (b != 0) {
                if (x >= width) {
                    x = 0;
                    y++;
                    if (y >= height) break;
                }
                pixels[y * width + x] = palette[b];
                x++;
            } else {
                if (pos >= rleLength) break;
                int flag = rle[pos++] & 0xFF;
                if (flag == 0) {
                    // Explicit end of scanline.
                    x = 0;
                    y++;
                } else {
                    int runLength;
                    if ((flag & 0x40) == 0) {
                        runLength = flag & 0x3F;
                    } else {
                        if (pos >= rleLength) break;
                        runLength = ((flag & 0x3F) << 8) | (rle[pos++] & 0xFF);
                    }
                    int color;
                    if ((flag & 0x80) == 0) {
                        color = palette[0];
                    } else {
                        if (pos >= rleLength) break;
                        color = palette[rle[pos++] & 0xFF];
                    }
                    if (runLength <= 0) continue;
                    if (x >= width) {
                        x = 0;
                        y++;
                    }
                    int remaining = runLength;
                    while (remaining > 0 && y < height) {
                        int canWrite = Math.min(remaining, width - x);
                        if (color != 0) {
                            int rowOffset = y * width + x;
                            Arrays.fill(pixels, rowOffset, rowOffset + canWrite, color);
                        }
                        x += canWrite;
                        remaining -= canWrite;
                        if (remaining > 0) {
                            x = 0;
                            y++;
                        }
                    }
                }
            }
        }
        return pixels;
    }
}
