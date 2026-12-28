// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import android.view.KeyEvent;
import com.cloud.movie.tv.TvSetupGuide.WelcomeKeys;
import com.cloud.movie.tv.TvSetupGuide.WelcomeKeys.Decision;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;

/** Offline JVM verification for OnboardingScreen and FirstPlayGestureHint state machines. */
public final class OnboardingStateChecks {
    private static int passed;

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("FAILED: " + message);
        }
        passed++;
    }

    private static void verifyWelcomeRemoteKeys() {
        int remote = 7;
        long click = 1_100L;
        int[] appKeys = {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_7
        };
        for (int key : appKeys) {
            WelcomeKeys gate = new WelcomeKeys();
            check(
                    gate.dispatch(true, key, KeyEvent.ACTION_UP, 0, remote, click - 1)
                            == Decision.CONSUME,
                    "A stray release does not start the guide: " + key);
            check(
                    gate.dispatch(true, key, KeyEvent.ACTION_DOWN, 1, remote, click - 1)
                            == Decision.CONSUME,
                    "A key already held coming into the app does not start the guide: " + key);
            check(
                    gate.dispatch(true, key, KeyEvent.ACTION_DOWN, 0, remote, click)
                            == Decision.OPEN_GUIDE,
                    "Fresh app-delivered key starts at page one: " + key);
            check(
                    gate.dispatch(false, key, KeyEvent.ACTION_DOWN, 1, remote, click)
                            == Decision.CONSUME,
                    "Held welcome key does not pause, page, back out or skip: " + key);
            check(
                    gate.dispatch(false, key, KeyEvent.ACTION_UP, 0, remote, click)
                            == Decision.CONSUME,
                    "Welcome-key release does not reach guide or quick exit: " + key);
            check(
                    gate.dispatch(false, key, KeyEvent.ACTION_DOWN, 0, remote, click + 1)
                            == Decision.PASS,
                    "Fresh press works normally in guide: " + key);
        }
        int[] osKeys = {
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_TV_POWER,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_WAKEUP,
            KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_ASSIST,
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_TV_INPUT,
            KeyEvent.KEYCODE_TV_INPUT_HDMI_1
        };
        WelcomeKeys gate = new WelcomeKeys();
        for (int key : osKeys) {
            check(
                    gate.dispatch(true, key, KeyEvent.ACTION_DOWN, 0, remote, click)
                            == Decision.PASS,
                    "System controls pass, including during welcome: " + key);
            check(
                    gate.dispatch(true, key, KeyEvent.ACTION_UP, 0, remote, click) == Decision.PASS,
                    "Release of a system control passes: " + key);
        }
        check(
                gate.dispatch(
                                true,
                                KeyEvent.KEYCODE_DPAD_CENTER,
                                KeyEvent.ACTION_DOWN,
                                0,
                                remote,
                                click)
                        == Decision.OPEN_GUIDE,
                "OK opens the first slide");
        check(
                gate.dispatch(
                                false,
                                KeyEvent.KEYCODE_DPAD_CENTER,
                                KeyEvent.ACTION_UP,
                                0,
                                remote + 1,
                                click)
                        == Decision.PASS,
                "Another remote is not swallowed");
        check(
                gate.dispatch(
                                false,
                                KeyEvent.KEYCODE_DPAD_CENTER,
                                KeyEvent.ACTION_DOWN,
                                0,
                                remote,
                                click + 1)
                        == Decision.PASS,
                "A new press has a different downTime");
        check(
                gate.dispatch(
                                false,
                                KeyEvent.KEYCODE_DPAD_CENTER,
                                KeyEvent.ACTION_UP,
                                0,
                                remote,
                                click)
                        == Decision.CONSUME,
                "Original release remains isolated");
        check(
                gate.dispatch(
                                false,
                                KeyEvent.KEYCODE_DPAD_CENTER,
                                KeyEvent.ACTION_UP,
                                0,
                                remote,
                                click)
                        == Decision.PASS,
                "Released press no longer armed");
    }

    public static void main(String[] args) throws Exception {
        Locale original = Locale.getDefault();
        java.lang.reflect.Method language =
                OnboardingScreen.class.getDeclaredMethod("isChineseLocale");
        language.setAccessible(true);
        try {
            for (Locale locale :
                    new Locale[] {Locale.CHINA, Locale.TAIWAN, Locale.US, Locale.FRANCE}) {
                Locale.setDefault(locale);
                boolean zh = (boolean) language.invoke(null);
                String last = TvSetupGuide.page(4).title(zh);
                check(
                        last.equals(
                                locale.getLanguage().equals("zh") ? "跨设备续播" : "Continue watching"),
                        "TV language follows locale " + locale);
                TvAppleGuideStageView.ChapterInfo engine =
                        TvAppleGuideStageView.getPlayerChapter(1, zh);
                TvAppleGuideStageView.ChapterInfo sleep =
                        TvAppleGuideStageView.getPlayerChapter(4, zh);
                check(
                        engine.buttonKey.equals("more")
                                && engine.detail.contains(zh ? "播放器内核" : "Player Engine"),
                        "More opens player engine selection");
                check(
                        sleep.buttonKey.equals("more")
                                && sleep.detail.contains(zh ? "停止" : "stop playback"),
                        "Sleep timer stops playback");
            }
        } finally {
            Locale.setDefault(original);
        }

        // 1. Fresh launch state and 5-act navigation
        OnboardingScreen.MemoryStore store = new OnboardingScreen.MemoryStore();
        check(
                OnboardingScreen.Controller.shouldShowOnLaunch(store),
                "Fresh store should show onboarding");

        OnboardingScreen.Controller ctrl = new OnboardingScreen.Controller(store);
        check(ctrl.getCurrentAct() == 0 && ctrl.isFirstAct(), "Starts at Act 1 (index 0)");
        check(!ctrl.previousAct(), "Cannot step before Act 1");
        for (int i = 1; i < OnboardingScreen.ACT_COUNT; i++) {
            check(ctrl.nextAct(), "Step forward to act " + i);
            check(ctrl.getCurrentAct() == i, "Current act equals " + i);
        }
        check(ctrl.isLastAct(), "Reached Act 5 (index 4)");
        check(!ctrl.nextAct(), "Cannot step past Act 5");

        // 2. Back key steps back on TV/mobile until Act 1, then skips & persists
        check(!ctrl.handleBack(), "Back on Act 5 steps to Act 4");
        check(ctrl.getCurrentAct() == 3, "Act is now 3");
        ctrl.goToAct(0);
        check(ctrl.handleBack(), "Back on Act 1 exits onboarding");
        check(ctrl.isFinished() && ctrl.isSkipped(), "Marked finished and skipped");
        check(
                !OnboardingScreen.Controller.shouldShowOnLaunch(store),
                "Completed version suppresses relaunch");
        check(
                store.getInt(OnboardingScreen.KEY_ONBOARDING_DONE_VERSION, 0)
                        == OnboardingScreen.CURRENT_VERSION,
                "Stored onboarding_done_version == 1");

        OnboardingScreen.MemoryStore tvStore = new OnboardingScreen.MemoryStore();
        OnboardingScreen.Controller tv =
                new OnboardingScreen.Controller(tvStore, OnboardingScreen.TV_SETUP_STEP_COUNT);
        check(
                OnboardingScreen.TV_SETUP_STEP_COUNT == 5,
                "TV guide has five read-only walkthrough pages");
        check(tv.isFirstAct() && !tv.isLastAct(), "TV starts with website sign-in");
        TvSetupGuide.Page[] sequence = {
            TvSetupGuide.Page.SUBSCRIPTION,
            TvSetupGuide.Page.EMBY,
            TvSetupGuide.Page.LIVE,
            TvSetupGuide.Page.NETDISK,
            TvSetupGuide.Page.WEBSITE_SYNC
        };
        for (int i = 0; i < sequence.length; i++) {
            TvSetupGuide.Page page = TvSetupGuide.page(i);
            check(page == sequence[i], "Carousel route identity " + i);
            check(
                    page.title(true).length() > 0 && page.title(false).length() > 0,
                    "Bilingual title " + i);
            check(page.stepCount() == 3, "Each guide has three short instructions " + i);
            for (int j = 0; j < page.stepCount(); j++) {
                check(
                        page.stepText(true, j).length() > 0 && page.stepText(false, j).length() > 0,
                        "Bilingual walkthrough step " + j);
                check(!page.stepText(true, j).contains("://"), "No live payload " + j);
            }
            check(
                    page.summary(true).length() > 0 && page.summary(false).length() > 0,
                    "Bilingual explanation " + i);
            check(
                    !page.summary(true).contains("://"),
                    "No sample URLs or automatic endpoints " + i);
            if (i < sequence.length - 1) check(tv.nextAct(), "Step forward " + i);
        }
        check(
                tv.isLastAct() && !tv.nextAct(),
                "Legacy linear act progression ends at website sync");
        check(!tv.handleBack() && tv.getCurrentAct() == 3, "Back returns to previous TV chapter");
        check(TvSetupGuide.nextManual(0, -1) == 4, "Left wraps from subscriptions to website sync");
        check(TvSetupGuide.nextManual(4, 1) == 0, "Right wraps back to subscriptions");
        check(TvSetupGuide.nextManual(2, 0) == 2, "No direction leaves the active page");
        verifyWelcomeRemoteKeys();
        check(
                TvSetupGuide.IDLE_ADVANCE_MS * TvSetupGuide.COUNT == 9_200L,
                "One complete guide loop is 9.2 seconds");
        check(TvSetupGuide.demoStep(-1L, 3) == 0, "Demo never indexes below its first step");
        check(TvSetupGuide.demoStep(449L, 3) == 0, "First illustrated focus");
        check(TvSetupGuide.demoStep(450L, 3) == 1, "Second illustrated focus");
        check(TvSetupGuide.demoStep(900L, 3) == 2, "Third illustrated focus");
        check(TvSetupGuide.demoStep(1350L, 3) == 2, "Demo rests on final focus");
        check(!TvSetupGuide.canAdvance(-1, false, false, false, true), "Welcome is separate");
        check(TvSetupGuide.nextManual(4, 1) == 0, "Auto and manual wrap to subscription only");
        for (int i = 0; i < 5; i++) {
            check(
                    TvSetupGuide.canAdvance(i, false, false, false, true),
                    "Idle playback includes the last-to-first edge");
            check(
                    !TvSetupGuide.canAdvance(i, true, false, false, true),
                    "Remote interaction permanently pauses this session");
            check(
                    !TvSetupGuide.canAdvance(i, false, true, false, true),
                    "Reduce Motion also disables the carousel timer");
            check(
                    !TvSetupGuide.canAdvance(i, false, false, true, true),
                    "Accessibility users browse manually");
            check(
                    !TvSetupGuide.canAdvance(i, false, false, false, false),
                    "No timer while hidden or unfocused");
            OnboardingScreen.MemoryStore each = new OnboardingScreen.MemoryStore();
            OnboardingScreen.Controller direct =
                    new OnboardingScreen.Controller(each, OnboardingScreen.TV_SETUP_STEP_COUNT);
            direct.goToAct(i);
            direct.complete(true);
            check(
                    direct.isFinished()
                            && direct.isSkipped()
                            && !OnboardingScreen.Controller.shouldShowOnLaunch(each),
                    "Every chapter can skip once and persist");
        }
        tv.goToAct(0);
        check(tv.handleBack() && tv.isSkipped(), "TV Back from first chapter dismisses");
        check(!OnboardingScreen.Controller.shouldShowOnLaunch(tvStore), "TV skip persists");
        OnboardingScreen.Controller.resetForReplay(tvStore);
        check(
                OnboardingScreen.Controller.shouldShowOnLaunch(tvStore),
                "TV explicit replay still works");
        tv = new OnboardingScreen.Controller(tvStore, OnboardingScreen.TV_SETUP_STEP_COUNT);
        tv.complete(false);
        check(tv.isFinished() && !tv.isSkipped(), "TV explicit completion persists");
        check(
                !OnboardingScreen.Controller.shouldShowOnLaunch(tvStore),
                "Legacy done version remains valid; no surprise upgrade onboarding");

        OnboardingScreen.MemoryStore freshStore = new OnboardingScreen.MemoryStore();
        OnboardingScreen.Controller firstTv =
                new OnboardingScreen.Controller(freshStore, OnboardingScreen.TV_SETUP_STEP_COUNT);
        check(OnboardingScreen.Controller.isFreshInstallation(42L, 42L), "Fresh package evidence");
        check(!OnboardingScreen.Controller.isFreshInstallation(42L, 56L), "Existing app update");
        check(
                !OnboardingScreen.Controller.isFreshInstallation(0L, 0L),
                "Missing data never triggers welcome");
        check(firstTv.needsTvWelcome(true, false), "Fresh and unpainted shows welcome");
        check(
                firstTv.needsTvWelcome(true, false),
                "Checking before first draw does not consume welcome");
        check(!firstTv.needsTvWelcome(true, true), "Manual replay starts at guide without welcome");
        check(
                !firstTv.needsTvWelcome(false, false),
                "Upgrades won't get welcome even without the new flag");
        firstTv.markTvWelcomePainted();
        check(!firstTv.needsTvWelcome(true, false), "Rendering once consumes only welcome");
        check(
                OnboardingScreen.Controller.shouldShowOnLaunch(freshStore),
                "Welcome paint does not complete the guide");
        OnboardingScreen.Controller.resetForReplay(freshStore);
        check(!firstTv.needsTvWelcome(true, false), "Replay reset never alters painted marker");
        OnboardingScreen.MemoryStore doneBeforeWelcome = new OnboardingScreen.MemoryStore();
        doneBeforeWelcome.putInt("onboarding_done_version", 1);
        check(
                !OnboardingScreen.Controller.shouldShowOnLaunch(doneBeforeWelcome),
                "A pre-existing v1 completion still suppresses the tour");
        check(
                !new OnboardingScreen.Controller(
                                doneBeforeWelcome, OnboardingScreen.TV_SETUP_STEP_COUNT)
                        .needsTvWelcome(true, false),
                "Legacy completed version skips new welcome");

        // 3. Personalization constraints & Act 4 HUD demo cycle
        ctrl.goToAct(4);
        ctrl.setReduceMotion(true);
        ctrl.setReduceTransparency(true);
        ctrl.setUiScalePercent(120);
        check(ctrl.getCurrentAct() == 4, "Personalization changes keep active act on Act 5");
        check(
                ctrl.isReduceMotion() && ctrl.isReduceTransparency(),
                "Accessibility flags persisted in controller");
        check(ctrl.getUiScalePercent() == 120, "Valid scale 120% accepted");
        ctrl.setUiScalePercent(999);
        check(ctrl.getUiScalePercent() == 120, "Invalid scale ignored");
        check(ctrl.getHudDemoStep() == 0, "HUD demo starts at step 0");
        check(ctrl.cycleHudDemoStep() == 1, "HUD demo cycles to step 1");
        check(ctrl.cycleHudDemoStep() == 2, "HUD demo cycles to step 2");
        check(ctrl.cycleHudDemoStep() == 0, "HUD demo wraps back to step 0");

        // 4. FirstPlayGestureHint max-3-displays policy
        OnboardingScreen.MemoryStore hintStore = new OnboardingScreen.MemoryStore();
        check(FirstPlayGestureHint.Policy.shouldShow(hintStore), "Hint eligible initially");
        check(FirstPlayGestureHint.Policy.recordShown(hintStore) == 1, "Count 1");
        check(FirstPlayGestureHint.Policy.shouldShow(hintStore), "Hint eligible after 1 show");
        check(FirstPlayGestureHint.Policy.recordShown(hintStore) == 2, "Count 2");
        check(FirstPlayGestureHint.Policy.shouldShow(hintStore), "Hint eligible after 2 shows");
        check(FirstPlayGestureHint.Policy.recordShown(hintStore) == 3, "Count 3");
        check(!FirstPlayGestureHint.Policy.shouldShow(hintStore), "Hint suppressed after 3 shows");

        // 5. One-tap dismiss forever
        OnboardingScreen.MemoryStore dismissStore = new OnboardingScreen.MemoryStore();
        check(
                FirstPlayGestureHint.Policy.shouldShow(dismissStore),
                "Dismiss store eligible initially");
        FirstPlayGestureHint.Policy.dismissForever(dismissStore);
        check(
                !FirstPlayGestureHint.Policy.shouldShow(dismissStore),
                "Dismissed forever suppresses hint");
        check(FirstPlayGestureHint.Policy.isDismissed(dismissStore), "isDismissed == true");

        // 6. Replay reset clears both onboarding and play hint counters
        OnboardingScreen.Controller.resetForReplay(dismissStore);
        check(
                OnboardingScreen.Controller.shouldShowOnLaunch(dismissStore),
                "Replay re-enables onboarding");
        check(
                FirstPlayGestureHint.Policy.shouldShow(dismissStore),
                "Replay re-enables first-play hint");

        // 7. Bilingual copy checks (Touch & TV)
        check(
                FirstPlayGestureHint.Policy.hintCopy(false, true).contains("2.0×"),
                "Touch ZH copy mentions 2.0x speed");
        check(
                FirstPlayGestureHint.Policy.hintCopy(true, true).contains("长按左右键"),
                "TV ZH copy mentions long-press left/right");
        check(
                FirstPlayGestureHint.Policy.hintCopy(false, false).contains("2.0×"),
                "Touch EN copy mentions 2.0x speed");
        check(
                FirstPlayGestureHint.Policy.hintCopy(true, false).contains("Left/Right"),
                "TV EN copy mentions Left/Right");

        // 8. Parse generated android-tv/src/main/assets/demo/manifest.json
        if (args.length > 0) {
            Path manifestPath = Paths.get(args[0]);
            String raw = new String(Files.readAllBytes(manifestPath), Charset.forName("UTF-8"));
            List<OnboardingScreen.DemoItem> items = OnboardingScreen.parseManifest(raw);
            check(items.size() == 14, "Manifest contains exactly 14 demo items");
            for (OnboardingScreen.DemoItem item : items) {
                check("示例".equals(item.badgeZh), "Item " + item.id + " badgeZh == 示例");
                check("DEMO".equals(item.badgeEn), "Item " + item.id + " badgeEn == DEMO");
                check(item.titleZh.startsWith("示例"), "Item " + item.id + " titleZh starts with 示例");
                check(
                        item.titleEn.startsWith("Sample"),
                        "Item " + item.id + " titleEn starts with Sample");
                check(!item.specs.isEmpty(), "Item " + item.id + " has spec tags");
            }
        }

        System.out.println("PASS OnboardingStateChecks (" + passed + " assertions)");
    }
}
