package com.pilipala.marcomovie;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Permanent behavioral regression suite for Android TV click-to-play crash hardening (TCL
 * tcl_m7642 Android 9 API 28 / 192 MB heap / armeabi-v7a / engine=0, decoder=0, output=0).
 */
public final class TvClickToPlayCrashHardeningChecks {
    private static int passed;
    private static File repoRoot;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
    }

    private static String readTvSource(String relPath) throws Exception {
        File f = new File(repoRoot, "android-tv/src/main/java/" + relPath);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private static void testMediaCodecAsyncQueueingGate() throws Exception {
        check(
                !DecoderRenderersFactory.shouldForceAsyncMediaCodecQueueing(23)
                        && !DecoderRenderersFactory.shouldForceAsyncMediaCodecQueueing(26)
                        && !DecoderRenderersFactory.shouldForceAsyncMediaCodecQueueing(28)
                        && !DecoderRenderersFactory.shouldForceAsyncMediaCodecQueueing(29)
                        && !DecoderRenderersFactory.shouldForceAsyncMediaCodecQueueing(30),
                "MediaCodec async queueing must not be forced on Android 6-10 (API 23-30)");
        check(
                DecoderRenderersFactory.shouldForceAsyncMediaCodecQueueing(31)
                        && DecoderRenderersFactory.shouldForceAsyncMediaCodecQueueing(34),
                "MediaCodec async queueing remains enabled on API 31+");
        String src = readTvSource("com/pilipala/marcomovie/DecoderRenderersFactory.java");
        check(
                src.contains("shouldForceAsyncMediaCodecQueueing(Build.VERSION.SDK_INT)")
                        && !src.contains(
                                "if (Build.VERSION.SDK_INT >= 26) {\n            // Offload"),
                "DecoderRenderersFactory gates forceEnableMediaCodecAsynchronousQueueing via API 31+ helper");
    }

    private static void testMpvAvailabilityLazyShortCircuit() throws Exception {
        AtomicInteger probes = new AtomicInteger();
        PlaybackController.AvailabilityCheck probe =
                () -> {
                    probes.incrementAndGet();
                    return true;
                };

        // Default engine=0, decoder=0, output=0 with no MPV fallback: MUST NOT touch
        // MpvPlayer.isAvailable()
        check(
                !PlaybackController.shouldSelectAutoMpv(false, false, false, false, probe)
                        && probes.get() == 0,
                "shouldSelectAutoMpv does not call MpvPlayer.isAvailable() on default engine=0 playback");
        check(
                !PlaybackController.shouldUseMpvEngine(
                                false, false, false, false, "", 0, false, false, probe)
                        && probes.get() == 0,
                "shouldUseMpvEngine does not call MpvPlayer.isAvailable() when engine=0 and no MPV fallback");

        // DRM active with engPref=3: must short-circuit before calling MpvPlayer.isAvailable()
        check(
                !PlaybackController.shouldUseMpvEngine(
                                false, false, false, false, "widevine", 3, false, false, probe)
                        && probes.get() == 0,
                "shouldUseMpvEngine short-circuits DRM streams before loading libmpv");

        // Explicit MPV engine or fallback: probes exactly once and returns true
        check(
                PlaybackController.shouldSelectAutoMpv(false, false, true, false, probe)
                        && probes.get() == 1,
                "shouldSelectAutoMpv probes MpvPlayer.isAvailable() when DV MPV fallback is active");
        check(
                PlaybackController.shouldUseMpvEngine(
                                false, false, false, false, "", 3, false, false, probe)
                        && probes.get() == 2,
                "shouldUseMpvEngine probes MpvPlayer.isAvailable() when user selects MPV engine=3");

        String ctrlSrc = readTvSource("com/pilipala/marcomovie/PlaybackController.java");
        check(
                ctrlSrc.contains("shouldSelectAutoMpv(")
                        && ctrlSrc.contains("shouldUseMpvEngine(")
                        && !ctrlSrc.contains(
                                "&& MpvPlayer.isAvailable()\n                        && (ep.media.optBoolean"),
                "PlaybackController routes playerPage and PLAYER_INIT MPV checks through lazy helpers");
    }

    private static void testTvEpisodeStillPixelCopyGuard() throws Exception {
        check(
                VideoOutput.shouldSkipEpisodePictureCapture(true, true, false, false),
                "TV SurfaceView skips PixelCopy for watched-episode stills");
        check(
                !VideoOutput.shouldSkipEpisodePictureCapture(false, true, false, false),
                "TV TextureView compatible mode still permits episode-still capture");
        check(
                !VideoOutput.shouldSkipEpisodePictureCapture(true, false, false, false),
                "Non-TV SDR SurfaceView retains episode-still capture");
        check(
                VideoOutput.shouldSkipEpisodePictureCapture(true, false, true, false)
                        && VideoOutput.shouldSkipEpisodePictureCapture(true, false, false, true),
                "HDR and external native renderers skip SurfaceView PixelCopy");
        String voSrc = readTvSource("com/pilipala/marcomovie/VideoOutput.java");
        check(
                voSrc.contains("shouldSkipEpisodePictureCapture("),
                "VideoOutput.readEpisodePicture enforces TV SurfaceView PixelCopy guard");
    }

    private static void test192MbMemoryAndGpuBudgets() throws Exception {
        check(
                PlaybackController.prePlaybackCacheTrimMode(false, 128)
                                == PlaybackController.PRE_PLAYBACK_TRIM_FULL
                        && PlaybackController.prePlaybackCacheTrimMode(false, 192)
                                == PlaybackController.PRE_PLAYBACK_TRIM_FULL
                        && PlaybackController.prePlaybackCacheTrimMode(true, 512)
                                == PlaybackController.PRE_PLAYBACK_TRIM_FULL,
                "192 MB and low-RAM TVs perform full pre-playback image/backdrop cache trim");
        check(
                PlaybackController.prePlaybackCacheTrimMode(false, 256)
                                == PlaybackController.PRE_PLAYBACK_TRIM_SOFT
                        && PlaybackController.prePlaybackCacheTrimMode(false, 512)
                                == PlaybackController.PRE_PLAYBACK_TRIM_NONE,
                "256 MB TVs soft-trim caches (protecting Home posters); >256 MB skips eviction");

        MoviePlayer.LoadControlProfile p128 =
                MoviePlayer.resolveLoadControlProfile(128, false, 30, false);
        MoviePlayer.LoadControlProfile p192 =
                MoviePlayer.resolveLoadControlProfile(192, false, 30, false);
        MoviePlayer.LoadControlProfile p256 =
                MoviePlayer.resolveLoadControlProfile(256, false, 30, false);
        MoviePlayer.LoadControlProfile p512 =
                MoviePlayer.resolveLoadControlProfile(512, false, 30, false);
        check(
                p128.targetBufferBytes == 16 * 1024 * 1024
                        && p192.targetBufferBytes == 24 * 1024 * 1024
                        && p192.maxBufferMs == 20_000
                        && p256.targetBufferBytes == 32 * 1024 * 1024
                        && p512.targetBufferBytes == 64 * 1024 * 1024,
                "resolveLoadControlProfile caps 192 MB TVs at 24 MiB / 20s without disturbing 128/256/512 tiers");

        int cap192 =
                TvExoLoadControl.targetBytes(
                        p192.targetBufferBytes, true, 192, false, 144L * 1024 * 1024);
        int cap256 =
                TvExoLoadControl.targetBytes(
                        p256.targetBufferBytes, true, 256, false, 192L * 1024 * 1024);
        check(
                cap192 == 24 * 1024 * 1024 && cap256 == 64 * 1024 * 1024,
                "TvExoLoadControl disables 4K heap expansion on 192 MB TVs while preserving 256 MB behavior");

        check(
                !TvPlatformCodecList.isMemoryClassEligible(128)
                        && !TvPlatformCodecList.isMemoryClassEligible(192)
                        && TvPlatformCodecList.isMemoryClassEligible(256),
                "TvPlatformCodecList skips concurrent MediaCodecList prewarm on 192 MB Android 9 TVs");

        String ffmpegSrc = readTvSource("androidx/media3/decoder/ffmpeg/FfmpegAudioRenderer.java");
        int audioIdx = ffmpegSrc.indexOf("if (!MimeTypes.isAudio(mimeType))");
        int codecIdx = ffmpegSrc.indexOf("FfmpegLibrary.getCodecName(mimeType) == null");
        int availIdx = ffmpegSrc.indexOf("!FfmpegLibrary.isAvailable()");
        check(
                audioIdx > 0 && codecIdx > audioIdx && availIdx > codecIdx,
                "FfmpegAudioRenderer checks MimeTypes.isAudio and codec table before dlopen(libffmpegJNI.so) with exact return codes");

        String transitionSrc = readTvSource("com/pilipala/marcomovie/PlayerTransitionHelper.java");
        int restoreBeforeIdx =
                transitionSrc.indexOf("if (detailLayer != null && promoteDetailLayer)");
        int completeIdx =
                transitionSrc.indexOf(
                        "if (onComplete != null) onComplete.run();", restoreBeforeIdx);
        check(
                restoreBeforeIdx > 0 && completeIdx > restoreBeforeIdx,
                "PlayerTransitionHelper releases LAYER_TYPE_HARDWARE FBO before onComplete launches playerPage");

        String guideSrc = readTvSource("com/pilipala/marcomovie/TvFirstPlayGuideOverlay.java");
        check(
                guideSrc.contains("releaseHardwareLayer()")
                        && guideSrc.contains("setLayerType(LAYER_TYPE_NONE, null)"),
                "TvFirstPlayGuideOverlay releases LAYER_TYPE_HARDWARE on dismiss and detach");
    }

    private static void testPreApi30BreadcrumbAndOomSafeCrashPersistence(File tempRoot)
            throws Exception {
        File dir = new File(tempRoot, "crash_breadcrumb_case");
        dir.mkdirs();
        long crashTs = System.currentTimeMillis() - 5000L;

        // 1. Prior PID enters PLAYER_OPENING and dies abruptly (native crash / LMK on Android 9)
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.PLAYER_OPENING,
                4242,
                crashTs,
                0,
                0,
                0,
                136,
                "0.7.24");
        check(
                CrashReportStore.phaseBreadcrumbFile(dir).isFile(),
                "Pre-API-30 PLAYER_OPENING writes sanitized breadcrumb file outside crash_reports/");

        // 2. Fresh relaunch PID 9001 transitions through STARTUP and HOME_READY before harvest
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.STARTUP,
                9001,
                crashTs + 2000L,
                -1,
                -1,
                0,
                136,
                "0.7.24");
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.HOME_READY,
                9001,
                crashTs + 3000L,
                -1,
                -1,
                0,
                136,
                "0.7.24");
        check(
                CrashReportStore.phaseBreadcrumbFile(dir).isFile(),
                "Fresh PID STARTUP/HOME_READY must never clobber a prior crashed PID breadcrumb");

        // 3. Same-PID harvest does NOT emit a false crash while still opening
        CrashReportStore.CrashReport samePidTpl = new CrashReportStore.CrashReport();
        samePidTpl.sdkInt = 28;
        check(
                !CrashReportStore.collectPreApi30Breadcrumb(dir, 4242, crashTs + 4000L, samePidTpl),
                "Active PID does not harvest its own PLAYER_OPENING breadcrumb");

        // 4. Relaunched PID 9001 on upgraded 0.7.25 (137) harvests 0.7.24 (136) breadcrumb and
        // preserves original version
        CrashReportStore.CrashReport tpl = new CrashReportStore.CrashReport();
        tpl.appVersion = "0.7.25";
        tpl.appVersionCode = 137;
        tpl.sdkInt = 28;
        tpl.memoryClassMb = 192;
        tpl.deviceModel = "tcl_m7642";
        check(
                CrashReportStore.collectPreApi30Breadcrumb(dir, 9001, crashTs + 5000L, tpl),
                "Relaunched PID harvests prior PLAYER_OPENING breadcrumb on Android 9");
        check(
                !CrashReportStore.phaseBreadcrumbFile(dir).exists(),
                "Harvesting deletes consumed breadcrumb file");

        List<CrashReportStore.CrashReport> reports = CrashReportStore.loadReports(dir);
        check(reports.size() == 1, "Exactly one pre-API-30 exit report is persisted");
        CrashReportStore.CrashReport harvested = reports.get(0);
        check(
                CrashReportStore.KIND_NATIVE.equals(harvested.kind)
                        && "0.7.24".equals(harvested.appVersion)
                        && harvested.appVersionCode == 136
                        && harvested.playbackSnapshot.contains("engine=0, decoder=0, output=0")
                        && harvested.stackTrace.contains("PriorPid: 4242")
                        && !harvested.stackTrace.contains("http://")
                        && !harvested.stackTrace.contains("https://"),
                "Harvested report preserves original version 0.7.24 (136), KIND_NATIVE details, and zero URLs");

        // 4b. Early relaunch play click before startup prompt harvests prior PID instead of
        // clobbering it
        File earlyDir = new File(tempRoot, "crash_early_relaunch");
        earlyDir.mkdirs();
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                earlyDir,
                CrashReportStore.ExitPhase.PLAYER_OPENING,
                3100,
                crashTs,
                0,
                0,
                0,
                136,
                "0.7.24");
        CrashReportStore.CrashReport earlyTpl = new CrashReportStore.CrashReport();
        earlyTpl.sdkInt = 28;
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                earlyDir,
                CrashReportStore.ExitPhase.PLAYER_OPENING,
                3200,
                crashTs + 2000L,
                0,
                0,
                0,
                136,
                "0.7.24",
                earlyTpl);
        List<CrashReportStore.CrashReport> earlyHarvested = CrashReportStore.loadReports(earlyDir);
        check(
                earlyHarvested.size() == 1
                        && earlyHarvested.get(0).stackTrace.contains("PriorPid: 3100")
                        && CrashReportStore.phaseBreadcrumbFile(earlyDir).isFile(),
                "Early play click after relaunch harvests prior-PID crash before writing new-PID breadcrumb");

        // 4c. clearAll deletes breadcrumb file too
        CrashReportStore.clearAll(earlyDir);
        check(
                !CrashReportStore.phaseBreadcrumbFile(earlyDir).exists()
                        && CrashReportStore.loadReports(earlyDir).isEmpty(),
                "clearAll cleans both crash reports and pre-API-30 breadcrumb file");

        // 5. Second harvest returns false (idempotent)
        check(
                !CrashReportStore.collectPreApi30Breadcrumb(
                        dir, 9001, crashTs + 6000L, new CrashReportStore.CrashReport()),
                "Repeated harvest does not duplicate report");

        // 6. Clean PLAYER_OPENING -> PLAYER_PREPARED clears same-PID breadcrumb (zero false
        // positives)
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.PLAYER_OPENING,
                5000,
                crashTs + 20_000L,
                0,
                0,
                0,
                136,
                "0.7.24");
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.PLAYER_PREPARED,
                5000,
                crashTs + 20_500L,
                0,
                0,
                0,
                136,
                "0.7.24");
        check(
                !CrashReportStore.phaseBreadcrumbFile(dir).exists(),
                "Clean PLAYER_PREPARED removes same-PID breadcrumb");

        // 7. Dedupe against an already-recorded Java crash within +/-15s
        File dedupeDir = new File(tempRoot, "crash_dedupe_case");
        dedupeDir.mkdirs();
        long javaTs = System.currentTimeMillis() - 2000L;
        CrashReportStore.CrashReport javaRep = new CrashReportStore.CrashReport();
        javaRep.id = "crash_java_existing";
        javaRep.timestampMs = javaTs;
        javaRep.kind = CrashReportStore.KIND_JAVA;
        javaRep.summary = "existing java crash";
        CrashReportStore.saveReport(dedupeDir, javaRep);
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dedupeDir,
                CrashReportStore.ExitPhase.PLAYER_OPENING,
                7777,
                javaTs - 1000L,
                0,
                0,
                0,
                136,
                "0.7.24");
        check(
                !CrashReportStore.collectPreApi30Breadcrumb(
                        dedupeDir, 8888, javaTs + 2000L, new CrashReportStore.CrashReport()),
                "Pre-API-30 breadcrumb deduplicates against nearby Java crash report");

        // 8. OOM-safe minimal crash fallback persists readable JSON
        File oomDir = new File(tempRoot, "crash_oom_fallback");
        oomDir.mkdirs();
        CrashReportStore.writeMinimalCrashFallback(
                oomDir, Thread.currentThread(), new OutOfMemoryError("simulated 192MB OOM"), null);
        List<CrashReportStore.CrashReport> oomReports = CrashReportStore.loadReports(oomDir);
        check(
                oomReports.size() == 1
                        && oomReports.get(0).summary.contains("OutOfMemoryError")
                        && oomReports.get(0).stackTrace.contains("java.lang.OutOfMemoryError"),
                "writeMinimalCrashFallback persists parseable OOM report without large allocations");
    }

    private static void testNullGuardsAndThrowableContainment() throws Exception {
        String controlsSrc = readTvSource("com/pilipala/marcomovie/PlaybackControls.java");
        int preparedStart = controlsSrc.indexOf("void prepared() {");
        int nullGuard = controlsSrc.indexOf("if (a.player == null) return;", preparedStart);
        int seekListener = controlsSrc.indexOf("owner.setOnSeekPositionListener(", preparedStart);
        check(
                preparedStart > 0 && nullGuard > preparedStart && seekListener > nullGuard,
                "PlaybackControls.prepared() checks a.player == null before dereferencing owner");

        String liveSrc = readTvSource("com/pilipala/marcomovie/TvV17LiveScreen.java");
        check(
                liveSrc.contains(
                        "LiveCatalog.Source source = activeSource();\n        if (source == null) return;"),
                "TvV17LiveScreen.play() guards null activeSource before rememberReturnFocus");

        String ctrlSrc = readTvSource("com/pilipala/marcomovie/PlaybackController.java");
        String mpSrc = readTvSource("com/pilipala/marcomovie/MoviePlayer.java");
        String mainSrc = readTvSource("com/pilipala/marcomovie/MainActivity.java");
        String chromeSrc = readTvSource("com/pilipala/marcomovie/PlayerChrome.java");
        String crashSrc = readTvSource("com/pilipala/marcomovie/CrashReportStore.java");
        check(
                ctrlSrc.contains("catch (Throwable attachErr)")
                        && mpSrc.contains("catch (Throwable error)")
                        && mainSrc.contains(
                                "Never allow OOM or reflection failure during classification"),
                "PlaybackController uiAttach, MoviePlayer startExoPrepare, and MainActivity crash guard contain Throwable/OOM safely");

        int relIdx =
                ctrlSrc.indexOf(
                        "a.playing = false;\n        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_RELEASE);\n        if (a.player != null)");
        check(
                relIdx > 0
                        && chromeSrc.contains(
                                "void setTerminalError(String message) {\n        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_RELEASE);")
                        && ctrlSrc.contains(
                                "static void showLivePlaybackFailure(MainActivity a, String reason) {\n        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_RELEASE);")
                        && mainSrc.contains(
                                "if (current != null && current.player && !prepared) {\n            CrashReportStore.notePlayerState(this, CrashReportStore.ExitPhase.PLAYER_RELEASE);")
                        && crashSrc.contains("activity != null && activity.privateMode"),
                "releasePlayer, setTerminalError, showLivePlaybackFailure, and onStop clear pre-API-30 PLAYER_OPENING unconditionally without false-positive crash popups");
    }

    public static void main(String[] args) throws Exception {
        repoRoot = new File(args[0]);
        File tempRoot = Files.createTempDirectory("tv-click-play-checks").toFile();
        try {
            testMediaCodecAsyncQueueingGate();
            testMpvAvailabilityLazyShortCircuit();
            testTvEpisodeStillPixelCopyGuard();
            test192MbMemoryAndGpuBudgets();
            testPreApi30BreadcrumbAndOomSafeCrashPersistence(tempRoot);
            testNullGuardsAndThrowableContainment();
        } finally {
            deleteRec(tempRoot);
        }
        System.out.println("TvClickToPlayCrashHardeningChecks OK: " + passed + " checks passed");
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRec(k);
        }
        f.delete();
    }
}
