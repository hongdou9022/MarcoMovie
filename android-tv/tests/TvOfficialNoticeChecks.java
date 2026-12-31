package com.cloud.movie.tv;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import javax.imageio.ImageIO;

/**
 * CloudTV no longer launches {@link TvOfficialNotice} or links to it from TV settings or updates.
 * Verify the active screens separately from the legacy helper and its isolated preference keys.
 */
public final class TvOfficialNoticeChecks {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError("FAIL: " + label);
        checks++;
        System.out.println("PASS " + label);
    }

    private static final class MemoryStore implements OnboardingScreen.Store {
        final Map<String, Integer> ints = new HashMap<>();
        final Map<String, Boolean> bools = new HashMap<>();

        @Override
        public int getInt(String key, int defaultValue) {
            Integer v = ints.get(key);
            return v == null ? defaultValue : v;
        }

        @Override
        public void putInt(String key, int value) {
            ints.put(key, value);
        }

        @Override
        public boolean getBoolean(String key, boolean defaultValue) {
            Boolean v = bools.get(key);
            return v == null ? defaultValue : v;
        }

        @Override
        public void putBoolean(String key, boolean value) {
            bools.put(key, value);
        }
    }

    private static String decode(BufferedImage im) throws Exception {
        int width = im.getWidth();
        int height = im.getHeight();
        return new QRCodeReader()
                .decode(
                        new BinaryBitmap(
                                new HybridBinarizer(
                                        new RGBLuminanceSource(
                                                width,
                                                height,
                                                im.getRGB(0, 0, width, height, null, 0, width)))),
                        Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE))
                .getText();
    }

    private static void checkDirectPaymentQr(String name) throws Exception {
        BufferedImage official = ImageIO.read(new File("docs/images/donate-" + name + ".jpg"));
        BufferedImage bundled =
                ImageIO.read(
                        new File(
                                "android-tv/src/main/res/drawable-nodpi/official_donate_"
                                        + name
                                        + ".png"));
        String expected = decode(official);
        check(
                expected.equals(decode(bundled)),
                name + " bundled QR matches the official payment QR");
        for (int side : new int[] {88, 112, 136, 152, 180, 216}) {
            BufferedImage shown = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = shown.createGraphics();
            graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(bundled, 0, 0, side, side, null);
            graphics.dispose();
            check(expected.equals(decode(shown)), name + " QR decodes unchanged at " + side + "px");
        }
    }

    public static void main(String[] args) throws Exception {
        MemoryStore store = new MemoryStore();

        // 1–6 exercise the legacy controller in isolation, without a real startup entry.
        check(
                TvOfficialNotice.Controller.shouldShowOnLaunch(store, 100),
                "legacy controller returns true for versionCode=100 without saved state");

        // 2. Marking seen suppresses subsequent launches on same versionCode 100
        TvOfficialNotice.Controller.markSeen(store, 100);
        check(
                !TvOfficialNotice.Controller.shouldShowOnLaunch(store, 100),
                "same versionCode=100 does not re-show after markSeen");

        // 3. Only the legacy controller considers a version increment eligible.
        check(
                TvOfficialNotice.Controller.shouldShowOnLaunch(store, 101),
                "legacy controller accepts a previously unseen versionCode=101");
        TvOfficialNotice.Controller.markSeen(store, 101);
        check(
                !TvOfficialNotice.Controller.shouldShowOnLaunch(store, 101),
                "second launch on versionCode=101 stays silent");

        // 4. Legacy v1 state has no version code.
        MemoryStore legacyStore = new MemoryStore();
        legacyStore.putBoolean(TvOfficialNotice.KEY_FIRST_LAUNCH_NOTICE_SEEN_V1, true);
        check(
                TvOfficialNotice.Controller.shouldShowOnLaunch(legacyStore, 100),
                "legacy controller handles the v1 boolean without a version code");

        // 5. Invalid/zero versionCode safely returns false
        check(
                !TvOfficialNotice.Controller.shouldShowOnLaunch(store, 0),
                "invalid versionCode=0 never loops notice");

        // 6. Official URLs & sincere anti-scam / sole-channel / voluntary-donation copy
        check(
                "https://marcotv.wlj9919.top".equals(TvOfficialNotice.OFFICIAL_SITE_URL)
                        && "https://marcotv.wlj9919.top/movie/#group"
                                .equals(TvOfficialNotice.OFFICIAL_GROUP_URL)
                        && "https://marcotv.wlj9919.top/movie/#donate"
                                .equals(TvOfficialNotice.OFFICIAL_DONATE_URL),
                "official site, community group, and donation anchor URLs match live site");
        check(
                TvOfficialNotice.SECURITY_REMINDER.contains("免费")
                        && TvOfficialNotice.SECURITY_REMINDER.contains("唯一")
                        && TvOfficialNotice.SECURITY_REMINDER.contains(
                                TvOfficialNotice.OFFICIAL_SITE_DISPLAY)
                        && TvOfficialNotice.SECURITY_REMINDER.contains("退款"),
                "anti-scam notice highlights free software, refund warning, and sole official"
                        + " channel");
        check(
                TvOfficialNotice.DONATE_SECTION_PROMISE.contains("完全自愿")
                        && TvOfficialNotice.DONATE_SECTION_PROMISE.contains("不影响任何功能"),
                "donation remains voluntary and does not gate features");
        check(
                TvOfficialNotice.DONATE_RECIPIENT_NOTICE.contains("xx阳")
                        && TvOfficialNotice.DONATE_RECIPIENT_NOTICE.contains("核对"),
                "donation prompts viewers to confirm the supplied recipient name");
        check(
                TvOfficialNotice.OFFICIAL_DOWNLOAD_NOTICE.contains("官方渠道下载")
                        && TvOfficialNotice.OFFICIAL_DOWNLOAD_NOTICE.contains("谨防上当受骗"),
                "legacy donation copy includes a scam warning");
        check(
                TvOfficialNotice.DONATE_SECTION_BODY.startsWith("从深夜逐帧排查大屏播放体验")
                        && TvOfficialNotice.DONATE_SECTION_BODY.contains("捐赠全凭自愿")
                        && TvOfficialNotice.NOTICE_DONATE_BODY.contains("感谢相遇"),
                "legacy donation strings retain the voluntary wording");
        String sourceRoot = "android-tv/src/main/java/com/cloud/movie/tv/";
        String settings =
                java.nio.file.Files.readString(
                        java.nio.file.Path.of(sourceRoot + "SettingsScreen.java"));
        String update =
                java.nio.file.Files.readString(
                        java.nio.file.Path.of(sourceRoot + "UpdateScreen.java"));
        String main =
                java.nio.file.Files.readString(
                        java.nio.file.Path.of(sourceRoot + "MainActivity.java"));
        // The TV category uses tvDataSyncRows, not the old non-TV backupRows implementation.
        String about =
                settings.substring(
                        settings.indexOf("private void tvDataSyncRows()"),
                        settings.indexOf("void decoders()"));
        String controls =
                settings.substring(
                        settings.indexOf("private void tvUpdateControls()"),
                        settings.indexOf("private void addCrashFeedbackLink()"));
        check(
                !main.contains("TvOfficialNotice.")
                        && main.contains("updates.consumeNotice(safe)")
                        && main.contains("!current.directWatch")
                        && main.contains("player == null")
                        && main.contains("!miniMode")
                        && main.contains("!inSystemPip")
                        && main.contains("updates.skip(release)")
                        && main.contains("setNegativeButton(\"稍后\", null)")
                        && main.contains("new UpdateScreen(this).show()")
                        && main.contains("RemoteNoticeManager.isAnyDialogShowing()")
                        && main.contains("RemoteNoticeManager.get(this).onActivityDestroyed(this)"),
                "TV startup retains remote notices and updates without the retired author popup");
        check(
                settings.contains("case TV_CAT_DATA_SYNC:")
                        && settings.contains("tvDataSyncRows();")
                        && about.contains("UpdateManager.installedVersion(a)")
                        && about.contains("tvUpdateControls();")
                        && !about.contains("backupRows();")
                        && !about.contains("TvOfficialNotice.")
                        && !controls.contains("TvOfficialNotice.")
                        && controls.contains("\"settings-update-action\"")
                        && controls.contains("new UpdateScreen(a).show()"),
                "TV About shows version and updates without contact or sponsorship rows");
        check(
                !settings.contains("buildInlineDonateCard")
                        && !update.contains("TvUpdateColumns")
                        && !settings.contains("TvUpdateColumns")
                        && !update.contains("buildInlineDonateCard"),
                "no nested inline sponsor panel on either update entry");
        check(
                !update.contains("TvOfficialNotice.")
                        && !settings.contains("TvOfficialNotice.openDonatePage(")
                        && !update.contains("sponsorEntry")
                        && update.contains("titleRow.addView(heading,"),
                "TV update header and settings have no donation action");
        check(
                update.contains("a.tvInitialFocus = primaryBtn;")
                        && update.contains("primaryBtn.setNextFocusDownId(viewAllNotesBtn.getId())")
                        && update.contains("viewAllNotesBtn.setNextFocusUpId(primaryBtn.getId())"),
                "TV update starts on the main action with two-way remote focus to release notes");
        checkDirectPaymentQr("wechat");
        checkDirectPaymentQr("alipay");

        // 7. Backup key isolation: neither notice key is inside SettingsScreen.KEYS
        for (String k : SettingsScreen.KEYS) {
            check(
                    !TvOfficialNotice.KEY_NOTICE_SEEN_VERSION_CODE.equals(k)
                            && !TvOfficialNotice.KEY_FIRST_LAUNCH_NOTICE_SEEN_V1.equals(k),
                    "notice pref key not mixed into SettingsScreen.KEYS: " + k);
        }

        System.out.println("ALL PASS (" + checks + " TvOfficialNotice checks)");
    }
}
