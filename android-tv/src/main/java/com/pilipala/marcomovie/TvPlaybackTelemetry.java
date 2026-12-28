// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Pure-JVM playback telemetry aggregator and truthful formatter for the Android TV Playback Details
 * dashboard.
 *
 * <p>Every displayed metric originates strictly from live engine diagnostics ({@link MoviePlayer},
 * {@link MpvPlayer}, {@link SystemPlayer}) or platform display/audio/memory APIs. Unavailable or
 * unmeasured metrics are cleanly omitted rather than guessed or fabricated.
 */
final class TvPlaybackTelemetry {
    static final int TONE_NORMAL = 0;
    static final int TONE_ACCENT = 1;
    static final int TONE_GOOD = 2;
    static final int TONE_WARN = 3;
    static final int TONE_ALERT = 4;
    static final int TONE_HDR = 5;
    static final int TONE_DOLBY = 6;

    static final int CARD_VIDEO = 0;
    static final int CARD_RENDER = 1;
    static final int CARD_AUDIO = 2;
    static final int CARD_SYSTEM = 3;

    // Android / Media3 color constants (matched by numeric value so this class remains pure-JVM).
    static final int COLOR_SPACE_BT709 = 1;
    static final int COLOR_SPACE_BT601_PAL = 2;
    static final int COLOR_SPACE_BT601_NTSC = 4;
    static final int COLOR_SPACE_BT2020 = 6;

    static final int COLOR_TRANSFER_LINEAR = 1;
    static final int COLOR_TRANSFER_SRGB = 2;
    static final int COLOR_TRANSFER_SDR = 3;
    static final int COLOR_TRANSFER_ST2084 = 6;
    static final int COLOR_TRANSFER_HLG = 7;
    static final int COLOR_TRANSFER_GAMMA_2_2 = 10;

    static final int COLOR_RANGE_FULL = 1;
    static final int COLOR_RANGE_LIMITED = 2;

    // Android Display.HdrCapabilities.HDR_TYPE_* constants.
    static final int HDR_TYPE_DOLBY_VISION = 1;
    static final int HDR_TYPE_HDR10 = 2;
    static final int HDR_TYPE_HLG = 3;
    static final int HDR_TYPE_HDR10_PLUS = 4;

    // Android AudioFormat / Media3 C.ENCODING_* constants.
    static final int ENCODING_PCM_16BIT = 2;
    static final int ENCODING_PCM_8BIT = 3;
    static final int ENCODING_PCM_FLOAT = 4;
    static final int ENCODING_AC3 = 5;
    static final int ENCODING_E_AC3 = 6;
    static final int ENCODING_DTS = 7;
    static final int ENCODING_DTS_HD = 8;
    static final int ENCODING_DOLBY_TRUEHD = 14;
    static final int ENCODING_AC4 = 17;
    static final int ENCODING_E_AC3_JOC = 18;
    static final int ENCODING_PCM_24BIT = 21;
    static final int ENCODING_PCM_32BIT = 22;
    static final int ENCODING_DTS_UHD_P2 = 29;
    static final int ENCODING_DTS_X = 30;

    private static final Pattern AV1_BITDEPTH_PATTERN =
            Pattern.compile("av01\\.\\d+\\.\\d+[MH]\\.(\\d{2})", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEVC_PROFILE_PATTERN =
            Pattern.compile("(?:hev1|hvc1)\\.(\\d+)\\.", Pattern.CASE_INSENSITIVE);
    private static final Pattern VP9_BITDEPTH_PATTERN =
            Pattern.compile("vp09\\.\\d+\\.\\d+\\.(\\d{2})", Pattern.CASE_INSENSITIVE);
    private static final Pattern DV_PROFILE_PATTERN =
            Pattern.compile("(?:dvhe|dvh1|dvav|dva1|dav1)\\.0?(\\d+)", Pattern.CASE_INSENSITIVE);

    private TvPlaybackTelemetry() {}

    static final class HostContext {
        String mediaTitle = "";
        String mediaSubtitle = "";
        boolean isLive;
        boolean surfaceIsSurfaceView = true;
        String surfaceOutputName = "";
        int displayWidth;
        int displayHeight;
        int physicalDisplayWidth;
        int physicalDisplayHeight;
        int maxSupportedDisplayWidth;
        int maxSupportedDisplayHeight;
        float displayRefreshHz;
        int[] displaySupportedHdrTypes;
        boolean localMedia;
        long networkBytesPerSec = -1L;
        long appPssBytes = -1L;
        long javaHeapUsedBytes = -1L;
        long javaHeapMaxBytes = -1L;
        long systemAvailMemBytes = -1L;
        long systemTotalMemBytes = -1L;
        int pictureEffectPreset;
        int audioEffectPreset;
        int loudnessBoostDb;
        double measuredRenderedFps = -1.0;
    }

    static final class Row {
        final String label;
        final String value;
        final int tone;

        Row(String label, String value, int tone) {
            this.label = label == null ? "" : label;
            this.value = value == null ? "" : value;
            this.tone = tone;
        }
    }

    static final class Card {
        final int id;
        final String title;
        final String subtitle;
        final List<Row> rows;

        Card(int id, String title, String subtitle, List<Row> rows) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle == null ? "" : subtitle;
            this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
        }
    }

    static final class Pill {
        final String caption;
        final String value;
        final int tone;

        Pill(String caption, String value, int tone) {
            this.caption = caption == null ? "" : caption;
            this.value = value == null ? "" : value;
            this.tone = tone;
        }
    }

    static final class Snapshot {
        final String mediaTitle;
        final String mediaSubtitle;
        final String engineBadge;
        final boolean playing;
        final String liveStateLabel;
        final List<Pill> specBadges;
        final List<Pill> liveMetrics;
        final List<Card> cards;
        final String errorMessage;

        Snapshot(
                String mediaTitle,
                String mediaSubtitle,
                String engineBadge,
                boolean playing,
                String liveStateLabel,
                List<Pill> specBadges,
                List<Pill> liveMetrics,
                List<Card> cards,
                String errorMessage) {
            this.mediaTitle = mediaTitle == null ? "" : mediaTitle;
            this.mediaSubtitle = mediaSubtitle == null ? "" : mediaSubtitle;
            this.engineBadge = engineBadge == null ? "" : engineBadge;
            this.playing = playing;
            this.liveStateLabel = liveStateLabel == null ? "" : liveStateLabel;
            this.specBadges = Collections.unmodifiableList(new ArrayList<>(specBadges));
            this.liveMetrics = Collections.unmodifiableList(new ArrayList<>(liveMetrics));
            this.cards = Collections.unmodifiableList(new ArrayList<>(cards));
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }

        Card findCard(int id) {
            for (Card c : cards) {
                if (c.id == id) return c;
            }
            return null;
        }
    }

    /** Pure-JVM rendered-FPS calculator from cumulative ExoPlayer DecoderCounters deltas. */
    static double computeMeasuredFps(
            long prevRendered, long prevTimeMs, long curRendered, long curTimeMs, boolean playing) {
        if (!playing || prevRendered < 0L || prevTimeMs <= 0L) return -1.0;
        long dtMs = curTimeMs - prevTimeMs;
        long dFrames = curRendered - prevRendered;
        if (dtMs < 400L || dtMs > 10_000L || dFrames <= 0L) return -1.0;
        double fps = (dFrames * 1000.0) / (double) dtMs;
        return (fps >= 1.0 && fps <= 240.0) ? fps : -1.0;
    }

    static Snapshot buildSnapshot(JSONObject raw, HostContext host) {
        JSONObject d = raw != null ? raw : new JSONObject();
        HostContext h = host != null ? host : new HostContext();

        String engine = d.optString("engine", "").trim().toLowerCase(Locale.ROOT);
        boolean isMpv = "mpv".equals(engine);
        boolean isSystem = "system".equals(engine);
        boolean isIjk = "ijk_compat".equals(engine);
        boolean playing = d.optBoolean("playing", false);
        String outputState = d.optString("output_state", "");

        String engineBadge = resolveEngineBadge(engine, d);
        String liveStateLabel =
                playing
                        ? "实时采样"
                        : ("NONE".equals(outputState) || outputState.isEmpty() ? "准备中" : "已暂停");

        int width = d.optInt("width", 0);
        int height = d.optInt("height", 0);
        int displayW = d.optInt("display_width", 0);
        int displayH = d.optInt("display_height", 0);

        String videoMime = d.optString("video_mime", "");
        String videoCodecs = d.optString("video_codecs", "");
        String mpvVideoFmt = d.optString("mpv_video_format", "");
        String videoCodecLabel = formatVideoCodecName(videoMime, videoCodecs, mpvVideoFmt);

        int bitDepth = resolveBitDepth(d, videoCodecs);
        int dvProfile = resolveDolbyVisionProfile(d, videoMime, videoCodecs);
        int dvCompatId = d.optInt("dv_compat_id", -1);
        boolean dv5Gl = d.optBoolean("dv5_gl_tonemap", false);

        String dynamicRange = resolveDynamicRange(d, dvProfile, dvCompatId);
        boolean isDolbyVision = dvProfile >= 0 || dynamicRange.startsWith("Dolby Vision");
        boolean isHdr =
                isDolbyVision || dynamicRange.contains("HDR") || dynamicRange.contains("HLG");

        String colorimetry = resolveColorimetry(d, isMpv);
        String hdrPipeline =
                resolveHdrPipeline(
                        d, h, isMpv, isDolbyVision, dvProfile, dvCompatId, dynamicRange, dv5Gl);

        long videoBps = d.optLong("video_bitrate", -1L);
        long audioBps = d.optLong("audio_bitrate", -1L);
        long selectedTracksBps = d.optLong("selected_tracks_bps", -1L);
        long contentLengthBytes = d.optLong("content_length_bytes", -1L);
        long durationMs = d.optLong("duration_ms", 0L);

        long computedFileAvgBps = -1L;
        if (contentLengthBytes > 0L && durationMs >= 1000L) {
            computedFileAvgBps = Math.round((contentLengthBytes * 8000.0) / (double) durationMs);
        }

        long primaryBps = -1L;
        String primaryBpsCaption = "实时码率";
        if (videoBps > 0L && audioBps > 0L) {
            primaryBps = videoBps + audioBps;
            primaryBpsCaption = "音视频码率";
        } else if (selectedTracksBps > 0L) {
            primaryBps = selectedTracksBps;
            primaryBpsCaption = "流码率";
        } else if (videoBps > 0L) {
            primaryBps = videoBps;
            primaryBpsCaption = "视频码率";
        } else if (computedFileAvgBps > 0L) {
            primaryBps = computedFileAvgBps;
            primaryBpsCaption = "平均码率";
        }

        // ---- Card 1: 视频信号 ----
        List<Row> videoRows = new ArrayList<>();
        if (width > 0 && height > 0) {
            String resText = width + " × " + height;
            String aspect =
                    formatAspectRatio(
                            displayW > 0 ? displayW : width, displayH > 0 ? displayH : height);
            if (!aspect.isEmpty()) resText += " · " + aspect;
            if (displayW > 0
                    && displayH > 0
                    && (Math.abs(displayW - width) > 2 || Math.abs(displayH - height) > 2)) {
                resText += "（显示 " + displayW + "×" + displayH + "）";
            }
            videoRows.add(new Row("分辨率", resText, TONE_NORMAL));
        }
        if (!videoCodecLabel.isEmpty()) {
            String codecLine = videoCodecLabel;
            if (bitDepth > 0) codecLine += " · " + bitDepth + "-bit";
            videoRows.add(new Row("编码位深", codecLine, TONE_NORMAL));
        }
        if (!dynamicRange.isEmpty()) {
            int drTone = isDolbyVision ? TONE_DOLBY : (isHdr ? TONE_HDR : TONE_NORMAL);
            videoRows.add(new Row("动态范围", dynamicRange, drTone));
        }
        if (!colorimetry.isEmpty()) {
            videoRows.add(new Row("色域曲线", colorimetry, TONE_NORMAL));
        }
        if (!hdrPipeline.isEmpty()) {
            int pipeTone =
                    hdrPipeline.contains("直通")
                            ? (isDolbyVision ? TONE_DOLBY : TONE_HDR)
                            : (hdrPipeline.contains("映射") ? TONE_ACCENT : TONE_NORMAL);
            videoRows.add(new Row(isDolbyVision ? "杜比管线" : "HDR 管线", hdrPipeline, pipeTone));
        }
        if (videoBps > 0L) {
            videoRows.add(new Row("视频码率", formatBitrate(videoBps), TONE_NORMAL));
        } else if (computedFileAvgBps > 0L) {
            videoRows.add(
                    new Row("平均码率", formatBitrate(computedFileAvgBps) + "（全片估算）", TONE_NORMAL));
        }
        String videoFilter = resolveVideoFilter(d, h, isMpv);
        if (!videoFilter.isEmpty()) {
            videoRows.add(new Row("画面后处理", videoFilter, TONE_ACCENT));
        }
        if (videoRows.isEmpty()) {
            videoRows.add(new Row("视频流", "正在识别视频轨道…", TONE_NORMAL));
        }

        // ---- Card 2: 渲染与帧率 ----
        List<Row> renderRows = new ArrayList<>();
        double sourceFps = d.optDouble("frame_rate", -1.0);
        double mpvMeasuredFps = d.optDouble("measured_fps", -1.0);
        double effectiveMeasuredFps =
                mpvMeasuredFps > 0.5
                        ? mpvMeasuredFps
                        : (h.measuredRenderedFps > 0.5 ? h.measuredRenderedFps : -1.0);
        String fpsText = formatFpsPair(effectiveMeasuredFps, sourceFps);
        if (!fpsText.isEmpty()) {
            renderRows.add(new Row("视频帧率", fpsText, TONE_NORMAL));
        }
        if (Float.isFinite(h.displayRefreshHz) && h.displayRefreshHz > 1f) {
            renderRows.add(
                    new Row(
                            "屏幕刷新",
                            String.format(Locale.US, "%.2f Hz", h.displayRefreshHz),
                            TONE_NORMAL));
        }
        boolean videoDecoderSoftware = isVideoSoftwareDecode(d, isMpv);
        boolean hasDecodedVideo = width > 0 && height > 0;
        boolean gpuRendered = isMpv || dv5Gl;
        boolean hardwareVideoOverlay =
                hasDecodedVideo && !gpuRendered && h.surfaceIsSurfaceView && !videoDecoderSoftware;
        Row tvOutputRow =
                buildTvDisplayOutputRow(
                        h.displayWidth,
                        h.displayHeight,
                        h.physicalDisplayWidth,
                        h.physicalDisplayHeight,
                        h.maxSupportedDisplayWidth,
                        h.maxSupportedDisplayHeight,
                        h.displayRefreshHz,
                        h.displaySupportedHdrTypes,
                        width,
                        height,
                        hardwareVideoOverlay,
                        gpuRendered);
        if (tvOutputRow != null) {
            renderRows.add(tvOutputRow);
        }
        Row dropRow = buildDroppedFramesRow(d, isMpv);
        if (dropRow != null) {
            renderRows.add(dropRow);
        }
        Row syncRow = buildSyncRow(d, isMpv);
        if (syncRow != null) {
            renderRows.add(syncRow);
        }
        String pipelineText = resolveRenderPipeline(d, h, isMpv, dv5Gl);
        if (!pipelineText.isEmpty()) {
            renderRows.add(new Row("渲染管线", pipelineText, TONE_NORMAL));
        }
        Row decoderRow = buildVideoDecoderRow(d, isMpv, isSystem);
        if (decoderRow != null) {
            renderRows.add(decoderRow);
        }
        long firstFrameMs = d.optLong("first_frame_ms", -1L);
        long fileLoadedMs = d.optLong("file_loaded_ms", -1L);
        if (firstFrameMs >= 0L) {
            renderRows.add(new Row("首帧耗时", firstFrameMs + " ms", TONE_NORMAL));
        } else if (isMpv && fileLoadedMs >= 0L) {
            renderRows.add(new Row("起播耗时", fileLoadedMs + " ms", TONE_NORMAL));
        }

        // ---- Card 3: 音频链路 ----
        List<Row> audioRows = new ArrayList<>();
        String sourceAudio = buildSourceAudioSummary(d);
        if (!sourceAudio.isEmpty()) {
            audioRows.add(new Row("源音轨", sourceAudio, TONE_NORMAL));
        }
        boolean passthroughActive = isAudioPassthroughActive(d, isMpv);
        String audioDecoderText = resolveAudioDecoderLabel(d, isMpv, isSystem, passthroughActive);
        if (!audioDecoderText.isEmpty()) {
            audioRows.add(new Row("音频解码", audioDecoderText, TONE_NORMAL));
        }
        String actualAudioOut = buildActualAudioOutput(d, isMpv);
        if (!actualAudioOut.isEmpty()) {
            audioRows.add(
                    new Row("实际输出", actualAudioOut, passthroughActive ? TONE_GOOD : TONE_NORMAL));
        }
        String audioDsp = resolveAudioPostProcessing(d, h, isMpv, passthroughActive);
        if (!audioDsp.isEmpty()) {
            audioRows.add(new Row("声场后处理", audioDsp, TONE_NORMAL));
        }
        if (audioRows.isEmpty()) {
            audioRows.add(new Row("音频流", "尚未检测到音频轨道", TONE_NORMAL));
        }

        // ---- Card 4: 缓冲与系统 ----
        List<Row> systemRows = new ArrayList<>();
        String bufferText = buildBufferSummary(d, isMpv, isSystem);
        if (!bufferText.isEmpty()) {
            systemRows.add(new Row("缓冲余量", bufferText, TONE_NORMAL));
        }
        String speedRowText = buildSpeedSummary(d, h);
        if (!speedRowText.isEmpty()) {
            systemRows.add(new Row("实时速率", speedRowText, TONE_NORMAL));
        }
        String memText = buildMemorySummary(h);
        if (!memText.isEmpty()) {
            systemRows.add(new Row("内存占用", memText, resolveMemoryTone(h)));
        }
        String streamMeta = buildContainerAndTransport(d, h);
        if (!streamMeta.isEmpty()) {
            systemRows.add(new Row("封装传输", streamMeta, TONE_NORMAL));
        }
        String engineFull = d.optString("engine_label", "").trim();
        if (!engineFull.isEmpty()) {
            double spd = d.optDouble("speed", 1.0);
            String engVal = engineFull;
            if (Math.abs(spd - 1.0) >= 0.01) {
                engVal += String.format(Locale.US, " · %.2gx 倍速", spd);
            }
            systemRows.add(new Row("播放内核", engVal, TONE_NORMAL));
        }

        List<Card> cards = new ArrayList<>(4);
        cards.add(new Card(CARD_VIDEO, "视频信号", isHdr ? dynamicRange : videoCodecLabel, videoRows));
        cards.add(
                new Card(
                        CARD_RENDER,
                        "渲染与帧率",
                        isIjk ? "IJK 兼容" : (isMpv ? "MPV" : (isSystem ? "系统" : "Media3")),
                        renderRows));
        cards.add(new Card(CARD_AUDIO, "音频链路", passthroughActive ? "源码直通" : "", audioRows));
        cards.add(new Card(CARD_SYSTEM, "缓冲与系统", h.isLive ? "直播流" : "", systemRows));

        // ---- Header spec badges (strictly from real stream parameters) ----
        List<Pill> specBadges =
                buildSpecBadges(
                        width,
                        height,
                        dynamicRange,
                        isDolbyVision,
                        isHdr,
                        videoCodecLabel,
                        bitDepth,
                        d,
                        isMpv,
                        isSystem);

        // ---- Header live highlight metrics ----
        List<Pill> liveMetrics = new ArrayList<>(3);
        if (primaryBps > 0L) {
            liveMetrics.add(new Pill(primaryBpsCaption, formatBitrate(primaryBps), TONE_ACCENT));
        }
        if (effectiveMeasuredFps > 0.5) {
            liveMetrics.add(
                    new Pill(
                            "实时帧率",
                            String.format(Locale.US, "%.2f fps", effectiveMeasuredFps),
                            TONE_NORMAL));
        } else if (sourceFps > 0.5) {
            liveMetrics.add(new Pill("片源帧率", formatFpsNumber(sourceFps) + " fps", TONE_NORMAL));
        }
        if (h.localMedia) {
            liveMetrics.add(new Pill("传输模式", "本地读取", TONE_GOOD));
        } else if (h.networkBytesPerSec >= 0L) {
            liveMetrics.add(new Pill("实时速率", formatBytesPerSec(h.networkBytesPerSec), TONE_NORMAL));
        }

        String errorMsg = d.optString("last_error", "").trim();
        return new Snapshot(
                h.mediaTitle,
                h.mediaSubtitle,
                engineBadge,
                playing,
                liveStateLabel,
                specBadges,
                liveMetrics,
                cards,
                errorMsg);
    }

    private static String resolveEngineBadge(String engine, JSONObject d) {
        if ("mpv".equals(engine)) {
            String vo = d.optString("vo", "").trim();
            return vo.isEmpty() ? "MPV" : ("MPV · " + vo);
        }
        if ("ijk_compat".equals(engine)) return "IJK 兼容";
        if ("system".equals(engine)) return "系统播放器";
        return "EXO · Media3";
    }

    private static List<Pill> buildSpecBadges(
            int w,
            int h,
            String dynamicRange,
            boolean isDv,
            boolean isHdr,
            String videoCodecLabel,
            int bitDepth,
            JSONObject d,
            boolean isMpv,
            boolean isSystem) {
        List<Pill> pills = new ArrayList<>(5);
        int longEdge = Math.max(w, h);
        int shortEdge = Math.min(w, h);
        if (longEdge >= 7200 || shortEdge >= 4000) {
            pills.add(new Pill("", "8K UHD", TONE_HDR));
        } else if (longEdge >= 3600 || shortEdge >= 2000) {
            pills.add(new Pill("", "4K UHD", TONE_HDR));
        } else if (longEdge >= 2400 || shortEdge >= 1350) {
            pills.add(new Pill("", "2K QHD", TONE_ACCENT));
        } else if (longEdge >= 1800 || shortEdge >= 1000) {
            pills.add(new Pill("", "1080P", TONE_ACCENT));
        } else if (longEdge >= 1200 || shortEdge >= 680) {
            pills.add(new Pill("", "720P", TONE_NORMAL));
        }

        if (isDv) {
            pills.add(new Pill("", dynamicRange.toUpperCase(Locale.ROOT), TONE_DOLBY));
        } else if (isHdr && !dynamicRange.isEmpty()) {
            pills.add(new Pill("", dynamicRange, TONE_HDR));
        }

        if (!videoCodecLabel.isEmpty()) {
            String shortCodec = shortCodecBadge(videoCodecLabel);
            if (!shortCodec.isEmpty()) {
                pills.add(
                        new Pill(
                                "",
                                bitDepth > 0 ? (shortCodec + " " + bitDepth + "bit") : shortCodec,
                                TONE_NORMAL));
            }
        }

        String audioBadge = shortAudioBadge(d);
        if (!audioBadge.isEmpty()) {
            pills.add(new Pill("", audioBadge, TONE_NORMAL));
        }

        if (!isSystem) {
            boolean sw = isVideoSoftwareDecode(d, isMpv);
            String dec = d.optString("video_decoder", "").trim();
            if (!dec.isEmpty() || isMpv) {
                pills.add(new Pill("", sw ? "软解" : "硬解", sw ? TONE_WARN : TONE_GOOD));
            }
        }
        return pills;
    }

    private static String shortCodecBadge(String videoCodecLabel) {
        if (videoCodecLabel.startsWith("HEVC")) return "HEVC";
        if (videoCodecLabel.startsWith("AVC")) return "H.264";
        if (videoCodecLabel.startsWith("AV1")) return "AV1";
        if (videoCodecLabel.startsWith("VP9")) return "VP9";
        if (videoCodecLabel.startsWith("Dolby")) return "HEVC";
        return videoCodecLabel;
    }

    private static String shortAudioBadge(JSONObject d) {
        String raw = d.optString("audio_mime", "").toLowerCase(Locale.ROOT);
        String full = d.optString("mpv_audio_codec", "").toLowerCase(Locale.ROOT);
        String comb = raw + " " + full;
        if (comb.trim().isEmpty()) return "";
        int ch = d.optInt("audio_channels", 0);
        String chTag = formatChannelShort(ch, d.optString("audio_hr_channels", ""));
        String codec;
        boolean isTrueHd = comb.contains("truehd") || comb.contains("true-hd");
        if (comb.contains("eac3-joc") || (isTrueHd && comb.contains("atmos"))) {
            codec = isTrueHd ? "TrueHD Atmos" : "DD+ Atmos";
        } else if (isTrueHd) {
            codec = "TrueHD";
        } else if (comb.contains("eac3") || comb.contains("e-ac-3")) {
            codec = "DD+";
        } else if (comb.contains("ac3") || comb.contains("ac-3")) {
            codec = "DD";
        } else if (comb.contains("dts:x")
                || comb.contains("dts-x")
                || comb.contains("dtsx")
                || comb.contains("dts.uhd")) {
            codec = "DTS:X";
        } else if (comb.contains("dts.hd") || comb.contains("dts-hd") || comb.contains("dtshd")) {
            codec = "DTS-HD";
        } else if (comb.contains("dts")) {
            codec = "DTS";
        } else if (comb.contains("flac")) {
            codec = "FLAC";
        } else if (comb.contains("opus")) {
            codec = "Opus";
        } else if (comb.contains("aac") || comb.contains("mp4a")) {
            codec = "AAC";
        } else if (comb.contains("pcm")) {
            codec = "LPCM";
        } else if (comb.contains("mp3") || comb.contains("mpeg")) {
            codec = "MP3";
        } else {
            return "";
        }
        return chTag.isEmpty() ? codec : (codec + " " + chTag);
    }

    static String formatVideoCodecName(String mime, String codecs, String mpvFmt) {
        String m = mime == null ? "" : mime.trim().toLowerCase(Locale.ROOT);
        String c = codecs == null ? "" : codecs.trim().toLowerCase(Locale.ROOT);
        String f = mpvFmt == null ? "" : mpvFmt.trim().toLowerCase(Locale.ROOT);
        String all = m + " " + c + " " + f;
        if (all.trim().isEmpty()) return "";
        if (all.contains("hevc")
                || all.contains("h265")
                || all.contains("h.265")
                || all.contains("hev1")
                || all.contains("hvc1")
                || all.contains("dvhe")
                || all.contains("dvh1")) {
            return "HEVC (H.265)";
        }
        if (all.contains("av01") || all.contains("av1") || all.contains("dav1")) return "AV1";
        if (all.contains("vp9") || all.contains("vp09")) return "VP9";
        if (all.contains("vp8")) return "VP8";
        if (all.contains("avc")
                || all.contains("h264")
                || all.contains("h.264")
                || all.contains("dvav")
                || all.contains("dva1")) {
            return "AVC (H.264)";
        }
        if (all.contains("dolby-vision")) return "Dolby Vision (HEVC)";
        if (all.contains("mpeg2")) return "MPEG-2";
        if (all.contains("mp4v") || all.contains("mpeg4")) return "MPEG-4";
        if (all.contains("vc1") || all.contains("vc-1") || all.contains("wvc1")) return "VC-1";
        if (m.startsWith("video/")) return m.substring(6).toUpperCase(Locale.ROOT);
        return mime != null && !mime.trim().isEmpty() ? mime.trim().toUpperCase(Locale.ROOT) : "";
    }

    static int resolveBitDepth(JSONObject d, String codecs) {
        int luma = d.optInt("luma_bitdepth", -1);
        if (luma >= 8 && luma <= 16) return luma;

        // MPV real pixel format inspection (e.g. p010, yuv420p10le, yuv420p12le, nv12, yuv420p).
        String pix = d.optString("mpv_pixelformat", "").toLowerCase(Locale.ROOT);
        String hwPix = d.optString("mpv_hw_pixelformat", "").toLowerCase(Locale.ROOT);
        int mpvBits = bitDepthFromPixelFormat(pix);
        if (mpvBits <= 0) mpvBits = bitDepthFromPixelFormat(hwPix);
        if (mpvBits > 0) return mpvBits;

        // Explicit ISO/IEC codec strings declaring bit depth / profile.
        if (codecs != null && !codecs.isEmpty()) {
            Matcher av1 = AV1_BITDEPTH_PATTERN.matcher(codecs);
            if (av1.find()) {
                int bits = parseIntSafe(av1.group(1), -1);
                if (bits >= 8 && bits <= 12) return bits;
            }
            Matcher vp9 = VP9_BITDEPTH_PATTERN.matcher(codecs);
            if (vp9.find()) {
                int bits = parseIntSafe(vp9.group(1), -1);
                if (bits >= 8 && bits <= 12) return bits;
            }
            Matcher hevc = HEVC_PROFILE_PATTERN.matcher(codecs);
            if (hevc.find()) {
                int profileIdc = parseIntSafe(hevc.group(1), -1);
                if (profileIdc == 2) return 10; // HEVC Main 10
                if (profileIdc == 1) return 8; // HEVC Main
            }
        }
        return -1;
    }

    static int bitDepthFromPixelFormat(String fmt) {
        if (fmt == null || fmt.isEmpty()) return -1;
        String f = fmt.trim().toLowerCase(Locale.ROOT);
        if (f.contains("p16") || f.contains("16le") || f.contains("16be")) return 16;
        if (f.contains("p12") || f.contains("12le") || f.contains("12be") || f.contains("p012")) {
            return 12;
        }
        if (f.contains("p10") || f.contains("10le") || f.contains("10be") || f.contains("p010")) {
            return 10;
        }
        if ("yuv420p".equals(f)
                || "yuvj420p".equals(f)
                || "yuv422p".equals(f)
                || "yuv444p".equals(f)
                || "nv12".equals(f)
                || "nv21".equals(f)
                || "rgba".equals(f)
                || "rgb0".equals(f)
                || "bgra".equals(f)) {
            return 8;
        }
        return -1;
    }

    private static int resolveDolbyVisionProfile(JSONObject d, String videoMime, String codecs) {
        int explicit = d.optInt("dv_profile", -1);
        if (explicit >= 0) return explicit;
        if (codecs != null && !codecs.isEmpty()) {
            Matcher m = DV_PROFILE_PATTERN.matcher(codecs);
            if (m.find()) return parseIntSafe(m.group(1), 0);
        }
        String vm = videoMime == null ? "" : videoMime.toLowerCase(Locale.ROOT);
        if (vm.contains("dolby-vision") || vm.contains("dovi")) return 0;
        String mpvMatrix = d.optString("mpv_colormatrix", "").toLowerCase(Locale.ROOT);
        String mpvGamma = d.optString("mpv_gamma", "").toLowerCase(Locale.ROOT);
        if (mpvMatrix.contains("dolby")
                || mpvGamma.contains("dovi")
                || mpvGamma.contains("dolby")) {
            return 0;
        }
        return -1;
    }

    private static String resolveDynamicRange(JSONObject d, int dvProfile, int dvCompatId) {
        if (dvProfile >= 0) {
            if (dvProfile > 0) {
                if (dvProfile == 8 && dvCompatId > 0) {
                    return "Dolby Vision P8." + dvCompatId;
                }
                return "Dolby Vision P" + dvProfile;
            }
            return "Dolby Vision";
        }
        int ct = d.optInt("color_transfer", -1);
        if (ct == COLOR_TRANSFER_ST2084) return "HDR10";
        if (ct == COLOR_TRANSFER_HLG) return "HLG HDR";
        if (ct == COLOR_TRANSFER_SDR
                || ct == COLOR_TRANSFER_SRGB
                || ct == COLOR_TRANSFER_GAMMA_2_2) {
            return "SDR";
        }

        String mpvGamma = d.optString("mpv_gamma", "").trim().toLowerCase(Locale.ROOT);
        if (!mpvGamma.isEmpty()) {
            if (mpvGamma.contains("pq") || mpvGamma.contains("st2084")) return "HDR10";
            if (mpvGamma.contains("hlg")) return "HLG HDR";
            if (mpvGamma.contains("dovi") || mpvGamma.contains("dolby")) return "Dolby Vision";
            return "SDR";
        }
        if (d.optBoolean("hdr", false)) return "HDR";
        return "";
    }

    private static String resolveColorimetry(JSONObject d, boolean isMpv) {
        List<String> parts = new ArrayList<>(4);
        if (isMpv) {
            String prim = formatMpvPrimaries(d.optString("mpv_primaries", ""));
            String gamma = formatMpvGamma(d.optString("mpv_gamma", ""));
            String levels = formatMpvLevels(d.optString("mpv_colorlevels", ""));
            if (!prim.isEmpty()) parts.add(prim);
            if (!gamma.isEmpty()) parts.add(gamma);
            if (!levels.isEmpty()) parts.add(levels);
            double peak = d.optDouble("mpv_sig_peak", -1.0);
            if (peak > 1.05) {
                long approxNits = Math.round(peak * 203.0);
                parts.add("峰值 ~" + approxNits + " nits");
            }
            return joinBullets(parts);
        }
        int cs = d.optInt("color_space", -1);
        int ct = d.optInt("color_transfer", -1);
        int cr = d.optInt("color_range", -1);
        String csStr = formatColorSpace(cs);
        String ctStr = formatColorTransfer(ct);
        String crStr = formatColorRange(cr);
        if (!csStr.isEmpty()) parts.add(csStr);
        if (!ctStr.isEmpty()) parts.add(ctStr);
        if (!crStr.isEmpty()) parts.add(crStr);
        return joinBullets(parts);
    }

    private static String resolveHdrPipeline(
            JSONObject d,
            HostContext h,
            boolean isMpv,
            boolean isDv,
            int dvProfile,
            int dvCompatId,
            String dynamicRange,
            boolean dv5Gl) {
        if (!isDv && !dynamicRange.contains("HDR") && !dynamicRange.contains("HLG") && !dv5Gl) {
            return "";
        }
        if (dv5Gl) {
            return isMpv ? "DV P5 · GLSL 实时映射 → SDR" : "DV P5 · OpenGL ES 实时映射 → SDR";
        }
        if (isMpv) {
            boolean toneMap = d.optBoolean("hdr_tone_mapping", false);
            String vo =
                    d.optString("vo", d.optString("configured_vo", "")).toLowerCase(Locale.ROOT);
            String csHint = d.optString("target_colorspace_hint", "no");
            boolean hasColorHint = "yes".equalsIgnoreCase(csHint);
            boolean autoPeak = "yes".equalsIgnoreCase(d.optString("hdr_compute_peak", "no"));
            if (toneMap) {
                if (hasColorHint) {
                    return dynamicRange + " 直通（色彩空间提示）";
                }
                if (vo.contains("gpu-next")) {
                    return autoPeak ? "libplacebo 自动峰值色调映射 → SDR" : "libplacebo SDR 色调映射";
                }
                return "OpenGL ES SDR 色调映射";
            }
            return hasColorHint ? (dynamicRange + " 直通") : "OpenGL ES SDR 输出";
        }
        String vDec = d.optString("video_decoder", "").toLowerCase(Locale.ROOT);
        boolean displayHasDv = containsInt(h.displaySupportedHdrTypes, HDR_TYPE_DOLBY_VISION);
        boolean displayHasHdr10 =
                containsInt(h.displaySupportedHdrTypes, HDR_TYPE_HDR10)
                        || containsInt(h.displaySupportedHdrTypes, HDR_TYPE_HDR10_PLUS);
        boolean displayHasHlg = containsInt(h.displaySupportedHdrTypes, HDR_TYPE_HLG);

        if (isDv) {
            boolean usingDvDecoder = vDec.contains("dolby") || vDec.contains("dv");
            if (usingDvDecoder && h.surfaceIsSurfaceView && displayHasDv) {
                return "杜比视界硬件直通";
            }
            if (!usingDvDecoder && !vDec.isEmpty()) {
                if (dvProfile == 8 || dvProfile == 7 || dvCompatId == 1 || dvCompatId == 4) {
                    return displayHasHdr10 && h.surfaceIsSurfaceView
                            ? "HDR10 兼容层直通"
                            : "HDR10 兼容层解码";
                }
            }
            return usingDvDecoder ? "杜比视界硬件解码" : "";
        }
        if (!h.surfaceIsSurfaceView) {
            return "TextureView 兼容合成输出";
        }
        if (dynamicRange.contains("HLG")) {
            return displayHasHlg ? "HLG 直通" : "HLG → SDR 系统映射";
        }
        if (dynamicRange.contains("HDR")) {
            return displayHasHdr10 ? "HDR10 直通" : "HDR → SDR 系统映射";
        }
        return "";
    }

    private static String resolveVideoFilter(JSONObject d, HostContext h, boolean isMpv) {
        List<String> parts = new ArrayList<>(2);
        if (isMpv && d.optBoolean("anime4k", false)) {
            parts.add("Anime4K CNN x2 超分");
        }
        if (!h.surfaceIsSurfaceView && h.pictureEffectPreset > 0) {
            String[] names = {"原始画面", "明亮", "影院", "柔和"};
            if (h.pictureEffectPreset < names.length) {
                parts.add("画面色彩：" + names[h.pictureEffectPreset]);
            }
        }
        return joinBullets(parts);
    }

    private static Row buildDroppedFramesRow(JSONObject d, boolean isMpv) {
        if (isMpv) {
            boolean hasVo = d.has("mpv_vo_dropped");
            boolean hasDec = d.has("mpv_decoder_dropped");
            if (!hasVo && !hasDec) return null;
            int vo = d.optInt("mpv_vo_dropped", 0);
            int dec = d.optInt("mpv_decoder_dropped", 0);
            int total = vo + dec;
            String text = "VO " + vo + " · 解码 " + dec;
            int tone = total == 0 ? TONE_GOOD : (total <= 10 ? TONE_WARN : TONE_ALERT);
            return new Row("丢帧统计", text, tone);
        }
        if (!d.has("video_dropped") && !d.has("video_rendered")) return null;
        int rendered = Math.max(0, d.optInt("video_rendered", 0));
        int dropped = Math.max(0, d.optInt("video_dropped", 0));
        int toKeyframe = Math.max(0, d.optInt("video_dropped_to_keyframe", 0));
        StringBuilder sb = new StringBuilder();
        sb.append("丢帧 ").append(dropped).append(" · 已渲染 ").append(formatInteger(rendered));
        if (toKeyframe > 0) {
            sb.append(" · 跳关键帧 ").append(toKeyframe);
        }
        int tone = dropped == 0 ? TONE_GOOD : (dropped <= 10 ? TONE_WARN : TONE_ALERT);
        return new Row("丢帧统计", sb.toString(), tone);
    }

    private static Row buildSyncRow(JSONObject d, boolean isMpv) {
        if (isMpv && d.has("avsync_ms")) {
            double ms = d.optDouble("avsync_ms", Double.NaN);
            if (!Double.isNaN(ms) && !Double.isInfinite(ms)) {
                double abs = Math.abs(ms);
                int tone = abs <= 25.0 ? TONE_GOOD : (abs <= 60.0 ? TONE_WARN : TONE_ALERT);
                return new Row("音画同步", formatSignedMs(ms), tone);
            }
        }
        if (!isMpv && d.has("video_processing_offset_ms")) {
            double ms = d.optDouble("video_processing_offset_ms", Double.NaN);
            if (!Double.isNaN(ms) && !Double.isInfinite(ms)) {
                double abs = Math.abs(ms);
                int tone = abs <= 30.0 ? TONE_GOOD : (abs <= 80.0 ? TONE_WARN : TONE_ALERT);
                return new Row("帧时序偏差", formatSignedMs(ms), tone);
            }
        }
        return null;
    }

    private static String resolveRenderPipeline(
            JSONObject d, HostContext h, boolean isMpv, boolean dv5Gl) {
        String surfaceDesc = h.surfaceIsSurfaceView ? "SurfaceView（保真）" : "TextureView（兼容）";
        if (isMpv) {
            String vo = d.optString("vo", "").trim();
            if (vo.isEmpty()) return surfaceDesc;
            String voDesc =
                    "gpu-next".equalsIgnoreCase(vo)
                            ? "gpu-next (libplacebo)"
                            : ("gpu".equalsIgnoreCase(vo) ? "gpu (OpenGL ES)" : vo);
            return voDesc + " · " + surfaceDesc;
        }
        if (dv5Gl) {
            return "OpenGL ES 2.0 桥接 · " + surfaceDesc;
        }
        return surfaceDesc;
    }

    private static Row buildVideoDecoderRow(JSONObject d, boolean isMpv, boolean isSystem) {
        if (isSystem) {
            return new Row("解码模式", "系统托管解码（MediaPlayer）", TONE_NORMAL);
        }
        if (isMpv) {
            String hw = d.optString("hwdec_current", "").trim();
            if (hw.isEmpty()) hw = d.optString("hwdec", "").trim();
            String lower = hw.toLowerCase(Locale.ROOT);
            if (lower.isEmpty() || "no".equals(lower) || "none".equals(lower)) {
                return new Row("解码模式", "软解 · FFmpeg (CPU)", TONE_WARN);
            }
            if (lower.contains("mediacodec-copy")) {
                return new Row("解码模式", "硬解 · 拷贝模式 (mediacodec-copy)", TONE_NORMAL);
            }
            if (lower.contains("mediacodec")) {
                return new Row("解码模式", "硬解 · 零拷贝 (" + hw + ")", TONE_GOOD);
            }
            return new Row("解码模式", "硬解 · " + hw, TONE_GOOD);
        }
        String name = d.optString("video_decoder", "").trim();
        if (name.isEmpty()) return null;
        boolean sw = d.optBoolean("video_decoder_software", isSoftwareDecoderName(name));
        boolean tunnelingActive = d.optBoolean("audio_track_tunneling", false);
        String prefix = sw ? "软解" : (tunnelingActive ? "硬解 · 隧道模式" : "硬解");
        return new Row("解码模式", prefix + " · " + name, sw ? TONE_WARN : TONE_GOOD);
    }

    private static String buildSourceAudioSummary(JSONObject d) {
        String mime = d.optString("audio_mime", "").trim();
        String mpvFull = d.optString("mpv_audio_codec", "").trim();
        String codecName = formatAudioCodecName(mime, mpvFull);
        int ch = d.optInt("audio_channels", 0);
        String hrCh = d.optString("audio_hr_channels", "").trim();
        int sr = d.optInt("audio_sample_rate", 0);
        long bps = d.optLong("audio_bitrate", -1L);
        String lang = d.optString("audio_language", "").trim();

        List<String> parts = new ArrayList<>(5);
        if (!codecName.isEmpty()) parts.add(codecName);
        String chText = formatChannelShort(ch, hrCh);
        if (!chText.isEmpty()) parts.add(chText);
        if (sr > 0) parts.add(formatSampleRate(sr));
        if (bps > 0L) parts.add(formatBitrate(bps));
        if (!lang.isEmpty() && !"und".equalsIgnoreCase(lang)) {
            parts.add(lang.toUpperCase(Locale.ROOT));
        }
        return joinBullets(parts);
    }

    private static boolean isAudioPassthroughActive(JSONObject d, boolean isMpv) {
        if (isMpv) {
            String outFmt = d.optString("mpv_audio_out_format", "").toLowerCase(Locale.ROOT);
            return outFmt.startsWith("spdif");
        }
        int enc = d.optInt("audio_track_encoding", 0);
        return isBitstreamEncoding(enc);
    }

    private static String resolveAudioDecoderLabel(
            JSONObject d, boolean isMpv, boolean isSystem, boolean passthrough) {
        if (passthrough) return "源码直通（跳过解码）";
        if (isSystem) return "系统托管解码";
        if (isMpv) {
            String ac = d.optString("audio_mime", "").trim();
            return ac.isEmpty() ? "" : ("FFmpeg / lavc (" + ac + ")");
        }
        String name = d.optString("audio_decoder", "").trim();
        if (name.isEmpty()) return "";
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("ffmpeg")) return "内置 FFmpeg 音频扩展 (" + name + ")";
        return name;
    }

    private static String buildActualAudioOutput(JSONObject d, boolean isMpv) {
        if (isMpv) {
            String ao = d.optString("mpv_current_ao", "").trim();
            String fmt = d.optString("mpv_audio_out_format", "").trim();
            int sr = d.optInt("audio_track_sample_rate", 0);
            int ch = d.optInt("audio_track_channels", 0);
            String hrCh = d.optString("mpv_audio_out_hr_channels", "").trim();
            if (ao.isEmpty() && fmt.isEmpty() && sr <= 0 && ch <= 0) return "";
            List<String> parts = new ArrayList<>(4);
            if (!ao.isEmpty()) parts.add(formatMpvAoName(ao));
            if (!fmt.isEmpty()) {
                if (fmt.toLowerCase(Locale.ROOT).startsWith("spdif")) {
                    parts.add("源码直通 (" + fmt + ")");
                } else {
                    parts.add("PCM " + fmt.toUpperCase(Locale.ROOT));
                }
            }
            String chText = formatChannelShort(ch, hrCh);
            if (!chText.isEmpty()) parts.add(chText);
            if (sr > 0) parts.add(formatSampleRate(sr));
            return joinBullets(parts);
        }
        int enc = d.optInt("audio_track_encoding", 0);
        int sr = d.optInt("audio_track_sample_rate", 0);
        int ch = d.optInt("audio_track_channels", 0);
        if (enc <= 0 && sr <= 0 && ch <= 0) return "";
        List<String> parts = new ArrayList<>(4);
        String encStr = formatAudioEncoding(enc);
        if (!encStr.isEmpty()) parts.add(encStr);
        String chText = formatChannelShort(ch, "");
        if (!chText.isEmpty() && !isBitstreamEncoding(enc)) parts.add(chText);
        if (sr > 0) parts.add(formatSampleRate(sr));
        if (d.optBoolean("audio_track_offload", false)) parts.add("Offload");
        if (d.optBoolean("audio_track_tunneling", false)) parts.add("隧道同步");
        return joinBullets(parts);
    }

    private static String resolveAudioPostProcessing(
            JSONObject d, HostContext h, boolean isMpv, boolean passthrough) {
        if (passthrough) return "直出（源码透传，绕过音效）";
        int preset =
                d.has("audio_effect_preset")
                        ? d.optInt("audio_effect_preset", 0)
                        : h.audioEffectPreset;
        int boost =
                d.has("audio_loudness_boost_db")
                        ? d.optInt("audio_loudness_boost_db", 0)
                        : h.loudnessBoostDb;
        if (isMpv) {
            List<String> parts = new ArrayList<>(3);
            if (boost > 0) parts.add("增益 +" + boost + " dB");
            String af = d.optString("mpv_af", "").trim();
            double speed = d.optDouble("speed", 1.0);
            if (Math.abs(speed - 1.0) >= 0.01 && af.contains("scaletempo")) {
                parts.add("变速不变调 (scaletempo)");
            }
            return parts.isEmpty() ? "直出" : joinBullets(parts);
        }
        String[] presetNames = {"原声", "影院", "人声清晰", "柔和低音"};
        List<String> parts = new ArrayList<>(2);
        if (preset > 0 && preset < presetNames.length) {
            parts.add("应用内 DSP · " + presetNames[preset]);
        }
        if (boost > 0) {
            parts.add("响度增益 +" + boost + " dB");
        }
        return parts.isEmpty() ? "直出" : joinBullets(parts);
    }

    private static String buildBufferSummary(JSONObject d, boolean isMpv, boolean isSystem) {
        long bufMs = d.optLong("buffered_duration_ms", -1L);
        long allocBytes = d.optLong("buffer_allocated_bytes", -1L);
        long targetBytes = d.optLong("buffer_target_bytes", -1L);
        int bufPct = d.optInt("buffered_percent", -1);

        List<String> parts = new ArrayList<>(3);
        if (!isSystem && (bufMs >= 0L || allocBytes >= 0L)) {
            parts.add("内存");
        }
        if (bufMs >= 0L) {
            parts.add(String.format(Locale.US, "%.1fs", bufMs / 1000.0));
        }
        if (allocBytes >= 0L && targetBytes > 0L) {
            parts.add(formatMiB(allocBytes) + " / " + formatMiB(targetBytes) + " MiB");
        } else if (allocBytes >= 0L) {
            parts.add(formatMiB(allocBytes) + " MiB");
        } else if (isSystem && bufPct >= 0) {
            parts.add("缓冲进度 " + bufPct + "%");
        }
        return joinBullets(parts);
    }

    private static String buildSpeedSummary(JSONObject d, HostContext h) {
        if (h.localMedia) return "本地文件读取";
        List<String> parts = new ArrayList<>(2);
        if (h.networkBytesPerSec >= 0L) {
            parts.add(formatBytesPerSec(h.networkBytesPerSec));
        }
        long transferred = d.optLong("transferred_bytes", 0L);
        if (transferred >= 1024L * 1024L) {
            parts.add("累计 " + formatByteSize(transferred));
        }
        return joinBullets(parts);
    }

    private static String buildMemorySummary(HostContext h) {
        List<String> parts = new ArrayList<>(2);
        if (h.appPssBytes > 0L) {
            parts.add("应用 " + formatByteSize(h.appPssBytes));
        } else if (h.javaHeapUsedBytes > 0L && h.javaHeapMaxBytes > 0L) {
            parts.add(
                    "堆 "
                            + formatByteSize(h.javaHeapUsedBytes)
                            + " / "
                            + formatByteSize(h.javaHeapMaxBytes));
        }
        if (h.systemAvailMemBytes > 0L) {
            parts.add("系统剩余 " + formatByteSize(h.systemAvailMemBytes));
        }
        return joinBullets(parts);
    }

    private static int resolveMemoryTone(HostContext h) {
        if (h.systemAvailMemBytes > 0L && h.systemAvailMemBytes < 180L * 1024L * 1024L) {
            return TONE_ALERT;
        }
        if (h.systemAvailMemBytes > 0L && h.systemAvailMemBytes < 320L * 1024L * 1024L) {
            return TONE_WARN;
        }
        return TONE_NORMAL;
    }

    private static String buildContainerAndTransport(JSONObject d, HostContext h) {
        List<String> parts = new ArrayList<>(3);
        String container =
                formatContainerName(
                        d.optString("container_format", ""),
                        d.optString("container_mime", ""),
                        d.optString("media_mime", ""),
                        d.optString("media_url", ""));
        if (!container.isEmpty()) parts.add(container);

        String url = d.optString("media_url", "").trim().toLowerCase(Locale.ROOT);
        if (h.localMedia
                || url.startsWith("file:")
                || url.startsWith("content:")
                || url.startsWith("/")) {
            parts.add("本地存储");
        } else if (url.startsWith("https://")) {
            parts.add("HTTPS");
        } else if (url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost")) {
            parts.add("本地流代理");
        } else if (url.startsWith("http://")) {
            parts.add("HTTP");
        } else if (url.startsWith("rtsp://")) {
            parts.add("RTSP");
        } else if (url.startsWith("rtmp://")) {
            parts.add("RTMP");
        }
        long fileBytes = d.optLong("content_length_bytes", -1L);
        if (fileBytes >= 1024L * 1024L) {
            parts.add(formatByteSize(fileBytes));
        }
        return joinBullets(parts);
    }

    static String formatContainerName(
            String mpvFileFormat, String containerMime, String mediaMime, String mediaUrl) {
        String joined =
                (mpvFileFormat + " " + containerMime + " " + mediaMime).toLowerCase(Locale.ROOT);
        if (joined.contains("hls") || joined.contains("mpegurl")) return "HLS (m3u8)";
        if (joined.contains("dash") || joined.contains("mpd")) return "DASH";
        if (joined.contains("matroska") || joined.contains("mkv")) return "MKV";
        if (joined.contains("webm")) return "WebM";
        if (joined.contains("mp4") || joined.contains("mov")) return "MP4";
        if (joined.contains("mp2t") || joined.contains("mpegts")) return "MPEG-TS";
        if (joined.contains("flv")) return "FLV";
        if (joined.contains("avi")) return "AVI";
        String path = mediaUrl == null ? "" : mediaUrl.toLowerCase(Locale.ROOT);
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        if (path.endsWith(".m3u8")) return "HLS (m3u8)";
        if (path.endsWith(".mpd")) return "DASH";
        if (path.endsWith(".mkv")) return "MKV";
        if (path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov")) return "MP4";
        if (path.endsWith(".ts") || path.endsWith(".m2ts")) return "MPEG-TS";
        if (path.endsWith(".flv")) return "FLV";
        return "";
    }

    private static String shortDisplayResolutionTag(int w, int h) {
        int longEdge = Math.max(w, h);
        if (longEdge >= 7200) return "8K";
        if (longEdge >= 3600) return "4K";
        if (longEdge >= 2400) return "2K";
        if (longEdge >= 1800) return "1080P";
        return w + "×" + h;
    }

    static String formatTvDisplayOutput(
            int displayW, int displayH, float refreshHz, int[] supportedHdrTypes) {
        List<String> parts = new ArrayList<>(2);
        boolean validHz = Float.isFinite(refreshHz) && refreshHz > 1f;
        if (displayW > 0 && displayH > 0) {
            String resTag = shortDisplayResolutionTag(displayW, displayH);
            if (validHz) {
                parts.add(resTag + "@" + formatRefreshShort(refreshHz) + "Hz");
            } else {
                parts.add(resTag);
            }
        } else if (validHz) {
            parts.add(formatRefreshShort(refreshHz) + "Hz");
        }
        String hdrCaps = formatDisplayHdrCaps(supportedHdrTypes);
        if (!hdrCaps.isEmpty()) {
            parts.add(hdrCaps);
        }
        return joinBullets(parts);
    }

    /**
     * Formats truthful TV display output accounting for Android TV's split 1080p UI framebuffer vs
     * native 4K HWC hardware video overlay plane (e.g. MediaTek / Sony / TCL / Hisense / Xiaomi 4K
     * panels reporting {@code 1920x1080} via {@code Display.getMode()} while {@code
     * vendor.display-size} / {@code sys.display-size} is {@code 3840x2160}).
     */
    static Row buildTvDisplayOutputRow(
            int activeW,
            int activeH,
            int physicalW,
            int physicalH,
            int maxSupportedW,
            int maxSupportedH,
            float refreshHz,
            int[] supportedHdrTypes,
            int videoW,
            int videoH,
            boolean hardwareVideoOverlay,
            boolean gpuRendered) {
        int activeLong = Math.max(activeW, activeH);
        int physicalLong = Math.max(physicalW, physicalH);
        int maxModeLong = Math.max(maxSupportedW, maxSupportedH);
        int videoLong = Math.max(videoW, videoH);
        String hdrCaps = formatDisplayHdrCaps(supportedHdrTypes);
        boolean validHz = Float.isFinite(refreshHz) && refreshHz > 1f;
        String hzSuffix = validHz ? ("@" + formatRefreshShort(refreshHz) + "Hz") : "";

        // Case 1: Device exposes a switchable higher Display.Mode (e.g. 4K HDMI mode) while
        // currently in a lower active mode — report honestly instead of claiming HWC 4K output.
        if (activeW > 0 && activeH > 0 && maxModeLong > activeLong && videoLong >= 2400) {
            String activeTag = shortDisplayResolutionTag(activeW, activeH);
            String maxTag = shortDisplayResolutionTag(maxSupportedW, maxSupportedH);
            List<String> parts = new ArrayList<>(2);
            parts.add(activeTag + hzSuffix + "（设备支持 " + maxTag + "）");
            if (!hdrCaps.isEmpty()) parts.add(hdrCaps);
            return new Row("电视输出", joinBullets(parts), TONE_WARN);
        }

        // Case 2: Single-resolution Android UI mode where physical TV panel is verified higher
        // (e.g. 4K panel with 1080p UI compositor via vendor.display-size / sys.display-size /
        // Bravia QFHD).
        if (activeW > 0 && activeH > 0 && physicalLong > activeLong && maxModeLong <= activeLong) {
            String physTag = shortDisplayResolutionTag(physicalW, physicalH);
            String activeTag = shortDisplayResolutionTag(activeW, activeH);
            List<String> parts = new ArrayList<>(2);
            int tone;
            if (videoW <= 0 || videoH <= 0) {
                parts.add(physTag + hzSuffix + "（面板 · UI " + activeTag + "）");
                tone = TONE_NORMAL;
            } else if (hardwareVideoOverlay) {
                parts.add(physTag + hzSuffix + "（硬件直出 · UI " + activeTag + "）");
                tone = TONE_GOOD;
            } else if (gpuRendered) {
                parts.add(activeTag + hzSuffix + "（GPU 渲染 · 面板 " + physTag + "）");
                tone = TONE_WARN;
            } else {
                parts.add(activeTag + hzSuffix + "（UI 合成 · 面板 " + physTag + "）");
                tone = TONE_WARN;
            }
            if (!hdrCaps.isEmpty()) parts.add(hdrCaps);
            return new Row("电视输出", joinBullets(parts), tone);
        }

        // Case 3: Fixed 1080p Android UI mode (no higher Display.Mode and vendor.display-size
        // unavailable/restricted), while actively playing 4K video through SurfaceView hardware
        // video overlay on an HDR-capable TV: clearly label UI vs HWC video plane without
        // fabricating an unverified panel resolution.
        if (activeW > 0
                && activeH > 0
                && activeLong < 3600
                && maxModeLong <= activeLong
                && videoLong >= 3600
                && hardwareVideoOverlay
                && !hdrCaps.isEmpty()) {
            String activeTag = shortDisplayResolutionTag(activeW, activeH);
            List<String> parts = new ArrayList<>(2);
            parts.add("UI " + activeTag + hzSuffix + "（硬件视频图层直出）");
            parts.add(hdrCaps);
            return new Row("电视输出", joinBullets(parts), TONE_GOOD);
        }

        String standard = formatTvDisplayOutput(activeW, activeH, refreshHz, supportedHdrTypes);
        return standard.isEmpty() ? null : new Row("电视输出", standard, TONE_NORMAL);
    }

    static String formatDisplayHdrCaps(int[] types) {
        if (types == null || types.length == 0) return "";
        Set<String> labels = new LinkedHashSet<>();
        for (int t : types) {
            switch (t) {
                case HDR_TYPE_DOLBY_VISION:
                    labels.add("DV");
                    break;
                case HDR_TYPE_HDR10_PLUS:
                    labels.add("HDR10+");
                    break;
                case HDR_TYPE_HDR10:
                    labels.add("HDR10");
                    break;
                case HDR_TYPE_HLG:
                    labels.add("HLG");
                    break;
                default:
                    break;
            }
        }
        if (labels.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("支持 ");
        int idx = 0;
        for (String label : labels) {
            if (idx++ > 0) sb.append('/');
            sb.append(label);
        }
        return sb.toString();
    }

    static String formatFpsPair(double measuredFps, double sourceFps) {
        boolean hasMeasured =
                measuredFps > 0.5 && !Double.isNaN(measuredFps) && !Double.isInfinite(measuredFps);
        boolean hasSource =
                sourceFps > 0.5 && !Double.isNaN(sourceFps) && !Double.isInfinite(sourceFps);
        if (hasMeasured && hasSource) {
            return String.format(
                    Locale.US, "%.2f / %s fps", measuredFps, formatFpsNumber(sourceFps));
        }
        if (hasSource) {
            return formatFpsNumber(sourceFps) + " fps";
        }
        if (hasMeasured) {
            return String.format(Locale.US, "%.2f fps（实测）", measuredFps);
        }
        return "";
    }

    static String formatFpsNumber(double fps) {
        if (Math.abs(fps - 23.976) < 0.003) return "23.976";
        if (Math.abs(fps - 29.97) < 0.005) return "29.97";
        if (Math.abs(fps - 59.94) < 0.01) return "59.94";
        if (Math.abs(fps - Math.rint(fps)) < 0.005) {
            return String.format(Locale.US, "%.0f", Math.rint(fps));
        }
        return String.format(Locale.US, "%.2f", fps);
    }

    private static String formatRefreshShort(float hz) {
        if (Math.abs(hz - Math.rint(hz)) < 0.08f) {
            return String.format(Locale.US, "%.0f", Math.rint(hz));
        }
        return String.format(Locale.US, "%.2f", hz);
    }

    static String formatBitrate(long bps) {
        if (bps <= 0L) return "";
        if (bps >= 1_000_000L) {
            return String.format(Locale.US, "%.1f Mbps", bps / 1_000_000.0);
        }
        if (bps >= 1_000L) {
            return String.format(Locale.US, "%.0f kbps", bps / 1_000.0);
        }
        return bps + " bps";
    }

    static String formatBytesPerSec(long bytesPerSec) {
        if (bytesPerSec <= 0L) return "0 KB/s";
        if (bytesPerSec < 1024L) return bytesPerSec + " B/s";
        double kb = bytesPerSec / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB/s", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB/s", mb);
        return String.format(Locale.US, "%.2f GB/s", mb / 1024.0);
    }

    static String formatByteSize(long bytes) {
        if (bytes <= 0L) return "0 B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.0f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private static String formatMiB(long bytes) {
        double mib = bytes / (1024.0 * 1024.0);
        if (mib >= 100.0) return String.format(Locale.US, "%.0f", mib);
        return String.format(Locale.US, "%.1f", mib);
    }

    static String formatSampleRate(int hz) {
        if (hz <= 0) return "";
        double khz = hz / 1000.0;
        if (Math.abs(khz - Math.rint(khz)) < 0.01) {
            return String.format(Locale.US, "%.0f kHz", Math.rint(khz));
        }
        return String.format(Locale.US, "%.1f kHz", khz);
    }

    static String formatChannelShort(int channels, String hrChannels) {
        if (hrChannels != null && !hrChannels.trim().isEmpty()) {
            String hr = hrChannels.trim().toLowerCase(Locale.ROOT);
            if ("stereo".equals(hr)) return "2.0";
            if ("mono".equals(hr)) return "1.0";
            if (hr.startsWith("5.1")) return "5.1";
            if (hr.startsWith("7.1")) return "7.1";
            return hrChannels.trim();
        }
        switch (channels) {
            case 8:
                return "7.1";
            case 6:
                return "5.1";
            case 2:
                return "2.0";
            case 1:
                return "1.0";
            default:
                return channels > 0 ? (channels + "ch") : "";
        }
    }

    static String formatAudioCodecName(String mime, String mpvFull) {
        String m = mime == null ? "" : mime.trim().toLowerCase(Locale.ROOT);
        String f = mpvFull == null ? "" : mpvFull.trim().toLowerCase(Locale.ROOT);
        String all = m + " " + f;
        if (all.trim().isEmpty()) return "";
        boolean isTrueHd = all.contains("truehd") || all.contains("true-hd");
        if (isTrueHd && all.contains("atmos")) return "TrueHD Atmos";
        if (isTrueHd) return "Dolby TrueHD";
        if (all.contains("eac3-joc") || (all.contains("eac3") && all.contains("atmos"))) {
            return "DD+ Atmos (E-AC-3 JOC)";
        }
        if (all.contains("eac3") || all.contains("e-ac-3")) return "Dolby Digital+ (E-AC-3)";
        if (all.contains("ac3") || all.contains("ac-3")) return "Dolby Digital (AC-3)";
        if (all.contains("ac4") || all.contains("ac-4")) return "Dolby AC-4";
        if (all.contains("dts:x")
                || all.contains("dts-x")
                || all.contains("dtsx")
                || all.contains("dts.uhd")) return "DTS:X";
        if (all.contains("dts.hd") || all.contains("dts-hd") || all.contains("dtshd"))
            return "DTS-HD";
        if (all.contains("dts")) return "DTS";
        if (all.contains("flac")) return "FLAC";
        if (all.contains("opus")) return "Opus";
        if (all.contains("mp4a") || all.contains("aac")) return "AAC";
        if (all.contains("vorbis")) return "Vorbis";
        if (all.contains("alac")) return "ALAC";
        if (all.contains("pcm") || all.contains("raw")) return "LPCM";
        if (all.contains("mpeg") || all.contains("mp3")) return "MP3";
        if (m.startsWith("audio/")) return m.substring(6).toUpperCase(Locale.ROOT);
        return mime != null && !mime.trim().isEmpty() ? mime.trim().toUpperCase(Locale.ROOT) : "";
    }

    static boolean isBitstreamEncoding(int enc) {
        return enc == ENCODING_AC3
                || enc == ENCODING_E_AC3
                || enc == ENCODING_E_AC3_JOC
                || enc == ENCODING_DOLBY_TRUEHD
                || enc == ENCODING_DTS
                || enc == ENCODING_DTS_HD
                || enc == ENCODING_DTS_UHD_P2
                || enc == ENCODING_DTS_X
                || enc == ENCODING_AC4;
    }

    static String formatAudioEncoding(int enc) {
        switch (enc) {
            case ENCODING_PCM_16BIT:
                return "PCM 16-bit";
            case ENCODING_PCM_8BIT:
                return "PCM 8-bit";
            case ENCODING_PCM_FLOAT:
                return "PCM Float";
            case ENCODING_PCM_24BIT:
                return "PCM 24-bit";
            case ENCODING_PCM_32BIT:
                return "PCM 32-bit";
            case ENCODING_AC3:
                return "源码直通 (AC-3)";
            case ENCODING_E_AC3:
                return "源码直通 (E-AC-3)";
            case ENCODING_E_AC3_JOC:
                return "源码直通 (DD+ Atmos)";
            case ENCODING_DOLBY_TRUEHD:
                return "源码直通 (TrueHD)";
            case ENCODING_DTS:
                return "源码直通 (DTS)";
            case ENCODING_DTS_HD:
                return "源码直通 (DTS-HD)";
            case ENCODING_DTS_UHD_P2:
                return "源码直通 (DTS-HD MA)";
            case ENCODING_DTS_X:
                return "源码直通 (DTS:X)";
            case ENCODING_AC4:
                return "源码直通 (AC-4)";
            default:
                return "";
        }
    }

    private static String formatMpvAoName(String ao) {
        String l = ao.toLowerCase(Locale.ROOT);
        if ("audiotrack".equals(l)) return "AudioTrack";
        if ("opensles".equals(l)) return "OpenSL ES";
        return ao;
    }

    private static String formatColorSpace(int cs) {
        switch (cs) {
            case COLOR_SPACE_BT2020:
                return "BT.2020";
            case COLOR_SPACE_BT709:
                return "BT.709";
            case COLOR_SPACE_BT601_PAL:
            case COLOR_SPACE_BT601_NTSC:
                return "BT.601";
            default:
                return "";
        }
    }

    private static String formatColorTransfer(int ct) {
        switch (ct) {
            case COLOR_TRANSFER_ST2084:
                return "PQ (ST.2084)";
            case COLOR_TRANSFER_HLG:
                return "HLG";
            case COLOR_TRANSFER_SDR:
                return "BT.709";
            case COLOR_TRANSFER_SRGB:
                return "sRGB";
            case COLOR_TRANSFER_LINEAR:
                return "Linear";
            case COLOR_TRANSFER_GAMMA_2_2:
                return "Gamma 2.2";
            default:
                return "";
        }
    }

    private static String formatColorRange(int cr) {
        switch (cr) {
            case COLOR_RANGE_LIMITED:
                return "Limited";
            case COLOR_RANGE_FULL:
                return "Full";
            default:
                return "";
        }
    }

    private static String formatMpvPrimaries(String prim) {
        String p = prim == null ? "" : prim.trim().toLowerCase(Locale.ROOT);
        if (p.isEmpty()) return "";
        if (p.contains("2020")) return "BT.2020";
        if (p.contains("709")) return "BT.709";
        if (p.contains("601")) return "BT.601";
        if (p.contains("p3")) return "DCI-P3";
        return prim.trim().toUpperCase(Locale.ROOT);
    }

    private static String formatMpvGamma(String gamma) {
        String g = gamma == null ? "" : gamma.trim().toLowerCase(Locale.ROOT);
        if (g.isEmpty()) return "";
        if (g.contains("pq") || g.contains("st2084")) return "PQ (ST.2084)";
        if (g.contains("hlg")) return "HLG";
        if (g.contains("1886")) return "BT.1886";
        if (g.contains("srgb")) return "sRGB";
        if (g.contains("dovi")) return "IPT-PQ";
        return gamma.trim().toUpperCase(Locale.ROOT);
    }

    private static String formatMpvLevels(String levels) {
        String l = levels == null ? "" : levels.trim().toLowerCase(Locale.ROOT);
        if ("limited".equals(l)) return "Limited";
        if ("full".equals(l)) return "Full";
        return "";
    }

    static String formatAspectRatio(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        double r = (double) w / (double) h;
        if (Math.abs(r - (16.0 / 9.0)) < 0.03) return "16:9";
        if (Math.abs(r - (4.0 / 3.0)) < 0.03) return "4:3";
        if (Math.abs(r - (21.0 / 9.0)) < 0.05) return "21:9";
        if (Math.abs(r - 2.39) < 0.05) return "2.39:1";
        if (Math.abs(r - 2.35) < 0.04) return "2.35:1";
        if (Math.abs(r - 1.85) < 0.04) return "1.85:1";
        return String.format(Locale.US, "%.2f:1", r);
    }

    private static String formatSignedMs(double ms) {
        if (Math.abs(ms) < 0.05) return "+0.0 ms";
        return String.format(Locale.US, "%+.1f ms", ms);
    }

    private static String formatInteger(int value) {
        return String.format(Locale.US, "%,d", value);
    }

    private static boolean isSoftwareDecoderName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("ffmpeg")
                || lower.contains("dav1d")
                || lower.contains("libvpx")
                || lower.startsWith("c2.android.")
                || lower.startsWith("omx.google.");
    }

    private static boolean isVideoSoftwareDecode(JSONObject d, boolean isMpv) {
        if (isMpv) {
            String hw = d.optString("hwdec_current", "").trim();
            if (hw.isEmpty()) hw = d.optString("hwdec", "").trim();
            String l = hw.toLowerCase(Locale.ROOT);
            return l.isEmpty() || "no".equals(l) || "none".equals(l);
        }
        return d.optBoolean(
                "video_decoder_software", isSoftwareDecoderName(d.optString("video_decoder", "")));
    }

    private static boolean hasAnyDisplayHdr(int[] types) {
        return types != null && types.length > 0;
    }

    private static boolean containsInt(int[] arr, int target) {
        if (arr == null) return false;
        for (int v : arr) {
            if (v == target) return true;
        }
        return false;
    }

    private static int parseIntSafe(String s, int fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String joinBullets(List<String> parts) {
        if (parts == null || parts.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(p.trim());
        }
        return sb.toString();
    }
}
