package com.pilipala.marcomovie;

import androidx.media3.common.C;
import androidx.media3.common.util.TimestampAdjuster;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;

/**
 * Media3 {@link Extractor} adapter for 192-byte BDAV / Blu-ray {@code .m2ts} streams (4-byte {@code
 * TP_extra_header} + 188-byte MPEG-TS packet). Stock Media3 {@link TsExtractor} only sniffs and
 * demuxes 188-byte packets; this wrapper strips the 4-byte BDAV header on the fly while preserving
 * exact packet-aligned seek positions for both playback and random seeking.
 */
final class BdavM2tsExtractor implements Extractor {
    static final int M2TS_PACKET_SIZE = 192;
    static final int TS_PACKET_SIZE = 188;
    static final int BDAV_HEADER_SIZE = 4;
    static final int TS_SYNC_BYTE = 0x47;
    private static final int SNIFF_PACKETS = 5;
    private static final int BATCH_PACKETS = 64;

    private final Extractor delegate;
    private final BdavExtractorInput adaptedInput = new BdavExtractorInput();

    BdavM2tsExtractor(SubtitleParser.Factory subtitleParsers) {
        this(createTsDelegate(subtitleParsers));
    }

    BdavM2tsExtractor(Extractor delegate) {
        this.delegate = delegate;
    }

    private static TsExtractor createTsDelegate(SubtitleParser.Factory subtitleParsers) {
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
                new DefaultTsPayloadReaderFactory(tsFlags),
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
        delegate.init(new BdavExtractorOutput(output));
    }

    @Override
    public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
        adaptedInput.bind(input);
        int result = delegate.read(adaptedInput, seekPosition);
        if (result == RESULT_SEEK && seekPosition != null) {
            seekPosition.position = logicalToPhysicalAligned(seekPosition.position);
            adaptedInput.invalidate();
        }
        return result;
    }

    @Override
    public void seek(long position, long timeUs) {
        adaptedInput.invalidate();
        delegate.seek(physicalToLogical(position), timeUs);
    }

    @Override
    public void release() {
        adaptedInput.invalidate();
        delegate.release();
    }

    private static final class BdavExtractorOutput implements ExtractorOutput {
        private final ExtractorOutput delegate;

        BdavExtractorOutput(ExtractorOutput delegate) {
            this.delegate = delegate;
        }

        @Override
        public TrackOutput track(int id, int type) {
            return delegate.track(id, type);
        }

        @Override
        public void endTracks() {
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
