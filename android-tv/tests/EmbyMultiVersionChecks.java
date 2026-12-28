package com.pilipala.marcomovie;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Behavioral regression tests for Android TV Emby multi-version (resolution / HDR / codec / audio /
 * container / STRM) selection, smart series grouping, in-player switcher helpers, badge
 * deduplication, legacy "Emby" WatchHistory resume migration, and real local-HTTP EmbyEngine E2E.
 */
public final class EmbyMultiVersionChecks {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
    }

    private static Cms.Video parseVideoFromDetailJson(String rawJson) throws Exception {
        JSONObject root = new JSONObject(rawJson);
        JSONArray list = root.getJSONArray("list");
        JSONObject first = list.getJSONObject(0);
        String from = first.optString("vod_play_from", "");
        String url = first.optString("vod_play_url", "");
        // Route through real Cms.listing() so parsePlayLines + prioritizeDirectStreamLines execute.
        Cms.Listing listing = Cms.listing(rawJson);
        check(listing != null && listing.videos.size() == 1, "Cms.listing parsed 1 video");
        Cms.Video v = listing.videos.get(0);
        check(!from.isEmpty() && !url.isEmpty(), "non-empty vod_play_from and vod_play_url");
        return v;
    }

    private static JSONObject videoStream(
            int width,
            int height,
            String codec,
            String range,
            String rangeType,
            int dvProfile,
            int compatId,
            int bitDepth,
            double fps)
            throws Exception {
        JSONObject st =
                new JSONObject()
                        .put("Type", "Video")
                        .put("Width", width)
                        .put("Height", height)
                        .put("Codec", codec);
        if (range != null) st.put("VideoRange", range);
        if (rangeType != null) st.put("VideoRangeType", rangeType);
        if (dvProfile >= 0) st.put("DvProfile", dvProfile);
        if (compatId >= 0) st.put("DvBlSignalCompatibilityId", compatId);
        if (bitDepth > 0) st.put("BitDepth", bitDepth);
        if (fps > 0) st.put("RealFrameRate", fps);
        return st;
    }

    private static JSONObject audioStream(
            String codec, String profile, int channels, boolean isDefault, String title)
            throws Exception {
        JSONObject st =
                new JSONObject()
                        .put("Type", "Audio")
                        .put("Codec", codec)
                        .put("Channels", channels)
                        .put("IsDefault", isDefault);
        if (profile != null) st.put("Profile", profile);
        if (title != null) st.put("Title", title);
        return st;
    }

    private static void testUnitExtractionAndGrouping() throws Exception {
        String base = "http://127.0.0.1:8096/emby";

        // 1. Single-version movie keeps exact legacy "Emby" line name
        JSONObject singleMovie =
                new JSONObject()
                        .put("Id", "mov_single")
                        .put("Name", "Single Movie")
                        .put(
                                "MediaSources",
                                new JSONArray().put(new JSONObject().put("Id", "ms_1")));
        List<EmbyMediaSourcePicker.SourceVariant> singleVars =
                EmbyMediaSourcePicker.extractVariants(singleMovie, base);
        check(singleVars.size() == 1, "single movie variant count");
        List<EmbyMediaSourcePicker.BuiltLine> singleLines =
                EmbyMediaSourcePicker.buildDetailLines(
                        false,
                        Collections.singletonList(
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "mov_single", "Single Movie", singleVars)));
        check(singleLines.size() == 1, "single movie emits 1 line");
        check("Emby".equals(singleLines.get(0).name), "single movie keeps exact 'Emby' line name");

        // 2. Same-spec colliding variants in the same episode never get dropped
        JSONObject sameSpecA =
                new JSONObject()
                        .put("Id", "ms_col_a")
                        .put("Name", "Show.S01E01.1080p.HEVC.TrueHD.mkv")
                        .put("Container", "mkv")
                        .put("Bitrate", 14_500_000L)
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        1920, 1080, "hevc", "SDR", "SDR", -1, -1,
                                                        10, 24))
                                        .put(
                                                audioStream(
                                                        "truehd", "Dolby TrueHD", 8, true, "Eng")));
        JSONObject sameSpecB =
                new JSONObject()
                        .put("Id", "ms_col_b")
                        .put("Name", "Show.S01E01.1080p.HEVC.AAC.mkv")
                        .put("Container", "mkv")
                        .put("Bitrate", 5_200_000L)
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        1920, 1080, "hevc", "SDR", "SDR", -1, -1, 8,
                                                        24))
                                        .put(audioStream("aac", "LC", 2, true, "Eng")));
        JSONObject collideItem =
                new JSONObject()
                        .put("Id", "ep_col")
                        .put("Name", "Collide")
                        .put("ParentIndexNumber", 1)
                        .put("IndexNumber", 1)
                        .put("MediaSources", new JSONArray().put(sameSpecA).put(sameSpecB));
        List<EmbyMediaSourcePicker.SourceVariant> colVars =
                EmbyMediaSourcePicker.extractVariants(collideItem, base);
        check(colVars.size() == 2, "colliding audio variants count == 2");
        List<EmbyMediaSourcePicker.BuiltLine> colLines =
                EmbyMediaSourcePicker.buildDetailLines(
                        true,
                        Collections.singletonList(
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "ep_col",
                                        EmbyMediaSourcePicker.formatEpisodeLabel(collideItem),
                                        colVars)));
        check(colLines.size() == 2, "same-spec audio collision produces 2 distinct lines");
        check(
                !colLines.get(0).name.equals(colLines.get(1).name),
                "colliding line names are distinct");
        check(
                colLines.get(0).name.contains("TrueHD") && colLines.get(1).name.contains("AAC"),
                "colliding line names include differentiating audio tags: "
                        + colLines.get(0).name
                        + " vs "
                        + colLines.get(1).name);

        // 3. Completely identical metadata still produces 2 distinct lines with (2) suffix
        JSONObject dupA = new JSONObject().put("Id", "ms_dup_a").put("Container", "mkv");
        JSONObject dupB = new JSONObject().put("Id", "ms_dup_b").put("Container", "mkv");
        JSONObject dupItem =
                new JSONObject()
                        .put("Id", "ep_dup")
                        .put("Name", "Dup")
                        .put("MediaSources", new JSONArray().put(dupA).put(dupB));
        List<EmbyMediaSourcePicker.SourceVariant> dupVars =
                EmbyMediaSourcePicker.extractVariants(dupItem, base);
        check(dupVars.size() == 2, "identical metadata keeps both variants");
        check(
                !dupVars.get(0).displayLabel.equals(dupVars.get(1).displayLabel),
                "identical metadata variants disambiguated: "
                        + dupVars.get(0).displayLabel
                        + " / "
                        + dupVars.get(1).displayLabel);
        List<EmbyMediaSourcePicker.BuiltLine> dupLines =
                EmbyMediaSourcePicker.buildDetailLines(
                        true,
                        Collections.singletonList(
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "ep_dup", "S1E1 Dup", dupVars)));
        check(dupLines.size() == 2, "identical metadata series emits 2 lines");
        check(
                !dupLines.get(0).name.equals(dupLines.get(1).name),
                "identical series lines disambiguated");

        // 4. STRM cloud Emby (empty MediaStreams[]) extracts resolution/HDR/codec/container/folder
        JSONObject strm4k =
                new JSONObject()
                        .put("Id", "ms_strm_4k")
                        .put("Name", "Demo.S01E01.2160p.DV.HDR10.REMUX.HEVC.mkv")
                        .put("Path", "/cloud/4K高码/Demo.S01E01.2160p.DV.HDR10.REMUX.HEVC.mkv.strm")
                        .put("Container", "strm")
                        .put("MediaStreams", new JSONArray());
        JSONObject strm1080 =
                new JSONObject()
                        .put("Id", "ms_strm_1080")
                        .put("Name", "Demo.S01E01.1080p.H264.AAC.mp4.strm")
                        .put("Path", "/cloud/1080P/Demo.S01E01.1080p.H264.AAC.mp4.strm")
                        .put("Container", "strm")
                        .put("MediaStreams", new JSONArray());
        JSONObject strmItem =
                new JSONObject()
                        .put("Id", "ep_strm")
                        .put("Name", "CloudEp")
                        .put("MediaSources", new JSONArray().put(strm4k).put(strm1080));
        List<EmbyMediaSourcePicker.SourceVariant> strmVars =
                EmbyMediaSourcePicker.extractVariants(strmItem, base);
        check(strmVars.size() == 2, "STRM extracts 2 variants");
        check("4K".equals(strmVars.get(0).resTag), "STRM 4K resolution from name");
        check("DoVi+HDR10".equals(strmVars.get(0).hdrTag), "STRM DoVi+HDR10 from name");
        check("REMUX".equals(strmVars.get(0).editionTag), "STRM REMUX from name");
        check("HEVC".equals(strmVars.get(0).videoCodec), "STRM HEVC from name");
        check("MKV".equals(strmVars.get(0).container), "STRM inner MKV container");
        check("1080P".equals(strmVars.get(1).resTag), "STRM 1080P resolution");
        check("H264".equals(strmVars.get(1).videoCodec), "STRM H264 codec");
        check("MP4".equals(strmVars.get(1).container), "STRM inner MP4 container");

        // 5. Folder-only STRM without any tech tokens uses parent folder + language tags
        JSONObject folderA =
                new JSONObject()
                        .put("Id", "ms_dir_a")
                        .put("Name", "ep1.strm")
                        .put("Path", "/nas/国语高码/ep1.strm")
                        .put("Container", "strm");
        JSONObject folderB =
                new JSONObject()
                        .put("Id", "ms_dir_b")
                        .put("Name", "ep1.strm")
                        .put("Path", "/nas/粤语未删减/ep1.strm")
                        .put("Container", "strm");
        JSONObject folderItem =
                new JSONObject()
                        .put("Id", "ep_dir")
                        .put("Name", "FolderEp")
                        .put("MediaSources", new JSONArray().put(folderA).put(folderB));
        List<EmbyMediaSourcePicker.SourceVariant> folderVars =
                EmbyMediaSourcePicker.extractVariants(folderItem, base);
        check(folderVars.size() == 2, "folder-only STRM extracts 2 variants");
        check(
                folderVars.get(0).displayLabel.contains("国语")
                        && folderVars.get(1).displayLabel.contains("粤语"),
                "folder-only STRM preserves 国语 / 粤语: "
                        + folderVars.get(0).displayLabel
                        + " / "
                        + folderVars.get(1).displayLabel);

        // 6. RequiresOpening filtering + duplicate Id dedupe + delimiter sanitization
        JSONObject reqOpen =
                new JSONObject()
                        .put("Id", "ms_open")
                        .put("Name", "LiveStub")
                        .put("RequiresOpening", true);
        JSONObject playable =
                new JSONObject()
                        .put("Id", "ms_ok")
                        .put("Name", "Bad$$$#Name$4K")
                        .put("Container", "mkv");
        JSONObject playableDup =
                new JSONObject()
                        .put("Id", "ms_ok")
                        .put("Name", "DuplicateId")
                        .put("Container", "mkv");
        JSONObject edgeItem =
                new JSONObject()
                        .put("Id", "ep_edge")
                        .put("Name", "Ep$1#Name$$$Test")
                        .put(
                                "MediaSources",
                                new JSONArray().put(reqOpen).put(playable).put(playableDup));
        List<EmbyMediaSourcePicker.SourceVariant> edgeVars =
                EmbyMediaSourcePicker.extractVariants(edgeItem, base);
        check(edgeVars.size() == 1, "RequiresOpening filtered & duplicate Id deduped");
        check("ms_ok".equals(edgeVars.get(0).sourceId), "playable source kept");
        String epLabel = EmbyMediaSourcePicker.formatEpisodeLabel(edgeItem);
        check(
                !epLabel.contains("$") && !epLabel.contains("#") && !epLabel.contains("$$$"),
                "episode label sanitized: " + epLabel);

        // All RequiresOpening fallback still returns the source rather than empty
        JSONObject onlyOpenItem =
                new JSONObject()
                        .put("Id", "ep_open_only")
                        .put("Name", "OpenOnly")
                        .put("MediaSources", new JSONArray().put(reqOpen));
        List<EmbyMediaSourcePicker.SourceVariant> openOnlyVars =
                EmbyMediaSourcePicker.extractVariants(onlyOpenItem, base);
        check(
                openOnlyVars.size() == 1 && "ms_open".equals(openOnlyVars.get(0).sourceId),
                "all-RequiresOpening fallback keeps source");

        // 7. Badge deduplication helper
        check(
                "4K · DoVi+HDR10 · HEVC · MKV"
                        .equals(
                                EmbyMediaSourcePicker.appendNonRedundantSpec(
                                        "4K · DoVi+HDR10 · HEVC · MKV",
                                        "4K · 杜比视界 · HDR10 · HEVC")),
                "duplicate 4K/杜比视界/HDR10/HEVC badges suppressed");
        check(
                "4K · REMUX · HEVC"
                        .equals(
                                EmbyMediaSourcePicker.appendNonRedundantSpec(
                                        "4K · REMUX · HEVC", "原画")),
                "duplicate 原画 badge suppressed on REMUX");
        check(
                "主线路 · 4K · 杜比视界"
                        .equals(EmbyMediaSourcePicker.appendNonRedundantSpec("主线路", "4K · 杜比视界")),
                "non-redundant badges preserved on generic line name");
    }

    private static void testEndToEndHttpEmbyEngine(String serverRoot) throws Exception {
        JSONObject session =
                new JSONObject()
                        .put("base", serverRoot)
                        .put("user", "u1")
                        .put("token", "fixture-token")
                        .put("device", "tv-test-device");
        EmbyEngine engine = new EmbyEngine("emby://account/acct1", session);

        // A. Single-version movie -> exact legacy "Emby" line, no _embyVersions
        String singleRaw = engine.detail("mov_single");
        Cms.Video singleVideo = parseVideoFromDetailJson(singleRaw);
        check(singleVideo.lines.size() == 1, "HTTP single movie has 1 line");
        check("Emby".equals(singleVideo.lines.get(0).name), "HTTP single movie line is 'Emby'");
        check(singleVideo.lines.get(0).episodes.size() == 1, "HTTP single movie has 1 episode");
        String singlePlayRaw = engine.player("Emby", singleVideo.lines.get(0).episodes.get(0).url);
        JSONObject singlePlay = new JSONObject(singlePlayRaw);
        check(
                singlePlay.optString("url", "").contains("PlaySessionId=sess-ms_single"),
                "HTTP single movie playback session negotiated");
        check(!singlePlay.has("_embyVersions"), "HTTP single movie does not attach _embyVersions");

        // B. Multi-version movie -> 3 distinct parameter-labeled lines in server order
        String movieRaw = engine.detail("mov_multi");
        Cms.Video movieVideo = parseVideoFromDetailJson(movieRaw);
        check(movieVideo.lines.size() == 3, "HTTP multi-version movie emits 3 selectable lines");
        String l0 = movieVideo.lines.get(0).name;
        String l1 = movieVideo.lines.get(1).name;
        String l2 = movieVideo.lines.get(2).name;
        check(
                l0.contains("4K")
                        && l0.contains("DoVi P5")
                        && l0.contains("HEVC")
                        && l0.contains("MKV"),
                "movie line 0 describes 4K DoVi P5 HEVC MKV: " + l0);
        check(
                l1.contains("4K")
                        && l1.contains("DoVi+HDR10")
                        && l1.contains("REMUX")
                        && l1.contains("TrueHD")
                        && l1.contains("MKV"),
                "movie line 1 describes 4K DoVi+HDR10 REMUX TrueHD MKV: " + l1);
        check(
                l2.contains("1080P")
                        && l2.contains("SDR")
                        && l2.contains("H264")
                        && l2.contains("MP4"),
                "movie line 2 describes 1080P SDR H264 MP4: " + l2);

        String url0 = movieVideo.lines.get(0).episodes.get(0).url;
        String url1 = movieVideo.lines.get(1).episodes.get(0).url;
        String url2 = movieVideo.lines.get(2).episodes.get(0).url;
        check(url0.contains("MediaSourceId=ms_dv5"), "movie line 0 url has ms_dv5");
        check(url1.contains("MediaSourceId=ms_remux"), "movie line 1 url has ms_remux");
        check(url2.contains("MediaSourceId=ms_1080"), "movie line 2 url has ms_1080");

        // Resolve line 2 (1080P) via EmbyEngine.player -> sends MediaSourceId=ms_1080 & attaches
        // _embyVersions
        JSONObject play1080 = new JSONObject(engine.player(l2, url2));
        check(
                play1080.optString("url", "").contains("PlaySessionId=sess-ms_1080"),
                "movie player selected ms_1080");
        JSONArray movieVers = play1080.optJSONArray("_embyVersions");
        check(
                movieVers != null && movieVers.length() == 3,
                "movie player attaches 3 _embyVersions");
        check(
                play1080.optInt("_embyVersionIdx", -1) == 2,
                "movie player sets _embyVersionIdx == 2");
        check(
                EmbyMediaSourcePicker.allVersionsCoveredByLines(movieVideo, "mov_multi", movieVers),
                "allVersionsCoveredByLines is true when full movie video.lines present");

        // Cold-start player (simulating WatchHistory stub without detail() first!)
        EmbyEngine coldEngine = new EmbyEngine("emby://account/acct_cold", session);
        JSONObject coldPlay = new JSONObject(coldEngine.player("Emby", url1));
        check(
                coldPlay.optString("url", "").contains("PlaySessionId=sess-ms_remux"),
                "cold-start player resolves ms_remux");
        JSONArray coldVers = coldPlay.optJSONArray("_embyVersions");
        check(coldVers != null && coldVers.length() == 3, "cold-start fetches all 3 _embyVersions");
        check(coldPlay.optInt("_embyVersionIdx", -1) == 1, "cold-start sets _embyVersionIdx == 1");

        // Stub 1-line video (from WatchHistory) -> allVersionsCoveredByLines MUST be false so 本集版本
        // shows
        Cms.Video stubVideo = new Cms.Video();
        Cms.Line stubLine = new Cms.Line();
        stubLine.name = "Emby";
        Cms.Episode stubEp = new Cms.Episode();
        stubEp.name = "Multi Movie";
        stubEp.url = url1;
        stubLine.episodes.add(stubEp);
        stubVideo.lines.add(stubLine);
        check(
                !EmbyMediaSourcePicker.allVersionsCoveredByLines(stubVideo, "mov_multi", coldVers),
                "allVersionsCoveredByLines is false for 1-line WatchHistory stub");

        // C. Multi-version TV Series with pagination, reversed order on E02, empty-VideoRange SDR
        // unification, partial E03 (1080P only), and extra 720P version on E04
        String seriesRaw = engine.detail("ser_multi");
        Cms.Video seriesVideo = parseVideoFromDetailJson(seriesRaw);
        check(seriesVideo.lines.size() == 3, "series emits 3 grouped lines (4K, 1080P, 720P)");

        Cms.Line line4k = seriesVideo.lines.get(0);
        Cms.Line line1080 = seriesVideo.lines.get(1);
        Cms.Line line720 = seriesVideo.lines.get(2);
        check(
                line4k.name.contains("4K")
                        && line4k.name.contains("DoVi+HDR10")
                        && line4k.name.contains("HEVC"),
                "series line 0 is 4K DoVi+HDR10 HEVC: " + line4k.name);
        check(
                line1080.name.contains("1080P")
                        && line1080.name.contains("H264")
                        && line1080.name.contains("MP4"),
                "series line 1 is 1080P H264 MP4: " + line1080.name);
        check(
                line720.name.contains("720P") && line720.name.contains("TS"),
                "series line 2 is 720P TS: " + line720.name);

        // Verify episode counts & exact MediaSourceId alignment across reversed/partial episodes
        check(line4k.episodes.size() == 3, "4K line has E01, E02, E04 (count == 3)");
        check(line4k.episodes.get(0).url.contains("MediaSourceId=ms_e1_4k"), "4K E01 aligned");
        check(
                line4k.episodes.get(1).url.contains("MediaSourceId=ms_e2_4k"),
                "4K E02 aligned despite reversed server order");
        check(line4k.episodes.get(2).url.contains("MediaSourceId=ms_e4_4k"), "4K E04 aligned");

        check(
                line1080.episodes.size() == 4,
                "1080P line has E01..E04 (count == 4, unified empty VideoRange + SDR)");
        check(
                line1080.episodes.get(0).url.contains("MediaSourceId=ms_e1_1080"),
                "1080P E01 aligned");
        check(
                line1080.episodes.get(1).url.contains("MediaSourceId=ms_e2_1080"),
                "1080P E02 aligned");
        check(
                line1080.episodes.get(2).url.contains("MediaSourceId=ms_e3_1080"),
                "1080P E03 partial aligned");
        check(
                line1080.episodes.get(3).url.contains("MediaSourceId=ms_e4_1080"),
                "1080P E04 aligned");

        check(line720.episodes.size() == 1, "720P line has E04 (count == 1)");
        check(line720.episodes.get(0).url.contains("MediaSourceId=ms_e4_720"), "720P E04 aligned");

        // Verify total preserved variants == 3 + 4 + 1 == 8 (zero dropped!)
        int totalEps = line4k.episodes.size() + line1080.episodes.size() + line720.episodes.size();
        check(totalEps == 8, "zero dropped MediaSources across heterogeneous series");

        // D. In-player cross-line Emby episode matching helpers
        Cms.Episode foundE4In4k = EmbyMediaSourcePicker.findEpisodeByEmbyItemId(line4k, "ep4");
        Cms.Episode foundE4In1080 = EmbyMediaSourcePicker.findEpisodeByEmbyItemId(line1080, "ep4");
        Cms.Episode foundE4In720 = EmbyMediaSourcePicker.findEpisodeByEmbyItemId(line720, "ep4");
        Cms.Episode missingE3In4k = EmbyMediaSourcePicker.findEpisodeByEmbyItemId(line4k, "ep3");
        check(
                foundE4In4k == line4k.episodes.get(2),
                "findEpisodeByEmbyItemId finds ep4 in 4K line");
        check(
                foundE4In1080 == line1080.episodes.get(3),
                "findEpisodeByEmbyItemId finds ep4 in 1080P line");
        check(
                foundE4In720 == line720.episodes.get(0),
                "findEpisodeByEmbyItemId finds ep4 in 720P line");
        check(missingE3In4k == null, "findEpisodeByEmbyItemId returns null when 4K line lacks ep3");

        Object[] lineEp720 =
                EmbyMediaSourcePicker.findLineAndEpisodeForMediaSource(
                        seriesVideo, "ep4", "ms_e4_720");
        check(
                lineEp720 != null
                        && lineEp720[0] == line720
                        && lineEp720[1] == line720.episodes.get(0),
                "findLineAndEpisodeForMediaSource maps (ep4, ms_e4_720) to Line 2 ep4");

        JSONObject playE4 = new JSONObject(engine.player(line1080.name, foundE4In1080.url));
        JSONArray e4Vers = playE4.optJSONArray("_embyVersions");
        check(e4Vers != null && e4Vers.length() == 3, "ep4 player attaches all 3 versions");
        check(
                playE4.optInt("_embyVersionIdx", -1) == 1,
                "ep4 player active version idx == 1 (1080P)");
        check(
                EmbyMediaSourcePicker.allVersionsCoveredByLines(seriesVideo, "ep4", e4Vers),
                "ep4 versions all covered by series lines");

        // E. Legacy "Emby" WatchHistory bookmark migration
        WatchHistory.Entry legacyBmE3 = new WatchHistory.Entry();
        legacyBmE3.site = "emby_site";
        legacyBmE3.id = "ser_multi";
        legacyBmE3.line = "Emby";
        legacyBmE3.episode = "S1E3 第三集";
        legacyBmE3.position = 420_000;
        legacyBmE3.duration = 2_700_000;
        int[] selE3 = TvDetailHost.initialSelection(seriesVideo, legacyBmE3, "", null, false);
        check(
                selE3[0] == 1,
                "legacy 'Emby' bookmark for E03 (1080P-only) auto-selects Line 1 (got "
                        + selE3[0]
                        + ")");
        Cms.Episode resE3 =
                TvDetailHost.resolveActiveEpisode(seriesVideo.lines.get(selE3[0]), legacyBmE3);
        check(
                resE3 != null && "S1E3 第三集".equals(resE3.name),
                "legacy 'Emby' bookmark resolves exact S1E3 episode");
        HistoryResumeMatcher.EpisodeMatch hmE3 =
                HistoryResumeMatcher.matchEpisode(seriesVideo, legacyBmE3);
        check(
                hmE3 != null && hmE3.line == line1080 && hmE3.episode == resE3,
                "HistoryResumeMatcher aligns with TvDetailHost for legacy 'Emby' E03 resume");

        WatchHistory.Entry legacyBmE2 = new WatchHistory.Entry();
        legacyBmE2.site = "emby_site";
        legacyBmE2.id = "ser_multi";
        legacyBmE2.line = "Emby";
        legacyBmE2.episode = "S1E2 第二集";
        int[] selE2 = TvDetailHost.initialSelection(seriesVideo, legacyBmE2, "", null, false);
        check(selE2[0] == 0, "legacy 'Emby' bookmark for E02 keeps default 4K Line 0");
        Cms.Episode resE2 =
                TvDetailHost.resolveActiveEpisode(seriesVideo.lines.get(selE2[0]), legacyBmE2);
        check(
                resE2 != null && "S1E2 第二集".equals(resE2.name),
                "legacy 'Emby' resolves S1E2 on Line 0");

        // Non-Emby bookmark isolation: switching to another non-Emby line must NOT hijack episode
        Cms.Line nonEmbyB = new Cms.Line();
        nonEmbyB.name = "线路B";
        Cms.Episode nb1 = new Cms.Episode();
        nb1.name = "第1集";
        nb1.url = "https://cdn.example/1.m3u8";
        Cms.Episode nb2 = new Cms.Episode();
        nb2.name = "第2集";
        nb2.url = "https://cdn.example/2.m3u8";
        nonEmbyB.episodes.addAll(Arrays.asList(nb1, nb2));
        WatchHistory.Entry nonEmbyBm = new WatchHistory.Entry();
        nonEmbyBm.line = "线路A";
        nonEmbyBm.episode = "第2集";
        check(
                TvDetailHost.resolveActiveEpisode(nonEmbyB, nonEmbyBm) == nb1,
                "non-Emby bookmark isolation preserved");

        // F. Cross-origin redirect rejection
        boolean rejectedRedirect = false;
        try {
            engine.detail("bad_redirect");
        } catch (IOException expected) {
            rejectedRedirect =
                    expected.getMessage() != null && expected.getMessage().contains("重定向");
        }
        check(rejectedRedirect, "cross-origin redirect rejected in EmbyEngine.detail");
    }

    private static void testCodexRound20Regressions() throws Exception {
        String base = "http://127.0.0.1/media/emby";
        Method matchReady =
                TvInPlayerSourceSwitcher.class.getDeclaredMethod(
                        "matchingReadyEpisode",
                        String.class,
                        Cms.Line.class,
                        SeriesScrapeStore.OverrideRecord.class,
                        Cms.Line.class,
                        Cms.Episode.class,
                        SeriesScrapeStore.OverrideRecord.class);
        matchReady.setAccessible(true);

        // 1. P1 Legacy Emby bookmark season+episode strictness:
        //    4K only has S1E2, 1080P has S1E2 + S2E2, legacy bookmark is "S2E2 Second".
        //    Must pick 1080P S2E2 (NEVER S1E2 on 4K!), matching HistoryResumeMatcher.
        JSONObject s1e2_4k =
                new JSONObject()
                        .put("Id", "a")
                        .put("Container", "mkv")
                        .put("Name", "Movie.2160p.mkv")
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        3840, 2160, "hevc", null, null, -1, -1, 0,
                                                        0))
                                        .put(audioStream("aac", null, 6, true, null)));
        JSONObject s1e2_1080 =
                new JSONObject()
                        .put("Id", "b")
                        .put("Container", "mkv")
                        .put("Name", "Movie.1080p.mkv")
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        1920, 1080, "hevc", null, null, -1, -1, 0,
                                                        0))
                                        .put(audioStream("aac", null, 6, true, null)));
        JSONObject s2e2_1080 =
                new JSONObject()
                        .put("Id", "c")
                        .put("Container", "mkv")
                        .put("Name", "Movie.1080p.mkv")
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        1920, 1080, "hevc", null, null, -1, -1, 0,
                                                        0))
                                        .put(audioStream("aac", null, 6, true, null)));
        JSONObject s1e2Item =
                new JSONObject()
                        .put("Id", "s1e2")
                        .put("Name", "S1E2 First")
                        .put("MediaSources", new JSONArray().put(s1e2_4k).put(s1e2_1080));
        JSONObject s2e2Item =
                new JSONObject()
                        .put("Id", "s2e2")
                        .put("Name", "S2E2 Second")
                        .put("MediaSources", new JSONArray().put(s2e2_1080));
        List<EmbyMediaSourcePicker.BuiltLine> multiSeasonLines =
                EmbyMediaSourcePicker.buildDetailLines(
                        true,
                        Arrays.asList(
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "s1e2",
                                        "S1E2 First",
                                        EmbyMediaSourcePicker.extractVariants(s1e2Item, base)),
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "s2e2",
                                        "S2E2 Second",
                                        EmbyMediaSourcePicker.extractVariants(s2e2Item, base))));
        String[] msEnc = EmbyMediaSourcePicker.encodePlayFromAndUrl(multiSeasonLines);
        Cms.Video multiSeasonVideo =
                parseVideoFromDetailJson(
                        new JSONObject()
                                .put(
                                        "list",
                                        new JSONArray()
                                                .put(
                                                        new JSONObject()
                                                                .put("vod_id", "show")
                                                                .put("vod_name", "Series")
                                                                .put("vod_play_from", msEnc[0])
                                                                .put("vod_play_url", msEnc[1])))
                                .toString());
        WatchHistory.Entry bmS2E2 = new WatchHistory.Entry();
        bmS2E2.line = "Emby";
        bmS2E2.episode = "S2E2 Second";
        bmS2E2.position = 420_000;
        bmS2E2.duration = 2_700_000;
        bmS2E2.id = "show";
        int[] selS2E2 = TvDetailHost.initialSelection(multiSeasonVideo, bmS2E2, "", null, false);
        check(selS2E2[0] == 1, "legacy Emby bookmark S2E2 picks 1080P Line 1 instead of 4K S1E2");
        Cms.Episode detailS2E2 =
                TvDetailHost.resolveActiveEpisode(multiSeasonVideo.lines.get(selS2E2[0]), bmS2E2);
        Cms.Episode histS2E2 = HistoryResumeMatcher.matchEpisode(multiSeasonVideo, bmS2E2).episode;
        check(
                detailS2E2 != null
                        && "s2e2".equals(EmbyEngine.extractEmbyItemAndSourceId(detailS2E2.url)[0]),
                "legacy Emby bookmark S2E2 resolves s2e2 in detail");
        check(
                histS2E2 != null
                        && "s2e2".equals(EmbyEngine.extractEmbyItemAndSourceId(histS2E2.url)[0]),
                "legacy Emby bookmark S2E2 resolves s2e2 in HistoryResumeMatcher");

        // Also verify renamed S2E2 (exact name miss -> season+ep fallback still rejects S1E2!)
        WatchHistory.Entry bmS2E2Renamed = new WatchHistory.Entry();
        bmS2E2Renamed.line = "Emby";
        bmS2E2Renamed.episode = "S2E2 Old Title";
        int[] selS2E2Renamed =
                TvDetailHost.initialSelection(multiSeasonVideo, bmS2E2Renamed, "", null, false);
        check(
                selS2E2Renamed[0] == 1,
                "renamed legacy Emby bookmark S2E2 still rejects S1E2 and selects 1080P Line 1");
        check(
                "s2e2"
                        .equals(
                                EmbyEngine.extractEmbyItemAndSourceId(
                                        TvDetailHost.resolveActiveEpisode(
                                                        multiSeasonVideo.lines.get(1),
                                                        bmS2E2Renamed)
                                                .url)[0]),
                "renamed legacy Emby bookmark S2E2 resolves s2e2 by season+ep");
        // S0E2 Special must never match S1E2
        check(
                EmbyMediaSourcePicker.extractEmbySeasonNumber("S0E2 Special") == 0
                        && EmbyMediaSourcePicker.seasonsConflict(0, 1),
                "S0 special season conflicts with S1");

        // 2. P1 Strict ItemId switching for unnumbered Emby episodes (Pilot / Finale):
        //    1080P has [Pilot, Finale], 4K only has [Pilot]. Switching from Finale to 4K MUST
        //    return null (keep current playback, NEVER fall back to Pilot with Finale's
        // resumePos!).
        JSONObject pilotItem =
                new JSONObject()
                        .put("Id", "pilot")
                        .put("Name", "Pilot")
                        .put("MediaSources", new JSONArray().put(s1e2_4k).put(s1e2_1080));
        JSONObject finaleItem =
                new JSONObject()
                        .put("Id", "finale")
                        .put("Name", "Finale")
                        .put("MediaSources", new JSONArray().put(s2e2_1080));
        String[] unEnc =
                EmbyMediaSourcePicker.encodePlayFromAndUrl(
                        EmbyMediaSourcePicker.buildDetailLines(
                                true,
                                Arrays.asList(
                                        new EmbyMediaSourcePicker.EpisodeRecord(
                                                "pilot",
                                                "Pilot",
                                                EmbyMediaSourcePicker.extractVariants(
                                                        pilotItem, base)),
                                        new EmbyMediaSourcePicker.EpisodeRecord(
                                                "finale",
                                                "Finale",
                                                EmbyMediaSourcePicker.extractVariants(
                                                        finaleItem, base)))));
        Cms.Video unnumberedVideo =
                parseVideoFromDetailJson(
                        new JSONObject()
                                .put(
                                        "list",
                                        new JSONArray()
                                                .put(
                                                        new JSONObject()
                                                                .put("vod_id", "un")
                                                                .put("vod_name", "Series")
                                                                .put("vod_play_from", unEnc[0])
                                                                .put("vod_play_url", unEnc[1])))
                                .toString());
        Cms.Line un4k = unnumberedVideo.lines.get(0);
        Cms.Line un1080 = unnumberedVideo.lines.get(1);
        Cms.Episode finaleEp = un1080.episodes.get(1);
        check(
                EmbyMediaSourcePicker.findEpisodeByEmbyItemId(un4k, "finale") == null,
                "findEpisodeByEmbyItemId returns null for missing unnumbered Finale on 4K");
        Object fallbackOnMissing =
                matchReady.invoke(null, "Series", un4k, null, un1080, finaleEp, null);
        check(
                fallbackOnMissing == null,
                "TvInPlayerSourceSwitcher.matchingReadyEpisode returns null for same-Emby missing unnumbered Finale (never jumps to Pilot)");

        // Cross-Emby-server switch (different Emby server origin) MUST still match by episode
        // number
        Cms.Line otherEmbyServer = new Cms.Line();
        otherEmbyServer.name = "Emby";
        Cms.Episode otherS1E2 = new Cms.Episode();
        otherS1E2.name = "S1E2 First";
        otherS1E2.url =
                "http://other-emby.example:8096/emby/Videos/xyz999/stream?Static=true&MediaSourceId=ms999";
        otherEmbyServer.episodes.add(otherS1E2);
        check(
                !EmbyMediaSourcePicker.isSameEmbyServerLine(
                        multiSeasonVideo.lines.get(0).episodes.get(0).url, otherEmbyServer),
                "different Emby server is NOT treated as same-Emby-server switch");
        Object crossEmbyHit =
                matchReady.invoke(
                        null,
                        "Series",
                        otherEmbyServer,
                        null,
                        multiSeasonVideo.lines.get(0),
                        multiSeasonVideo.lines.get(0).episodes.get(0),
                        null);
        check(crossEmbyHit == otherS1E2, "cross-Emby-server matching still matches S1E2");

        // 3. P1 Missing-episode prev/next/auto-next/boundary/repeat stepping across full series:
        //    4K has [e1, e2, e4], 1080P has [e1, e2, e3, e4].
        JSONObject e1 =
                new JSONObject()
                        .put("Id", "e1")
                        .put("Name", "S1E1 A")
                        .put("MediaSources", new JSONArray().put(s1e2_4k).put(s1e2_1080));
        JSONObject e2 =
                new JSONObject()
                        .put("Id", "e2")
                        .put("Name", "S1E2 B")
                        .put("MediaSources", new JSONArray().put(s1e2_4k).put(s1e2_1080));
        JSONObject e3 =
                new JSONObject()
                        .put("Id", "e3")
                        .put("Name", "S1E3 C")
                        .put("MediaSources", new JSONArray().put(s1e2_1080));
        JSONObject e4 =
                new JSONObject()
                        .put("Id", "e4")
                        .put("Name", "S1E4 D")
                        .put("MediaSources", new JSONArray().put(s1e2_4k).put(s1e2_1080));
        String[] spEnc =
                EmbyMediaSourcePicker.encodePlayFromAndUrl(
                        EmbyMediaSourcePicker.buildDetailLines(
                                true,
                                Arrays.asList(
                                        new EmbyMediaSourcePicker.EpisodeRecord(
                                                "e1",
                                                "S1E1 A",
                                                EmbyMediaSourcePicker.extractVariants(e1, base)),
                                        new EmbyMediaSourcePicker.EpisodeRecord(
                                                "e2",
                                                "S1E2 B",
                                                EmbyMediaSourcePicker.extractVariants(e2, base)),
                                        new EmbyMediaSourcePicker.EpisodeRecord(
                                                "e3",
                                                "S1E3 C",
                                                EmbyMediaSourcePicker.extractVariants(e3, base)),
                                        new EmbyMediaSourcePicker.EpisodeRecord(
                                                "e4",
                                                "S1E4 D",
                                                EmbyMediaSourcePicker.extractVariants(e4, base)))));
        Cms.Video sparse =
                parseVideoFromDetailJson(
                        new JSONObject()
                                .put(
                                        "list",
                                        new JSONArray()
                                                .put(
                                                        new JSONObject()
                                                                .put("vod_id", "sparse")
                                                                .put("vod_name", "Sparse")
                                                                .put("vod_play_from", spEnc[0])
                                                                .put("vod_play_url", spEnc[1])))
                                .toString());
        Cms.Line sp4k = sparse.lines.get(0);
        Cms.Line sp1080 = sparse.lines.get(1);
        // Next from 4K e2 -> 1080P e3 (NOT 4K e4!)
        EmbyMediaSourcePicker.AdjacentTarget nextAfterE2 =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        sparse, sp4k, sp4k.episodes.get(1), 1, false);
        check(
                nextAfterE2 != null
                        && nextAfterE2.line == sp1080
                        && nextAfterE2.switchedLine
                        && "e3"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                nextAfterE2.episode.url)[0]),
                "next after 4K e2 falls back to 1080P e3 without skipping");
        // Previous from 4K e4 -> 1080P e3 (NOT 4K e2!)
        EmbyMediaSourcePicker.AdjacentTarget prevBeforeE4 =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        sparse, sp4k, sp4k.episodes.get(2), -1, false);
        check(
                prevBeforeE4 != null
                        && prevBeforeE4.line == sp1080
                        && prevBeforeE4.switchedLine
                        && "e3"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                prevBeforeE4.episode.url)[0]),
                "previous before 4K e4 falls back to 1080P e3 without skipping backwards");
        // Next from 4K e1 -> stays on 4K e2 (no unnecessary version switch)
        EmbyMediaSourcePicker.AdjacentTarget nextAfterE1 =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        sparse, sp4k, sp4k.episodes.get(0), 1, false);
        check(
                nextAfterE1 != null
                        && nextAfterE1.line == sp4k
                        && !nextAfterE1.switchedLine
                        && "e2"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                nextAfterE1.episode.url)[0]),
                "next after 4K e1 stays on 4K e2");
        // End boundary (4K e4, repeatList=false) -> null; Start boundary (4K e1, dir=-1) -> null
        check(
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                                sparse, sp4k, sp4k.episodes.get(2), 1, false)
                        == null,
                "end of series returns null when repeatList=false");
        check(
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                                sparse, sp4k, sp4k.episodes.get(0), -1, false)
                        == null,
                "start of series returns null when repeatList=false");
        // Repeat list mode wraps e4 -> e1 on 4K
        EmbyMediaSourcePicker.AdjacentTarget wrapped =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        sparse, sp4k, sp4k.episodes.get(2), 1, true);
        check(
                wrapped != null
                        && wrapped.line == sp4k
                        && "e1"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(wrapped.episode.url)[
                                                0]),
                "repeatList wraps e4 back to e1 on 4K");

        // 4. P2 Series-wide unified grouping:
        //    E1 has AAC + AC3, E2 has only AAC -> 2 logical lines with AAC continuous [ep1, ep2]!
        JSONObject vAac =
                new JSONObject()
                        .put("Id", "n")
                        .put("Container", "mkv")
                        .put("Name", "Movie.1080p.mkv")
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        1920, 1080, "hevc", null, null, -1, -1, 0,
                                                        0))
                                        .put(audioStream("aac", null, 6, true, null)));
        JSONObject vAc3 =
                new JSONObject()
                        .put("Id", "o")
                        .put("Container", "mkv")
                        .put("Name", "Movie.1080p.mkv")
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        1920, 1080, "hevc", null, null, -1, -1, 0,
                                                        0))
                                        .put(audioStream("ac3", null, 6, true, null)));
        JSONObject vAac2 =
                new JSONObject()
                        .put("Id", "p")
                        .put("Container", "mkv")
                        .put("Name", "Movie.1080p.mkv")
                        .put(
                                "MediaStreams",
                                new JSONArray()
                                        .put(
                                                videoStream(
                                                        1920, 1080, "hevc", null, null, -1, -1, 0,
                                                        0))
                                        .put(audioStream("aac", null, 6, true, null)));
        JSONObject colEp1 =
                new JSONObject()
                        .put("Id", "ep1")
                        .put("Name", "S1E1 A")
                        .put("MediaSources", new JSONArray().put(vAac).put(vAc3));
        JSONObject colEp2 =
                new JSONObject()
                        .put("Id", "ep2")
                        .put("Name", "S1E2 B")
                        .put("MediaSources", new JSONArray().put(vAac2));
        List<EmbyMediaSourcePicker.BuiltLine> unifiedAudioLines =
                EmbyMediaSourcePicker.buildDetailLines(
                        true,
                        Arrays.asList(
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "ep1",
                                        "S1E1 A",
                                        EmbyMediaSourcePicker.extractVariants(colEp1, base)),
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "ep2",
                                        "S1E2 B",
                                        EmbyMediaSourcePicker.extractVariants(colEp2, base))));
        check(
                unifiedAudioLines.size() == 2,
                "E1(AAC+AC3) + E2(AAC) unifies into 2 logical lines (got "
                        + unifiedAudioLines.size()
                        + ")");
        check(
                unifiedAudioLines.get(0).name.contains("AAC")
                        && unifiedAudioLines.get(0).encodedEpisodes.size() == 2,
                "AAC line spans both ep1 and ep2 continuously: " + unifiedAudioLines.get(0).name);
        check(
                unifiedAudioLines.get(1).name.contains("AC3")
                        && unifiedAudioLines.get(1).encodedEpisodes.size() == 1,
                "AC3 line contains ep1 cleanly: " + unifiedAudioLines.get(1).name);

        // Also test late collision (E1 has only AAC, E2 has AAC + AC3) -> still 2 continuous lines!
        List<EmbyMediaSourcePicker.BuiltLine> lateCollisionLines =
                EmbyMediaSourcePicker.buildDetailLines(
                        true,
                        Arrays.asList(
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "ep2",
                                        "S1E1 A",
                                        EmbyMediaSourcePicker.extractVariants(colEp2, base)),
                                new EmbyMediaSourcePicker.EpisodeRecord(
                                        "ep1",
                                        "S1E2 B",
                                        EmbyMediaSourcePicker.extractVariants(colEp1, base))));
        check(
                lateCollisionLines.size() == 2
                        && lateCollisionLines.get(0).encodedEpisodes.size() == 2
                        && lateCollisionLines.get(1).encodedEpisodes.size() == 1,
                "late collision on E2 still keeps AAC continuous across E1+E2 in 2 lines");
    }

    private static void testCodexRound21UnnumberedServerOrder(String baseUrl) throws Exception {
        JSONObject session =
                new JSONObject()
                        .put("base", baseUrl)
                        .put("bareRoot", false)
                        .put("user", "u1")
                        .put("token", "fixture-token")
                        .put("device", "tv-test-device");
        EmbyEngine engine = new EmbyEngine("emby://account/test_order", session);

        // 1. Unnumbered server order [pilot, middle, finale] where 4K=[pilot, finale],
        // 1080P=[pilot, middle]
        String bareRaw = engine.detail("bareorder");
        Cms.Video bare = parseVideoFromDetailJson(bareRaw);
        check(
                bare.embyItemOrder.equals(Arrays.asList("pilot", "middle", "finale")),
                "P1.4 bareorder preserves authoritative server ItemId order [pilot, middle, finale]");
        Cms.Line bare4k = bare.lines.get(0);
        Cms.Line bare1080 = bare.lines.get(1);
        check(
                bare4k.episodes.size() == 2 && bare1080.episodes.size() == 2,
                "P1.4 bareorder splits into 4K(2) and 1080P(2)");

        // Forward from 4K pilot -> MUST hit 1080P middle (NOT 4K finale!)
        EmbyMediaSourcePicker.AdjacentTarget nextFromPilot =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        bare, bare4k, bare4k.episodes.get(0), 1, false);
        check(
                nextFromPilot != null
                        && nextFromPilot.line == bare1080
                        && nextFromPilot.switchedLine
                        && "middle"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                nextFromPilot.episode.url)[0]),
                "P1.4 unnumbered next from 4K pilot hits 1080P middle");

        // Forward from 1080P middle -> MUST hit 4K finale
        EmbyMediaSourcePicker.AdjacentTarget nextFromMiddle =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        bare, bare1080, bare1080.episodes.get(1), 1, false);
        check(
                nextFromMiddle != null
                        && nextFromMiddle.line == bare4k
                        && nextFromMiddle.switchedLine
                        && "finale"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                nextFromMiddle.episode.url)[0]),
                "P1.4 unnumbered next from 1080P middle hits 4K finale");

        // Backward from 4K finale -> MUST hit 1080P middle (NOT 4K pilot!)
        EmbyMediaSourcePicker.AdjacentTarget prevFromFinale =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        bare, bare4k, bare4k.episodes.get(1), -1, false);
        check(
                prevFromFinale != null
                        && prevFromFinale.line == bare1080
                        && prevFromFinale.switchedLine
                        && "middle"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                prevFromFinale.episode.url)[0]),
                "P1.4 unnumbered previous from 4K finale hits 1080P middle");

        // Backward from 1080P middle -> stays on 1080P pilot
        EmbyMediaSourcePicker.AdjacentTarget prevFromMiddle =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        bare, bare1080, bare1080.episodes.get(1), -1, false);
        check(
                prevFromMiddle != null
                        && prevFromMiddle.line == bare1080
                        && !prevFromMiddle.switchedLine
                        && "pilot"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                prevFromMiddle.episode.url)[0]),
                "P1.4 unnumbered previous from 1080P middle stays on 1080P pilot");

        // Same-episode version switch on missing target MUST return null (never substitute finale
        // at index 1!)
        check(
                EmbyMediaSourcePicker.findEpisodeByEmbyItemId(bare4k, "middle") == null
                        && EmbyMediaSourcePicker.findEpisodeByEmbyItemId(bare1080, "finale")
                                == null,
                "P1.4 same-episode version switch strictly matches ItemId without index substitution");

        // DetailCache round-trip preserves marco_emby_item_order across cache reads
        DetailCache cache = new DetailCache();
        cache.put("emby:bareorder", bareRaw);
        Cms.Video cachedBare = parseVideoFromDetailJson(cache.get("emby:bareorder"));
        EmbyMediaSourcePicker.AdjacentTarget cachedNext =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        cachedBare,
                        cachedBare.lines.get(0),
                        cachedBare.lines.get(0).episodes.get(0),
                        1,
                        false);
        check(
                cachedBare.embyItemOrder.equals(Arrays.asList("pilot", "middle", "finale"))
                        && cachedNext != null
                        && "middle"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                cachedNext.episode.url)[0]),
                "P1.4 DetailCache round-trip preserves authoritative server ItemId order");

        // 2. Numbered server order [npilot, nmiddle, nfinale]
        Cms.Video numbered = parseVideoFromDetailJson(engine.detail("numberorder"));
        EmbyMediaSourcePicker.AdjacentTarget numNext =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        numbered,
                        numbered.lines.get(0),
                        numbered.lines.get(0).episodes.get(0),
                        1,
                        false);
        EmbyMediaSourcePicker.AdjacentTarget numPrev =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        numbered,
                        numbered.lines.get(0),
                        numbered.lines.get(0).episodes.get(1),
                        -1,
                        false);
        check(
                numNext != null
                        && numPrev != null
                        && "nmiddle"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(numNext.episode.url)[
                                                0])
                        && "nmiddle"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(numPrev.episode.url)[
                                                0]),
                "P1.4 numbered sparse order hits nmiddle in both forward and backward directions");

        // 3. Cross-page unnumbered order [mp1, mp2, mp3, mp4, mp5] across 3 paginated fetches
        Cms.Video multiPage = parseVideoFromDetailJson(engine.detail("multipage_bare"));
        check(
                multiPage.embyItemOrder.equals(Arrays.asList("mp1", "mp2", "mp3", "mp4", "mp5")),
                "P1.4 cross-page pagination preserves full server order across 3 pages");
        Cms.Line mp4k = multiPage.lines.get(0);
        Cms.Line mp1080 = multiPage.lines.get(1);
        EmbyMediaSourcePicker.AdjacentTarget mp2Next =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        multiPage, mp4k, mp4k.episodes.get(1), 1, false);
        EmbyMediaSourcePicker.AdjacentTarget mp4Prev =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        multiPage, mp4k, mp4k.episodes.get(2), -1, false);
        EmbyMediaSourcePicker.AdjacentTarget mp4Next =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        multiPage, mp4k, mp4k.episodes.get(2), 1, false);
        check(
                mp2Next != null
                        && "mp3"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(mp2Next.episode.url)[
                                                0])
                        && mp4Prev != null
                        && "mp3"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(mp4Prev.episode.url)[
                                                0])
                        && mp4Next != null
                        && mp4Next.line == mp1080
                        && "mp5"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(mp4Next.episode.url)[
                                                0]),
                "P1.4 cross-page unnumbered stepping traverses mp2->mp3, mp4->mp3, mp4->mp5 cleanly");

        // 4. Cross-season sparse order [cs_s1e2 -> cs_s2e1 -> cs_s2e2]
        Cms.Video crossSeason = parseVideoFromDetailJson(engine.detail("crossseason_bare"));
        Cms.Line cs4k = crossSeason.lines.get(0);
        EmbyMediaSourcePicker.AdjacentTarget csNext =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        crossSeason, cs4k, cs4k.episodes.get(0), 1, false);
        EmbyMediaSourcePicker.AdjacentTarget csPrev =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        crossSeason, cs4k, cs4k.episodes.get(1), -1, false);
        check(
                csNext != null
                        && "cs_s2e1"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(csNext.episode.url)[
                                                0])
                        && csPrev != null
                        && "cs_s2e1"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(csPrev.episode.url)[
                                                0]),
                "P1.4 cross-season sparse stepping hits S2E1 from both S1E2(+1) and S2E2(-1)");

        // 5. Legacy cache compatibility: JSON lacking marco_emby_item_order still falls back
        // cleanly
        JSONObject legacyRoot = new JSONObject(engine.detail("numberorder"));
        legacyRoot.getJSONArray("list").getJSONObject(0).remove("marco_emby_item_order");
        Cms.Video legacyVideo = parseVideoFromDetailJson(legacyRoot.toString());
        EmbyMediaSourcePicker.AdjacentTarget legacyNext =
                EmbyMediaSourcePicker.resolveAdjacentEmbyEpisode(
                        legacyVideo,
                        legacyVideo.lines.get(0),
                        legacyVideo.lines.get(0).episodes.get(0),
                        1,
                        false);
        check(
                legacyVideo.embyItemOrder.isEmpty()
                        && legacyNext != null
                        && "nmiddle"
                                .equals(
                                        EmbyEngine.extractEmbyItemAndSourceId(
                                                legacyNext.episode.url)[0]),
                "P1.4 legacy cached JSON without marco_emby_item_order stays backward-compatible");
    }

    public static void main(String[] args) throws Exception {
        testUnitExtractionAndGrouping();
        testCodexRound20Regressions();
        testEndToEndHttpEmbyEngine(args[0]);
        testCodexRound21UnnumberedServerOrder(args[0]);
        System.out.println("PASS EmbyMultiVersionChecks (" + passed + " checks)");
    }
}
