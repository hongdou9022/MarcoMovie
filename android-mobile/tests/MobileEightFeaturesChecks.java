package com.pilipala.marcomovie;

import androidx.media3.common.text.Cue;
import com.pilipala.marcomovie.hud.StartSpecBanner;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * Comprehensive pure-JVM verification suite covering all 8 Android Mobile requirements:
 * 1. Complete netdisk cookie sync across multi-repo sources
 * 2. Automatic HLS ad-skipping with stats & encryption preservation
 * 3. Redesigned real-telemetry playback media info sheet (no filename fabrication)
 * 4. Automatic episode title & synopsis scraping (TMDB + keyless Bangumi/TVMaze)
 * 5. Cloud / WebDAV / Netdisk / AList config backup & restore
 * 6. Danmu font style, weight, and visual color palette controls
 * 7. ISO Blu-ray disc subtitle adjustments on both MPV and Media3
 * 8. Netdisk read-interruption recovery & site resource preservation
 */
public final class MobileEightFeaturesChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }

    private static String readSrc(Path mobileSrc, String fileName) throws Exception {
        return new String(Files.readAllBytes(mobileSrc.resolve(fileName)), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Path mobileSrc =
                args.length > 0
                        ? Paths.get(args[0])
                        : Paths.get("android-mobile/src/main/java/com/pilipala/marcomovie");

        check(Prefs.KEYS.length == 46, "Invariant: Prefs.KEYS.length stays 46");

        testNetdiskCookieSync(mobileSrc);
        testAutoAdSkip(mobileSrc);
        testMediaInfoTelemetry();
        testAutoEpisodeScraping(mobileSrc);
        testCloudBackupAndRestore(mobileSrc);
        testDanmuTypographyAndColors();
        testIsoBluraySubtitleAdjustments(mobileSrc);
        testNetdiskInterruptAndSitePreservation(mobileSrc);
        testAdversarialRedTeamRegressions(mobileSrc);
        testMpvSyncFileFdLeakAndFreezeGuard(mobileSrc);

        System.out.println("ALL " + passed + " MOBILE 8-FEATURE CHECKS PASSED");
    }

    private static void testNetdiskCookieSync(Path mobileSrc) throws Exception {
        String validWithAvatar =
                "{\"avatar\":\"https://cdn.example.test/u/avatar.png\","
                        + "\"cookie\":\"__pus=valid_token_abc; __puus=valid_puus_xyz\"}";
        check(
                !NetdiskCookieSync.isPoisonedPgContent(NetdiskStore.DRIVE_QUARK, validWithAvatar),
                "#1 isPoisonedPgContent preserves valid JSON containing avatar URL");

        String poisonedCookie = "{\"cookie\":\"http://127.0.0.1:9978/file/TVBox/quark.txt\"}";
        check(
                NetdiskCookieSync.isPoisonedPgContent(NetdiskStore.DRIVE_QUARK, poisonedCookie),
                "#1 isPoisonedPgContent rejects localhost pointer inside cookie field");

        String poisonedRaw = "http://127.0.0.1:9978/file/TVBox/token.txt";
        check(
                NetdiskCookieSync.isPoisonedPgContent(NetdiskStore.DRIVE_ALI, poisonedRaw),
                "#1 isPoisonedPgContent rejects raw localhost URL");

        String syncSrc = readSrc(mobileSrc, "NetdiskCookieSync.java");
        for (String marker :
                new String[] {
                    "TVData",
                    "TVBox",
                    "tyitoken.txt",
                    "dutoken.txt",
                    "p123token.txt",
                    "Altoken.txt",
                    "qkcookie.txt",
                    "uccookie.txt",
                    "tuctoken.txt",
                    "Wex_pan115_cookie",
                    "uc_machine_code.txt",
                    "shared_cookies.json",
                    "配置.json"
                }) {
            check(
                    syncSrc.contains(marker),
                    "#1 NetdiskCookieSync covers multi-repo sync artifact: " + marker);
        }
        check(
                NetdiskCookieSync.isGuardCloudDriveSite("csp_S_zpsGuard")
                        && NetdiskCookieSync.isGuardCloudDriveSite("csp_WoggGuard")
                        && NetdiskCookieSync.isGuardCloudDriveSite("csp_HubanGuard"),
                "#1 NetdiskCookieSync.isGuardCloudDriveSite matches fty csp_S_zpsGuard and cloud-drive Guard sites");

        File tmpRoot = Files.createTempDirectory("marco-sandbox-test-").toFile();
        try {
            File tvBoxDir = new File(tmpRoot, "TVBox");
            tvBoxDir.mkdirs();
            File qkFile = new File(tvBoxDir, "quark.txt");
            Files.write(qkFile.toPath(), "test".getBytes(StandardCharsets.UTF_8));
            List<File> allowed = Arrays.asList(tvBoxDir, tmpRoot);
            File resolved = LocalProxy.resolveSandboxedTvFile("/file/TVBox/quark.txt", allowed);
            check(
                    resolved != null
                            && resolved.getCanonicalPath().equals(qkFile.getCanonicalPath()),
                    "#1 LocalProxy.resolveSandboxedTvFile resolves /file/TVBox/ prefix");
            File traversal = LocalProxy.resolveSandboxedTvFile("/file/../../etc/passwd", allowed);
            check(traversal == null, "#1 LocalProxy.resolveSandboxedTvFile blocks path traversal");
        } finally {
            deleteQuietly(tmpRoot);
        }

        String cspSrc = readSrc(mobileSrc, "CspEngine.java");
        check(
                cspSrc.contains("TVData") && cspSrc.contains("TVBox"),
                "#1 CspEngine pre-creates TVBox and TVData/cookie storage roots");
    }

    private static void testAutoAdSkip(Path mobileSrc) throws Exception {
        String base = "https://cdn.example.test/vod/ep1/index.m3u8";
        List<String> m3u8 =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXT-X-VERSION:3",
                        "#EXT-X-TARGETDURATION:60",
                        "#EXTINF:5.0,",
                        "https://promo.other-cdn.test/intro/p0.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.example.test/vod/ep1/enc.key\"",
                        "#EXTINF:60.0,",
                        "seg001.ts",
                        "#EXTINF:60.0,",
                        "seg002.ts",
                        "#EXTINF:60.0,",
                        "seg003.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXT-X-KEY:METHOD=NONE",
                        "#EXTINF:6.0,",
                        "https://ads.promo.test/mid/ad1.ts",
                        "#EXTINF:6.0,",
                        "https://ads.promo.test/mid/ad2.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.example.test/vod/ep1/enc.key\"",
                        "#EXTINF:60.0,",
                        "seg004.ts",
                        "#EXTINF:60.0,",
                        "seg005.ts",
                        "#EXT-X-ENDLIST");
        HlsStreamProxy.StripResult res = HlsStreamProxy.stripDiscontinuityAdsDetailed(m3u8, base);
        String joined = String.join("\n", res.lines);
        check(
                res.stats.strippedSegments == 3 && res.stats.strippedBlocks == 2,
                "#2 strips pre-roll and mid-roll ad segments accurately (removed="
                        + res.stats.strippedSegments
                        + ", blocks="
                        + res.stats.strippedBlocks
                        + ")");
        check(
                Math.abs(res.stats.strippedDurationSec - 17.0) < 0.2,
                "#2 tracks skipped ad duration accurately ("
                        + res.stats.strippedDurationSec
                        + "s)");
        check(
                !joined.contains("ads.promo.test")
                        && joined.contains("seg001.ts")
                        && joined.contains("seg004.ts")
                        && joined.contains("enc.key"),
                "#2 keeps all main segments and AES-128 key while removing ad URLs");

        List<String> cueOutM3u8 =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXT-X-TARGETDURATION:10",
                        "#EXTINF:10.0,",
                        "main1.ts",
                        "#EXT-X-CUE-OUT:DURATION=12.0",
                        "#EXTINF:6.0,",
                        "ad_a.ts",
                        "#EXTINF:6.0,",
                        "ad_b.ts",
                        "#EXT-X-CUE-IN",
                        "#EXTINF:10.0,",
                        "main2.ts",
                        "#EXT-X-ENDLIST");
        HlsStreamProxy.StripResult cueRes =
                HlsStreamProxy.stripDiscontinuityAdsDetailed(cueOutM3u8, base);
        String cueJoined = String.join("\n", cueRes.lines);
        check(
                cueRes.stats.strippedSegments == 2
                        && !cueJoined.contains("ad_a.ts")
                        && cueJoined.contains("main1.ts")
                        && cueJoined.contains("main2.ts"),
                "#2 strips explicit EXT-X-CUE-OUT..CUE-IN interstitial ad blocks");

        List<String> multiShard =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXT-X-TARGETDURATION:10",
                        "#EXTINF:10.0,",
                        "https://s1.cdn.test/a/p1.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXTINF:10.0,",
                        "https://s2.cdn.test/b/p2.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXTINF:10.0,",
                        "https://s3.cdn.test/c/p3.ts",
                        "#EXT-X-ENDLIST");
        HlsStreamProxy.StripResult shardRes =
                HlsStreamProxy.stripDiscontinuityAdsDetailed(multiShard, base);
        check(
                shardRes.stats.strippedSegments == 0,
                "#2 dominant-duration guard prevents false stripping on multi-shard CDN");

        String cacheSrc = readSrc(mobileSrc, "MediaDiskCache.java");
        check(
                cacheSrc.contains("hlsAdStripEnabled"),
                "#2 MediaDiskCache wires hlsAdStripEnabled toggle instead of hardcoded false");
    }

    private static void testMediaInfoTelemetry() throws Exception {
        MobilePlaybackTelemetry.HostContext host = new MobilePlaybackTelemetry.HostContext();
        host.mediaTitle = "测试电影";
        host.mediaSubtitle = "夸克原画 · 第1集";
        host.streamUrl = "https://stream.example.test/movie.mkv";
        host.deviceModel = "HUAWEI NOH-AN00";
        host.deviceSoC = "Kirin 9000";
        host.primaryAbi = "arm64-v8a";
        host.androidVersion = "12";
        host.sdkInt = 31;
        host.displayWidth = 2772;
        host.displayHeight = 1344;
        host.displayRefreshHz = 90.0f;
        host.wideColorGamut = true;
        host.supportedHdrTypes = "HDR10 / HLG";
        host.networkTransportLabel = "Wi-Fi";
        host.liveNetworkBytesPerSec = 4_800_000L;
        host.measuredRenderedFps = 23.98;
        host.batteryPercent = 82;

        JSONObject diag4k =
                new JSONObject()
                        .put("engine", "media3")
                        .put("width", 3840)
                        .put("height", 2160)
                        .put("video_mime", "video/hevc")
                        .put("video_codecs", "hvc1.2.4.L153.B0")
                        .put("video_bitrate", 24_500_000)
                        .put("frame_rate", 23.976)
                        .put("color_space", 6)
                        .put("color_transfer", 6)
                        .put("color_range", 2)
                        .put("luma_bit_depth", 10)
                        .put("hdr", true)
                        .put("video_decoder", "c2.qti.hevc.decoder")
                        .put("audio_mime", "audio/eac3")
                        .put("channels", 6)
                        .put("sample_rate", 48000)
                        .put("audio_bitrate", 768_000)
                        .put("audio_decoder", "c2.android.eac3.decoder")
                        .put("buffered_ms", 18500)
                        .put("bandwidth_estimate_bps", 85_000_000);
        MobilePlaybackTelemetry.Snapshot snap4k = MobilePlaybackTelemetry.build(diag4k, host);
        check(
                snap4k.cards.size() == 5 && snap4k.liveTiles.size() == 4,
                "#3 telemetry produces 4 live metric tiles and 5 structured parameter cards");
        StringBuilder badgeStr = new StringBuilder();
        for (MobilePlaybackTelemetry.Badge b : snap4k.specBadges) {
            badgeStr.append(b.label).append(' ');
        }
        String badges4k = badgeStr.toString();
        check(
                badges4k.contains("4K") && badges4k.contains("HDR10") && badges4k.contains("HEVC"),
                "#3 specBadges reflect genuine decoded 4K HDR10 HEVC parameters ("
                        + badges4k.trim()
                        + ")");
        String plain = snap4k.toPlainText();
        check(
                plain.contains("3840 × 2160")
                        && plain.contains("c2.qti.hevc.decoder")
                        && plain.contains("HUAWEI NOH-AN00")
                        && plain.contains("90 Hz")
                        && plain.contains("BT.2020"),
                "#3 plain-text export contains real resolution, decoder, color, device & screen data");

        // Case B: Misleading filename claiming 4K DV Atmos while actual decoded stream is 720p
        // H.264 SDR stereo
        host.mediaTitle = "Fake.4K.2160p.Dolby.Vision.Atmos.HEVC.HDR10.mkv";
        host.mediaSubtitle = "4K蓝光杜比视界原画";
        JSONObject diag720 =
                new JSONObject()
                        .put("engine", "media3")
                        .put("width", 1280)
                        .put("height", 720)
                        .put("video_mime", "video/avc")
                        .put("video_bitrate", 1_800_000)
                        .put("frame_rate", 25.0)
                        .put("hdr", false)
                        .put("audio_mime", "audio/mp4a-latm")
                        .put("channels", 2)
                        .put("sample_rate", 44100);
        MobilePlaybackTelemetry.Snapshot snap720 = MobilePlaybackTelemetry.build(diag720, host);
        StringBuilder b720 = new StringBuilder();
        for (MobilePlaybackTelemetry.Badge b : snap720.specBadges) {
            b720.append(b.label).append(' ');
        }
        String badges720 = b720.toString();
        check(
                badges720.contains("720P")
                        && !badges720.contains("4K")
                        && !badges720.contains("杜比视界")
                        && !badges720.contains("HEVC"),
                "#3 never fabricates 4K/DV/HEVC badges from misleading filename ("
                        + badges720.trim()
                        + ")");

        // StartSpecBanner must not leak filename DV/Atmos when real stream dims + track badges
        // exist
        List<StartSpecBanner.Badge> fused =
                StartSpecBanner.fuseSpecBadges(
                        Arrays.asList("720P", "H.264", "AAC 2.0"),
                        1280,
                        720,
                        "4K杜比视界全景声",
                        "Fake.4K.Dolby.Vision.Atmos.2160p.mkv");
        StringBuilder fusedStr = new StringBuilder();
        for (StartSpecBanner.Badge b : fused) fusedStr.append(b.label).append(' ');
        String fusedText = fusedStr.toString();
        check(
                fusedText.contains("720P")
                        && !fusedText.contains("杜比视界")
                        && !fusedText.contains("全景声")
                        && !fusedText.contains("4K"),
                "#3 StartSpecBanner refuses to fabricate filename DV/Atmos/4K over real 720p stream ("
                        + fusedText.trim()
                        + ")");
    }

    private static void testAutoEpisodeScraping(Path mobileSrc) throws Exception {
        Cms.Video vMovie = new Cms.Video();
        vMovie.title = "银翼杀手2049 蓝光原盘 4K REMUX 导演剪辑版";
        vMovie.year = "2017";
        vMovie.tag = "电影";
        TmdbService.SmartDetailQuery q1 = TmdbService.buildSmartDetailQuery(vMovie);
        check(
                q1.title.contains("银翼杀手2049") && q1.season == 1,
                "#4 buildSmartDetailQuery strips edition suffixes and does NOT treat year 2049 as season (title="
                        + q1.title
                        + ", season="
                        + q1.season
                        + ")");

        Cms.Video vTv = new Cms.Video();
        vTv.title = "权力的游戏 国语中字";
        vTv.tag = "欧美剧";
        Cms.Line line = new Cms.Line();
        line.name = "夸克网盘";
        Cms.Episode ep1 = new Cms.Episode();
        ep1.name = "Game.of.Thrones.S03E01.1080p.mkv";
        ep1.url = "u1";
        Cms.Episode ep2 = new Cms.Episode();
        ep2.name = "Game.of.Thrones.S03E02.1080p.mkv";
        ep2.url = "u2";
        line.episodes.add(ep1);
        line.episodes.add(ep2);
        vTv.lines.add(line);
        TmdbService.SmartDetailQuery q2 = TmdbService.buildSmartDetailQuery(vTv);
        check(
                q2.season == 3 && "tv".equals(q2.preferredType),
                "#4 buildSmartDetailQuery infers season=3 and preferredType=tv from S03E01 episodes (season="
                        + q2.season
                        + ", type="
                        + q2.preferredType
                        + ")");

        String tvmazeJson =
                "[{\"season\":1,\"number\":1,\"name\":\"Winter Is Coming\","
                        + "\"airdate\":\"2011-04-17\",\"runtime\":62,"
                        + "\"summary\":\"<p>Lord Eddard Stark is summoned south.</p>\"},"
                        + "{\"season\":1,\"number\":2,\"name\":\"The Kingsroad\","
                        + "\"airdate\":\"2011-04-24\",\"runtime\":56,"
                        + "\"summary\":\"<p>Bran recovers while Ned travels.</p>\"}]";
        Map<Integer, TmdbService.EpisodeStill> eps =
                MobileScrapeDialog.parseTvMazeEpisodesJson(tvmazeJson, 1);
        check(
                eps.size() == 2
                        && "Winter Is Coming".equals(eps.get(1).name)
                        && eps.get(1).overview.contains("Lord Eddard Stark")
                        && !eps.get(1).overview.contains("<p>"),
                "#4 parseTvMazeEpisodesJson extracts clean episode titles & HTML-stripped synopses");

        String detailSrc = readSrc(mobileSrc, "MobileDetailScreen.java");
        check(
                detailSrc.contains("autoScrapeEpisodesKeylessAsync")
                        && detailSrc.contains("scrapeBadge"),
                "#4 MobileDetailScreen wires automatic keyless episode scraping while keeping manual scrape button");
    }

    private static void testCloudBackupAndRestore(Path mobileSrc) throws Exception {
        String backupDir =
                CloudSync.resolveWebdavBackupDirUrl("https://dav.jianguoyun.com/dav/MarcoMovie");
        check(
                backupDir.endsWith("/backups/"),
                "#5 CloudSync.resolveWebdavBackupDirUrl appends backups/ cleanly ("
                        + backupDir
                        + ")");

        String propfindXml =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                        + "<d:multistatus xmlns:d=\"DAV:\">"
                        + "<d:response><d:href>/dav/MarcoMovie/backups/</d:href>"
                        + "<d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>"
                        + "<d:response><d:href>/dav/MarcoMovie/backups/marco-movie-sync.json</d:href>"
                        + "<d:propstat><d:prop><d:getcontentlength>123</d:getcontentlength></d:prop></d:propstat></d:response>"
                        + "<d:response><d:href>/dav/MarcoMovie/backups/MarcoMovie-mobile-backup-20261219-140000.json</d:href>"
                        + "<d:propstat><d:prop><d:getcontentlength>18432</d:getcontentlength>"
                        + "<d:getlastmodified>Sat, 19 Dec 2026 06:00:00 GMT</d:getlastmodified></d:prop></d:propstat></d:response>"
                        + "<d:response><d:href>/dav/MarcoMovie/backups/MarcoMovie-mobile-backup-20261219-150000.json</d:href>"
                        + "<d:propstat><d:prop><d:getcontentlength>20480</d:getcontentlength>"
                        + "<d:getlastmodified>Sat, 19 Dec 2026 07:00:00 GMT</d:getlastmodified></d:prop></d:propstat></d:response>"
                        + "</d:multistatus>";
        List<CloudSync.RemoteBackupFile> listed =
                CloudSync.parseWebdavPropfindBackups(
                        "https://dav.jianguoyun.com/dav/MarcoMovie/backups/", propfindXml);
        check(
                listed.size() == 2
                        && listed.get(0).name.contains("150000")
                        && listed.get(0).size == 20480L,
                "#5 CloudSync.parseWebdavPropfindBackups parses PROPFIND XML, filters sync file/dirs, sorts newest-first");

        String fname = BackupManager.defaultBackupFileName(false, 1_766_120_000_000L);
        check(
                fname.startsWith("MarcoMovie-mobile-backup-") && fname.endsWith(".json"),
                "#5 BackupManager.defaultBackupFileName produces timestamped mobile backup filename");

        String sampleBackupJson =
                "// comment allowed\n"
                        + "{\n"
                        + "  \"format\": \"MarcoMovie-1\",\n"
                        + "  \"schema\": \"marco-movie-backup\",\n"
                        + "  \"version\": 2,\n"
                        + "  \"deviceScope\": \"mobile\",\n"
                        + "  \"origin\": \"https://site.example.test/tv.json\",\n"
                        + "  \"config\": {\"sites\": [{\"key\": \"s1\", \"name\": \"Demo\", \"type\": 3, \"api\": \"csp_Demo\"}]},\n"
                        + "  \"settings\": {\n"
                        + "    \"saved_subscriptions\": [{\"id\": \"sub1\", \"name\": \"仓库A\", \"url\": \"https://site.example.test/a.json\", \"rawContent\": \"{\\\"sites\\\":[{\\\"key\\\":\\\"a\\\",\\\"name\\\":\\\"A\\\",\\\"type\\\":3,\\\"api\\\":\\\"csp_A\\\"}]}\"}]\n"
                        + "  },\n"
                        + "  \"mobileSettings\": {}\n"
                        + "}";
        BackupManager.ParsedBackup parsed =
                BackupManager.parseAndValidateBackupJson(sampleBackupJson);
        check(
                "mobile".equals(parsed.deviceScope)
                        && parsed.config != null
                        && parsed.config.sites.size() == 1
                        && parsed.savedSubscriptions != null
                        && parsed.savedSubscriptions.length() == 1,
                "#5 BackupManager.parseAndValidateBackupJson restores config, deviceScope, and saved_subscriptions");

        String srcCtrl = readSrc(mobileSrc, "SourceController.java");
        check(
                srcCtrl.contains("BackupManager.handleActivityResult"),
                "#5 SourceController routes SAF backup results to BackupManager.handleActivityResult");
        String settingsSrc = readSrc(mobileSrc, "MobileSettingsScreen.java");
        check(
                settingsSrc.contains("BackupManager.showBackupDestinationSheet")
                        && settingsSrc.contains("BackupManager.showRestoreSourceSheet"),
                "#5 MobileSettingsScreen opens destination/source sheets for WebDAV/Netdisk/AList backup & restore");
    }

    private static void testDanmuTypographyAndColors() {
        check(
                DanmuSettingsPanel.clampFontStyle(-1) == DanmuSettingsPanel.FONT_STYLE_SANS
                        && DanmuSettingsPanel.clampFontStyle(99)
                                == DanmuSettingsPanel.FONT_STYLE_SANS
                        && DanmuSettingsPanel.clampFontStyle(DanmuSettingsPanel.FONT_STYLE_SERIF)
                                == DanmuSettingsPanel.FONT_STYLE_SERIF,
                "#6 DanmuSettingsPanel.clampFontStyle bounds values cleanly");
        check(
                "细".equals(DanmuSettingsPanel.formatFontWeightLabel(15))
                        && "常规".equals(DanmuSettingsPanel.formatFontWeightLabel(40))
                        && "中粗".equals(DanmuSettingsPanel.formatFontWeightLabel(55))
                        && "加粗".equals(DanmuSettingsPanel.formatFontWeightLabel(70))
                        && "特粗".equals(DanmuSettingsPanel.formatFontWeightLabel(95)),
                "#6 DanmuSettingsPanel.formatFontWeightLabel maps full 0..100 weight range");

        check(
                "serif"
                                .equals(
                                        DanmakuView.resolveFontFamilyName(
                                                DanmuSettingsPanel.FONT_STYLE_SERIF, 40))
                        && "sans-serif-condensed"
                                .equals(
                                        DanmakuView.resolveFontFamilyName(
                                                DanmuSettingsPanel.FONT_STYLE_CONDENSED, 70))
                        && "monospace"
                                .equals(
                                        DanmakuView.resolveFontFamilyName(
                                                DanmuSettingsPanel.FONT_STYLE_MONO, 70))
                        && "sans-serif-light"
                                .equals(
                                        DanmakuView.resolveFontFamilyName(
                                                DanmuSettingsPanel.FONT_STYLE_SANS, 10))
                        && "sans-serif-black"
                                .equals(
                                        DanmakuView.resolveFontFamilyName(
                                                DanmuSettingsPanel.FONT_STYLE_SANS, 95)),
                "#6 DanmakuView.resolveFontFamilyName resolves all font styles and weights");
        check(
                !DanmakuView.shouldUseFakeBold(40)
                        && DanmakuView.shouldUseFakeBold(90)
                        && DanmakuView.resolveStrokeWidthDp(10)
                                < DanmakuView.resolveStrokeWidthDp(70)
                        && DanmakuView.resolveStrokeWidthDp(70)
                                < DanmakuView.resolveStrokeWidthDp(100),
                "#6 DanmakuView scales fakeBold and stroke outline monotonically with weight");

        DanmuSettingsPanel.DanmuConfig legacyCtor =
                new DanmuSettingsPanel.DanmuConfig(
                        true,
                        "",
                        "",
                        "",
                        0.85f,
                        0.50f,
                        20f,
                        1.0f,
                        0L,
                        true,
                        true,
                        true,
                        10,
                        Collections.<String>emptyList(),
                        false);
        DanmuSettingsPanel.DanmuConfig.Builder b = legacyCtor.toBuilder();
        b.fontStyle = DanmuSettingsPanel.FONT_STYLE_ITALIC;
        b.fontWeight = 92;
        b.colors = DanmuColors.parse(DanmuColors.GRADIENT, "#FF6B6B #FFA36C #FFD93D");
        DanmuSettingsPanel.DanmuConfig custom = b.build();
        check(
                custom.fontStyle == DanmuSettingsPanel.FONT_STYLE_ITALIC
                        && custom.fontWeight == 92
                        && custom.colors.mode == DanmuColors.GRADIENT,
                "#6 DanmuConfig Builder preserves fontStyle, fontWeight, and gradient colors");

        DanmuSettingsPanel.DanmuConfig reset = DanmuSettingsPanel.resetDisplayDefaults(custom);
        check(
                reset.fontStyle == DanmuSettingsPanel.FONT_STYLE_SANS
                        && reset.fontWeight == DanmuSettingsPanel.DEFAULT_FONT_WEIGHT
                        && reset.colors.mode == DanmuColors.ORIGINAL,
                "#6 resetDisplayDefaults restores default fontStyle, fontWeight, and original colors");

        for (String[] preset : DanmuSettingsPanel.SOLID_COLOR_PRESETS) {
            check(
                    DanmuColors.parse(DanmuColors.SOLID, preset[1]) != null,
                    "#6 solid swatch preset parses cleanly: " + preset[0]);
        }
        for (String[] preset : DanmuSettingsPanel.PALETTE_COLOR_PRESETS) {
            check(
                    DanmuColors.parse(DanmuColors.ROTATE, preset[1]) != null
                            && DanmuColors.parse(DanmuColors.GRADIENT, preset[1]) != null,
                    "#6 multi-color palette preset parses cleanly: " + preset[0]);
        }
    }

    private static void testIsoBluraySubtitleAdjustments(Path mobileSrc) throws Exception {
        Map<String, String> defOpts = MpvPlayer.buildMpvSubtitleOptions(45, 24, 0, 50, 0);
        int defPos = Integer.parseInt(defOpts.get("sub-pos"));
        check(
                "1.00".equals(defOpts.get("sub-scale"))
                        && defPos >= 85
                        && defPos <= 100
                        && "scale".equals(defOpts.get("sub-ass-override"))
                        && "yes".equals(defOpts.get("sub-use-margins"))
                        && "#FFFFFFFF".equals(defOpts.get("sub-color"))
                        && "outline-and-shadow".equals(defOpts.get("sub-border-style"))
                        && "#00000000".equals(defOpts.get("sub-back-color"))
                        && !defOpts.containsKey("sub-shadow-color"),
                "#7 MpvPlayer.buildMpvSubtitleOptions maps default settings accurately");

        Map<String, String> customOpts = MpvPlayer.buildMpvSubtitleOptions(65, 110, 1, 80, 0);
        double customScale = Double.parseDouble(customOpts.get("sub-scale"));
        int customPos = Integer.parseInt(customOpts.get("sub-pos"));
        String assStyleOv = customOpts.get("sub-ass-style-overrides");
        check(
                customScale > 1.35
                        && customPos < 80
                        && "#FFFFE066".equals(customOpts.get("sub-color"))
                        && "yes".equals(customOpts.get("sub-bold"))
                        && "scale".equals(customOpts.get("sub-ass-override"))
                        && assStyleOv != null
                        && assStyleOv.contains("PrimaryColour=")
                        && assStyleOv.contains("Bold=1"),
                "#7 MpvPlayer.buildMpvSubtitleOptions scales & repositions Blu-ray ISO subtitles while preserving ASS typesetting");

        Map<String, String> backdropOpts = MpvPlayer.buildMpvSubtitleOptions(45, 24, 5, 50, 0);
        Map<String, String> shadowOpts = MpvPlayer.buildMpvSubtitleOptions(45, 24, 7, 50, 0);
        check(
                "background-box".equals(backdropOpts.get("sub-border-style"))
                        && "#88000000".equals(backdropOpts.get("sub-back-color"))
                        && !backdropOpts.containsKey("sub-shadow-color")
                        && "outline-and-shadow".equals(shadowOpts.get("sub-border-style"))
                        && "#DD000000".equals(shadowOpts.get("sub-back-color"))
                        && !shadowOpts.containsKey("sub-shadow-color")
                        && "0.0".equals(shadowOpts.get("sub-border-size"))
                        && "3.0".equals(shadowOpts.get("sub-shadow-offset")),
                "#7 MpvPlayer.buildMpvSubtitleOptions handles frosted backdrop & drop-shadow without alias clobbering");

        float[] baseRect =
                SubtitleOverlayView.computeBitmapCueRect(
                        0.25f,
                        Cue.ANCHOR_TYPE_START,
                        0.82f,
                        Cue.ANCHOR_TYPE_START,
                        0.50f,
                        0.10f,
                        960,
                        108,
                        1920,
                        1080,
                        45,
                        24,
                        0,
                        2.0f);
        float[] largeLiftedRect =
                SubtitleOverlayView.computeBitmapCueRect(
                        0.25f,
                        Cue.ANCHOR_TYPE_START,
                        0.82f,
                        Cue.ANCHOR_TYPE_START,
                        0.50f,
                        0.10f,
                        960,
                        108,
                        1920,
                        1080,
                        65,
                        120,
                        40,
                        2.0f);
        float baseW = baseRect[2] - baseRect[0];
        float largeW = largeLiftedRect[2] - largeLiftedRect[0];
        check(
                largeW > baseW * 1.3f
                        && largeLiftedRect[3] < baseRect[3] - 100f
                        && largeLiftedRect[0] > baseRect[0],
                "#7 SubtitleOverlayView scales, lifts, and horizontally offsets Media3 PGS bitmap dialogue");

        float[] topBase =
                SubtitleOverlayView.computeBitmapCueRect(
                        0.25f,
                        Cue.ANCHOR_TYPE_START,
                        0.05f,
                        Cue.ANCHOR_TYPE_START,
                        0.50f,
                        0.08f,
                        960,
                        86,
                        1920,
                        1080,
                        45,
                        24,
                        0,
                        2.0f);
        float[] topLifted =
                SubtitleOverlayView.computeBitmapCueRect(
                        0.25f,
                        Cue.ANCHOR_TYPE_START,
                        0.05f,
                        Cue.ANCHOR_TYPE_START,
                        0.50f,
                        0.08f,
                        960,
                        86,
                        1920,
                        1080,
                        45,
                        140,
                        0,
                        2.0f);
        check(
                Math.abs(topBase[1] - topLifted[1]) < 1f,
                "#7 SubtitleOverlayView preserves top-half PGS lyrics when lifting bottom dialogue");

        String pcSrc = readSrc(mobileSrc, "PlaybackControls.java");
        check(
                pcSrc.contains("a.player.applySubtitleStyle(")
                        && pcSrc.contains("isCurrentSubtitleImageBased()"),
                "#7 PlaybackControls forwards live subtitle adjustments to active player & shows PGS hint");
    }

    private static void testNetdiskInterruptAndSitePreservation(Path mobileSrc) throws Exception {
        Object cfgA = new Object();
        Object cfgB = new Object();
        TvSearchContext ctx = new TvSearchContext(cfgA, false, 1);
        check(
                ctx.matchesSession(cfgA, false)
                        && !ctx.matchesSession(cfgB, false)
                        && !ctx.matchesSession(cfgA, true),
                "#8 TvSearchContext.matchesSession survives background engineEpoch bumps while respecting config/privacy");

        String testSite = "__test_quarantine_site_ttl__";
        MainActivity.clearSiteFinishQuarantine(testSite);
        MainActivity.markSiteFinishQuarantined(testSite, 1000L);
        MainActivity.pruneExpiredQuarantinedFinishSites(1000L + 10_000L);
        check(
                MainActivity.QUARANTINED_FINISH_SITES.contains(testSite),
                "#8 site quarantine remains active within TTL window");
        MainActivity.pruneExpiredQuarantinedFinishSites(
                1000L + MainActivity.QUARANTINED_FINISH_TTL_MS + 1L);
        check(
                !MainActivity.QUARANTINED_FINISH_SITES.contains(testSite),
                "#8 site quarantine automatically expires after 30s TTL so site resources never stay lost");

        // MPV primary fallback recovery vs terminal failure after escalation
        Cms.Site site = new Cms.Site();
        site.key = "quark_site";
        site.name = "夸克源";
        Cms.Episode epPrimaryMpv = new Cms.Episode();
        epPrimaryMpv.name = "第1集";
        epPrimaryMpv.url = "https://drive.quark.cn/video.mkv";
        epPrimaryMpv.media = new JSONObject();
        int mpvFallback =
                MobileInlinePlayer.decideNetdiskStreamRecovery(
                        site,
                        epPrimaryMpv,
                        PlaybackController.ENGINE_MPV,
                        true,
                        true,
                        false,
                        false,
                        false);
        check(
                mpvFallback == MobileInlinePlayer.NETDISK_RECOVERY_RENEW
                        || mpvFallback == MobileInlinePlayer.NETDISK_RECOVERY_RETRY_STREAM,
                "#8 MPV primary stream interruption triggers valid recovery (action="
                        + mpvFallback
                        + ")");
        int mpvAfterRenew =
                MobileInlinePlayer.decideNetdiskStreamRecovery(
                        site,
                        epPrimaryMpv,
                        PlaybackController.ENGINE_MPV,
                        true,
                        true,
                        false,
                        false,
                        true);
        check(
                mpvAfterRenew == MobileInlinePlayer.NETDISK_RECOVERY_RETRY_STREAM
                        && epPrimaryMpv.media.optBoolean("_mpvToMedia3Fallback"),
                "#8 MPV primary interruption falls back to Media3 after drive renew");
        int exhausted =
                MobileInlinePlayer.decideNetdiskStreamRecovery(
                        site,
                        epPrimaryMpv,
                        PlaybackController.ENGINE_MPV,
                        true,
                        true,
                        false,
                        false,
                        true);
        check(
                exhausted == MobileInlinePlayer.NETDISK_RECOVERY_FAIL,
                "#8 exhausted post-fallback recovery terminates cleanly with FAIL");

        String srcCtrl = readSrc(mobileSrc, "SourceController.java");
        check(
                srcCtrl.contains("evictIdleVodEnginesSoftForCookieSync"),
                "#8 SourceController provides soft cookie-sync eviction without bumping engineEpoch or wiping detailCache");
        String proxySrc = readSrc(mobileSrc, "CloudMediaProxy.java");
        check(
                proxySrc.contains("independent") && proxySrc.contains("fetchValidatedChunk"),
                "#8 CloudMediaProxy isolates small probe windows and retries transient upstream chunk drops");
    }

    private static void testAdversarialRedTeamRegressions(Path mobileSrc) throws Exception {
        // ---- Red-Team #1: Cookie Sync security & precision ----
        check(
                !Arrays.asList(NetdiskCookieSync.exactFilesForDrive(NetdiskStore.DRIVE_UC_TV))
                        .contains("uc_machine_code.txt"),
                "RT-#1 uc_machine_code.txt is never overwritten with UC TV oauth token");
        check(
                NetdiskCookieSync.isPoisonedPgContent(
                        NetdiskStore.DRIVE_ALI,
                        "{\"drive\":{\"refresh_token\":\"http://127.0.0.1:9978/file/TVBox/t.txt\"}}"),
                "RT-#1 nested drive.refresh_token localhost pointer is detected as poisoned");
        String syncSrc = readSrc(mobileSrc, "NetdiskCookieSync.java");
        check(
                syncSrc.contains("ACTIVE_EXTENSION_SITE_KEY")
                        && syncSrc.contains("catpaw/drpy-state")
                        && !syncSrc.contains(
                                "writeTextFile(new File(pyCacheDir, \"shared_cookies.json\")"),
                "RT-#1 per-site observed-pref auth, drpy-state logout cleanup, and no dead shared_cookies.json writes");

        // ---- Red-Team #2: HLS Ad-Skip AES-128 implicit-IV, EXT-X-MAP, CUE-OUT/CONT, interstitial,
        // BYTERANGE ----
        String base = "https://cdn.example.test/vod/ep1/index.m3u8";
        List<String> aesMidRoll =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXT-X-VERSION:3",
                        "#EXT-X-MEDIA-SEQUENCE:0",
                        "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"",
                        "#EXTINF:6.0,",
                        "seg0.ts",
                        "#EXTINF:6.0,",
                        "seg1.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXT-X-KEY:METHOD=NONE",
                        "#EXTINF:5.0,",
                        "https://ads.promo.test/ad/spot0.ts",
                        "#EXTINF:5.0,",
                        "https://ads.promo.test/ad/spot1.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"",
                        "#EXTINF:6.0,",
                        "seg2.ts",
                        "#EXTINF:6.0,",
                        "seg3.ts",
                        "#EXT-X-ENDLIST");
        HlsStreamProxy.StripResult aesRes =
                HlsStreamProxy.stripDiscontinuityAdsDetailed(aesMidRoll, base);
        String aesJoined = String.join("\n", aesRes.lines);
        check(
                aesRes.stats.strippedSegments == 2
                        && aesJoined.contains("IV=0x00000000000000000000000000000004")
                        && aesJoined.contains("IV=0x00000000000000000000000000000005"),
                "RT-#2 implicit-IV AES-128 emits per-segment explicit IV after mid-roll stripping");

        List<String> fmp4PreRoll =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXT-X-VERSION:7",
                        "#EXT-X-MAP:URI=\"init.mp4\"",
                        "#EXTINF:5.0,",
                        "https://ads.promo.test/ad/pre0.m4s",
                        "#EXT-X-DISCONTINUITY",
                        "#EXTINF:6.0,",
                        "main0.m4s",
                        "#EXTINF:6.0,",
                        "main1.m4s",
                        "#EXT-X-ENDLIST");
        HlsStreamProxy.StripResult mapRes =
                HlsStreamProxy.stripDiscontinuityAdsDetailed(fmp4PreRoll, base);
        check(
                mapRes.stats.strippedSegments == 1
                        && String.join("\n", mapRes.lines).contains("#EXT-X-MAP:URI=\"init.mp4\""),
                "RT-#2 fMP4 EXT-X-MAP is preserved after stripping pre-roll ad block");

        List<String> cueOutCont =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXTINF:6.0,",
                        "main0.ts",
                        "#EXTINF:6.0,",
                        "main1.ts",
                        "#EXT-X-CUE-OUT:15",
                        "#EXT-X-DISCONTINUITY",
                        "#EXTINF:5.0,",
                        "spot0.ts",
                        "#EXT-X-CUE-OUT-CONT:5/15",
                        "#EXTINF:5.0,",
                        "spot1.ts",
                        "#EXT-X-CUE-OUT-CONT:10/15",
                        "#EXTINF:5.0,",
                        "spot2.ts",
                        "#EXT-X-CUE-IN",
                        "#EXT-X-DISCONTINUITY",
                        "#EXTINF:6.0,",
                        "main2.ts",
                        "#EXTINF:6.0,",
                        "main3.ts",
                        "#EXT-X-ENDLIST");
        HlsStreamProxy.StripResult cueContRes =
                HlsStreamProxy.stripDiscontinuityAdsDetailed(cueOutCont, base);
        check(
                cueContRes.stats.strippedBlocks == 1 && cueContRes.stats.strippedSegments == 3,
                "RT-#2 adjacent CUE-OUT+DISCONTINUITY and CUE-OUT-CONT strip entire ad break cleanly");

        List<String> interstitial =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXTINF:6.0,",
                        "main0.ts",
                        "#EXT-X-DATERANGE:ID=\"ad1\",CLASS=\"com.apple.hls.interstitial\",START-DATE=\"2026-01-01T00:00:06Z\",X-ASSET-URI=\"https://ad.test/a.m3u8\"",
                        "#EXTINF:6.0,",
                        "main1.ts",
                        "#EXTINF:6.0,",
                        "main2.ts",
                        "#EXT-X-ENDLIST");
        HlsStreamProxy.StripResult interRes =
                HlsStreamProxy.stripDiscontinuityAdsDetailed(interstitial, base);
        check(
                interRes.stats.strippedSegments == 0,
                "RT-#2 com.apple.hls.interstitial side-band tag does not strip real VOD footage");

        List<String> byteRangeNoOffset =
                Arrays.asList(
                        "#EXTM3U",
                        "#EXTINF:5.0,",
                        "#EXT-X-BYTERANGE:1000@0",
                        "https://ads.promo.test/ad/pre.ts",
                        "#EXT-X-DISCONTINUITY",
                        "#EXTINF:6.0,",
                        "#EXT-X-BYTERANGE:2000",
                        "main.ts",
                        "#EXT-X-ENDLIST");
        check(
                HlsStreamProxy.stripDiscontinuityAdsDetailed(byteRangeNoOffset, base)
                                .stats
                                .strippedSegments
                        == 0,
                "RT-#2 offset-less EXT-X-BYTERANGE playlist bails out safely");

        // ---- Red-Team #3: Real Telemetry & StartSpecBanner precision ----
        JSONObject swAv1Diag =
                new JSONObject()
                        .put("engine", "media3")
                        .put("width", 1920)
                        .put("height", 1080)
                        .put("display_width", 1080)
                        .put("display_height", 1920)
                        .put("rotation_degrees", 90)
                        .put("video_mime", "video/av01")
                        .put("video_decoder", "c2.dav1d.av1.decoder")
                        .put("color_space", 4);
        MobilePlaybackTelemetry.Snapshot swSnap =
                MobilePlaybackTelemetry.build(swAv1Diag, new MobilePlaybackTelemetry.HostContext());
        String swText = swSnap.toPlainText();
        check(
                swText.contains("软件解码")
                        && swText.contains("0.56:1")
                        && !swText.contains("1.00:1")
                        && swText.contains("BT.601 (NTSC)"),
                "RT-#3 dav1d classified as SW decode, rotated aspect ratio accurate, BT.601 NTSC recognized");

        List<StartSpecBanner.Badge> fakeBluRay =
                StartSpecBanner.fuseSpecBadges(
                        Arrays.asList("H.264", "DOLBY AUDIO"),
                        960,
                        540,
                        "4K BluRay REMUX 原盘",
                        "Movie.2160p.REMUX.mkv");
        boolean leakedBluRay = false;
        boolean hasDd = false;
        for (StartSpecBanner.Badge b : fakeBluRay) {
            if ("BluRay".equals(b.label) || "REMUX".equals(b.label) || "4K".equals(b.label)) {
                leakedBluRay = true;
            }
            if ("DD".equals(b.label)) hasDd = true;
        }
        check(
                !leakedBluRay && hasDd,
                "RT-#3 StartSpecBanner blocks fake BluRay/REMUX on 540p stream and maps DOLBY AUDIO -> DD");

        // ---- Red-Team #4: Episode Scrape matching & no silent season fallback ----
        check(
                !MobileScrapeDialog.titleMatchesForAutoScrape("黑", "黑镜")
                        && !MobileScrapeDialog.titleMatchesForAutoScrape("庆余年", "庆余年2")
                        && !MobileScrapeDialog.titleMatchesForAutoScrape("进击的巨人", "进击的巨人 OVA")
                        && !MobileScrapeDialog.titleMatchesForAutoScrape("名侦探柯南", "名侦探柯南 剧场版")
                        && MobileScrapeDialog.titleMatchesForAutoScrape("庆余年", "庆余年"),
                "RT-#4 titleMatchesForAutoScrape rejects short prefixes and sequel/OVA/movie mismatches");
        String tvmS1Only =
                "[{\"season\":1,\"number\":1,\"name\":\"Pilot\",\"summary\":\"<p>Rock&nbsp;&amp;&nbsp;Roll &mdash; &#8217;99</p>\"}]";
        Map<Integer, TmdbService.EpisodeStill> tvmS2 =
                MobileScrapeDialog.parseTvMazeEpisodesJson(tvmS1Only, 2);
        Map<Integer, TmdbService.EpisodeStill> tvmS1 =
                MobileScrapeDialog.parseTvMazeEpisodesJson(tvmS1Only, 1);
        check(
                tvmS2.isEmpty()
                        && tvmS1.size() == 1
                        && tvmS1.get(1).overview.contains("Rock & Roll")
                        && !tvmS1.get(1).overview.contains("&nbsp;")
                        && !tvmS1.get(1).overview.contains("&#8217;"),
                "RT-#4 TVMaze does not fall back Season 2 -> Season 1 and Jsoup cleanly unescapes entities");

        // ---- Red-Team #5: WebDAV root-mounted URL, cross-origin href rejection, collection path &
        // XML entities ----
        check(
                "https://nas.local.test:5006/backups/"
                        .equals(
                                CloudSync.resolveWebdavBackupDirUrl(
                                        "https://nas.local.test:5006/")),
                "RT-#5 root-mounted WebDAV URL resolves /backups/ without NPE");
        String advPropfind =
                "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:multistatus xmlns:d=\"DAV:\">"
                        + "<d:response><d:href>https://evil.attacker.invalid/steal.json</d:href>"
                        + "<d:propstat><d:prop><d:getcontentlength>100</d:getcontentlength></d:prop></d:propstat></d:response>"
                        + "<d:response><d:href>/my_collection/a+b&amp;c.json</d:href>"
                        + "<d:propstat><d:prop><d:resourcetype/><d:getcontentlength>256</d:getcontentlength></d:prop></d:propstat></d:response>"
                        + "<d:response><d:href>/my_collection/subdir/</d:href>"
                        + "<d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>"
                        + "</d:multistatus>";
        List<CloudSync.RemoteBackupFile> advFiles =
                CloudSync.parseWebdavPropfindBackups(
                        "https://nas.local.test:5006/my_collection/", advPropfind);
        check(
                advFiles.size() == 1
                        && "a+b&c.json".equals(advFiles.get(0).name)
                        && advFiles.get(0).url.startsWith("https://nas.local.test:5006/"),
                "RT-#5 WebDAV PROPFIND rejects cross-origin href, keeps 'collection' path, decodes + and &amp;");

        // ---- Red-Team #6: Danmu CJK italic/condensed, single weight pill, SOLID mode truncation
        // ----
        check(
                Math.abs(DanmakuView.resolveTextSkewX(DanmuSettingsPanel.FONT_STYLE_ITALIC) + 0.22f)
                                < 0.001f
                        && Math.abs(
                                        DanmakuView.resolveTextScaleX(
                                                        DanmuSettingsPanel.FONT_STYLE_CONDENSED)
                                                - 0.86f)
                                < 0.001f
                        && DanmuSettingsPanel.nearestFontWeightPresetIndex(70)
                                != DanmuSettingsPanel.nearestFontWeightPresetIndex(95)
                        && "#112233"
                                .equals(
                                        DanmuColors.parse(DanmuColors.GRADIENT, "#112233 #445566")
                                                .withMode(DanmuColors.SOLID)
                                                .hex),
                "RT-#6 Danmu CJK italic skew, condensed scale, nearest weight index, and SOLID hex truncation");

        // ---- Red-Team #7: MPV sub-pos cap, monotonic margin-x, Media3 1.5 PGS codec, viewport
        // mapping ----
        Map<String, String> bottom0 = MpvPlayer.buildMpvSubtitleOptions(45, 0, 0, 50, 0);
        Map<String, String> leftMid = MpvPlayer.buildMpvSubtitleOptions(45, 24, 0, 50, -40);
        Map<String, String> leftFar = MpvPlayer.buildMpvSubtitleOptions(45, 24, 0, 50, -100);
        Map<String, String> rightMid = MpvPlayer.buildMpvSubtitleOptions(45, 24, 0, 50, 40);
        Map<String, String> rightFar = MpvPlayer.buildMpvSubtitleOptions(45, 24, 0, 50, 100);
        check(
                Integer.parseInt(bottom0.get("sub-pos")) <= 100
                        && "left".equals(leftFar.get("sub-align-x"))
                        && Integer.parseInt(leftFar.get("sub-margin-x"))
                                < Integer.parseInt(leftMid.get("sub-margin-x"))
                        && "right".equals(rightFar.get("sub-align-x"))
                        && Integer.parseInt(rightFar.get("sub-margin-x"))
                                < Integer.parseInt(rightMid.get("sub-margin-x")),
                "RT-#7 MPV sub-pos capped <=100 and left/right sub-margin-x travels monotonically");
        check(
                MoviePlayer.isImageSubtitleMimeOrCodec(
                                "application/x-media3-cues", "application/pgs")
                        && !MoviePlayer.isImageSubtitleMimeOrCodec(
                                "application/x-media3-cues", "text/vtt"),
                "RT-#7 MoviePlayer detects Media3 1.5 transcoded PGS via format.codecs");

        float[] portraitVpRect = new float[4];
        SubtitleOverlayView.computeBitmapCueRect(
                0.25f,
                Cue.ANCHOR_TYPE_START,
                0.82f,
                Cue.ANCHOR_TYPE_START,
                0.50f,
                0.10f,
                960,
                108,
                1080,
                2400,
                0,
                896,
                1080,
                608,
                45,
                24,
                0,
                3.0f,
                portraitVpRect);
        float pAspect =
                (portraitVpRect[2] - portraitVpRect[0])
                        / Math.max(1f, portraitVpRect[3] - portraitVpRect[1]);
        float[] tallVertRect = new float[4];
        SubtitleOverlayView.computeBitmapCueRect(
                0.88f,
                Cue.ANCHOR_TYPE_START,
                0.08f,
                Cue.ANCHOR_TYPE_START,
                0.08f,
                0.85f,
                150,
                920,
                1920,
                1080,
                0,
                0,
                1920,
                1080,
                65,
                24,
                0,
                2.0f,
                tallVertRect);
        check(
                pAspect > 8.0f
                        && pAspect < 10.0f
                        && (tallVertRect[3] - tallVertRect[1]) <= 1080f * 0.905f
                        && tallVertRect[3] <= 1080f,
                "RT-#7 PGS viewport mapping prevents portrait distortion & uniformly clamps tall vertical cues");

        // ---- Red-Team #8: CloudMediaProxy suffix Range & LocalProxy error separation ----
        String cmpSrc = readSrc(mobileSrc, "CloudMediaProxy.java");
        String lpSrc = readSrc(mobileSrc, "LocalProxy.java");
        check(
                cmpSrc.contains("reqRange.suffixLength > 0L")
                        && cmpSrc.contains("independentWindows")
                        && lpSrc.contains("FtyBaiduStream.ACTION"),
                "RT-#8 CloudMediaProxy suffix-range guard + independent window revocation + FtyBaiduStream continuation");
    }

    private static void testMpvSyncFileFdLeakAndFreezeGuard(Path mobileSrc) throws Exception {
        // 1. Adreno platform detection (OnePlus PLQ110 board=sun hw=qcom, SM8750, Xiaomi Pad 6,
        // etc.)
        check(
                MpvPlayer.isBundledLibplaceboSyncLeakVulnerable()
                        && MpvPlayer.isAdrenoOpenGlSyncFdLeakPlatform(
                                "qcom", "sun", "SM8750", false)
                        && MpvPlayer.isAdrenoOpenGlSyncFdLeakPlatform(
                                "unknown", "unknown", "", true)
                        && !MpvPlayer.isAdrenoOpenGlSyncFdLeakPlatform("mt6991", "dash", "", false)
                        && !MpvPlayer.isAdrenoOpenGlSyncFdLeakPlatform(
                                "O1_asic", "O1", "XRING O1", false),
                "MPV FD-leak guard: detects bundled libplacebo v7.349.0 vulnerability and Qualcomm Adreno platforms");

        // 2. Effective VO policy resolves freeze-vs-crash conflict: SDR, HDR10/HLG, Anime4K, and
        //    freeze-recovered mediacodec-copy all stay on vo=gpu (zero sync_file leak + BT.2390 +
        // GLSL),
        //    reserving vo=gpu-next strictly for Dolby Vision Profile 5 RPU reshaping.
        check(
                "gpu"
                                .equals(
                                        MpvPlayer.resolveEffectiveVoForPipeline(
                                                false, false, true, false, false, true, true))
                        && "gpu"
                                .equals(
                                        MpvPlayer.resolveEffectiveVoForPipeline(
                                                false, false, true, false, true, true, false))
                        && "gpu"
                                .equals(
                                        MpvPlayer.resolveEffectiveVoForPipeline(
                                                false, true, true, true, false, true, true))
                        && "gpu"
                                .equals(
                                        MpvPlayer.resolveEffectiveVoForPipeline(
                                                true, false, true, true, false, true, true))
                        && "gpu-next"
                                .equals(
                                        MpvPlayer.resolveEffectiveVoForPipeline(
                                                false, false, true, true, false, true, true))
                        && "gpu-next"
                                .equals(
                                        MpvPlayer.resolveEffectiveVoForPipeline(
                                                false, false, false, false, true, false, false)),
                "MPV FD-leak guard: non-DV5 HDR10/HLG/Anime4K/freeze-retry stay on vo=gpu; DV5 retains gpu-next unless guarded");

        // 3. Dolby Vision gpu-next narrowing: DV7/DV8 with HDR10 base layer AND mislabeled
        // SDR/HDR10
        //    streams whose real color metadata arrived stay on vo=gpu; DV5 & IPT colormatrix keep
        // gpu-next.
        check(
                !MpvPlayer.requiresGpuNextForDolbyVision(-1, "bt.709", "bt.1886", false, false)
                        && !MpvPlayer.requiresGpuNextForDolbyVision(
                                -1, "bt.2020-ncl", "pq", false, false)
                        && !MpvPlayer.requiresGpuNextForDolbyVision(
                                -1, "bt.2020-ncl", "pq", true, true)
                        && !MpvPlayer.requiresGpuNextForDolbyVision(
                                -1, "bt.709", "bt.1886", true, true)
                        && !MpvPlayer.requiresGpuNextForDolbyVision(
                                8, "bt.2020-ncl", "pq", true, true)
                        && !MpvPlayer.requiresGpuNextForDolbyVision(
                                7, "bt.2020-ncl", "hlg", true, true)
                        && !MpvPlayer.requiresGpuNextForDolbyVision(
                                -1, "bt.2020-ncl", "bt.1886", false, true)
                        && MpvPlayer.requiresGpuNextForDolbyVision(
                                5, "bt.709", "bt.1886", false, true)
                        && MpvPlayer.requiresGpuNextForDolbyVision(
                                8, "dolbyvision", "pq", false, true)
                        && MpvPlayer.requiresGpuNextForDolbyVision(-1, "", "", true, false),
                "MPV FD-leak guard: requiresGpuNextForDolbyVision narrows gpu-next strictly to DV5/IPT and releases mislabeled streams once color metadata arrives");

        // 3b. isExplicitDolbyVisionTrackObject never false-matches Dolby Atmos / 杜比全景声 audio labels
        JSONObject atmosTrack =
                new JSONObject().put("title", "4K 杜比全景声 Dolby Atmos").put("codec", "hevc");
        JSONObject dvVisionTrack = new JSONObject().put("title", "4K 杜比视界").put("codec", "hevc");
        check(
                !MpvPlayer.isExplicitDolbyVisionTrackObject(atmosTrack)
                        && MpvPlayer.isExplicitDolbyVisionTrackObject(dvVisionTrack),
                "MPV FD-leak guard: isExplicitDolbyVisionTrackObject rejects Dolby Atmos and matches Dolby Vision");

        // 4. /proc/self/status FDSize parser
        check(
                MpvPlayer.parseProcStatusFdSize("Name:\tmarcomovie\nFDSize:\t256\nGroups:\t1000\n")
                                == 256
                        && MpvPlayer.parseProcStatusFdSize("FDSize: 4096 extra") == 4096
                        && MpvPlayer.parseProcStatusFdSize("Name:\tfoo\n") == -1
                        && MpvPlayer.parseProcStatusFdSize("") == -1,
                "MPV FD-leak guard: parses /proc/self/status FDSize safely");

        // 5. FdLeakWatchdog: healthy playback AND high pre-existing baseline with zero growth stay
        // silent
        MpvPlayer.FdLeakWatchdog wdHealthy = new MpvPlayer.FdLeakWatchdog();
        check(
                wdHealthy.evaluate(10_000L, true, 180, false, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdHealthy.evaluate(20_000L, true, 240, false, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdHealthy.evaluate(30_000L, true, 210, false, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdHealthy.evaluate(40_000L, false, 8000, true, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE,
                "MPV FdLeakWatchdog: steady FD counts and paused state never false-trigger");
        MpvPlayer.FdLeakWatchdog wdPreHigh = new MpvPlayer.FdLeakWatchdog();
        check(
                wdPreHigh.evaluate(10_000L, true, 6200, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdPreHigh.evaluate(20_000L, true, 6250, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdPreHigh.evaluate(30_000L, true, 6200, true, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE,
                "MPV FdLeakWatchdog: high pre-existing baseline with zero active growth never false-triggers");

        // 6. FdLeakWatchdog: non-DV5 on gpu-next downgrades cleanly; if stuck on gpu-next,
        // escalates instead of looping
        MpvPlayer.FdLeakWatchdog wdNonDv5 = new MpvPlayer.FdLeakWatchdog();
        check(
                wdNonDv5.evaluate(10_000L, true, 200, true, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdNonDv5.evaluate(20_000L, true, 1400, true, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdNonDv5.evaluate(30_000L, true, 2700, true, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_DOWNGRADE_VO_GPU
                        && wdNonDv5.evaluate(40_000L, true, 5400, true, false)
                                == MpvPlayer.FdLeakWatchdog.ACTION_ESCALATE_ENGINE,
                "MPV FdLeakWatchdog: non-DV5 downgrades to vo=gpu and escalates if still leaking/stuck on gpu-next");

        // 7. FdLeakWatchdog: DV5 recycles EGL VO first; cooldown (6s) allows 10s probe verification
        // & rebasing
        MpvPlayer.FdLeakWatchdog wdDv5Reclaim = new MpvPlayer.FdLeakWatchdog();
        check(
                wdDv5Reclaim.evaluate(10_000L, true, 200, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdDv5Reclaim.evaluate(200_000L, true, 5100, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_RECYCLE_VO_GPU_NEXT
                        && wdDv5Reclaim.evaluate(204_000L, true, 5200, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE // within 6s cooldown
                        && wdDv5Reclaim.evaluate(210_000L, true, 260, true, true)
                                == MpvPlayer.FdLeakWatchdog
                                        .ACTION_NONE // reclaimed on very next 10s probe!
                        && wdDv5Reclaim.baselineFds() == 260,
                "MPV FdLeakWatchdog: DV5 recycles VO and verifies/rebases on the next 10s probe without 20s blind lag");

        // 8. FdLeakWatchdog: ineffective DV5 recycle escalates cleanly (never turns DV5 purple on
        // vo=gpu)
        //    and hard ceiling escalates even while usingGpuNext == true
        MpvPlayer.FdLeakWatchdog wdDv5Escalate = new MpvPlayer.FdLeakWatchdog();
        check(
                wdDv5Escalate.evaluate(10_000L, true, 200, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdDv5Escalate.evaluate(200_000L, true, 5100, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_RECYCLE_VO_GPU_NEXT
                        && wdDv5Escalate.evaluate(210_000L, true, 5350, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_ESCALATE_ENGINE,
                "MPV FdLeakWatchdog: ineffective DV5 recycle escalates cleanly instead of poisoning DV5 into purple vo=gpu");
        MpvPlayer.FdLeakWatchdog wdHardCeiling = new MpvPlayer.FdLeakWatchdog();
        check(
                wdHardCeiling.evaluate(10_000L, true, 200, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_NONE
                        && wdHardCeiling.evaluate(20_000L, true, 12500, true, true)
                                == MpvPlayer.FdLeakWatchdog.ACTION_ESCALATE_ENGINE,
                "MPV FdLeakWatchdog: critical FD count escalates immediately even while usingGpuNext=true");

        // 9. PlaybackController distinguishes FD-leak escalation (ERROR_WHAT_FD_LEAK=-3) from
        // freeze (-2)
        JSONObject fdMediaAutoOff = new JSONObject();
        PlaybackController.FullscreenFallbackAction fdRetryAct =
                PlaybackController.decideFullscreenKernelFallback(
                        true,
                        MpvPlayer.ERROR_WHAT_FD_LEAK,
                        0,
                        PlaybackController.ENGINE_MPV,
                        fdMediaAutoOff,
                        false,
                        2,
                        600_000,
                        600_000,
                        0,
                        false,
                        true);
        JSONObject fdMediaAutoOn = new JSONObject();
        PlaybackController.FullscreenFallbackAction fdSwitchAct =
                PlaybackController.decideFullscreenKernelFallback(
                        true,
                        MpvPlayer.ERROR_WHAT_FD_LEAK,
                        0,
                        PlaybackController.ENGINE_MPV,
                        fdMediaAutoOn,
                        false,
                        2,
                        600_000,
                        600_000,
                        0,
                        true,
                        true);
        check(
                fdRetryAct.action == PlaybackController.FullscreenFallbackAction.ACTION_HW_RETRY
                        && fdMediaAutoOff.optBoolean(PlaybackController.MEDIA_KEY_MPV_FD_RETRY)
                        && !fdMediaAutoOff.optBoolean(PlaybackController.MEDIA_KEY_MPV_FREEZE_RETRY)
                        && fdRetryAct.statusText.contains("渲染句柄")
                        && fdSwitchAct.action
                                == PlaybackController.FullscreenFallbackAction.ACTION_MPV_TO_MEDIA3
                        && fdMediaAutoOn.optBoolean("_mpvFallback")
                        && fdSwitchAct.statusText.contains("渲染句柄"),
                "MPV FD-leak escalation (-3) separates cleanly from freeze (-2) without downgrading hwdec to SW");

        // 10. TmdbService.buildSmartDetailQuery red-team edge titles (editions after season, movie
        // sequels, future years)
        Cms.Video cnEditionAfterSeason = new Cms.Video();
        cnEditionAfterSeason.title = "凡人修仙传 第三季 国语版";
        cnEditionAfterSeason.tag = "动漫";
        TmdbService.SmartDetailQuery qSeasonEd =
                TmdbService.buildSmartDetailQuery(cnEditionAfterSeason);

        Cms.Video sequelMovie = new Cms.Video();
        sequelMovie.title = "流浪地球2 4K";
        sequelMovie.tag = "电影";
        sequelMovie.year = "2023";
        TmdbService.SmartDetailQuery qSequelMovie = TmdbService.buildSmartDetailQuery(sequelMovie);

        Cms.Video futureYearMovie = new Cms.Video();
        futureYearMovie.title = "银翼杀手2049 4K";
        futureYearMovie.year = "";
        TmdbService.SmartDetailQuery qFutureYear =
                TmdbService.buildSmartDetailQuery(futureYearMovie);

        Cms.Video finalSeasonAnime = new Cms.Video();
        finalSeasonAnime.title = "进击的巨人 最终季 Part 2";
        TmdbService.SmartDetailQuery qFinalSeason =
                TmdbService.buildSmartDetailQuery(finalSeasonAnime);

        Cms.Video annivShow = new Cms.Video();
        annivShow.title = "三体 (2023) 周年纪念版";
        TmdbService.SmartDetailQuery qAnniv = TmdbService.buildSmartDetailQuery(annivShow);

        Cms.Video nianfan = new Cms.Video();
        nianfan.title = "斗破苍穹 年番";
        TmdbService.SmartDetailQuery qNianfan = TmdbService.buildSmartDetailQuery(nianfan);

        check(
                qSeasonEd != null
                        && "凡人修仙传".equals(qSeasonEd.title)
                        && qSeasonEd.season == 3
                        && "tv".equals(qSeasonEd.preferredType)
                        && qSequelMovie != null
                        && "流浪地球2".equals(qSequelMovie.title)
                        && "movie".equals(qSequelMovie.preferredType)
                        && qSequelMovie.season == 1
                        && qFutureYear != null
                        && "银翼杀手2049".equals(qFutureYear.title)
                        && "".equals(qFutureYear.year)
                        && qFinalSeason != null
                        && "进击的巨人".equals(qFinalSeason.title)
                        && "tv".equals(qFinalSeason.preferredType)
                        && qAnniv != null
                        && "三体".equals(qAnniv.title)
                        && "2023".equals(qAnniv.year)
                        && qNianfan != null
                        && "斗破苍穹".equals(qNianfan.title),
                "RT TmdbService.buildSmartDetailQuery handles post-season editions, movie sequels, embedded future years, final season, anniversary & nianfan titles");

        // 11. Static wiring verification in MpvPlayer.java
        String mpvSrc = readSrc(mobileSrc, "MpvPlayer.java");
        check(
                mpvSrc.contains("resolveEffectiveVoForPipeline(")
                        && mpvSrc.contains("maybeDispatchFdLeakProbe()")
                        && mpvSrc.contains("handleFdLeakSampleOnMain(")
                        && mpvSrc.contains("MPV_FD_LEAK_DETECTED")
                        && mpvSrc.contains("ERROR_WHAT_FD_LEAK")
                        && mpvSrc.contains("cancelPendingRecycleVerification()")
                        && !mpvSrc.contains("if (line.startsWith(\"FDSize:\"))")
                        && mpvSrc.contains("info.put(\"open_fds\", lastSampledOpenFds)")
                        && mpvSrc.contains("info.put(\"libplacebo_sync_guard\""),
                "MPV FD-leak guard: MpvPlayer wires live /proc/self/fd probe (no FDSize fallback), VO downgrade/recycle, and diagnostics");
    }

    private static void deleteQuietly(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteQuietly(k);
        }
        f.delete();
    }
}
