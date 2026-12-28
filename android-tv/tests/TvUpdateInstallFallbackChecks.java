package com.pilipala.marcomovie;

import android.content.Intent;
import android.content.pm.PackageInstaller;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/**
 * Pure-JVM regression checks for Android TV in-app APK installation fallback chain:
 * - Prevents UpdateScreen from hitting MainActivity.startExternalActivitySafely's plugin toast
 * - Supports Android 6.0 (API 23) file:// PackageInstaller URI requirement
 * - Ignores stale onActivityResult callbacks from failed startActivityForResult attempts
 * - Verifies nonce-authenticated PackageInstaller.Session fallback and status classification
 */
public final class TvUpdateInstallFallbackChecks {
    private static int passed;

    private static void check(boolean condition, String name) {
        if (!condition) {
            throw new AssertionError("FAILED: " + name);
        }
        passed++;
        System.out.println("PASS: " + name);
    }

    private static String readTvSrc(String fileName) throws Exception {
        return new String(
                Files.readAllBytes(
                        Paths.get("android-tv/src/main/java/com/pilipala/marcomovie/" + fileName)),
                StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        // 1. API 23 prefers file:// URI; API 24+ never emits file:// URI
        check(
                UpdateScreen.shouldPreferFileUriForInstall(23)
                        && !UpdateScreen.shouldPreferFileUriForInstall(24)
                        && !UpdateScreen.shouldPreferFileUriForInstall(28)
                        && !UpdateScreen.shouldPreferFileUriForInstall(29)
                        && !UpdateScreen.shouldPreferFileUriForInstall(34),
                "shouldPreferFileUriForInstall enables file:// only for API < 24");

        List<String> api23 = UpdateScreen.installCandidateDescriptors(23, true);
        check(
                api23.size() == 6
                        && ("file|" + Intent.ACTION_INSTALL_PACKAGE + "|mime").equals(api23.get(0))
                        && ("file|" + Intent.ACTION_VIEW + "|mime").equals(api23.get(1))
                        && ("file|" + Intent.ACTION_INSTALL_PACKAGE + "|nomime")
                                .equals(api23.get(2))
                        && ("content|" + Intent.ACTION_INSTALL_PACKAGE + "|mime")
                                .equals(api23.get(3))
                        && ("content|" + Intent.ACTION_VIEW + "|mime").equals(api23.get(4))
                        && ("content|" + Intent.ACTION_INSTALL_PACKAGE + "|nomime")
                                .equals(api23.get(5)),
                "API 23 prioritizes file:// intents before content:// fallbacks");

        List<String> api28 = UpdateScreen.installCandidateDescriptors(28, true);
        check(
                api28.size() == 3
                        && ("content|" + Intent.ACTION_INSTALL_PACKAGE + "|mime")
                                .equals(api28.get(0))
                        && ("content|" + Intent.ACTION_VIEW + "|mime").equals(api28.get(1))
                        && ("content|" + Intent.ACTION_INSTALL_PACKAGE + "|nomime")
                                .equals(api28.get(2)),
                "API 24-28 uses content:// only with ACTION_INSTALL_PACKAGE primary and nomime fallback");

        List<String> api33 = UpdateScreen.installCandidateDescriptors(33, true);
        check(
                api33.size() == 3
                        && ("content|" + Intent.ACTION_VIEW + "|mime").equals(api33.get(0))
                        && ("content|" + Intent.ACTION_INSTALL_PACKAGE + "|mime")
                                .equals(api33.get(1))
                        && ("content|" + Intent.ACTION_INSTALL_PACKAGE + "|nomime")
                                .equals(api33.get(2)),
                "API 29+ uses content:// only with ACTION_VIEW primary and nomime fallback");

        // 2. Stale onActivityResult filtering from failed startActivityForResult attempts
        check(
                UpdateScreen.isInstallRequestCode(UpdateScreen.INSTALL)
                        && UpdateScreen.isInstallRequestCode(UpdateScreen.INSTALL + 2)
                        && UpdateScreen.isInstallRequestCode(UpdateScreen.INSTALL_MAX)
                        && !UpdateScreen.isInstallRequestCode(UpdateScreen.INSTALL - 1)
                        && !UpdateScreen.isInstallRequestCode(UpdateScreen.INSTALL_MAX + 1),
                "isInstallRequestCode bounds candidate request code range");

        check(
                !UpdateScreen.shouldConsumeInstallResult(-1, UpdateScreen.INSTALL)
                        && !UpdateScreen.shouldConsumeInstallResult(
                                UpdateScreen.INSTALL + 1, UpdateScreen.INSTALL)
                        && UpdateScreen.shouldConsumeInstallResult(
                                UpdateScreen.INSTALL, UpdateScreen.INSTALL)
                        && UpdateScreen.shouldConsumeInstallResult(
                                UpdateScreen.INSTALL + 1, UpdateScreen.INSTALL + 1),
                "shouldConsumeInstallResult ignores stale results from failed attempts");

        // 3. PackageInstaller callback nonce authentication & status classification
        check(
                UpdateScreen.isValidPackageInstallerCallback("nonce-abc", 7, "nonce-abc", 7)
                        && !UpdateScreen.isValidPackageInstallerCallback("nonce-abc", 7, "wrong", 7)
                        && !UpdateScreen.isValidPackageInstallerCallback(
                                "nonce-abc", 7, "nonce-abc", 8)
                        && !UpdateScreen.isValidPackageInstallerCallback(null, 7, "nonce-abc", 7)
                        && !UpdateScreen.isValidPackageInstallerCallback(
                                "nonce-abc", -1, "nonce-abc", -1),
                "isValidPackageInstallerCallback enforces nonce and sessionId match");

        check(
                UpdateScreen.isPackageInstallerBlockedStatus(PackageInstaller.STATUS_FAILURE)
                        && UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_FAILURE_BLOCKED)
                        && UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_FAILURE_CONFLICT)
                        && UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE)
                        && UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_FAILURE_INVALID)
                        && !UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_SUCCESS)
                        && !UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_PENDING_USER_ACTION)
                        && !UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_FAILURE_ABORTED)
                        && !UpdateScreen.isPackageInstallerBlockedStatus(
                                PackageInstaller.STATUS_FAILURE_STORAGE),
                "isPackageInstallerBlockedStatus classifies terminal installer blocks accurately");

        // 4. MainActivity package-install intent classifier
        check(
                MainActivity.isPackageInstallIntent(Intent.ACTION_INSTALL_PACKAGE, null)
                        && MainActivity.isPackageInstallIntent(
                                Intent.ACTION_VIEW, "application/vnd.android.package-archive")
                        && MainActivity.isPackageInstallIntent(
                                Intent.ACTION_VIEW, " APPLICATION/VND.ANDROID.PACKAGE-ARCHIVE ")
                        && !MainActivity.isPackageInstallIntent(Intent.ACTION_VIEW, "text/html")
                        && !MainActivity.isPackageInstallIntent(Intent.ACTION_VIEW, null),
                "MainActivity.isPackageInstallIntent distinguishes APK installs from plugin intents");

        // 5. Source wiring invariants
        String updateSrc = readTvSrc("UpdateScreen.java");
        String mainSrc = readTvSrc("MainActivity.java");
        String sourceCtrlSrc = readTvSrc("SourceController.java");
        String mgrSrc = readTvSrc("UpdateManager.java");

        check(
                !updateSrc.contains("a.startActivity(")
                        && updateSrc.contains("a.startActivityDirect(")
                        && updateSrc.contains("stageReadableApkForLegacyInstall(")
                        && updateSrc.contains("launchPackageInstallerSession(")
                        && updateSrc.contains("onPackageInstallerCallback(")
                        && updateSrc.contains("PendingIntent.FLAG_MUTABLE"),
                "UpdateScreen bypasses plugin startActivity trap, stages API 23 file:// APK, and wires PackageInstaller session fallback");

        check(
                mainSrc.contains("void startActivityDirect(Intent intent)")
                        && mainSrc.contains("UpdateScreen.isPackageInstallCallbackIntent(intent)")
                        && mainSrc.contains("UpdateScreen.onPackageInstallerCallback(this, intent)")
                        && mainSrc.contains("isPackageInstallIntent(intent)"),
                "MainActivity provides startActivityDirect, routes PackageInstaller callback, and avoids plugin toast for APK intents");

        check(
                sourceCtrlSrc.contains("UpdateScreen.isInstallRequestCode(request)")
                        && sourceCtrlSrc.contains("UpdateScreen.result(a, request, result)")
                        && mgrSrc.contains("cleanupStagedInstallApks()"),
                "SourceController forwards install requestCode range and UpdateManager cleans up staged APKs");

        System.out.println("ALL PASS (" + passed + " TV update install fallback checks)");
    }
}
