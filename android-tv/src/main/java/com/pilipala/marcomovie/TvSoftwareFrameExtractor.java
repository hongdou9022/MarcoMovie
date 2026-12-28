// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Software-only single-I-frame thumbnail extractor backed by {@link MediaExtractor} + explicit
 * software {@link MediaCodec} ({@code c2.android.*} / {@code OMX.google.*}).
 *
 * <p>Many Android TV SoCs expose only a single 4K/10-bit hardware VPU decoder slot, which is held
 * by the active main player during playback. Using an explicit software codec avoids hardware VPU
 * contention completely and decodes a single sync keyframe straight into a compact {@code 256x144}
 * {@link Bitmap.Config#RGB_565} thumbnail (~72 KiB RAM).
 */
final class TvSoftwareFrameExtractor {
    interface CancelledCheck {
        boolean isCancelled();
    }

    private static final int MAX_INPUT_PACKETS = 40;
    private static final int MAX_DEQUEUE_POLLS = 140;
    private static final long DECODE_BUDGET_MS = 2200L;
    private static final long DEQUEUE_TIMEOUT_US = 15_000L;

    private TvSoftwareFrameExtractor() {}

    static boolean isSoftwareCodecName(String name) {
        if (name == null || name.isEmpty()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith("c2.android.")
                || lower.startsWith("omx.google.")
                || lower.contains(".sw.")
                || lower.contains(".soft.");
    }

    static int[] computeTargetSize(int srcW, int srcH, int maxW, int maxH) {
        if (srcW <= 0 || srcH <= 0 || maxW <= 0 || maxH <= 0) {
            return new int[] {Math.max(1, maxW), Math.max(1, maxH)};
        }
        float scale = Math.min(1f, Math.min((float) maxW / srcW, (float) maxH / srcH));
        int dstW = Math.max(2, Math.round(srcW * scale));
        int dstH = Math.max(2, Math.round(srcH * scale));
        return new int[] {dstW, dstH};
    }

    static int yuvToRgb(int y, int u, int v) {
        int c = y - 16;
        if (c < 0) c = 0;
        int d = u - 128;
        int e = v - 128;
        int r = (298 * c + 409 * e + 128) >> 8;
        int g = (298 * c - 100 * d - 208 * e + 128) >> 8;
        int b = (298 * c + 516 * d + 128) >> 8;
        if (r < 0) r = 0;
        else if (r > 255) r = 255;
        if (g < 0) g = 0;
        else if (g > 255) g = 255;
        if (b < 0) b = 0;
        else if (b > 255) b = 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /**
     * Pure-JVM testable stride-aware YUV420-to-ARGB downsampler matching Android's {@code
     * ImageFormat.YUV_420_888} plane layout (I420 / NV12 / NV21).
     */
    static int[] convertYuv420PlanesToRgb(
            byte[] yPlane,
            int yRowStride,
            int yPixelStride,
            byte[] uPlane,
            int uRowStride,
            int uPixelStride,
            byte[] vPlane,
            int vRowStride,
            int vPixelStride,
            int cropLeft,
            int cropTop,
            int cropW,
            int cropH,
            int dstW,
            int dstH) {
        if (yPlane == null || uPlane == null || vPlane == null) return null;
        if (cropW <= 0 || cropH <= 0 || dstW <= 0 || dstH <= 0) return null;
        int[] pixels = new int[dstW * dstH];
        for (int dy = 0; dy < dstH; dy++) {
            int sy = cropTop + (int) (((long) dy * cropH) / dstH);
            int chromaY = sy >> 1;
            int yRowOff = sy * yRowStride;
            int uRowOff = chromaY * uRowStride;
            int vRowOff = chromaY * vRowStride;
            int outRow = dy * dstW;
            for (int dx = 0; dx < dstW; dx++) {
                int sx = cropLeft + (int) (((long) dx * cropW) / dstW);
                int chromaX = sx >> 1;
                int yIdx = yRowOff + sx * yPixelStride;
                int uIdx = uRowOff + chromaX * uPixelStride;
                int vIdx = vRowOff + chromaX * vPixelStride;
                if (yIdx < 0
                        || yIdx >= yPlane.length
                        || uIdx < 0
                        || uIdx >= uPlane.length
                        || vIdx < 0
                        || vIdx >= vPlane.length) {
                    pixels[outRow + dx] = 0xFF000000;
                    continue;
                }
                pixels[outRow + dx] =
                        yuvToRgb(yPlane[yIdx] & 0xFF, uPlane[uIdx] & 0xFF, vPlane[vIdx] & 0xFF);
            }
        }
        return pixels;
    }

    static Bitmap decodeFromDataSource(
            MediaDataSource source, long timeUs, int maxW, int maxH, CancelledCheck cancelled) {
        if (source == null || isCancelled(cancelled)) return null;
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(source);
            return decodeSelectedVideoTrack(extractor, timeUs, maxW, maxH, cancelled);
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                extractor.release();
            } catch (Throwable ignored) {
            }
        }
    }

    static Bitmap decodeFromLocalFile(
            Context app,
            String address,
            long timeUs,
            int maxW,
            int maxH,
            CancelledCheck cancelled) {
        if (address == null || address.isEmpty() || isCancelled(cancelled)) return null;
        MediaExtractor extractor = new MediaExtractor();
        try {
            Uri uri = Uri.parse(address);
            if (uri.getScheme() == null) {
                extractor.setDataSource(address);
            } else if ("file".equalsIgnoreCase(uri.getScheme())) {
                extractor.setDataSource(uri.getPath());
            } else if (app != null) {
                extractor.setDataSource(app, uri, null);
            } else {
                return null;
            }
            return decodeSelectedVideoTrack(extractor, timeUs, maxW, maxH, cancelled);
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                extractor.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Bitmap decodeSelectedVideoTrack(
            MediaExtractor extractor, long timeUs, int maxW, int maxH, CancelledCheck cancelled)
            throws IOException {
        int trackIndex = -1;
        MediaFormat videoFormat = null;
        String mime = null;
        int trackCount = extractor.getTrackCount();
        for (int i = 0; i < trackCount; i++) {
            MediaFormat fmt = extractor.getTrackFormat(i);
            String m = fmt.getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith("video/")) {
                trackIndex = i;
                videoFormat = fmt;
                mime = m;
                break;
            }
        }
        if (trackIndex < 0 || videoFormat == null || mime == null) return null;

        String codecName = findSoftwareDecoderName(mime);
        if (codecName == null) return null;

        extractor.selectTrack(trackIndex);
        if (timeUs >= 0L) {
            extractor.seekTo(timeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
        }

        int rotation = 0;
        if (videoFormat.containsKey(MediaFormat.KEY_ROTATION)) {
            try {
                rotation = videoFormat.getInteger(MediaFormat.KEY_ROTATION);
            } catch (Exception ignored) {
            }
        }
        videoFormat.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);

        MediaCodec codec = MediaCodec.createByCodecName(codecName);
        boolean started = false;
        try {
            try {
                codec.configure(videoFormat, null, null, 0);
            } catch (RuntimeException flexRejected) {
                // Legacy OMX.google.* decoders on Android 6–9 may reject COLOR_FormatYUV420Flexible
                // when configured explicitly. Retry once letting the codec choose its default YUV.
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
                videoFormat = extractor.getTrackFormat(trackIndex);
                codec = MediaCodec.createByCodecName(codecName);
                codec.configure(videoFormat, null, null, 0);
            }
            codec.start();
            started = true;

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            int packetsQueued = 0;
            long deadline = SystemClock.uptimeMillis() + DECODE_BUDGET_MS;

            for (int poll = 0; poll < MAX_DEQUEUE_POLLS; poll++) {
                if (isCancelled(cancelled) || SystemClock.uptimeMillis() > deadline) {
                    return null;
                }
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10_000L);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        if (inBuf == null) {
                            codec.queueInputBuffer(
                                    inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            inBuf.clear();
                            int sampleSize = extractor.readSampleData(inBuf, 0);
                            if (sampleSize < 0 || packetsQueued >= MAX_INPUT_PACKETS) {
                                codec.queueInputBuffer(
                                        inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                long pts = Math.max(0L, extractor.getSampleTime());
                                int sampleFlags = extractor.getSampleFlags();
                                int codecFlags =
                                        (sampleFlags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                                ? MediaCodec.BUFFER_FLAG_KEY_FRAME
                                                : 0;
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, codecFlags);
                                extractor.advance();
                                packetsQueued++;
                            }
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US);
                if (outIdx >= 0) {
                    boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    Bitmap result = null;
                    if (!config && info.size > 0) {
                        result = extractFrameBitmap(codec, outIdx, maxW, maxH, rotation);
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if (result != null) return result;
                    if (eos) return null;
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                    // Allow queued frames in the software decoder pipeline to flush.
                    if (SystemClock.uptimeMillis() > deadline) return null;
                }
            }
            return null;
        } finally {
            if (started) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
            }
            try {
                codec.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Bitmap extractFrameBitmap(
            MediaCodec codec, int outIdx, int maxW, int maxH, int rotation) {
        Bitmap bmp = null;
        try {
            Image image = codec.getOutputImage(outIdx);
            if (image != null) {
                try {
                    bmp = imageToThumbnail(image, maxW, maxH);
                } finally {
                    image.close();
                }
            }
        } catch (Throwable ignored) {
        }
        if (bmp == null) {
            try {
                ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                MediaFormat outFmt = codec.getOutputFormat();
                if (outBuf != null && outFmt != null) {
                    bmp = bufferToThumbnail(outBuf, outFmt, maxW, maxH);
                }
            } catch (Throwable ignored) {
            }
        }
        if (bmp == null) return null;
        if (rotation == 90 || rotation == 180 || rotation == 270) {
            Matrix m = new Matrix();
            m.postRotate(rotation);
            Bitmap rotated =
                    Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) bmp.recycle();
            return rotated;
        }
        return bmp;
    }

    private static Bitmap imageToThumbnail(Image image, int maxW, int maxH) {
        if (image.getFormat() != ImageFormat.YUV_420_888) return null;
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) return null;
        Rect crop = image.getCropRect();
        int cropLeft = crop != null ? Math.max(0, crop.left) : 0;
        int cropTop = crop != null ? Math.max(0, crop.top) : 0;
        int cropW = crop != null && crop.width() > 0 ? crop.width() : image.getWidth();
        int cropH = crop != null && crop.height() > 0 ? crop.height() : image.getHeight();
        if (cropW <= 0 || cropH <= 0) return null;

        int[] dst = computeTargetSize(cropW, cropH, maxW, maxH);
        int dstW = dst[0];
        int dstH = dst[1];

        ByteBuffer yBuf = planes[0].getBuffer();
        ByteBuffer uBuf = planes[1].getBuffer();
        ByteBuffer vBuf = planes[2].getBuffer();
        int yRowStride = planes[0].getRowStride();
        int yPixelStride = planes[0].getPixelStride();
        int uRowStride = planes[1].getRowStride();
        int uPixelStride = planes[1].getPixelStride();
        int vRowStride = planes[2].getRowStride();
        int vPixelStride = planes[2].getPixelStride();
        int yLim = yBuf.limit();
        int uLim = uBuf.limit();
        int vLim = vBuf.limit();

        int[] pixels = new int[dstW * dstH];
        for (int dy = 0; dy < dstH; dy++) {
            int sy = cropTop + (int) (((long) dy * cropH) / dstH);
            int chromaY = sy >> 1;
            int yRowOff = sy * yRowStride;
            int uRowOff = chromaY * uRowStride;
            int vRowOff = chromaY * vRowStride;
            int outRow = dy * dstW;
            for (int dx = 0; dx < dstW; dx++) {
                int sx = cropLeft + (int) (((long) dx * cropW) / dstW);
                int chromaX = sx >> 1;
                int yIdx = yRowOff + sx * yPixelStride;
                int uIdx = uRowOff + chromaX * uPixelStride;
                int vIdx = vRowOff + chromaX * vPixelStride;
                if (yIdx < 0
                        || yIdx >= yLim
                        || uIdx < 0
                        || uIdx >= uLim
                        || vIdx < 0
                        || vIdx >= vLim) {
                    pixels[outRow + dx] = 0xFF000000;
                    continue;
                }
                pixels[outRow + dx] =
                        yuvToRgb(
                                yBuf.get(yIdx) & 0xFF,
                                uBuf.get(uIdx) & 0xFF,
                                vBuf.get(vIdx) & 0xFF);
            }
        }
        return Bitmap.createBitmap(pixels, dstW, dstH, Bitmap.Config.RGB_565);
    }

    private static Bitmap bufferToThumbnail(ByteBuffer buf, MediaFormat fmt, int maxW, int maxH) {
        int width =
                fmt.containsKey(MediaFormat.KEY_WIDTH) ? fmt.getInteger(MediaFormat.KEY_WIDTH) : 0;
        int height =
                fmt.containsKey(MediaFormat.KEY_HEIGHT)
                        ? fmt.getInteger(MediaFormat.KEY_HEIGHT)
                        : 0;
        if (width <= 0 || height <= 0) return null;
        int stride =
                fmt.containsKey(MediaFormat.KEY_STRIDE)
                        ? fmt.getInteger(MediaFormat.KEY_STRIDE)
                        : width;
        int sliceH =
                fmt.containsKey(MediaFormat.KEY_SLICE_HEIGHT)
                        ? fmt.getInteger(MediaFormat.KEY_SLICE_HEIGHT)
                        : height;
        if (stride < width) stride = width;
        if (sliceH < height) sliceH = height;
        int colorFormat =
                fmt.containsKey(MediaFormat.KEY_COLOR_FORMAT)
                        ? fmt.getInteger(MediaFormat.KEY_COLOR_FORMAT)
                        : MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar;
        boolean semiPlanar =
                colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                        || colorFormat
                                == MediaCodecInfo.CodecCapabilities
                                        .COLOR_FormatYUV420PackedSemiPlanar;

        int[] dst = computeTargetSize(width, height, maxW, maxH);
        int dstW = dst[0];
        int dstH = dst[1];
        int ySize = stride * sliceH;
        int uvSize = (stride / 2) * (sliceH / 2);
        int lim = buf.limit();
        int base = buf.position();
        if (base + ySize + uvSize * 2 > lim) return null;

        int[] pixels = new int[dstW * dstH];
        for (int dy = 0; dy < dstH; dy++) {
            int sy = (int) (((long) dy * height) / dstH);
            int cy = sy >> 1;
            int yRow = base + sy * stride;
            int outRow = dy * dstW;
            for (int dx = 0; dx < dstW; dx++) {
                int sx = (int) (((long) dx * width) / dstW);
                int cx = sx >> 1;
                int yVal = buf.get(yRow + sx) & 0xFF;
                int uVal;
                int vVal;
                if (semiPlanar) {
                    int uvOff = base + ySize + cy * stride + (cx << 1);
                    uVal = buf.get(uvOff) & 0xFF;
                    vVal = buf.get(uvOff + 1) & 0xFF;
                } else {
                    int uOff = base + ySize + cy * (stride / 2) + cx;
                    int vOff = base + ySize + uvSize + cy * (stride / 2) + cx;
                    uVal = buf.get(uOff) & 0xFF;
                    vVal = buf.get(vOff) & 0xFF;
                }
                pixels[outRow + dx] = yuvToRgb(yVal, uVal, vVal);
            }
        }
        return Bitmap.createBitmap(pixels, dstW, dstH, Bitmap.Config.RGB_565);
    }

    private static String findSoftwareDecoderName(String mime) {
        if (mime == null || mime.isEmpty()) return null;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            String fallback = null;
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                boolean supported = false;
                for (String type : info.getSupportedTypes()) {
                    if (mime.equalsIgnoreCase(type)) {
                        supported = true;
                        break;
                    }
                }
                if (!supported) continue;
                String name = info.getName();
                boolean sw = isSoftwareCodecName(name);
                if (!sw && Build.VERSION.SDK_INT >= 29) {
                    sw = info.isSoftwareOnly() && !info.isHardwareAccelerated();
                }
                if (!sw) continue;
                // Prefer Google/Android C2 or OMX software decoders.
                if (name.toLowerCase(Locale.ROOT).startsWith("c2.android.")) return name;
                if (fallback == null) fallback = name;
            }
            return fallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isCancelled(CancelledCheck check) {
        return check != null && check.isCancelled();
    }
}
