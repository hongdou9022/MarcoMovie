package com.pilipala.marcomovie;

import android.util.SparseArray;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.extractor.DiscardingTrackOutput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.ts.Ac3Reader;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.DtsReader;
import androidx.media3.extractor.ts.ElementaryStreamReader;
import androidx.media3.extractor.ts.PesReader;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.TsPayloadReader;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Media3 {@link Extractor} adapter for 192-byte BDAV / Blu-ray {@code .m2ts} streams (4-byte {@code
 * TP_extra_header} + 188-byte MPEG-TS packet).
 *
 * <p>In addition to stripping the 4-byte BDAV header and translating packet-aligned seek
 * coordinates, this adapter replaces Media3's broadcast-only {@link DefaultTsPayloadReaderFactory}
 * with a Blu-ray HDMV-aware factory supporting:
 *
 * <ul>
 *   <li>{@code 0x80} HDMV LPCM audio (16/20/24-bit BE 1..8ch -> 16-bit LE {@link
 *       MimeTypes#AUDIO_RAW} with Blu-ray 5.1/7.1 channel remap, instead of Media3's broadcast
 *       fallback to MPEG-2 video)
 *   <li>{@code 0x83} Dolby TrueHD + interleaved AC-3 core (decoded via bundled FFmpeg TrueHD when
 *       available, with clean AC-3 core fallback)
 *   <li>{@code 0x84} Blu-ray E-AC-3 (DD+)
 *   <li>{@code 0x85} / {@code 0x86} DTS-HD HRA / DTS-HD MA (instead of being dropped or treated as
 *       SCTE-35 splice info)
 *   <li>{@code 0x90} HDMV PGS bitmap subtitles (assembled into complete display sets ending with
 *       {@code 0x80} and fed into Media3's {@code PgsParser})
 *   <li>{@code 0xEA} VC-1 video (explicitly declared as {@link MimeTypes#VIDEO_VC1} so Media3
 *       triggers unsupported-video fallback cleanly instead of stalling with zero video tracks)
 *   <li>BD-ROM UHD Dolby Vision Enhancement Layer PID {@code 0x1015} suppression when primary video
 *       is present, plus {@code .mpls} {@code STN_table} ISO-639-2 language enrichment.
 * </ul>
 */
final class BdavM2tsExtractor implements Extractor {
    static final int M2TS_PACKET_SIZE = 192;
    static final int TS_PACKET_SIZE = 188;
    static final int BDAV_HEADER_SIZE = 4;
    static final int TS_SYNC_BYTE = 0x47;
    private static final int SNIFF_PACKETS = 5;
    private static final int BATCH_PACKETS = 64;

    static final int STREAM_TYPE_HDMV_LPCM = 0x80;
    static final int STREAM_TYPE_HDMV_AC3 = 0x81;
    static final int STREAM_TYPE_HDMV_DTS = 0x82;
    static final int STREAM_TYPE_HDMV_TRUEHD = 0x83;
    static final int STREAM_TYPE_HDMV_EAC3 = 0x84;
    static final int STREAM_TYPE_HDMV_DTS_HD_HRA = 0x85;
    static final int STREAM_TYPE_HDMV_DTS_HD_MA = 0x86;
    static final int STREAM_TYPE_HDMV_PGS = 0x90;
    static final int STREAM_TYPE_VC1 = 0xEA;

    private static final int BDROM_PRIMARY_VIDEO_PID = 0x1011;
    private static final int BDROM_DV_ENHANCEMENT_PID = 0x1015;

    private final Extractor delegate;
    private final Map<Integer, String> pidLanguages;
    private final BdavExtractorInput adaptedInput = new BdavExtractorInput();
    private final DolbyVisionDualLayerMerger dvMerger;

    BdavM2tsExtractor(SubtitleParser.Factory subtitleParsers) {
        this(subtitleParsers, Collections.<Integer, String>emptyMap());
    }

    BdavM2tsExtractor(SubtitleParser.Factory subtitleParsers, Map<Integer, String> pidLanguages) {
        this(subtitleParsers, pidLanguages, new DolbyVisionDualLayerMerger());
    }

    private BdavM2tsExtractor(
            SubtitleParser.Factory subtitleParsers,
            Map<Integer, String> pidLanguages,
            DolbyVisionDualLayerMerger merger) {
        this(createTsDelegate(subtitleParsers, merger), pidLanguages, merger);
    }

    BdavM2tsExtractor(Extractor delegate) {
        this(delegate, Collections.<Integer, String>emptyMap());
    }

    BdavM2tsExtractor(Extractor delegate, Map<Integer, String> pidLanguages) {
        this(delegate, pidLanguages, new DolbyVisionDualLayerMerger());
    }

    private BdavM2tsExtractor(
            Extractor delegate,
            Map<Integer, String> pidLanguages,
            DolbyVisionDualLayerMerger merger) {
        this.delegate = delegate;
        this.pidLanguages =
                pidLanguages == null || pidLanguages.isEmpty()
                        ? Collections.<Integer, String>emptyMap()
                        : Collections.unmodifiableMap(new LinkedHashMap<>(pidLanguages));
        this.dvMerger = merger;
    }

    private static TsExtractor createTsDelegate(
            SubtitleParser.Factory subtitleParsers, DolbyVisionDualLayerMerger dvMerger) {
        int tsFlags =
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                        | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
                        | DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS
                        | DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM;
        SubtitleParser.Factory parserFactory =
                subtitleParsers != null ? subtitleParsers : SubtitleParser.Factory.UNSUPPORTED;
        return new TsExtractor(
                TsExtractor.MODE_MULTI_PMT,
                0,
                parserFactory,
                new TimestampAdjuster(0),
                new BlurayTsPayloadReaderFactory(tsFlags, null, dvMerger),
                3600 * TS_PACKET_SIZE);
    }

    static long physicalToLogical(long pos192) {
        if (pos192 <= 0L) return 0L;
        long pkt = pos192 / M2TS_PACKET_SIZE;
        long rem = pos192 % M2TS_PACKET_SIZE;
        return pkt * TS_PACKET_SIZE + Math.max(0L, rem - BDAV_HEADER_SIZE);
    }

    static long logicalToPhysicalAligned(long pos188) {
        if (pos188 <= 0L) return 0L;
        return (pos188 / TS_PACKET_SIZE) * M2TS_PACKET_SIZE;
    }

    static long physicalLengthToLogical(long len192) {
        if (len192 < 0L) return C.LENGTH_UNSET;
        return (len192 / M2TS_PACKET_SIZE) * TS_PACKET_SIZE;
    }

    @Override
    public boolean sniff(ExtractorInput input) throws IOException {
        byte[] probe = new byte[SNIFF_PACKETS * M2TS_PACKET_SIZE + BDAV_HEADER_SIZE];
        if (!input.peekFully(probe, 0, probe.length, true)) {
            return false;
        }
        // Reject standard 188-byte MPEG-TS so stock TsExtractor handles it directly.
        if ((probe[0] & 0xFF) == TS_SYNC_BYTE
                && (probe[TS_PACKET_SIZE] & 0xFF) == TS_SYNC_BYTE
                && (probe[TS_PACKET_SIZE * 2] & 0xFF) == TS_SYNC_BYTE
                && (probe[TS_PACKET_SIZE * 3] & 0xFF) == TS_SYNC_BYTE) {
            return false;
        }
        for (int i = 0; i < SNIFF_PACKETS; i++) {
            int syncIdx = i * M2TS_PACKET_SIZE + BDAV_HEADER_SIZE;
            if ((probe[syncIdx] & 0xFF) != TS_SYNC_BYTE) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void init(ExtractorOutput output) {
        delegate.init(new BdavExtractorOutput(output, pidLanguages, dvMerger));
    }

    @Override
    public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
        adaptedInput.bind(input);
        int result = delegate.read(adaptedInput, seekPosition);
        if (result == RESULT_END_OF_INPUT) {
            dvMerger.flushAllPending();
        } else if (result == RESULT_SEEK && seekPosition != null) {
            seekPosition.position = logicalToPhysicalAligned(seekPosition.position);
            adaptedInput.invalidate();
            dvMerger.resetOnSeek();
        }
        return result;
    }

    @Override
    public void seek(long position, long timeUs) {
        adaptedInput.invalidate();
        dvMerger.resetOnSeek();
        delegate.seek(physicalToLogical(position), timeUs);
    }

    @Override
    public void release() {
        adaptedInput.invalidate();
        dvMerger.resetOnSeek();
        delegate.release();
    }

    /**
     * Blu-ray HDMV-aware {@link TsPayloadReader.Factory} delegating standard MPEG-TS stream types
     * to {@link DefaultTsPayloadReaderFactory} while adding HDMV LPCM, Dolby TrueHD, Blu-ray
     * E-AC-3, DTS-HD HRA/MA, HDMV PGS subtitles, and VC-1 declaration.
     */
    static final class BlurayTsPayloadReaderFactory implements TsPayloadReader.Factory {
        private final DefaultTsPayloadReaderFactory fallback;
        private final Boolean forceTrueHdMode;
        private final DolbyVisionDualLayerMerger dvMerger;

        BlurayTsPayloadReaderFactory(int flags) {
            this(flags, null, null);
        }

        BlurayTsPayloadReaderFactory(int flags, Boolean forceTrueHdMode) {
            this(flags, forceTrueHdMode, null);
        }

        BlurayTsPayloadReaderFactory(
                int flags, Boolean forceTrueHdMode, DolbyVisionDualLayerMerger dvMerger) {
            this.fallback = new DefaultTsPayloadReaderFactory(flags);
            this.forceTrueHdMode = forceTrueHdMode;
            this.dvMerger = dvMerger;
        }

        @Override
        public SparseArray<TsPayloadReader> createInitialPayloadReaders() {
            return fallback.createInitialPayloadReaders();
        }

        @Override
        public TsPayloadReader createPayloadReader(int streamType, TsPayloadReader.EsInfo esInfo) {
            String lang = esInfo != null ? esInfo.language : null;
            int roleFlags = esInfo != null ? esInfo.getRoleFlags() : 0;
            switch (streamType) {
                case TsExtractor.TS_STREAM_TYPE_H265:
                    TsPayloadReader baseH265 = fallback.createPayloadReader(streamType, esInfo);
                    return (dvMerger != null && baseH265 != null)
                            ? new DolbyVisionRoutingH265PayloadReader(baseH265, dvMerger)
                            : baseH265;
                case STREAM_TYPE_HDMV_LPCM:
                    return new PesReader(new HdmvLpcmReader(lang, roleFlags));
                case STREAM_TYPE_HDMV_TRUEHD:
                    return new PesReader(new BlurayTrueHdReader(lang, roleFlags, forceTrueHdMode));
                case STREAM_TYPE_HDMV_EAC3:
                    return new PesReader(new Ac3Reader(lang, roleFlags, MimeTypes.VIDEO_MP2T));
                case STREAM_TYPE_HDMV_DTS_HD_HRA:
                case STREAM_TYPE_HDMV_DTS_HD_MA:
                    return new PesReader(
                            new DtsReader(lang, roleFlags, 4096, MimeTypes.VIDEO_MP2T));
                case STREAM_TYPE_HDMV_PGS:
                    return new PesReader(new HdmvPgsSubtitleReader(lang));
                case STREAM_TYPE_VC1:
                    return new PesReader(new UnsupportedVideoDeclaringReader(MimeTypes.VIDEO_VC1));
                default:
                    return fallback.createPayloadReader(streamType, esInfo);
            }
        }
    }

    /**
     * Parses Blu-ray HDMV LPCM PES packets (stream_type {@code 0x80}, 4-byte BDAV LPCM header +
     * 16/20/24-bit big-endian PCM with BD channel ordering) into 16-bit little-endian {@link
     * MimeTypes#AUDIO_RAW} universally playable by Android {@code AudioTrack}.
     */
    static final class HdmvLpcmReader implements ElementaryStreamReader {
        private static final int MAX_PES_BUFFER_BYTES = 256 * 1024;
        private static final int[] MAP_5_1 = new int[] {0, 1, 2, 5, 3, 4};
        private static final int[] MAP_7_0 = new int[] {0, 1, 2, 3, 6, 4, 5};
        private static final int[] MAP_7_1 = new int[] {0, 1, 2, 7, 4, 5, 3, 6};

        private final String language;
        private final int roleFlags;
        private String formatId;
        private TrackOutput output;
        private final ByteArrayOutputStream pesBuf = new ByteArrayOutputStream(8192);
        private final ParsableByteArray scratchOut = new ParsableByteArray();
        private long currentTimeUs = C.TIME_UNSET;
        private int lastSampleRate = -1;
        private int lastChannelCount = -1;

        HdmvLpcmReader(String language, int roleFlags) {
            this.language = language;
            this.roleFlags = roleFlags;
        }

        @Override
        public void seek() {
            pesBuf.reset();
            currentTimeUs = C.TIME_UNSET;
        }

        @Override
        public void createTracks(
                ExtractorOutput extractorOutput, TsPayloadReader.TrackIdGenerator idGenerator) {
            idGenerator.generateNewId();
            formatId = idGenerator.getFormatId();
            output = extractorOutput.track(idGenerator.getTrackId(), C.TRACK_TYPE_AUDIO);
        }

        @Override
        public void packetStarted(long pesTimeUs, int flags) {
            if (pesBuf.size() > 0) {
                flushPacket();
            }
            pesBuf.reset();
            if (pesTimeUs != C.TIME_UNSET) {
                currentTimeUs = pesTimeUs;
            }
        }

        @Override
        public void consume(ParsableByteArray data) {
            if (data == null || output == null) return;
            int left = data.bytesLeft();
            if (left <= 0) return;
            if (pesBuf.size() + left > MAX_PES_BUFFER_BYTES) {
                pesBuf.reset();
                data.skipBytes(left);
                return;
            }
            pesBuf.write(data.getData(), data.getPosition(), left);
            data.skipBytes(left);
        }

        @Override
        public void packetFinished(boolean isEndOfInput) {
            flushPacket();
        }

        private void flushPacket() {
            if (output == null || pesBuf.size() < 4) {
                pesBuf.reset();
                return;
            }
            byte[] raw = pesBuf.toByteArray();
            pesBuf.reset();
            int payloadLen = ((raw[0] & 0xFF) << 8) | (raw[1] & 0xFF);
            int channelAssign = (raw[2] >>> 4) & 0x0F;
            int freqCode = raw[2] & 0x0F;
            int bitsCode = (raw[3] >>> 6) & 0x03;

            int sampleRate;
            if (freqCode == 1) sampleRate = 48000;
            else if (freqCode == 4) sampleRate = 96000;
            else if (freqCode == 5) sampleRate = 192000;
            else return;

            int bytesPerSample;
            if (bitsCode == 1) bytesPerSample = 2; // 16-bit BE
            else if (bitsCode == 2 || bitsCode == 3) bytesPerSample = 3; // 20-bit/24-bit BE
            else return;

            int outChannels;
            int storedChannels;
            int[] map = null;
            switch (channelAssign) {
                case 1:
                    outChannels = 1;
                    storedChannels = 2;
                    break;
                case 3:
                    outChannels = 2;
                    storedChannels = 2;
                    break;
                case 4:
                case 5:
                    outChannels = 3;
                    storedChannels = 4;
                    break;
                case 6:
                case 7:
                    outChannels = 4;
                    storedChannels = 4;
                    break;
                case 8:
                    outChannels = 5;
                    storedChannels = 6;
                    break;
                case 9:
                    outChannels = 6;
                    storedChannels = 6;
                    map = MAP_5_1;
                    break;
                case 10:
                    outChannels = 7;
                    storedChannels = 8;
                    map = MAP_7_0;
                    break;
                case 11:
                    outChannels = 8;
                    storedChannels = 8;
                    map = MAP_7_1;
                    break;
                default:
                    return;
            }

            if (sampleRate != lastSampleRate || outChannels != lastChannelCount) {
                lastSampleRate = sampleRate;
                lastChannelCount = outChannels;
                Format fmt =
                        new Format.Builder()
                                .setId(formatId)
                                .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                                .setChannelCount(outChannels)
                                .setSampleRate(sampleRate)
                                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                                .setLanguage(language)
                                .setRoleFlags(roleFlags)
                                .build();
                output.format(fmt);
            }

            int available = raw.length - 4;
            int dataBytes = payloadLen > 0 && payloadLen <= available ? payloadLen : available;
            int inFrameBytes = storedChannels * bytesPerSample;
            int sampleFrames = dataBytes / inFrameBytes;
            if (sampleFrames <= 0) return;

            int outBytes = sampleFrames * outChannels * 2;
            byte[] pcm =
                    scratchOut.getData().length >= outBytes
                            ? scratchOut.getData()
                            : new byte[outBytes];
            int outPos = 0;
            for (int f = 0; f < sampleFrames; f++) {
                int frameBase = 4 + f * inFrameBytes;
                for (int c = 0; c < outChannels; c++) {
                    int srcCh = map != null ? map[c] : c;
                    int sampleOff = frameBase + srcCh * bytesPerSample;
                    // Top 16 bits of 16/20/24-bit big-endian signed PCM -> 16-bit LE.
                    pcm[outPos++] = raw[sampleOff + 1];
                    pcm[outPos++] = raw[sampleOff];
                }
            }
            scratchOut.reset(pcm, outBytes);
            long pts = currentTimeUs != C.TIME_UNSET ? currentTimeUs : 0L;
            output.sampleData(scratchOut, outBytes);
            output.sampleMetadata(pts, C.BUFFER_FLAG_KEY_FRAME, outBytes, 0, null);
            if (currentTimeUs != C.TIME_UNSET) {
                currentTimeUs += (sampleFrames * 1_000_000L) / sampleRate;
            }
        }
    }

    /**
     * Demuxes Blu-ray Dolby TrueHD (stream_type {@code 0x83}), which interleaves AC-3 core PES
     * packets ({@code 0x0B 0x77}) and TrueHD/MLP access units ({@code 0xF8 0x72 0x6F 0xBA} major
     * sync) on the same elementary PID.
     *
     * <p>When bundled FFmpeg TrueHD decoding is available, extracts pure TrueHD access units
     * starting at major sync (filtering out interleaved AC-3 core packets). Otherwise cleanly
     * forwards only the embedded AC-3 core packets to {@link Ac3Reader}.
     */
    static final class BlurayTrueHdReader implements ElementaryStreamReader {
        private static final int MAX_PES_BUFFER_BYTES = 128 * 1024;

        private final String language;
        private final int roleFlags;
        private final boolean decodeTrueHd;
        private final Ac3Reader ac3CoreReader;
        private String formatId;
        private TrackOutput trueHdOutput;
        private final ByteArrayOutputStream pesBuf = new ByteArrayOutputStream(4096);
        private final ParsableByteArray scratch = new ParsableByteArray();
        private long currentTimeUs = C.TIME_UNSET;
        private int currentFlags = 0;
        private boolean seenMajorSync = false;
        private boolean formatSent = false;
        private int lastSampleRate = 48000;
        private int lastChannelCount = 6;

        BlurayTrueHdReader(String language, int roleFlags, Boolean forceTrueHdMode) {
            this.language = language;
            this.roleFlags = roleFlags;
            this.decodeTrueHd =
                    forceTrueHdMode != null ? forceTrueHdMode : isFfmpegTrueHdAvailable();
            this.ac3CoreReader =
                    this.decodeTrueHd
                            ? null
                            : new Ac3Reader(language, roleFlags, MimeTypes.VIDEO_MP2T);
        }

        private static boolean isFfmpegTrueHdAvailable() {
            try {
                return FfmpegLibrary.isAvailable()
                        && FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_TRUEHD);
            } catch (Throwable ignored) {
                return false;
            }
        }

        private static boolean isAc3CorePacket(byte[] data, int len) {
            return len >= 2 && (data[0] & 0xFF) == 0x0B && (data[1] & 0xFF) == 0x77;
        }

        private static boolean hasTrueHdMajorSync(byte[] data, int len) {
            return len >= 12
                    && (data[4] & 0xFF) == 0xF8
                    && (data[5] & 0xFF) == 0x72
                    && (data[6] & 0xFF) == 0x6F
                    && ((data[7] & 0xFF) == 0xBA || (data[7] & 0xFF) == 0xBB);
        }

        private static int parseTrueHdSampleRate(byte[] data) {
            int rateBits = (data[8] >>> 4) & 0x0F;
            if (rateBits == 0x0F) return 48000;
            int base = (rateBits & 0x08) != 0 ? 44100 : 48000;
            int mult = 1 << (rateBits & 0x03);
            int rate = base * mult;
            return (rate >= 44100 && rate <= 192000) ? rate : 48000;
        }

        private static int parseTrueHdChannelCount(byte[] data, int len) {
            if (len < 13) return 6;
            int chMask8 = ((data[11] & 0x1F) << 8) | (data[12] & 0xFF);
            if (chMask8 != 0) {
                int count = countTrueHdChannels(chMask8);
                if (count >= 1 && count <= 8) return count;
            }
            int chMask6 = ((data[9] & 0x0F) << 1) | ((data[10] >>> 7) & 0x01);
            if (chMask6 != 0) {
                int count = countTrueHdChannels(chMask6);
                if (count >= 1 && count <= 6) return count;
            }
            return 6;
        }

        private static int countTrueHdChannels(int mask) {
            int[] weights = {2, 1, 1, 2, 2, 2, 2, 1, 1, 2, 2, 1, 1};
            int total = 0;
            for (int i = 0; i < weights.length; i++) {
                if ((mask & (1 << i)) != 0) total += weights[i];
            }
            return total;
        }

        @Override
        public void seek() {
            pesBuf.reset();
            currentTimeUs = C.TIME_UNSET;
            seenMajorSync = false;
            if (ac3CoreReader != null) ac3CoreReader.seek();
        }

        @Override
        public void createTracks(
                ExtractorOutput extractorOutput, TsPayloadReader.TrackIdGenerator idGenerator) {
            if (ac3CoreReader != null) {
                ac3CoreReader.createTracks(extractorOutput, idGenerator);
                return;
            }
            idGenerator.generateNewId();
            formatId = idGenerator.getFormatId();
            trueHdOutput = extractorOutput.track(idGenerator.getTrackId(), C.TRACK_TYPE_AUDIO);
        }

        @Override
        public void packetStarted(long pesTimeUs, int flags) {
            if (pesBuf.size() > 0) {
                flushPacket(false);
            }
            pesBuf.reset();
            currentTimeUs = pesTimeUs;
            currentFlags = flags;
        }

        @Override
        public void consume(ParsableByteArray data) {
            if (data == null) return;
            int left = data.bytesLeft();
            if (left <= 0) return;
            if (pesBuf.size() + left > MAX_PES_BUFFER_BYTES) {
                pesBuf.reset();
                data.skipBytes(left);
                return;
            }
            pesBuf.write(data.getData(), data.getPosition(), left);
            data.skipBytes(left);
        }

        @Override
        public void packetFinished(boolean isEndOfInput) {
            flushPacket(isEndOfInput);
        }

        private void flushPacket(boolean isEndOfInput) {
            if (pesBuf.size() == 0) return;
            byte[] payload = pesBuf.toByteArray();
            pesBuf.reset();
            boolean ac3 = isAc3CorePacket(payload, payload.length);
            if (!decodeTrueHd) {
                if (!ac3 || ac3CoreReader == null) return;
                ac3CoreReader.packetStarted(currentTimeUs, currentFlags);
                scratch.reset(payload, payload.length);
                ac3CoreReader.consume(scratch);
                ac3CoreReader.packetFinished(isEndOfInput);
                return;
            }
            if (ac3 || trueHdOutput == null) return;
            boolean majorSync = hasTrueHdMajorSync(payload, payload.length);
            if (!seenMajorSync) {
                if (!majorSync) return;
                seenMajorSync = true;
            }
            if (majorSync) {
                int sr = parseTrueHdSampleRate(payload);
                int ch = parseTrueHdChannelCount(payload, payload.length);
                if (!formatSent || sr != lastSampleRate || ch != lastChannelCount) {
                    lastSampleRate = sr;
                    lastChannelCount = ch;
                    formatSent = true;
                    trueHdOutput.format(
                            new Format.Builder()
                                    .setId(formatId)
                                    .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                                    .setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
                                    .setSampleRate(sr)
                                    .setChannelCount(ch)
                                    .setLanguage(language)
                                    .setRoleFlags(roleFlags)
                                    .build());
                }
            }
            if (!formatSent) return;
            scratch.reset(payload, payload.length);
            long pts = currentTimeUs != C.TIME_UNSET ? currentTimeUs : 0L;
            trueHdOutput.sampleData(scratch, payload.length);
            trueHdOutput.sampleMetadata(
                    pts, majorSync ? C.BUFFER_FLAG_KEY_FRAME : 0, payload.length, 0, null);
        }
    }

    /**
     * Assembles Blu-ray HDMV PGS subtitle PES packets (stream_type {@code 0x90}) into complete
     * display sets ending at an {@code 0x80} End-of-Display-Set segment and emits them as {@link
     * MimeTypes#APPLICATION_PGS} samples for Media3's {@code PgsParser}.
     */
    static final class HdmvPgsSubtitleReader implements ElementaryStreamReader {
        private static final int SEGMENT_TYPE_PCS = 0x16;
        private static final int SEGMENT_TYPE_END = 0x80;
        private static final int MAX_DISPLAY_SET_BYTES = 1024 * 1024;

        private final String language;
        private TrackOutput output;
        private final ByteArrayOutputStream pesBuf = new ByteArrayOutputStream(2048);
        private final ByteArrayOutputStream displaySet = new ByteArrayOutputStream(4096);
        private final ParsableByteArray scratch = new ParsableByteArray();
        private long currentPesTimeUs = C.TIME_UNSET;
        private long displaySetTimeUs = C.TIME_UNSET;

        HdmvPgsSubtitleReader(String language) {
            this.language = language;
        }

        @Override
        public void seek() {
            pesBuf.reset();
            displaySet.reset();
            currentPesTimeUs = C.TIME_UNSET;
            displaySetTimeUs = C.TIME_UNSET;
        }

        @Override
        public void createTracks(
                ExtractorOutput extractorOutput, TsPayloadReader.TrackIdGenerator idGenerator) {
            idGenerator.generateNewId();
            output = extractorOutput.track(idGenerator.getTrackId(), C.TRACK_TYPE_TEXT);
            output.format(
                    new Format.Builder()
                            .setId(idGenerator.getFormatId())
                            .setSampleMimeType(MimeTypes.APPLICATION_PGS)
                            .setLanguage(language)
                            .build());
        }

        @Override
        public void packetStarted(long pesTimeUs, int flags) {
            if (pesBuf.size() > 0) {
                finishPesPacket();
            }
            pesBuf.reset();
            currentPesTimeUs = pesTimeUs;
        }

        @Override
        public void consume(ParsableByteArray data) {
            if (data == null || output == null) return;
            int left = data.bytesLeft();
            if (left <= 0) return;
            if (pesBuf.size() + left > MAX_DISPLAY_SET_BYTES) {
                pesBuf.reset();
                data.skipBytes(left);
                return;
            }
            pesBuf.write(data.getData(), data.getPosition(), left);
            data.skipBytes(left);
        }

        @Override
        public void packetFinished(boolean isEndOfInput) {
            finishPesPacket();
        }

        private void finishPesPacket() {
            if (output == null || pesBuf.size() < 3) {
                pesBuf.reset();
                return;
            }
            byte[] packet = pesBuf.toByteArray();
            pesBuf.reset();
            int pos = 0;
            while (pos + 3 <= packet.length) {
                int segType = packet[pos] & 0xFF;
                int segLen = ((packet[pos + 1] & 0xFF) << 8) | (packet[pos + 2] & 0xFF);
                int totalSegLen = 3 + segLen;
                if (pos + totalSegLen > packet.length) {
                    break;
                }
                if (segType == SEGMENT_TYPE_PCS) {
                    displaySet.reset();
                    displaySetTimeUs = currentPesTimeUs;
                } else if (displaySetTimeUs == C.TIME_UNSET && currentPesTimeUs != C.TIME_UNSET) {
                    displaySetTimeUs = currentPesTimeUs;
                }
                if (displaySet.size() + totalSegLen <= MAX_DISPLAY_SET_BYTES) {
                    displaySet.write(packet, pos, totalSegLen);
                } else {
                    displaySet.reset();
                    displaySetTimeUs = C.TIME_UNSET;
                    break;
                }
                if (segType == SEGMENT_TYPE_END) {
                    byte[] sample = displaySet.toByteArray();
                    long pts =
                            displaySetTimeUs != C.TIME_UNSET
                                    ? displaySetTimeUs
                                    : (currentPesTimeUs != C.TIME_UNSET ? currentPesTimeUs : 0L);
                    displaySet.reset();
                    displaySetTimeUs = C.TIME_UNSET;
                    if (sample.length >= 3) {
                        scratch.reset(sample, sample.length);
                        output.sampleData(scratch, sample.length);
                        output.sampleMetadata(pts, C.BUFFER_FLAG_KEY_FRAME, sample.length, 0, null);
                    }
                }
                pos += totalSegLen;
            }
        }
    }

    /**
     * Declares video tracks whose bitstream codec (e.g. VC-1 {@code 0xEA}) is unsupported by
     * Media3's TS parser so Media3 surfaces an unsupported video track and triggers MPV fallback
     * immediately instead of presenting zero video tracks.
     */
    private static final class UnsupportedVideoDeclaringReader implements ElementaryStreamReader {
        private final String mimeType;

        UnsupportedVideoDeclaringReader(String mimeType) {
            this.mimeType = mimeType;
        }

        @Override
        public void seek() {}

        @Override
        public void createTracks(
                ExtractorOutput extractorOutput, TsPayloadReader.TrackIdGenerator idGenerator) {
            idGenerator.generateNewId();
            TrackOutput track = extractorOutput.track(idGenerator.getTrackId(), C.TRACK_TYPE_VIDEO);
            track.format(
                    new Format.Builder()
                            .setId(idGenerator.getFormatId())
                            .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                            .setSampleMimeType(mimeType)
                            .build());
        }

        @Override
        public void packetStarted(long pesTimeUs, int flags) {}

        @Override
        public void consume(ParsableByteArray data) {
            if (data != null && data.bytesLeft() > 0) {
                data.skipBytes(data.bytesLeft());
            }
        }

        @Override
        public void packetFinished(boolean isEndOfInput) {}
    }

    private static final class BdavExtractorOutput implements ExtractorOutput {
        private final ExtractorOutput delegate;
        private final Map<Integer, String> pidLanguages;
        private final DolbyVisionDualLayerMerger dvMerger;
        private boolean seenPrimaryVideoPid;
        private boolean seenBdromPrimary1011;
        private DeferredEnhancementOrStandaloneTrack deferred1015Track;
        private int deferred1015TrackId = -1;

        BdavExtractorOutput(
                ExtractorOutput delegate,
                Map<Integer, String> pidLanguages,
                DolbyVisionDualLayerMerger dvMerger) {
            this.delegate = delegate;
            this.pidLanguages = pidLanguages;
            this.dvMerger = dvMerger;
        }

        @Override
        public TrackOutput track(int id, int type) {
            int pid = id & 0x1FFF;
            if (type == C.TRACK_TYPE_VIDEO) {
                if (pid == BDROM_DV_ENHANCEMENT_PID) {
                    if (seenBdromPrimary1011) {
                        dvMerger.markEnhancementLayerPresent();
                        return new DolbyVisionEnhancementTrackOutput(dvMerger);
                    }
                    if (deferred1015Track == null) {
                        deferred1015TrackId = id;
                        deferred1015Track = new DeferredEnhancementOrStandaloneTrack(dvMerger);
                    }
                    return deferred1015Track;
                }
                if (pid == BDROM_PRIMARY_VIDEO_PID) {
                    seenBdromPrimary1011 = true;
                    seenPrimaryVideoPid = true;
                    if (deferred1015Track != null) {
                        dvMerger.markEnhancementLayerPresent();
                    }
                    return dvMerger.bindPrimaryTrack(delegate.track(id, type));
                }
                if (!seenPrimaryVideoPid) {
                    seenPrimaryVideoPid = true;
                    return dvMerger.bindPrimaryTrack(delegate.track(id, type));
                }
            }
            TrackOutput base = delegate.track(id, type);
            if ((type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_TEXT)
                    && !pidLanguages.isEmpty()) {
                String mplsLang = pidLanguages.get(pid);
                if (mplsLang != null && !mplsLang.isEmpty()) {
                    return new LanguageEnrichingTrackOutput(base, mplsLang);
                }
            }
            return base;
        }

        @Override
        public void endTracks() {
            if (deferred1015Track != null) {
                if (seenBdromPrimary1011) {
                    dvMerger.markEnhancementLayerPresent();
                } else {
                    deferred1015Track.promoteToStandalone(
                            delegate.track(deferred1015TrackId, C.TRACK_TYPE_VIDEO));
                }
            }
            delegate.endTracks();
        }

        @Override
        public void seekMap(final SeekMap seekMap) {
            if (seekMap == null) return;
            delegate.seekMap(
                    new SeekMap() {
                        @Override
                        public boolean isSeekable() {
                            return seekMap.isSeekable();
                        }

                        @Override
                        public long getDurationUs() {
                            return seekMap.getDurationUs();
                        }

                        @Override
                        public SeekPoints getSeekPoints(long timeUs) {
                            SeekPoints src = seekMap.getSeekPoints(timeUs);
                            SeekPoint first = mapPoint(src.first);
                            SeekPoint second =
                                    src.second.equals(src.first) ? first : mapPoint(src.second);
                            return new SeekPoints(first, second);
                        }

                        private SeekPoint mapPoint(SeekPoint p) {
                            return new SeekPoint(p.timeUs, logicalToPhysicalAligned(p.position));
                        }
                    });
        }
    }

    static Format upgradeFormatToDolbyVisionProfile81(Format blFormat) {
        if (blFormat == null || !MimeTypes.VIDEO_H265.equals(blFormat.sampleMimeType)) {
            return blFormat;
        }
        List<byte[]> initData = new ArrayList<>();
        if (blFormat.initializationData != null) {
            initData.addAll(blFormat.initializationData);
        }
        initData.add(
                DolbyVisionRpuConverter.buildProfile81ConfigRecord(
                        blFormat.width, blFormat.height, blFormat.frameRate));
        ColorInfo dvColor =
                DecoderRenderersFactory.normalizeBaseLayerColorInfo(blFormat.colorInfo, 8, 1);
        return blFormat.buildUpon()
                .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                .setCodecs(
                        DolbyVisionRpuConverter.buildProfile81CodecString(
                                blFormat.width, blFormat.height, blFormat.frameRate))
                .setColorInfo(dvColor)
                .setInitializationData(initData)
                .build();
    }

    static final class DolbyVisionDualLayerMerger {
        private static final int MAX_PENDING_RPUS = 64;
        private static final int MAX_PENDING_BL_FRAMES = 4;
        private static final long PTS_MATCH_TOLERANCE_US = 2_500L;

        private static final class RpuEntry {
            final long timeUs;
            final byte[] annexBRpu;

            RpuEntry(long timeUs, byte[] annexBRpu) {
                this.timeUs = timeUs;
                this.annexBRpu = annexBRpu;
            }
        }

        private static final class BlFrame {
            final long timeUs;
            final int flags;
            final byte[] data;
            final TrackOutput.CryptoData cryptoData;

            BlFrame(long timeUs, int flags, byte[] data, TrackOutput.CryptoData cryptoData) {
                this.timeUs = timeUs;
                this.flags = flags;
                this.data = data;
                this.cryptoData = cryptoData;
            }
        }

        private boolean enhancementLayerPresent;
        private DolbyVisionPrimaryTrackOutput primaryTrack;
        private DolbyVisionElRpuReader elReader;
        private final ArrayDeque<RpuEntry> rpuQueue = new ArrayDeque<>();
        private final ArrayDeque<BlFrame> blQueue = new ArrayDeque<>();

        void attachElReader(DolbyVisionElRpuReader reader) {
            this.elReader = reader;
        }

        TrackOutput bindPrimaryTrack(TrackOutput base) {
            primaryTrack = new DolbyVisionPrimaryTrackOutput(base, this);
            return primaryTrack;
        }

        boolean hasEnhancementLayer() {
            return enhancementLayerPresent;
        }

        void markEnhancementLayerPresent() {
            if (!enhancementLayerPresent) {
                enhancementLayerPresent = true;
                if (primaryTrack != null) {
                    primaryTrack.onEnhancementLayerActivated();
                }
            }
        }

        void onEnhancementRpu(long timeUs, byte[] annexBRpu) {
            if (annexBRpu == null || annexBRpu.length == 0) return;
            while (rpuQueue.size() >= MAX_PENDING_RPUS) {
                rpuQueue.pollFirst();
            }
            rpuQueue.addLast(new RpuEntry(timeUs, annexBRpu));
            drainReadyFrames(false);
        }

        void onBaseLayerFrame(
                long timeUs, int flags, byte[] frameBytes, TrackOutput.CryptoData cryptoData) {
            blQueue.addLast(new BlFrame(timeUs, flags, frameBytes, cryptoData));
            drainReadyFrames(false);
        }

        void flushAllPending() {
            if (elReader != null) {
                elReader.flushPacket();
            }
            drainReadyFrames(true);
        }

        void resetOnSeek() {
            if (elReader != null) {
                elReader.seek();
            }
            rpuQueue.clear();
            blQueue.clear();
            if (primaryTrack != null) {
                primaryTrack.resetBuffer();
            }
        }

        private byte[] pollMatchingRpu(long blTimeUs) {
            if (rpuQueue.isEmpty()) return null;
            if (blTimeUs != C.TIME_UNSET) {
                Iterator<RpuEntry> it = rpuQueue.iterator();
                while (it.hasNext()) {
                    RpuEntry entry = it.next();
                    if (entry.timeUs != C.TIME_UNSET
                            && Math.abs(entry.timeUs - blTimeUs) <= PTS_MATCH_TOLERANCE_US) {
                        it.remove();
                        pruneAncientRpus(blTimeUs);
                        return entry.annexBRpu;
                    }
                }
            }
            return null;
        }

        private void pruneAncientRpus(long refTimeUs) {
            if (refTimeUs == C.TIME_UNSET) return;
            Iterator<RpuEntry> it = rpuQueue.iterator();
            while (it.hasNext()) {
                RpuEntry entry = it.next();
                if (entry.timeUs != C.TIME_UNSET && refTimeUs - entry.timeUs > 2_000_000L) {
                    it.remove();
                }
            }
        }

        private void drainReadyFrames(boolean flushAll) {
            if (primaryTrack == null) return;
            while (!blQueue.isEmpty()) {
                BlFrame head = blQueue.peekFirst();
                byte[] rpu = pollMatchingRpu(head.timeUs);
                if (rpu == null && !flushAll && blQueue.size() <= MAX_PENDING_BL_FRAMES) {
                    break;
                }
                blQueue.pollFirst();
                if (rpu == null && flushAll && !rpuQueue.isEmpty()) {
                    RpuEntry fallback = rpuQueue.pollFirst();
                    if (fallback != null) rpu = fallback.annexBRpu;
                }
                byte[] outBytes =
                        rpu != null
                                ? DolbyVisionRpuConverter.spliceRpuIntoBaseLayerAnnexB(
                                        head.data, head.data.length, rpu)
                                : head.data;
                primaryTrack.emitMergedFrame(head.timeUs, head.flags, outBytes, head.cryptoData);
            }
        }
    }

    private static final class SampleByteAccumulator {
        private static final int MAX_BUFFER_CAPACITY = 16 * 1024 * 1024;
        private byte[] buf = new byte[64 * 1024];
        private int len;

        void reset() {
            len = 0;
            if (buf.length > 512 * 1024) {
                buf = new byte[64 * 1024];
            }
        }

        int append(DataReader input, int length, boolean allowEndOfInput) throws IOException {
            if (length <= 0) return 0;
            ensureCapacity(len + length);
            int read = input.read(buf, len, length);
            if (read == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT;
                throw new EOFException();
            }
            len += read;
            return read;
        }

        void append(ParsableByteArray data, int length) {
            if (length <= 0) return;
            if (len + length > MAX_BUFFER_CAPACITY) {
                len = 0;
            }
            ensureCapacity(len + length);
            data.readBytes(buf, len, length);
            len += length;
        }

        byte[] extractSample(int size, int offset) {
            int safeOffset = Math.max(0, Math.min(offset, len));
            int sampleEnd = len - safeOffset;
            int sampleLen = Math.max(0, Math.min(size, sampleEnd));
            int sampleStart = sampleEnd - sampleLen;
            byte[] out = Arrays.copyOfRange(buf, sampleStart, sampleEnd);
            if (safeOffset > 0) {
                System.arraycopy(buf, sampleEnd, buf, 0, safeOffset);
            }
            len = safeOffset;
            return out;
        }

        private void ensureCapacity(int needed) {
            if (needed <= buf.length) return;
            int next = Math.max(needed, buf.length * 2);
            buf = Arrays.copyOf(buf, next);
        }
    }

    private static final class DolbyVisionPrimaryTrackOutput implements TrackOutput {
        private final TrackOutput delegate;
        private final DolbyVisionDualLayerMerger merger;
        private final SampleByteAccumulator accumulator = new SampleByteAccumulator();
        private final ParsableByteArray emitScratch = new ParsableByteArray();
        private Format rawBaseFormat;
        private boolean emittedDolbyVisionFormat;

        DolbyVisionPrimaryTrackOutput(TrackOutput delegate, DolbyVisionDualLayerMerger merger) {
            this.delegate = delegate;
            this.merger = merger;
        }

        void resetBuffer() {
            accumulator.reset();
        }

        void onEnhancementLayerActivated() {
            if (rawBaseFormat != null && !emittedDolbyVisionFormat) {
                emittedDolbyVisionFormat = true;
                delegate.format(upgradeFormatToDolbyVisionProfile81(rawBaseFormat));
            }
        }

        @Override
        public void durationUs(long durationUs) {
            delegate.durationUs(durationUs);
        }

        @Override
        public void format(Format format) {
            rawBaseFormat = format;
            if (merger.hasEnhancementLayer()) {
                emittedDolbyVisionFormat = true;
                delegate.format(upgradeFormatToDolbyVisionProfile81(format));
            } else {
                delegate.format(format);
            }
        }

        @Override
        public int sampleData(
                DataReader input, int length, boolean allowEndOfInput, int sampleDataPart)
                throws IOException {
            if (!merger.hasEnhancementLayer()) {
                return delegate.sampleData(input, length, allowEndOfInput, sampleDataPart);
            }
            return accumulator.append(input, length, allowEndOfInput);
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            if (!merger.hasEnhancementLayer()) {
                delegate.sampleData(data, length, sampleDataPart);
                return;
            }
            accumulator.append(data, length);
        }

        @Override
        public void sampleMetadata(
                long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            if (!merger.hasEnhancementLayer()) {
                delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData);
                return;
            }
            byte[] sampleBytes = accumulator.extractSample(size, offset);
            merger.onBaseLayerFrame(timeUs, flags, sampleBytes, cryptoData);
        }

        void emitMergedFrame(long timeUs, int flags, byte[] mergedBytes, CryptoData cryptoData) {
            emitScratch.reset(mergedBytes, mergedBytes.length);
            delegate.sampleData(emitScratch, mergedBytes.length);
            delegate.sampleMetadata(timeUs, flags, mergedBytes.length, 0, cryptoData);
        }
    }

    private static final class DolbyVisionRoutingH265PayloadReader implements TsPayloadReader {
        private final TsPayloadReader baseReader;
        private final DolbyVisionDualLayerMerger merger;
        private boolean isEnhancementPid;
        private PesReader elPesReader;

        DolbyVisionRoutingH265PayloadReader(
                TsPayloadReader baseReader, DolbyVisionDualLayerMerger merger) {
            this.baseReader = baseReader;
            this.merger = merger;
        }

        @Override
        public void init(
                final TimestampAdjuster timestampAdjuster,
                final ExtractorOutput extractorOutput,
                final TrackIdGenerator idGenerator) {
            baseReader.init(
                    timestampAdjuster,
                    new ExtractorOutput() {
                        @Override
                        public TrackOutput track(int id, int type) {
                            if (type == C.TRACK_TYPE_VIDEO
                                    && (id & 0x1FFF) == BDROM_DV_ENHANCEMENT_PID) {
                                isEnhancementPid = true;
                            }
                            return extractorOutput.track(id, type);
                        }

                        @Override
                        public void endTracks() {
                            extractorOutput.endTracks();
                        }

                        @Override
                        public void seekMap(SeekMap seekMap) {
                            extractorOutput.seekMap(seekMap);
                        }
                    },
                    idGenerator);
            if (isEnhancementPid) {
                DolbyVisionElRpuReader elReader = new DolbyVisionElRpuReader(merger);
                merger.attachElReader(elReader);
                elPesReader = new PesReader(elReader);
                elPesReader.init(
                        timestampAdjuster,
                        extractorOutput,
                        new TrackIdGenerator(BDROM_DV_ENHANCEMENT_PID, 1));
            }
        }

        @Override
        public void seek() {
            if (isEnhancementPid && merger.hasEnhancementLayer() && elPesReader != null) {
                elPesReader.seek();
            } else {
                baseReader.seek();
            }
        }

        @Override
        public void consume(ParsableByteArray data, int flags)
                throws androidx.media3.common.ParserException {
            if (isEnhancementPid && merger.hasEnhancementLayer() && elPesReader != null) {
                elPesReader.consume(data, flags);
            } else {
                baseReader.consume(data, flags);
            }
        }
    }

    private static final class DeferredEnhancementOrStandaloneTrack implements TrackOutput {
        private final DolbyVisionEnhancementTrackOutput elFallback;
        private TrackOutput standaloneTarget;
        private Format pendingFormat;

        DeferredEnhancementOrStandaloneTrack(DolbyVisionDualLayerMerger merger) {
            this.elFallback = new DolbyVisionEnhancementTrackOutput(merger);
        }

        void promoteToStandalone(TrackOutput realTrack) {
            this.standaloneTarget = realTrack;
            if (realTrack != null && pendingFormat != null) {
                realTrack.format(pendingFormat);
                pendingFormat = null;
            }
        }

        @Override
        public void format(Format format) {
            if (standaloneTarget != null) {
                standaloneTarget.format(format);
            } else {
                pendingFormat = format;
            }
        }

        @Override
        public int sampleData(
                DataReader input, int length, boolean allowEndOfInput, int sampleDataPart)
                throws IOException {
            if (standaloneTarget != null) {
                return standaloneTarget.sampleData(input, length, allowEndOfInput, sampleDataPart);
            }
            return elFallback.sampleData(input, length, allowEndOfInput, sampleDataPart);
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            if (standaloneTarget != null) {
                standaloneTarget.sampleData(data, length, sampleDataPart);
            } else {
                elFallback.sampleData(data, length, sampleDataPart);
            }
        }

        @Override
        public void sampleMetadata(
                long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            if (standaloneTarget != null) {
                standaloneTarget.sampleMetadata(timeUs, flags, size, offset, cryptoData);
            } else {
                elFallback.sampleMetadata(timeUs, flags, size, offset, cryptoData);
            }
        }
    }

    private static final class DolbyVisionElRpuReader implements ElementaryStreamReader {
        private static final int MAX_EL_PES_BYTES = 2 * 1024 * 1024;
        private final DolbyVisionDualLayerMerger merger;
        private final ByteArrayOutputStream pesBuf = new ByteArrayOutputStream(4096);
        private long currentTimeUs = C.TIME_UNSET;

        DolbyVisionElRpuReader(DolbyVisionDualLayerMerger merger) {
            this.merger = merger;
        }

        @Override
        public void seek() {
            pesBuf.reset();
            currentTimeUs = C.TIME_UNSET;
        }

        @Override
        public void createTracks(
                ExtractorOutput extractorOutput, TsPayloadReader.TrackIdGenerator idGenerator) {
            // Track 0x1015 was already signaled to BdavExtractorOutput during routing init.
        }

        @Override
        public void packetStarted(long pesTimeUs, int flags) {
            if (pesBuf.size() > 0) {
                flushPacket();
            }
            pesBuf.reset();
            if (pesTimeUs != C.TIME_UNSET) {
                currentTimeUs = pesTimeUs;
            }
        }

        @Override
        public void consume(ParsableByteArray data) {
            if (data == null) return;
            int left = data.bytesLeft();
            if (left <= 0) return;
            if (pesBuf.size() + left > MAX_EL_PES_BYTES) {
                pesBuf.reset();
                data.skipBytes(left);
                return;
            }
            pesBuf.write(data.getData(), data.getPosition(), left);
            data.skipBytes(left);
        }

        @Override
        public void packetFinished(boolean isEndOfInput) {
            flushPacket();
        }

        void flushPacket() {
            if (pesBuf.size() < 10) {
                pesBuf.reset();
                return;
            }
            byte[] elBytes = pesBuf.toByteArray();
            pesBuf.reset();
            byte[] convertedRpu =
                    DolbyVisionRpuConverter.extractAndConvertRpuFromAnnexB(
                            elBytes, 0, elBytes.length);
            if (convertedRpu != null) {
                merger.onEnhancementRpu(currentTimeUs, convertedRpu);
            }
        }
    }

    private static final class DolbyVisionEnhancementTrackOutput implements TrackOutput {
        private final DolbyVisionDualLayerMerger merger;
        private final SampleByteAccumulator accumulator = new SampleByteAccumulator();

        DolbyVisionEnhancementTrackOutput(DolbyVisionDualLayerMerger merger) {
            this.merger = merger;
        }

        @Override
        public void format(Format format) {}

        @Override
        public int sampleData(
                DataReader input, int length, boolean allowEndOfInput, int sampleDataPart)
                throws IOException {
            return accumulator.append(input, length, allowEndOfInput);
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            accumulator.append(data, length);
        }

        @Override
        public void sampleMetadata(
                long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            byte[] elBytes = accumulator.extractSample(size, offset);
            byte[] convertedRpu =
                    DolbyVisionRpuConverter.extractAndConvertRpuFromAnnexB(
                            elBytes, 0, elBytes.length);
            if (convertedRpu != null) {
                merger.onEnhancementRpu(timeUs, convertedRpu);
            }
        }
    }

    private static final class LanguageEnrichingTrackOutput implements TrackOutput {
        private final TrackOutput delegate;
        private final String fallbackLanguage;

        LanguageEnrichingTrackOutput(TrackOutput delegate, String fallbackLanguage) {
            this.delegate = delegate;
            this.fallbackLanguage = fallbackLanguage;
        }

        @Override
        public void durationUs(long durationUs) {
            delegate.durationUs(durationUs);
        }

        @Override
        public void format(Format format) {
            if (format != null
                    && (format.language == null || format.language.trim().isEmpty())
                    && fallbackLanguage != null
                    && !fallbackLanguage.isEmpty()) {
                format = format.buildUpon().setLanguage(fallbackLanguage).build();
            }
            delegate.format(format);
        }

        @Override
        public int sampleData(
                DataReader input, int length, boolean allowEndOfInput, int sampleDataPart)
                throws IOException {
            return delegate.sampleData(input, length, allowEndOfInput, sampleDataPart);
        }

        @Override
        public void sampleData(ParsableByteArray data, int length, int sampleDataPart) {
            delegate.sampleData(data, length, sampleDataPart);
        }

        @Override
        public void sampleMetadata(
                long timeUs, int flags, int size, int offset, CryptoData cryptoData) {
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData);
        }
    }

    private static final class BdavExtractorInput implements ExtractorInput {
        private static final int DEFAULT_TS_BUF_SIZE = TS_PACKET_SIZE * BATCH_PACKETS;
        private static final int MAX_PEEK_BUFFER_BYTES = 2 * 1024 * 1024;

        private ExtractorInput delegate;
        private long expectedDelegatePos = -1L;
        private long logicalPos;
        private final byte[] rawBuf = new byte[M2TS_PACKET_SIZE * BATCH_PACKETS];
        private int rawCarry;
        private byte[] tsBuf = new byte[DEFAULT_TS_BUF_SIZE];
        private int tsPos;
        private int tsPeekPos;
        private int tsLen;

        void invalidate() {
            expectedDelegatePos = -1L;
            rawCarry = 0;
            tsPos = 0;
            tsPeekPos = 0;
            tsLen = 0;
            if (tsBuf.length > DEFAULT_TS_BUF_SIZE) {
                tsBuf = new byte[DEFAULT_TS_BUF_SIZE];
            }
        }

        void bind(ExtractorInput input) throws IOException {
            if (input == delegate && input.getPosition() == expectedDelegatePos) {
                return;
            }
            delegate = input;
            rawCarry = 0;
            tsPos = 0;
            tsPeekPos = 0;
            tsLen = 0;
            if (tsBuf.length > DEFAULT_TS_BUF_SIZE) {
                tsBuf = new byte[DEFAULT_TS_BUF_SIZE];
            }
            long pos = input.getPosition();
            long rem = pos % M2TS_PACKET_SIZE;
            if (rem != 0L) {
                int skip = (int) (M2TS_PACKET_SIZE - rem);
                if (!input.skipFully(skip, true)) {
                    logicalPos = physicalToLogical(input.getPosition());
                    expectedDelegatePos = input.getPosition();
                    return;
                }
                pos = input.getPosition();
            }
            logicalPos = physicalToLogical(pos);
            expectedDelegatePos = pos;
        }

        private void compactAndMaybeShrink() {
            if (tsPos >= tsLen) {
                tsPos = 0;
                tsPeekPos = 0;
                tsLen = 0;
                if (tsBuf.length > DEFAULT_TS_BUF_SIZE) {
                    tsBuf = new byte[DEFAULT_TS_BUF_SIZE];
                }
            }
        }

        private boolean appendStrippedPackets() throws IOException {
            if (tsPos > 0) {
                int unread = tsLen - tsPos;
                if (unread > 0) {
                    System.arraycopy(tsBuf, tsPos, tsBuf, 0, unread);
                }
                tsLen = unread;
                tsPeekPos = Math.max(0, tsPeekPos - tsPos);
                tsPos = 0;
            }
            while (rawCarry < M2TS_PACKET_SIZE) {
                int n = delegate.read(rawBuf, rawCarry, rawBuf.length - rawCarry);
                expectedDelegatePos = delegate.getPosition();
                if (n == C.RESULT_END_OF_INPUT) {
                    rawCarry = 0;
                    return false;
                }
                rawCarry += n;
            }
            int packets = rawCarry / M2TS_PACKET_SIZE;
            int addBytes = packets * TS_PACKET_SIZE;
            int required = tsLen + addBytes;
            if (required > MAX_PEEK_BUFFER_BYTES) {
                throw new IOException("BDAV peek buffer exceeded limit: " + required);
            }
            if (required > tsBuf.length) {
                int nextCap = tsBuf.length;
                while (nextCap < required) {
                    nextCap = Math.min(MAX_PEEK_BUFFER_BYTES, nextCap * 2);
                }
                tsBuf = Arrays.copyOf(tsBuf, nextCap);
            }
            for (int p = 0; p < packets; p++) {
                System.arraycopy(
                        rawBuf,
                        p * M2TS_PACKET_SIZE + BDAV_HEADER_SIZE,
                        tsBuf,
                        tsLen + p * TS_PACKET_SIZE,
                        TS_PACKET_SIZE);
            }
            int consumed = packets * M2TS_PACKET_SIZE;
            int leftover = rawCarry - consumed;
            if (leftover > 0) {
                System.arraycopy(rawBuf, consumed, rawBuf, 0, leftover);
            }
            rawCarry = leftover;
            tsLen += addBytes;
            return addBytes > 0;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length <= 0) return 0;
            if (tsPos >= tsLen && !appendStrippedPackets()) {
                return C.RESULT_END_OF_INPUT;
            }
            int take = Math.min(length, tsLen - tsPos);
            System.arraycopy(tsBuf, tsPos, buffer, offset, take);
            tsPos += take;
            tsPeekPos = tsPos;
            logicalPos += take;
            compactAndMaybeShrink();
            return take;
        }

        @Override
        public boolean readFully(byte[] target, int offset, int length, boolean allowEndOfInput)
                throws IOException {
            int total = 0;
            while (total < length) {
                int n = read(target, offset + total, length - total);
                if (n == C.RESULT_END_OF_INPUT) {
                    if (total == 0 && allowEndOfInput) return false;
                    throw new EOFException();
                }
                total += n;
            }
            return true;
        }

        @Override
        public void readFully(byte[] target, int offset, int length) throws IOException {
            readFully(target, offset, length, false);
        }

        @Override
        public int skip(int length) throws IOException {
            if (length <= 0) return 0;
            if (tsPos >= tsLen && !appendStrippedPackets()) {
                return C.RESULT_END_OF_INPUT;
            }
            int take = Math.min(length, tsLen - tsPos);
            tsPos += take;
            tsPeekPos = tsPos;
            logicalPos += take;
            compactAndMaybeShrink();
            return take;
        }

        @Override
        public boolean skipFully(int length, boolean allowEndOfInput) throws IOException {
            int total = 0;
            while (total < length) {
                int n = skip(length - total);
                if (n == C.RESULT_END_OF_INPUT) {
                    if (total == 0 && allowEndOfInput) return false;
                    throw new EOFException();
                }
                total += n;
            }
            return true;
        }

        @Override
        public void skipFully(int length) throws IOException {
            skipFully(length, false);
        }

        @Override
        public int peek(byte[] target, int offset, int length) throws IOException {
            if (length <= 0) return 0;
            if (tsPeekPos >= tsLen && !appendStrippedPackets()) {
                return C.RESULT_END_OF_INPUT;
            }
            int take = Math.min(length, tsLen - tsPeekPos);
            System.arraycopy(tsBuf, tsPeekPos, target, offset, take);
            tsPeekPos += take;
            return take;
        }

        @Override
        public boolean peekFully(byte[] target, int offset, int length, boolean allowEndOfInput)
                throws IOException {
            int total = 0;
            while (total < length) {
                int n = peek(target, offset + total, length - total);
                if (n == C.RESULT_END_OF_INPUT) {
                    if (total == 0 && allowEndOfInput) return false;
                    throw new EOFException();
                }
                total += n;
            }
            return true;
        }

        @Override
        public void peekFully(byte[] target, int offset, int length) throws IOException {
            peekFully(target, offset, length, false);
        }

        @Override
        public boolean advancePeekPosition(int length, boolean allowEndOfInput) throws IOException {
            if (length <= 0) return true;
            int remaining = length;
            int total = 0;
            while (remaining > 0) {
                if (tsPeekPos >= tsLen && !appendStrippedPackets()) {
                    if (total == 0 && allowEndOfInput) return false;
                    throw new EOFException();
                }
                int take = Math.min(remaining, tsLen - tsPeekPos);
                tsPeekPos += take;
                remaining -= take;
                total += take;
            }
            return true;
        }

        @Override
        public void advancePeekPosition(int length) throws IOException {
            advancePeekPosition(length, false);
        }

        @Override
        public void resetPeekPosition() {
            tsPeekPos = tsPos;
        }

        @Override
        public long getPeekPosition() {
            return logicalPos + (tsPeekPos - tsPos);
        }

        @Override
        public long getPosition() {
            return logicalPos;
        }

        @Override
        public long getLength() {
            return physicalLengthToLogical(delegate.getLength());
        }

        @Override
        public <E extends Throwable> void setRetryPosition(long position, E e) throws E {
            invalidate();
            delegate.setRetryPosition(logicalToPhysicalAligned(position), e);
        }
    }
}
