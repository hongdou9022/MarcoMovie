package com.pilipala.marcomovie;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.json.JSONObject;

/**
 * Targeted regression suite for:
 * <ol>
 *   <li>Crash fingerprint {@code 842aebd16d95}: {@link MobileDetailScreen} 18s detail-timeout
 *       watchdog throwing {@code IllegalStateException: The specified child already has a parent}
 *       when {@code loadingState} is still mounted under {@code lowerBody} / {@code detailEpisodes}
 *       on tablets or phones.
 *   <li>Intermittent auto-next failure &amp; single-episode looping across {@link MpvPlayer},
 *       {@link PlaybackController}, {@link PlaybackControls}, {@link MobileInlinePlayer},
 *       {@link MobilePlayerOverlay}, {@link MobileFloatingMiniPlayer}, and
 *       {@link MobileSettingsScreen}.
 * </ol>
 */
public final class MobileCrashAndAutoNextChecks {
    private static int passed;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
    }

    private static String readSource(Path srcDir, String fileName) throws Exception {
        return new String(Files.readAllBytes(srcDir.resolve(fileName)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Expected android-mobile java source root");
        }
        Path srcDir = Paths.get(args[0]);

        verifyIssue1DetailTimeoutLoadingStateReparenting(srcDir);
        verifyIssue2MpvNaturalEofClassification(srcDir);
        verifyIssue2NearEofErrorCompletionAndHlsPrematureEndGuards(srcDir);
        verifyIssue2InlineEpisodeIndexAndRepeatSync(srcDir);
        verifyIosParitySlidingSpeed5x(srcDir);
        verifyCatTvRoadmapCoreUpgrades(srcDir);
        verifyUiPopupButtonAndMotionRefresh(srcDir);

        System.out.println("MobileCrashAndAutoNextChecks: ALL " + passed + " CHECKS PASSED");
    }

    private static void verifyIssue1DetailTimeoutLoadingStateReparenting(Path srcDir)
            throws Exception {
        Context ctx = null;
        LinearLayout lowerBody = new LinearLayout(ctx);
        LinearLayout detailsBody = new LinearLayout(ctx);
        TextView loadingState = new TextView(ctx);

        // Reproduce the exact tablet/phone pre-timeout view hierarchy:
        // lowerBody owns both loadingState and detailsBody as siblings.
        lowerBody.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
        lowerBody.addView(detailsBody, new LinearLayout.LayoutParams(-1, -2));

        // Prove the shimmed ViewGroup enforces Android's real parent-uniqueness invariant.
        boolean threwOnDirectAdd = false;
        try {
            detailsBody.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
        } catch (IllegalStateException expected) {
            threwOnDirectAdd = expected.getMessage().contains("already has a parent");
        }
        check(
                threwOnDirectAdd,
                "Repro harness throws Android IllegalStateException when reparenting without detach");

        // Now exercise the real MobileDetailScreen helper invoked by detailTimeoutWatchdog.
        boolean[] loadingDetached = {true};
        loadingState.setVisibility(View.GONE);
        MobileDetailScreen.attachLoadingStateInDetailsBody(
                loadingState, detailsBody, loadingDetached);
        check(
                loadingState.getParent() == detailsBody,
                "attachLoadingStateInDetailsBody detaches from lowerBody and attaches to detailsBody");
        check(
                lowerBody.getChildCount() == 1 && lowerBody.getChildAt(0) == detailsBody,
                "lowerBody no longer holds loadingState after timeout reparenting");
        check(
                detailsBody.getChildCount() == 1 && detailsBody.getChildAt(0) == loadingState,
                "detailsBody holds loadingState cleanly without duplicate children");
        check(
                loadingState.getVisibility() == View.VISIBLE && !loadingDetached[0],
                "attachLoadingStateInDetailsBody restores visibility and clears loadingDetached");

        // Calling a second time (already attached inside detailsBody) must remain idempotent.
        MobileDetailScreen.attachLoadingStateInDetailsBody(
                loadingState, detailsBody, loadingDetached);
        check(
                loadingState.getParent() == detailsBody && detailsBody.getChildCount() == 1,
                "attachLoadingStateInDetailsBody is idempotent when already inside detailsBody");

        // Verify ensureLoadingStateVisible reattaches detached loadingState and preserves attached
        // loadingState without throwing.
        detailsBody.removeView(loadingState);
        loadingDetached[0] = true;
        loadingState.setVisibility(View.GONE);
        MobileDetailScreen.ensureLoadingStateVisible(loadingState, detailsBody, loadingDetached);
        check(
                loadingState.getParent() == detailsBody
                        && loadingState.getVisibility() == View.VISIBLE
                        && !loadingDetached[0],
                "ensureLoadingStateVisible reattaches detached loadingState to detailsBody");

        // Move back under lowerBody and verify ensureLoadingStateVisible keeps it attached cleanly.
        detailsBody.removeView(loadingState);
        lowerBody.addView(loadingState, new LinearLayout.LayoutParams(-1, -2));
        loadingState.setVisibility(View.GONE);
        MobileDetailScreen.ensureLoadingStateVisible(loadingState, detailsBody, loadingDetached);
        check(
                loadingState.getParent() == lowerBody
                        && loadingState.getVisibility() == View.VISIBLE,
                "ensureLoadingStateVisible leaves already-parented loadingState in place");

        // Source-level wiring verification: detailTimeoutWatchdog must use helper & guard site
        // swap.
        String detailSrc = readSource(srcDir, "MobileDetailScreen.java");
        int wdIdx = detailSrc.indexOf("Runnable detailTimeoutWatchdog =");
        check(wdIdx > 0, "MobileDetailScreen defines detailTimeoutWatchdog");
        String wdSlice = detailSrc.substring(wdIdx, Math.min(detailSrc.length(), wdIdx + 1600));
        check(
                wdSlice.contains("activeSiteRef[0] != s"),
                "detailTimeoutWatchdog ignores timeouts after switching to another site");
        check(
                wdSlice.contains("attachLoadingStateInDetailsBody("),
                "detailTimeoutWatchdog uses attachLoadingStateInDetailsBody before adding CTA row");
        check(
                !wdSlice.contains(
                        "detailsBody.addView(\n                                        loadingState"),
                "detailTimeoutWatchdog no longer calls raw detailsBody.addView(loadingState) without detach");
    }

    private static void verifyIssue2MpvNaturalEofClassification(Path srcDir) throws Exception {
        check(
                MpvPlayer.isNaturalEndOfFile(true, 0.0, 0.0),
                "MpvPlayer.isNaturalEndOfFile trusts explicit eof-reached=true");
        check(
                MpvPlayer.isNaturalEndOfFile(false, 2698.0, 2700.0),
                "MpvPlayer.isNaturalEndOfFile treats tail END_FILE (2s remaining) as natural EOF");
        check(
                MpvPlayer.isNaturalEndOfFile(false, 2699.9, 2700.0),
                "MpvPlayer.isNaturalEndOfFile treats final-frame END_FILE as natural EOF");
        check(
                MpvPlayer.isNaturalEndOfFile(false, 19.9, 20.0),
                "MpvPlayer.isNaturalEndOfFile treats >=99.2% short-clip END_FILE as natural EOF");
        check(
                !MpvPlayer.isNaturalEndOfFile(false, 900.0, 2700.0),
                "MpvPlayer.isNaturalEndOfFile still classifies mid-stream drop (15m/45m) as error");
        check(
                !MpvPlayer.isNaturalEndOfFile(false, 0.0, 2700.0),
                "MpvPlayer.isNaturalEndOfFile rejects 0s load/stream abort as natural EOF");
        check(
                !MpvPlayer.isNaturalEndOfFile(false, 120.0, 0.0),
                "MpvPlayer.isNaturalEndOfFile rejects unknown-duration stream drop as natural EOF");

        String mpvSrc = readSource(srcDir, "MpvPlayer.java");
        check(
                mpvSrc.contains("MPVLib.setOptionString(\"keep-open\", \"yes\")"),
                "MpvPlayer enables keep-open=yes to eliminate eof-reached teardown race");
        check(
                mpvSrc.contains("handleEofReached(gen)"),
                "MpvPlayer dispatches completion deterministically when eof-reached=true arrives");
        check(
                mpvSrc.contains("final boolean snapEof = eofReached || eofObservedForLoad;"),
                "MpvPlayer snapshots EOF state synchronously on libmpv thread before posting handleEndFile");
        check(
                mpvSrc.contains("completionDispatched = false;"),
                "MpvPlayer resets completionDispatched on prepareAsync / seekTo for clean replays");
    }

    private static void verifyIssue2NearEofErrorCompletionAndHlsPrematureEndGuards(Path srcDir)
            throws Exception {
        // Near-EOF stream/IO/parsing errors must complete cleanly instead of replaying from 00:00.
        check(
                PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        false, true, false, 2001, 2_698_000, 2_700_000),
                "Media3 IO error 2s before EOF completes episode instead of restarting from 00:00");
        check(
                PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        false, true, false, 3001, 2_699_500, 2_700_000),
                "Media3 parsing error at tail completes episode instead of restarting from 00:00");
        check(
                PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        false, true, true, -1, 2_699_000, 2_700_000),
                "MPV -1 stream error 1s before EOF completes episode instead of restarting from 00:00");
        check(
                !PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        false, true, false, 2001, 900_000, 2_700_000),
                "Mid-episode Media3 IO error at 15m/45m still triggers reconnect");
        check(
                !PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        false, true, false, 4003, 2_699_000, 2_700_000),
                "Decoder error (>=4000) is not swallowed as completion");
        check(
                !PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        true, true, false, 2001, 2_699_000, 2_700_000),
                "Live stream errors never masquerade as VOD completion");
        check(
                !PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        false, false, true, -1, 2_699_000, 2_700_000),
                "Unprepared load errors never masquerade as VOD completion");
        check(
                !PlaybackController.shouldTreatErrorAsNaturalCompletion(
                        false, true, false, 2001, 9_500, 10_000),
                "Very short (<15s) error stubs are not treated as natural completion");

        // HLS target detection & premature progressive end retry loop breaker.
        Cms.Episode hlsEp = new Cms.Episode();
        hlsEp.url = "http://127.0.0.1:18888/hls/abc/index.m3u8";
        check(
                PlaybackController.isHlsStreamTarget(hlsEp.url, hlsEp),
                "Local HLS proxy path recognized as HLS stream");

        Cms.Episode mimeHlsEp = new Cms.Episode();
        mimeHlsEp.url = "https://cdn.example.com/stream/42";
        mimeHlsEp.media = new JSONObject().put("mimeType", "application/x-mpegURL");
        check(
                PlaybackController.isHlsStreamTarget(mimeHlsEp.url, mimeHlsEp),
                "Explicit mpegURL mimeType recognized as HLS stream");

        Cms.Episode mp4Ep = new Cms.Episode();
        mp4Ep.url = "https://cdn.example.com/video/ep01.mp4";
        check(
                !PlaybackController.isHlsStreamTarget(mp4Ep.url, mp4Ep),
                "Progressive MP4 URL is not misclassified as HLS");

        check(
                !PlaybackController.shouldRetryPrematureEnd(
                        false, false, true, 2_640_000, 2_700_000, 0, 0),
                "HLS VOD stream with #EXT-X-ENDLIST never triggers premature progressive retry");
        check(
                PlaybackController.shouldRetryPrematureEnd(
                        false, false, false, 900_000, 2_700_000, 0, 0),
                "Progressive MP4 truncated at 15m/45m still triggers first reconnect");
        check(
                !PlaybackController.shouldRetryPrematureEnd(
                        false, false, false, 2_651_000, 2_700_000, 1, 2_650_000),
                "Zero-progress repeated EOF at same position breaks reconnect loop immediately");
        check(
                PlaybackController.shouldRetryPrematureEnd(
                        false, false, false, 1_800_000, 2_700_000, 1, 900_000),
                "Forward-progressing progressive stream still allows retry #2");
        check(
                !PlaybackController.shouldRetryPrematureEnd(
                        false, true, false, 900_000, 2_700_000, 0, 0),
                "Offline download never retries premature end");

        // Wiring checks in PlaybackController & PlaybackControls.
        String ctrlSrc = readSource(srcDir, "PlaybackController.java");
        String controlsSrc = readSource(srcDir, "PlaybackControls.java");
        check(
                ctrlSrc.contains(
                        "if (a.playbackControls != null) a.playbackControls.transitioning = false;"),
                "PlaybackController.failInPlaceSwitchQuiet clears wedged transitioning flag");
        check(
                controlsSrc.contains(
                        "void prepared(boolean skipInitialSeek) {\n        transitioning = false;"),
                "PlaybackControls.prepared resets transitioning=false on in-place reload/swap");
        check(
                controlsSrc.contains("已开启自动连播，已自动关闭单集循环"),
                "PlaybackControls clears stale single-repeat mode when user explicitly enables auto-next");
    }

    private static void verifyIssue2InlineEpisodeIndexAndRepeatSync(Path srcDir) throws Exception {
        Cms.Line line = new Cms.Line();
        line.name = "默认线路";
        Cms.Episode ep1 = new Cms.Episode();
        ep1.name = "第01集";
        ep1.url = "https://cdn.example.com/ep01.m3u8";
        Cms.Episode ep2 = new Cms.Episode();
        ep2.name = "第02集";
        ep2.url = "https://cdn.example.com/ep02.m3u8";
        Cms.Episode ep3 = new Cms.Episode();
        ep3.name = "第03集";
        ep3.url = "https://cdn.example.com/ep03.m3u8";
        line.episodes.add(ep1);
        line.episodes.add(ep2);
        line.episodes.add(ep3);

        // 1. Direct identity match.
        check(
                MobileInlinePlayer.resolveEpisodeIndex(line, ep2) == 1,
                "resolveEpisodeIndex matches identical episode reference");

        // 2. Cloned episode with same URL (different object identity after refresh/handoff).
        Cms.Episode clonedUrl = new Cms.Episode();
        clonedUrl.name = "第02集";
        clonedUrl.url = "https://cdn.example.com/ep02.m3u8";
        check(
                MobileInlinePlayer.resolveEpisodeIndex(line, clonedUrl) == 1,
                "resolveEpisodeIndex matches cloned episode by URL when object identity differs");

        // 3. Rewritten URL but unique episode name.
        Cms.Episode rewrittenUrl = new Cms.Episode();
        rewrittenUrl.name = "第02集";
        rewrittenUrl.url = "http://127.0.0.1:9999/proxy?url=ep02";
        check(
                MobileInlinePlayer.resolveEpisodeIndex(line, rewrittenUrl) == 1,
                "resolveEpisodeIndex falls back to unique episode name when URL was rewritten");

        // 4. Ambiguous duplicate name returns -1 instead of guessing wrong episode.
        Cms.Episode dupA = new Cms.Episode();
        dupA.name = "正片";
        dupA.url = "https://cdn.example.com/a.m3u8";
        Cms.Episode dupB = new Cms.Episode();
        dupB.name = "正片";
        dupB.url = "https://cdn.example.com/b.m3u8";
        Cms.Line dupLine = new Cms.Line();
        dupLine.episodes.add(dupA);
        dupLine.episodes.add(dupB);
        Cms.Episode unknownDup = new Cms.Episode();
        unknownDup.name = "正片";
        unknownDup.url = "https://cdn.example.com/other.m3u8";
        check(
                MobileInlinePlayer.resolveEpisodeIndex(dupLine, unknownDup) == -1,
                "resolveEpisodeIndex refuses ambiguous duplicate episode names");

        // 5. Next-episode index policy across autoNext & repeatMode combinations.
        check(
                MobileInlinePlayer.resolveNextEpisodeIndex(0, 3, true, 0) == 1,
                "Auto-next advances 0 -> 1 in normal mode");
        check(
                MobileInlinePlayer.resolveNextEpisodeIndex(2, 3, true, 0) == -1,
                "Auto-next stops after final episode when repeatMode=0");
        check(
                MobileInlinePlayer.resolveNextEpisodeIndex(0, 3, true, 1) == -1,
                "Single-episode repeatMode=1 does not advance to next episode");
        check(
                MobileInlinePlayer.resolveNextEpisodeIndex(2, 3, false, 2) == 0,
                "List-loop repeatMode=2 wraps last episode to 0 even when autoNext=false");
        check(
                MobileInlinePlayer.resolveNextEpisodeIndex(0, 3, false, 0) == -1,
                "Auto-next disabled with repeatMode=0 stops after current episode");

        // 6. Wiring checks across inline player, overlay, floating mini-player & settings.
        String inlineSrc = readSource(srcDir, "MobileInlinePlayer.java");
        String overlaySrc = readSource(srcDir, "MobilePlayerOverlay.java");
        String miniSrc = readSource(srcDir, "MobileFloatingMiniPlayer.java");
        String settingsSrc = readSource(srcDir, "MobileSettingsScreen.java");
        check(
                inlineSrc.contains("livePlayer.setRepeatOne(shouldEnableInlineRepeatOne())")
                        && inlineSrc.contains(
                                "p.setRepeatOne(\n                                                                shouldEnableInlineRepeatOne())"),
                "MobileInlinePlayer synchronizes setRepeatOne on both prepared and adopted players");
        check(
                inlineSrc.contains("PlaybackController.shouldTreatErrorAsNaturalCompletion("),
                "MobileInlinePlayer treats tail IO/MPV errors as natural completion");
        check(
                inlineSrc.contains(
                        "if (initDur <= 0\n                                                                || a.resumeAt < initDur - 1000)"),
                "MobileInlinePlayer guards onPrepared resume seek against seeking into EOF");
        check(
                overlaySrc.contains(
                        "MobileInlinePlayer.resolveEpisodeIndex(a.activeLine, a.activeEpisode)"),
                "MobilePlayerOverlay uses robust episode index resolution for auto-next");
        check(
                miniSrc.contains("player.setRepeatOne("),
                "MobileFloatingMiniPlayer clears/syncs repeatOne on live handoff");
        check(
                settingsSrc.contains("已开启自动连播，已自动关闭单集循环"),
                "MobileSettingsScreen clears stale single-repeat when enabling auto-next");
    }

    private static void verifyIosParitySlidingSpeed5x(Path srcDir) throws Exception {
        // 1. PlayerSpeedSliderMath 0.5x..5.0x continuous 0.05x quantization & progress round-trip.
        check(
                Math.abs(PlayerSpeedSliderMath.clampAndQuantize(0.1f) - 0.50f) < 0.001f
                        && Math.abs(PlayerSpeedSliderMath.clampAndQuantize(5.8f) - 5.00f) < 0.001f
                        && Math.abs(PlayerSpeedSliderMath.clampAndQuantize(Float.NaN) - 1.00f)
                                < 0.001f
                        && Math.abs(PlayerSpeedSliderMath.clampAndQuantize(2.36f) - 2.35f) < 0.001f,
                "PlayerSpeedSliderMath clamps & quantizes [0.50, 5.00] in 0.05x increments");
        check(
                PlayerSpeedSliderMath.speedToProgress(0.50f) == 0
                        && PlayerSpeedSliderMath.speedToProgress(1.00f) == 10
                        && PlayerSpeedSliderMath.speedToProgress(2.00f) == 30
                        && PlayerSpeedSliderMath.speedToProgress(5.00f) == 90
                        && Math.abs(PlayerSpeedSliderMath.progressToSpeed(90) - 5.00f) < 0.001f
                        && Math.abs(PlayerSpeedSliderMath.progressToSpeed(37) - 2.35f) < 0.001f,
                "PlayerSpeedSliderMath bijectively maps SeekBar [0..90] <-> [0.50x..5.00x]");
        check(
                "1.0×".equals(PlayerSpeedSliderMath.formatSpeed(1.0f))
                        && "1.25×".equals(PlayerSpeedSliderMath.formatSpeed(1.25f))
                        && "2.35×".equals(PlayerSpeedSliderMath.formatSpeed(2.35f))
                        && "5.0×".equals(PlayerSpeedSliderMath.formatSpeed(5.0f)),
                "PlayerSpeedSliderMath formats tenths and hundredths cleanly without IEEE-754 noise");
        check(
                Math.abs(PlayerSpeedSliderMath.matchingNotch(2.0f) - 2.0f) < 0.001f
                        && Math.abs(PlayerSpeedSliderMath.matchingNotch(5.0f) - 5.0f) < 0.001f
                        && PlayerSpeedSliderMath.matchingNotch(2.35f) < 0f,
                "PlayerSpeedSliderMath detects major haptic notches up to 5.0x");
        check(
                Math.abs(PlayerSpeedSliderMath.stepByDelta(4.95f, 0.10f) - 5.0f) < 0.001f
                        && Math.abs(PlayerSpeedSliderMath.stepByDelta(0.55f, -0.10f) - 0.50f)
                                < 0.001f,
                "PlayerSpeedSliderMath ±0.10x step buttons clamp cleanly at [0.5x, 5.0x]");

        // 2. Prefs validation accepts up to 5.0x and quantizes cleanly.
        check(
                Float.valueOf(5.0f).equals(Prefs.sanitizeSetting(Prefs.PLAY_SPEED, 5.0))
                        && Float.valueOf(3.75f)
                                .equals(Prefs.sanitizeSetting(Prefs.PLAY_SPEED, 3.75))
                        && Prefs.sanitizeSetting(Prefs.PLAY_SPEED, 5.05) == null
                        && Prefs.sanitizeSetting(Prefs.PLAY_SPEED, 0.45) == null,
                "Prefs.sanitizeSetting validates PLAY_SPEED across [0.5x, 5.0x]");

        // 3. PlayerGestureStateMachine long-press horizontal drag reaches 4.0x and 5.0x while
        //    preserving existing 2.0x (index 2) / 3.0x (index 3) detents.
        final float[] lastBoost = {0f};
        final int[] lastDetent = {-1};
        PlayerGestureStateMachine fsm =
                new PlayerGestureStateMachine(
                        new PlayerGestureStateMachine.ListenerAdapter() {
                            @Override
                            public void onSpeedBoostStart(float speed, int detentIndex) {
                                lastBoost[0] = speed;
                                lastDetent[0] = detentIndex;
                            }

                            @Override
                            public void onSpeedBoostChanged(float speed, int detentIndex) {
                                lastBoost[0] = speed;
                                lastDetent[0] = detentIndex;
                            }
                        });
        PlayerGestureStateMachine.Env env = new PlayerGestureStateMachine.Env();
        env.density = 1f;
        env.screenWidthPx = 1000;
        env.screenHeightPx = 500;
        env.prepared = true;
        env.playing = true;
        env.durationMs = 120_000;
        env.userNormalSpeed = 1.0f;

        fsm.onPointerDown(0, 1, 500, 250, 1000L, env);
        fsm.onTick(1350L);
        check(
                Math.abs(lastBoost[0] - 2.0f) < 0.001f && lastDetent[0] == 2,
                "Long-press hold starts at 2.0x (detent index 2)");
        fsm.onPointerMove(0, 1, 572, 250, 1400L, env); // +72dp -> +2 detents -> 4.0x
        check(
                Math.abs(lastBoost[0] - 4.0f) < 0.001f && lastDetent[0] == 4,
                "Long-press horizontal slide +72dp reaches 4.0x (detent index 4)");
        fsm.onPointerMove(0, 1, 615, 250, 1450L, env); // +115dp -> +3 detents -> 5.0x
        check(
                Math.abs(lastBoost[0] - 5.0f) < 0.001f && lastDetent[0] == 5,
                "Long-press horizontal slide +108dp reaches 5.0x ceiling (detent index 5)");
        fsm.onPointerUp(0, 615, 250, 1500L, env);

        // 4. Settings search index finds 5x speed entries.
        boolean found5x = false;
        for (MobileSettingsIndex.Entry e : MobileSettingsIndex.search("5x", false, false)) {
            if ("ms-play-speed".equals(e.key) || "ms-long-speed".equals(e.key)) {
                found5x = true;
                break;
            }
        }
        check(found5x, "MobileSettingsIndex matches 5x speed search query");

        // 5. Wiring checks across PlaybackControls, MobileSettingsScreen, MpvPlayer, MoviePlayer,
        //    SystemPlayer, and CastService.
        String controlsSrc = readSource(srcDir, "PlaybackControls.java");
        String settingsSrc = readSource(srcDir, "MobileSettingsScreen.java");
        String mpvSrc = readSource(srcDir, "MpvPlayer.java");
        String movieSrc = readSource(srcDir, "MoviePlayer.java");
        String sysSrc = readSource(srcDir, "SystemPlayer.java");
        String castSrc = readSource(srcDir, "CastService.java");
        check(
                controlsSrc.contains("showMobileSpeedSliderPanel()")
                        && controlsSrc.contains("mobile-speed-slider")
                        && controlsSrc.contains("1.0× 重置"),
                "PlaybackControls opens iOS-style floating 0.5x-5.0x speed slider panel on Mobile");
        check(
                settingsSrc.contains("showSpeedSliderSheet(")
                        && settingsSrc.contains("settings-speed-slider"),
                "MobileSettingsScreen uses continuous 0.5x-5.0x speed slider sheet");
        check(
                mpvSrc.contains("Math.min(PlayerSpeedSliderMath.MAX_SPEED, value)")
                        && movieSrc.contains("Math.min(PlayerSpeedSliderMath.MAX_SPEED, speed)")
                        && sysSrc.contains("value > PlayerSpeedSliderMath.MAX_SPEED")
                        && castSrc.contains("Math.min(PlayerSpeedSliderMath.MAX_SPEED, speed)"),
                "MpvPlayer, MoviePlayer, SystemPlayer, and CastService all raise speed ceiling to 5.0x");
    }

    private static void verifyCatTvRoadmapCoreUpgrades(Path srcDir) throws Exception {
        // 1. PluginBootGuard 8s x 3 native crash circuit-breaker, clean Java/stop disarm & 10m
        // decay
        java.io.File guardDir = Files.createTempDirectory("plugin-boot-guard-test-").toFile();
        try {
            String sha = "deadbeef0123456789abcdef";
            long t0 = 1_000_000L;
            PluginBootGuard.CheckResult r1 =
                    PluginBootGuard.beginLoad(guardDir, sha, "jar1", t0, "proc-1");
            check(!r1.isQuarantined() && r1.strikes == 0, "PluginBootGuard initial load allowed");

            // Simulate proc-1 crashing abruptly before disarm -> proc-2 sees 1 strike
            PluginBootGuard.CheckResult r2 =
                    PluginBootGuard.beginLoad(guardDir, sha, "jar1", t0 + 3_000L, "proc-2");
            check(
                    !r2.isQuarantined() && r2.strikes == 1,
                    "PluginBootGuard records strike 1 after abrupt dead-process probe");

            // Clean Java failure must disarm without adding a strike
            PluginBootGuard.abortCleanJavaFailure(guardDir, sha);
            PluginBootGuard.CheckResult rCleanJava =
                    PluginBootGuard.beginLoad(guardDir, sha, "jar1", t0 + 6_000L, "proc-3");
            check(
                    !rCleanJava.isQuarantined() && rCleanJava.strikes == 1,
                    "PluginBootGuard clean Java exception does not increment strike");

            // Clean app stop disarms active probe without adding a strike
            PluginBootGuard.disarmPendingOnCleanStop(guardDir, "proc-3", t0 + 8_000L);
            PluginBootGuard.CheckResult rAfterStop =
                    PluginBootGuard.beginLoad(guardDir, sha, "jar1", t0 + 12_000L, "proc-4");
            check(
                    !rAfterStop.isQuarantined() && rAfterStop.strikes == 1,
                    "PluginBootGuard clean app stop does not increment strike");

            // 10-minute stable uptime decays non-quarantined strikes back to 0
            PluginBootGuard.confirmStableWindow(guardDir, sha, t0 + 20_000L);
            PluginBootGuard.CheckResult rDecayed =
                    PluginBootGuard.beginLoad(
                            guardDir,
                            sha,
                            "jar1",
                            t0 + 20_000L + PluginBootGuard.STABLE_RESET_MS + 500L,
                            "proc-5");
            check(
                    !rDecayed.isQuarantined() && rDecayed.strikes == 0,
                    "PluginBootGuard decays strikes back to 0 after 10 minutes stable run");

            // Three consecutive native crashes trigger automatic quarantine
            // proc-5 left armed -> proc-6 sees strike 1 -> proc-7 sees strike 2 -> proc-8 sees 3
            PluginBootGuard.CheckResult s1 =
                    PluginBootGuard.beginLoad(guardDir, sha, "jar1", t0 + 700_000L, "proc-6");
            PluginBootGuard.CheckResult s2 =
                    PluginBootGuard.beginLoad(guardDir, sha, "jar1", t0 + 703_000L, "proc-7");
            PluginBootGuard.CheckResult s3 =
                    PluginBootGuard.beginLoad(guardDir, sha, "jar1", t0 + 706_000L, "proc-8");
            check(
                    !s1.isQuarantined()
                            && s1.strikes == 1
                            && !s2.isQuarantined()
                            && s2.strikes == 2
                            && s3.isQuarantined()
                            && s3.strikes == 3
                            && PluginBootGuard.isQuarantined(guardDir, sha),
                    "PluginBootGuard quarantines toxic JAR on 3rd consecutive crash strike");

            // Manual clearQuarantine restores ALLOW immediately
            PluginBootGuard.clearQuarantine(guardDir, sha);
            check(
                    !PluginBootGuard.isQuarantined(guardDir, sha)
                            && !PluginBootGuard.beginLoad(
                                            guardDir, sha, "jar1", t0 + 710_000L, "proc-9")
                                    .isQuarantined(),
                    "PluginBootGuard.clearQuarantine lifts quarantine on manual retry/update");
        } finally {
            java.io.File[] files = guardDir.listFiles();
            if (files != null) {
                for (java.io.File f : files) f.delete();
            }
            guardDir.delete();
        }

        // 2. NextEpisodePreloader bandwidth-aware thresholds, lead-time cap, cooldown, safety & TTL
        check(
                !NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, false, 60_000, 120_000, 50_000L, 0L)
                        && NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, false, 90_000, 120_000, 50_000L, 0L)
                        && !NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, false, 2_100_000, 2_700_000, 50_000L, 0L)
                        && NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, false, 2_610_000, 2_700_000, 50_000L, 0L),
                "NextEpisodePreloader triggers at >=75% within 4-min lead window (protecting CDN TTL)");
        check(
                !NextEpisodePreloader.shouldTriggerPreload(
                                true, true, true, false, 95_000, 120_000, 50_000L, 0L)
                        && !NextEpisodePreloader.shouldTriggerPreload(
                                false, false, true, false, 95_000, 120_000, 50_000L, 0L)
                        && !NextEpisodePreloader.shouldTriggerPreload(
                                false, true, false, false, 95_000, 120_000, 50_000L, 0L)
                        && !NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, true, 95_000, 120_000, 50_000L, 0L)
                        && !NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, false, 95_000, 120_000, 50_000L, 47_000L)
                        && NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, false, 95_000, 120_000, 53_000L, 47_000L),
                "NextEpisodePreloader yields during buffering and enforces 5s post-buffer cooldown");
        check(
                NextEpisodePreloader.resolveNextEpisodeIndex(0, 3, true, 0) == 1
                        && NextEpisodePreloader.resolveNextEpisodeIndex(2, 3, true, 0) == -1
                        && NextEpisodePreloader.resolveNextEpisodeIndex(0, 3, true, 1) == -1
                        && NextEpisodePreloader.resolveNextEpisodeIndex(2, 3, false, 2) == 0,
                "NextEpisodePreloader.resolveNextEpisodeIndex honors auto-next and repeat modes");
        check(
                NextEpisodePreloader.isSafeForSilentPreload(
                                "vod1", "https://cms.example/api", "高清线路", "ep_1002")
                        && !NextEpisodePreloader.isSafeForSilentPreload(
                                "live", "live", "央视", "http://a.test/1.m3u8")
                        && !NextEpisodePreloader.isSafeForSilentPreload(
                                "vod1", "csp_Demo", "夸克4K原画", "share_id_1")
                        && !NextEpisodePreloader.isSafeForSilentPreload(
                                "vod1", "csp_Bili", "B站", "bv123")
                        && !NextEpisodePreloader.isSafeForSilentPreload(
                                "vod1", "csp_Demo", "磁力", "magnet:?xt=urn:btih:123"),
                "NextEpisodePreloader.isSafeForSilentPreload excludes interactive/netdisk/live/magnet");

        Cms.Episode rawNext = new Cms.Episode();
        rawNext.name = "第02集";
        rawNext.url = "ep_02";
        String preloadKey = NextEpisodePreloader.buildCacheKey("vod1", "线路A", rawNext);
        Cms.Episode resolvedNext = new Cms.Episode();
        resolvedNext.name = "第02集";
        resolvedNext.url = "https://cdn.example.test/ep02/index.m3u8";
        NextEpisodePreloader.putPreloadedForTest(preloadKey, resolvedNext, 10_000L);
        Cms.Episode consumed = NextEpisodePreloader.consumeIfFreshByKey(preloadKey, 25_000L);
        check(
                consumed != null
                        && "https://cdn.example.test/ep02/index.m3u8".equals(consumed.url)
                        && NextEpisodePreloader.consumeIfFreshByKey(preloadKey, 25_100L) == null,
                "NextEpisodePreloader consumes fresh preloaded episode once cleanly");
        NextEpisodePreloader.putPreloadedForTest(preloadKey, resolvedNext, 10_000L);
        check(
                NextEpisodePreloader.consumeIfFreshByKey(
                                preloadKey,
                                10_000L + NextEpisodePreloader.PRELOAD_CACHE_TTL_MS + 1L)
                        == null,
                "NextEpisodePreloader expires stale preloaded URLs past 8-minute TTL");
        NextEpisodePreloader.resetAll();

        // 3. MoviePlayer.VideoStallWatchdog (7s advancing clock with 0 rendered frames)
        MoviePlayer.VideoStallWatchdog wd = new MoviePlayer.VideoStallWatchdog();
        for (int s = 0; s <= 15; s++) {
            check(
                    !wd.onTick(true, false, true, true, s * 1000, s * 24),
                    "VideoStallWatchdog never trips when video frames advance (" + s + "s)");
        }
        wd.reset();
        wd.onTick(true, false, true, true, 1000, 50);
        wd.onTick(true, false, true, true, 4000, 50); // +3s stalled
        wd.onTick(true, true, true, true, 5000, 50); // buffering resets baseline!
        wd.onTick(true, false, true, true, 5000, 50); // new baseline
        check(
                !wd.onTick(true, false, true, true, 10_000, 50), // +5s (<7s)
                "VideoStallWatchdog resets stall accumulator across buffering");
        check(
                wd.onTick(true, false, true, true, 12_500, 50)
                        && !wd.onTick(true, false, true, true, 14_000, 50),
                "VideoStallWatchdog trips once at >=7s zero-frame audio advance");

        // 4. WebResolver multi-candidate ranking & standby qualities attachment
        java.util.List<WebResolver.SniffCandidate> rawCands =
                java.util.Arrays.asList(
                        new WebResolver.SniffCandidate(
                                "https://cdn.example.test/intro.mp4",
                                java.util.Collections.singletonMap("Referer", "https://page.test"),
                                WebResolver.scoreMediaCandidate(
                                        "https://cdn.example.test/intro.mp4")),
                        new WebResolver.SniffCandidate(
                                "https://hls.example.test/master.m3u8?tok=1",
                                java.util.Collections.singletonMap("Referer", "https://page.test"),
                                WebResolver.scoreMediaCandidate(
                                        "https://hls.example.test/master.m3u8?tok=1")),
                        new WebResolver.SniffCandidate(
                                "https://backup.example.test/video.mp4",
                                java.util.Collections.singletonMap("Referer", "https://page.test"),
                                WebResolver.scoreMediaCandidate(
                                        "https://backup.example.test/video.mp4")));
        java.util.List<WebResolver.SniffCandidate> ranked = WebResolver.rankCandidates(rawCands);
        check(
                ranked.size() == 3
                        && ranked.get(0).url.contains("master.m3u8")
                        && ranked.get(0).score == 30,
                "WebResolver.rankCandidates promotes adaptive .m3u8 playlist above raw .mp4");
        JSONObject sniffMedia = new JSONObject();
        WebResolver.attachStandbyCandidates(
                sniffMedia,
                ranked.get(0).url,
                ranked.get(0).headers,
                ranked.subList(1, ranked.size()));
        org.json.JSONArray sniffQualities = sniffMedia.optJSONArray("qualities");
        check(
                sniffQualities != null
                        && sniffQualities.length() == 3
                        && sniffMedia.optInt("_qualityIdx", -1) == 0
                        && sniffQualities.getJSONObject(1).optString("url").contains("intro.mp4"),
                "WebResolver.attachStandbyCandidates wires primary + standby candidates into media.qualities");

        // 5. DecoderRenderersFactory hybrid DV-in-HEVC base-layer sanitization
        byte[] hvcCRecord = new byte[] {1, 2, 0x60, 0, 0, 0}; // byte[1]=2 (Main10), not dvcC
        byte[] dvcCRecord = new byte[] {1, 0, 0x10, 0x06, 0x10}; // DV Profile 8, compatId 1 (HDR10)
        androidx.media3.common.Format hybridHevcDv =
                new androidx.media3.common.Format.Builder()
                        .setSampleMimeType(androidx.media3.common.MimeTypes.VIDEO_H265)
                        .setCodecs("dvhe.08.06")
                        .setInitializationData(java.util.Arrays.asList(hvcCRecord, dvcCRecord))
                        .build();
        androidx.media3.common.Format strippedBase =
                DecoderRenderersFactory.toBaseLayerFormat(hybridHevcDv);
        check(
                DecoderRenderersFactory.hasConvertibleDolbyVisionMetadata(hybridHevcDv)
                        && strippedBase != null
                        && androidx.media3.common.MimeTypes.VIDEO_H265.equals(
                                strippedBase.sampleMimeType)
                        && strippedBase.codecs == null
                        && strippedBase.initializationData.size() == 1
                        && strippedBase.initializationData.get(0) == hvcCRecord
                        && strippedBase.colorInfo != null
                        && strippedBase.colorInfo.colorTransfer
                                == androidx.media3.common.C.COLOR_TRANSFER_ST2084,
                "DecoderRenderersFactory strips dvcC and dvhe.* codec from hybrid video/hevc DV8 streams");

        // 6. Static wiring checks on CspEngine & PlaybackController
        String cspSrc = readSource(srcDir, "CspEngine.java");
        String pcSrc = readSource(srcDir, "PlaybackController.java");
        check(
                cspSrc.contains("PluginBootGuard.beginLoad(")
                        && cspSrc.contains("artifact.setReadOnly();")
                        && cspSrc.contains("PluginBootGuard.confirmStableWindow("),
                "CspEngine wires PluginBootGuard 8s probe and Android 14+ artifact.setReadOnly()");
        check(
                (pcSrc.contains("NextEpisodePreloader.consumeEntryIfFresh(")
                                || pcSrc.contains("NextEpisodePreloader.consumeIfFresh("))
                        && pcSrc.contains("trySeamlessFullscreenHotSwitch(")
                        && pcSrc.contains("livePlayer.hotTransitionToEpisode(")
                        && pcSrc.contains("NextEpisodePreloader.maybeScheduleOnTick(")
                        && pcSrc.contains("a.player.checkVideoStallOnTick(a.foreground);")
                        && pcSrc.contains("WebResolver.attachStandbyCandidates(")
                        && pcSrc.contains(
                                "episode.media.remove(MEDIA_KEY_SINGLE_PLAY_FALLBACK_FROM_MPV);"),
                "PlaybackController wires NextEpisodePreloader, seamless hot switch, VideoStallWatchdog, WebResolver standbys, and cross-episode fallback reset");

        // 7. Seamless episode transition + Intro/Outro linkage pure-JVM verification
        TmdbService.IntroTimestamps leadingIntroTs =
                new TmdbService.IntroTimestamps(
                        java.util.Collections.singletonList(new TmdbService.TimeRange(0L, 92_000L)),
                        java.util.Collections.singletonList(
                                new TmdbService.TimeRange(2_520_000L, -1L)));
        TmdbService.IntroTimestamps coldOpenIntroTs =
                new TmdbService.IntroTimestamps(
                        java.util.Collections.singletonList(
                                new TmdbService.TimeRange(125_000L, 215_000L)),
                        java.util.Collections.<TmdbService.TimeRange>emptyList());
        check(
                IntroSkipEvaluator.computeSeamlessNextStartMs(340_000, 90, leadingIntroTs)
                                == 340_000
                        && IntroSkipEvaluator.computeSeamlessNextStartMs(-1, 90, leadingIntroTs)
                                == 0
                        && IntroSkipEvaluator.computeSeamlessNextStartMs(0, 85, leadingIntroTs)
                                == 85_000
                        && IntroSkipEvaluator.computeSeamlessNextStartMs(0, 0, leadingIntroTs)
                                == 92_000
                        && IntroSkipEvaluator.computeSeamlessNextStartMs(0, 0, coldOpenIntroTs)
                                == 0,
                "IntroSkipEvaluator.computeSeamlessNextStartMs prioritizes bookmark > manual intro > leading TheIntroDB and preserves cold opens");

        IntroSkipEvaluator preSkippedEval = new IntroSkipEvaluator();
        preSkippedEval.resetForEpisode(77L, 85, 120);
        preSkippedEval.markLeadingIntroPreSkipped(85_000L);
        preSkippedEval.applyCommunityTimestamps(77L, leadingIntroTs);
        check(
                preSkippedEval.evaluate(1000L, 2_700_000L, true, true).action
                                == IntroSkipEvaluator.ACTION_NONE
                        && preSkippedEval.resolveEffectiveEndMs(2_700_000L) == 2_580_000L
                        && preSkippedEval.evaluate(2_581_000L, 2_700_000L, true, true).action
                                == IntroSkipEvaluator.ACTION_NEXT_EPISODE,
                "IntroSkipEvaluator.markLeadingIntroPreSkipped suppresses duplicate leading intro skip while keeping outro skip armed");

        String sampleM3u8 =
                "#EXTM3U\n"
                        + "#EXT-X-TARGETDURATION:10\n"
                        + "#EXTINF:10.0,\nseg0.ts\n"
                        + "#EXTINF:10.0,\nseg1.ts\n"
                        + "#EXTINF:10.0,\nsub/seg2.ts\n";
        check(
                "https://cdn.example.com/hls/seg0.ts"
                                .equals(
                                        NextEpisodePreloader.resolveHlsTargetSegmentUrl(
                                                sampleM3u8,
                                                "https://cdn.example.com/hls/index.m3u8",
                                                0L))
                        && "https://cdn.example.com/hls/sub/seg2.ts"
                                .equals(
                                        NextEpisodePreloader.resolveHlsTargetSegmentUrl(
                                                sampleM3u8,
                                                "https://cdn.example.com/hls/index.m3u8",
                                                23_000L))
                        && NextEpisodePreloader.shouldTriggerPreload(
                                false, true, true, false, 1_800_000, 2_700_000, 1_830_000, 20_000L,
                                0L),
                "NextEpisodePreloader warms post-intro HLS target segments and triggers 45s ahead of early outro cuts");
    }

    private static void verifyUiPopupButtonAndMotionRefresh(Path srcDir) throws Exception {
        // 1. Concentric radius law (better-ui: R_inner = max(floor, R_outer - padding))
        check(
                Math.abs(MobileTheme.computeConcentricInnerRadiusDp(28f, 14f, 12f) - 14f) < 0.001f
                        && Math.abs(MobileTheme.computeConcentricInnerRadiusDp(28f, 12f, 12f) - 16f)
                                < 0.001f
                        && Math.abs(MobileTheme.computeConcentricInnerRadiusDp(28f, 22f, 12f) - 12f)
                                < 0.001f
                        && Math.abs(
                                        MobileTheme.computeConcentricInnerRadiusDp(
                                                        Float.NaN, 12f, 10f)
                                                - 10f)
                                < 0.001f,
                "MobileTheme.computeConcentricInnerRadiusDp enforces nested concentric geometry");

        // 2. Underdamped tactile release & modal enter spring settle bounds (<0.38s @ 60/120Hz)
        float dt60 = 1f / 60f;
        float dt120 = 1f / 120f;
        int relSteps60 =
                MobileMotion.measureSpringSettleSteps(
                        MobileMotion.SPRING_TACTILE_RELEASE, dt60, 0.0015f);
        int relSteps120 =
                MobileMotion.measureSpringSettleSteps(
                        MobileMotion.SPRING_TACTILE_RELEASE, dt120, 0.0015f);
        int modSteps60 =
                MobileMotion.measureSpringSettleSteps(
                        MobileMotion.SPRING_MODAL_ENTER, dt60, 0.0018f);
        int modSteps120 =
                MobileMotion.measureSpringSettleSteps(
                        MobileMotion.SPRING_MODAL_ENTER, dt120, 0.0018f);
        check(
                relSteps60 > 0
                        && relSteps60 * dt60 < 0.38f
                        && relSteps120 > 0
                        && relSteps120 * dt120 < 0.38f
                        && modSteps60 > 0
                        && modSteps60 * dt60 < 0.38f
                        && modSteps120 > 0
                        && modSteps120 * dt120 < 0.38f,
                "MobileMotion SPRING_TACTILE_RELEASE and SPRING_MODAL_ENTER settle < 0.38s at 60/120Hz");

        // Verify subtle underdamped follow-through peak stays crisp (1.001 < peak < 1.035)
        MotionTokens.SpringState releaseProbe = new MotionTokens.SpringState(0.95f, 0f);
        float peakScale = 0.95f;
        for (int i = 0; i < 120; i++) {
            boolean moving =
                    MotionTokens.stepUnderdampedSpring(
                            releaseProbe, 1f, MobileMotion.SPRING_TACTILE_RELEASE, dt120, 0.0004f);
            if (releaseProbe.value > peakScale) peakScale = releaseProbe.value;
            if (!moving) break;
        }
        check(
                peakScale > 1.001f
                        && peakScale < 1.035f
                        && Math.abs(releaseProbe.value - 1f) < 0.001f,
                "SPRING_TACTILE_RELEASE delivers subtle tactile follow-through without rubbery wobble");

        // 3. Static component & surface refresh verification across UI system files
        String themeSrc = readSource(srcDir, "MobileTheme.java");
        String sheetSrc = readSource(srcDir, "MobileBottomSheet.java");
        String dialogSrc = readSource(srcDir, "AppDialog.java");
        String groupSrc = readSource(srcDir, "MobileSectionGroup.java");
        String widgetsSrc = readSource(srcDir, "UiWidgets.java");
        String stylerSrc = readSource(srcDir, "PluginDialogStyler.java");
        String detailSrc = readSource(srcDir, "MobileDetailScreen.java");
        check(
                themeSrc.contains("sheetSurfaceBg(")
                        && themeSrc.contains("modalSurfaceBg(")
                        && themeSrc.contains("tonalPillBg(")
                        && themeSrc.contains("softAccentPillBg(")
                        && themeSrc.contains("groupedCardBg(")
                        && themeSrc.contains("iconMedallionBg("),
                "MobileTheme exposes sculpted sheet, modal, tonal pill, grouped card, and icon medallion tokens");
        check(
                sheetSrc.contains("MobileTheme.sheetSurfaceBg(")
                        && sheetSrc.contains("MobileTheme.softAccentPillBg(")
                        && sheetSrc.contains("MobileTheme.dangerActionBg(")
                        && sheetSrc.contains("MobileMotion.animateModalSpringIn("),
                "MobileBottomSheet uses 28dp sculpted sheet/modal chrome, pill header actions, and spring modal entrance");
        check(
                dialogSrc.contains("MobileTheme.modalSurfaceBg(a, 28f)")
                        && dialogSrc.contains("createCheckmarkDrawable(")
                        && dialogSrc.contains("MobileMotion.animateModalSpringIn(panel)"),
                "AppDialog uses 28dp sculpted modal chrome, vector checkmark choice rows, and spring entrance");
        check(
                groupSrc.contains("MobileTheme.groupedCardBg(a, 18f)")
                        && groupSrc.contains("MobileTheme.iconMedallionBg(")
                        && groupSrc.contains("thumbStrokePaint")
                        && widgetsSrc.contains("MobileTheme.softAccentPillBg(a, 16f)")
                        && stylerSrc.contains("sheetBg.setCornerRadius(a.dp(28));")
                        && detailSrc.contains("MobileTheme.ohosDetailCardBg(")
                        && detailSrc.contains("MobileTheme.ohosDetailChipBg("),
                "MobileSectionGroup, UiWidgets, PluginDialogStyler, and MobileDetailScreen adopt refreshed tokens");
    }
}
