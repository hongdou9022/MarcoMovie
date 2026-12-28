package com.cloud.movie;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JVM regression suite for Android Mobile Config Center interactions and third-party dialog
 * layout/styling:
 *
 * <ol>
 *   <li>{@link PluginDialogStyler} AOSP {@code AlertDialogLayout} padding fix, horizontal row
 *       dot/icon/chevron preservation, Day/Night text contrast, toggle widget isolation, and
 *       anchored {@code PopupWindow} preservation.
 *   <li>{@link ConfigActionDialog} TVBox/OK/FongMi JSON Action Dialog parsing ({@code edit}, {@code
 *       multiInput}, {@code menu}, {@code msg}, {@code webview}), {@code selectData}, submission
 *       payload assembly, and non-looping {@code isCardPromptSpec} guard.
 *   <li>{@link SourceController#isDedicatedConfigSite(Cms.Site)} recognition (including {@code 🍼 |
 *       设置 | 中心}), non-corrupting {@code shouldBypassDetailTransition}, {@code
 *       shell.reloadCategory}, {@code preferDetail}, engine {@code action()} / {@code
 *       supportsCustomAction()}, and {@code PlaybackController} empty-URL guard.
 * </ol>
 */
public final class MobileConfigCenterUiChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readUtf8(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        File repoRoot = args.length > 0 ? new File(args[0]) : new File(".");
        File srcRoot = new File(repoRoot, "android-mobile/src/main/java/com/cloud/movie");
        File eventRoot =
                new File(repoRoot, "android-mobile/src/main/java/com/fongmi/android/tv/event");

        // 1. PluginDialogStyler: AlertDialogLayout & resource ID validation
        check(
                PluginDialogStyler.isAlertDialogParentPanelName(
                                "com.android.internal.widget.AlertDialogLayout", "")
                        && PluginDialogStyler.isAlertDialogParentPanelName(
                                "android.widget.LinearLayout", "parentPanel")
                        && !PluginDialogStyler.isAlertDialogParentPanelName(
                                "android.widget.LinearLayout", "custom"),
                "PluginDialogStyler detects AOSP AlertDialogLayout / parentPanel for padding fix");

        check(
                !PluginDialogStyler.isValidFrameworkOrAppResourceId(-1)
                        && !PluginDialogStyler.isValidFrameworkOrAppResourceId(1001)
                        && PluginDialogStyler.isValidFrameworkOrAppResourceId(0x01020002)
                        && PluginDialogStyler.isValidFrameworkOrAppResourceId(0x7f080001),
                "PluginDialogStyler rejects synthetic plugin view IDs before getResourceEntryName");

        // 2. PluginDialogStyler: Never stretch dots, leading icon boxes, chevrons, or toggles
        check(
                PluginDialogStyler.shouldPreserveFixedRowChildWidth(
                                false, false, false, false, 10, 68)
                        && PluginDialogStyler.shouldPreserveFixedRowChildWidth(
                                true, false, false, false, 48, 68)
                        && PluginDialogStyler.shouldPreserveFixedRowChildWidth(
                                false, false, false, true, 44, 68)
                        && !PluginDialogStyler.shouldPreserveFixedRowChildWidth(
                                false, false, false, true, 240, 68)
                        && !PluginDialogStyler.shouldPreserveFixedRowChildWidth(
                                false, true, true, false, 44, 68),
                "PluginDialogStyler preserves plain dot Views, ImageViews, and fixed icon ViewGroups");

        check(
                PluginDialogStyler.shouldPreserveFixedViewGroupBox(44, 44, 72, false)
                        && !PluginDialogStyler.shouldPreserveFixedViewGroupBox(44, 44, 72, true)
                        && !PluginDialogStyler.shouldPreserveFixedViewGroupBox(280, 44, 72, false),
                "PluginDialogStyler preserves fixed icon containers while expanding framework panels");

        check(
                PluginDialogStyler.isChevronLabel(">")
                        && PluginDialogStyler.isChevronLabel("›")
                        && PluginDialogStyler.isChevronLabel("→")
                        && !PluginDialogStyler.isChevronLabel("未登录")
                        && PluginDialogStyler.isStatusListRowWithChevron(4, true, true, true, true)
                        && PluginDialogStyler.isStatusListRowWithChevron(3, false, true, true, true)
                        && !PluginDialogStyler.isStatusListRowWithChevron(
                                4, true, true, true, false),
                "PluginDialogStyler classifies 4-col status list rows with trailing chevron");

        check(
                PluginDialogStyler.isLabelWithTrailingHintRow(3, true, true, true, false)
                        && PluginDialogStyler.isLabelWithTrailingHintRow(
                                2, false, true, true, false)
                        && !PluginDialogStyler.isLabelWithTrailingHintRow(
                                3, true, true, true, true),
                "PluginDialogStyler classifies option label-hint rows cleanly");

        check(
                PluginDialogStyler.isPluginToggleClassName("android.widget.Switch")
                        && PluginDialogStyler.isPluginToggleClassName("android.widget.CheckBox")
                        && PluginDialogStyler.isPluginToggleClassName("android.widget.RadioButton")
                        && PluginDialogStyler.isPluginToggleClassName("android.widget.ToggleButton")
                        && !PluginDialogStyler.isPluginToggleClassName("android.widget.Button"),
                "PluginDialogStyler separates Switch/CheckBox/RadioButton from plain Buttons");

        check(
                PluginDialogStyler.preserveSourcePopup(
                                "android.widget.PopupWindow$PopupDecorView", 320, 420)
                        && !PluginDialogStyler.preserveSourcePopup(
                                "android.widget.PopupWindow$PopupDecorView", -1, -1)
                        && !PluginDialogStyler.preserveSourcePopup(
                                "com.android.internal.policy.DecorView", 320, 420),
                "PluginDialogStyler preserves anchored Spinner/dropdown PopupWindows");

        // 3. PluginDialogStyler: Day/Night adaptive text contrast
        int lightPrimary = 0xFF11141A;
        int lightSecondary = 0xFF5C6472;
        int lightTertiary = 0xFF8E96A5;
        int darkPrimary = 0xFFF3F5F9;
        int darkSecondary = 0xFF949BA8;
        int darkTertiary = 0xFF606775;

        check(
                PluginDialogStyler.resolveAdaptiveTextColor(
                                0xFFF3F5F9,
                                false,
                                false,
                                false,
                                lightPrimary,
                                lightSecondary,
                                lightTertiary)
                        == lightPrimary,
                "Day mode converts inherited MarcoAlertDialogTheme white text to dark primary ink");

        check(
                PluginDialogStyler.resolveAdaptiveTextColor(
                                0xFF222222,
                                false,
                                true,
                                false,
                                darkPrimary,
                                darkSecondary,
                                darkTertiary)
                        == darkPrimary,
                "Night mode converts hardcoded dark text to light primary ink");

        check(
                PluginDialogStyler.resolveAdaptiveTextColor(
                                0xFFF3F5F9,
                                false,
                                false,
                                true,
                                lightPrimary,
                                lightSecondary,
                                lightTertiary)
                        == lightTertiary,
                "Chevron '>' renders in visible tertiary ink instead of white-on-white");

        check(
                PluginDialogStyler.resolveAdaptiveTextColor(
                                        0xFF10B981,
                                        false,
                                        false,
                                        false,
                                        lightPrimary,
                                        lightSecondary,
                                        lightTertiary)
                                == 0xFF10B981
                        && PluginDialogStyler.resolveAdaptiveTextColor(
                                        0xFFFFFFFF,
                                        true,
                                        false,
                                        false,
                                        lightPrimary,
                                        lightSecondary,
                                        lightTertiary)
                                == 0xFFFFFFFF,
                "Adaptive contrast preserves vivid semantic colors and text on opaque colored badges");

        check(
                PluginDialogStyler.isExemptTagForTest("config-action-dialog")
                        && PluginDialogStyler.isExemptTagForTest("mobile-drawer")
                        && PluginDialogStyler.isExemptTagForTest("app-dialog"),
                "PluginDialogStyler exempts app-owned ConfigActionDialog and MobileBottomSheet");

        // 4. ConfigActionDialog pure-JVM JSON Action Dialog parsing & anti-loop guard
        String editJson =
                "{\"actionId\":\"quark_ck\",\"type\":\"edit\",\"title\":\"夸克Cookie\",\"tip\":\"粘贴Cookie\","
                        + "\"value\":\"init\",\"selectData\":\"线路A:=valA,线路B:=valB\",\"button\":1}";
        ConfigActionDialog.Spec editSpec = ConfigActionDialog.parseSpec(editJson);
        check(
                editSpec != null
                        && ConfigActionDialog.TYPE_EDIT.equals(editSpec.type)
                        && "quark_ck".equals(editSpec.actionId)
                        && editSpec.inputs.size() == 1
                        && "init".equals(editSpec.inputs.get(0).value)
                        && ConfigActionDialog.isCardPromptSpec(editJson),
                "ConfigActionDialog parses edit/input JSON action spec");

        List<ConfigActionDialog.SelectOption> quickOpts =
                ConfigActionDialog.parseSelectOptions(editSpec.selectData);
        check(
                quickOpts.size() == 2
                        && "线路A".equals(quickOpts.get(0).label)
                        && "valA".equals(quickOpts.get(0).value)
                        && "线路B".equals(quickOpts.get(1).label)
                        && "valB".equals(quickOpts.get(1).value),
                "ConfigActionDialog parses selectData Label:=Value options");

        Map<String, String> submitVals = new LinkedHashMap<>();
        submitVals.put("value", "__pus=abc");
        String submitted = ConfigActionDialog.buildSubmitPayload(editSpec, submitVals);
        check(
                submitted.contains("\"actionId\":\"quark_ck\"")
                        && submitted.contains("\"value\":\"__pus=abc\"")
                        && !ConfigActionDialog.isCardPromptSpec(submitted),
                "ConfigActionDialog builds submission payload that does NOT re-trigger prompt loop");

        String multiJson =
                "{\"actionId\":\"pan123\",\"type\":\"multiInput\",\"title\":\"123网盘登录\","
                        + "\"input\":[{\"id\":\"user\",\"name\":\"账号\",\"tip\":\"手机号\"},"
                        + "{\"id\":\"pass\",\"name\":\"密码\",\"tip\":\"密码\",\"inputType\":1}]}";
        ConfigActionDialog.Spec multiSpec = ConfigActionDialog.parseSpec(multiJson);
        check(
                multiSpec != null
                        && ConfigActionDialog.TYPE_MULTI_INPUT.equals(multiSpec.type)
                        && multiSpec.inputs.size() == 2
                        && "user".equals(multiSpec.inputs.get(0).id)
                        && multiSpec.inputs.get(1).inputType == 1,
                "ConfigActionDialog parses multiInput form schema");

        String menuJson =
                "{\"actionId\":\"mode\",\"type\":\"menu\",\"title\":\"模式切换\","
                        + "\"option\":[{\"name\":\"完整模式\",\"action\":\"mode_full\"},"
                        + "{\"name\":\"精简模式\",\"action\":\"mode_lite\"}]}";
        ConfigActionDialog.Spec menuSpec = ConfigActionDialog.parseSpec(menuJson);
        check(
                menuSpec != null
                        && ConfigActionDialog.TYPE_MENU.equals(menuSpec.type)
                        && menuSpec.options.size() == 2
                        && "mode_full".equals(menuSpec.options.get(0).action),
                "ConfigActionDialog parses menu option schema");

        String msgJson =
                "{\"actionId\":\"help_qr\",\"type\":\"help\",\"title\":\"配置检查\","
                        + "\"msg\":\"所有网盘正常\",\"imageUrl\":\"https://site.example/qr.png\"}";
        ConfigActionDialog.Spec msgSpec = ConfigActionDialog.parseSpec(msgJson);
        check(
                msgSpec != null
                        && ConfigActionDialog.TYPE_MSG.equals(msgSpec.type)
                        && "https://site.example/qr.png".equals(msgSpec.imageUrl),
                "ConfigActionDialog parses msg/help schema with imageUrl");

        String webJson =
                "{\"actionId\":\"open_web\",\"type\":\"webview\",\"title\":\"网页配置\","
                        + "\"url\":\"https://site.example/cfg\"}";
        ConfigActionDialog.Spec webSpec = ConfigActionDialog.parseSpec(webJson);
        check(
                webSpec != null
                        && ConfigActionDialog.TYPE_WEBVIEW.equals(webSpec.type)
                        && "https://site.example/cfg".equals(webSpec.url),
                "ConfigActionDialog parses webview URL schema");

        check(
                ConfigActionDialog.parseSpec("{\"list\":[{\"vod_id\":\"1\"}]}") == null
                        && ConfigActionDialog.parseSpec("{\"msg\":\"已刷新\"}") == null
                        && ConfigActionDialog.parseSpec("plain toast") == null,
                "ConfigActionDialog ignores standard CMS lists and plain toast JSON");

        // 5. SourceController.isDedicatedConfigSite recognition (including 🍼 | 设置 | 中心)
        Cms.Site bottleCenter = new Cms.Site();
        bottleCenter.key = "bottle_cfg";
        bottleCenter.name = "🍼 | 设置 | 中心";
        bottleCenter.api = "csp_Bottle";
        Cms.Site aiwexCenter = new Cms.Site();
        aiwexCenter.key = "aiwex";
        aiwexCenter.name = "玩偶配置";
        aiwexCenter.api = "csp_AiWex";
        Cms.Site normalMovie = new Cms.Site();
        normalMovie.key = "douban";
        normalMovie.name = "豆瓣热播 · 4K原画";
        normalMovie.api = "csp_Douban";
        check(
                SourceController.isDedicatedConfigSite(bottleCenter)
                        && SourceController.isDedicatedConfigSite(aiwexCenter)
                        && !SourceController.isDedicatedConfigSite(normalMovie),
                "SourceController recognizes 🍼 | 设置 | 中心 and csp_AiWex without false positives");

        // 6. End-to-end wiring checks across mobile click routing, refresh & engines
        String mainSrc = readUtf8(new File(srcRoot, "MainActivity.java"));
        String transSrc = readUtf8(new File(srcRoot, "MobilePosterTransition.java"));
        String homeSrc = readUtf8(new File(srcRoot, "MobileHomePage.java"));
        String scSrc = readUtf8(new File(srcRoot, "SourceController.java"));
        String cspSrc = readUtf8(new File(srcRoot, "CspEngine.java"));
        String jsSrc = readUtf8(new File(srcRoot, "JsEngine.java"));
        String drpySrc = readUtf8(new File(srcRoot, "DrpyEngine.java"));
        String catSrc = readUtf8(new File(srcRoot, "CatPawEngine.java"));
        String playSrc = readUtf8(new File(srcRoot, "PlaybackController.java"));
        String refreshSrc = readUtf8(new File(eventRoot, "RefreshEvent.java"));

        // Poster taps now dispatch through openListing for both playable and action cards.
        String listing =
                mainSrc.substring(
                        mainSrc.indexOf("void openListing("),
                        mainSrc.indexOf("void dropRedirect()"));
        check(
                transSrc.contains("a.openListing(site, video)")
                        && listing.contains("SourceController.isConfigOrNetdiskActionCard(s, v)")
                        && listing.indexOf("SourceController.sourceAction(this, s, v.id, true)")
                                >= 0
                        && listing.indexOf("SourceController.sourceAction(this, s, v.id, true)")
                                < listing.indexOf("open(new Screen(() -> detail(s, v))")
                        && homeSrc.contains("a.shouldBypassDetailTransition(site, v)")
                        && homeSrc.contains("shell.reloadCategory ="),
                "MobilePosterTransition & MobileHomePage bypass Detail cleanly and wire shell.reloadCategory");

        check(
                scSrc.contains("ConfigActionDialog.isCardPromptSpec(action)")
                        && scSrc.contains("ConfigActionDialog.tryShowFromPayload")
                        && scSrc.contains("boolean callDetailFirst")
                        && scSrc.contains("handleDetailActionFallback")
                        && cspSrc.contains("declaresCustomDetailContent")
                        && cspSrc.contains("onPluginUiRefresh")
                        && refreshSrc.contains("CspEngine.onPluginUiRefresh()"),
                "SourceController, CspEngine & RefreshEvent wire JSON action dialogs, preferDetail, and UI refresh");

        check(
                jsSrc.contains("public String action(String action)")
                        && jsSrc.contains("typeof __movieSpider.action === 'function'")
                        && drpySrc.contains("public boolean supportsCustomAction()")
                        && catSrc.contains("public boolean supportsCustomAction()")
                        && playSrc.contains("SourceController.isConfigOrNetdiskSite(s)"),
                "JsEngine, DrpyEngine, CatPawEngine & PlaybackController handle Config Center actions safely");

        System.out.println("ALL MOBILE CONFIG CENTER UI CHECKS PASSED (" + passed + " checks)");
    }
}
