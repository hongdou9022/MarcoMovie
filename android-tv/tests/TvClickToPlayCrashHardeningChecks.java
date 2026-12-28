package com.cloud.movie.tv;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
        String src = readTvSource("com/cloud/movie/tv/DecoderRenderersFactory.java");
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

        String ctrlSrc = readTvSource("com/cloud/movie/tv/PlaybackController.java");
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
        String voSrc = readTvSource("com/cloud/movie/tv/VideoOutput.java");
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

        String transitionSrc = readTvSource("com/cloud/movie/tv/PlayerTransitionHelper.java");
        int restoreBeforeIdx =
                transitionSrc.indexOf("if (detailLayer != null && promoteDetailLayer)");
        int completeIdx =
                transitionSrc.indexOf(
                        "if (onComplete != null) onComplete.run();", restoreBeforeIdx);
        check(
                restoreBeforeIdx > 0 && completeIdx > restoreBeforeIdx,
                "PlayerTransitionHelper releases LAYER_TYPE_HARDWARE FBO before onComplete launches playerPage");

        String guideSrc = readTvSource("com/cloud/movie/tv/TvFirstPlayGuideOverlay.java");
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
        CrashReportStore.updatePreApi30PhaseBreadcrumb(
                dir,
                CrashReportStore.ExitPhase.PLAYER_RELEASE,
                9001,
                crashTs + 3500L,
                -1,
                -1,
                0,
                136,
                "0.7.24");
        check(
                CrashReportStore.phaseBreadcrumbFile(dir).isFile(),
                "Fresh PID startup or release must never clobber a prior crashed PID breadcrumb");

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
        String controlsSrc = readTvSource("com/cloud/movie/tv/PlaybackControls.java");
        int preparedStart = controlsSrc.indexOf("void prepared() {");
        int nullGuard = controlsSrc.indexOf("if (a.player == null) return;", preparedStart);
        int seekListener = controlsSrc.indexOf("owner.setOnSeekPositionListener(", preparedStart);
        check(
                preparedStart > 0 && nullGuard > preparedStart && seekListener > nullGuard,
                "PlaybackControls.prepared() checks a.player == null before dereferencing owner");

        String liveSrc = readTvSource("com/cloud/movie/tv/TvV17LiveScreen.java");
        check(
                liveSrc.contains(
                        "LiveCatalog.Source source = activeSource();\n        if (source == null) return;"),
                "TvV17LiveScreen.play() guards null activeSource before rememberReturnFocus");

        String ctrlSrc = readTvSource("com/cloud/movie/tv/PlaybackController.java");
        String mpSrc = readTvSource("com/cloud/movie/tv/MoviePlayer.java");
        String mainSrc = readTvSource("com/cloud/movie/tv/MainActivity.java");
        String crashSrc = readTvSource("com/cloud/movie/tv/CrashReportStore.java");
        check(
                ctrlSrc.contains("catch (Throwable attachErr)")
                        && mpSrc.contains("catch (Throwable error)")
                        && mainSrc.contains(
                                "Never allow OOM or reflection failure during classification"),
                "PlaybackController uiAttach, MoviePlayer startExoPrepare, and MainActivity crash guard contain Throwable/OOM safely");

        check(
                crashSrc.contains("activity != null && activity.privateMode"),
                "Minimal crash fallback retains its privacy guard");
    }

    // Only the view hierarchy is skipped. Run the actual error handler and overlay state update.
    private static <T> T withoutConstructor(Class<T> type) throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field field = unsafe.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return type.cast(
                unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), type));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static PlayerChrome chrome(MainActivity a) throws Exception {
        PlayerChrome chrome = withoutConstructor(PlayerChrome.class);
        setField(chrome, "a", a);
        setField(chrome, "overlayState", new PlayerChrome.OverlayState());
        setField(chrome, "loadingPill", withoutConstructor(android.widget.LinearLayout.class));
        setField(chrome, "state", withoutConstructor(PlayerChrome.StateGlyph.class));
        return chrome;
    }

    private static final class TestPlayer extends MoviePlayer {
        int releases;
        int pauses;
        private final File dir;

        TestPlayer(MainActivity a) {
            super(a, false);
            dir = a.getFilesDir();
        }

        @Override
        public void release() {
            releases++;
            // A slow native release must not delay submission of the cleanup.
            try {
                drainExitStates();
            } catch (Exception error) {
                throw new AssertionError(error);
            }
            check(
                    !CrashReportStore.phaseBreadcrumbFile(dir).exists(),
                    dir.getName() + " clears the marker before native release completes");
        }

        @Override
        public void pause() {
            pauses++;
        }
    }

    private static MainActivity opening(File root, String name) throws Exception {
        File dir = new File(root, name);
        Files.createDirectory(dir.toPath());
        System.setProperty("tv.exit.files", dir.getAbsolutePath());
        MainActivity a = new MainActivity();
        a.prefs = a.getSharedPreferences(Prefs.FILE, 0);
        a.foreground = true;
        a.current = new MainActivity.Screen(() -> {});
        a.current.player = true;
        a.playbackSessionId = 1;
        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_OPENING);
        drainExitStates();
        check(
                CrashReportStore.phaseBreadcrumbFile(dir).isFile(),
                name + " starts with PLAYER_OPENING");
        return a;
    }

    // Wait behind the real serial writer. A sleep can miss a late write or an unprocessed release.
    private static ExecutorService exitStates() throws Exception {
        Field field = CrashReportStore.class.getDeclaredField("EXIT_STATE_POOL");
        field.setAccessible(true);
        return (ExecutorService) field.get(null);
    }

    private static void drainExitStates() throws Exception {
        exitStates().submit(() -> {}).get(5, TimeUnit.SECONDS);
    }

    private static void checkCleanExit(MainActivity a) throws Exception {
        drainExitStates();
        File dir = a.getFilesDir();
        boolean leftover = CrashReportStore.phaseBreadcrumbFile(dir).exists();
        boolean reported =
                CrashReportStore.collectPreApi30Breadcrumb(
                        dir, 9001, System.currentTimeMillis(), new CrashReportStore.CrashReport());
        check(
                !leftover && !reported && CrashReportStore.loadReports(dir).isEmpty(),
                dir.getName() + " left marker=" + leftover + ", reported on restart=" + reported);
    }

    private static void testOpeningExits(File root) throws Exception {
        for (boolean attached : new boolean[] {false, true}) {
            String suffix = attached ? "-attached" : "-null";
            MainActivity release = opening(root, "releasePlayer" + suffix);
            TestPlayer retiring = attached ? new TestPlayer(release) : null;
            release.player = retiring;
            release.releasePlayer();
            check(
                    release.player == null && (retiring == null || retiring.releases == 1),
                    "releasePlayer detaches the opening player" + suffix);
            checkCleanExit(release);

            MainActivity vod = opening(root, "setTerminalError" + suffix);
            if (attached) vod.player = new TestPlayer(vod);
            vod.playerChrome = chrome(vod);
            vod.playerChrome.setTerminalError("fixture");
            check(vod.playerChrome.terminalError, "Terminal error is visible" + suffix);
            CharSequence description = vod.playerChrome.state.getContentDescription();
            check(
                    description != null && description.length() > 0,
                    "Opening state has an accessibility description" + suffix);
            vod.playerChrome.update();
            check(
                    description.equals(vod.playerChrome.state.getContentDescription()),
                    "Repeated error rendering preserves the description" + suffix);
            checkCleanExit(vod);

            MainActivity live = opening(root, "showLivePlaybackFailure" + suffix);
            TestPlayer failed = attached ? new TestPlayer(live) : null;
            live.player = failed;
            PlaybackController.showLivePlaybackFailure(live, "fixture");
            check(
                    live.player == null && (failed == null || failed.releases == 1),
                    "Live failure releases the opening player" + suffix);
            checkCleanExit(live);

            // No controls here: onStop must work even when suspendStoppedPlayback skips release.
            MainActivity stop = opening(root, "onStop" + suffix);
            TestPlayer paused = attached ? new TestPlayer(stop) : null;
            stop.player = paused;
            stop.onStop();
            check(
                    !stop.foreground && (paused == null || paused.pauses == 1),
                    "onStop pauses without a second release" + suffix);
            checkCleanExit(stop);
        }

        MainActivity queued = opening(root, "queued-release");
        CountDownLatch gate = new CountDownLatch(1);
        Future<Boolean> blocked = exitStates().submit(() -> gate.await(5, TimeUnit.SECONDS));
        try {
            CrashReportStore.notePlayerState(queued, CrashReportStore.ExitPhase.PLAYER_OPENING);
            PlaybackController.releasePlayer(queued, true);
            check(
                    CrashReportStore.phaseBreadcrumbFile(queued.getFilesDir()).isFile(),
                    "Pending release does not block the UI on disk I/O");
        } finally {
            gate.countDown();
        }
        check(blocked.get(5, TimeUnit.SECONDS), "Release returned while the writer was blocked");
        checkCleanExit(queued);
    }

    private static void testStoppedHandoff(File root) throws Exception {
        for (boolean cast : new boolean[] {false, true}) {
            MainActivity a = opening(root, cast ? "late-cast" : "late-mini");
            a.miniMode = !cast;
            a.playbackControls = withoutConstructor(PlaybackControls.class);
            Cms.Site site = new Cms.Site();
            site.key = cast ? "cast" : "fixture";
            setField(a.playbackControls, "site", site);
            int session = a.playbackSessionId;
            a.onStop();
            checkCleanExit(a);
            check(!a.foreground && a.playbackSessionId == session, "Stopped session retained");
            // Replay the phase notification from the retained session's late handoff.
            a.player = new TestPlayer(a);
            CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_OPENING);
            checkCleanExit(a);

            // A later foreground opening must still be reportable on abrupt process loss.
            a.foreground = true;
            CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_OPENING);
            drainExitStates();
            check(
                    CrashReportStore.collectPreApi30Breadcrumb(
                                    a.getFilesDir(),
                                    9001,
                                    System.currentTimeMillis(),
                                    new CrashReportStore.CrashReport())
                            && CrashReportStore.loadReports(a.getFilesDir()).size() == 1,
                    "Foreground opening after " + site.key + " stop is still recorded");
        }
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
            testOpeningExits(tempRoot);
            testStoppedHandoff(tempRoot);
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
