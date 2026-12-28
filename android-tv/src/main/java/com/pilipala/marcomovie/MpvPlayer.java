package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Surface;

import androidx.media3.common.C;

import dev.jdtech.mpv.MPVLib;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Optional native libmpv playback engine for high-bitrate 4K/HDR, libplacebo tone-mapping, libass
 * styled subtitles, and Anime4K GLSL super-resolution shaders.
 */
public final class MpvPlayer extends MoviePlayer {
    static final String ANIME4K_ASSET = "shaders/Anime4K_Upscale_CNN_x2_S.glsl";
    static final String DV5_SHADER_ASSET = "shaders/DV5_IPT_To_SDR.glsl";
    static final long DEFAULT_DESTROY_WAIT_BUDGET_MS = 2500L;
    static final long SURFACE_DETACH_WAIT_MS = 350L;
    static final long SURFACE_WAIT_FOR_LOAD_MS = 1200L;
    static final long STALL_STAGE1_DIRECT_HWDEC_MS = 3500L;
    static final long STALL_STAGE1_BUFFERING_MS = 6500L;
    static final long STALL_STAGE1_NON_DIRECT_MS = 5000L;
    static final long STALL_STAGE2_RECOVERY_MS = 4000L;
    static final long STALL_STAGE2_BUFFERING_MS = 7000L;
    static final long STALL_STAGE3_FALLBACK_MS = 4500L;
    static final long NATIVE_WORKER_WEDGE_TIMEOUT_MS = 2200L;
    static final long AUDIO_ONLY_VIDEO_FREEZE_MS = 3200L;
    static final int MAX_TRACK_SNAPSHOT_COUNT = 48;

    enum StallRecoveryAction {
        NONE,
        DOWNGRADE_TO_MEDIACODEC_COPY,
        DOWNGRADE_TO_SW_AND_AUDIO_SAFE,
        FALLBACK_ENGINE
    }

    static boolean isValidActiveVoName(String currentVo) {
        if (currentVo == null) return false;
        currentVo = currentVo.trim();
        return !currentVo.isEmpty() && !"null".equalsIgnoreCase(currentVo);
    }

    static boolean isDirectMediaCodecHwdec(String hwdec) {
        if (hwdec == null) return false;
        String norm = hwdec.trim().toLowerCase(Locale.ROOT);
        return "mediacodec".equals(norm) || norm.startsWith("mediacodec,");
    }

    static boolean isHwdecDirectFailureLog(String prefix, String text) {
        String combined =
                ((prefix == null ? "" : prefix) + " " + (text == null ? "" : text))
                        .toLowerCase(Locale.ROOT);
        return combined.contains("aimagereader")
                || combined.contains("mapping hardware decoded surface failed")
                || combined.contains("waiting for frame timed out")
                || combined.contains("failed to create eglimage")
                || combined.contains("eglcreateimagekhr")
                || combined.contains("mediacodec_wrap")
                || combined.contains("hardware decoding failed")
                || combined.contains("failed to dequeue")
                || combined.contains("mediacodec error")
                || combined.contains("codec error")
                || combined.contains("configure failed");
    }

    static final String VOD_STREAM_LAVF_OPTIONS =
            "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,"
                    + "reconnect_on_http_error=429,500,502,503,504,"
                    + "reconnect_delay_max=3,reconnect_delay_total_max=15";
    static final String MPV_NETWORK_TIMEOUT_SECONDS = "40";
    static final String MPV_VOD_CACHE_PAUSE_WAIT_SECONDS = "3";
    static final String MPV_LIVE_CACHE_PAUSE_WAIT_SECONDS = "1";

    static final class PreparedHttpHeaders {
        final String userAgent;
        final String referer;
        final List<String> extraHeaderFields;

        PreparedHttpHeaders(String userAgent, String referer, List<String> extraHeaderFields) {
            this.userAgent = userAgent == null ? "" : userAgent;
            this.referer = referer == null ? "" : referer;
            this.extraHeaderFields =
                    extraHeaderFields == null
                            ? Collections.emptyList()
                            : Collections.unmodifiableList(new ArrayList<>(extraHeaderFields));
        }
    }

    private static boolean isForbiddenMpvExtraHeader(String key) {
        return key.equalsIgnoreCase("Host")
                || key.equalsIgnoreCase("Range")
                || key.equalsIgnoreCase("Connection")
                || key.equalsIgnoreCase("Keep-Alive")
                || key.equalsIgnoreCase("Proxy-Connection")
                || key.equalsIgnoreCase("Transfer-Encoding")
                || key.equalsIgnoreCase("Content-Length")
                || key.equalsIgnoreCase("TE")
                || key.equalsIgnoreCase("Upgrade");
    }

    private static String sanitizeHeaderLinePart(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.indexOf('\r') < 0 && raw.indexOf('\n') < 0) return raw;
        return raw.replace("\r", "").replace("\n", "");
    }

    static PreparedHttpHeaders prepareHttpHeaders(
            Uri mediaUri, String targetPath, Map<String, String> sourceHeaders, String defaultUa) {
        Map<String, String> sanitized =
                MoviePlayer.sanitizeHeadersForAddress(mediaUri, sourceHeaders);
        List<String> extraHeaderFields = new ArrayList<>();
        String ua = sanitizeHeaderLinePart(defaultUa == null ? "" : defaultUa);
        boolean explicitUa = false;
        String ref = "";
        for (Map.Entry<String, String> entry : sanitized.entrySet()) {
            String key = sanitizeHeaderLinePart(entry.getKey()).trim();
            String value = sanitizeHeaderLinePart(entry.getValue());
            if (key.isEmpty() || value.isEmpty()) continue;
            if (key.equalsIgnoreCase("User-Agent")) {
                ua = value;
                explicitUa = true;
            } else if (key.equalsIgnoreCase("Referer")) {
                ref = value;
            } else if (!isForbiddenMpvExtraHeader(key)) {
                extraHeaderFields.add(key + ": " + value);
            }
        }
        if (!explicitUa) {
            String hostFallbackUa = TvCloudShareResolver.defaultMediaUaForUrl(targetPath);
            if (!hostFallbackUa.isEmpty()) ua = sanitizeHeaderLinePart(hostFallbackUa);
        }
        return new PreparedHttpHeaders(ua, ref, extraHeaderFields);
    }

    static boolean shouldTreatEndFileAsStreamError(
            boolean prepared,
            boolean eofReached,
            boolean sawEofReached,
            boolean live,
            long positionMs,
            long durationMs) {
        if (!prepared) return false;
        if (eofReached || sawEofReached) return false;
        if (live) return true;
        if (durationMs > 0L) {
            if (positionMs >= Math.max(0L, durationMs - 15_000L)) {
                return false;
            }
            int posInt = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, positionMs));
            int durInt = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, durationMs));
            return MoviePlayer.isPrematureProgressiveEnd(false, posInt, durInt);
        }
        return positionMs > 0L;
    }

    static final String LEGACY_UNSAFE_CODECS_HEALED_KEY = "mpv_unsafe_codecs_healed_v1";

    /**
     * One-time self-heal for TVs that ran pre-0.7.37 builds where slow cloud-drive network
     * buffering falsely blacklisted healthy {@code hevc}/{@code h264} codecs into {@link
     * Prefs#MPV_UNSAFE_DIRECT_CODECS}, permanently pinning MPV onto CPU {@code mediacodec-copy}.
     */
    static boolean healLegacyPoisonedUnsafeCodecsOnce(
            SharedPreferences markerStore, SharedPreferences mainPrefs) {
        if (markerStore == null || mainPrefs == null) return false;
        if (markerStore.getBoolean(LEGACY_UNSAFE_CODECS_HEALED_KEY, false)) return false;
        String existing = mainPrefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "");
        boolean cleared = existing != null && !existing.trim().isEmpty();
        if (cleared) {
            mainPrefs.edit().remove(Prefs.MPV_UNSAFE_DIRECT_CODECS).apply();
        }
        markerStore.edit().putBoolean(LEGACY_UNSAFE_CODECS_HEALED_KEY, true).apply();
        return cleared;
    }

    static StallRecoveryAction evaluatePlaybackStallAction(
            boolean prepared,
            boolean foreground,
            boolean wantPlay,
            boolean paused,
            boolean seeking,
            boolean eofReached,
            boolean hasVideoTrack,
            boolean surfaceValid,
            boolean playbackProgressConfirmed,
            boolean hwdecDirectFailureDetected,
            boolean pausedForCache,
            int currentStage,
            long stalledElapsedMs,
            String activeHwdec,
            boolean forceDvToneMap) {
        if (!prepared
                || !foreground
                || !wantPlay
                || paused
                || seeking
                || eofReached
                || !hasVideoTrack
                || !surfaceValid
                || playbackProgressConfirmed) {
            return StallRecoveryAction.NONE;
        }
        // Network buffering (paused-for-cache=yes) on cloud-drive MKVs is not a hardware decoder
        // stall: never blacklist healthy codecs or downgrade to mediacodec-copy / software decode
        // unless libmpv explicitly reported a direct mediacodec/EGL failure.
        if (pausedForCache && !hwdecDirectFailureDetected) {
            return StallRecoveryAction.NONE;
        }
        if (currentStage <= 0) {
            boolean directHw = isDirectMediaCodecHwdec(activeHwdec);
            if (directHw) {
                long threshold =
                        pausedForCache ? STALL_STAGE1_BUFFERING_MS : STALL_STAGE1_DIRECT_HWDEC_MS;
                if (hwdecDirectFailureDetected || stalledElapsedMs >= threshold) {
                    return StallRecoveryAction.DOWNGRADE_TO_MEDIACODEC_COPY;
                }
                return StallRecoveryAction.NONE;
            }
            long threshold =
                    pausedForCache ? STALL_STAGE1_BUFFERING_MS : STALL_STAGE1_NON_DIRECT_MS;
            if (hwdecDirectFailureDetected || stalledElapsedMs >= threshold) {
                return StallRecoveryAction.DOWNGRADE_TO_SW_AND_AUDIO_SAFE;
            }
            return StallRecoveryAction.NONE;
        }
        if (currentStage == 1) {
            long threshold = pausedForCache ? STALL_STAGE2_BUFFERING_MS : STALL_STAGE2_RECOVERY_MS;
            if (stalledElapsedMs >= threshold) {
                return StallRecoveryAction.DOWNGRADE_TO_SW_AND_AUDIO_SAFE;
            }
            return StallRecoveryAction.NONE;
        }
        if (currentStage == 2 && !forceDvToneMap && stalledElapsedMs >= STALL_STAGE3_FALLBACK_MS) {
            return StallRecoveryAction.FALLBACK_ENGINE;
        }
        return StallRecoveryAction.NONE;
    }

    /** Thrown when an old libmpv destroy exceeds the background wait budget. */
    public static final class MpvBusyTimeoutException extends IllegalStateException {
        public MpvBusyTimeoutException(String message) {
            super(message);
        }
    }

    /** Cancellation check without java.util.function so API 23 bytecode stays clean. */
    interface CancelCheck {
        boolean isCancelled();
    }

    /**
     * Pure-JVM lifecycle coordinator serializing libmpv native singleton creation and async
     * destruction without ever blocking the Android main thread.
     */
    static final class NativeLifecycleCoordinator {
        private final Object stateLock = new Object();
        private final Object nativeLock;
        private boolean active;
        private boolean destroying;
        private long generation;
        private volatile long activeCommandStartedAtNs;

        NativeLifecycleCoordinator(Object nativeLock) {
            this.nativeLock = nativeLock;
        }

        boolean isCommandWedged(long thresholdMs) {
            long started = activeCommandStartedAtNs;
            if (started <= 0L) return false;
            long elapsedMs =
                    TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - started));
            return elapsedMs >= Math.max(100L, thresholdMs);
        }

        long acquireCreateLease(long waitBudgetMs, CancelCheck cancelled)
                throws MpvBusyTimeoutException, InterruptedException {
            long budgetNs = TimeUnit.MILLISECONDS.toNanos(Math.max(1L, waitBudgetMs));
            long deadlineNs = System.nanoTime() + budgetNs;
            synchronized (stateLock) {
                while (active || destroying) {
                    if (cancelled != null && cancelled.isCancelled()) {
                        throw new InterruptedException("MPV creation cancelled");
                    }
                    long remainingNs = deadlineNs - System.nanoTime();
                    if (remainingNs <= 0L) {
                        throw new MpvBusyTimeoutException("旧 MPV 实例释放超时，回退兼容内核");
                    }
                    long sleepMs =
                            Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)));
                    stateLock.wait(sleepMs);
                }
                if (cancelled != null && cancelled.isCancelled()) {
                    throw new InterruptedException("MPV creation cancelled");
                }
                active = true;
                generation++;
                return generation;
            }
        }

        long tryAcquireCreateLeaseImmediate() throws MpvBusyTimeoutException {
            synchronized (stateLock) {
                if (active || destroying) {
                    throw new MpvBusyTimeoutException("旧 MPV 实例正在释放，避免阻塞主线程");
                }
                active = true;
                generation++;
                return generation;
            }
        }

        void abortCreateLease(long gen) {
            synchronized (stateLock) {
                if (active && generation == gen) {
                    active = false;
                    stateLock.notifyAll();
                }
            }
        }

        void enqueueCommand(long gen, java.util.concurrent.Executor worker, Runnable command) {
            enqueueCommand(gen, worker, command, null);
        }

        void enqueueCommand(
                long gen,
                java.util.concurrent.Executor worker,
                Runnable command,
                Runnable onComplete) {
            worker.execute(
                    () -> {
                        activeCommandStartedAtNs = System.nanoTime();
                        try {
                            synchronized (nativeLock) {
                                synchronized (stateLock) {
                                    if (!active || generation != gen) return;
                                }
                                command.run();
                            }
                        } finally {
                            activeCommandStartedAtNs = 0L;
                            if (onComplete != null) onComplete.run();
                        }
                    });
        }

        java.util.concurrent.Future<?> scheduleDestroy(
                long gen, java.util.concurrent.ExecutorService pool, final Runnable nativeDestroy) {
            synchronized (stateLock) {
                if (!active || generation != gen) {
                    return null;
                }
                active = false;
                destroying = true;
            }
            return pool.submit(
                    () -> {
                        activeCommandStartedAtNs = System.nanoTime();
                        try {
                            synchronized (nativeLock) {
                                nativeDestroy.run();
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            activeCommandStartedAtNs = 0L;
                            synchronized (stateLock) {
                                destroying = false;
                                stateLock.notifyAll();
                            }
                        }
                    });
        }

        void awaitIdle(long timeoutMs) {
            long deadlineNs =
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(10L, timeoutMs));
            synchronized (stateLock) {
                while (destroying) {
                    long remainingNs = deadlineNs - System.nanoTime();
                    if (remainingNs <= 0L) return;
                    long sleepMs =
                            Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)));
                    try {
                        stateLock.wait(sleepMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }

        boolean isActive() {
            synchronized (stateLock) {
                return active;
            }
        }

        boolean isDestroying() {
            synchronized (stateLock) {
                return destroying;
            }
        }

        boolean isBusy() {
            synchronized (stateLock) {
                return active || destroying;
            }
        }
    }

    private static volatile Boolean available;
    private static volatile MpvPlayer activeInstance;
    private static final Object MPV_NATIVE_LOCK = new Object();
    private static final NativeLifecycleCoordinator LIFECYCLE =
            new NativeLifecycleCoordinator(MPV_NATIVE_LOCK);
    private static final java.util.concurrent.ExecutorService MPV_DESTROY_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "mpv-native-destroy");
                        t.setDaemon(true);
                        return t;
                    });
    private static volatile java.util.concurrent.Future<?> pendingNativeDestroy;

    private static void awaitPendingDestroy(long timeoutMs) {
        LIFECYCLE.awaitIdle(timeoutMs);
        java.util.concurrent.Future<?> pending = pendingNativeDestroy;
        if (pending == null || pending.isDone()) return;
        try {
            pending.get(Math.max(10L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Disables libplacebo GLES compute-shader HDR peak detection by default on Android to prevent
     * GPU driver / libplacebo __assert2 SIGABRT crashes (observed on Android 15-17 arm64-v8a and
     * 32-bit TV Mali/Adreno drivers).
     */
    static String resolveHdrComputePeak(boolean is64Bit) {
        return "no";
    }

    static long effectiveHeapBudgetBytes(int memoryClassMb, long runtimeMaxHeapBytes) {
        long safeMax = runtimeMaxHeapBytes > 0L ? runtimeMaxHeapBytes : 256L * 1024L * 1024L;
        if (memoryClassMb > 0) {
            long stdBytes = memoryClassMb * 1024L * 1024L;
            return Math.min(safeMax, stdBytes);
        }
        return safeMax;
    }

    private static long readEffectiveHeapBudgetBytes(Context ctx) {
        int memClassMb = 0;
        try {
            if (ctx != null) {
                android.app.ActivityManager am =
                        (android.app.ActivityManager)
                                ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) memClassMb = am.getMemoryClass();
            }
        } catch (Throwable ignored) {
        }
        return effectiveHeapBudgetBytes(memClassMb, Runtime.getRuntime().maxMemory());
    }

    static boolean isApiSupported(int sdkInt) {
        return sdkInt >= 24;
    }

    public static boolean isAvailable() {
        if (!isApiSupported(android.os.Build.VERSION.SDK_INT)) {
            return false;
        }
        Boolean cached = available;
        if (cached != null) return cached;
        synchronized (MpvPlayer.class) {
            if (available == null) {
                try {
                    Class.forName("dev.jdtech.mpv.MPVLib");
                    available = Boolean.TRUE;
                } catch (Throwable error) {
                    available = Boolean.FALSE;
                }
            }
            return available;
        }
    }

    static Set<String> loadUnsafeCodecs(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv == null || csv.trim().isEmpty()) return out;
        for (String part : csv.split(",")) {
            String clean = part.trim().toLowerCase(Locale.ROOT);
            if (!clean.isEmpty()) out.add(clean);
        }
        return out;
    }

    static String addUnsafeCodec(String csv, String codec) {
        Set<String> set = loadUnsafeCodecs(csv);
        if (codec != null && !codec.trim().isEmpty()) {
            set.add(codec.trim().toLowerCase(Locale.ROOT));
        }
        StringBuilder sb = new StringBuilder();
        for (String item : set) {
            if (sb.length() > 0) sb.append(',');
            sb.append(item);
        }
        return sb.toString();
    }

    static String selectHwdecMode(
            int decoderMode,
            boolean anime4k,
            boolean hdrToneMapping,
            boolean displaySupportsHdr,
            String unsafeCsv,
            String knownCodec) {
        return selectHwdecModeForToneMap(
                decoderMode,
                anime4k,
                hdrToneMapping,
                displaySupportsHdr,
                false,
                unsafeCsv,
                knownCodec);
    }

    static String selectHwdecModeForToneMap(
            int decoderMode,
            boolean anime4k,
            boolean hdrToneMapping,
            boolean displaySupportsHdr,
            boolean forceDvToneMap,
            String unsafeCsv,
            String knownCodec) {
        if (decoderMode == 2) return "no";
        // For Dolby Vision Profile 5 on non-DV TVs, prefer zero-copy hardware mediacodec
        // (with automatic mediacodec-copy fallback) so 4K 60fps HEVC decodes directly into GPU
        // memory without CPU NV12 copy bottlenecks, paired with DV5_IPT_To_SDR.glsl.
        if (forceDvToneMap) return "mediacodec,mediacodec-copy";
        if (anime4k) return "mediacodec-copy";
        if (hdrToneMapping && !displaySupportsHdr) return "mediacodec-copy";
        if (knownCodec != null
                && !knownCodec.trim().isEmpty()
                && loadUnsafeCodecs(unsafeCsv)
                        .contains(knownCodec.trim().toLowerCase(Locale.ROOT))) {
            return "mediacodec-copy";
        }
        return "mediacodec,mediacodec-copy";
    }

    static String selectVo(boolean hdrToneMapping, boolean anime4k) {
        return (hdrToneMapping || anime4k) ? "gpu-next" : "gpu";
    }

    /**
     * Shipped Android {@code libmpv.so} uses {@code gpu-context=android} + {@code opengl-es=yes}
     * without {@code EGL_EXT_gl_colorspace_bt2020_pq}, so the EGL swapchain is always SDR sRGB.
     */
    static boolean supportsAndroidEglHdrPassthrough() {
        return false;
    }

    static String resolveTargetColorspaceHint(boolean eglHdrPassthrough) {
        return eglHdrPassthrough ? "yes" : "no";
    }

    private static volatile Boolean cachedMaliGlesLibraryPresent;

    private static boolean hasSystemMaliGlesDriver() {
        Boolean cached = cachedMaliGlesLibraryPresent;
        if (cached != null) return cached;
        boolean present = false;
        try {
            present =
                    new File("/vendor/lib/egl/libGLES_mali.so").exists()
                            || new File("/vendor/lib64/egl/libGLES_mali.so").exists()
                            || new File("/system/vendor/lib/egl/libGLES_mali.so").exists()
                            || new File("/system/vendor/lib64/egl/libGLES_mali.so").exists();
        } catch (Throwable ignored) {
        }
        cachedMaliGlesLibraryPresent = present;
        return present;
    }

    /**
     * Protects 32-bit ARM Mali / MediaTek TV platforms (such as MT9653 {@code MiTV-MFTR0} on
     * Android 14 and newer Mali drivers) from deterministic {@code vo=gpu-next} ({@code
     * libplacebo}) startup {@code SIGABRT} crashes during {@code PLAYER_OPENING}. Using {@code
     * vo=gpu} retains hardware decoding and tone-mapping without triggering Mali libplacebo aborts.
     */
    static boolean isUnsafeGpuNextMaliTvPlatform(
            boolean is64Bit,
            int sdkInt,
            String hardware,
            String board,
            String socModel,
            boolean maliGlesLibraryPresent) {
        boolean isMaliOrMtk = maliGlesLibraryPresent;
        if (!isMaliOrMtk) {
            String merged =
                    ((hardware == null ? "" : hardware)
                                    + " "
                                    + (board == null ? "" : board)
                                    + " "
                                    + (socModel == null ? "" : socModel))
                            .toLowerCase(Locale.ROOT)
                            .trim();
            if (!merged.isEmpty()) {
                isMaliOrMtk =
                        merged.contains("mali")
                                || merged.contains("immortalis")
                                || merged.contains("mediatek")
                                || merged.contains("freeguy")
                                || merged.matches(
                                        ".*\\b(?:mt9\\d{3}|mt8\\d{3}|mt6\\d{3}|mt5\\d{3}|mtk\\w*)\\b.*");
            }
        }
        if (!isMaliOrMtk) return false;
        return !is64Bit || sdkInt >= 34;
    }

    private static boolean isCurrentDeviceUnsafeGpuNextMaliTv(boolean is64Bit) {
        String soc = android.os.Build.VERSION.SDK_INT >= 31 ? android.os.Build.SOC_MODEL : "";
        return isUnsafeGpuNextMaliTvPlatform(
                is64Bit,
                android.os.Build.VERSION.SDK_INT,
                android.os.Build.HARDWARE,
                android.os.Build.BOARD,
                soc,
                hasSystemMaliGlesDriver());
    }

    static String selectSafeTvVo(
            boolean hdrToneMapping,
            boolean anime4k,
            boolean forceDvToneMap,
            boolean unsafeGpuNextMali) {
        if (forceDvToneMap) return "gpu-next";
        if (anime4k) return "gpu-next";
        if (unsafeGpuNextMali) return "gpu";
        return selectVo(hdrToneMapping, false);
    }

    /**
     * Runtime TV hardware-decode selection prioritizing zero-copy {@code mediacodec} (with
     * automatic {@code mediacodec-copy} fallback) across SDR and HDR10/HLG streams so low-bandwidth
     * 32-bit TV SoCs avoid per-frame CPU NV12/P010 readbacks. Falls back to {@code mediacodec-copy}
     * only when Anime4K planar GLSL hooks or an explicitly blacklisted codec requires CPU planes.
     */
    static String selectTvRuntimeHwdec(
            int decoderMode,
            boolean anime4k,
            boolean forceDvToneMap,
            String unsafeCsv,
            String knownCodec) {
        if (decoderMode == 2) return "no";
        if (forceDvToneMap) return "mediacodec,mediacodec-copy";
        if (anime4k) return "mediacodec-copy";
        if (knownCodec != null
                && !knownCodec.trim().isEmpty()
                && loadUnsafeCodecs(unsafeCsv)
                        .contains(knownCodec.trim().toLowerCase(Locale.ROOT))) {
            return "mediacodec-copy";
        }
        return "mediacodec,mediacodec-copy";
    }

    /**
     * Runtime TV video-output selection: reserves {@code vo=gpu-next} ({@code libplacebo v7.349.0})
     * strictly for Dolby Vision Profile 5 IPT-PQ-C2 shader tone-mapping and routes all other TV
     * streams (SDR, HDR10, HLG, DV7/8, Anime4K) to classic lightweight {@code vo=gpu}, avoiding
     * heavy multi-pass GPU shader overhead and OpenGL ES {@code GLsync} FD leaks.
     */
    static String selectTvRuntimeVo(boolean forceDvToneMap) {
        return forceDvToneMap ? "gpu-next" : "gpu";
    }

    static String resolveTvLavcDecodeThreads(boolean is64Bit, int cpuCores) {
        int cores = cpuCores > 0 ? cpuCores : 4;
        if (is64Bit) {
            return String.valueOf(Math.max(2, Math.min(6, cores)));
        }
        return String.valueOf(Math.max(2, Math.min(4, cores)));
    }

    static String resolveTvHwdecExtraFrames(boolean forceDvToneMap, boolean is64Bit) {
        if (forceDvToneMap) return "0";
        return is64Bit ? "3" : "2";
    }

    static boolean shouldEnableScaletempo(float playbackSpeed, String audioSpdif) {
        if (audioSpdif != null && !audioSpdif.trim().isEmpty()) return false;
        return Math.abs(playbackSpeed - 1.0f) > 0.01f;
    }

    static String resolveTvLiveHwdec(String baseHwdec, String targetPath, String streamTitle) {
        if (baseHwdec == null
                || baseHwdec.isEmpty()
                || "no".equalsIgnoreCase(baseHwdec)
                || "mediacodec-copy".equalsIgnoreCase(baseHwdec)) {
            return baseHwdec == null ? "" : baseHwdec;
        }
        String hint =
                ((targetPath == null ? "" : targetPath)
                                + " "
                                + (streamTitle == null ? "" : streamTitle))
                        .toLowerCase(Locale.ROOT);
        if (hint.contains("1080i")
                || hint.contains("576i")
                || hint.contains("480i")
                || hint.contains("interlac")) {
            return "mediacodec-copy";
        }
        return baseHwdec;
    }

    /**
     * Detects Matroska ({@code .mkv} / {@code .mk3d} / {@code video/x-matroska}) streams from URL
     * path/query, title/MIME hints, or libmpv's demuxer {@code file-format} property.
     */
    static boolean isMkvTargetHint(String targetPath, String titleOrMime, String fileFormat) {
        if (fileFormat != null && !fileFormat.isEmpty()) {
            String fmt = fileFormat.toLowerCase(Locale.ROOT);
            if (fmt.contains("matroska") || fmt.contains("mkv")) {
                return true;
            }
        }
        String combined =
                ((targetPath == null ? "" : targetPath)
                                + " "
                                + (titleOrMime == null ? "" : titleOrMime))
                        .toLowerCase(Locale.ROOT);
        if (combined.contains("matroska")
                || combined.contains("format=mkv")
                || combined.contains("ext=mkv")) {
            return true;
        }
        String decoded = combined;
        if (combined.indexOf('%') >= 0) {
            try {
                decoded = java.net.URLDecoder.decode(combined, "UTF-8").toLowerCase(Locale.ROOT);
            } catch (Throwable ignored) {
                decoded = combined;
            }
        }
        return decoded.matches(".*\\.(?:mkv|mk3d)(?:$|[^a-z0-9]).*");
    }

    static boolean isUhd4kHint(String targetPath, String titleOrMime) {
        String combined =
                ((targetPath == null ? "" : targetPath)
                                + " "
                                + (titleOrMime == null ? "" : titleOrMime))
                        .toLowerCase(Locale.ROOT);
        return combined.contains("2160p")
                || combined.contains("3840x")
                || combined.contains("4k")
                || combined.contains("uhd")
                || combined.contains("remux");
    }

    /**
     * Routes standard MKV streams on 32-bit Android TV GLES away from zero-copy {@code AImageReader
     * -> EGLImage} ({@code hwdec=mediacodec}) onto hardware {@code mediacodec-copy}, while keeping
     * 4K/2160p UHD MKVs on zero-copy {@code mediacodec} first so 32-bit TVs are not starved by
     * ~600–1500 MB/s CPU frame readbacks (falling back to {@code mediacodec-copy} only if zero-copy
     * fails to produce video frames).
     */
    static String resolveTvMkvSafeHwdec(
            String baseHwdec, String targetPath, String titleOrMime, boolean forceDvToneMap) {
        if (baseHwdec == null || baseHwdec.isEmpty()) return "";
        if (forceDvToneMap || !isDirectMediaCodecHwdec(baseHwdec)) {
            return baseHwdec;
        }
        if (isUhd4kHint(targetPath, titleOrMime)) {
            return baseHwdec;
        }
        if (isMkvTargetHint(targetPath, titleOrMime, "")) {
            return "mediacodec-copy";
        }
        return baseHwdec;
    }

    static int mpvBufferBytes(long maxHeapBytes, boolean is64Bit) {
        int base = safeBufferBytes(maxHeapBytes);
        if (is64Bit) return base;
        int cap = maxHeapBytes <= 256L * 1024L * 1024L ? 32 * 1024 * 1024 : 64 * 1024 * 1024;
        return Math.min(base, cap);
    }

    private static boolean is64BitProcess() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                return android.os.Process.is64Bit();
            }
        } catch (Throwable ignored) {
        }
        String arch = System.getProperty("os.arch", "");
        return arch != null && arch.contains("64");
    }

    static boolean isHdrGammaOrCodec(String videoGamma, String videoCodec) {
        String g = videoGamma == null ? "" : videoGamma.trim().toLowerCase(Locale.ROOT);
        if (g.contains("pq")
                || g.contains("smpte2084")
                || g.contains("st2084")
                || g.contains("hlg")
                || g.contains("arib-std-b67")) {
            return true;
        }
        String vc = videoCodec == null ? "" : videoCodec.trim().toLowerCase(Locale.ROOT);
        return vc.contains("dolby")
                || vc.contains("dovi")
                || vc.contains("dvhe")
                || vc.contains("dvh1");
    }

    static String normalizeVideoMime(String videoCodec) {
        if (videoCodec == null || videoCodec.trim().isEmpty()) return "";
        String c = videoCodec.trim().toLowerCase(Locale.ROOT);
        if (c.contains("dolby") || c.contains("dovi") || c.contains("dvhe") || c.contains("dvh1")) {
            return "video/dolby-vision";
        }
        if (c.contains("hevc") || c.contains("h.265") || c.contains("h265")) return "video/hevc";
        if (c.contains("h.264") || c.contains("h264") || c.contains("avc")) return "video/avc";
        if (c.contains("av1") || c.contains("av01")) return "video/av01";
        if (c.contains("vp9")) return "video/x-vnd.on2.vp9";
        if (c.contains("mpeg4") || c.contains("mp4v")) return "video/mp4v-es";
        return "";
    }

    static List<String> buildMediaBadges(
            int width,
            int height,
            String videoCodec,
            String audioCodec,
            String videoGamma,
            String hwdecCurrent,
            boolean anime4kActive) {
        List<String> out = new ArrayList<>(4);
        int longEdge = Math.max(width, height);
        String tier =
                longEdge >= 3800
                        ? "4K"
                        : longEdge >= 2500
                                ? "2K"
                                : longEdge >= 1900
                                        ? "1080P"
                                        : longEdge >= 1200
                                                ? "720P"
                                                : (width > 0 && height > 0 ? height + "P" : "");
        if (!tier.isEmpty()) out.add(tier);

        String vc = videoCodec == null ? "" : videoCodec.trim().toLowerCase(Locale.ROOT);
        String g = videoGamma == null ? "" : videoGamma.trim().toLowerCase(Locale.ROOT);
        if (vc.contains("dolby")
                || vc.contains("dovi")
                || vc.contains("dvhe")
                || vc.contains("dvh1")) {
            out.add("DOLBY VISION");
        } else if (g.contains("hlg") || g.contains("arib-std-b67")) {
            out.add("HLG HDR");
        } else if (g.contains("pq") || g.contains("smpte2084") || g.contains("st2084")) {
            out.add("HDR10");
        } else if (vc.contains("hevc") || vc.contains("h.265") || vc.contains("h265")) {
            out.add("HEVC");
        } else if (vc.contains("h.264") || vc.contains("h264") || vc.contains("avc")) {
            out.add("H.264");
        } else if (vc.contains("av1") || vc.contains("av01")) {
            out.add("AV1");
        } else if (vc.contains("vp9")) {
            out.add("VP9");
        } else if (vc.contains("mpeg4") || vc.contains("mp4v")) {
            out.add("MPEG4");
        }

        String ac = audioCodec == null ? "" : audioCodec.trim().toLowerCase(Locale.ROOT);
        if (ac.contains("eac3") || ac.contains("ec-3")) out.add("DD+");
        else if (ac.contains("ac3") || ac.contains("ac-3")) out.add("DOLBY AUDIO");
        else if (ac.contains("truehd")) out.add("TRUEHD");
        else if (ac.contains("dts-hd") || ac.contains("dtshd")) out.add("DTS-HD");
        else if (ac.contains("dts")) out.add("DTS");
        else if (ac.contains("flac")) out.add("FLAC");
        else if (ac.contains("opus")) out.add("OPUS");
        else if (ac.contains("aac") || ac.contains("mp4a")) out.add("AAC");
        else if (ac.contains("mp3")) out.add("MP3");

        String hw = hwdecCurrent == null ? "" : hwdecCurrent.trim().toLowerCase(Locale.ROOT);
        if (anime4kActive) {
            out.add("MPV Anime4K");
        } else if ("no".equals(hw)) {
            out.add("MPV 软解");
        } else {
            out.add("MPV 播放");
        }
        return out;
    }

    private final Context context;

    static String resolveMpvPassthroughFormats(Context context) {
        if (context == null) return "";
        return TvHardwareCapability.probePassthrough(context, true).mpvSpdifFormats;
    }

    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final long lifecycleGen;
    private volatile boolean nativeCreated;
    private volatile boolean initialized;
    private boolean surfaceAttached;
    private volatile boolean nativeSurfaceAttached;
    private volatile Surface attachedSurface;
    private volatile int attachedSurfaceId;
    private volatile long surfaceCommandSerial;
    private volatile long surfaceSizeSerial;
    private volatile int desiredSurfaceWidth;
    private volatile int desiredSurfaceHeight;
    private boolean focusHeld;
    private boolean repeatOne;
    private boolean wantPlay;
    private volatile Boolean pendingPause;
    private boolean pauseCommandQueued;
    private float speed = 1.0f;
    private String configuredVo = "gpu";
    private String configuredHwdec = "mediacodec,mediacodec-copy";
    private int configuredMaxCacheBytes;
    private String configuredAudioSpdif = "";
    private volatile int configuredLoudnessBoostDb;
    private volatile boolean configuredDisplayHdr;
    private volatile JSONObject liveMpvStats;
    private final java.util.concurrent.atomic.AtomicBoolean liveStatsInFlight =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private boolean anime4kActive;
    private boolean hdrToneMappingActive;
    private volatile boolean currentStreamLive;
    private volatile boolean liveInterlacedFallbackApplied;
    private volatile boolean scaletempoActive;
    private volatile boolean prepared;
    private volatile boolean fileLoaded;
    private volatile boolean observedVoFlag;
    private volatile boolean voConfigured;
    private volatile int voConfiguredSurfaceId;
    private volatile String currentVo = "";
    private volatile String currentAo = "";
    private volatile boolean coreIdle = true;
    private volatile String activeVid = "";
    private volatile Boolean hasVideoTrack;
    private volatile JSONArray trackSnapshot;
    private volatile int trackGeneration;
    private boolean trackRefreshInFlight;
    private boolean trackRefreshPending;
    private volatile boolean released;
    private volatile boolean paused = true;
    private volatile boolean pausedByTransientAudioFocus;
    private volatile boolean eofReached;
    private volatile boolean sawEofReached;
    private volatile int pendingReplaceEndFiles;
    private volatile int width;
    private volatile int height;
    private volatile int rawWidth;
    private volatile int rawHeight;
    private volatile float containerFpsValue;
    private volatile double positionSec;
    private volatile double durationSec;
    private volatile double firstObservedPlayPosSec = -1.0;
    private volatile double observedEstimatedVfFps;
    private volatile boolean videoFramesConfirmed;
    private volatile String observedFileFormat = "";
    private volatile boolean mkvRuntimeHwdecApplied;
    private volatile double audioAdvanceFreezeStartPosSec = -1.0;
    private volatile long audioAdvanceFreezeSinceMs;
    private volatile boolean playbackProgressConfirmed;
    private volatile boolean hwdecDirectFailureDetected;
    private volatile boolean runtimeBlacklistApplied;
    private volatile int stallRecoveryStage;
    private volatile long stallStageSinceMs;
    private volatile Runnable deferredLoadTask;
    private volatile long deferredLoadSerial;
    private volatile boolean mpvSeeking;
    private volatile long mpvPendingSeekGen;
    private volatile int initialStartPosMs = -1;
    private volatile long requestedSeekSerial;
    private volatile long issuedSeekSerial;
    private volatile long observedSeekSerial;
    private volatile String videoCodec = "";
    private volatile String audioCodec = "";
    private volatile String videoGamma = "";
    private volatile String hwdecCurrent = "";
    private volatile String lastError = "";
    private volatile boolean pausedForCache;
    private volatile int cacheBufferingState = -1;
    private volatile long cacheSpeedBytesPerSec = -1L;
    private volatile long observedVoFrameDrops;
    private volatile long frameDropSampleStartMs;
    private volatile long frameDropBaseline;
    private volatile boolean directHwdecDropFallbackApplied;
    private volatile long prepareStarted;
    private volatile long fileLoadedMs = -1L;
    private volatile long firstFrameMs = -1L;
    private Uri mediaUri;
    private Map<String, String> headers = Collections.emptyMap();
    private JSONObject options = new JSONObject();
    private OnPreparedListener preparedListener;
    private OnCompletionListener completionListener;
    private OnVideoSizeChangedListener sizeListener;
    private OnErrorListener errorListener;
    private volatile OnHdrChangedListener hdrChangedListener;
    private OnTextTracksChangedListener textTracksChangedListener;
    private OnAudioTracksChangedListener audioTracksChangedListener;
    private SubtitleListener subtitleListener;

    private void enqueueVolumeProperty(final int volume) {
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    if (!released && initialized) {
                        try {
                            MPVLib.setPropertyInt("volume", volume);
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    private final AudioManager.OnAudioFocusChangeListener focusChange =
            change -> {
                if (released || !initialized) return;
                if (change == AudioManager.AUDIOFOCUS_LOSS) {
                    pausedByTransientAudioFocus = false;
                    pause();
                } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    if (wantPlay) {
                        pausedByTransientAudioFocus = true;
                        pause();
                    }
                } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                    enqueueVolumeProperty(25);
                } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
                    int targetVolume = Math.min(200, 100 + configuredLoudnessBoostDb * 6);
                    enqueueVolumeProperty(targetVolume);
                    if (pausedByTransientAudioFocus) {
                        pausedByTransientAudioFocus = false;
                        start();
                    }
                }
            };

    static int extractHttpErrorStatusFromLog(String msg) {
        if (msg == null || msg.isEmpty()) return 0;
        int idx = msg.indexOf("HTTP error ");
        int offset = 11;
        if (idx < 0) {
            idx = msg.indexOf("Server returned ");
            offset = 16;
        }
        if (idx < 0) return 0;
        int pos = idx + offset;
        if (pos + 3 > msg.length()) return 0;
        char c0 = msg.charAt(pos);
        char c1 = msg.charAt(pos + 1);
        char c2 = msg.charAt(pos + 2);
        if ((c0 == '4' || c0 == '5')
                && c1 >= '0'
                && c1 <= '9'
                && c2 >= '0'
                && c2 <= '9'
                && (pos + 3 == msg.length() || !Character.isDigit(msg.charAt(pos + 3)))) {
            return (c0 - '0') * 100 + (c1 - '0') * 10 + (c2 - '0');
        }
        return 0;
    }

    private volatile int mpvLastHttpStatus;

    private final MPVLib.LogObserver logObserver =
            (prefix, level, text) -> {
                try {
                    if (released) return;
                    if (level <= MPVLib.MPV_LOG_LEVEL_WARN) {
                        String msg = text == null ? "" : text.trim();
                        if (!msg.isEmpty()) {
                            AppLog.w(
                                    "MpvNative", "[" + (prefix == null ? "" : prefix) + "] " + msg);
                            int httpCode = extractHttpErrorStatusFromLog(msg);
                            if (httpCode >= 400) {
                                mpvLastHttpStatus = httpCode;
                            }
                        }
                        if (!playbackProgressConfirmed
                                && !hwdecDirectFailureDetected
                                && isHwdecDirectFailureLog(prefix, msg)) {
                            hwdecDirectFailureDetected = true;
                        }
                    }
                } catch (Throwable ignored) {
                }
            };

    private final MPVLib.EventObserver observer =
            new MPVLib.EventObserver() {
                @Override
                public void eventProperty(String property) {
                    try {
                        if (!released && "track-list".equals(property)) {
                            main.post(MpvPlayer.this::refreshTrackSnapshot);
                        }
                    } catch (Throwable ignored) {
                        // Never allow Java exceptions to unwind into libplayer.so event_thread
                        // JNI, which lacks ExceptionCheck() and triggers ART SIGABRT.
                    }
                }

                @Override
                public void eventProperty(String property, long value) {
                    try {
                        if (released) return;
                        if ("dwidth".equals(property)) {
                            width = (int) Math.max(0L, value);
                            notifyVideoSize();
                        } else if ("dheight".equals(property)) {
                            height = (int) Math.max(0L, value);
                            notifyVideoSize();
                        } else if ("width".equals(property)) {
                            rawWidth = (int) Math.max(0L, value);
                            if (width <= 0 && rawWidth > 0) {
                                width = rawWidth;
                                notifyVideoSize();
                            }
                        } else if ("height".equals(property)) {
                            rawHeight = (int) Math.max(0L, value);
                            if (height <= 0 && rawHeight > 0) {
                                height = rawHeight;
                                notifyVideoSize();
                            }
                        } else if ("cache-speed".equals(property)) {
                            cacheSpeedBytesPerSec = Math.max(0L, value);
                        } else if ("frame-drop-count".equals(property)) {
                            observedVoFrameDrops = Math.max(0L, value);
                            if (prepared
                                    && !paused
                                    && !pausedForCache
                                    && !mpvSeeking
                                    && !directHwdecDropFallbackApplied
                                    && !forceDvToneMap
                                    && "mediacodec".equalsIgnoreCase(hwdecCurrent)) {
                                long now = SystemClock.elapsedRealtime();
                                if (frameDropSampleStartMs <= 0L
                                        || now - frameDropSampleStartMs > 4000L) {
                                    frameDropSampleStartMs = now;
                                    frameDropBaseline = observedVoFrameDrops;
                                } else if (observedVoFrameDrops - frameDropBaseline >= 45L) {
                                    directHwdecDropFallbackApplied = true;
                                    AppLog.w(
                                            "MpvPlayer",
                                            "mkv/vo frame-drop surge ("
                                                    + (observedVoFrameDrops - frameDropBaseline)
                                                    + " drops) on direct mediacodec -> switching"
                                                    + " to mediacodec-copy");
                                    LIFECYCLE.enqueueCommand(
                                            lifecycleGen,
                                            MPV_DESTROY_POOL,
                                            () -> {
                                                if (released || !initialized) return;
                                                try {
                                                    MPVLib.setPropertyString(
                                                            "hwdec", "mediacodec-copy");
                                                    MPVLib.setPropertyString(
                                                            "hwdec-extra-frames", "0");
                                                } catch (Throwable ignored) {
                                                }
                                            });
                                }
                            }
                        } else if ("cache-buffering-state".equals(property)) {
                            cacheBufferingState = (int) Math.max(0L, Math.min(100L, value));
                            if (pausedForCache && prepared) {
                                notifyBufferingChanged(true, cacheBufferingState);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void eventProperty(String property, double value) {
                    try {
                        if (released) return;
                        if ("time-pos".equals(property) && value >= 0) {
                            positionSec = value;
                            if (prepared && !paused && !mpvSeeking && !playbackProgressConfirmed) {
                                double base = firstObservedPlayPosSec;
                                if (base < 0.0) {
                                    firstObservedPlayPosSec = value;
                                } else if (Math.abs(value - base) >= 0.15
                                        && (videoFramesConfirmed
                                                || Boolean.FALSE.equals(hasVideoTrack))) {
                                    playbackProgressConfirmed = true;
                                    if (prepareStarted > 0 && firstFrameMs < 0) {
                                        firstFrameMs =
                                                Math.max(
                                                        0L,
                                                        SystemClock.elapsedRealtime()
                                                                - prepareStarted);
                                    }
                                }
                            }
                        } else if ("estimated-vf-fps".equals(property) && value >= 0) {
                            observedEstimatedVfFps = value;
                            if (value > 0.5) {
                                videoFramesConfirmed = true;
                                audioAdvanceFreezeStartPosSec = -1.0;
                                audioAdvanceFreezeSinceMs = 0L;
                                if (prepared
                                        && !paused
                                        && !mpvSeeking
                                        && !playbackProgressConfirmed
                                        && firstObservedPlayPosSec >= 0.0
                                        && Math.abs(positionSec - firstObservedPlayPosSec)
                                                >= 0.10) {
                                    playbackProgressConfirmed = true;
                                    if (prepareStarted > 0 && firstFrameMs < 0) {
                                        firstFrameMs =
                                                Math.max(
                                                        0L,
                                                        SystemClock.elapsedRealtime()
                                                                - prepareStarted);
                                    }
                                }
                            }
                        } else if ("duration".equals(property) && value > 0) {
                            durationSec = value;
                        } else if ("container-fps".equals(property) && value > 0.5 && value < 240) {
                            containerFpsValue = (float) value;
                        }
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void eventProperty(String property, boolean value) {
                    try {
                        if (released) return;
                        if ("pause".equals(property)) {
                            paused = value;
                            if (!value && prepared && !playbackProgressConfirmed) {
                                stallStageSinceMs = SystemClock.elapsedRealtime();
                            }
                        } else if ("core-idle".equals(property)) {
                            coreIdle = value;
                        } else if ("eof-reached".equals(property)) {
                            eofReached = value;
                            if (value) sawEofReached = true;
                        } else if ("vo-configured".equals(property)) {
                            observedVoFlag = value;
                            final Surface surf = attachedSurface;
                            final int surfId = attachedSurfaceId;
                            final boolean voNameValid = isValidActiveVoName(currentVo);
                            final boolean activeVo =
                                    value
                                            && voNameValid
                                            && surf != null
                                            && surf.isValid()
                                            && surfId != 0;
                            voConfigured = activeVo;
                            voConfiguredSurfaceId = activeVo ? surfId : 0;
                            if (surf != null && surfId != 0) {
                                main.post(
                                        () -> {
                                            if (!released
                                                    && surf == attachedSurface
                                                    && surfId == attachedSurfaceId) {
                                                notifyVideoOutputConfigured(surf, activeVo);
                                            }
                                        });
                            }
                        } else if ("paused-for-cache".equals(property)) {
                            pausedForCache = value;
                            if (prepared) {
                                notifyBufferingChanged(value, value ? cacheBufferingState : 100);
                            }
                        } else if ("seeking".equals(property)) {
                            mpvSeeking = value;
                        } else if ("video-params/interlaced".equals(property)) {
                            if (value
                                    && currentStreamLive
                                    && !liveInterlacedFallbackApplied
                                    && !"no".equalsIgnoreCase(configuredHwdec)) {
                                liveInterlacedFallbackApplied = true;
                                LIFECYCLE.enqueueCommand(
                                        lifecycleGen,
                                        MPV_DESTROY_POOL,
                                        () -> {
                                            if (released || !initialized) return;
                                            try {
                                                MPVLib.setPropertyString(
                                                        "hwdec", "mediacodec-copy");
                                                MPVLib.setPropertyString("deinterlace", "yes");
                                            } catch (Throwable ignored) {
                                            }
                                        });
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void eventProperty(String property, String value) {
                    try {
                        if (released) return;
                        String text = value == null ? "" : value;
                        if ("video-codec".equals(property)) {
                            videoCodec = text;
                            if (!text.isEmpty()
                                    && !runtimeBlacklistApplied
                                    && !anime4kActive
                                    && !forceDvToneMap
                                    && isDirectMediaCodecHwdec(configuredHwdec)) {
                                String unsafeCsv =
                                        prefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "");
                                if (loadUnsafeCodecs(unsafeCsv)
                                        .contains(text.trim().toLowerCase(Locale.ROOT))) {
                                    runtimeBlacklistApplied = true;
                                    LIFECYCLE.enqueueCommand(
                                            lifecycleGen,
                                            MPV_DESTROY_POOL,
                                            () -> {
                                                if (released || !initialized) return;
                                                try {
                                                    MPVLib.setPropertyString(
                                                            "hwdec", "mediacodec-copy");
                                                    MPVLib.setPropertyString(
                                                            "hwdec-extra-frames", "0");
                                                } catch (Throwable ignored) {
                                                }
                                            });
                                }
                            }
                        } else if ("audio-codec-name".equals(property)) {
                            audioCodec = text;
                        } else if ("current-ao".equals(property)) {
                            currentAo = text;
                        } else if ("current-vo".equals(property)) {
                            currentVo = text;
                            if (observedVoFlag && !text.isEmpty()) {
                                final Surface surf = attachedSurface;
                                final int surfId = attachedSurfaceId;
                                final boolean activeVo =
                                        !"null".equalsIgnoreCase(text)
                                                && surf != null
                                                && surf.isValid()
                                                && surfId != 0;
                                if (activeVo != voConfigured) {
                                    voConfigured = activeVo;
                                    voConfiguredSurfaceId = activeVo ? surfId : 0;
                                    if (surf != null && surfId != 0) {
                                        main.post(
                                                () -> {
                                                    if (!released
                                                            && surf == attachedSurface
                                                            && surfId == attachedSurfaceId) {
                                                        notifyVideoOutputConfigured(surf, activeVo);
                                                    }
                                                });
                                    }
                                }
                            }
                        } else if ("vid".equals(property)) {
                            activeVid = text;
                        } else if ("video-params/gamma".equals(property)) {
                            boolean wasHdr = isHdrGammaOrCodec(videoGamma, videoCodec);
                            videoGamma = text;
                            boolean nowHdr = isHdrGammaOrCodec(videoGamma, videoCodec);
                            if (nowHdr != wasHdr) {
                                final OnHdrChangedListener listener = hdrChangedListener;
                                if (listener != null) {
                                    final boolean hdrFlag = nowHdr;
                                    main.post(
                                            () -> {
                                                if (!released) listener.onHdrChanged(hdrFlag);
                                            });
                                }
                            }
                        } else if ("hwdec-current".equals(property)) {
                            hwdecCurrent = text;
                        } else if ("file-format".equals(property)) {
                            observedFileFormat = text;
                            boolean uhdFramesAlreadyPlaying =
                                    videoFramesConfirmed
                                            && (width >= 3000
                                                    || rawWidth >= 3000
                                                    || height >= 1800
                                                    || rawHeight >= 1800);
                            if (!text.isEmpty()
                                    && !mkvRuntimeHwdecApplied
                                    && !forceDvToneMap
                                    && !uhdFramesAlreadyPlaying
                                    && isMkvTargetHint("", "", text)
                                    && isDirectMediaCodecHwdec(
                                            !hwdecCurrent.isEmpty()
                                                    ? hwdecCurrent
                                                    : configuredHwdec)) {
                                mkvRuntimeHwdecApplied = true;
                                AppLog.i(
                                        "MpvPlayer",
                                        "detected Matroska container ("
                                                + text
                                                + ") -> switching hwdec to mediacodec-copy");
                                LIFECYCLE.enqueueCommand(
                                        lifecycleGen,
                                        MPV_DESTROY_POOL,
                                        () -> {
                                            if (released || !initialized) return;
                                            try {
                                                MPVLib.setPropertyString(
                                                        "hwdec", "mediacodec-copy");
                                                MPVLib.setPropertyString("hwdec-extra-frames", "4");
                                            } catch (Throwable ignored) {
                                            }
                                        });
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void event(int eventId) {
                    try {
                        if (released) return;
                        if (eventId == MPVLib.MPV_EVENT_FILE_LOADED) {
                            main.post(MpvPlayer.this::handleFileLoaded);
                        } else if (eventId == MPVLib.MPV_EVENT_VIDEO_RECONFIG) {
                            main.post(MpvPlayer.this::syncVideoDimensions);
                        } else if (eventId == MPVLib.MPV_EVENT_END_FILE) {
                            main.post(MpvPlayer.this::handleEndFile);
                        } else if (eventId == MPVLib.MPV_EVENT_SEEK) {
                            mpvSeeking = true;
                            observedSeekSerial = issuedSeekSerial;
                        } else if (eventId == MPVLib.MPV_EVENT_PLAYBACK_RESTART) {
                            long serial = issuedSeekSerial;
                            if (serial > 0
                                    && serial == requestedSeekSerial
                                    && mpvPendingSeekGen > completedSeekGeneration()) {
                                LIFECYCLE.enqueueCommand(
                                        lifecycleGen,
                                        MPV_DESTROY_POOL,
                                        () -> handlePlaybackRestart(serial));
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };

    @Override
    protected void notifyBufferingChanged(boolean buffering, int percent) {
        if (released) return;
        super.notifyBufferingChanged(buffering, percent);
    }

    private final boolean forceDvToneMap;

    public static MpvPlayer createWithBudget(Context host, long waitBudgetMs, CancelCheck cancelled)
            throws InterruptedException {
        return createWithBudget(host, waitBudgetMs, cancelled, false);
    }

    public static MpvPlayer createWithBudget(
            Context host, long waitBudgetMs, CancelCheck cancelled, boolean forceDvToneMap)
            throws InterruptedException {
        if (!isAvailable()) {
            throw new IllegalStateException("libmpv native library unavailable");
        }
        MpvPlayer previous = activeInstance;
        if (previous != null) {
            previous.release();
        }
        long leaseGen;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            leaseGen = LIFECYCLE.tryAcquireCreateLeaseImmediate();
        } else {
            leaseGen = LIFECYCLE.acquireCreateLease(waitBudgetMs, cancelled);
        }
        try {
            return new MpvPlayer(host, leaseGen, cancelled, forceDvToneMap);
        } catch (Throwable err) {
            // Do NOT unconditionally abortCreateLease here: MpvPlayer's constructor owns the
            // atomic PENDING->ENTERED handoff and aborts the lease only if the main thread never
            // entered initNativeMpv(). If main thread already entered, it must hold the lease so
            // releaseInternal() -> scheduleDestroy() executes MPVLib.destroy().
            if (err instanceof RuntimeException) throw (RuntimeException) err;
            if (err instanceof Error) throw (Error) err;
            throw new IllegalStateException("MPV creation failed", err);
        }
    }

    public MpvPlayer(Context host) {
        this(host, acquireLeaseForDirectConstructor());
    }

    private static long acquireLeaseForDirectConstructor() {
        if (!isAvailable()) {
            throw new IllegalStateException("libmpv native library unavailable");
        }
        MpvPlayer previous = activeInstance;
        if (previous != null) {
            previous.release();
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return LIFECYCLE.tryAcquireCreateLeaseImmediate();
        }
        try {
            return LIFECYCLE.acquireCreateLease(DEFAULT_DESTROY_WAIT_BUDGET_MS, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("MPV creation interrupted", e);
        }
    }

    private MpvPlayer(Context host, long leaseGen) {
        this(host, leaseGen, null, false);
    }

    private MpvPlayer(
            Context host, long leaseGen, final CancelCheck cancelled, boolean forceDvToneMap) {
        super(host, false);
        this.forceDvToneMap = forceDvToneMap;
        this.context = host.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(Prefs.FILE, 0);
        this.audio = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
        this.lifecycleGen = leaseGen;
        if (!isAvailable()) {
            LIFECYCLE.abortCreateLease(leaseGen);
            throw new IllegalStateException("libmpv native library unavailable");
        }
        // Atomic handoff between caller thread and main thread:
        // 0 = PENDING, 1 = ENTERED_MAIN_INIT, 2 = ABORTED_BEFORE_ENTER.
        final java.util.concurrent.atomic.AtomicInteger initState =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicBoolean abandoned =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        try {
            onMain(
                    () -> {
                        if (abandoned.get()
                                || (cancelled != null && cancelled.isCancelled())
                                || !initState.compareAndSet(0, 1)) {
                            released = true;
                            markBaseReleased();
                            if (initState.compareAndSet(0, 2)) {
                                LIFECYCLE.abortCreateLease(lifecycleGen);
                            }
                            return null;
                        }
                        activeInstance = MpvPlayer.this;
                        initNativeMpv();
                        if (abandoned.get() || (cancelled != null && cancelled.isCancelled())) {
                            releaseInternal();
                        }
                        return null;
                    });
            if (released && cancelled != null && cancelled.isCancelled()) {
                throw new IllegalStateException("MPV creation cancelled");
            }
        } catch (Throwable err) {
            abandoned.set(true);
            if (initState.compareAndSet(0, 2)) {
                LIFECYCLE.abortCreateLease(lifecycleGen);
            }
            if (err instanceof RuntimeException) throw (RuntimeException) err;
            if (err instanceof Error) throw (Error) err;
            throw new IllegalStateException("MPV creation failed", err);
        }
    }

    private void initNativeMpv() {
        synchronized (MPV_NATIVE_LOCK) {
            MPVLib.create(context);
            nativeCreated = true;
            try {
                int decoderMode = prefs.getInt(Prefs.DECODER_MODE, 0);
                anime4kActive =
                        TvHardwareCapability.isEffectiveEnabled(
                                context, prefs, Prefs.ANIME4K_ENABLED, false);
                hdrToneMappingActive =
                        forceDvToneMap
                                || TvHardwareCapability.isEffectiveEnabled(
                                        context, prefs, Prefs.HDR_TONE_MAPPING, true);
                boolean displayHdr = DecoderRenderersFactory.hasDisplayHdrSupport(context);
                configuredDisplayHdr = displayHdr;
                boolean is64Bit = is64BitProcess();
                try {
                    SharedPreferences markerStore =
                            context.getSharedPreferences(
                                    OnboardingScreen.PREFS_FILE, Context.MODE_PRIVATE);
                    if (healLegacyPoisonedUnsafeCodecsOnce(markerStore, prefs)) {
                        AppLog.i("MpvPlayer", "healed legacy poisoned unsafe hwdec codec list");
                    }
                } catch (Throwable ignored) {
                }
                String unsafeCsv = prefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "");
                configuredHwdec =
                        selectTvRuntimeHwdec(
                                decoderMode, anime4kActive, forceDvToneMap, unsafeCsv, "");
                boolean unsafeMaliTv = isCurrentDeviceUnsafeGpuNextMaliTv(is64Bit);
                configuredVo = selectTvRuntimeVo(forceDvToneMap);
                AppLog.i(
                        "MpvPlayer",
                        "init vo="
                                + configuredVo
                                + " hwdec="
                                + configuredHwdec
                                + " dvToneMap="
                                + forceDvToneMap
                                + " displayHdr="
                                + displayHdr
                                + " unsafeMaliTv="
                                + unsafeMaliTv);
                int bufferSeconds =
                        Math.max(15, Math.min(60, prefs.getInt(Prefs.BUFFER_SECONDS, 30)));
                int maxBytes = mpvBufferBytes(readEffectiveHeapBudgetBytes(context), is64Bit);
                configuredMaxCacheBytes = maxBytes;
                int backBytes = Math.min(4 * 1024 * 1024, maxBytes / 8);
                int cpuCores = Runtime.getRuntime().availableProcessors();

                // Start with vo=null until an Android Surface is attached; enabling gpu/gpu-next
                // with
                // wid=0 before attachSurface() can trigger EGL/libplacebo aborts on TV Mali
                // drivers.
                MPVLib.setOptionString("vo", "null");
                MPVLib.setOptionString("gpu-context", "android");
                MPVLib.setOptionString("gpu-api", "opengl");
                MPVLib.setOptionString("opengl-es", "yes");
                MPVLib.setOptionString("ao", "audiotrack,opensles");
                MPVLib.setOptionString("hwdec", configuredHwdec);
                MPVLib.setOptionString("hwdec-codecs", "all");
                MPVLib.setOptionString(
                        "hwdec-extra-frames", resolveTvHwdecExtraFrames(forceDvToneMap, is64Bit));
                MPVLib.setOptionString(
                        "vd-lavc-threads", resolveTvLavcDecodeThreads(is64Bit, cpuCores));
                MPVLib.setOptionString("vd-lavc-framedrop", "nonref");
                MPVLib.setOptionString("vd-lavc-dr", "yes");
                if ("no".equals(configuredHwdec)) {
                    MPVLib.setOptionString("vd-lavc-fast", "yes");
                    MPVLib.setOptionString("vd-lavc-skiploopfilter", "nonref");
                }
                MPVLib.setOptionString("stream-buffer-size", "1048576");
                MPVLib.setOptionString("cache", "yes");
                MPVLib.setOptionString("cache-pause", "yes");
                MPVLib.setOptionString("cache-pause-initial", "no");
                MPVLib.setOptionString("cache-pause-wait", MPV_VOD_CACHE_PAUSE_WAIT_SECONDS);
                MPVLib.setOptionString("demuxer-thread", "yes");
                MPVLib.setOptionString("demuxer-max-bytes", String.valueOf(maxBytes));
                MPVLib.setOptionString("demuxer-max-back-bytes", String.valueOf(backBytes));
                MPVLib.setOptionString("demuxer-readahead-secs", String.valueOf(bufferSeconds));
                MPVLib.setOptionString("demuxer-mkv-subtitle-preroll", "no");
                MPVLib.setOptionString("demuxer-mkv-probe-video-duration", "no");
                MPVLib.setOptionString("network-timeout", MPV_NETWORK_TIMEOUT_SECONDS);
                MPVLib.setOptionString("stream-lavf-o", VOD_STREAM_LAVF_OPTIONS);
                MPVLib.setOptionString("hls-bitrate", "max");
                MPVLib.setOptionString("deinterlace", "no");
                MPVLib.setOptionString("video-sync", "audio");
                MPVLib.setOptionString("hr-seek", "no");
                MPVLib.setOptionString("hr-seek-framedrop", "yes");
                MPVLib.setOptionString(
                        "framedrop",
                        ("no".equals(configuredHwdec) || forceDvToneMap) ? "decoder+vo" : "vo");
                MPVLib.setOptionString("audio-buffer", forceDvToneMap ? "1.0" : "0.25");
                MPVLib.setOptionString("audio-pitch-correction", "yes");
                String passthrough =
                        TvHardwareCapability.isEffectiveEnabled(
                                        context, prefs, Prefs.TV_MPV_PASSTHROUGH, false)
                                ? resolveMpvPassthroughFormats(context)
                                : "";
                configuredAudioSpdif = passthrough;
                scaletempoActive = false;
                if (!passthrough.isEmpty()) {
                    MPVLib.setOptionString("audio-spdif", passthrough);
                    MPVLib.setOptionString("audio-channels", "auto-safe");
                } else {
                    // Downmix 5.1/7.1 MKV cinema tracks to stereo PCM in libmpv swresample so
                    // TV AudioTrack never outputs silent multichannel tracks or stalls A/V sync.
                    MPVLib.setOptionString("audio-channels", "stereo");
                }
                MPVLib.setOptionString("sub-auto", "no");
                MPVLib.setOptionString("sub-ass", "yes");
                MPVLib.setOptionString("sub-ass-override", "scale");
                // Avoid downloading/shaping tens of MBs of MKV embedded CJK font attachments on
                // 32-bit armeabi-v7a TVs, which stalls demux_mkv opening and drops frames on cues.
                MPVLib.setOptionString("embeddedfonts", is64Bit ? "yes" : "no");
                MPVLib.setOptionString("sub-font-size", "44");
                File installedSubFontsDir = TvModuleCatalog.installedSubtitleFontsDir(context);
                if (installedSubFontsDir != null) {
                    MPVLib.setOptionString("config", "yes");
                    MPVLib.setOptionString("config-dir", installedSubFontsDir.getAbsolutePath());
                    MPVLib.setOptionString("sub-fonts-dir", installedSubFontsDir.getAbsolutePath());
                    MPVLib.setOptionString("sub-font", TvModuleCatalog.CJK_SUBTITLE_FONT_FAMILY);
                }
                MPVLib.setOptionString("keep-open", "no");
                MPVLib.setOptionString("idle", "yes");
                MPVLib.setOptionString("ytdl", "no");
                MPVLib.setOptionString("load-scripts", "no");
                MPVLib.setOptionString("osd-level", "0");
                MPVLib.setOptionString("force-window", "no");
                MPVLib.setOptionString("save-position-on-quit", "no");
                MPVLib.setOptionString("volume-max", "200");
                MPVLib.setOptionString("pause", "yes");
                MPVLib.setOptionString("hdr-compute-peak", resolveHdrComputePeak(is64Bit));
                MPVLib.setOptionString(
                        "target-colorspace-hint",
                        resolveTargetColorspaceHint(supportsAndroidEglHdrPassthrough()));
                // TV-optimized single-pass GLES rendering defaults: halve VRAM bandwidth (rgba8),
                // use hardware bilinear sampling instead of multi-pass desktop spline36/lanczos,
                // and disable heavy dithering/debanding passes on low-power TV GPUs.
                MPVLib.setOptionString("fbo-format", "rgba8");
                MPVLib.setOptionString("scale", "bilinear");
                MPVLib.setOptionString("cscale", "bilinear");
                MPVLib.setOptionString("dscale", "bilinear");
                MPVLib.setOptionString("dither-depth", "no");
                MPVLib.setOptionString("deband", "no");
                MPVLib.setOptionString("correct-downscaling", "no");
                MPVLib.setOptionString("linear-downscaling", "no");
                MPVLib.setOptionString("sigmoid-upscaling", "no");
                boolean dv5HwShaderPath = forceDvToneMap && !"no".equals(configuredHwdec);
                if (!dv5HwShaderPath) {
                    if (hdrToneMappingActive) {
                        MPVLib.setOptionString("tone-mapping", "bt.2390");
                        if ("gpu-next".equals(configuredVo)) {
                            MPVLib.setOptionString("gamut-mapping-mode", "auto");
                        }
                    } else {
                        MPVLib.setOptionString("tone-mapping", "hable");
                    }
                }
                List<String> shaderPaths = new ArrayList<>(2);
                if (forceDvToneMap) {
                    if ("no".equals(configuredHwdec)) {
                        // Pure software HEVC mode preserves native DOVI RPU metadata; convert
                        // 10-bit planar IPT-PQ-C2 to 8-bit yuv420p so Mali/PowerVR GLES 3.x GPUs
                        // without 16-bit UNORM textures avoid scalar C gbrpf32 swscale stalls.
                        MPVLib.setOptionString("vf", "format=yuv420p");
                        MPVLib.setOptionString("sws-scaler", "fast-bilinear");
                    } else {
                        // Hardware mediacodec (zero-copy aimagereader preferred, automatic
                        // mediacodec-copy fallback) under vo=gpu-next with zero-pow
                        // DV5_IPT_To_SDR.glsl at SCALED display resolution.
                        MPVLib.setOptionString(
                                "vf",
                                "format=colormatrix=bt.709:primaries=bt.709:gamma=bt.1886:colorlevels=full");
                        File dv5Shader = extractDv5Shader(context);
                        if (dv5Shader != null && dv5Shader.isFile()) {
                            shaderPaths.add(dv5Shader.getAbsolutePath());
                        }
                    }
                }
                if (anime4kActive) {
                    List<File> extraShaders = TvModuleCatalog.installedAnime4kShaders(context);
                    if (!extraShaders.isEmpty()) {
                        for (File shader : extraShaders) {
                            shaderPaths.add(shader.getAbsolutePath());
                        }
                        MPVLib.setOptionString("dscale", "mitchell");
                    } else {
                        File shader = extractAnime4kShader(context);
                        if (shader != null && shader.isFile()) {
                            shaderPaths.add(shader.getAbsolutePath());
                            MPVLib.setOptionString("dscale", "mitchell");
                        }
                    }
                }
                if (!shaderPaths.isEmpty()) {
                    StringBuilder joined = new StringBuilder();
                    for (int i = 0; i < shaderPaths.size(); i++) {
                        if (i > 0) joined.append(':');
                        joined.append(shaderPaths.get(i));
                    }
                    MPVLib.setOptionString("glsl-shaders", joined.toString());
                }
                MPVLib.init();
                initialized = true;
                MPVLib.addObserver(observer);
                MPVLib.addLogObserver(logObserver);
                MPVLib.observeProperty("time-pos", MPVLib.MPV_FORMAT_DOUBLE);
                MPVLib.observeProperty("estimated-vf-fps", MPVLib.MPV_FORMAT_DOUBLE);
                MPVLib.observeProperty("duration", MPVLib.MPV_FORMAT_DOUBLE);
                MPVLib.observeProperty("container-fps", MPVLib.MPV_FORMAT_DOUBLE);
                MPVLib.observeProperty("pause", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("core-idle", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("eof-reached", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("dwidth", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("dheight", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("width", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("height", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("video-codec", MPVLib.MPV_FORMAT_STRING);
                MPVLib.observeProperty("audio-codec-name", MPVLib.MPV_FORMAT_STRING);
                MPVLib.observeProperty("current-ao", MPVLib.MPV_FORMAT_STRING);
                MPVLib.observeProperty("video-params/gamma", MPVLib.MPV_FORMAT_STRING);
                MPVLib.observeProperty("hwdec-current", MPVLib.MPV_FORMAT_STRING);
                MPVLib.observeProperty("file-format", MPVLib.MPV_FORMAT_STRING);
                // Do NOT observe "sub-text" over MPV_FORMAT_STRING: libmpv renders styled ASS/SRT
                // natively via libass, whereas libplayer.so returns raw UTF-8 without
                // Modified-UTF-8
                // sanitization or JNI ExceptionCheck(), causing deterministic ART SIGABRT crashes.
                MPVLib.observeProperty("paused-for-cache", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("cache-buffering-state", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("cache-speed", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("frame-drop-count", MPVLib.MPV_FORMAT_INT64);
                MPVLib.observeProperty("vo-configured", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("current-vo", MPVLib.MPV_FORMAT_STRING);
                MPVLib.observeProperty("vid", MPVLib.MPV_FORMAT_STRING);
                MPVLib.observeProperty("track-list", MPVLib.MPV_FORMAT_NONE);
                MPVLib.observeProperty("seeking", MPVLib.MPV_FORMAT_FLAG);
                MPVLib.observeProperty("video-params/interlaced", MPVLib.MPV_FORMAT_FLAG);
            } catch (Throwable error) {
                releaseInternal();
                if (error instanceof RuntimeException) throw (RuntimeException) error;
                throw new IllegalStateException("MPV initialization failed", error);
            }
        }
    }

    private static File extractShaderAsset(Context context, String assetPath, String fileName) {
        File dir = new File(context.getCacheDir(), "shaders");
        if (!dir.exists() && !dir.mkdirs()) return null;
        File out = new File(dir, fileName);
        if (out.isFile() && out.length() > 256L) return out;
        try (InputStream in = context.getAssets().open(assetPath);
                FileOutputStream fos = new FileOutputStream(out)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) fos.write(buf, 0, n);
            }
            return out;
        } catch (Exception error) {
            AppLog.w("MpvPlayer", "failed to extract shader " + assetPath, error);
            return null;
        }
    }

    private static File extractAnime4kShader(Context context) {
        return extractShaderAsset(context, ANIME4K_ASSET, "Anime4K_Upscale_CNN_x2_S.glsl");
    }

    private static File extractDv5Shader(Context context) {
        return extractShaderAsset(context, DV5_SHADER_ASSET, "DV5_IPT_To_SDR_v4.glsl");
    }

    private void notifyVideoSize() {
        final int w = width;
        final int h = height;
        if (w <= 0 || h <= 0) return;
        main.post(
                () -> {
                    if (!released && sizeListener != null) {
                        sizeListener.onVideoSizeChanged(MpvPlayer.this, w, h);
                    }
                });
    }

    private void syncVoConfiguredState() {
        if (released || !initialized) return;
        Surface surf = attachedSurface;
        int surfId = attachedSurfaceId;
        if (surf == null || !surf.isValid() || surfId == 0) {
            voConfigured = false;
            voConfiguredSurfaceId = 0;
            return;
        }
        // Read asynchronously observed volatile properties only; never call synchronous
        // MPVLib.getProperty* on the Android main thread (prevents ANR when libmpv holds
        // its core lock during codec reconfig / seek).
        boolean voNameValid = isValidActiveVoName(currentVo);
        boolean activeVo = observedVoFlag && voNameValid;
        boolean changed =
                (activeVo != voConfigured) || (activeVo && voConfiguredSurfaceId != surfId);
        voConfigured = activeVo;
        voConfiguredSurfaceId = activeVo ? surfId : 0;
        if (changed) {
            notifyVideoOutputConfigured(surf, activeVo);
        }
    }

    private void syncVideoDimensions() {
        if (released || !initialized) return;
        syncVoConfiguredState();
        int w = width > 0 ? width : rawWidth;
        int h = height > 0 ? height : rawHeight;
        if (w > 0 && h > 0) {
            width = w;
            height = h;
            if (sizeListener != null) sizeListener.onVideoSizeChanged(MpvPlayer.this, w, h);
        }
    }

    private boolean detectMpvHasVideoTrack() {
        if (width > 0 && height > 0) return true;
        if (!videoCodec.isEmpty()) return true;
        if (activeVid != null
                && !activeVid.isEmpty()
                && !"no".equalsIgnoreCase(activeVid)
                && !"false".equalsIgnoreCase(activeVid)) {
            return true;
        }
        return !mpvTracks(C.TRACK_TYPE_VIDEO).isEmpty();
    }

    private void handleFileLoaded() {
        if (released || !initialized) return;
        fileLoaded = true;
        prepared = true;
        firstObservedPlayPosSec = -1.0;
        videoFramesConfirmed = false;
        audioAdvanceFreezeStartPosSec = -1.0;
        audioAdvanceFreezeSinceMs = 0L;
        playbackProgressConfirmed = false;
        stallRecoveryStage = 0;
        stallStageSinceMs = SystemClock.elapsedRealtime();
        if (prepareStarted > 0 && fileLoadedMs < 0) {
            fileLoadedMs = Math.max(0L, SystemClock.elapsedRealtime() - prepareStarted);
        }
        // MPV_EVENT_FILE_LOADED only means demuxer opened the media, NOT that a frame rendered on
        // the TV Surface. Keep firstFrameMs at -1 and mark video output as OUTPUT_UNCONFIRMED.
        syncVideoDimensions();
        boolean hasVideo = detectMpvHasVideoTrack();
        notifyFileOpened();
        if (hasVideo) {
            hasVideoTrack = Boolean.TRUE;
            notifyVideoTrackPresence(true);
        }
        if (hasVideo) {
            notifyVideoOutputUnconfirmed("mpv_file_loaded_output_unconfirmed");
            Surface surf = attachedSurface;
            if (surf != null
                    && surf.isValid()
                    && voConfigured
                    && voConfiguredSurfaceId == attachedSurfaceId) {
                notifyVideoOutputConfigured(surf, true);
            }
        }
        if (pausedForCache) {
            notifyBufferingChanged(true, Math.max(0, cacheBufferingState));
        }
        final float targetSpeed = speed;
        final boolean targetRepeat = repeatOne;
        final JSONObject extra = options.optJSONObject("extra");
        final String extraAudio = extra == null ? "" : extra.optString("audio");
        final JSONArray subtitles = options.optJSONArray("subtitles");
        final List<String> resolvedSubs = new ArrayList<>();
        if (subtitles != null) {
            for (int i = 0; i < subtitles.length(); i++) {
                JSONObject sub = subtitles.optJSONObject(i);
                if (sub == null) continue;
                String subUrl = sub.optString("url", "").trim();
                if (!subUrl.isEmpty()) {
                    String resolvedSub = resolveMpvTarget(Uri.parse(subUrl));
                    if (!resolvedSub.isEmpty()) resolvedSubs.add(resolvedSub);
                }
            }
        }
        // Apply lightweight local playback properties FIRST, then let preparedListener / wantPlay
        // send pause=false BEFORE any blocking network audio-add / sub-add commands so external
        // subtitle/audio fetches cannot head-of-line block playback start on MPV_DESTROY_POOL.
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    if (released || !initialized) return;
                    try {
                        boolean wantScaletempo =
                                shouldEnableScaletempo(targetSpeed, configuredAudioSpdif);
                        if (wantScaletempo != scaletempoActive) {
                            MPVLib.setPropertyString("af", wantScaletempo ? "scaletempo" : "");
                            scaletempoActive = wantScaletempo;
                        }
                        if (Math.abs(targetSpeed - 1.0f) > 0.01f) {
                            MPVLib.setPropertyDouble("speed", (double) targetSpeed);
                        }
                        MPVLib.setPropertyString("loop-file", targetRepeat ? "inf" : "no");
                        MPVLib.setPropertyString("start", "none");
                    } catch (Exception error) {
                        AppLog.w("MpvPlayer", "post-load local setup failed", error);
                    }
                });
        final int pendingStartMs = initialStartPosMs;
        if (pendingStartMs >= 0) {
            initialStartPosMs = -1;
            seekTo(pendingStartMs);
        }
        if (wantPlay) queuePauseProperty(false);
        if (preparedListener != null) {
            preparedListener.onPrepared(MpvPlayer.this);
        }
        if (Cms.isHttp(extraAudio) || !resolvedSubs.isEmpty()) {
            LIFECYCLE.enqueueCommand(
                    lifecycleGen,
                    MPV_DESTROY_POOL,
                    () -> {
                        if (released || !initialized) return;
                        try {
                            if (Cms.isHttp(extraAudio)) {
                                MPVLib.command(new String[] {"audio-add", extraAudio, "select"});
                            }
                            for (int i = 0; i < resolvedSubs.size(); i++) {
                                MPVLib.command(
                                        new String[] {
                                            "sub-add",
                                            resolvedSubs.get(i),
                                            i == 0 ? "select" : "auto"
                                        });
                            }
                        } catch (Exception error) {
                            AppLog.w("MpvPlayer", "post-load external track setup failed", error);
                        }
                    });
        }
        refreshTrackSnapshot();
    }

    private void handleEndFile() {
        if (released) return;
        if (pendingReplaceEndFiles > 0) {
            pendingReplaceEndFiles--;
            return;
        }
        if (prepared) {
            long posMs = Math.max(0L, Math.round(positionSec * 1000.0));
            long durMs = Math.max(0L, Math.round(durationSec * 1000.0));
            if (shouldTreatEndFileAsStreamError(
                    true, eofReached, sawEofReached, currentStreamLive, posMs, durMs)) {
                // Unexpected mid-stream termination (e.g. cloud CDN dropped after reconnect
                // exhausted): notify caller with IO error so auto-reconnect resumes at timestamp.
                lastError = "MPV_STREAM_ENDED_ERROR";
                AppLog.w(
                        "MpvPlayer",
                        "mid-stream abnormal end-file pos="
                                + (posMs / 1000L)
                                + " dur="
                                + (durMs / 1000L));
                if (errorListener != null) {
                    errorListener.onError(MpvPlayer.this, 2001, 0);
                }
            } else if (completionListener != null) {
                completionListener.onCompletion(MpvPlayer.this);
            }
            return;
        }
        if (hwdecDirectFailureDetected
                && "mediacodec".equalsIgnoreCase(hwdecCurrent)
                && !videoCodec.isEmpty()) {
            String updated =
                    addUnsafeCodec(prefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, ""), videoCodec);
            prefs.edit().putString(Prefs.MPV_UNSAFE_DIRECT_CODECS, updated).apply();
        }
        lastError = "MPV_LOAD_FAILED";
        if (errorListener != null) {
            errorListener.onError(MpvPlayer.this, -1, 0);
        }
    }

    @Override
    public void setAudioAttributes(AudioAttributes attributes) {
        // Audio routing and focus are handled through AudioManager in start()/release().
    }

    @Override
    public void bindSubtitles(final SubtitleOverlayView view, final SubtitleListener textCallback) {
        // libmpv renders styled ASS/SRT/PGS subtitles natively on its GPU output.
        if (view != null) {
            view.setCues(Collections.emptyList());
        }
        setSubtitleListener(textCallback);
    }

    @Override
    public int getLastHttpStatus() {
        int code = mpvLastHttpStatus;
        return code > 0 ? code : super.getLastHttpStatus();
    }

    @Override
    public void setDataSource(Context unused, Uri uri, Map<String, String> requestHeaders) {
        onMain(
                () -> {
                    checkState();
                    mpvLastHttpStatus = 0;
                    initialStartPosMs = -1;
                    mediaUri = uri;
                    headers = Collections.unmodifiableMap(new LinkedHashMap<>(requestHeaders));
                    return null;
                });
    }

    @Override
    public void setSurface(Surface surface) {
        final java.util.concurrent.CountDownLatch[] detachLatch =
                new java.util.concurrent.CountDownLatch[1];
        onMain(
                () -> {
                    if (released || !initialized) return null;
                    final Surface target = (surface != null && surface.isValid()) ? surface : null;
                    if (target != null) {
                        if (surfaceAttached && attachedSurface == target) {
                            return null;
                        }
                        voConfigured = false;
                        voConfiguredSurfaceId = 0;
                        attachedSurface = target;
                        attachedSurfaceId = System.identityHashCode(target);
                        surfaceAttached = true;
                        final long serial = ++surfaceCommandSerial;
                        LIFECYCLE.enqueueCommand(
                                lifecycleGen,
                                MPV_DESTROY_POOL,
                                () -> applyNativeSurfaceAttach(serial, target));
                    } else if (surfaceAttached || nativeSurfaceAttached) {
                        surfaceAttached = false;
                        attachedSurface = null;
                        attachedSurfaceId = 0;
                        voConfigured = false;
                        voConfiguredSurfaceId = 0;
                        final long serial = ++surfaceCommandSerial;
                        final java.util.concurrent.CountDownLatch done =
                                new java.util.concurrent.CountDownLatch(1);
                        detachLatch[0] = done;
                        LIFECYCLE.enqueueCommand(
                                lifecycleGen,
                                MPV_DESTROY_POOL,
                                () -> applyNativeSurfaceDetach(serial),
                                done::countDown);
                    }
                    return null;
                });
        if (detachLatch[0] != null && !LIFECYCLE.isCommandWedged(SURFACE_DETACH_WAIT_MS)) {
            // Allow healthy surfaceDestroyed() detach to finish in ~15ms before SurfaceFlinger
            // tears down the window, while strictly capping wait time (and skipping wait completely
            // if the native worker is already wedged) to prevent main-thread remote-control stalls.
            try {
                detachLatch[0].await(SURFACE_DETACH_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void applyNativeSurfaceAttach(long serial, Surface target) {
        if (released || !initialized || serial != surfaceCommandSerial) return;
        if (nativeSurfaceAttached) {
            try {
                MPVLib.setPropertyString("vo", "null");
            } catch (Throwable ignored) {
            }
            try {
                MPVLib.detachSurface();
            } catch (Throwable ignored) {
            }
            nativeSurfaceAttached = false;
        }
        if (released || !initialized || serial != surfaceCommandSerial || !target.isValid()) return;
        try {
            MPVLib.attachSurface(target);
            nativeSurfaceAttached = true;
            int w = desiredSurfaceWidth;
            int h = desiredSurfaceHeight;
            if ((w <= 0 || h <= 0) && context != null && context.getResources() != null) {
                android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
                if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                    w = dm.widthPixels;
                    h = dm.heightPixels;
                }
            }
            if (w > 0 && h > 0) {
                MPVLib.setPropertyString("android-surface-size", w + "x" + h);
            }
            MPVLib.setPropertyString("force-window", "yes");
            MPVLib.setPropertyString("vo", configuredVo);
            Runnable pendingLoad = deferredLoadTask;
            if (pendingLoad != null) {
                deferredLoadTask = null;
                pendingLoad.run();
            }
        } catch (Throwable error) {
            AppLog.w("MpvPlayer", "async attachSurface failed", error);
        }
    }

    private void applyNativeSurfaceDetach(long serial) {
        if (released || !initialized) return;
        // Always honor detach when superseded by a rebind so the old VO tears down cleanly,
        // or when this detach is still the latest surface state.
        if (!nativeSurfaceAttached) return;
        try {
            MPVLib.setPropertyString("force-window", "no");
        } catch (Throwable ignored) {
        }
        try {
            MPVLib.setPropertyString("vo", "null");
        } catch (Throwable ignored) {
        }
        try {
            MPVLib.detachSurface();
        } catch (Throwable ignored) {
        }
        nativeSurfaceAttached = false;
    }

    @Override
    public void setSurfaceSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        onMain(
                () -> {
                    if (!released && initialized) {
                        desiredSurfaceWidth = width;
                        desiredSurfaceHeight = height;
                        final long sizeSerial = ++surfaceSizeSerial;
                        LIFECYCLE.enqueueCommand(
                                lifecycleGen,
                                MPV_DESTROY_POOL,
                                () -> {
                                    if (released
                                            || !initialized
                                            || sizeSerial != surfaceSizeSerial) {
                                        return;
                                    }
                                    try {
                                        MPVLib.setPropertyString(
                                                "android-surface-size", width + "x" + height);
                                    } catch (Throwable error) {
                                        AppLog.w("MpvPlayer", "async setSurfaceSize failed", error);
                                    }
                                });
                    }
                    return null;
                });
    }

    @Override
    public void setOnPreparedListener(OnPreparedListener listener) {
        onMain(
                () -> {
                    preparedListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnCompletionListener(OnCompletionListener listener) {
        onMain(
                () -> {
                    completionListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) {
        onMain(
                () -> {
                    sizeListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnErrorListener(OnErrorListener listener) {
        onMain(
                () -> {
                    errorListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnHdrChangedListener(OnHdrChangedListener listener) {
        onMain(
                () -> {
                    hdrChangedListener = listener;
                    if (listener != null && isHdrVideo()) {
                        listener.onHdrChanged(true);
                    }
                    return null;
                });
    }

    @Override
    public void setOnTextTracksChangedListener(OnTextTracksChangedListener listener) {
        onMain(
                () -> {
                    textTracksChangedListener = listener;
                    return null;
                });
    }

    @Override
    public void setOnAudioTracksChangedListener(OnAudioTracksChangedListener listener) {
        onMain(
                () -> {
                    audioTracksChangedListener = listener;
                    return null;
                });
    }

    @Override
    public boolean isHdrVideo() {
        return !released && isHdrGammaOrCodec(videoGamma, videoCodec);
    }

    @Override
    public String activeVideoMimeType() {
        return released ? "" : normalizeVideoMime(videoCodec);
    }

    @Override
    public void setSubtitleListener(SubtitleListener listener) {
        onMain(
                () -> {
                    subtitleListener = listener;
                    return null;
                });
    }

    @Override
    public void setCuesListener(CueListener listener) {}

    @Override
    public void setOptions(JSONObject metadata) {
        onMain(
                () -> {
                    checkState();
                    options = new JSONObject(metadata.toString());
                    JSONObject drm = options.optJSONObject("drm");
                    String scheme =
                            drm == null
                                    ? options.optString("drmScheme")
                                    : drm.optString("scheme", drm.optString("type"));
                    if (!scheme.isEmpty()) {
                        throw new IllegalArgumentException("此 DRM 来源请使用 Media3 播放器");
                    }
                    return null;
                });
    }

    @Override
    public long networkSpeedBytesPerSec() {
        long mpvRate = cacheSpeedBytesPerSec;
        if (mpvRate > 0L) return mpvRate;
        long baseRate = super.networkSpeedBytesPerSec();
        return baseRate >= 0L ? baseRate : mpvRate;
    }

    @Override
    public void prepareAsync() {
        onMain(
                () -> {
                    checkState();
                    if (mediaUri == null) throw new IllegalStateException("No media item");
                    if (prepared || fileLoaded) {
                        pendingReplaceEndFiles++;
                    }
                    prepared = false;
                    resetSeekClockState();
                    mpvSeeking = false;
                    mpvPendingSeekGen = 0L;
                    requestedSeekSerial++;
                    issuedSeekSerial = 0L;
                    observedSeekSerial = 0L;
                    fileLoaded = false;
                    hasVideoTrack = null;
                    trackSnapshot = null;
                    trackGeneration++;
                    eofReached = false;
                    sawEofReached = false;
                    positionSec = 0;
                    durationSec = 0;
                    firstObservedPlayPosSec = -1.0;
                    observedEstimatedVfFps = 0.0;
                    videoFramesConfirmed = false;
                    observedFileFormat = "";
                    mkvRuntimeHwdecApplied = false;
                    audioAdvanceFreezeStartPosSec = -1.0;
                    audioAdvanceFreezeSinceMs = 0L;
                    playbackProgressConfirmed = false;
                    hwdecDirectFailureDetected = false;
                    runtimeBlacklistApplied = false;
                    directHwdecDropFallbackApplied = false;
                    observedVoFrameDrops = 0L;
                    frameDropSampleStartMs = 0L;
                    frameDropBaseline = 0L;
                    stallRecoveryStage = 0;
                    stallStageSinceMs = 0L;
                    fileLoadedMs = -1L;
                    firstFrameMs = -1L;
                    prepareStarted = SystemClock.elapsedRealtime();

                    final String targetPath = resolveMpvTarget(mediaUri);
                    final Map<String, String> mergedHeaders = new LinkedHashMap<>(headers);
                    MoviePlayer.applyDefaultOriginHeaders(targetPath, mergedHeaders);
                    final PreparedHttpHeaders preparedHeaders =
                            prepareHttpHeaders(
                                    mediaUri, targetPath, mergedHeaders, defaultUserAgent(context));
                    final String finalUserAgent = preparedHeaders.userAgent;
                    final String finalReferer = preparedHeaders.referer;
                    final List<String> extraHeaderFields = preparedHeaders.extraHeaderFields;
                    final boolean liveStream = options.optBoolean("live", false);
                    final String streamHint =
                            options.optString("title", "")
                                    + " "
                                    + options.optString("mime", "")
                                    + " "
                                    + options.optString("contentType", "");
                    currentStreamLive = liveStream;
                    liveInterlacedFallbackApplied = false;
                    final String targetHwdec =
                            liveStream
                                    ? resolveTvLiveHwdec(configuredHwdec, targetPath, streamHint)
                                    : resolveTvMkvSafeHwdec(
                                            configuredHwdec,
                                            targetPath,
                                            streamHint,
                                            forceDvToneMap);
                    if ("mediacodec-copy".equalsIgnoreCase(targetHwdec)
                            && isMkvTargetHint(targetPath, streamHint, "")) {
                        mkvRuntimeHwdecApplied = true;
                    }
                    final boolean liveStartInterlaced =
                            liveStream && "mediacodec-copy".equalsIgnoreCase(targetHwdec);
                    AppLog.i(
                            "MpvPlayer",
                            "load route="
                                    + MoviePlayer.classifyRouteForLog(mediaUri)
                                    + " live="
                                    + liveStream
                                    + " hwdec="
                                    + targetHwdec
                                    + " hdrs="
                                    + extraHeaderFields.size());
                    final long loadSerial = ++deferredLoadSerial;
                    deferredLoadTask = null;
                    final Runnable runLoad =
                            () -> {
                                if (released || !initialized || loadSerial != deferredLoadSerial) {
                                    return;
                                }
                                try {
                                    if (targetHwdec != null && !targetHwdec.isEmpty()) {
                                        MPVLib.setPropertyString("hwdec", targetHwdec);
                                        if ("mediacodec-copy".equalsIgnoreCase(targetHwdec)
                                                && !liveStream
                                                && !forceDvToneMap) {
                                            MPVLib.setPropertyString("hwdec-extra-frames", "4");
                                        }
                                    }
                                    MPVLib.setPropertyString(
                                            "deinterlace", liveStartInterlaced ? "auto" : "no");
                                    MPVLib.setPropertyString(
                                            "cache-pause-wait",
                                            liveStream
                                                    ? MPV_LIVE_CACHE_PAUSE_WAIT_SECONDS
                                                    : MPV_VOD_CACHE_PAUSE_WAIT_SECONDS);
                                    boolean isHttpTarget =
                                            targetPath != null
                                                    && (targetPath.regionMatches(
                                                                    true, 0, "http://", 0, 7)
                                                            || targetPath.regionMatches(
                                                                    true, 0, "https://", 0, 8));
                                    MPVLib.setPropertyString(
                                            "stream-lavf-o",
                                            isHttpTarget ? VOD_STREAM_LAVF_OPTIONS : "");
                                    MPVLib.setPropertyString(
                                            "demuxer-lavf-o",
                                            isHttpTarget ? "allowed_extensions=ALL" : "");
                                    MPVLib.setPropertyString("http-header-fields", "");
                                    for (String field : extraHeaderFields) {
                                        MPVLib.command(
                                                new String[] {
                                                    "change-list",
                                                    "http-header-fields",
                                                    "append",
                                                    field
                                                });
                                    }
                                    MPVLib.setPropertyString("user-agent", finalUserAgent);
                                    MPVLib.setPropertyString("referrer", finalReferer);
                                    int startPosMs = initialStartPosMs;
                                    initialStartPosMs = -1;
                                    MPVLib.setPropertyString(
                                            "start",
                                            startPosMs > 0
                                                    ? formatMpvStartOption(startPosMs)
                                                    : "none");
                                    MPVLib.setPropertyBoolean("pause", Boolean.TRUE);
                                    MPVLib.command(
                                            new String[] {"loadfile", targetPath, "replace"});
                                } catch (RuntimeException error) {
                                    AppLog.w("MpvPlayer", "prepareAsync loadfile failed", error);
                                    main.post(
                                            () -> {
                                                if (!released && errorListener != null) {
                                                    lastError = "MPV_LOAD_FAILED";
                                                    errorListener.onError(MpvPlayer.this, -1, 0);
                                                }
                                            });
                                }
                            };
                    LIFECYCLE.enqueueCommand(
                            lifecycleGen,
                            MPV_DESTROY_POOL,
                            () -> {
                                if (released || !initialized || loadSerial != deferredLoadSerial) {
                                    return;
                                }
                                if (nativeSurfaceAttached) {
                                    runLoad.run();
                                } else {
                                    // Wait briefly for SurfaceView.surfaceCreated() to attach and
                                    // switch vo=gpu BEFORE loadfile, preventing mpv 0.39 vo=null ->
                                    // vo=gpu hot-switch black screens on TV boxes.
                                    deferredLoadTask = runLoad;
                                    main.postDelayed(
                                            () -> flushDeferredLoadIfPending(loadSerial),
                                            SURFACE_WAIT_FOR_LOAD_MS);
                                }
                            });
                    return null;
                });
    }

    private void flushDeferredLoadIfPending(final long loadSerial) {
        if (released || !initialized || loadSerial != deferredLoadSerial) return;
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    if (released || !initialized || loadSerial != deferredLoadSerial) return;
                    Runnable pendingLoad = deferredLoadTask;
                    if (pendingLoad != null) {
                        deferredLoadTask = null;
                        AppLog.w(
                                "MpvPlayer",
                                "Surface not yet attached after "
                                        + SURFACE_WAIT_FOR_LOAD_MS
                                        + "ms; proceeding with loadfile");
                        pendingLoad.run();
                    }
                });
    }

    /**
     * Checks whether MPV opened the file (duration visible) yet failed to advance playback frames
     * on the active Surface, and applies progressive in-place recovery (mediacodec-copy -> software
     * + audio-safe -> Media3 fallback). Returns {@code true} only when in-place recovery exhausted
     * and caller should fall back to Media3.
     */
    boolean checkAndRecoverPlaybackStall(boolean foreground, Surface currentSurface, long nowMs) {
        if (released || !initialized || !prepared) return false;
        if (foreground
                && wantPlay
                && !paused
                && !forceDvToneMap
                && LIFECYCLE.isCommandWedged(NATIVE_WORKER_WEDGE_TIMEOUT_MS)) {
            AppLog.w(
                    "MpvPlayer",
                    "native worker wedged >="
                            + NATIVE_WORKER_WEDGE_TIMEOUT_MS
                            + "ms -> immediate Media3 fallback");
            return true;
        }
        if (pausedForCache && !hwdecDirectFailureDetected) {
            stallStageSinceMs = nowMs;
            audioAdvanceFreezeSinceMs = 0L;
            return false;
        }
        boolean surfaceValid = currentSurface != null && currentSurface.isValid();
        boolean hasVideo = Boolean.TRUE.equals(hasVideoTrack) || detectMpvHasVideoTrack();
        // Detect audio-advancing video freeze (MKV plays audio so time-pos moves, while zero video
        // frames render and estimated-vf-fps stays <= 0.1).
        if (foreground
                && wantPlay
                && !paused
                && !mpvSeeking
                && !eofReached
                && hasVideo
                && surfaceValid
                && observedEstimatedVfFps <= 0.1) {
            if (audioAdvanceFreezeSinceMs <= 0L || audioAdvanceFreezeStartPosSec < 0.0) {
                audioAdvanceFreezeSinceMs = nowMs;
                audioAdvanceFreezeStartPosSec = positionSec;
            } else if (nowMs - audioAdvanceFreezeSinceMs >= AUDIO_ONLY_VIDEO_FREEZE_MS
                    && Math.abs(positionSec - audioAdvanceFreezeStartPosSec) >= 1.0) {
                videoFramesConfirmed = false;
                playbackProgressConfirmed = false;
                audioAdvanceFreezeSinceMs = nowMs;
                audioAdvanceFreezeStartPosSec = positionSec;
            }
        } else {
            audioAdvanceFreezeSinceMs = 0L;
            audioAdvanceFreezeStartPosSec = -1.0;
        }
        if (stallStageSinceMs <= 0L) {
            stallStageSinceMs = nowMs;
        }
        long elapsedMs = Math.max(0L, nowMs - stallStageSinceMs);
        String activeHw = !hwdecCurrent.isEmpty() ? hwdecCurrent : configuredHwdec;
        StallRecoveryAction action =
                evaluatePlaybackStallAction(
                        prepared,
                        foreground,
                        wantPlay,
                        paused,
                        mpvSeeking,
                        eofReached,
                        hasVideo,
                        surfaceValid,
                        playbackProgressConfirmed,
                        hwdecDirectFailureDetected,
                        pausedForCache,
                        stallRecoveryStage,
                        elapsedMs,
                        activeHw,
                        forceDvToneMap);
        if (action == StallRecoveryAction.NONE) return false;

        if (action == StallRecoveryAction.DOWNGRADE_TO_MEDIACODEC_COPY) {
            boolean directHwFailure = hwdecDirectFailureDetected;
            stallRecoveryStage = 1;
            stallStageSinceMs = nowMs;
            hwdecDirectFailureDetected = false;
            if (!videoCodec.isEmpty() && (!pausedForCache || directHwFailure)) {
                String updated =
                        addUnsafeCodec(
                                prefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, ""), videoCodec);
                prefs.edit().putString(Prefs.MPV_UNSAFE_DIRECT_CODECS, updated).apply();
            }
            AppLog.w(
                    "MpvPlayer",
                    "stall_recovery stage=1 -> mediacodec-copy codec="
                            + videoCodec
                            + " vo="
                            + currentVo
                            + " ao="
                            + currentAo
                            + " coreIdle="
                            + coreIdle
                            + " pausedForCache="
                            + pausedForCache);
            LIFECYCLE.enqueueCommand(
                    lifecycleGen,
                    MPV_DESTROY_POOL,
                    () -> {
                        if (released || !initialized) return;
                        try {
                            MPVLib.setPropertyString("hwdec", "mediacodec-copy");
                            MPVLib.setPropertyString("hwdec-extra-frames", "0");
                            MPVLib.setPropertyString("cache-pause", "no");
                            if (nativeSurfaceAttached && !voConfigured) {
                                MPVLib.setPropertyString("force-window", "yes");
                                MPVLib.setPropertyString("vo", configuredVo);
                            }
                            MPVLib.setPropertyBoolean("pause", Boolean.FALSE);
                        } catch (Throwable err) {
                            AppLog.w("MpvPlayer", "stage 1 stall recovery failed", err);
                        }
                    });
            return false;
        }

        if (action == StallRecoveryAction.DOWNGRADE_TO_SW_AND_AUDIO_SAFE) {
            // 32-bit Android TV CPUs cannot software-decode 4K / high-res HEVC MKV in real time
            // (which saturates all 4 cores and lags remote input); skip futile SW decode and route
            // straight to hardware Media3 when >= 1080p HEVC/AV1 or >= 4K.
            int vidLongEdge =
                    Math.max(width > 0 ? width : rawWidth, height > 0 ? height : rawHeight);
            String vcLower = videoCodec == null ? "" : videoCodec.toLowerCase(Locale.ROOT);
            boolean heavyHwOnlyStream =
                    !forceDvToneMap
                            && (vidLongEdge >= 3200
                                    || (vidLongEdge >= 1800
                                            && (vcLower.contains("hevc")
                                                    || vcLower.contains("h265")
                                                    || vcLower.contains("av1"))));
            if (heavyHwOnlyStream) {
                stallRecoveryStage = 3;
                stallStageSinceMs = nowMs;
                AppLog.w(
                        "MpvPlayer",
                        "stall_recovery skipping 32-bit SW decode for heavy stream ("
                                + vidLongEdge
                                + "p "
                                + videoCodec
                                + ") -> immediate Media3 fallback");
                return true;
            }
            stallRecoveryStage = 2;
            stallStageSinceMs = nowMs;
            hwdecDirectFailureDetected = false;
            AppLog.w(
                    "MpvPlayer",
                    "stall_recovery stage=2 -> sw+audio-safe codec="
                            + videoCodec
                            + " vo="
                            + currentVo
                            + " ao="
                            + currentAo
                            + " coreIdle="
                            + coreIdle);
            LIFECYCLE.enqueueCommand(
                    lifecycleGen,
                    MPV_DESTROY_POOL,
                    () -> {
                        if (released || !initialized) return;
                        try {
                            MPVLib.setPropertyString("hwdec", "no");
                            MPVLib.setPropertyString("hwdec-extra-frames", "0");
                            MPVLib.setPropertyString("audio-buffer", "0.2");
                            MPVLib.setPropertyString("video-sync", "desync");
                            MPVLib.setPropertyString("cache-pause", "no");
                            if (nativeSurfaceAttached && !voConfigured) {
                                MPVLib.setPropertyString("force-window", "yes");
                                MPVLib.setPropertyString("vo", configuredVo);
                            }
                            MPVLib.setPropertyBoolean("pause", Boolean.FALSE);
                        } catch (Throwable err) {
                            AppLog.w("MpvPlayer", "stage 2 stall recovery failed", err);
                        }
                    });
            return false;
        }

        stallRecoveryStage = 3;
        stallStageSinceMs = nowMs;
        AppLog.w(
                "MpvPlayer",
                "stall_recovery stage=3 -> fallback_engine codec="
                        + videoCodec
                        + " vo="
                        + currentVo
                        + " ao="
                        + currentAo
                        + " pos="
                        + positionSec
                        + " dur="
                        + durationSec);
        return true;
    }

    private static String resolveMpvTarget(Uri uri) {
        if (uri == null) return "";
        String scheme = uri.getScheme();
        if ("file".equalsIgnoreCase(scheme)) {
            String path = uri.getPath();
            if (path != null && !path.isEmpty()) return path;
        }
        if ("content".equalsIgnoreCase(scheme)) {
            String bridged = LocalProxy.registerContentUri(uri);
            if (!bridged.isEmpty()) return bridged;
        }
        return uri.toString();
    }

    @Override
    public void start() {
        onMain(
                () -> {
                    checkState();
                    wantPlay = true;
                    if (audio != null && !focusHeld) {
                        focusHeld =
                                audio.requestAudioFocus(
                                                focusChange,
                                                AudioManager.STREAM_MUSIC,
                                                AudioManager.AUDIOFOCUS_GAIN)
                                        == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                    }
                    queuePauseProperty(false);
                    notifyPlayIntent(true);
                    return null;
                });
    }

    @Override
    public void pause() {
        onMain(
                () -> {
                    wantPlay = false;
                    if (!released && initialized) queuePauseProperty(true);
                    notifyPlayIntent(false);
                    return null;
                });
    }

    private void queuePauseProperty(boolean pause) {
        pendingPause = pause;
        dispatchPauseProperty();
    }

    private void dispatchPauseProperty() {
        if (released || !initialized || pauseCommandQueued) return;
        pauseCommandQueued = true;
        // Some TV builds block in the synchronous native setter. Keep the UI responsive and
        // coalesce rapid toggles while the native worker is busy.
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    Boolean requested = pendingPause;
                    if (released || requested == null) return;
                    boolean succeeded;
                    try {
                        MPVLib.setPropertyBoolean("pause", requested);
                        succeeded = true;
                    } catch (RuntimeException error) {
                        succeeded = false;
                        AppLog.w("MpvPlayer", "Failed to apply play/pause", error);
                    }
                    final boolean applied = succeeded;
                    main.post(
                            () -> {
                                pauseCommandQueued = false;
                                if (released) return;
                                if (!requested.equals(pendingPause)) {
                                    dispatchPauseProperty();
                                    return;
                                }
                                if (applied) paused = requested;
                                pendingPause = null;
                                if (!applied) notifyPlayIntent(!paused);
                            });
                });
    }

    private void handlePlaybackRestart(long serial) {
        if (released || serial != requestedSeekSerial) return;
        Boolean stillSeeking = null;
        try {
            stillSeeking = MPVLib.getPropertyBoolean("seeking");
        } catch (Throwable ignored) {
        }
        if (Boolean.TRUE.equals(stillSeeking)) return;
        Double actual = null;
        try {
            actual = MPVLib.getPropertyDouble("time-pos");
        } catch (Throwable ignored) {
        }
        final Double observed = actual;
        main.post(() -> finishPlaybackRestart(serial, observed));
    }

    private void finishPlaybackRestart(long serial, Double observed) {
        if (released || serial != requestedSeekSerial) return;
        mpvSeeking = false;
        if (observed != null && observed >= 0.0) positionSec = observed;
        long pendingGen = mpvPendingSeekGen;
        if (pendingGen > completedSeekGeneration()) {
            int actualMs = getCurrentPosition();
            int targetMs = lastSeekTargetMs();
            int preMs = lastSeekPrePosMs();
            boolean zeroDistanceNoOpSeek =
                    targetMs >= 0
                            && preMs >= 0
                            && Math.abs(targetMs - preMs) <= 250
                            && Math.abs(actualMs - targetMs) <= 250;
            if (observedSeekSerial == serial || zeroDistanceNoOpSeek) {
                confirmSeekCompleted(pendingGen);
                observeSeekPosition(actualMs);
            }
        }
    }

    @Override
    boolean isSeekInFlight() {
        return super.isSeekInFlight() || mpvSeeking;
    }

    static String resolveMpvSeekMode(boolean liveStream) {
        return "absolute+keyframes";
    }

    static String[] buildMpvSeekCommand(int targetMs, int prePosMs, boolean liveStream) {
        int clamped = Math.max(0, targetMs);
        int cur = Math.max(0, prePosMs);
        if (!liveStream && clamped > cur && (clamped - cur) <= 30_000) {
            return new String[] {"seek", formatMpvStartOption(clamped - cur), "relative+keyframes"};
        }
        return new String[] {"seek", formatMpvStartOption(clamped), resolveMpvSeekMode(liveStream)};
    }

    static String formatMpvStartOption(int startPosMs) {
        int clamped = Math.max(0, startPosMs);
        return String.format(Locale.ROOT, "%.3f", clamped / 1000.0);
    }

    @Override
    public void seekTo(int ms) {
        onMain(
                () -> {
                    checkState();
                    int clamped = Math.max(0, ms);
                    if (!fileLoaded) {
                        initialStartPosMs = clamped;
                        return null;
                    }
                    int prePos = getCurrentPosition();
                    sawEofReached = false;
                    firstObservedPlayPosSec = -1.0;
                    mpvPendingSeekGen = beginSeek(clamped, prePos);
                    final long serial = ++requestedSeekSerial;
                    final String[] seekCmd =
                            buildMpvSeekCommand(clamped, prePos, currentStreamLive);
                    LIFECYCLE.enqueueCommand(
                            lifecycleGen,
                            MPV_DESTROY_POOL,
                            () -> {
                                if (released || serial != requestedSeekSerial) return;
                                issuedSeekSerial = serial;
                                try {
                                    MPVLib.command(seekCmd);
                                } catch (RuntimeException e) {
                                    main.post(
                                            () -> {
                                                if (released || serial != requestedSeekSerial)
                                                    return;
                                                lastError = "MPV_SEEK_FAILED";
                                                if (errorListener != null)
                                                    errorListener.onError(this, -1, 0);
                                            });
                                }
                            });
                    return null;
                });
    }

    @Override
    public boolean isPlaying() {
        Boolean requested = pendingPause;
        return !released && prepared && !(requested != null ? requested : paused);
    }

    @Override
    public int getCurrentPosition() {
        return released
                ? 0
                : (int) Math.min(Integer.MAX_VALUE, Math.max(0L, Math.round(positionSec * 1000.0)));
    }

    @Override
    public int getDuration() {
        return released
                ? 0
                : (int) Math.min(Integer.MAX_VALUE, Math.max(0L, Math.round(durationSec * 1000.0)));
    }

    @Override
    public int getVideoWidth() {
        return released ? 0 : width;
    }

    @Override
    public int getVideoHeight() {
        return released ? 0 : height;
    }

    @Override
    float videoFrameRate() {
        return released ? 0f : containerFpsValue;
    }

    @Override
    public int getAudioSessionId() {
        return 0;
    }

    public void applyLoudnessBoost(int boostDb) {
        configuredLoudnessBoostDb = Math.max(0, Math.min(15, boostDb));
        final int targetVolume = Math.min(200, 100 + configuredLoudnessBoostDb * 6);
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    if (!released && initialized) {
                        try {
                            MPVLib.setPropertyInt("volume", targetVolume);
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    @Override
    public long getFirstFrameMs() {
        return firstFrameMs > 0 ? firstFrameMs : -1L;
    }

    @Override
    public String getLastError() {
        return lastError;
    }

    @Override
    public String getFailureMessage(int code) {
        return "MPV 引擎未能播放当前流。可切换 Media3 或刷新线路重试。";
    }

    @Override
    public String videoResolution() {
        if (released || width <= 0 || height <= 0) return "分辨率未知";
        int longEdge = Math.max(width, height);
        String tier =
                longEdge >= 3800
                        ? "4K "
                        : longEdge >= 2500
                                ? "2K "
                                : longEdge >= 1900 ? "1080P " : longEdge >= 1200 ? "720P " : "";
        StringBuilder sb = new StringBuilder();
        sb.append(tier).append(width).append(" × ").append(height);
        if (!videoCodec.isEmpty()) sb.append(" · ").append(videoCodec.toUpperCase(Locale.ROOT));
        if (!audioCodec.isEmpty()) sb.append(" · ").append(audioCodec.toUpperCase(Locale.ROOT));
        sb.append(" · MPV");
        if (anime4kActive) sb.append(" Anime4K");
        return sb.toString();
    }

    @Override
    public List<String> mediaBadges() {
        if (released) return Collections.emptyList();
        return buildMediaBadges(
                width, height, videoCodec, audioCodec, videoGamma, hwdecCurrent, anime4kActive);
    }

    public boolean isVoConfigured() {
        return !released && voConfigured;
    }

    public boolean isVoConfiguredForSurface(Surface surface) {
        if (released || !initialized || surface == null || !surface.isValid()) return false;
        int targetId = System.identityHashCode(surface);
        if (surface != attachedSurface || targetId != attachedSurfaceId) return false;
        if (voConfigured && voConfiguredSurfaceId == targetId) return true;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncVoConfiguredState();
        }
        return voConfigured && voConfiguredSurfaceId == targetId;
    }

    public long getFileLoadedMs() {
        return fileLoadedMs;
    }

    @Override
    public Boolean hasConfirmedVideoTrack() {
        return hasVideoTrack;
    }

    @Override
    public boolean hasRenderedFirstFrameOnCurrentSurface() {
        // libmpv on Android exposes vo-configured, not a per-surface first-frame presentation
        // event.
        return false;
    }

    @Override
    public String videoOutputStateName() {
        if (Boolean.FALSE.equals(hasVideoTrack)) return "AUDIO_ONLY";
        if (fileLoaded) {
            return voConfigured ? "OUTPUT_UNCONFIRMED" : "VO_UNCONFIGURED";
        }
        return "NONE";
    }

    private static String safeMpvString(String prop) {
        try {
            String v = MPVLib.getPropertyString(prop);
            return v != null ? v.trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Double safeMpvDouble(String prop) {
        try {
            return MPVLib.getPropertyDouble(prop);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Integer safeMpvInt(String prop) {
        try {
            return MPVLib.getPropertyInt(prop);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public void refreshLiveTelemetryAsync(final Runnable onReady) {
        if (released || !initialized) {
            if (onReady != null) main.post(onReady);
            return;
        }
        if (!liveStatsInFlight.compareAndSet(false, true)) {
            return;
        }
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    try {
                        if (released || !initialized) return;
                        JSONObject s = new JSONObject();
                        String pixFmt = safeMpvString("video-params/pixelformat");
                        String hwPixFmt = safeMpvString("video-params/hw-pixelformat");
                        String primaries = safeMpvString("video-params/primaries");
                        String gamma = safeMpvString("video-params/gamma");
                        String colormatrix = safeMpvString("video-params/colormatrix");
                        String colorlevels = safeMpvString("video-params/colorlevels");
                        Double sigPeak = safeMpvDouble("video-params/sig-peak");
                        Double videoBitrate = safeMpvDouble("video-bitrate");
                        Double audioBitrate = safeMpvDouble("audio-bitrate");
                        Double containerFps = safeMpvDouble("container-fps");
                        Double estimatedFps = safeMpvDouble("estimated-vf-fps");
                        Integer voDrops = safeMpvInt("frame-drop-count");
                        Integer decDrops = safeMpvInt("decoder-frame-drop-count");
                        Double avsyncSec = safeMpvDouble("avsync");
                        String videoCodecFull = safeMpvString("video-codec");
                        String videoFormat = safeMpvString("video-format");
                        String audioCodecFull = safeMpvString("audio-codec");
                        Integer audioSampleRate = safeMpvInt("audio-params/samplerate");
                        Integer audioChannels = safeMpvInt("audio-params/channel-count");
                        String audioHrChannels = safeMpvString("audio-params/hr-channels");
                        String currentAo = safeMpvString("current-ao");
                        String audioOutFmt = safeMpvString("audio-out-params/format");
                        Integer audioOutRate = safeMpvInt("audio-out-params/samplerate");
                        Integer audioOutCh = safeMpvInt("audio-out-params/channel-count");
                        String audioOutHrCh = safeMpvString("audio-out-params/hr-channels");
                        String activeAf = safeMpvString("af");
                        Double cacheDurationSec = safeMpvDouble("demuxer-cache-duration");
                        Double cacheFwBytes = safeMpvDouble("demuxer-cache-state/fw-bytes");
                        if (cacheFwBytes == null || cacheFwBytes < 0) {
                            cacheFwBytes = safeMpvDouble("demuxer-cache-state/total-bytes");
                        }
                        String fileFormat = safeMpvString("file-format");
                        Double fileSize = safeMpvDouble("file-size");

                        if (!pixFmt.isEmpty()) s.put("mpv_pixelformat", pixFmt);
                        if (!hwPixFmt.isEmpty()) s.put("mpv_hw_pixelformat", hwPixFmt);
                        if (!primaries.isEmpty()) s.put("mpv_primaries", primaries);
                        if (!gamma.isEmpty()) s.put("mpv_gamma", gamma);
                        if (!colormatrix.isEmpty()) s.put("mpv_colormatrix", colormatrix);
                        if (!colorlevels.isEmpty()) s.put("mpv_colorlevels", colorlevels);
                        if (sigPeak != null && sigPeak > 0) s.put("mpv_sig_peak", sigPeak);
                        if (videoBitrate != null && videoBitrate > 0) {
                            s.put("video_bitrate", Math.round(videoBitrate));
                        }
                        if (audioBitrate != null && audioBitrate > 0) {
                            s.put("audio_bitrate", Math.round(audioBitrate));
                        }
                        if (containerFps != null && containerFps > 0) {
                            s.put("frame_rate", containerFps);
                        }
                        if (estimatedFps != null && estimatedFps > 0) {
                            s.put("measured_fps", estimatedFps);
                        }
                        if (voDrops != null && voDrops >= 0) {
                            s.put("mpv_vo_dropped", voDrops);
                        }
                        if (decDrops != null && decDrops >= 0) {
                            s.put("mpv_decoder_dropped", decDrops);
                        }
                        if (avsyncSec != null
                                && !Double.isNaN(avsyncSec)
                                && !Double.isInfinite(avsyncSec)) {
                            s.put("avsync_ms", avsyncSec * 1000.0);
                        }
                        if (!videoCodecFull.isEmpty()) s.put("mpv_video_codec", videoCodecFull);
                        if (!videoFormat.isEmpty()) s.put("mpv_video_format", videoFormat);
                        if (!audioCodecFull.isEmpty()) s.put("mpv_audio_codec", audioCodecFull);
                        if (audioSampleRate != null && audioSampleRate > 0) {
                            s.put("audio_sample_rate", audioSampleRate);
                        }
                        if (audioChannels != null && audioChannels > 0) {
                            s.put("audio_channels", audioChannels);
                        }
                        if (!audioHrChannels.isEmpty()) s.put("audio_hr_channels", audioHrChannels);
                        if (!currentAo.isEmpty()) s.put("mpv_current_ao", currentAo);
                        if (!audioOutFmt.isEmpty()) s.put("mpv_audio_out_format", audioOutFmt);
                        if (audioOutRate != null && audioOutRate > 0) {
                            s.put("audio_track_sample_rate", audioOutRate);
                        }
                        if (audioOutCh != null && audioOutCh > 0) {
                            s.put("audio_track_channels", audioOutCh);
                        }
                        if (!audioOutHrCh.isEmpty())
                            s.put("mpv_audio_out_hr_channels", audioOutHrCh);
                        if (!activeAf.isEmpty()) s.put("mpv_af", activeAf);
                        if (cacheDurationSec != null && cacheDurationSec >= 0) {
                            s.put("buffered_duration_ms", Math.round(cacheDurationSec * 1000.0));
                        }
                        if (cacheFwBytes != null && cacheFwBytes >= 0) {
                            s.put("buffer_allocated_bytes", Math.round(cacheFwBytes));
                        }
                        if (!fileFormat.isEmpty()) s.put("container_format", fileFormat);
                        if (fileSize != null && fileSize > 0) {
                            s.put("content_length_bytes", Math.round(fileSize));
                        }
                        liveMpvStats = s;
                    } catch (Throwable ignored) {
                    } finally {
                        liveStatsInFlight.set(false);
                        if (onReady != null && !released) {
                            main.post(onReady);
                        }
                    }
                });
    }

    @Override
    public JSONObject playbackTelemetry() {
        JSONObject info = new JSONObject();
        try {
            info.put("engine", "mpv");
            info.put("engine_label", "MPV (libmpv)");
            info.put("playing", !paused && !eofReached);
            info.put("speed", speed);
            info.put("position_ms", Math.round(Math.max(0.0, positionSec) * 1000.0));
            info.put("duration_ms", Math.round(Math.max(0.0, durationSec) * 1000.0));
            info.put("vo", currentVo.isEmpty() ? configuredVo : currentVo);
            info.put("configured_vo", configuredVo);
            info.put("vo_configured", voConfigured);
            info.put("hwdec", hwdecCurrent.isEmpty() ? configuredHwdec : hwdecCurrent);
            info.put("hwdec_current", hwdecCurrent);
            info.put("video_decoder", hwdecCurrent.isEmpty() ? configuredHwdec : hwdecCurrent);
            info.put("video_mime", videoCodec);
            info.put("audio_mime", audioCodec);
            info.put("audio_decoder", audioCodec);
            info.put("width", width > 0 ? width : rawWidth);
            info.put("height", height > 0 ? height : rawHeight);
            info.put("anime4k", anime4kActive);
            info.put("hdr_tone_mapping", hdrToneMappingActive);
            info.put("hdr_compute_peak", resolveHdrComputePeak(is64BitProcess()));
            info.put(
                    "target_colorspace_hint",
                    resolveTargetColorspaceHint(supportsAndroidEglHdrPassthrough()));
            info.put("dv5_gl_tonemap", forceDvToneMap);
            info.put("mpv_display_hdr", configuredDisplayHdr);
            info.put("mpv_audio_spdif", configuredAudioSpdif);
            info.put("audio_loudness_boost_db", configuredLoudnessBoostDb);
            if (!videoGamma.isEmpty()) info.put("mpv_gamma", videoGamma);
            if (configuredMaxCacheBytes > 0) {
                info.put("buffer_target_bytes", configuredMaxCacheBytes);
            }
            info.put("file_loaded_ms", fileLoadedMs);
            info.put("first_frame_ms", firstFrameMs);
            info.put("output_state", videoOutputStateName());
            info.put("media_url", mediaUri != null ? mediaUri.toString() : "");
            info.put("last_error", lastError != null ? lastError : "");

            JSONObject live = liveMpvStats;
            if (live != null) {
                java.util.Iterator<String> keys = live.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    info.put(k, live.get(k));
                }
            }
        } catch (Exception ignored) {
        }
        return info;
    }

    @Override
    public JSONObject decoderDiagnostics() {
        JSONObject info = new JSONObject();
        try {
            info.put("engine", "mpv");
            info.put("vo", configuredVo);
            info.put("current_vo", currentVo);
            info.put("vo_configured", voConfigured);
            info.put("hwdec", hwdecCurrent.isEmpty() ? configuredHwdec : hwdecCurrent);
            info.put("video_decoder", hwdecCurrent.isEmpty() ? configuredHwdec : hwdecCurrent);
            info.put("audio_decoder", audioCodec);
            info.put("video_mime", videoCodec);
            info.put("audio_mime", audioCodec);
            info.put("width", width);
            info.put("height", height);
            info.put("anime4k", anime4kActive);
            info.put("hdr_tone_mapping", hdrToneMappingActive);
            info.put("file_loaded_ms", fileLoadedMs);
            info.put("first_frame_ms", firstFrameMs);
            info.put("output_state", videoOutputStateName());
            if (hasVideoTrack != null) {
                info.put("has_video_track", hasVideoTrack.booleanValue());
            }
        } catch (Exception ignored) {
        }
        return info;
    }

    @Override
    public String playbackInfo() {
        StringBuilder sb = new StringBuilder("MPV (");
        sb.append(configuredVo).append(")\n视频：");
        sb.append(videoCodec.isEmpty() ? "尚未识别" : videoCodec)
                .append(" · ")
                .append(hwdecCurrent.isEmpty() ? configuredHwdec : hwdecCurrent)
                .append("\n音频：")
                .append(audioCodec.isEmpty() ? "尚未识别" : audioCodec)
                .append("\n")
                .append(width)
                .append(" × ")
                .append(height);
        if (hdrToneMappingActive) {
            sb.append(
                    "gpu-next".equalsIgnoreCase(configuredVo)
                            ? "\nHDR 映射：libplacebo SDR 色调映射"
                            : "\nHDR 映射：OpenGL ES SDR 色调映射");
        }
        if (anime4kActive) sb.append("\n超分滤镜：Anime4K CNN x2");
        if (!lastError.isEmpty()) sb.append("\n").append(lastError);
        return sb.toString();
    }

    @Override
    public void addExternalSubtitle(Uri subtitle, String name, String mime) {
        onMain(
                () -> {
                    checkState();
                    if (subtitle != null) {
                        final String resolvedSub = resolveMpvTarget(subtitle);
                        final String cleanTitle = name == null ? "" : name.trim();
                        if (!resolvedSub.isEmpty()) {
                            LIFECYCLE.enqueueCommand(
                                    lifecycleGen,
                                    MPV_DESTROY_POOL,
                                    () -> {
                                        if (!released && initialized) {
                                            try {
                                                if (!cleanTitle.isEmpty()) {
                                                    MPVLib.command(
                                                            new String[] {
                                                                "sub-add",
                                                                resolvedSub,
                                                                "select",
                                                                cleanTitle
                                                            });
                                                } else {
                                                    MPVLib.command(
                                                            new String[] {
                                                                "sub-add", resolvedSub, "select"
                                                            });
                                                }
                                                MPVLib.setPropertyString("sub-visibility", "yes");
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    });
                        }
                    }
                    return null;
                });
    }

    @Override
    public void setSpeed(float value) {
        onMain(
                () -> {
                    checkState();
                    speed = Math.max(0.25f, Math.min(4.0f, value));
                    final double targetSpeed = speed;
                    final boolean wantScaletempo =
                            shouldEnableScaletempo(speed, configuredAudioSpdif);
                    LIFECYCLE.enqueueCommand(
                            lifecycleGen,
                            MPV_DESTROY_POOL,
                            () -> {
                                if (!released && initialized) {
                                    try {
                                        if (wantScaletempo != scaletempoActive) {
                                            MPVLib.setPropertyString(
                                                    "af", wantScaletempo ? "scaletempo" : "");
                                            scaletempoActive = wantScaletempo;
                                        }
                                        MPVLib.setPropertyDouble("speed", targetSpeed);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            });
                    return null;
                });
    }

    @Override
    public float getSpeed() {
        return speed;
    }

    @Override
    public void setRepeatOne(boolean repeat) {
        onMain(
                () -> {
                    checkState();
                    repeatOne = repeat;
                    final String loopVal = repeat ? "inf" : "no";
                    LIFECYCLE.enqueueCommand(
                            lifecycleGen,
                            MPV_DESTROY_POOL,
                            () -> {
                                if (!released && initialized) {
                                    try {
                                        MPVLib.setPropertyString("loop-file", loopVal);
                                    } catch (Throwable ignored) {
                                    }
                                }
                            });
                    return null;
                });
    }

    private String mpvTrackType(int type) {
        if (type == C.TRACK_TYPE_VIDEO) return "video";
        if (type == C.TRACK_TYPE_AUDIO) return "audio";
        if (type == C.TRACK_TYPE_TEXT) return "sub";
        return "";
    }

    private void refreshTrackSnapshot() {
        if (released || !initialized || !fileLoaded) return;
        if (trackRefreshInFlight) {
            trackRefreshPending = true;
            return;
        }
        trackRefreshInFlight = true;
        final int generation = trackGeneration;
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    JSONArray snapshot = null;
                    try {
                        if (generation == trackGeneration && !released)
                            snapshot = readTrackSnapshot(generation);
                    } catch (Exception error) {
                        AppLog.w("MpvPlayer", "Failed to refresh playback tracks", error);
                    }
                    final JSONArray result = snapshot;
                    main.post(
                            () -> {
                                trackRefreshInFlight = false;
                                if (released) return;
                                if (generation == trackGeneration && result != null) {
                                    trackSnapshot = result;
                                    if (hasVideoTrack == null) {
                                        boolean hasVideo = detectMpvHasVideoTrack();
                                        hasVideoTrack = hasVideo;
                                        notifyVideoTrackPresence(hasVideo);
                                    }
                                    if (audioTracksChangedListener != null)
                                        audioTracksChangedListener.onAudioTracksChanged();
                                    if (textTracksChangedListener != null)
                                        textTracksChangedListener.onTextTracksChanged();
                                }
                                if (trackRefreshPending) {
                                    trackRefreshPending = false;
                                    refreshTrackSnapshot();
                                }
                            });
                });
    }

    private JSONArray readTrackSnapshot(int generation) throws Exception {
        // Read individual libmpv properties on the native worker. The aggregate track-list
        // property is an MPV node, and fetching its string form can stall on TV devices.
        Integer count = MPVLib.getPropertyInt("track-list/count");
        if (count == null) return null;
        int limit = Math.min(Math.max(0, count), MAX_TRACK_SNAPSHOT_COUNT);
        JSONArray snapshot = new JSONArray();
        for (int i = 0; i < limit && !released && generation == trackGeneration; i++) {
            // Yield immediately if the user pressed Play/Pause or Seek on the remote so multi-track
            // MKVs (30-50 subtitle tracks) never block remote control responsiveness.
            if (pendingPause != null || requestedSeekSerial != issuedSeekSerial) {
                main.post(
                        () -> {
                            if (!released) {
                                trackRefreshPending = true;
                            }
                        });
                return null;
            }
            String key = "track-list/" + i + "/";
            Integer id = MPVLib.getPropertyInt(key + "id");
            String type = MPVLib.getPropertyString(key + "type");
            if (id == null || type == null) continue;
            JSONObject track = new JSONObject();
            track.put("id", id);
            track.put("type", type);
            track.put("selected", Boolean.TRUE.equals(MPVLib.getPropertyBoolean(key + "selected")));
            track.put("codec", MPVLib.getPropertyString(key + "codec"));
            if ("video".equals(type)) {
                track.put("demux-w", MPVLib.getPropertyInt(key + "demux-w"));
                track.put("demux-h", MPVLib.getPropertyInt(key + "demux-h"));
            } else {
                track.put("title", MPVLib.getPropertyString(key + "title"));
                track.put("lang", MPVLib.getPropertyString(key + "lang"));
                if ("audio".equals(type)) {
                    track.put(
                            "demux-channel-count",
                            MPVLib.getPropertyInt(key + "demux-channel-count"));
                }
            }
            snapshot.put(track);
        }
        return snapshot;
    }

    boolean hasTrackSnapshot() {
        return trackSnapshot != null;
    }

    private List<JSONObject> mpvTracks(int type) {
        List<JSONObject> out = new ArrayList<>();
        String target = mpvTrackType(type);
        if (target.isEmpty() || released || !initialized) return out;
        JSONArray snapshot = trackSnapshot;
        if (snapshot == null) return out;
        for (int i = 0; i < snapshot.length(); i++) {
            JSONObject item = snapshot.optJSONObject(i);
            if (item != null && target.equals(item.optString("type"))) out.add(item);
        }
        return out;
    }

    @Override
    public List<String> trackLabels(int type) {
        return onMain(
                () -> {
                    List<String> labels = new ArrayList<>();
                    List<JSONObject> tracks = mpvTracks(type);
                    for (int i = 0; i < tracks.size(); i++) {
                        JSONObject t = tracks.get(i);
                        boolean selected = t.optBoolean("selected", false);
                        String title = t.optString("title", "").trim();
                        String lang = t.optString("lang", "").trim();
                        String codec = t.optString("codec", "").trim();
                        String label;
                        if (type == C.TRACK_TYPE_VIDEO) {
                            int w = t.optInt("demux-w", 0);
                            int h = t.optInt("demux-h", 0);
                            label = w > 0 && h > 0 ? (w + "×" + h) : ("视频轨 " + (i + 1));
                            if (!codec.isEmpty()) label += " · " + codec.toUpperCase(Locale.ROOT);
                        } else {
                            label =
                                    !title.isEmpty()
                                            ? title
                                            : (!lang.isEmpty() ? lang : "轨道 " + (i + 1));
                            int ch = t.optInt("demux-channel-count", 0);
                            if (ch > 0) label += " · " + ch + " 声道";
                            if (!codec.isEmpty()) label += " · " + codec.toUpperCase(Locale.ROOT);
                        }
                        labels.add((selected ? "✓ " : "") + label);
                    }
                    return labels;
                });
    }

    @Override
    public boolean supportsAdaptiveVideoBitrate() {
        return false;
    }

    @Override
    public void selectTrack(int type, int index) {
        if (released || !initialized) return;
        String property =
                type == C.TRACK_TYPE_VIDEO
                        ? "vid"
                        : type == C.TRACK_TYPE_AUDIO
                                ? "aid"
                                : type == C.TRACK_TYPE_TEXT ? "sid" : "";
        if (property.isEmpty()) return;
        final String selection;
        if (index < 0) {
            selection = index == -2 ? "no" : "auto";
            if (type == C.TRACK_TYPE_VIDEO) setManualVideoTrackOverride(index == -2);
        } else {
            List<JSONObject> tracks = mpvTracks(type);
            if (index >= tracks.size()) return;
            selection = String.valueOf(tracks.get(index).optInt("id"));
            if (type == C.TRACK_TYPE_VIDEO) setManualVideoTrackOverride(true);
        }
        final int generation = trackGeneration;
        LIFECYCLE.enqueueCommand(
                lifecycleGen,
                MPV_DESTROY_POOL,
                () -> {
                    if (released || generation != trackGeneration) return;
                    try {
                        MPVLib.setPropertyString(property, selection);
                    } catch (RuntimeException error) {
                        AppLog.w("MpvPlayer", "Failed to select playback track", error);
                    }
                    main.post(this::refreshTrackSnapshot);
                });
    }

    @Override
    public void release() {
        onMain(
                () -> {
                    releaseInternal();
                    return null;
                });
    }

    private void releaseInternal() {
        if (released) return;
        released = true;
        markBaseReleased();
        prepared = false;
        deferredLoadTask = null;
        deferredLoadSerial++;
        pendingPause = null;
        main.removeCallbacksAndMessages(null);
        if (audio != null && focusHeld) {
            audio.abandonAudioFocus(focusChange);
            focusHeld = false;
        }
        final boolean wasInitialized = initialized;
        final boolean hadSurface = surfaceAttached;
        initialized = false;
        surfaceAttached = false;
        attachedSurface = null;
        attachedSurfaceId = 0;
        voConfigured = false;
        voConfiguredSurfaceId = 0;
        if (activeInstance == this) {
            activeInstance = null;
        }
        if (nativeCreated) {
            nativeCreated = false;
            if (wasInitialized) {
                // Pause and surface detachment can block just as long as destroy on a stalled
                // stream.
                pendingNativeDestroy =
                        LIFECYCLE.scheduleDestroy(
                                lifecycleGen,
                                MPV_DESTROY_POOL,
                                () -> destroyNativePlayer(true, hadSurface));
            } else {
                // Only invoke MPVLib.destroy() if MPVLib.init() actually started the native event
                // thread; calling destroy() before init() passes an uninitialized pthread_t to
                // pthread_join() in libplayer.so, aborting the process with SIGABRT on Bionic.
                // Disable MPV for the remainder of this process so a subsequent MPVLib.create()
                // cannot abort with die("mpv is already initialized").
                available = Boolean.FALSE;
                LIFECYCLE.abortCreateLease(lifecycleGen);
            }
        } else {
            LIFECYCLE.abortCreateLease(lifecycleGen);
        }
    }

    private void destroyNativePlayer(boolean wasInitialized, boolean hadSurface) {
        if (!wasInitialized) return;
        try {
            MPVLib.removeLogObserver(logObserver);
        } catch (Throwable ignored) {
        }
        try {
            MPVLib.removeObserver(observer);
        } catch (Throwable ignored) {
        }
        try {
            MPVLib.setPropertyBoolean("pause", Boolean.TRUE);
        } catch (Throwable ignored) {
        }
        if (hadSurface || nativeSurfaceAttached) {
            try {
                MPVLib.setPropertyString("force-window", "no");
            } catch (Throwable ignored) {
            }
            try {
                MPVLib.setPropertyString("vo", "null");
            } catch (Throwable ignored) {
            }
            try {
                MPVLib.detachSurface();
            } catch (Throwable ignored) {
            }
            nativeSurfaceAttached = false;
        }
        MPVLib.destroy();
    }

    private void checkState() {
        if (released || !initialized) throw new IllegalStateException("MPV player released");
    }

    private <T> T onMain(Callable<T> work) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return work.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        FutureTask<T> task = new FutureTask<>(work);
        if (!main.post(task)) throw new IllegalStateException("Main looper unavailable");
        try {
            return task.get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("MPV call interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IllegalStateException(cause);
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(false);
            throw new IllegalStateException("MPV UI thread timed out", e);
        }
    }
}
