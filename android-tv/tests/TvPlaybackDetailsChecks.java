package com.pilipala.marcomovie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

public final class TvPlaybackDetailsChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) {
            throw new AssertionError("FAILED: " + label);
        }
        passed++;
    }

    private static TvPlaybackTelemetry.Row findRow(TvPlaybackTelemetry.Card card, String label) {
        if (card == null) return null;
        for (TvPlaybackTelemetry.Row r : card.rows) {
            if (label.equals(r.label)) return r;
        }
        return null;
    }

    private static String readTvSource(String filename) throws Exception {
        return new String(
                Files.readAllBytes(
                        Paths.get("android-tv/src/main/java/com/pilipala/marcomovie/" + filename)),
                StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        checkExoHdrTrueHdSnapshot();
        checkMpvDolbyVisionAndDrops();
        checkZeroFabricationOnEmptyOrSystem();
        checkPureHelpers();
        check4kDisplayOutputAndModeSelection();
        checkWiringAndStyleInvariants();
        System.out.println("TvPlaybackDetailsChecks: " + passed + " checks passed.");
    }

    private static void checkExoHdrTrueHdSnapshot() throws Exception {
        JSONObject raw = new JSONObject();
        raw.put("engine", "exo");
        raw.put("engine_label", "Exo (Media3 1.10)");
        raw.put("playing", true);
        raw.put("speed", 1.0);
        raw.put("width", 3840);
        raw.put("height", 2160);
        raw.put("video_mime", "video/hevc");
        raw.put("video_codecs", "hev1.2.4.L150");
        raw.put("frame_rate", 23.976024);
        raw.put("video_bitrate", 42_700_000L);
        raw.put("color_space", TvPlaybackTelemetry.COLOR_SPACE_BT2020);
        raw.put("color_transfer", TvPlaybackTelemetry.COLOR_TRANSFER_ST2084);
        raw.put("color_range", TvPlaybackTelemetry.COLOR_RANGE_LIMITED);
        raw.put("luma_bitdepth", 10);
        raw.put("hdr", true);
        raw.put("video_decoder", "OMX.amlogic.hevc.decoder.awesome");
        raw.put("video_decoder_software", false);
        raw.put("video_rendered", 14200);
        raw.put("video_dropped", 0);
        raw.put("video_processing_offset_ms", 4.2);
        raw.put("first_frame_ms", 380L);
        raw.put("audio_mime", "audio/true-hd");
        raw.put("audio_channels", 8);
        raw.put("audio_sample_rate", 192000);
        raw.put("audio_bitrate", 5_100_000L);
        raw.put("audio_decoder", "");
        raw.put("audio_track_encoding", TvPlaybackTelemetry.ENCODING_DOLBY_TRUEHD);
        raw.put("audio_track_sample_rate", 192000);
        raw.put("audio_track_channels", 8);
        raw.put("buffered_duration_ms", 24_600L);
        raw.put("buffer_allocated_bytes", 192L * 1024L * 1024L);
        raw.put("buffer_target_bytes", 192L * 1024L * 1024L);
        raw.put("container_mime", "video/x-matroska");
        raw.put("media_url", "https://cdn.example.com/movie.mkv");

        TvPlaybackTelemetry.HostContext host = new TvPlaybackTelemetry.HostContext();
        host.mediaTitle = "测试4K影片";
        host.mediaSubtitle = "第1集";
        host.surfaceIsSurfaceView = true;
        host.displayWidth = 3840;
        host.displayHeight = 2160;
        host.displayRefreshHz = 60.0f;
        host.displaySupportedHdrTypes =
                new int[] {TvPlaybackTelemetry.HDR_TYPE_HDR10, TvPlaybackTelemetry.HDR_TYPE_HLG};
        host.measuredRenderedFps = 23.98;
        host.networkBytesPerSec = Math.round(6.2 * 1024 * 1024);
        host.appPssBytes = 514L * 1024L * 1024L;
        host.systemAvailMemBytes = Math.round(1.06 * 1024 * 1024 * 1024);

        TvPlaybackTelemetry.Snapshot snap = TvPlaybackTelemetry.buildSnapshot(raw, host);
        check("EXO · Media3".equals(snap.engineBadge), "Exo engine badge");
        check(snap.playing && "实时采样".equals(snap.liveStateLabel), "Playing live state");
        check(snap.cards.size() == 4, "Exactly 4 Bento cards");

        // Header KPI pills: total bitrate 47.8 Mbps, live FPS, network speed.
        check(
                snap.liveMetrics.size() == 3
                        && "47.8 Mbps".equals(snap.liveMetrics.get(0).value)
                        && "23.98 fps".equals(snap.liveMetrics.get(1).value)
                        && "6.2 MB/s".equals(snap.liveMetrics.get(2).value),
                "Header live KPI metrics accurate without fabrication");

        TvPlaybackTelemetry.Card video = snap.findCard(TvPlaybackTelemetry.CARD_VIDEO);
        check("3840 × 2160 · 16:9".equals(findRow(video, "分辨率").value), "Video resolution");
        check("HEVC (H.265) · 10-bit".equals(findRow(video, "编码位深").value), "Video codec + 10-bit");
        check("HDR10".equals(findRow(video, "动态范围").value), "HDR10 dynamic range");
        check(
                "BT.2020 · PQ (ST.2084) · Limited".equals(findRow(video, "色域曲线").value),
                "BT.2020 PQ colorimetry");
        check("HDR10 直通".equals(findRow(video, "HDR 管线").value), "HDR10 passthrough pipeline");

        TvPlaybackTelemetry.Card render = snap.findCard(TvPlaybackTelemetry.CARD_RENDER);
        check("23.98 / 23.976 fps".equals(findRow(render, "视频帧率").value), "Measured + source FPS");
        check("60.00 Hz".equals(findRow(render, "屏幕刷新").value), "Display refresh rate");
        check(
                "4K@60Hz · 支持 HDR10/HLG".equals(findRow(render, "电视输出").value),
                "TV display output mode and HDR caps");
        TvPlaybackTelemetry.Row dropRow = findRow(render, "丢帧统计");
        check(
                dropRow != null
                        && dropRow.value.contains("丢帧 0")
                        && dropRow.value.contains("14,200")
                        && dropRow.tone == TvPlaybackTelemetry.TONE_GOOD,
                "Dropped frame stats healthy tone");
        check("+4.2 ms".equals(findRow(render, "帧时序偏差").value), "Exo frame timing offset");
        check(
                "硬解 · OMX.amlogic.hevc.decoder.awesome".equals(findRow(render, "解码模式").value),
                "Hardware video decoder name");
        check("380 ms".equals(findRow(render, "首帧耗时").value), "First frame latency");

        TvPlaybackTelemetry.Card audio = snap.findCard(TvPlaybackTelemetry.CARD_AUDIO);
        check(
                "Dolby TrueHD · 7.1 · 192 kHz · 5.1 Mbps".equals(findRow(audio, "源音轨").value),
                "Source TrueHD audio parameters");
        check(
                "源码直通 (TrueHD) · 192 kHz".equals(findRow(audio, "实际输出").value)
                        && findRow(audio, "实际输出").tone == TvPlaybackTelemetry.TONE_GOOD,
                "Actual bitstream passthrough output");
        check("直出（源码透传，绕过音效）".equals(findRow(audio, "声场后处理").value), "Passthrough bypasses DSP");

        TvPlaybackTelemetry.Card sys = snap.findCard(TvPlaybackTelemetry.CARD_SYSTEM);
        check("内存 · 24.6s · 192 / 192 MiB".equals(findRow(sys, "缓冲余量").value), "Buffer headroom");
        check("6.2 MB/s".equals(findRow(sys, "实时速率").value), "Live network speed");
        check(
                "应用 514 MB · 系统剩余 1.06 GB".equals(findRow(sys, "内存占用").value),
                "Real PSS + system avail RAM");
        check("MKV · HTTPS".equals(findRow(sys, "封装传输").value), "Container and transport");
    }

    private static void checkMpvDolbyVisionAndDrops() throws Exception {
        JSONObject raw = new JSONObject();
        raw.put("engine", "mpv");
        raw.put("engine_label", "MPV (libmpv)");
        raw.put("playing", true);
        raw.put("vo", "gpu-next");
        raw.put("hwdec_current", "mediacodec");
        raw.put("width", 3840);
        raw.put("height", 2160);
        raw.put("video_mime", "hevc");
        raw.put("dv_profile", 5);
        raw.put("dv5_gl_tonemap", true);
        raw.put("anime4k", true);
        raw.put("mpv_pixelformat", "p010");
        raw.put("mpv_primaries", "bt.2020");
        raw.put("mpv_gamma", "pq");
        raw.put("mpv_colorlevels", "limited");
        raw.put("mpv_vo_dropped", 51);
        raw.put("mpv_decoder_dropped", 0);
        raw.put("avsync_ms", 0.02);
        raw.put("frame_rate", 23.976);
        raw.put("measured_fps", 23.98);
        raw.put("audio_mime", "eac3");
        raw.put("audio_hr_channels", "5.1");
        raw.put("audio_sample_rate", 48000);
        raw.put("mpv_current_ao", "audiotrack");
        raw.put("mpv_audio_out_format", "float");
        raw.put("audio_track_sample_rate", 48000);
        raw.put("mpv_audio_out_hr_channels", "stereo");
        raw.put("buffered_duration_ms", 18_500L);
        raw.put("buffer_allocated_bytes", 42L * 1024L * 1024L);
        raw.put("buffer_target_bytes", 96L * 1024L * 1024L);
        raw.put("file_loaded_ms", 410L);
        raw.put("media_url", "file:///storage/emulated/0/Movies/sample.mkv");

        TvPlaybackTelemetry.HostContext host = new TvPlaybackTelemetry.HostContext();
        host.localMedia = true;
        host.surfaceIsSurfaceView = true;

        TvPlaybackTelemetry.Snapshot snap = TvPlaybackTelemetry.buildSnapshot(raw, host);
        check("MPV · gpu-next".equals(snap.engineBadge), "MPV engine badge");

        TvPlaybackTelemetry.Card video = snap.findCard(TvPlaybackTelemetry.CARD_VIDEO);
        check("HEVC (H.265) · 10-bit".equals(findRow(video, "编码位深").value), "MPV p010 -> 10-bit");
        check("Dolby Vision P5".equals(findRow(video, "动态范围").value), "MPV DV P5 dynamic range");
        check(
                "DV P5 · GLSL 实时映射 → SDR".equals(findRow(video, "杜比管线").value),
                "MPV DV5 GLSL tone mapping pipeline");
        check(
                "Anime4K CNN x2 超分".equals(findRow(video, "画面后处理").value),
                "MPV Anime4K filter indicator");

        TvPlaybackTelemetry.Card render = snap.findCard(TvPlaybackTelemetry.CARD_RENDER);
        TvPlaybackTelemetry.Row dropRow = findRow(render, "丢帧统计");
        check(
                dropRow != null
                        && "VO 51 · 解码 0".equals(dropRow.value)
                        && dropRow.tone == TvPlaybackTelemetry.TONE_ALERT,
                "MPV VO/decoder drops highlighted as alert when > 10");
        TvPlaybackTelemetry.Row syncRow = findRow(render, "音画同步");
        check(
                syncRow != null
                        && "+0.0 ms".equals(syncRow.value)
                        && syncRow.tone == TvPlaybackTelemetry.TONE_GOOD,
                "MPV real avsync shown in ms");
        check(
                "硬解 · 零拷贝 (mediacodec)".equals(findRow(render, "解码模式").value),
                "MPV zero-copy mediacodec decode label");
        check(
                "gpu-next (libplacebo) · SurfaceView（保真）".equals(findRow(render, "渲染管线").value),
                "MPV gpu-next render pipeline");

        TvPlaybackTelemetry.Card sys = snap.findCard(TvPlaybackTelemetry.CARD_SYSTEM);
        check("本地文件读取".equals(findRow(sys, "实时速率").value), "Local file omits fake net speed");
    }

    private static void checkZeroFabricationOnEmptyOrSystem() throws Exception {
        // 1. Completely empty / uninitialized state must NEVER fabricate bitrate, fps, bit depth,
        // HDR, or audio.
        TvPlaybackTelemetry.Snapshot empty =
                TvPlaybackTelemetry.buildSnapshot(
                        new JSONObject(), new TvPlaybackTelemetry.HostContext());
        check(empty.liveMetrics.isEmpty(), "Empty telemetry emits zero fake live KPI pills");
        check(empty.specBadges.isEmpty(), "Empty telemetry emits zero fake spec badges");
        TvPlaybackTelemetry.Card emptyVideo = empty.findCard(TvPlaybackTelemetry.CARD_VIDEO);
        check(findRow(emptyVideo, "分辨率") == null, "No fake resolution when dimensions are 0");
        check(findRow(emptyVideo, "编码位深") == null, "No fake bit depth when codec unknown");
        check(findRow(emptyVideo, "动态范围") == null, "No fake HDR/SDR when color info missing");
        check(findRow(emptyVideo, "视频码率") == null, "No fake bitrate when unknown");

        // 2. SystemPlayer with partial metadata must honestly omit unsupported fields.
        JSONObject sysRaw = new JSONObject();
        sysRaw.put("engine", "system");
        sysRaw.put("engine_label", "Android 系统播放器");
        sysRaw.put("playing", true);
        sysRaw.put("width", 1920);
        sysRaw.put("height", 1080);
        sysRaw.put("video_mime", "video/avc");
        sysRaw.put("buffered_percent", 64);

        TvPlaybackTelemetry.Snapshot sysSnap =
                TvPlaybackTelemetry.buildSnapshot(sysRaw, new TvPlaybackTelemetry.HostContext());
        TvPlaybackTelemetry.Card sysVideo = sysSnap.findCard(TvPlaybackTelemetry.CARD_VIDEO);
        check(
                "AVC (H.264)".equals(findRow(sysVideo, "编码位深").value),
                "SystemPlayer shows codec without inventing fake bit depth");
        check(findRow(sysVideo, "色域曲线") == null, "SystemPlayer omits unavailable colorimetry");
        TvPlaybackTelemetry.Card sysRender = sysSnap.findCard(TvPlaybackTelemetry.CARD_RENDER);
        check(findRow(sysRender, "丢帧统计") == null, "SystemPlayer omits unavailable drop counters");
        check(findRow(sysRender, "音画同步") == null, "SystemPlayer omits unavailable avsync");
        check(findRow(sysRender, "帧时序偏差") == null, "SystemPlayer omits unavailable offset");
        TvPlaybackTelemetry.Card sysBuf = sysSnap.findCard(TvPlaybackTelemetry.CARD_SYSTEM);
        check(
                "缓冲进度 64%".equals(findRow(sysBuf, "缓冲余量").value),
                "SystemPlayer shows real buffered percent");
    }

    private static void checkPureHelpers() {
        // Content-Range total extraction (including partial cloud-drive proxy range responses).
        Map<String, List<String>> rangeHeaders = new HashMap<>();
        rangeHeaders.put("Content-Range", Collections.singletonList("bytes 0-1048575/5242880000"));
        rangeHeaders.put("Content-Length", Collections.singletonList("1048576"));
        check(
                MoviePlayer.extractTotalContentLength(rangeHeaders) == 5_242_880_000L,
                "extractTotalContentLength reads full size from Content-Range");

        Map<String, List<String>> gzipHeaders = new HashMap<>();
        gzipHeaders.put("Content-Encoding", Collections.singletonList("gzip"));
        gzipHeaders.put("Content-Length", Collections.singletonList("123456"));
        check(
                MoviePlayer.extractTotalContentLength(gzipHeaders) == -1L,
                "extractTotalContentLength ignores compressed streams");

        // Measured FPS delta calculation.
        double fps = TvPlaybackTelemetry.computeMeasuredFps(100, 1000L, 124, 2000L, true);
        check(Math.abs(fps - 24.0) < 0.01, "computeMeasuredFps accurate for 24fps delta");
        check(
                TvPlaybackTelemetry.computeMeasuredFps(100, 1000L, 124, 2000L, false) < 0.0,
                "computeMeasuredFps rejects paused state");
        check(
                TvPlaybackTelemetry.computeMeasuredFps(100, 1000L, 102, 1100L, true) < 0.0,
                "computeMeasuredFps rejects sub-400ms noisy intervals");

        // Bit-depth extraction from real ISO codec strings & pixel formats.
        check(
                TvPlaybackTelemetry.resolveBitDepth(new JSONObject(), "av01.0.08M.10") == 10,
                "AV1 10-bit codec string parsed accurately");
        check(
                TvPlaybackTelemetry.resolveBitDepth(new JSONObject(), "hev1.2.4.L150") == 10,
                "HEVC Main 10 profile parsed accurately");
        check(
                TvPlaybackTelemetry.resolveBitDepth(new JSONObject(), "avc1.640028") == -1,
                "H.264 unknown bit depth never fabricated");
        check(
                TvPlaybackTelemetry.bitDepthFromPixelFormat("yuv420p10le") == 10
                        && TvPlaybackTelemetry.bitDepthFromPixelFormat("nv12") == 8
                        && TvPlaybackTelemetry.bitDepthFromPixelFormat("unknown_fmt") == -1,
                "MPV pixelformat bit-depth mapping truthful");
    }

    private static void check4kDisplayOutputAndModeSelection() throws Exception {
        // 1. Property parser for vendor.display-size / sys.display-size
        int[] p4k = VideoOutput.parseDisplaySizeProperty("3840x2160");
        int[] p4kUpper = VideoOutput.parseDisplaySizeProperty(" 3840X2160 ");
        int[] p8k = VideoOutput.parseDisplaySizeProperty("7680×4320");
        check(
                p4k != null
                        && p4k[0] == 3840
                        && p4k[1] == 2160
                        && p4kUpper != null
                        && p4kUpper[0] == 3840
                        && p8k != null
                        && p8k[0] == 7680
                        && VideoOutput.parseDisplaySizeProperty("") == null
                        && VideoOutput.parseDisplaySizeProperty("invalid") == null
                        && VideoOutput.parseDisplaySizeProperty("0x0") == null
                        && VideoOutput.parseDisplaySizeProperty("320x240") == null
                        && VideoOutput.parseDisplaySizeProperty("99999x99999") == null,
                "parseDisplaySizeProperty parses valid panel sizes and rejects invalid/out-of-bounds strings");

        // 2. Display.Mode 4K selector on multi-mode TV/box
        VideoOutput.DisplayModeSpec m1080_60 = new VideoOutput.DisplayModeSpec(1, 1920, 1080, 60f);
        VideoOutput.DisplayModeSpec m4k_60 = new VideoOutput.DisplayModeSpec(2, 3840, 2160, 60f);
        VideoOutput.DisplayModeSpec m4k_5994 =
                new VideoOutput.DisplayModeSpec(3, 3840, 2160, 59.94f);
        VideoOutput.DisplayModeSpec m4k_30 = new VideoOutput.DisplayModeSpec(4, 3840, 2160, 30f);
        VideoOutput.DisplayModeSpec m4k_24 = new VideoOutput.DisplayModeSpec(5, 3840, 2160, 24f);
        VideoOutput.DisplayModeSpec m8k_60 = new VideoOutput.DisplayModeSpec(6, 7680, 4320, 60f);

        VideoOutput.DisplayModeSpec[] multi = {m1080_60, m4k_24, m4k_30, m4k_5994, m4k_60, m8k_60};
        check(
                VideoOutput.selectPreferredDisplayModeId(m1080_60, multi, 3840, 2160, 30f) == 2,
                "4K video on 1080p@60Hz multi-mode TV selects 4K@60Hz (preserves 60Hz, prefers 4K over 8K)");
        check(
                VideoOutput.selectPreferredDisplayModeId(m4k_60, multi, 3840, 2160, 30f) == 0,
                "Already in 4K@60Hz returns 0 (no redundant mode switch)");
        check(
                VideoOutput.selectPreferredDisplayModeId(m1080_60, multi, 1920, 1080, 24f) == 0,
                "1080p video on 1080p@60Hz returns 0 (no forced mode switch)");
        check(
                VideoOutput.selectPreferredDisplayModeId(
                                m1080_60,
                                new VideoOutput.DisplayModeSpec[] {m1080_60},
                                3840,
                                2160,
                                30f)
                        == 0,
                "Single-mode 1080p-UI TV returns 0 (zero WindowManager flicker)");

        // HDMI 1.4 4K@30Hz-only port: allow known 30fps video, refuse dropping unknown/60fps video
        // to 30Hz!
        VideoOutput.DisplayModeSpec[] hdmi14 = {m1080_60, m4k_30};
        check(
                VideoOutput.selectPreferredDisplayModeId(m1080_60, hdmi14, 3840, 2160, 29.97f) == 4
                        && VideoOutput.selectPreferredDisplayModeId(
                                        m1080_60, hdmi14, 3840, 2160, 60f)
                                == 0
                        && VideoOutput.selectPreferredDisplayModeId(
                                        m1080_60, hdmi14, 3840, 2160, 0f)
                                == 0
                        && VideoOutput.shouldClearLowHzModeForVideo(4, 30f, 60f)
                        && !VideoOutput.shouldClearLowHzModeForVideo(4, 30f, 24f),
                "4K@30Hz-only port switches for 30fps 4K video, protects unknown/60fps video, and releases 30Hz on 60fps switch");

        // Adversarial IEEE-754 NaN / 0Hz / zero-dimension candidates never win
        VideoOutput.DisplayModeSpec m4kNan =
                new VideoOutput.DisplayModeSpec(7, 3840, 2160, Float.NaN);
        VideoOutput.DisplayModeSpec m4kZeroHz = new VideoOutput.DisplayModeSpec(8, 3840, 2160, 0f);
        VideoOutput.DisplayModeSpec mZeroDim = new VideoOutput.DisplayModeSpec(9, 3840, 0, 60f);
        check(
                VideoOutput.selectPreferredDisplayModeId(
                                        m1080_60,
                                        new VideoOutput.DisplayModeSpec[] {
                                            m1080_60, m4kNan, m4kZeroHz, mZeroDim, m4k_60
                                        },
                                        3840,
                                        2160,
                                        24f)
                                == 2
                        && VideoOutput.selectPreferredDisplayModeId(
                                        m1080_60,
                                        new VideoOutput.DisplayModeSpec[] {
                                            m1080_60, m4kZeroHz, m4k_30
                                        },
                                        3840,
                                        2160,
                                        60f)
                                == 0
                        && VideoOutput.selectPreferredDisplayModeId(m1080_60, multi, 3840, 0, 24f)
                                == 0,
                "selectPreferredDisplayModeId rejects NaN Hz, 0 Hz, and zero-dimension modes/videos");

        // 3. Truthful TV display output formatting across all hardware architectures
        int[] dvHdr = {
            TvPlaybackTelemetry.HDR_TYPE_DOLBY_VISION, TvPlaybackTelemetry.HDR_TYPE_HDR10
        };
        TvPlaybackTelemetry.Row mtkHw =
                TvPlaybackTelemetry.buildTvDisplayOutputRow(
                        1920, 1080, 3840, 2160, 1920, 1080, 60f, dvHdr, 3840, 2160, true, false);
        check(
                mtkHw != null
                        && "4K@60Hz（硬件直出 · UI 1080P） · 支持 DV/HDR10".equals(mtkHw.value)
                        && mtkHw.tone == TvPlaybackTelemetry.TONE_GOOD,
                "1080p-UI MediaTek 4K TV with SurfaceView hwdec shows 4K hardware direct output");

        // Multi-mode 4K box in 1080p active mode MUST NOT claim HWC 4K even if physicalW was 3840
        TvPlaybackTelemetry.Row multiBoxStaleProp =
                TvPlaybackTelemetry.buildTvDisplayOutputRow(
                        1920, 1080, 3840, 2160, 3840, 2160, 60f, dvHdr, 3840, 2160, true, false);
        check(
                multiBoxStaleProp != null
                        && "1080P@60Hz（设备支持 4K） · 支持 DV/HDR10".equals(multiBoxStaleProp.value)
                        && multiBoxStaleProp.tone == TvPlaybackTelemetry.TONE_WARN,
                "Multi-mode 4K box in 1080p mode warns '设备支持 4K' rather than falsely claiming 4K direct output");

        // Infinity refreshHz never renders "InfinityHz"
        check(
                "4K · 支持 DV/HDR10"
                        .equals(
                                TvPlaybackTelemetry.formatTvDisplayOutput(
                                        3840, 2160, Float.POSITIVE_INFINITY, dvHdr)),
                "Non-finite refreshHz is omitted cleanly without rendering InfinityHz");

        TvPlaybackTelemetry.Row texOn4k =
                TvPlaybackTelemetry.buildTvDisplayOutputRow(
                        1920, 1080, 3840, 2160, 1920, 1080, 60f, dvHdr, 3840, 2160, false, false);
        check(
                texOn4k != null
                        && "1080P@60Hz（UI 合成 · 面板 4K） · 支持 DV/HDR10".equals(texOn4k.value)
                        && texOn4k.tone == TvPlaybackTelemetry.TONE_WARN,
                "TextureView on 1080p-UI 4K panel honestly warns UI compositing is 1080P");

        TvPlaybackTelemetry.Row mpvOn4k =
                TvPlaybackTelemetry.buildTvDisplayOutputRow(
                        1920, 1080, 3840, 2160, 1920, 1080, 60f, dvHdr, 3840, 2160, false, true);
        check(
                mpvOn4k != null
                        && "1080P@60Hz（GPU 渲染 · 面板 4K） · 支持 DV/HDR10".equals(mpvOn4k.value)
                        && mpvOn4k.tone == TvPlaybackTelemetry.TONE_WARN,
                "MPV GPU surface on 1080p-UI 4K panel honestly reports GPU surface vs 4K panel");

        TvPlaybackTelemetry.Row switchable4k =
                TvPlaybackTelemetry.buildTvDisplayOutputRow(
                        1920, 1080, 1920, 1080, 3840, 2160, 60f, dvHdr, 3840, 2160, true, false);
        check(
                switchable4k != null
                        && "1080P@60Hz（设备支持 4K） · 支持 DV/HDR10".equals(switchable4k.value)
                        && switchable4k.tone == TvPlaybackTelemetry.TONE_WARN,
                "Un-switched multi-mode 4K device surfaces actionable '设备支持 4K' status");

        TvPlaybackTelemetry.Row selinuxRestrictedMtk =
                TvPlaybackTelemetry.buildTvDisplayOutputRow(
                        1920, 1080, 1920, 1080, 1920, 1080, 60f, dvHdr, 3840, 2160, true, false);
        check(
                selinuxRestrictedMtk != null
                        && "UI 1080P@60Hz（硬件视频图层直出） · 支持 DV/HDR10"
                                .equals(selinuxRestrictedMtk.value)
                        && selinuxRestrictedMtk.tone == TvPlaybackTelemetry.TONE_GOOD,
                "1080p-UI HDR TV without vendor.display-size honestly labels UI 1080P vs HWC video plane without fabricating panel size");

        // 4. Wiring check across MoviePlayer, PlaybackController, TvPlaybackDetailsDialog,
        // VideoOutput
        String mpSrc = readTvSource("MoviePlayer.java");
        String pcSrc = readTvSource("PlaybackController.java");
        String voSrc = readTvSource("VideoOutput.java");
        String dlgSrc = readTvSource("TvPlaybackDetailsDialog.java");
        check(
                mpSrc.contains("clearViewportSizeConstraints()")
                        && mpSrc.contains("float videoFrameRate()")
                        && pcSrc.contains("VideoOutput.applyPreferredDisplayModeForVideo(")
                        && pcSrc.contains("VideoOutput.clearPreferredDisplayMode(")
                        && voSrc.contains("vendor.display-size")
                        && voSrc.contains("sys.display-size")
                        && voSrc.contains("preferredDisplayModeId")
                        && dlgSrc.contains("VideoOutput.probeDisplayResolution("),
                "4K Display.Mode switching, TrackSelector viewport unclamping, and physical display probing are wired end-to-end");
    }

    private static void checkWiringAndStyleInvariants() throws Exception {
        String controlsSrc = readTvSource("PlaybackControls.java");
        String dialogSrc = readTvSource("TvPlaybackDetailsDialog.java");
        String quickPanelSrc = readTvSource("TvLiveQuickPanel.java");
        String mpvSrc = readTvSource("MpvPlayer.java");

        check(
                controlsSrc.contains("void showPlaybackDetails(")
                        && controlsSrc.contains("TvPlaybackDetailsDialog.show(")
                        && controlsSrc.contains("\"播放详情\"")
                        && controlsSrc.contains("showPlaybackDetails(() -> more(infoIdx))")
                        && controlsSrc.contains("showPlaybackDetails(() -> more(i))")
                        && controlsSrc.contains("showPlaybackDetails(again)"),
                "PlaybackControls wires VOD, legacy Live, and TV Live menus to TvPlaybackDetailsDialog");
        check(
                quickPanelSrc.contains("live-quick-details")
                        && quickPanelSrc.contains("owner.showPlaybackDetails("),
                "TvLiveQuickPanel provides direct Playback Details entry");
        check(
                dialogSrc.contains("extends TvRemoteDialog")
                        && dialogSrc.contains("TvGlassTier.createLiquidPanel(")
                        && !dialogSrc.contains("setShadowLayer(")
                        && dialogSrc.contains("refreshLiveTelemetryAsync(")
                        && dialogSrc.contains("handler.removeCallbacks(refreshTick)"),
                "TvPlaybackDetailsDialog follows Liquid Glass style, avoids shadow artifacts, and cleans up 1Hz ticker");
        check(
                mpvSrc.contains("refreshLiveTelemetryAsync(")
                        && mpvSrc.contains("LIFECYCLE.enqueueCommand(")
                        && mpvSrc.contains("playbackTelemetry()"),
                "MpvPlayer samples libmpv telemetry strictly off the Android main thread");
    }
}
