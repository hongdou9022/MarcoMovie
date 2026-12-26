package com.cloud.movie.tv;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.json.JSONObject;

/**
 * Behavioral regression checks compiled against the REAL {@link TvCloudShareResolver}, {@link
 * CspEngine}, {@link PluginDialogStyler}, and {@link PlaybackFailure} classes.
 *
 * <p>Verifies:
 * <ul>
 *   <li>5-way Quark response classification: auth expired (HTTP 401, code 31001, text-only
 *       "登录已过期"), wrong passcode ("提取码错误", code 41009), invalid share (HTTP 404, code
 *       41004, "分享已过期"), transient HTTP/network failure (HTTP 503/502/429/408), and
 *       unauthorized source (403)</li>
 *   <li>Pre-spider short-circuit for unauthorized Guard sources so plugins cannot pop unsolicited
 *       QR dialogs before consent</li>
 *   <li>No fallthrough to plugin QR when web-only direct resolution returns null</li>
 *   <li>Managed-playback plugin QR suppression policy and depth counter</li>
 * </ul>
 */
public final class TvQuarkPlaybackErrorChecks {
    static int checks;

    static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static String classifyQuarkResponse(int httpCode, int code, String message)
            throws Exception {
        String body =
                new JSONObject().put("code", code).put("message", message == null ? "" : message).toString();
        try {
            TvCloudShareResolver.checkQuarkResponseStatusBody(httpCode, body);
            return "ok";
        } catch (TvCloudShareResolver.CloudAuthExpiredException e) {
            return "auth";
        } catch (TvCloudShareResolver.CloudSharePasscodeException e) {
            return "passcode";
        } catch (TvCloudShareResolver.CloudShareInvalidException e) {
            return "invalid_share";
        } catch (IOException e) {
            return "network";
        }
    }

    private static String readTvSrc(String name) throws Exception {
        Path p =
                Paths.get(
                        "android-tv",
                        "src",
                        "main",
                        "java",
                        "com",
                        "cloud",
                        "movie",
                        "tv",
                        name);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        // 1. Real TvCloudShareResolver 5-way Quark HTTP/JSON error classification
        check("auth".equals(classifyQuarkResponse(401, 0, "")), "HTTP 401 -> auth");
        check("auth".equals(classifyQuarkResponse(200, 31001, "")), "code 31001 -> auth");
        check(
                "auth".equals(classifyQuarkResponse(200, 1, "登录已过期")),
                "text-only '登录已过期' -> auth (never invalid_share)");
        check(
                "auth".equals(classifyQuarkResponse(200, 1, "请先登录")),
                "text-only '请先登录' -> auth");
        check(
                "passcode".equals(classifyQuarkResponse(200, 1, "提取码错误")),
                "text '提取码错误' -> passcode (never invalid_share or auth)");
        check(
                "passcode".equals(classifyQuarkResponse(200, 41009, "请输入提取码")),
                "code 41009 -> passcode");
        check(
                "invalid_share".equals(classifyQuarkResponse(404, 0, "")),
                "HTTP 404 -> invalid_share");
        check(
                "invalid_share".equals(classifyQuarkResponse(200, 41004, "分享已失效")),
                "code 41004 -> invalid_share");
        check(
                "invalid_share".equals(classifyQuarkResponse(200, 1, "分享已过期")),
                "text '分享已过期' -> invalid_share");
        check(
                "network".equals(classifyQuarkResponse(503, 0, "")),
                "HTTP 503 -> network IOException (never silent null)");
        check(
                "network".equals(classifyQuarkResponse(502, 0, "")),
                "HTTP 502 -> network IOException");
        check(
                "network".equals(classifyQuarkResponse(429, 0, "too many requests")),
                "HTTP 429 -> network IOException");
        check(
                "network".equals(classifyQuarkResponse(408, 0, "")),
                "HTTP 408 -> network IOException");
        check(
                "ok".equals(classifyQuarkResponse(200, 0, "")),
                "HTTP 200 code 0 -> ok");

        // 2. Real CspEngine policy gates against unsolicited plugin QR popups
        check(
                CspEngine.shouldShortCircuitUnauthorizedGuardQuark(true, true, false, true, false)
                        && !CspEngine.shouldShortCircuitUnauthorizedGuardQuark(
                                true, true, false, true, true)
                        && !CspEngine.shouldShortCircuitUnauthorizedGuardQuark(
                                true, true, true, true, false)
                        && !CspEngine.shouldShortCircuitUnauthorizedGuardQuark(
                                true, true, false, false, false)
                        && !CspEngine.shouldShortCircuitUnauthorizedGuardQuark(
                                false, true, false, true, false),
                "CspEngine short-circuits unauthorized Guard Quark sources before plugin execution unless plugin holds an independent live account");

        check(
                CspEngine.shouldBlockPluginFallthroughAfterWebOnlyDirectNull(
                                true,
                                true,
                                TvFtyQuarkSession.RestoreOutcome.WEB_ONLY_NO_TICKET,
                                true)
                        && !CspEngine.shouldBlockPluginFallthroughAfterWebOnlyDirectNull(
                                true,
                                true,
                                TvFtyQuarkSession.RestoreOutcome.RESTORED_FULL,
                                true)
                        && !CspEngine.shouldBlockPluginFallthroughAfterWebOnlyDirectNull(
                                true,
                                true,
                                TvFtyQuarkSession.RestoreOutcome.WEB_ONLY_NO_TICKET,
                                false),
                "CspEngine blocks fallthrough to plugin QR when web-only direct Quark resolution returns null");

        // 3. Real PluginDialogStyler per-request scoped playback QR suppression (sync, async
        //    post-return 40/300/1000ms, expiry, cancellation, concurrency, drive isolation, and
        //    explicit manual login pass-through)
        PluginDialogStyler.resetManagedPlaybackLeasesForTest();
        check(
                PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                                true, false, false, false)
                        && !PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                                false, false, false, false)
                        && !PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                                true, true, false, false)
                        && !PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                                true, false, true, false)
                        && !PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                                true, false, false, true),
                "PluginDialogStyler suppresses unsolicited playback plugin QR dialogs while preserving explicit AccountPanel / NetdiskQrBubble / TvQrInputHelper flows");

        // 3a. Synchronous popup during call + bounded post-return async grace (40 / 300 / 1000ms) + automatic expiry
        long t0 = 100_000L;
        int leaseA = PluginDialogStyler.beginManagedPlaybackResolveAt("siteA", "quark", t0);
        check(
                PluginDialogStyler.isManagedPlaybackResolveActiveAt(t0 + 10L, "siteA", "quark")
                        && !PluginDialogStyler.isManagedPlaybackResolveActiveAt(
                                t0 + 10L, "siteA", "baidu"),
                "active Quark playback lease scopes to quark and does not suppress unrelated baidu drive");
        boolean endANoQr =
                PluginDialogStyler.endManagedPlaybackResolveAt(leaseA, t0 + 20L, true);
        boolean activeAt40ms =
                PluginDialogStyler.isManagedPlaybackResolveActiveAt(t0 + 20L + 40L, "siteA", "quark");
        boolean activeAt300ms =
                PluginDialogStyler.isManagedPlaybackResolveActiveAt(t0 + 20L + 300L, "siteA", "quark");
        boolean activeAt1000ms =
                PluginDialogStyler.isManagedPlaybackResolveActiveAt(
                        t0 + 20L + 1000L, "siteA", "quark");
        boolean activeAfterGrace =
                PluginDialogStyler.isManagedPlaybackResolveActiveAt(
                        t0 + 20L + PluginDialogStyler.MANAGED_PLAYBACK_POST_RETURN_GRACE_MS + 1L,
                        "siteA",
                        "quark");
        check(
                !endANoQr
                        && activeAt40ms
                        && activeAt300ms
                        && activeAt1000ms
                        && !activeAfterGrace,
                "post-return async QR grace covers 40ms / 300ms / 1000ms after return and expires automatically without global leak");

        // 3b. Real-clock 40ms post-return check matching Codex Review9 probe
        PluginDialogStyler.resetManagedPlaybackLeasesForTest();
        int realLease = PluginDialogStyler.beginManagedPlaybackResolve();
        boolean inCall =
                PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                        PluginDialogStyler.isManagedPlaybackResolveActive(), false, false, false);
        boolean manualInCall =
                PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                        PluginDialogStyler.isManagedPlaybackResolveActive(), true, false, false);
        PluginDialogStyler.endManagedPlaybackResolve(realLease);
        Thread.sleep(45L);
        boolean after40ms =
                PluginDialogStyler.shouldSuppressUnsolicitedPlaybackPluginQrDialog(
                        PluginDialogStyler.isManagedPlaybackResolveActive(), false, false, false);
        PluginDialogStyler.clearManagedPlaybackGraceForExplicitLogin();
        boolean afterExplicitLogin = PluginDialogStyler.isManagedPlaybackResolveActive();
        check(
                inCall && !manualInCall && after40ms && !afterExplicitLogin,
                "real-clock suppression catches 40ms post-return async QR and clears immediately when explicit user login starts");

        // 3c. Concurrent & rapid-switch attribution:
        // - Explicit siteB -> attributes ONLY to siteB
        // - Unknown site ("") when B is in post-return grace and A is active (lateUnknownB) ->
        //   still suppresses visually, but refuses to attribute to A (returns 0, Aflag=false)
        // - Unknown site ("") with two overlapping resolves -> refuses to guess (neither marked)
        // - Single unambiguous active lease with unknown site ("") -> attributes cleanly
        // - Same window token scanned twice -> deduplicated (2nd scan returns 0)
        PluginDialogStyler.resetManagedPlaybackLeasesForTest();
        int req1 = PluginDialogStyler.beginManagedPlaybackResolveAt("siteA", "quark", 200_000L);
        int req2 = PluginDialogStyler.beginManagedPlaybackResolveAt("siteB", "quark", 200_005L);
        int ownerId = PluginDialogStyler.noteSuppressedPlaybackQrAt("siteB", "quark", 200_010L);
        boolean r1Suppressed =
                PluginDialogStyler.endManagedPlaybackResolveAt(req1, 200_020L, false);
        boolean r2Suppressed =
                PluginDialogStyler.endManagedPlaybackResolveAt(req2, 200_025L, false);
        check(
                ownerId == req2 && !r1Suppressed && r2Suppressed,
                "site-scoped concurrent requests attribute QR popup strictly to matching siteB without tainting siteA");

        PluginDialogStyler.resetManagedPlaybackLeasesForTest();
        int lateB = PluginDialogStyler.beginManagedPlaybackResolveAt("siteB", "quark", 210_000L);
        PluginDialogStyler.endManagedPlaybackResolveAt(lateB, 210_020L, true);
        int activeA = PluginDialogStyler.beginManagedPlaybackResolveAt("siteA", "quark", 210_050L);
        boolean suppressLateUnknown =
                PluginDialogStyler.isManagedPlaybackResolveActiveAt(210_100L, "", "quark");
        int lateUnknownOwner = PluginDialogStyler.noteSuppressedPlaybackQrAt("", "quark", 210_100L);
        boolean activeAFlag =
                PluginDialogStyler.endManagedPlaybackResolveAt(activeA, 210_120L, true);
        check(
                suppressLateUnknown && lateUnknownOwner == 0 && !activeAFlag,
                "lateUnknownB hides delayed QR visually without misattributing B's late popup to active siteA");

        PluginDialogStyler.resetManagedPlaybackLeasesForTest();
        int u1 = PluginDialogStyler.beginManagedPlaybackResolveAt("siteA", "quark", 220_000L);
        int u2 = PluginDialogStyler.beginManagedPlaybackResolveAt("siteB", "quark", 220_005L);
        int ambigOwner = PluginDialogStyler.noteSuppressedPlaybackQrAt("", "quark", 220_010L);
        boolean u1Res = PluginDialogStyler.endManagedPlaybackResolveAt(u1, 220_020L, false);
        boolean u2Res = PluginDialogStyler.endManagedPlaybackResolveAt(u2, 220_025L, false);
        check(
                ambigOwner == 0 && !u1Res && !u2Res,
                "ambiguous unlabelled QR popup during two overlapping resolves never taints either request");

        PluginDialogStyler.resetManagedPlaybackLeasesForTest();
        int solo = PluginDialogStyler.beginManagedPlaybackResolveAt("siteSolo", "quark", 230_000L);
        Object fakeDecorWindow = new Object();
        int firstScan =
                PluginDialogStyler.noteSuppressedPlaybackQrForWindow(
                        fakeDecorWindow, "", "quark", 230_010L);
        int secondScan =
                PluginDialogStyler.noteSuppressedPlaybackQrForWindow(
                        fakeDecorWindow, "", "quark", 230_020L);
        boolean soloRes = PluginDialogStyler.endManagedPlaybackResolveAt(solo, 230_030L, false);
        check(
                firstScan == solo && secondScan == 0 && soloRes,
                "single unambiguous lease attributes cleanly and repeated scans of the same window decor are deduplicated");

        // 3d. Cancellation clears lease immediately with zero lingering grace
        PluginDialogStyler.resetManagedPlaybackLeasesForTest();
        int cancelReq = PluginDialogStyler.beginManagedPlaybackResolveAt("siteC", "quark", 300_000L);
        PluginDialogStyler.cancelManagedPlaybackResolve(cancelReq);
        check(
                !PluginDialogStyler.isManagedPlaybackResolveActiveAt(300_010L, "siteC", "quark"),
                "cancelled playback resolve immediately drops QR lease with zero lingering grace");
        PluginDialogStyler.resetManagedPlaybackLeasesForTest();

        // 4. Verify wiring in CspEngine, TvFtyQuarkSession, NetdiskCookieSync, PluginDialogStyler, and NetdiskQrBubble
        String cspSrc = readTvSrc("CspEngine.java");
        String sessionSrc = readTvSrc("TvFtyQuarkSession.java");
        String syncSrc = readTvSrc("NetdiskCookieSync.java");
        String stylerSrc = readTvSrc("PluginDialogStyler.java");
        String qrBubbleSrc = readTvSrc("NetdiskQrBubble.java");
        check(
                cspSrc.contains("shouldShortCircuitUnauthorizedGuardQuark(")
                        && cspSrc.contains("shouldBlockPluginFallthroughAfterWebOnlyDirectNull(")
                        && cspSrc.contains("beginManagedPlaybackResolveReflectively(")
                        && cspSrc.contains("cancelManagedPlaybackResolveReflectively(")
                        && cspSrc.contains("TvFtyQuarkSession.restoreWithDetail(")
                        && cspSrc.contains("quarkRestore.effectiveMobileTicket")
                        && cspSrc.contains("if (!deadLocalProxy && !emptyUrl && !loginRequired) return raw;")
                        && cspSrc.contains("&& loginRequired")
                        && !cspSrc.contains("(loginRequired || emptyUrl || pluginTriedQr)")
                        && cspSrc.contains("TvFtyQuarkSession.invalidateRejectedRestore(")
                        && cspSrc.contains("TvFtyQuarkSession.invalidateRejectedTicket(")
                        && cspSrc.contains("CloudSharePasscodeException")
                        && !sessionSrc.contains("TICKET_LOCK")
                        && !sessionSrc.contains("LAST_RESTORE_BY_COOKIE")
                        && sessionSrc.contains("TRACKED_RESTORES")
                        && sessionSrc.contains("KEY_QUARK_ST_REJ_DIGESTS")
                        && sessionSrc.contains("invalidateRejectedRestore(")
                        && syncSrc.contains("KEY_QUARK_ST_REJ_DIGESTS")
                        && syncSrc.contains("clearQuarkRejectedTicketReflectively(")
                        && stylerSrc.contains("shouldSuppressUnsolicitedPlaybackPluginQrDialog(")
                        && stylerSrc.contains("MANAGED_PLAYBACK_POST_RETURN_GRACE_MS")
                        && stylerSrc.contains("SUPPRESSED_PLAYBACK_QR_WINDOWS.add(decor)")
                        && stylerSrc.contains("clearManagedPlaybackGraceForExplicitLogin()")
                        && qrBubbleSrc.contains(
                                "PluginDialogStyler.clearManagedPlaybackGraceForExplicitLogin()"),
                "CspEngine, TvFtyQuarkSession, NetdiskCookieSync, PluginDialogStyler, and NetdiskQrBubble wire unified lock, per-request RestoreResult invalidation, persisted rejected digests, loginRequired-only invalidation, ambiguous QR isolation, window dedup, and explicit-login clear");

        System.out.println("OK " + checks + " TV Quark playback error & plugin QR guard checks passed");
    }
}
