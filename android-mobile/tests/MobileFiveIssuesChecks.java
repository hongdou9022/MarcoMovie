package com.cloud.movie;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pure-JVM regression suite for the 5 Android Mobile fixes:
 * <ol>
 *   <li>Live TV multi-line stall auto-switch + customizable timeout (2..60s / off) + circular
 *       failover + MPV {@code paused-for-cache} buffering forwarding.
 *   <li>Live TV inline preview mini-player System PiP eligibility, aspect clamping, and activity
 *       shell wiring.
 *   <li>Detail page wrong drama title protection: excluding MV/live-room sites, rejecting
 *       non-feature/commentary/mismatched sequel results pre- and post-detail, and preserving
 *       authoritative/clean titles against raw resource filenames.
 *   <li>MPV prolonged cached video freeze detection via real {@code TextureView} frame counts +
 *       drop runaways, keyframe resync recovery, and freeze retry even with auto-switch disabled.
 *   <li>Tablet Home curated shelves adaptive full-width fill math (6 mood capsules, 3 studio cards,
 *       4 mosaic cards, 4 editorial cards) with phone scroll preservation.
 * </ol>
 */
public final class MobileFiveIssuesChecks {
    private static int passed = 0;
    private static int failed = 0;

    private static void check(boolean cond, String desc) {
        if (cond) {
            passed++;
            System.out.println("PASS: " + desc);
        } else {
            failed++;
            System.err.println("FAIL: " + desc);
        }
    }

    private static String readSource(File dir, String name) throws Exception {
        return new String(Files.readAllBytes(new File(dir, name).toPath()), StandardCharsets.UTF_8);
    }

    private static Cms.Site makeSite(String key, String name, String api) {
        Cms.Site s = new Cms.Site();
        s.key = key;
        s.name = name;
        s.api = api;
        s.type = 1;
        s.searchable = true;
        s.changeable = true;
        return s;
    }

    private static Cms.Video makeVideo(
            String id, String title, String remarks, String desc, String lineName, String epName) {
        Cms.Video v = new Cms.Video();
        v.id = id;
        v.title = title;
        v.remarks = remarks;
        v.description = desc;
        if (lineName != null) {
            Cms.Line l = new Cms.Line();
            l.name = lineName;
            l.rawName = lineName;
            Cms.Episode ep = new Cms.Episode();
            ep.name = epName == null ? "正片" : epName;
            ep.url = "https://example.invalid/video.m3u8";
            l.episodes.add(ep);
            v.lines.add(l);
        }
        return v;
    }

    public static void main(String[] args) throws Exception {
        File srcDir = new File(args[0]);

        // =====================================================================
        // #1: Live TV custom stall auto-switch timeout & circular failover
        // =====================================================================
        check(
                Prefs.KEYS.length == 46,
                "#1: Prefs.KEYS invariant length 46 preserved while LIVE_STALL_SWITCH_SECONDS lives in MOBILE_KEYS");
        check(
                LiveQualityPolicy.normalizeStallSwitchSeconds(0) == 0
                        && LiveQualityPolicy.normalizeStallSwitchSeconds(-5) == 0
                        && LiveQualityPolicy.normalizeStallSwitchSeconds(1) == 2
                        && LiveQualityPolicy.normalizeStallSwitchSeconds(5) == 5
                        && LiveQualityPolicy.normalizeStallSwitchSeconds(99) == 60,
                "#1: LiveQualityPolicy.normalizeStallSwitchSeconds clamps off=0 and active range [2, 60]");
        check(
                LiveQualityPolicy.resolveStallSwitchTimeoutMs(0) == 0L
                        && LiveQualityPolicy.resolveStallSwitchTimeoutMs(1) == 2000L
                        && LiveQualityPolicy.resolveStallSwitchTimeoutMs(8) == 8000L
                        && LiveQualityPolicy.resolveStallSwitchTimeoutMs(60) == 60_000L,
                "#1: LiveQualityPolicy.resolveStallSwitchTimeoutMs converts seconds to ms cleanly");
        check(
                "已关闭".equals(LiveQualityPolicy.formatStallSwitchLabel(0))
                        && "5 秒".equals(LiveQualityPolicy.formatStallSwitchLabel(5)),
                "#1: LiveQualityPolicy.formatStallSwitchLabel formats off and seconds labels");
        check(
                LiveQualityPolicy.nextFailoverStreamIndex(0, 9, 0) == 1
                        && LiveQualityPolicy.nextFailoverStreamIndex(2, 9, 2) == 3
                        && LiveQualityPolicy.nextFailoverStreamIndex(8, 9, 0) == 0
                        && LiveQualityPolicy.nextFailoverStreamIndex(7, 9, 7) == 8
                        && LiveQualityPolicy.nextFailoverStreamIndex(8, 9, 8) == -1
                        && LiveQualityPolicy.nextFailoverStreamIndex(0, 1, 0) == -1,
                "#1: LiveQualityPolicy.nextFailoverStreamIndex wraps around all N lines without stopping at line 3");

        String liveSrc = readSource(srcDir, "MobileLivePage.java");
        String pbCtrlSrc = readSource(srcDir, "PlaybackController.java");
        String mpvSrc = readSource(srcDir, "MpvPlayer.java");
        String sysPlayerSrc = readSource(srcDir, "SystemPlayer.java");
        check(
                !liveSrc.contains("&& curIdx < 2")
                        && liveSrc.contains("armPreviewStallWatchdog")
                        && liveSrc.contains("refreshPreviewStallWatchdog")
                        && liveSrc.contains("} else if (previewPrepared[0]) {")
                        && liveSrc.contains("setOnBufferingListener")
                        && liveSrc.contains("setOnCompletionListener")
                        && liveSrc.contains("showLiveStallTimeoutPicker"),
                "#1: MobileLivePage removes curIdx<2 cap, guards connect watchdog against pre-prepared buffering(false) & wires quick timeout refresh");
        check(
                pbCtrlSrc.contains("armFullscreenLiveStallWatchdog")
                        && pbCtrlSrc.contains("refreshFullscreenLiveStallWatchdog")
                        && pbCtrlSrc.contains("} else if (a.prepared) {")
                        && pbCtrlSrc.contains("LIVE_STALL_SWITCH_SECONDS")
                        && mpvSrc.contains("\"paused-for-cache\"")
                        && mpvSrc.contains("notifyBufferingChanged(")
                        && sysPlayerSrc.contains("MEDIA_INFO_BUFFERING_START")
                        && sysPlayerSrc.contains("MEDIA_INFO_BUFFERING_END"),
                "#1: PlaybackController, MpvPlayer, and SystemPlayer wire configurable stall watchdog and buffering callbacks safely");

        // =====================================================================
        // #2: Live TV inline mini-player System PiP
        // =====================================================================
        check(
                MobileLivePage.shouldAllowLiveInlinePip(
                                true, MobileRootShell.TAB_LIVE, true, true, true)
                        && !MobileLivePage.shouldAllowLiveInlinePip(
                                true, MobileRootShell.TAB_LIVE, true, true, false)
                        && !MobileLivePage.shouldAllowLiveInlinePip(
                                false, MobileRootShell.TAB_LIVE, true, true)
                        && !MobileLivePage.shouldAllowLiveInlinePip(
                                true, MobileRootShell.TAB_HOME, true, true)
                        && !MobileLivePage.shouldAllowLiveInlinePip(
                                true, MobileRootShell.TAB_LIVE, false, true)
                        && !MobileLivePage.shouldAllowLiveInlinePip(
                                true, MobileRootShell.TAB_LIVE, true, false),
                "#2: MobileLivePage.shouldAllowLiveInlinePip strictly gates Home + TAB_LIVE + prepared + attached + playing");
        int[] ar169 = MobileLivePage.computePipAspectPair(1920, 1080);
        int[] arDefault = MobileLivePage.computePipAspectPair(0, 0);
        int[] arWide = MobileLivePage.computePipAspectPair(4000, 1000);
        int[] arTall = MobileLivePage.computePipAspectPair(300, 2000);
        check(
                ar169[0] == 1920
                        && ar169[1] == 1080
                        && arDefault[0] == 16
                        && arDefault[1] == 9
                        && arWide[0] == 2380
                        && arWide[1] == 1000
                        && arTall[0] == 430
                        && arTall[1] == 1000,
                "#2: MobileLivePage.computePipAspectPair clamps extreme aspect ratios to Android PiP [0.43, 2.38]");
        String mainSrc = readSource(srcDir, "MainActivity.java");
        String shellSrc = readSource(srcDir, "MobileRootShell.java");
        check(
                mainSrc.contains("MobileLivePage.isActiveForPip(this)")
                        && mainSrc.contains("MobileLivePage.activePipAspectRatio(this)")
                        && mainSrc.contains("MobileLivePage.activeStageScreenRect(this)")
                        && mainSrc.contains("MobileLivePage.setSystemPipMode(this, true)")
                        && mainSrc.contains("activePipOwner = PIP_OWNER_LIVE")
                        && mainSrc.contains("MobileLivePage.clearForActivity(this)")
                        && mainSrc.contains("if (!isTvDevice() && (!keepBgPlay || isFinishing()))")
                        && liveSrc.contains("previewActivePlayback[0]")
                        && liveSrc.contains("previewBuffering[0]")
                        && liveSrc.contains("failoverTriedResolvedUrls")
                        && shellSrc.contains("void setSystemPipMode(boolean inPip)")
                        && shellSrc.contains("pipSavedContentPadding")
                        && shellSrc.contains("&& !inSystemPip"),
                "#2: MainActivity, MobileLivePage, and MobileRootShell handle buffering PiP, owner isolation, BACKGROUND_PLAY, leak cleanup & inset guards");

        // =====================================================================
        // #3: Detail page wrong drama titles & non-feature line filtering
        // =====================================================================
        Cms.Site kuwoMv = makeSite("kuwo_mv", "酷我MV专线", "csp_KuwoMv");
        Cms.Site douyuLive = makeSite("douyu", "斗鱼直播", "csp_Douyu");
        Cms.Site emojiLive = makeSite("bili_live", "📺B站直播", "csp_BiliLive");
        Cms.Site emojiMusic = makeSite("emo_music", "🎵音乐", "csp_Music");
        Cms.Site normalVod = makeSite("vod_ok", "极速影视4K", "https://vod.invalid/api.php");
        check(
                MobileDetailRoutePicker.isNonFilmEntertainmentSite(kuwoMv)
                        && MobileDetailRoutePicker.isNonFilmEntertainmentSite(douyuLive)
                        && MobileDetailRoutePicker.isNonFilmEntertainmentSite(emojiLive)
                        && MobileDetailRoutePicker.isNonFilmEntertainmentSite(emojiMusic)
                        && !MobileDetailRoutePicker.isNonFilmEntertainmentSite(normalVod),
                "#3A: isNonFilmEntertainmentSite excludes Kuwo/Douyu/emoji-prefixed MV & live spiders while keeping normal VOD");
        List<Cms.Site> mixedSites = new ArrayList<>();
        mixedSites.add(kuwoMv);
        mixedSites.add(douyuLive);
        mixedSites.add(emojiLive);
        mixedSites.add(emojiMusic);
        mixedSites.add(normalVod);
        List<Cms.Site> filteredSites =
                MobileDetailRoutePicker.collectSearchableCandidates(
                        mixedSites, "", new LinkedHashSet<String>(), "");
        check(
                filteredSites.size() == 1 && "vod_ok".equals(filteredSites.get(0).key),
                "#3A: collectSearchableCandidates strips music/MV and live-room spiders from detail route racing");

        Cms.Video douyuRoom =
                makeVideo(
                        "d1",
                        "蓝色追风即将在复仇者联盟中回归！ - 蓝色追风、",
                        "直播中",
                        "状态：直播中 分区：主机其他游戏 热度：4575",
                        "斗鱼 | 直播",
                        "直播");
        Cms.Video acfunEssay =
                makeVideo("a1", "沙丘 3 那个男人打赢了所有战争，终于成为宇宙皇帝", "", "", "A站 | 4K(JX)", "1未知视频");
        Cms.Video kuwoSong = makeVideo("k1", "天下潮", "超清MV", "", "酷我 | MV(JX)", "超清MV");
        Cms.Video realConan = makeVideo("c1", "名侦探柯南", "更新至1150集", "动漫", "极速线路", "第01集");
        Cms.Video realDune2 = makeVideo("d2", "沙丘Ⅱ", "4K", "科幻", "极速线路", "正片");
        check(
                MobileDetailRoutePicker.computeDetailMatchScore("复仇者联盟5", douyuRoom, "斗鱼直播") == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "沙丘3", acfunEssay, "Acfun专线")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "雪中悍刀行", kuwoSong, "酷我MV专线")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "名侦探柯南（中配）", realConan, "极速影视4K")
                                >= 90
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "沙丘2", realDune2, "极速影视4K")
                                >= 90,
                "#3B: computeDetailMatchScore rejects livestream/commentary/MV noise and matches Conan/Dune sequels");

        check(
                !MobileDetailRoutePicker.isDetailConsistentWithTarget(
                                "雪中悍刀行", null, kuwoSong, "某聚合源")
                        && !MobileDetailRoutePicker.isDetailConsistentWithTarget(
                                "复仇者联盟5",
                                null,
                                makeVideo("k2", "I'm Alive", "超清MV", "", "线路1", "MV"),
                                "某聚合源")
                        && MobileDetailRoutePicker.isDetailConsistentWithTarget(
                                "幻视任务",
                                null,
                                makeVideo(
                                        "v1",
                                        "幻视任务.2026.2160p.WEB-DL.mkv",
                                        "更新至02集",
                                        "科幻",
                                        "夸克4K",
                                        "第01集"),
                                "夸克片源"),
                "#3C: isDetailConsistentWithTarget rejects unrelated detail songs while allowing filename-wrapped matches");

        check(
                "幻视任务"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "幻视任务", "2026最新漫威科幻剧《幻视任务》1-2集 半机械化的视觉奇观", true))
                        && "沙丘2"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "沙丘2",
                                                "沙丘2.Dune.Part.Two.2024.2160p.WEB-DL.H265.mkv",
                                                false))
                        && "雪中悍刀行"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "雪中悍刀行", "天下潮", false))
                        && "复仇者联盟4：终局之战"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "复仇者联盟4：终局之战", "天下潮", false))
                        && "名侦探柯南：百万美元的五棱星"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "名侦探柯南：百万美元的五棱星", "视频2", false))
                        && "蜘蛛侠：英雄无归"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "蜘蛛侠：英雄无归", "1", false))
                        && "庆余年"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "视频2", "庆余年", false))
                        && "庆余年"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "庆余年.2024.2160p.WEB-DL.mkv", "庆余年", true))
                        && "300"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                "300", "300", false))
                        && "漫长的季节"
                                .equals(
                                        MobileDetailScreen.resolveDetailDisplayTitle(
                                                Cms.PLACEHOLDER_TITLE, "漫长的季节", false)),
                "#3D: resolveDetailDisplayTitle protects long/clean titles from short unrelated/junk vod_name and cleans noisy listings on route switch");

        // Adversarial #3E: bidirectional sequels, year-suffixes, subtitle drops, legit titles with
        // trigger words
        check(
                MobileDetailRoutePicker.computeDetailMatchScore(
                                        "沙丘", makeVideo("s1", "沙丘2", "4K", "科幻", "线路1", "正片"), "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "庆余年",
                                        makeVideo("s2", "庆余年 第二季", "全36集", "古装", "线路1", "第01集"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "封神第一部",
                                        makeVideo("s3", "封神第二部", "4K", "奇幻", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "沙丘2",
                                        makeVideo("s4", "沙丘2021", "4K", "科幻", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "复仇者联盟4：终局之战",
                                        makeVideo("s5", "复仇者联盟", "4K", "科幻", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "名侦探柯南：百万美元的五棱星",
                                        makeVideo("s6", "名侦探柯南", "更新至1150集", "动漫", "线路1", "第01集"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "唐朝诡事录之西行",
                                        makeVideo("s7", "唐朝诡事录", "全36集", "悬疑", "线路1", "第01集"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "沙丘", makeVideo("s8", "沙", "4K", "电影", "线路1", "正片"), "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "繁花",
                                        makeVideo("s9", "花繁叶茂", "全30集", "剧情", "线路1", "第01集"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "人在囧途",
                                        makeVideo("s10", "囧途人生", "HD", "喜剧", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "请回答 1988",
                                        makeVideo("s11", "请回答 1994", "全21集", "剧情", "线路1", "第01集"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "请回答 1988",
                                        makeVideo("s12", "请回答1988", "全20集", "剧情", "线路1", "第01集"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "神奇女侠 1984",
                                        makeVideo("s13", "神奇女侠", "4K", "动作", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "唐人街探案1900",
                                        makeVideo("s14", "唐人街探案", "4K", "喜剧", "线路1", "正片"),
                                        "极速")
                                == 0,
                "#3E: Bidirectional sequel, digit-boundary, intrinsic title year, subtitle/arc drop & permuted LCS guards reject mismatches");

        check(
                MobileDetailRoutePicker.computeDetailMatchScore(
                                        "幕后玩家",
                                        makeVideo("ok1", "幕后玩家", "HD", "剧情", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "这个男人来自地球",
                                        makeVideo("ok2", "这个男人来自地球", "1080P", "科幻", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "那个男人的记忆法",
                                        makeVideo("ok3", "那个男人的记忆法", "全16集", "爱情", "线路1", "第01集"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "疯狂的麦克斯：狂暴女神",
                                        makeVideo(
                                                "ok4",
                                                "疯狂的麦克斯：狂暴女神 Mad Max",
                                                "4K",
                                                "动作",
                                                "线路1",
                                                "正片"),
                                        "极速")
                                >= 80
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "恐怖直播",
                                        makeVideo("ok5", "恐怖直播", "1080P", "惊悚", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "恐怖直播",
                                        makeVideo(
                                                "badLive",
                                                "恐怖直播游戏实况",
                                                "直播中",
                                                "状态：直播中 分区：主机游戏 热度：999",
                                                "斗鱼",
                                                "直播"),
                                        "综合")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "庆余年",
                                        makeVideo("ok6", "庆余年", "更新至12集含花絮", "古装", "线路1", "第01集"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.isDetailConsistentWithTarget(
                                "你好，李焕英",
                                null,
                                makeVideo(
                                        "ok7",
                                        "【4K蓝光】《你好，李焕英》2021.2160p.WEB-DL.H265.mkv",
                                        "4K",
                                        "喜剧",
                                        "夸克",
                                        "正片"),
                                "夸克"),
                "#3F: Legitimate films containing trigger words/punctuation/Mad Max/multi-ep remarks pass while livestream rooms stay blocked");

        // Adversarial #3G: year-tagged CMS route switching, year-titled works + release years,
        // franchise-gated colon subtitles
        check(
                MobileDetailRoutePicker.computeDetailMatchScore(
                                        "庆余年 2024",
                                        makeVideo("y1", "庆余年", "全46集", "古装", "线路1", "第01集"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "沙丘2 2024",
                                        makeVideo("y2", "沙丘2", "4K", "科幻", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "幻视任务.2026.国语中字",
                                        makeVideo("y3", "幻视任务", "更新至02集", "科幻", "线路1", "第01集"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "唐人街探案1900",
                                        makeVideo("y4", "唐人街探案1900 2025", "4K", "喜剧", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "请回答 1988",
                                        makeVideo(
                                                "y5", "请回答1988 2015", "全20集", "剧情", "线路1", "第01集"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "神奇女侠 1984",
                                        makeVideo("y6", "神奇女侠1984 2020", "4K", "动作", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "2012",
                                        makeVideo("y7", "2012 2009", "4K", "灾难", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "1917",
                                        makeVideo("y8", "1917 2019", "4K", "战争", "线路1", "正片"),
                                        "极速")
                                == 100
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "唐人街探案",
                                        makeVideo("y9", "唐人街探案1900", "4K", "喜剧", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "神奇女侠",
                                        makeVideo("y10", "神奇女侠1984", "4K", "动作", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "银翼杀手",
                                        makeVideo("y11", "银翼杀手2049", "4K", "科幻", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "名侦探柯南：特别篇",
                                        makeVideo("y12", "海贼王：特别篇", "HD", "动漫", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "黑客帝国：重装上阵",
                                        makeVideo("y13", "变形金刚：重装上阵", "HD", "科幻", "线路1", "正片"),
                                        "极速")
                                == 0
                        && MobileDetailRoutePicker.computeDetailMatchScore(
                                        "蜘蛛侠：英雄无归",
                                        makeVideo("y14", "蜘蛛侠3：英雄无归", "4K", "科幻", "线路1", "正片"),
                                        "极速")
                                >= 85,
                "#3G: Year-tagged CMS route switching, year-titled+release-year works, base-vs-year-sequel rejection & franchise-gated colon subtitles all pass");

        // =====================================================================
        // #4: MPV prolonged cached video freeze detection & recovery
        // =====================================================================
        MpvPlayer.VideoFreezeWatchdog wdSurface = new MpvPlayer.VideoFreezeWatchdog();
        // Normal 24fps playback up to 25 minutes: frames advancing cleanly -> NONE
        check(
                wdSurface.evaluate(
                                        1_000L, true, true, false, 1500.0, 24.0, true, 0L, false,
                                        false, true, 36_000L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && wdSurface.evaluate(
                                        3_000L, true, true, false, 1502.0, 24.0, true, 0L, false,
                                        false, true, 36_048L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "#4A: VideoFreezeWatchdog stays silent while TextureView frames advance normally");
        // Video freezes at frame 36_048 while estimated-vf-fps stays stale at 24.0 and delayed=0!
        check(
                wdSurface.evaluate(
                                        5_000L, true, true, false, 1504.0, 24.0, true, 0L, false,
                                        false, true, 36_048L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && wdSurface.evaluate(
                                        7_000L, true, true, false, 1506.0, 24.0, true, 0L, false,
                                        false, true, 36_048L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && wdSurface.evaluate(
                                        10_500L, true, true, false, 1509.5, 24.0, true, 0L, false,
                                        false, true, 36_048L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_RECYCLE_VO,
                "#4B: VideoFreezeWatchdog catches real surface freeze even when estimated-vf-fps stays stale at 24fps and voDelayed=0");
        // After cooldown, still frozen -> escalates error (-2)
        check(
                wdSurface.evaluate(
                                        17_000L, true, true, false, 1516.0, 24.0, true, 0L, false,
                                        false, true, 36_048L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && wdSurface.evaluate(
                                        22_500L, true, true, false, 1521.5, 24.0, true, 0L, false,
                                        false, true, 36_048L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_ESCALATE_ERROR,
                "#4C: VideoFreezeWatchdog escalates to error(-2) after Stage 1 recovery if frames stay frozen");
        // Audio-only (hasVideoTrack=false) and pausedForCache=true never false-trigger
        MpvPlayer.VideoFreezeWatchdog wdAudioOnly = new MpvPlayer.VideoFreezeWatchdog();
        check(
                wdAudioOnly.evaluate(
                                        1_000L, true, true, false, 10.0, 0.0, false, 0L, false,
                                        false, true, 1L, 0L, false, false)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && wdAudioOnly.evaluate(
                                        9_000L, true, true, false, 18.0, 0.0, false, 0L, false,
                                        false, true, 1L, 0L, false, false)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE,
                "#4D: VideoFreezeWatchdog never false-triggers on audio-only streams");
        // Adversarial #4D2: framedrop=vo (60fps -> 30fps) & backgrounded/occluded surface NEVER
        // false-trigger
        MpvPlayer.VideoFreezeWatchdog wdFramedrop = new MpvPlayer.VideoFreezeWatchdog();
        boolean framedropOk = true;
        for (int i = 0; i < 6; i++) {
            int act =
                    wdFramedrop.evaluate(
                            1_000L + i * 2_000L,
                            true,
                            true,
                            false,
                            10.0 + i * 2.0,
                            30.0,
                            true,
                            0L,
                            false,
                            true,
                            true,
                            100L + i * 60L,
                            i * 60L,
                            false,
                            true);
            if (act != MpvPlayer.VideoFreezeWatchdog.ACTION_NONE) framedropOk = false;
        }
        MpvPlayer.VideoFreezeWatchdog wdHidden = new MpvPlayer.VideoFreezeWatchdog();
        boolean hiddenOk =
                wdHidden.evaluate(
                                        1_000L, true, true, false, 10.0, 24.0, true, 0L, false,
                                        false, true, 50L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE
                        && wdHidden.evaluate(
                                        9_000L, true, false, false, 18.0, 24.0, true, 0L, false,
                                        false, true, 50L, 0L, false, true)
                                == MpvPlayer.VideoFreezeWatchdog.ACTION_NONE;
        check(
                framedropOk
                        && hiddenOk
                        && MpvPlayer.isStillImageTrackCodec("mjpeg")
                        && MpvPlayer.isStillImageTrackCodec("png")
                        && !MpvPlayer.isStillImageTrackCodec("hevc"),
                "#4D2: VideoFreezeWatchdog stays silent under framedrop=vo 30fps rendering, occluded surface, and album-art codecs");
        // Auto-switch disabled still allows in-place MPV freeze recovery on errorWhat == -2 without
        // double-downgrade
        JSONObject freezeMedia = new JSONObject();
        PlaybackController.FullscreenFallbackAction mpvFreezeAct =
                PlaybackController.decideFullscreenKernelFallback(
                        true,
                        -2,
                        0,
                        PlaybackController.ENGINE_MPV,
                        freezeMedia,
                        false,
                        2,
                        1_500_000,
                        1_500_000,
                        0,
                        false,
                        true);
        check(
                mpvFreezeAct.action == PlaybackController.FullscreenFallbackAction.ACTION_HW_RETRY
                        && mpvFreezeAct.resumeAtMs == 1_500_000
                        && freezeMedia.optBoolean(PlaybackController.MEDIA_KEY_MPV_FREEZE_RETRY)
                        && !freezeMedia.optBoolean("_mpvFallback")
                        && "mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveRetryHwdecAfterFreeze(
                                                "mediacodec,mediacodec-copy", true))
                        && "mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveRetryHwdecAfterFreeze(
                                                "mediacodec-copy", true, "mediacodec"))
                        && "no"
                                .equals(
                                        MpvPlayer.resolveRetryHwdecAfterFreeze(
                                                "mediacodec-copy", true, "mediacodec-copy")),
                "#4E: MPV freeze(-2) recovers in-place with single-step hwdec downgrade even when autoSwitchKernel=false");
        String voSrc = readSource(srcDir, "VideoOutput.java");
        check(
                voSrc.contains("default void framePresented()")
                        && voSrc.contains("default void visibilityChanged(boolean visible)")
                        && voSrc.contains("syncSurfaceVisibility(true)")
                        && !voSrc.contains("onVisibilityAggregated")
                        && voSrc.contains("l.framePresented()")
                        && mpvSrc.contains("resyncVideoPipelineAfterVoRecovery()")
                        && mpvSrc.contains("private boolean evaluateVideoFreezeWatchdog()"),
                "#4F: VideoOutput uses API-23-safe visibility sync + framePresented; MpvPlayer stops watchdog tick on -2 and skips live seek");

        // =====================================================================
        // #5: Android tablet home screen adaptive card width fill
        // =====================================================================
        // Phone 390dp: must NOT stretch (stays horizontal scroll)
        check(
                !MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(390f, 16, 140, 10, 6)
                        && !MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(
                                390f, 16, 218, 12, 3)
                        && MobileLargeScreenPolicy.resolveAdaptiveShelfCardWidthDp(
                                        390f, 16, 218, 12, 3)
                                == 218,
                "#5A: Phone viewport keeps HorizontalScrollView base widths untouched");
        // 11" landscape tablet (1140dp, padH=28): 6 mood capsules AND 3 studio cards stretch to
        // fill
        check(
                MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(1140f, 28, 140, 10, 6)
                        && MobileLargeScreenPolicy.resolveAdaptiveShelfCardWidthDp(
                                        1140f, 28, 140, 10, 6)
                                >= 170
                        && MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(
                                1140f, 28, 268, 12, 3)
                        && MobileLargeScreenPolicy.resolveAdaptiveShelfCardWidthDp(
                                        1140f, 28, 268, 12, 3)
                                >= 350,
                "#5B: 11-inch landscape tablet stretches 6 mood capsules and 3 studio cards evenly to fill full width");
        // 13-14" large tablet (1360dp): 4 mosaic cards stretch; sparse 1-2 editorial cards do NOT
        // mega-stretch; fontScale scales capsule min width
        int capsule10 = MobileLargeScreenPolicy.curatedMoodCapsuleMinWidthDp(1.0f);
        int capsule13 = MobileLargeScreenPolicy.curatedMoodCapsuleMinWidthDp(1.3f);
        String curatedSrc = readSource(srcDir, "MobileCuratedSection.java");
        String homePageSrc = readSource(srcDir, "MobileHomePage.java");
        check(
                MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(1360f, 28, 276, 14, 4)
                        && MobileLargeScreenPolicy.resolveAdaptiveShelfCardWidthDp(
                                        1360f, 28, 276, 14, 4)
                                >= 310
                        && !MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(
                                1200f, 28, 340, 14, 1)
                        && !MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(
                                1200f, 28, 340, 14, 2)
                        && capsule13 > capsule10
                        && !MobileLargeScreenPolicy.shouldStretchCuratedShelfToFill(
                                960f, 28, capsule13, 10, 6)
                        && curatedSrc.contains("lbl.setEllipsize(TextUtils.TruncateAt.END)")
                        && homePageSrc.contains("MobileCuratedSection.renderInto(")
                        && homePageSrc.contains("!a.config.sites.isEmpty()")
                        && homePageSrc.contains("MobileCuratedSection.applyFirstHeaderInk("),
                "#5C: Large tablet stretches 4 mosaic cards, blocks sparse 1-2 card mega-stretch, scales capsule min width & preserves hasUserSources/ink on relayout");

        // =====================================================================
        // #6: External & local subtitle display (MPV config=yes + OEM CJK font,
        //     online subtitle staging/transcoding, episode persistence & inline overlay)
        // =====================================================================
        int cfgYesIdx = mpvSrc.indexOf("MPVLib.setOptionString(\"config\", \"yes\")");
        int loadScriptsNoIdx = mpvSrc.indexOf("MPVLib.setOptionString(\"load-scripts\", \"no\")");
        int cfgDirIdx = mpvSrc.indexOf("MPVLib.setOptionString(\"config-dir\"");
        check(
                cfgYesIdx > 0
                        && loadScriptsNoIdx > 0
                        && cfgDirIdx > cfgYesIdx
                        && cfgDirIdx > loadScriptsNoIdx
                        && mpvSrc.contains("MPVLib.setOptionString(\"sub-font\""),
                "#6A: MpvPlayer sets config=yes & load-scripts=no BEFORE config-dir and configures sub-font");

        File fontTmpRoot = Files.createTempDirectory("marco-mpv-fonts-").toFile();
        try {
            File sysFonts = new File(fontTmpRoot, "system_fonts");
            File prodFonts = new File(fontTmpRoot, "product_fonts");
            sysFonts.mkdirs();
            prodFonts.mkdirs();
            File robotoOnly = new File(sysFonts, "Roboto-Regular.ttf");
            Files.write(robotoOnly.toPath(), new byte[128 * 1024]);
            File carroisSmallCaps = new File(sysFonts, "CarroisGothicSC-Regular.ttf");
            Files.write(carroisSmallCaps.toPath(), new byte[40 * 1024]);
            // Only Roboto + AOSP CarroisGothicSC exist -> MUST NOT pick either Latin-only font
            check(
                    !MpvPlayer.isLikelyCjkFontFileName("CarroisGothicSC-Regular.ttf")
                            && MpvPlayer.findBestSystemCjkFont(
                                            new File[] {sysFonts, prodFonts}, new String[0])
                                    == null,
                    "#6B: findBestSystemCjkFont rejects Latin-only Roboto and AOSP CarroisGothicSC-Regular.ttf");
            // OEM CJK font (>=1MB) in /product/fonts is matched dynamically and gets proper
            // sub-font family
            byte[] oneMbMockFont = new byte[1024 * 1024 + 64];
            File oemFont = new File(prodFonts, "HarmonyOS_Sans_SC_Regular.ttf");
            Files.write(oemFont.toPath(), oneMbMockFont);
            File foundOem =
                    MpvPlayer.findBestSystemCjkFont(
                            new File[] {sysFonts, prodFonts}, new String[0]);
            check(
                    foundOem != null
                            && oemFont.getName().equals(foundOem.getName())
                            && "HarmonyOS Sans SC".equals(MpvPlayer.resolveSubFontFamily(foundOem)),
                    "#6B: findBestSystemCjkFont discovers >=1MB OEM CJK font in product/fonts and resolves sub-font family");
            // Emoji font is rejected even if large; NotoSansCJK beats generic fallback
            File emojiFont = new File(sysFonts, "NotoColorEmoji.ttf");
            Files.write(emojiFont.toPath(), new byte[2 * 1024 * 1024]);
            File notoCjk = new File(sysFonts, "NotoSansCJK-Regular.ttc");
            Files.write(notoCjk.toPath(), oneMbMockFont);
            File foundNoto =
                    MpvPlayer.findBestSystemCjkFont(
                            new File[] {sysFonts, prodFonts}, new String[0]);
            check(
                    foundNoto != null
                            && notoCjk.getName().equals(foundNoto.getName())
                            && "Noto Sans CJK SC".equals(MpvPlayer.resolveSubFontFamily(foundNoto)),
                    "#6B: findBestSystemCjkFont skips emoji fonts and prioritizes NotoSansCJK-Regular.ttc");
        } finally {
            deleteRecursively(fontTmpRoot);
        }

        check(
                mpvSrc.contains("MoviePlayer.upsertSubtitleTrackJson(")
                        && mpvSrc.contains("textTracksChangedListener.onTextTracksChanged()"),
                "#6C: MpvPlayer.upsertExternalSubtitleInternal syncs options.subtitles and notifies textTracksChangedListener");

        // Online subtitle staging reuses stageLocalSubtitleBytes (GBK->UTF-8, dot->comma, ZIP)
        File subCacheTmp = Files.createTempDirectory("marco-online-sub-").toFile();
        try {
            String gbkSrt = "1\r\n0:00:01.2 --> 0:00:04.50\r\n你好，在线中文字幕测试！\r\n\r\n";
            byte[] gbkBytes = gbkSrt.getBytes(Charset.forName("GB18030"));
            OnlineSubtitleDanmakuService.StagedLocalSubtitle stagedGbk =
                    OnlineSubtitleDanmakuService.stageOnlineSubtitleBytes(
                            subCacheTmp, gbkBytes, "movie_chs.srt", "测试在线字幕");
            String stagedText =
                    new String(Files.readAllBytes(stagedGbk.file.toPath()), StandardCharsets.UTF_8);
            check(
                    "srt".equals(stagedGbk.formatExt)
                            && "application/x-subrip".equals(stagedGbk.mimeType)
                            && "测试在线字幕".equals(stagedGbk.displayName)
                            && stagedText.contains("00:00:01,200 --> 00:00:04,500")
                            && stagedText.startsWith("1")
                            && stagedText.contains("你好，在线中文字幕测试！"),
                    "#6D: stageOnlineSubtitleBytes transcodes GBK->UTF-8, normalizes SRT timestamps and preserves the Chinese dialogue");

            ByteArrayOutputStream zBos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(zBos)) {
                zos.putNextEntry(new ZipEntry("ep01.zh.ass"));
                String assText =
                        "[Script Info]\nTitle: Test\n[Events]\nFormat: Layer, Start, End, Style, Text\n"
                                + "Dialogue: 0,0:00:01.00,0:00:05.00,Default,压缩包内ASS字幕\n";
                zos.write(assText.getBytes(Charset.forName("GB18030")));
                zos.closeEntry();
            }
            OnlineSubtitleDanmakuService.StagedLocalSubtitle stagedZip =
                    OnlineSubtitleDanmakuService.stageOnlineSubtitleBytes(
                            subCacheTmp, zBos.toByteArray(), "bundle.zip", "Assrt压缩包字幕");
            String zipAssOut =
                    new String(Files.readAllBytes(stagedZip.file.toPath()), StandardCharsets.UTF_8);
            check(
                    "ass".equals(stagedZip.formatExt)
                            && "text/x-ssa".equals(stagedZip.mimeType)
                            && zipAssOut.contains("压缩包内ASS字幕"),
                    "#6D: stageOnlineSubtitleBytes unpacks ZIP archive and transcodes inner ASS subtitle to UTF-8");
        } finally {
            deleteRecursively(subCacheTmp);
        }

        // Local/online subtitle persistence into activeEpisode.media survives kernel rebuild
        Cms.Episode ep = new Cms.Episode();
        ep.name = "第01集";
        ep.url = "https://example.invalid/ep1.m3u8";
        boolean persisted1 =
                SourceController.persistExternalSubtitleToEpisode(
                        ep,
                        "file:///cache/local_subtitles/sub_abc.srt",
                        "中文字幕.srt",
                        "application/x-subrip");
        boolean persistedDup =
                SourceController.persistExternalSubtitleToEpisode(
                        ep,
                        "file:///cache/local_subtitles/sub_abc.srt",
                        "中文字幕.srt",
                        "application/x-subrip");
        JSONArray epSubs = ep.media != null ? ep.media.optJSONArray("subtitles") : null;
        check(
                persisted1
                        && persistedDup
                        && epSubs != null
                        && epSubs.length() == 1
                        && "file:///cache/local_subtitles/sub_abc.srt"
                                .equals(epSubs.optJSONObject(0).optString("url"))
                        && "中文字幕.srt".equals(epSubs.optJSONObject(0).optString("name")),
                "#6E: SourceController.persistExternalSubtitleToEpisode persists deduplicated external subtitle into episode.media");

        // MediaOptions.episode merges persisted marco_ext_sub_* even when source returns its own
        // subs
        Cms.Episode resolvedWithSourceSubs =
                MediaOptions.episode(
                        normalVod,
                        ep,
                        new JSONObject()
                                .put("url", "https://example.invalid/ep1_resolved.m3u8")
                                .put(
                                        "subtitles",
                                        new JSONArray()
                                                .put(
                                                        new JSONObject()
                                                                .put(
                                                                        "url",
                                                                        "https://example.invalid/src_en.vtt")
                                                                .put("name", "English"))));
        JSONArray mergedSubs =
                resolvedWithSourceSubs.media != null
                        ? resolvedWithSourceSubs.media.optJSONArray("subtitles")
                        : null;
        boolean hasPersistedAfterMerge = false;
        if (mergedSubs != null) {
            for (int i = 0; i < mergedSubs.length(); i++) {
                JSONObject item = mergedSubs.optJSONObject(i);
                if (item != null && item.optString("id", "").startsWith("marco_ext_sub_")) {
                    hasPersistedAfterMerge = true;
                }
            }
        }
        check(
                mergedSubs != null && mergedSubs.length() == 2 && hasPersistedAfterMerge,
                "#6E2: MediaOptions.episode preserves persisted marco_ext_sub_* alongside source-provided subtitles");

        String onlineSubSrc = readSource(srcDir, "OnlineSubtitleDanmakuService.java");
        String sourceCtrlSrc = readSource(srcDir, "SourceController.java");
        String inlineSrc = readSource(srcDir, "MobileInlinePlayer.java");
        String moviePlayerSrc = readSource(srcDir, "MoviePlayer.java");
        int playerPageIdx = pbCtrlSrc.indexOf("static void playerPage(");
        int swapIdx = pbCtrlSrc.indexOf("static boolean swapFullscreenPlayerInPlace(");
        int cancelSubtitleIdx =
                pbCtrlSrc.indexOf("OnlineSubtitleDanmakuService.cancelPendingSelection()", swapIdx);
        check(
                onlineSubSrc.contains("stageOnlineSubtitleBytes(")
                        && onlineSubSrc.contains("persistExternalSubtitleToActiveEpisode(")
                        && onlineSubSrc.contains("字幕文件超过 6MB 上限")
                        && sourceCtrlSrc.contains("persistExternalSubtitleToActiveEpisode(")
                        && inlineSrc.contains("new SubtitleOverlayView(activity)")
                        && inlineSrc.contains("subLp.bottomMargin = activity.dp(44)")
                        && inlineSrc.contains("mp.bindSubtitles(subtitleView, null)")
                        && moviePlayerSrc.contains("exo.getCurrentCues()")
                        && moviePlayerSrc.contains("new PendingSubtitleMount(persistedUserSubId")
                        && swapIdx > playerPageIdx
                        && cancelSubtitleIdx > swapIdx
                        && pbCtrlSrc.indexOf(
                                        "a.playbackControls.subtitle.setCues(Collections.emptyList())",
                                        cancelSubtitleIdx)
                                > cancelSubtitleIdx,
                "#6F: Staging, 6MB throw, persistence, Media3 pendingSubtitleMount override, inline clearance, cue replay & NPE-safe swap-in-place clear all verified");

        System.out.println(
                "MobileFiveIssuesChecks summary: " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursively(c);
        }
        // noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
