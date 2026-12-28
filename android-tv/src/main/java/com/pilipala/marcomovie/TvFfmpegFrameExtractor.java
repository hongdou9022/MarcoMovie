// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.Closeable;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;

/**
 * Pure-CPU FFmpeg 7.1 single-keyframe thumbnail extractor backed by the app's already-bundled
 * {@code libavformat.so}, {@code libavcodec.so}, {@code libavutil.so}, and {@code libswscale.so}.
 *
 * <p>Avoids Android TV hardware VPU contention completely, decodes 4K / 10-bit HEVC / H.264 / AV1 /
 * VP9 / MKV / MP4 / MPEG-TS / fMP4 cleanly, and scales straight into compact {@link
 * Bitmap.Config#RGB_565} thumbnails via SIMD {@code libswscale}.
 */
final class TvFfmpegFrameExtractor {
    interface CancelledCheck {
        boolean isCancelled();
    }

    /** Callback interface invoked from native {@code AVIOContext} on the calling worker thread. */
    interface ReadCallback {
        int readAt(long offset, byte[] buf, int maxLen);

        boolean isCancelled();
    }

    static final int DEFAULT_MAX_W = 256;
    static final int DEFAULT_MAX_H = 144;
    private static final int MAX_MEMORY_DECODE_BYTES = 4 * 1024 * 1024;

    private static final boolean AVAILABLE = loadNative();

    private TvFfmpegFrameExtractor() {}

    private static boolean loadNative() {
        try {
            // Load FFmpeg transitive dependencies in topological order for Android 6–7 linker
            // compatibility (libavcodec.so has DT_NEEDED libswresample.so and libavutil.so).
            System.loadLibrary("avutil");
            System.loadLibrary("swresample");
            System.loadLibrary("swscale");
            System.loadLibrary("avcodec");
            System.loadLibrary("avformat");
            System.loadLibrary("marco_preview_ffmpeg");
            boolean ok = nativeAbiCheck() == 1;
            try {
                if (android.util.Log.isLoggable("MarcoSeekPerf", android.util.Log.DEBUG)) {
                    android.util.Log.d("MarcoSeekPerf", "ffmpeg_native_init ok=" + ok);
                }
            } catch (Throwable ignored) {
            }
            return ok;
        } catch (Throwable err) {
            try {
                if (android.util.Log.isLoggable("MarcoSeekPerf", android.util.Log.DEBUG)) {
                    android.util.Log.d(
                            "MarcoSeekPerf",
                            "ffmpeg_native_init err=" + err.getClass().getSimpleName());
                }
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    static boolean isAvailable() {
        return AVAILABLE;
    }

    static int normalizeRotation(int deg) {
        int r = deg % 360;
        if (r < 0) r += 360;
        if (r >= 45 && r < 135) return 90;
        if (r >= 135 && r < 225) return 180;
        if (r >= 225 && r < 315) return 270;
        return 0;
    }

    static int rgb565BufferBytes(int maxW, int maxH) {
        if (maxW <= 0 || maxH <= 0) return 0;
        long total = (long) maxW * (long) maxH * 2L;
        if (total <= 0L || total > 4L * 1024L * 1024L) return 0;
        return (int) total;
    }

    /**
     * Persistent warm FFmpeg demuxer + pure-CPU software decoder session for one seekable episode.
     * Single-threaded (used exclusively on the preview worker thread).
     */
    static final class Session implements Closeable {
        private long handle;
        private final int maxW;
        private final int maxH;
        private final int[] outDims = new int[3];
        private final byte[] rgbBuf;
        private final Closeable backingCloseable;
        private final CancelledCheck[] cancelHolder;
        private final IOException[] lastIoErrorHolder;
        private boolean closed;

        private Session(
                long handle,
                int maxW,
                int maxH,
                Closeable backingCloseable,
                CancelledCheck[] cancelHolder,
                IOException[] lastIoErrorHolder) {
            this.handle = handle;
            this.maxW = maxW;
            this.maxH = maxH;
            this.rgbBuf = new byte[rgb565BufferBytes(maxW, maxH)];
            this.backingCloseable = backingCloseable;
            this.cancelHolder = cancelHolder;
            this.lastIoErrorHolder = lastIoErrorHolder;
        }

        boolean isOpen() {
            return !closed && handle != 0L;
        }

        void setCancelCheck(CancelledCheck check) {
            cancelHolder[0] = check;
        }

        /**
         * Decodes the sync keyframe nearest to {@code timeUs}. Returns {@code null} on clean
         * cancel or non-I/O decode miss; throws {@link IOException} on I/O error, fatal seek
         * failure, or poisoned deferred-index cancel so caller tears down and reopens cleanly.
         */
        Bitmap decodeAt(long timeUs, CancelledCheck check) throws IOException {
            if (closed || handle == 0L) throw new IOException("FFmpeg preview session closed");
            cancelHolder[0] = check;
            if (lastIoErrorHolder != null) lastIoErrorHolder[0] = null;
            if (check != null && check.isCancelled()) return null;
            int status =
                    nativeDecodeFrame(handle, Math.max(0L, timeUs), maxW, maxH, outDims, rgbBuf);
            if (status == 1) {
                return buildBitmapFromRgb565(rgbBuf, outDims[0], outDims[1], outDims[2]);
            }
            IOException ioErr = lastIoErrorHolder != null ? lastIoErrorHolder[0] : null;
            if (status == -4) {
                throw new IOException("FFmpeg preview index interrupted");
            }
            if (ioErr != null && (check == null || !check.isCancelled())) {
                throw ioErr;
            }
            if (status == 0) {
                return null; // cancelled
            }
            if (status == -2) {
                throw ioErr != null ? ioErr : new IOException("FFmpeg preview seek failed");
            }
            return null;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            long h = handle;
            handle = 0L;
            if (h != 0L) {
                try {
                    nativeCloseSession(h);
                } catch (Throwable ignored) {
                }
            }
            if (backingCloseable != null) {
                try {
                    backingCloseable.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    static Session openRangeFile(
            TvPreviewRangeFile rangeFile, int maxW, int maxH, CancelledCheck initialCancel)
            throws IOException {
        if (!AVAILABLE || rangeFile == null) return null;
        if (initialCancel != null && initialCancel.isCancelled()) return null;
        long totalSize = rangeFile.size();
        if (totalSize <= 0L) return null;

        final CancelledCheck[] holder = new CancelledCheck[] {initialCancel};
        final IOException[] lastIoError = new IOException[1];
        ReadCallback cb =
                new ReadCallback() {
                    @Override
                    public int readAt(long offset, byte[] buf, int maxLen) {
                        CancelledCheck c = holder[0];
                        if (c != null && c.isCancelled()) return -1;
                        try {
                            int n = rangeFile.read(offset, buf, 0, maxLen);
                            return n < 0 ? 0 : n;
                        } catch (IOException e) {
                            lastIoError[0] = e;
                            return -1;
                        }
                    }

                    @Override
                    public boolean isCancelled() {
                        CancelledCheck c = holder[0];
                        return c != null && c.isCancelled();
                    }
                };

        long handle = nativeOpenSession(cb, totalSize);
        if (handle == 0L) {
            if (lastIoError[0] != null && (initialCancel == null || !initialCancel.isCancelled())) {
                throw lastIoError[0];
            }
            return null;
        }
        return new Session(handle, maxW, maxH, null, holder, lastIoError);
    }

    static Session openLocalFile(
            Context app, String address, int maxW, int maxH, CancelledCheck initialCancel) {
        if (!AVAILABLE || address == null || address.isEmpty()) return null;
        if (initialCancel != null && initialCancel.isCancelled()) return null;
        Uri uri = Uri.parse(address);
        String scheme = uri.getScheme();
        if (scheme == null || "file".equalsIgnoreCase(scheme)) {
            String path = scheme == null ? address : uri.getPath();
            if (path == null || path.isEmpty()) return null;
            RandomAccessFile raf = null;
            try {
                raf = new RandomAccessFile(path, "r");
                long fileSize = raf.length();
                if (fileSize <= 0L) {
                    raf.close();
                    return null;
                }
                final RandomAccessFile f = raf;
                final CancelledCheck[] holder = new CancelledCheck[] {initialCancel};
                ReadCallback cb =
                        new ReadCallback() {
                            @Override
                            public int readAt(long offset, byte[] buf, int maxLen) {
                                CancelledCheck c = holder[0];
                                if (c != null && c.isCancelled()) return -1;
                                try {
                                    f.seek(offset);
                                    int n = f.read(buf, 0, maxLen);
                                    return n < 0 ? 0 : n;
                                } catch (IOException e) {
                                    return -1;
                                }
                            }

                            @Override
                            public boolean isCancelled() {
                                CancelledCheck c = holder[0];
                                return c != null && c.isCancelled();
                            }
                        };
                long handle = nativeOpenSession(cb, fileSize);
                if (handle == 0L) {
                    raf.close();
                    return null;
                }
                return new Session(handle, maxW, maxH, raf, holder, null);
            } catch (Throwable ignored) {
                if (raf != null) {
                    try {
                        raf.close();
                    } catch (IOException ignoredClose) {
                    }
                }
                return null;
            }
        }
        if ("content".equalsIgnoreCase(scheme) && app != null) {
            ParcelFileDescriptor pfd = null;
            FileInputStream fis = null;
            try {
                pfd = app.getContentResolver().openFileDescriptor(uri, "r");
                if (pfd == null) return null;
                fis = new FileInputStream(pfd.getFileDescriptor());
                java.nio.channels.FileChannel ch = fis.getChannel();
                long fileSize = ch.size();
                if (fileSize <= 0L) {
                    fis.close();
                    pfd.close();
                    return null;
                }
                final java.nio.channels.FileChannel channel = ch;
                final FileInputStream closeFis = fis;
                final ParcelFileDescriptor closePfd = pfd;
                final CancelledCheck[] holder = new CancelledCheck[] {initialCancel};
                ReadCallback cb =
                        new ReadCallback() {
                            @Override
                            public int readAt(long offset, byte[] buf, int maxLen) {
                                CancelledCheck c = holder[0];
                                if (c != null && c.isCancelled()) return -1;
                                try {
                                    int n = channel.read(ByteBuffer.wrap(buf, 0, maxLen), offset);
                                    return n < 0 ? 0 : n;
                                } catch (IOException e) {
                                    return -1;
                                }
                            }

                            @Override
                            public boolean isCancelled() {
                                CancelledCheck c = holder[0];
                                return c != null && c.isCancelled();
                            }
                        };
                long handle = nativeOpenSession(cb, fileSize);
                if (handle == 0L) {
                    fis.close();
                    pfd.close();
                    return null;
                }
                Closeable closer =
                        () -> {
                            try {
                                closeFis.close();
                            } catch (IOException ignored) {
                            }
                            try {
                                closePfd.close();
                            } catch (IOException ignored) {
                            }
                        };
                return new Session(handle, maxW, maxH, closer, holder, null);
            } catch (Throwable ignored) {
                if (fis != null) {
                    try {
                        fis.close();
                    } catch (IOException ignoredClose) {
                    }
                }
                if (pfd != null) {
                    try {
                        pfd.close();
                    } catch (IOException ignoredClose) {
                    }
                }
                return null;
            }
        }
        return null;
    }

    /** Decodes the first keyframe from an in-memory MPEG-TS or fMP4 segment buffer. */
    static Bitmap decodeMemory(byte[] mediaBytes, int offset, int length, int maxW, int maxH) {
        return decodeMemory(mediaBytes, offset, length, maxW, maxH, null);
    }

    static Bitmap decodeMemory(
            byte[] mediaBytes,
            int offset,
            int length,
            int maxW,
            int maxH,
            CancelledCheck cancelCheck) {
        if (!AVAILABLE || mediaBytes == null || offset < 0 || length <= 0) return null;
        if (cancelCheck != null && cancelCheck.isCancelled()) return null;
        if (length > MAX_MEMORY_DECODE_BYTES || offset > mediaBytes.length - length) return null;
        int bufLen = rgb565BufferBytes(maxW, maxH);
        if (bufLen <= 0) return null;
        int[] dims = new int[3];
        byte[] rgbBuf = new byte[bufLen];
        try {
            int ok =
                    nativeDecodeMemory(
                            mediaBytes, offset, length, maxW, maxH, dims, rgbBuf, cancelCheck);
            if (ok != 1) return null;
            return buildBitmapFromRgb565(rgbBuf, dims[0], dims[1], dims[2]);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap buildBitmapFromRgb565(byte[] rgb565, int w, int h, int rotation) {
        if (rgb565 == null || w <= 0 || h <= 0) return null;
        int expectedBytes = w * h * 2;
        if (expectedBytes <= 0 || expectedBytes > rgb565.length) return null;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        bmp.copyPixelsFromBuffer(ByteBuffer.wrap(rgb565, 0, expectedBytes));
        int normRot = normalizeRotation(rotation);
        if (normRot == 90 || normRot == 180 || normRot == 270) {
            Matrix m = new Matrix();
            m.postRotate(normRot);
            Bitmap rotated =
                    Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
            if (rotated != bmp) bmp.recycle();
            return rotated;
        }
        return bmp;
    }

    private static native int nativeAbiCheck();

    private static native long nativeOpenSession(ReadCallback callback, long fileSize);

    private static native int nativeDecodeFrame(
            long handle, long targetUs, int maxW, int maxH, int[] outDims, byte[] outRgb565);

    private static native void nativeCloseSession(long handle);

    private static native int nativeDecodeMemory(
            byte[] mediaBytes,
            int offset,
            int length,
            int maxW,
            int maxH,
            int[] outDims,
            byte[] outRgb565,
            CancelledCheck cancelCheck);
}
