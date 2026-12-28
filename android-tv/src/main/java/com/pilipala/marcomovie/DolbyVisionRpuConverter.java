package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * Clean-room Dolby Vision RPU bitstream parser and real-time Profile 7 (dual-layer UHD Blu-ray
 * MEL/FEL) to Profile 8.1 (single-layer HDR10 base layer + dynamic Dolby Vision metadata)
 * converter for HEVC {@code UNSPEC62} ({@code nal_unit_type = 62}) NAL units.
 *
 * <p>Implements the RPU conversion rules established by {@code quietvoid/dovi_tool} Mode 2 (MIT)
 * and {@code FFmpeg} {@code libavcodec/dovi_rpudec.c} / {@code dovi_rpuenc.c} (LGPL-2.1+):
 *
 * <ul>
 *   <li>Unescapes HEVC start-code emulation prevention bytes ({@code 00 00 03 -> 00 00}) and
 *       verifies incoming {@code CRC-32/MPEG-2} before touching any metadata.
 *   <li>Rewrites {@code rpu_data_header} to Profile 8.1 ({@code el_spatial_resampling_filter_flag =
 *       0}, {@code disable_residual_flag = 1}).
 *   <li>Strips Profile 7 {@code rpu_data_nlq} pivots and residual parameters, resets partition
 *       counts to {@code 1x1}, preserves MEL reshaping curves, and replaces FEL residual-dependent
 *       reshaping curves with the Profile 8.1 identity polynomial ({@code [0, 1023]} no-op) so the
 *       HDR10 base layer never clips or crushes without the FEL residual stream.
 *   <li>Normalizes {@code vdr_dm_data} BT.2020 YCC-to-RGB / RGB-to-LMS matrices while preserving
 *       all CMv2.9 and CMv4.0 dynamic extension metadata blocks (L1/L2/L3/L5/L6/L8/L9/L10/L11/etc.)
 *       across byte-alignment boundaries, recomputes {@code CRC-32/MPEG-2}, and re-applies HEVC
 *       start-code emulation prevention into an Annex-B {@code 00 00 00 01 7C 01 ...} NAL unit.
 * </ul>
 */
final class DolbyVisionRpuConverter {
    static final int HEVC_NAL_UNSPEC62 = 62;
    static final int HEVC_NAL_EOS = 36;
    static final int HEVC_NAL_EOB = 37;
    private static final int RPU_NAL_PREFIX = 25;
    private static final int RPU_TERMINATOR = 0x80;

    private static final int[] P81_YCC_TO_RGB_COEF = {
        9574, 0, 13802, 9574, -1540, -5348, 9574, 17610, 0
    };
    private static final long[] P81_YCC_TO_RGB_OFFSET = {16777216L, 134217728L, 134217728L};
    private static final int[] P81_RGB_TO_LMS_COEF = {
        7222, 8771, 390, 2654, 12430, 1300, 0, 422, 15962
    };

    private static final int[] CRC32_MPEG2_TABLE = buildCrc32Mpeg2Table();

    private DolbyVisionRpuConverter() {}

    private static int[] buildCrc32Mpeg2Table() {
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int crc = i << 24;
            for (int bit = 0; bit < 8; bit++) {
                if ((crc & 0x80000000) != 0) {
                    crc = (crc << 1) ^ 0x04C11DB7;
                } else {
                    crc <<= 1;
                }
            }
            table[i] = crc;
        }
        return table;
    }

    static int computeCrc32Mpeg2(byte[] data, int offset, int length) {
        int crc = 0xFFFFFFFF;
        int end = offset + length;
        for (int i = offset; i < end; i++) {
            int idx = ((crc >>> 24) ^ (data[i] & 0xFF)) & 0xFF;
            crc = (crc << 8) ^ CRC32_MPEG2_TABLE[idx];
        }
        return crc;
    }

    /**
     * Builds a 24-byte ISO/IEC 14496-15 {@code DOVIDecoderConfigurationRecord} ({@code dvcC}/{@code
     * dvvC}) signaling Dolby Vision Profile 8.1 ({@code dv_profile=8}, {@code
     * dv_bl_signal_compatibility_id=1} HDR10 base layer, {@code rpu_present=1, el_present=0,
     * bl_present=1}).
     */
    static byte[] buildProfile81ConfigRecord(int width, int height, float frameRate) {
        int dvLevel = resolveDolbyVisionLevel(width, height, frameRate);
        byte[] rec = new byte[24];
        rec[0] = 1; // dv_version_major
        rec[1] = 0; // dv_version_minor
        rec[2] = (byte) (((8 & 0x7F) << 1) | ((dvLevel >>> 5) & 0x01));
        rec[3] =
                (byte)
                        (((dvLevel & 0x1F) << 3)
                                | 0x04 /* rpu=1 */
                                | 0x00 /* el=0 */
                                | 0x01 /* bl=1 */);
        rec[4] = (byte) ((1 & 0x0F) << 4); // dv_bl_signal_compatibility_id = 1 (HDR10)
        return rec;
    }

    static String buildProfile81CodecString(int width, int height, float frameRate) {
        int dvLevel = resolveDolbyVisionLevel(width, height, frameRate);
        return dvLevel < 10 ? ("dvhe.08.0" + dvLevel) : ("dvhe.08." + dvLevel);
    }

    static int resolveDolbyVisionLevel(int width, int height, float frameRate) {
        int w = width > 0 ? width : 3840;
        int h = height > 0 ? height : 2160;
        float fps = frameRate > 1f ? frameRate : 24f;
        if (w <= 1920 && h <= 1080) {
            return fps > 31f ? 5 : 4;
        }
        if (fps > 61f) return 10;
        if (fps > 49f) return 9;
        if (fps > 31f) return 8;
        if (fps > 25f) return 7;
        return 6;
    }

    /**
     * Scans an Annex-B HEVC access unit (from PID {@code 0x1015} Enhancement Layer) for an {@code
     * UNSPEC62} Dolby Vision RPU NAL unit and converts it to a Profile 8.1 Annex-B NAL unit
     * prefixed with {@code 00 00 00 01 7C 01}. Returns {@code null} if no valid RPU NAL is present.
     */
    static byte[] extractAndConvertRpuFromAnnexB(byte[] data, int offset, int length) {
        if (data == null || length < 10 || offset < 0 || offset + length > data.length) {
            return null;
        }
        int end = offset + length;
        int nalStart = findStartCode(data, offset, end);
        while (nalStart >= 0) {
            int scLen = (nalStart + 3 < end && data[nalStart + 2] == 1) ? 3 : 4;
            int headerPos = nalStart + scLen;
            if (headerPos + 2 > end) break;
            int nextStart = findStartCode(data, headerPos + 2, end);
            int nalEnd = nextStart >= 0 ? nextStart : end;
            int nalType = (data[headerPos] & 0x7E) >>> 1;
            if (nalType == HEVC_NAL_UNSPEC62) {
                byte[] converted =
                        convertUnspec62ToProfile81AnnexB(data, headerPos, nalEnd - headerPos);
                if (converted != null) {
                    return converted;
                }
            }
            nalStart = nextStart;
        }
        return null;
    }

    /**
     * Appends a converted Profile 8.1 Annex-B {@code UNSPEC62} RPU NAL unit onto a primary HEVC
     * Base Layer Annex-B access unit, placing it right before trailing {@code EOS_NUT}/{@code
     * EOB_NUT} NALs when present (or at the end of the access unit otherwise).
     */
    static byte[] spliceRpuIntoBaseLayerAnnexB(byte[] blData, int blLen, byte[] rpuAnnexB) {
        if (rpuAnnexB == null || rpuAnnexB.length == 0) {
            return Arrays.copyOf(blData, blLen);
        }
        int insertAt = findTrailingEosOrEobOffset(blData, blLen);
        byte[] merged = new byte[blLen + rpuAnnexB.length];
        if (insertAt >= 0 && insertAt < blLen) {
            System.arraycopy(blData, 0, merged, 0, insertAt);
            System.arraycopy(rpuAnnexB, 0, merged, insertAt, rpuAnnexB.length);
            System.arraycopy(
                    blData, insertAt, merged, insertAt + rpuAnnexB.length, blLen - insertAt);
        } else {
            System.arraycopy(blData, 0, merged, 0, blLen);
            System.arraycopy(rpuAnnexB, 0, merged, blLen, rpuAnnexB.length);
        }
        return merged;
    }

    private static int findTrailingEosOrEobOffset(byte[] data, int len) {
        int pos = Math.max(0, len - 32);
        int sc = findStartCode(data, pos, len);
        while (sc >= 0) {
            int scLen = (sc + 3 < len && data[sc + 2] == 1) ? 3 : 4;
            int hdr = sc + scLen;
            if (hdr + 2 <= len) {
                int nalType = (data[hdr] & 0x7E) >>> 1;
                if (nalType == HEVC_NAL_EOS || nalType == HEVC_NAL_EOB) {
                    return sc;
                }
            }
            sc = findStartCode(data, hdr, len);
        }
        return -1;
    }

    private static int findStartCode(byte[] data, int from, int end) {
        for (int i = from; i <= end - 3; i++) {
            if (data[i] == 0 && data[i + 1] == 0) {
                if (data[i + 2] == 1) return i;
                if (i + 3 < end && data[i + 2] == 0 && data[i + 3] == 1) return i;
            }
        }
        return -1;
    }

    /**
     * Converts a raw or HEVC-wrapped {@code UNSPEC62} RPU buffer (accepting {@code 00 00 00 01 7C
     * 01 19 ...}, {@code 00 00 01 7C 01 19 ...}, {@code 7C 01 19 ...}, or bare unescaped {@code 19
     * ...}) to an Annex-B {@code 00 00 00 01 7C 01 19 ...} Profile 8.1 RPU NAL unit.
     */
    static byte[] convertUnspec62ToProfile81AnnexB(byte[] input, int offset, int length) {
        byte[] rbsp = convertToProfile81Rbsp(input, offset, length);
        if (rbsp == null) return null;
        return wrapRbspAsAnnexBUnspec62(rbsp);
    }

    static byte[] convertToProfile81Rbsp(byte[] input, int offset, int length) {
        if (input == null || length < 12 || offset < 0 || offset + length > input.length) {
            return null;
        }
        int p = offset;
        int end = offset + length;
        // Strip optional Annex-B start code
        if (p + 4 < end
                && input[p] == 0
                && input[p + 1] == 0
                && input[p + 2] == 0
                && input[p + 3] == 1) {
            p += 4;
        } else if (p + 3 < end && input[p] == 0 && input[p + 1] == 0 && input[p + 2] == 1) {
            p += 3;
        }
        // Strip optional 2-byte HEVC NAL header (0x7C 0x01 or 0x00 0x01)
        if (p + 3 < end
                && (((input[p] & 0xFF) == 0x7C && (input[p + 1] & 0xFF) == 0x01)
                        || ((input[p] & 0xFF) == 0x00 && (input[p + 1] & 0xFF) == 0x01))
                && (input[p + 2] & 0xFF) == RPU_NAL_PREFIX) {
            p += 2;
        } else if (p + 2 < end
                && (input[p] & 0xFF) == 0x01
                && (input[p + 1] & 0xFF) == RPU_NAL_PREFIX) {
            p += 1;
        }
        if (p >= end || (input[p] & 0xFF) != RPU_NAL_PREFIX) {
            return null;
        }

        // First check if input is already unescaped RBSP (valid CRC-32/MPEG-2), else unescape 00 00
        // 03.
        byte[] rbsp = tryValidateRpuRbsp(input, p, end - p);
        if (rbsp == null) {
            byte[] unescaped = unescapeEmulationPrevention(input, p, end - p);
            rbsp = tryValidateRpuRbsp(unescaped, 0, unescaped.length);
        }
        if (rbsp == null) {
            return null;
        }

        try {
            return rewriteRbspToProfile81(rbsp);
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static byte[] tryValidateRpuRbsp(byte[] buf, int off, int len) {
        int rpuEnd = off + len;
        int trailingZeroes = 0;
        while (rpuEnd > off && buf[rpuEnd - 1] == 0) {
            rpuEnd--;
            trailingZeroes++;
        }
        int activeLen = rpuEnd - off;
        if (activeLen < 7) return null;
        if ((buf[off] & 0xFF) != RPU_NAL_PREFIX) return null;
        if ((buf[rpuEnd - 1] & 0xFF) != RPU_TERMINATOR) return null;
        int crcPos = rpuEnd - 5;
        int expectedCrc =
                ((buf[crcPos] & 0xFF) << 24)
                        | ((buf[crcPos + 1] & 0xFF) << 16)
                        | ((buf[crcPos + 2] & 0xFF) << 8)
                        | (buf[crcPos + 3] & 0xFF);
        int computed = computeCrc32Mpeg2(buf, off + 1, crcPos - (off + 1));
        if (computed != expectedCrc) {
            // Rare encoder quirk: extra 0x00 padding byte before CRC when both hold 0x80
            return null;
        }
        byte[] trimmed = new byte[activeLen + trailingZeroes];
        System.arraycopy(buf, off, trimmed, 0, activeLen + trailingZeroes);
        return trimmed;
    }

    static byte[] unescapeEmulationPrevention(byte[] data, int off, int len) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(len);
        int zeroRun = 0;
        int end = off + len;
        for (int i = off; i < end; i++) {
            int b = data[i] & 0xFF;
            if (zeroRun >= 2 && b == 0x03 && i + 1 < end && ((data[i + 1] & 0xFF) <= 0x03)) {
                zeroRun = 0;
                continue;
            }
            out.write(b);
            if (b == 0) {
                zeroRun++;
            } else {
                zeroRun = 0;
            }
        }
        return out.toByteArray();
    }

    static byte[] wrapRbspAsAnnexBUnspec62(byte[] rbsp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(rbsp.length + 16);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
        out.write(0x01);
        out.write(0x7C);
        out.write(0x01);
        int zeroRun = 0;
        for (int i = 0; i < rbsp.length; i++) {
            int b = rbsp[i] & 0xFF;
            if (zeroRun >= 2 && b <= 0x03) {
                out.write(0x03);
                zeroRun = 0;
            }
            out.write(b);
            if (b == 0) {
                zeroRun++;
            } else {
                zeroRun = 0;
            }
        }
        return out.toByteArray();
    }

    private static byte[] rewriteRbspToProfile81(byte[] rbsp) {
        int rpuEnd = rbsp.length;
        int trailingZeroes = 0;
        while (rpuEnd > 0 && rbsp[rpuEnd - 1] == 0) {
            rpuEnd--;
            trailingZeroes++;
        }
        int crcByteStart = rpuEnd - 5;
        int payloadBitLimit = crcByteStart * 8;

        BitReader r = new BitReader(rbsp, payloadBitLimit);
        int prefix = r.readBits(8);
        if (prefix != RPU_NAL_PREFIX) return null;

        int rpuType = r.readBits(6);
        if (rpuType != 2) return null;
        int rpuFormat = r.readBits(11);
        int vdrRpuProfile = r.readBits(4);
        int vdrRpuLevel = r.readBits(4);
        boolean seqInfoPresent = r.readBit();
        if (!seqInfoPresent) return null;

        boolean chromaResamplingExplicit = r.readBit();
        int coefDataType = r.readBits(2);
        if (coefDataType != 0 && coefDataType != 1) return null;
        long coefLog2Denom = coefDataType == 0 ? r.readUe() : 32L;
        if (coefDataType == 0 && (coefLog2Denom < 13 || coefLog2Denom > 32)) return null;
        int coefLen = (int) coefLog2Denom;

        int vdrNormalizedIdc = r.readBits(2);
        boolean blFullRange = r.readBit();
        if ((rpuFormat & 0x700) != 0) return null;

        long blBitDepthMinus8 = r.readUe();
        long elBitDepthRaw = r.readUe();
        long elBitDepthMinus8 = elBitDepthRaw & 0xFFL;
        long vdrBitDepthMinus8 = r.readUe();
        if (blBitDepthMinus8 > 8 || elBitDepthMinus8 > 8 || vdrBitDepthMinus8 > 8) return null;
        int blBitDepth = (int) blBitDepthMinus8 + 8;
        int elBitDepth = (int) elBitDepthMinus8 + 8;

        boolean spatialResamplingFlag = r.readBit();
        int reservedZero3Bits = r.readBits(3);
        boolean origElSpatialResampling = r.readBit();
        boolean origDisableResidual = r.readBit();
        boolean dmMetadataPresent = r.readBit();
        boolean usePrevVdrRpu = r.readBit();

        // Only convert Profile 7 (vdr_rpu_profile == 1 with EL spatial resampling or residual) or
        // normalize Profile 8; reject Profile 4 (vdrBitDepth != 12 with EL) or Profile 5 (profile
        // 0).
        if (vdrRpuProfile != 1) {
            return null;
        }
        if (!origElSpatialResampling && origDisableResidual) {
            // Already Profile 8.1 single-layer RPU!
            return rbsp;
        }

        BitWriter w = new BitWriter(rbsp.length + 64);
        w.writeBits(8, RPU_NAL_PREFIX);
        w.writeBits(6, rpuType);
        w.writeBits(11, rpuFormat);
        w.writeBits(4, 1); // vdr_rpu_profile = 1 (Profile 8)
        w.writeBits(4, vdrRpuLevel);
        w.writeBit(true); // vdr_seq_info_present_flag
        w.writeBit(chromaResamplingExplicit);
        w.writeBits(2, coefDataType);
        if (coefDataType == 0) {
            w.writeUe(coefLog2Denom);
        }
        w.writeBits(2, vdrNormalizedIdc);
        w.writeBit(blFullRange);
        w.writeUe(blBitDepthMinus8);
        w.writeUe(elBitDepthRaw);
        w.writeUe(vdrBitDepthMinus8);
        w.writeBit(spatialResamplingFlag);
        w.writeBits(3, reservedZero3Bits);
        // Convert header to Profile 8.1:
        w.writeBit(false); // el_spatial_resampling_filter_flag = 0
        w.writeBit(true); // disable_residual_flag = 1
        w.writeBit(dmMetadataPresent);
        w.writeBit(usePrevVdrRpu);

        if (usePrevVdrRpu) {
            long prevId = r.readUe();
            w.writeUe(prevId);
        } else {
            long vdrRpuId = r.readUe();
            long mappingColorSpace = r.readUe();
            long mappingChromaFormatIdc = r.readUe();

            int[] numPivotsMinus2 = new int[3];
            int[][] pivotDeltas = new int[3][];
            for (int c = 0; c < 3; c++) {
                long npm2 = r.readUe();
                if (npm2 > 7) return null;
                numPivotsMinus2[c] = (int) npm2;
                int count = numPivotsMinus2[c] + 2;
                pivotDeltas[c] = new int[count];
                for (int i = 0; i < count; i++) {
                    pivotDeltas[c][i] = r.readBits(blBitDepth);
                }
            }

            boolean origUseNlq = !origDisableResidual;
            int nlqMethodIdc = -1;
            if (origUseNlq) {
                nlqMethodIdc = r.readBits(3);
                if (nlqMethodIdc != 0) return null;
                r.readBits(blBitDepth); // nlq_pred_pivot_value[0]
                r.readBits(blBitDepth); // nlq_pred_pivot_value[1]
            }

            r.readUe(); // num_x_partitions_minus1 (forced to 0 in Profile 8.1)
            r.readUe(); // num_y_partitions_minus1 (forced to 0 in Profile 8.1)

            // Capture original reshaping curve payload bits so MEL can preserve them verbatim.
            int curvesBitStart = r.bitPos();
            for (int c = 0; c < 3; c++) {
                int pieces = numPivotsMinus2[c] + 1;
                for (int i = 0; i < pieces; i++) {
                    long mappingIdc = r.readUe();
                    if (mappingIdc == 0) {
                        // Polynomial
                        long polyOrderMinus1 = r.readUe();
                        if (polyOrderMinus1 > 1) return null;
                        if (polyOrderMinus1 == 0) {
                            boolean linearInterp = r.readBit();
                            if (linearInterp) return null;
                        }
                        int coefCount = (int) polyOrderMinus1 + 2;
                        for (int k = 0; k < coefCount; k++) {
                            if (coefDataType == 0) r.readSe();
                            r.readBitsLong(coefLen);
                        }
                    } else if (mappingIdc == 1) {
                        // MMR
                        int mmrOrderMinus1 = r.readBits(2);
                        if (mmrOrderMinus1 > 2) return null;
                        if (coefDataType == 0) r.readSe();
                        r.readBitsLong(coefLen);
                        int orders = mmrOrderMinus1 + 1;
                        for (int j = 0; j < orders; j++) {
                            for (int k = 0; k < 7; k++) {
                                if (coefDataType == 0) r.readSe();
                                r.readBitsLong(coefLen);
                            }
                        }
                    } else {
                        return null;
                    }
                }
            }
            int curvesBitEnd = r.bitPos();

            boolean isFel = false;
            if (origUseNlq) {
                boolean allMel = true;
                for (int c = 0; c < 3; c++) {
                    int nlqOffset = r.readBits(elBitDepth);
                    long vdrInMaxInt = coefDataType == 0 ? r.readUe() : 1L;
                    long vdrInMax = r.readBitsLong(coefLen);
                    long dzSlopeInt = 0L;
                    long dzSlope = 0L;
                    long dzThreshInt = 0L;
                    long dzThresh = 0L;
                    if (nlqMethodIdc == 0) {
                        if (coefDataType == 0) dzSlopeInt = r.readUe();
                        dzSlope = r.readBitsLong(coefLen);
                        if (coefDataType == 0) dzThreshInt = r.readUe();
                        dzThresh = r.readBitsLong(coefLen);
                    }
                    if (nlqOffset != 0
                            || vdrInMaxInt != 1L
                            || vdrInMax != 0L
                            || dzSlopeInt != 0L
                            || dzSlope != 0L
                            || dzThreshInt != 0L
                            || dzThresh != 0L) {
                        allMel = false;
                    }
                }
                isFel = !allMel;
            }

            // Write Profile 8.1 rpu_data_mapping (without NLQ):
            w.writeUe(vdrRpuId);
            w.writeUe(mappingColorSpace);
            w.writeUe(mappingChromaFormatIdc);
            if (isFel) {
                int maxPivot = (1 << blBitDepth) - 1;
                for (int c = 0; c < 3; c++) {
                    w.writeUe(0); // num_pivots_minus2 = 0
                    w.writeBits(blBitDepth, 0);
                    w.writeBits(blBitDepth, maxPivot);
                }
                w.writeUe(0); // num_x_partitions_minus1 = 0
                w.writeUe(0); // num_y_partitions_minus1 = 0
                for (int c = 0; c < 3; c++) {
                    w.writeUe(0); // DoviMappingMethod::Polynomial
                    w.writeUe(0); // poly_order_minus1 = 0
                    w.writeBit(false); // linear_interp_flag = false
                    // coef[0] = 0.0, coef[1] = 1.0 (identity mapping)
                    if (coefDataType == 0) {
                        w.writeSe(0L);
                        w.writeBitsLong(coefLen, 0L);
                        w.writeSe(1L);
                        w.writeBitsLong(coefLen, 0L);
                    } else {
                        w.writeBitsLong(32, 0L);
                        w.writeBitsLong(32, Float.floatToRawIntBits(1.0f) & 0xFFFFFFFFL);
                    }
                }
            } else {
                for (int c = 0; c < 3; c++) {
                    w.writeUe(numPivotsMinus2[c]);
                    for (int delta : pivotDeltas[c]) {
                        w.writeBits(blBitDepth, delta);
                    }
                }
                w.writeUe(0); // num_x_partitions_minus1 = 0
                w.writeUe(0); // num_y_partitions_minus1 = 0
                w.copyBitsFrom(rbsp, curvesBitStart, curvesBitEnd - curvesBitStart);
            }
        }

        if (dmMetadataPresent) {
            long affectedDmId = r.readUe();
            long currentDmId = r.readUe();
            long sceneRefreshFlag = r.readUe();
            w.writeUe(affectedDmId);
            w.writeUe(currentDmId);
            w.writeUe(sceneRefreshFlag);

            if (reservedZero3Bits == 0) {
                // Replace matrix & offsets with normalized Profile 8.1 BT.2020 coefficients
                for (int i = 0; i < 9; i++) {
                    r.readBits(16);
                    w.writeBits(16, P81_YCC_TO_RGB_COEF[i] & 0xFFFF);
                }
                for (int i = 0; i < 3; i++) {
                    r.readBitsLong(32);
                    w.writeBitsLong(32, P81_YCC_TO_RGB_OFFSET[i]);
                }
                for (int i = 0; i < 9; i++) {
                    r.readBits(16);
                    w.writeBits(16, P81_RGB_TO_LMS_COEF[i] & 0xFFFF);
                }
                // Copy signal_eotf (16), param0 (16), param1 (16), param2 (32), bit_depth (5)
                int eotfStart = r.bitPos();
                r.skipBits(16 + 16 + 16 + 32 + 5);
                w.copyBitsFrom(rbsp, eotfStart, 16 + 16 + 16 + 32 + 5);
                // Force signal_color_space = 0 for Profile 8.1
                r.readBits(2);
                w.writeBits(2, 0);
                // Copy signal_chroma_format (2), full_range (2), min_pq (12), max_pq (12), diag
                // (10)
                int pqStart = r.bitPos();
                r.skipBits(2 + 2 + 12 + 12 + 10);
                w.copyBitsFrom(rbsp, pqStart, 2 + 2 + 12 + 12 + 10);
            }

            // Copy CMv2.9 (v1) extension blocks across byte alignment
            copyExtBlocks(r, w, rbsp);

            // Copy optional CMv4.0 (v2) extension blocks if non-zero bits remain before CRC32
            if (r.hasNonZeroBitsRemaining() && r.bitsLeft() >= 12) {
                copyExtBlocks(r, w, rbsp);
            }
        }

        // Preserve any remaining non-alignment extension bits if present
        while (!r.isByteAligned()) {
            if (r.readBit()) {
                return null; // rpu_alignment_zero_bit must be 0
            }
        }
        if (r.bitsLeft() > 0) {
            int remBits = r.bitsLeft();
            int remStart = r.bitPos();
            r.skipBits(remBits);
            w.copyBitsFrom(rbsp, remStart, remBits);
        }

        w.alignToByte();
        byte[] payload = w.toByteArray();
        int crc = computeCrc32Mpeg2(payload, 1, payload.length - 1);

        byte[] finalRbsp = new byte[payload.length + 5 + trailingZeroes];
        System.arraycopy(payload, 0, finalRbsp, 0, payload.length);
        int pos = payload.length;
        finalRbsp[pos++] = (byte) ((crc >>> 24) & 0xFF);
        finalRbsp[pos++] = (byte) ((crc >>> 16) & 0xFF);
        finalRbsp[pos++] = (byte) ((crc >>> 8) & 0xFF);
        finalRbsp[pos++] = (byte) (crc & 0xFF);
        finalRbsp[pos] = (byte) RPU_TERMINATOR;
        return finalRbsp;
    }

    private static void copyExtBlocks(BitReader r, BitWriter w, byte[] src) {
        long numBlocks = r.readUe();
        if (numBlocks > 256) throw new IllegalArgumentException("Too many RPU ext blocks");
        w.writeUe(numBlocks);
        while (!r.isByteAligned()) {
            if (r.readBit()) throw new IllegalArgumentException("Non-zero ext align bit");
        }
        w.alignToByte();
        for (int i = 0; i < (int) numBlocks; i++) {
            long extLenBytes = r.readUe();
            if (extLenBytes > 1024 || extLenBytes * 8L > r.bitsLeft() - 8) {
                throw new IllegalArgumentException("Invalid ext_block_length");
            }
            int level = r.readBits(8);
            w.writeUe(extLenBytes);
            w.writeBits(8, level);
            int payloadBits = (int) extLenBytes * 8;
            int startBit = r.bitPos();
            r.skipBits(payloadBits);
            w.copyBitsFrom(src, startBit, payloadBits);
        }
    }

    private static final class BitReader {
        private final byte[] data;
        private final int limitBits;
        private int bitPos;

        BitReader(byte[] data, int limitBits) {
            this.data = data;
            this.limitBits = limitBits;
        }

        int bitPos() {
            return bitPos;
        }

        int bitsLeft() {
            return limitBits - bitPos;
        }

        boolean isByteAligned() {
            return (bitPos & 7) == 0;
        }

        boolean hasNonZeroBitsRemaining() {
            for (int p = bitPos; p < limitBits; p++) {
                if (((data[p >>> 3] >>> (7 - (p & 7))) & 1) != 0) {
                    return true;
                }
            }
            return false;
        }

        void skipBits(int n) {
            if (n < 0 || bitPos + n > limitBits) {
                throw new IndexOutOfBoundsException("RPU bitstream truncated");
            }
            bitPos += n;
        }

        boolean readBit() {
            if (bitPos >= limitBits) {
                throw new IndexOutOfBoundsException("RPU bitstream EOF");
            }
            int b = (data[bitPos >>> 3] >>> (7 - (bitPos & 7))) & 1;
            bitPos++;
            return b != 0;
        }

        int readBits(int n) {
            if (n == 0) return 0;
            if (n < 0 || n > 31 || bitPos + n > limitBits) {
                throw new IndexOutOfBoundsException("Invalid readBits(" + n + ")");
            }
            int val = 0;
            for (int i = 0; i < n; i++) {
                val = (val << 1) | ((data[bitPos >>> 3] >>> (7 - (bitPos & 7))) & 1);
                bitPos++;
            }
            return val;
        }

        long readBitsLong(int n) {
            if (n == 0) return 0L;
            if (n < 0 || n > 64 || bitPos + n > limitBits) {
                throw new IndexOutOfBoundsException("Invalid readBitsLong(" + n + ")");
            }
            long val = 0L;
            for (int i = 0; i < n; i++) {
                val = (val << 1) | ((data[bitPos >>> 3] >>> (7 - (bitPos & 7))) & 1L);
                bitPos++;
            }
            return val;
        }

        long readUe() {
            int leadingZeroes = 0;
            while (!readBit()) {
                leadingZeroes++;
                if (leadingZeroes > 32) {
                    throw new IllegalArgumentException("Exp-Golomb overflow");
                }
            }
            if (leadingZeroes == 0) return 0L;
            return ((1L << leadingZeroes) - 1L) + readBitsLong(leadingZeroes);
        }

        long readSe() {
            long codeNum = readUe();
            long mag = (codeNum + 1L) >>> 1;
            return (codeNum & 1L) == 0L ? -mag : mag;
        }
    }

    private static final class BitWriter {
        private byte[] buf;
        private int bitPos;

        BitWriter(int initialBytes) {
            this.buf = new byte[Math.max(64, initialBytes)];
        }

        private void ensureBits(int extraBits) {
            int neededBytes = (bitPos + extraBits + 7) >>> 3;
            if (neededBytes > buf.length) {
                buf = Arrays.copyOf(buf, Math.max(neededBytes, buf.length * 2));
            }
        }

        void writeBit(boolean b) {
            ensureBits(1);
            if (b) {
                buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
            }
            bitPos++;
        }

        void writeBits(int n, int value) {
            if (n <= 0) return;
            ensureBits(n);
            for (int i = n - 1; i >= 0; i--) {
                if (((value >>> i) & 1) != 0) {
                    buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                }
                bitPos++;
            }
        }

        void writeBitsLong(int n, long value) {
            if (n <= 0) return;
            ensureBits(n);
            for (int i = n - 1; i >= 0; i--) {
                if (((value >>> i) & 1L) != 0L) {
                    buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                }
                bitPos++;
            }
        }

        void writeUe(long val) {
            if (val < 0) throw new IllegalArgumentException("Negative UE value");
            long code = val + 1L;
            int bits = 63 - Long.numberOfLeadingZeros(code);
            for (int i = 0; i < bits; i++) {
                writeBit(false);
            }
            writeBit(true);
            if (bits > 0) {
                writeBitsLong(bits, code - (1L << bits));
            }
        }

        void writeSe(long val) {
            long codeNum = val <= 0L ? (-2L * val) : (2L * val - 1L);
            writeUe(codeNum);
        }

        void copyBitsFrom(byte[] src, int srcBitStart, int numBits) {
            ensureBits(numBits);
            for (int i = 0; i < numBits; i++) {
                int sp = srcBitStart + i;
                if (((src[sp >>> 3] >>> (7 - (sp & 7))) & 1) != 0) {
                    buf[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                }
                bitPos++;
            }
        }

        void alignToByte() {
            int rem = bitPos & 7;
            if (rem != 0) {
                ensureBits(8 - rem);
                bitPos += (8 - rem);
            }
        }

        byte[] toByteArray() {
            int byteLen = (bitPos + 7) >>> 3;
            return Arrays.copyOf(buf, byteLen);
        }
    }
}
