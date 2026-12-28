package com.pilipala.marcomovie;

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
 * Pure-JVM acceptance checks for {@link TvOfficialNotice}: - Shows once on fresh install AND once
 * again after every versionCode upgrade - Never touches Prefs.KEYS (46 backup keys) - Verifies
 * exact official website, group, and donation URLs & required anti-scam / voluntary copy.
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

        // 1. Fresh install on versionCode 100 shows once
        check(
                TvOfficialNotice.Controller.shouldShowOnLaunch(store, 100),
                "fresh install (versionCode=100) shows post-update official notice");

        // 2. Marking seen suppresses subsequent launches on same versionCode 100
        TvOfficialNotice.Controller.markSeen(store, 100);
        check(
                !TvOfficialNotice.Controller.shouldShowOnLaunch(store, 100),
                "same versionCode=100 does not re-show after markSeen");

        // 3. Upgrading to versionCode 101 triggers notice once again!
        check(
                TvOfficialNotice.Controller.shouldShowOnLaunch(store, 101),
                "upgrading to versionCode=101 shows post-update official notice again");
        TvOfficialNotice.Controller.markSeen(store, 101);
        check(
                !TvOfficialNotice.Controller.shouldShowOnLaunch(store, 101),
                "second launch on versionCode=101 stays silent");

        // 4. Legacy v1 user (boolean true, versionCode 0) upgrading to 100 sees the new notice once
        MemoryStore legacyStore = new MemoryStore();
        legacyStore.putBoolean(TvOfficialNotice.KEY_FIRST_LAUNCH_NOTICE_SEEN_V1, true);
        check(
                TvOfficialNotice.Controller.shouldShowOnLaunch(legacyStore, 100),
                "legacy v1 user upgrading to versionCode=100 sees post-update notice once");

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
                "official download and scam warning are visible in the shared donation block");
        check(
                TvOfficialNotice.DONATE_SECTION_BODY.startsWith("从深夜逐帧排查大屏播放体验")
                        && TvOfficialNotice.DONATE_SECTION_BODY.contains("捐赠全凭自愿")
                        && TvOfficialNotice.NOTICE_DONATE_BODY.contains("感谢相遇"),
                "restore original full donation explanations on pages and post-update notice");
        String sourceRoot = "android-tv/src/main/java/com/pilipala/marcomovie/";
        String settings =
                java.nio.file.Files.readString(
                        java.nio.file.Path.of(sourceRoot + "SettingsScreen.java"));
        String update =
                java.nio.file.Files.readString(
                        java.nio.file.Path.of(sourceRoot + "UpdateScreen.java"));
        String notice =
                java.nio.file.Files.readString(
                        java.nio.file.Path.of(sourceRoot + "TvOfficialNotice.java"));
        check(
                settings.contains("() -> TvOfficialNotice.openDonatePage(a)")
                        && update.contains("() -> TvOfficialNotice.openDonatePage(a)"),
                "settings and update center both open the same independent sponsorship page");
        check(
                notice.contains("new MainActivity.Screen(() -> showDonatePage(a)), true")
                        && notice.contains("page.setTag(\"tv-donate-page\")")
                        && notice.contains("a::onBackPressed"),
                "sponsorship uses the normal screen back stack and its own content root");
        check(
                !settings.contains("buildInlineDonateCard")
                        && !update.contains("TvUpdateColumns")
                        && !settings.contains("TvUpdateColumns")
                        && !update.contains("buildInlineDonateCard"),
                "no nested inline sponsor panel on either update entry");
        check(
                notice.contains("\"tv-first-launch-donate-qr\"")
                        && notice.contains("\"tv-donate-page-body\", \"tv-donate-qr\""),
                "inline QRs remain in the first post-update notice and in the independent page");
        check(
                update.contains("titleRow.addView(sponsorEntry, sponsorSize)")
                        && !update.contains("updateColumn.addView(sponsorEntry")
                        && update.contains("sponsorEntry.setNextFocusDownId(primaryBtn.getId())")
                        && update.contains("primaryBtn.setNextFocusUpId(sponsorEntry.getId())"),
                "update sponsor action lives in the header and has a two-way remote focus link");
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
