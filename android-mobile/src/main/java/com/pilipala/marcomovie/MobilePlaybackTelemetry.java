package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Pure-JVM runtime telemetry model for the redesigned mobile Playback Media Info sheet.
 *
 * <p>Strictly builds every badge and parameter row from real player runtime diagnostics
 * ({@link MoviePlayer#decoderDiagnostics()}, {@link MpvPlayer#decoderDiagnostics()},
 * {@link SystemPlayer#decoderDiagnostics()}) plus real device/OS/display/network/memory metrics —
 * NEVER guessing resolution, HDR, codec, or audio badges from filenames or line titles.
 */
final class MobilePlaybackTelemetry {
    private MobilePlaybackTelemetry() {}

    static final class HostContext {
        String mediaTitle = "";
        String mediaSubtitle = "";
        String streamUrl = "";
        boolean isLive;
        boolean surfaceIsSurfaceView = true;
        String surfaceLabel = "";
        String videoTrackSelection = "";
        String pictureEffectLabel = "标准";
        String audioEffectLabel = "关闭";
        int loudnessBoostDb;
        double measuredRenderedFps = -1.0;
        long liveNetworkBytesPerSec = -1L;
        long sessionNetworkBytes = -1L;
        String networkTransportLabel = "";
        String adStripSummary = "";
        // Device & OS
        String deviceModel = "";
        String deviceSoC = "";
        String primaryAbi = "";
        String androidVersion = "";
        int sdkInt;
        // Screen / Display
        int displayWidth;
        int displayHeight;
        float displayRefreshHz;
        boolean wideColorGamut;
        String supportedHdrTypes = "";
        // Memory & Battery
        long appPssBytes = -1L;
        long javaHeapUsedBytes = -1L;
        long javaHeapMaxBytes = -1L;
        long systemAvailMemBytes = -1L;
        long systemTotalMemBytes = -1L;
        int batteryPercent = -1;
        boolean batteryCharging;
    }

    static final class Badge {
        final String label;
        final int accentTone; // 0=neutral, 1=accent(res/engine), 2=hdr/dv, 3=audio, 4=hw/ok

        Badge(String label, int accentTone) {
            this.label = label;
            this.accentTone = accentTone;
        }
    }

    static final class MetricTile {
        final String label;
        final String value;
        final String sub;

        MetricTile(String label, String value, String sub) {
            this.label = label;
            this.value = value;
            this.sub = sub == null ? "" : sub;
        }
    }

    static final class Row {
        final String label;
        final String value;

        Row(String label, String value) {
            this.label = label;
            this.value = value;
        }
    }

    static final class Card {
        final String id;
        final String title;
        final List<Row> rows;

        Card(String id, String title, List<Row> rows) {
            this.id = id;
            this.title = title;
            this.rows = Collections.unmodifiableList(rows);
        }
    }

    static final class Snapshot {
        final String title;
        final String subtitle;
        final String engineBadge;
        final String stateLabel;
        final List<Badge> specBadges;
        final List<MetricTile> liveTiles;
        final List<Card> cards;

        Snapshot(
                String title,
                String subtitle,
                String engineBadge,
                String stateLabel,
                List<Badge> specBadges,
                List<MetricTile> liveTiles,
                List<Card> cards) {
            this.title = title;
            this.subtitle = subtitle;
            this.engineBadge = engineBadge;
            this.stateLabel = stateLabel;
            this.specBadges = Collections.unmodifiableList(specBadges);
            this.liveTiles = Collections.unmodifiableList(liveTiles);
            this.cards = Collections.unmodifiableList(cards);
        }

        String toPlainText() {
            StringBuilder sb = new StringBuilder();
            sb.append("【播放媒体信息】").append(title.isEmpty() ? "未命名视频" : title);
            if (!subtitle.isEmpty()) sb.append(" · ").append(subtitle);
            sb.append('\n');
            sb.append("内核：").append(engineBadge).append(" · ").append(stateLabel).append('\n');
            if (!specBadges.isEmpty()) {
                sb.append("实时参数徽章：");
                for (int i = 0; i < specBadges.size(); i++) {
                    if (i > 0) sb.append(" | ");
                    sb.append(specBadges.get(i).label);
                }
                sb.append('\n');
            }
            for (Card c : cards) {
                sb.append("\n[").append(c.title).append("]\n");
                for (Row r : c.rows) {
                    sb.append(r.label).append("：").append(r.value).append('\n');
                }
            }
            return sb.toString().trim();
        }
    }

    static Snapshot build(JSONObject diag, HostContext host) {
        JSONObject d = diag == null ? new JSONObject() : diag;
        HostContext h = host == null ? new HostContext() : host;

        String engine = d.optString("engine", "").trim().toLowerCase(Locale.ROOT);
        boolean isMpv = "mpv".equals(engine);
        boolean isIjk = "ijk".equals(engine);
        boolean isSystem = "system".equals(engine);
        boolean fallbackFromMpv = d.optBoolean("single_fallback_from_mpv", false);

        String engineBadge;
        if (isMpv) {
            String vo = d.optString("vo", "").trim();
            engineBadge = vo.isEmpty() ? "libmpv" : ("libmpv · " + vo);
        } else if (isIjk) {
            engineBadge = "Media3 + FFmpeg (IJK 兼容)";
        } else if (isSystem) {
            engineBadge = "Android SystemPlayer";
        } else {
            engineBadge = fallbackFromMpv ? "Media3 ExoPlayer（本次回退）" : "Media3 ExoPlayer";
        }

        boolean playing = d.optBoolean("playing", false);
        double speed = d.optDouble("playback_speed", 1.0);
        String speedTxt =
                Math.abs(speed - 1.0) < 0.01 ? "1.0x" : String.format(Locale.US, "%.2fx", speed);
        String stateLabel = (h.isLive ? "直播中" : (playing ? "正在播放" : "已暂停")) + " · " + speedTxt;

        // 1. Video real facts
        int srcW = d.optInt("width", 0);
        int srcH = d.optInt("height", 0);
        int dispW = d.optInt("display_width", srcW);
        int dispH = d.optInt("display_height", srcH);
        if (srcW <= 0 && dispW > 0) srcW = dispW;
        if (srcH <= 0 && dispH > 0) srcH = dispH;

        String videoMime = d.optString("video_mime", "").trim();
        String videoCodecs = d.optString("video_codecs", "").trim();
        String videoCodecLabel = formatVideoCodec(videoMime, videoCodecs);
        int bitDepth = resolveBitDepth(d);
        int dvProfile = d.optInt("dolby_vision_profile", -1);
        int dvCompat = d.optInt("dolby_vision_compat_id", -1);
        String dynamicRange = resolveDynamicRange(d, dvProfile, dvCompat, videoMime, videoCodecs);
        String colorSpec = resolveColorSpec(d, isMpv);
        long videoBitrateBps =
                resolvePositiveBitrate(
                        d.optLong("video_bitrate", -1L),
                        d.optLong("video_average_bitrate", -1L),
                        d.optLong("video_peak_bitrate", -1L));

        // 2. Decode & render facts
        String videoDecoder = d.optString("video_decoder", d.optString("hwdec", "")).trim();
        boolean swVideo = isSoftwareVideoDecoder(isMpv, isSystem, videoDecoder);
        String decodeModeLabel =
                isSystem
                        ? "系统硬件/平台解码"
                        : (videoDecoder.isEmpty() ? "初始化中" : (swVideo ? "软件解码" : "硬件解码"));
        double sourceFps = d.optDouble("frame_rate", -1.0);
        double liveFps =
                d.has("live_fps") && d.optDouble("live_fps", -1.0) > 0.0
                        ? d.optDouble("live_fps", -1.0)
                        : h.measuredRenderedFps;
        String dropsLabel = formatDrops(d, isMpv);
        String avSyncLabel = formatSyncOffset(d, isMpv);
        long firstFrameMs = d.optLong("first_frame_ms", -1L);

        // 3. Audio real facts
        String audioMime = d.optString("audio_mime", "").trim();
        String audioCodecs = d.optString("audio_codecs", "").trim();
        String audioCodecLabel = formatAudioCodec(audioMime, audioCodecs);
        int audioCh = d.optInt("channels", -1);
        String audioHrCh = d.optString("audio_hr_channels", "").trim();
        String channelLabel = formatChannels(audioCh, audioHrCh);
        int audioRate = d.optInt("sample_rate", -1);
        long audioBitrateBps =
                resolvePositiveBitrate(
                        d.optLong("audio_bitrate", -1L),
                        d.optLong("audio_average_bitrate", -1L),
                        -1L);
        String audioLang = d.optString("audio_language", "").trim();
        String audioDecoder = d.optString("audio_decoder", "").trim();
        String audioOutputLabel = formatAudioOutput(d, isMpv);

        // 4. Network & buffer facts
        long bufferedMs = d.optLong("buffered_ms", -1L);
        int bufferedPct = d.optInt("buffered_pct", -1);
        long bufBytes = d.optLong("buffer_allocated_bytes", -1L);
        long bufTarget = d.optLong("buffer_target_bytes", d.optLong("buffer_total_bytes", -1L));
        long cacheSpeedBps = d.optLong("cache_speed_bps", -1L);
        long exoBwBps = d.optLong("bandwidth_estimate_bps", -1L);
        long effectiveSpeedBytesPerSec =
                cacheSpeedBps > 0L
                        ? cacheSpeedBps
                        : (h.liveNetworkBytesPerSec >= 0L
                                ? h.liveNetworkBytesPerSec
                                : (exoBwBps > 0L ? exoBwBps / 8L : -1L));
        long fileSizeBytes = d.optLong("file_size_bytes", -1L);
        String effectiveUri =
                !d.optString("media_uri", "").trim().isEmpty()
                        ? d.optString("media_uri", "").trim()
                        : h.streamUrl;
        String containerTransport =
                formatContainerAndTransport(
                        d.optString("file_format", ""),
                        d.optString("container_mime", ""),
                        effectiveUri,
                        fileSizeBytes);

        // Build strictly real runtime badges (ZERO filename regex!)
        List<Badge> badges = new ArrayList<>();
        String resTier = resolutionTier(srcW, srcH);
        if (!resTier.isEmpty()) badges.add(new Badge(resTier, 1));
        if (!"SDR".equals(dynamicRange) && !"未知".equals(dynamicRange)) {
            badges.add(new Badge(shortDynamicRangeBadge(dynamicRange), 2));
        } else if (srcW > 0 && srcH > 0) {
            badges.add(new Badge("SDR", 0));
        }
        if (!"未识别".equals(videoCodecLabel)) {
            String codecChip =
                    bitDepth > 0 ? (videoCodecLabel + " " + bitDepth + "bit") : videoCodecLabel;
            badges.add(new Badge(codecChip, 0));
        }
        if (!"未识别".equals(audioCodecLabel)) {
            String audChip =
                    channelLabel.isEmpty()
                            ? audioCodecLabel
                            : (audioCodecLabel + " " + channelLabel);
            badges.add(new Badge(audChip, 3));
        }
        if (!isSystem && !videoDecoder.isEmpty()) {
            badges.add(new Badge(swVideo ? "软解" : "硬解", swVideo ? 0 : 4));
        }

        // 4 live metric tiles
        List<MetricTile> tiles = new ArrayList<>();
        tiles.add(
                new MetricTile(
                        "视频码率",
                        videoBitrateBps > 0L ? formatBitrate(videoBitrateBps) : "—",
                        audioBitrateBps > 0L ? ("音频 " + formatBitrate(audioBitrateBps)) : "动态码率"));
        tiles.add(
                new MetricTile(
                        "实时帧率",
                        liveFps > 0.5
                                ? String.format(Locale.US, "%.1f fps", liveFps)
                                : (sourceFps > 0.5
                                        ? String.format(Locale.US, "%.2f fps", sourceFps)
                                        : "—"),
                        sourceFps > 0.5
                                ? String.format(Locale.US, "片源 %.2f fps", sourceFps)
                                : "实测渲染"));
        tiles.add(
                new MetricTile(
                        "网络速率",
                        effectiveSpeedBytesPerSec >= 0L
                                ? formatTransferRate(effectiveSpeedBytesPerSec)
                                : "—",
                        !h.networkTransportLabel.isEmpty() ? h.networkTransportLabel : "实时吞吐"));
        tiles.add(
                new MetricTile(
                        "缓冲余量",
                        bufferedMs >= 0L
                                ? formatSeconds(bufferedMs)
                                : (bufferedPct >= 0 ? bufferedPct + "%" : "—"),
                        bufBytes > 0L
                                ? formatBytes(bufBytes)
                                : (bufferedPct >= 0 ? ("已缓冲 " + bufferedPct + "%") : "实时缓存")));

        // Card 1: 视频信号
        List<Row> videoRows = new ArrayList<>();
        videoRows.add(
                new Row(
                        "分辨率",
                        formatResolution(
                                srcW, srcH, dispW, dispH, d.optInt("rotation_degrees", 0))));
        String codecDetail = videoCodecLabel;
        if (bitDepth > 0) codecDetail += " · " + bitDepth + "-bit";
        if (!videoCodecs.isEmpty() && !videoCodecs.equalsIgnoreCase(videoCodecLabel)) {
            codecDetail += " (" + videoCodecs + ")";
        }
        String pixFmt = d.optString("pixel_format", "").trim();
        String hwPixFmt = d.optString("hw_pixel_format", "").trim();
        if (!pixFmt.isEmpty()) {
            codecDetail += " · " + pixFmt;
            if (!hwPixFmt.isEmpty() && !hwPixFmt.equalsIgnoreCase(pixFmt)) {
                codecDetail += "/" + hwPixFmt;
            }
        }
        videoRows.add(new Row("视频编码与位深", codecDetail));
        videoRows.add(new Row("动态范围", dynamicRange));
        videoRows.add(new Row("色彩空间 / 传输", colorSpec));
        videoRows.add(
                new Row(
                        "视频码率",
                        videoBitrateBps > 0L
                                ? formatBitrate(videoBitrateBps)
                                : (d.optLong("bandwidth_estimate_bps", -1L) > 0L
                                        ? "估算带宽 "
                                                + formatBitrate(
                                                        d.optLong("bandwidth_estimate_bps", -1L))
                                        : "容器未上报")));
        StringBuilder postProc = new StringBuilder();
        if (d.optBoolean("anime4k", false)) postProc.append("Anime4K CNN x2");
        if (d.optBoolean("hdr_tone_mapping", false)) {
            if (postProc.length() > 0) postProc.append(" · ");
            postProc.append("libplacebo BT.2390 色调映射");
        }
        if (d.optBoolean("dovi_p5_fallback_shader", false)) {
            if (postProc.length() > 0) postProc.append(" · ");
            postProc.append("DV P5 着色器重塑");
        }
        if (!h.pictureEffectLabel.isEmpty() && !"标准".equals(h.pictureEffectLabel)) {
            if (postProc.length() > 0) postProc.append(" · ");
            postProc.append("画面风格 ").append(h.pictureEffectLabel);
        }
        videoRows.add(new Row("画面后处理", postProc.length() == 0 ? "原生直出" : postProc.toString()));

        // Card 2: 解码与渲染
        List<Row> renderRows = new ArrayList<>();
        renderRows.add(new Row("播放内核", engineBadge));
        renderRows.add(
                new Row(
                        "视频解码",
                        videoDecoder.isEmpty()
                                ? decodeModeLabel
                                : (decodeModeLabel + " · " + videoDecoder)));
        String renderSurface =
                !h.surfaceLabel.isEmpty()
                        ? h.surfaceLabel
                        : (h.surfaceIsSurfaceView ? "SurfaceView（低功耗直通）" : "TextureView（滤镜合成）");
        if (isMpv && !d.optString("vo", "").trim().isEmpty()) {
            renderSurface = d.optString("vo", "").trim() + " · " + renderSurface;
        }
        renderRows.add(new Row("渲染管线", renderSurface));
        renderRows.add(new Row("帧率统计", formatFpsSummary(liveFps, sourceFps)));
        renderRows.add(new Row("丢帧与同步", dropsLabel + " · " + avSyncLabel));
        renderRows.add(new Row("首帧耗时", firstFrameMs >= 0L ? (firstFrameMs + " ms") : "等待首帧"));
        if (!h.videoTrackSelection.isEmpty()) {
            renderRows.add(new Row("视频轨选择", h.videoTrackSelection));
        }

        // Card 3: 音频链路
        List<Row> audioRows = new ArrayList<>();
        StringBuilder srcAudio = new StringBuilder(audioCodecLabel);
        if (!channelLabel.isEmpty()) srcAudio.append(" · ").append(channelLabel);
        if (audioRate > 0) srcAudio.append(" · ").append(formatSampleRate(audioRate));
        if (audioBitrateBps > 0L) srcAudio.append(" · ").append(formatBitrate(audioBitrateBps));
        if (!audioLang.isEmpty()) srcAudio.append(" · ").append(audioLang);
        audioRows.add(new Row("源音轨参数", srcAudio.toString()));
        audioRows.add(
                new Row(
                        "音频解码",
                        audioDecoder.isEmpty() ? (isSystem ? "系统音频解码" : "待识别") : audioDecoder));
        audioRows.add(new Row("实际音频输出", audioOutputLabel));
        StringBuilder audioDsp = new StringBuilder();
        if (!h.audioEffectLabel.isEmpty() && !"关闭".equals(h.audioEffectLabel)) {
            audioDsp.append(h.audioEffectLabel);
        }
        if (h.loudnessBoostDb > 0) {
            if (audioDsp.length() > 0) audioDsp.append(" · ");
            audioDsp.append("响度增益 +").append(h.loudnessBoostDb).append(" dB");
        }
        String mpvAf = d.optString("audio_filters", "").trim();
        if (!mpvAf.isEmpty()) {
            if (audioDsp.length() > 0) audioDsp.append(" · ");
            audioDsp.append(mpvAf);
        }
        audioRows.add(new Row("声场后处理", audioDsp.length() == 0 ? "直出（无音效）" : audioDsp.toString()));

        // Card 4: 网络与缓冲
        List<Row> netRows = new ArrayList<>();
        netRows.add(new Row("封装与传输", containerTransport));
        String speedDetail =
                effectiveSpeedBytesPerSec >= 0L
                        ? formatTransferRate(effectiveSpeedBytesPerSec)
                        : "—";
        if (h.sessionNetworkBytes > 0L) {
            speedDetail += " · 本次累计 " + formatBytes(h.sessionNetworkBytes);
        }
        netRows.add(new Row("实时网络", speedDetail));
        StringBuilder bufDetail = new StringBuilder();
        if (bufferedMs >= 0L) bufDetail.append(formatSeconds(bufferedMs));
        if (bufferedPct >= 0) {
            if (bufDetail.length() > 0) bufDetail.append(" · ");
            bufDetail.append(bufferedPct).append('%');
        }
        if (bufBytes > 0L) {
            if (bufDetail.length() > 0) bufDetail.append(" · ");
            bufDetail.append(formatBytes(bufBytes));
            if (bufTarget > 0L) bufDetail.append(" / ").append(formatBytes(bufTarget));
        }
        netRows.add(new Row("缓冲状态", bufDetail.length() == 0 ? "—" : bufDetail.toString()));
        netRows.add(
                new Row(
                        "网络接入",
                        h.networkTransportLabel.isEmpty() ? "未知" : h.networkTransportLabel));
        if (!h.adStripSummary.isEmpty()) {
            netRows.add(new Row("广告过滤", h.adStripSummary));
        }

        // Card 5: 设备与屏幕
        List<Row> devRows = new ArrayList<>();
        StringBuilder devLine = new StringBuilder();
        devLine.append(h.deviceModel.isEmpty() ? "Android 设备" : h.deviceModel);
        if (!h.deviceSoC.isEmpty()) devLine.append(" · ").append(h.deviceSoC);
        if (!h.primaryAbi.isEmpty()) devLine.append(" (").append(h.primaryAbi).append(')');
        devRows.add(new Row("设备与芯片", devLine.toString()));
        devRows.add(
                new Row(
                        "系统版本",
                        h.androidVersion.isEmpty()
                                ? ("API " + h.sdkInt)
                                : ("Android " + h.androidVersion + " (API " + h.sdkInt + ")")));
        devRows.add(new Row("屏幕参数", formatDisplayParams(h)));
        devRows.add(
                new Row(
                        "屏幕 HDR 能力",
                        h.supportedHdrTypes.isEmpty() ? "SDR（未声明硬件 HDR）" : h.supportedHdrTypes));
        devRows.add(new Row("内存占用", formatMemory(h)));
        if (h.batteryPercent >= 0) {
            devRows.add(
                    new Row("电池状态", h.batteryPercent + "%" + (h.batteryCharging ? "（充电中）" : "")));
        }

        List<Card> cards = new ArrayList<>(5);
        cards.add(new Card("video", "视频信号", videoRows));
        cards.add(new Card("render", "解码与渲染", renderRows));
        cards.add(new Card("audio", "音频链路", audioRows));
        cards.add(new Card("network", "网络与缓冲", netRows));
        cards.add(new Card("device", "设备与屏幕", devRows));

        return new Snapshot(
                h.mediaTitle, h.mediaSubtitle, engineBadge, stateLabel, badges, tiles, cards);
    }

    static String resolutionTier(int w, int h) {
        if (w <= 0 || h <= 0) return "";
        int longEdge = Math.max(w, h);
        int shortEdge = Math.min(w, h);
        if (longEdge >= 7200 || shortEdge >= 4000) return "8K";
        if (longEdge >= 3600 || shortEdge >= 2000) return "4K";
        if (longEdge >= 2400 || shortEdge >= 1350) return "2K";
        if (longEdge >= 1800 || shortEdge >= 1000) return "1080P";
        if (longEdge >= 1200 || shortEdge >= 680) return "720P";
        return shortEdge + "P";
    }

    private static String formatResolution(int srcW, int srcH, int dispW, int dispH, int rotation) {
        if (srcW <= 0 || srcH <= 0) return "待首帧识别";
        StringBuilder sb = new StringBuilder();
        sb.append(srcW).append(" × ").append(srcH);
        String tier = resolutionTier(srcW, srcH);
        if (!tier.isEmpty()) sb.append(" (").append(tier).append(')');
        if (dispW > 0 && dispH > 0 && (dispW != srcW || dispH != srcH)) {
            sb.append(" · 显示 ").append(dispW).append(" × ").append(dispH);
        }
        double aspect =
                (dispW > 0 && dispH > 0)
                        ? ((double) dispW / dispH)
                        : ((double) srcW / Math.max(1, srcH));
        sb.append(String.format(Locale.US, " · %.2f:1", aspect));
        if (rotation != 0) sb.append(" · 旋转 ").append(rotation).append('°');
        return sb.toString();
    }

    private static String formatVideoCodec(String mime, String codecs) {
        String m = (mime == null ? "" : mime).toLowerCase(Locale.ROOT);
        String c = (codecs == null ? "" : codecs).toLowerCase(Locale.ROOT);
        if (m.contains("dolby-vision")
                || c.startsWith("dvhe")
                || c.startsWith("dvh1")
                || c.startsWith("dav1")) {
            if (c.startsWith("dav1")) return "AV1 (Dolby Vision)";
            return "HEVC (Dolby Vision)";
        }
        if (m.contains("hevc")
                || m.contains("h265")
                || m.contains("h.265")
                || c.startsWith("hvc1")
                || c.startsWith("hev1")) return "HEVC / H.265";
        if (m.contains("av01") || m.contains("av1") || c.startsWith("av01")) return "AV1";
        if (m.contains("avc") || m.contains("h264") || m.contains("h.264") || c.startsWith("avc1"))
            return "H.264 / AVC";
        if (m.contains("vp9") || m.contains("x-vnd.on2.vp9")) return "VP9";
        if (m.contains("vp8")) return "VP8";
        if (m.contains("mpeg2") || m.contains("mpeg-2")) return "MPEG-2";
        if (m.contains("mp4v") || m.contains("mpeg4")) return "MPEG-4";
        if (!m.isEmpty()) return m.replace("video/", "").toUpperCase(Locale.ROOT);
        return "未识别";
    }

    private static int resolveBitDepth(JSONObject d) {
        int luma = d.optInt("luma_bitdepth", -1);
        if (luma > 0) return luma;
        String pix =
                (d.optString("pixel_format", "") + " " + d.optString("hw_pixel_format", ""))
                        .toLowerCase(Locale.ROOT);
        if (pix.contains("p12") || pix.contains("12le") || pix.contains("12be")) return 12;
        if (pix.contains("p010")
                || pix.contains("p10")
                || pix.contains("10le")
                || pix.contains("10be")) return 10;
        if (pix.contains("nv12") || pix.contains("yuv420p") || pix.contains("rgba")) return 8;
        return -1;
    }

    private static String resolveDynamicRange(
            JSONObject d, int dvProfile, int dvCompat, String videoMime, String videoCodecs) {
        String cm = d.optString("video_colormatrix", "").toLowerCase(Locale.ROOT);
        String vm = (videoMime == null ? "" : videoMime).toLowerCase(Locale.ROOT);
        if (dvProfile > 0 || cm.contains("dolbyvision") || vm.contains("dolby-vision")) {
            StringBuilder sb = new StringBuilder("Dolby Vision");
            if (dvProfile > 0) sb.append(" Profile ").append(dvProfile);
            if (dvCompat >= 0) sb.append('.').append(dvCompat);
            return sb.toString();
        }
        Object trRaw = d.opt("color_transfer");
        if (trRaw instanceof Number) {
            int tr = ((Number) trRaw).intValue();
            if (tr == 6) return "HDR10 (PQ / ST 2084)";
            if (tr == 7) return "HLG HDR";
            if (tr > 0) return "SDR";
        } else if (trRaw instanceof String) {
            String tr = ((String) trRaw).toLowerCase(Locale.ROOT);
            if (tr.contains("pq") || tr.contains("2084")) return "HDR10 (PQ / ST 2084)";
            if (tr.contains("hlg") || tr.contains("b67")) return "HLG HDR";
            if (!tr.isEmpty()) return "SDR";
        }
        if (d.optBoolean("hdr", false)) return "HDR";
        return d.optInt("width", 0) > 0 ? "SDR" : "未知";
    }

    private static String shortDynamicRangeBadge(String dr) {
        if (dr.startsWith("Dolby Vision Profile ")) {
            return "DV P" + dr.substring("Dolby Vision Profile ".length()).split("[^0-9.]", 2)[0];
        }
        if (dr.startsWith("Dolby Vision")) return "DOLBY VISION";
        if (dr.startsWith("HLG")) return "HLG HDR";
        if (dr.startsWith("HDR10")) return "HDR10";
        return dr;
    }

    private static String resolveColorSpec(JSONObject d, boolean isMpv) {
        List<String> parts = new ArrayList<>();
        Object cs = d.opt("color_space");
        if (cs instanceof Number) {
            int v = ((Number) cs).intValue();
            if (v == 6) parts.add("BT.2020");
            else if (v == 1) parts.add("BT.709");
            else if (v == 2) parts.add("BT.601");
            else if (v == 4) parts.add("BT.601 (NTSC)");
        } else if (cs instanceof String && !((String) cs).trim().isEmpty()) {
            parts.add(((String) cs).trim().toUpperCase(Locale.ROOT));
        }
        Object tr = d.opt("color_transfer");
        if (tr instanceof Number) {
            int v = ((Number) tr).intValue();
            if (v == 6) parts.add("PQ (ST 2084)");
            else if (v == 7) parts.add("HLG");
            else if (v == 3) parts.add("BT.709 / SDR");
            else if (v == 2) parts.add("sRGB");
        } else if (tr instanceof String && !((String) tr).trim().isEmpty()) {
            parts.add(((String) tr).trim().toUpperCase(Locale.ROOT));
        }
        Object cr = d.opt("color_range");
        if (cr instanceof Number) {
            int v = ((Number) cr).intValue();
            if (v == 1) parts.add("Full");
            else if (v == 2) parts.add("Limited");
        } else if (cr instanceof String && !((String) cr).trim().isEmpty()) {
            parts.add(((String) cr).trim());
        }
        if (isMpv) {
            String cm = d.optString("video_colormatrix", "").trim();
            if (!cm.isEmpty() && !parts.contains(cm.toUpperCase(Locale.ROOT))) {
                parts.add("矩阵 " + cm);
            }
            double sigPeak = d.optDouble("sig_peak", -1.0);
            if (sigPeak > 1.1) {
                int nits = (int) Math.round(sigPeak * 203.0);
                parts.add("峰值 ~" + nits + " nits");
            }
        }
        if (parts.isEmpty()) return "未声明（按标准 SDR 处理）";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static boolean isSoftwareVideoDecoder(boolean isMpv, boolean isSystem, String decoder) {
        if (isSystem) return false;
        String low = decoder == null ? "" : decoder.toLowerCase(Locale.ROOT);
        if (isMpv) {
            return low.isEmpty() || "no".equals(low) || !low.contains("mediacodec");
        }
        return low.contains("c2.android.")
                || low.contains("omx.google.")
                || low.contains("ffmpeg")
                || low.contains("dav1d")
                || low.contains("gav1")
                || low.contains("libvpx")
                || low.contains(".sw")
                || low.contains("software");
    }

    private static String formatFpsSummary(double liveFps, double sourceFps) {
        if (liveFps > 0.5 && sourceFps > 0.5) {
            return String.format(Locale.US, "实测 %.1f fps · 片源 %.2f fps", liveFps, sourceFps);
        }
        if (liveFps > 0.5) return String.format(Locale.US, "实测 %.1f fps", liveFps);
        if (sourceFps > 0.5) return String.format(Locale.US, "片源 %.2f fps", sourceFps);
        return "采样中";
    }

    private static String formatDrops(JSONObject d, boolean isMpv) {
        if (isMpv) {
            long voDrop = d.optLong("vo_dropped_frames", 0L);
            long decDrop = d.optLong("decoder_dropped_frames", 0L);
            long delayed = d.optLong("vo_delayed_frames", 0L);
            return "VO 丢帧 "
                    + voDrop
                    + " · 解码丢帧 "
                    + decDrop
                    + (delayed > 0 ? (" · 延迟 " + delayed) : "");
        }
        long rendered = d.optLong("video_rendered", -1L);
        long dropped = d.optLong("video_dropped", -1L);
        long keyDrop = d.optLong("video_dropped_to_keyframe", 0L);
        if (rendered >= 0L || dropped >= 0L) {
            return "丢帧 "
                    + Math.max(0L, dropped)
                    + " / 已渲染 "
                    + Math.max(0L, rendered)
                    + (keyDrop > 0L ? (" (关键帧跳 " + keyDrop + ")") : "");
        }
        return "丢帧 0";
    }

    private static String formatSyncOffset(JSONObject d, boolean isMpv) {
        if (isMpv && d.has("avsync_ms")) {
            double ms = d.optDouble("avsync_ms", Double.NaN);
            if (!Double.isNaN(ms)) {
                return String.format(Locale.US, "A/V 偏差 %+.1f ms", ms);
            }
        }
        if (!isMpv && d.has("video_offset_ms")) {
            double ms = d.optDouble("video_offset_ms", Double.NaN);
            if (!Double.isNaN(ms)) {
                return String.format(Locale.US, "帧时序 %+.1f ms", ms);
            }
        }
        return "同步正常";
    }

    private static String formatAudioCodec(String mime, String codecs) {
        String m = (mime == null ? "" : mime).toLowerCase(Locale.ROOT);
        String c = (codecs == null ? "" : codecs).toLowerCase(Locale.ROOT);
        if (m.contains("eac3-joc") || c.contains("ec+3")) return "Dolby Digital Plus Atmos";
        if (m.contains("eac3") || m.contains("ec-3")) return "DD+ (E-AC-3)";
        if (m.contains("ac3") || m.contains("ac-3")) return "Dolby Digital (AC-3)";
        if (m.contains("truehd") || m.contains("mlp")) return "Dolby TrueHD";
        if (m.contains("dts-hd") || m.contains("dtshd") || m.contains("vnd.dts.hd"))
            return "DTS-HD";
        if (m.contains("dts")) return "DTS";
        if (m.contains("flac")) return "FLAC 无损";
        if (m.contains("opus")) return "Opus";
        if (m.contains("mp4a") || m.contains("aac")) return "AAC";
        if (m.contains("mpeg") || m.contains("mp3")) return "MP3";
        if (m.contains("raw") || m.contains("pcm")) return "PCM";
        if (!m.isEmpty()) return m.replace("audio/", "").toUpperCase(Locale.ROOT);
        return "未识别";
    }

    private static String formatChannels(int ch, String hr) {
        if (hr != null && !hr.isEmpty()) return hr;
        if (ch == 8) return "7.1 声道";
        if (ch == 6) return "5.1 声道";
        if (ch == 2) return "2.0 立体声";
        if (ch == 1) return "1.0 单声道";
        if (ch > 0) return ch + " 声道";
        return "";
    }

    private static String formatAudioOutput(JSONObject d, boolean isMpv) {
        if (isMpv) {
            String ao = d.optString("audio_ao", "").trim();
            String fmt = d.optString("audio_out_format", "").trim();
            int rate = d.optInt("audio_out_sample_rate", -1);
            int ch = d.optInt("audio_out_channels", -1);
            String hr = d.optString("audio_out_hr_channels", "").trim();
            List<String> parts = new ArrayList<>();
            if (!ao.isEmpty()) parts.add(ao);
            if (!fmt.isEmpty()) parts.add(fmt.toUpperCase(Locale.ROOT));
            String chLbl = formatChannels(ch, hr);
            if (!chLbl.isEmpty()) parts.add(chLbl);
            if (rate > 0) parts.add(formatSampleRate(rate));
            return parts.isEmpty() ? "AudioTrack / OpenSL" : joinDot(parts);
        }
        int enc = d.optInt("audio_out_encoding", -1);
        if (enc < 0) return "AudioTrack 默认 PCM";
        List<String> parts = new ArrayList<>();
        parts.add(audioEncodingName(enc));
        int ch = d.optInt("audio_out_channels", -1);
        if (ch > 0) parts.add(formatChannels(ch, ""));
        int rate = d.optInt("audio_out_sample_rate", -1);
        if (rate > 0) parts.add(formatSampleRate(rate));
        if (d.optBoolean("audio_out_offload", false)) parts.add("Offload 硬件卸载");
        if (d.optBoolean("audio_out_tunneling", false)) parts.add("硬件隧道");
        return joinDot(parts);
    }

    private static String audioEncodingName(int encoding) {
        switch (encoding) {
            case 2:
                return "PCM 16-bit";
            case 3:
                return "PCM 8-bit";
            case 4:
                return "PCM Float";
            case 21:
                return "PCM 24-bit";
            case 22:
                return "PCM 32-bit";
            case 5:
                return "AC-3 直通";
            case 6:
                return "E-AC-3 直通";
            case 7:
                return "DTS 直通";
            case 8:
                return "DTS-HD 直通";
            case 14:
                return "TrueHD 直通";
            case 18:
                return "E-AC-3 JOC (Atmos) 直通";
            default:
                return "AudioTrack (enc=" + encoding + ")";
        }
    }

    private static String formatContainerAndTransport(
            String fileFormat, String containerMime, String uri, long fileSizeBytes) {
        List<String> parts = new ArrayList<>();
        String fmt = fileFormat == null ? "" : fileFormat.trim();
        String cm = containerMime == null ? "" : containerMime.trim().toLowerCase(Locale.ROOT);
        String lowUri = uri == null ? "" : uri.toLowerCase(Locale.ROOT);
        if (!fmt.isEmpty()) {
            parts.add(fmt.toUpperCase(Locale.ROOT));
        } else if (cm.contains("mpegurl")
                || lowUri.contains(".m3u8")
                || HlsStreamProxy.isLocalHlsProxyUrl(lowUri)) {
            parts.add("HLS (M3U8)");
        } else if (cm.contains("dash") || lowUri.contains(".mpd")) {
            parts.add("DASH (MPD)");
        } else if (lowUri.contains("/bluray/") || lowUri.endsWith(".m2ts")) {
            parts.add("Blu-ray M2TS / ISO");
        } else if (cm.contains("matroska") || lowUri.contains(".mkv")) {
            parts.add("Matroska (MKV)");
        } else if (cm.contains("mp4") || lowUri.contains(".mp4")) {
            parts.add("MP4");
        } else if (!cm.isEmpty()) {
            parts.add(
                    cm.replace("video/", "").replace("application/", "").toUpperCase(Locale.ROOT));
        }

        if (lowUri.startsWith("file://") || lowUri.startsWith("/")) {
            parts.add("本地文件");
        } else if (lowUri.contains("127.0.0.1") || lowUri.contains("localhost")) {
            if (lowUri.contains("/bluray/")) parts.add("本地蓝光原盘代理");
            else if (lowUri.contains("/cloud/")) parts.add("本地网盘多线程代理");
            else if (HlsStreamProxy.isLocalHlsProxyUrl(lowUri)) parts.add("本地 HLS 代理");
            else if (lowUri.contains("/kcache/")) parts.add("本地磁盘缓存代理");
            else parts.add("本地回环代理");
        } else if (lowUri.startsWith("https://")) {
            parts.add("HTTPS 直连");
        } else if (lowUri.startsWith("http://")) {
            parts.add("HTTP 直连");
        }

        if (fileSizeBytes > 0L) {
            parts.add(formatBytes(fileSizeBytes));
        }
        return parts.isEmpty() ? "未知封装" : joinDot(parts);
    }

    private static String formatDisplayParams(HostContext h) {
        List<String> parts = new ArrayList<>();
        if (h.displayWidth > 0 && h.displayHeight > 0) {
            parts.add(h.displayWidth + " × " + h.displayHeight);
        }
        if (h.displayRefreshHz > 1f) {
            parts.add(String.format(Locale.US, "%.0f Hz", h.displayRefreshHz));
        }
        if (h.wideColorGamut) {
            parts.add("广色域 (DCI-P3)");
        }
        return parts.isEmpty() ? "未获取" : joinDot(parts);
    }

    private static String formatMemory(HostContext h) {
        List<String> parts = new ArrayList<>();
        if (h.appPssBytes > 0L) {
            parts.add("应用 PSS " + formatBytes(h.appPssBytes));
        }
        if (h.javaHeapUsedBytes > 0L && h.javaHeapMaxBytes > 0L) {
            parts.add(
                    "堆 "
                            + formatBytes(h.javaHeapUsedBytes)
                            + "/"
                            + formatBytes(h.javaHeapMaxBytes));
        }
        if (h.systemAvailMemBytes > 0L && h.systemTotalMemBytes > 0L) {
            parts.add(
                    "系统余 "
                            + formatBytes(h.systemAvailMemBytes)
                            + "/"
                            + formatBytes(h.systemTotalMemBytes));
        }
        return parts.isEmpty() ? "—" : joinDot(parts);
    }

    private static long resolvePositiveBitrate(long a, long b, long c) {
        if (a > 0L) return a;
        if (b > 0L) return b;
        return c > 0L ? c : -1L;
    }

    static String formatBitrate(long bps) {
        if (bps <= 0L) return "—";
        if (bps >= 1_000_000L) {
            return String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0);
        }
        return String.format(Locale.US, "%.0f kbps", bps / 1000.0);
    }

    static String formatSampleRate(int hz) {
        if (hz <= 0) return "";
        if (hz >= 1000) {
            double khz = hz / 1000.0;
            return Math.abs(khz - Math.rint(khz)) < 0.05
                    ? String.format(Locale.US, "%.0f kHz", khz)
                    : String.format(Locale.US, "%.1f kHz", khz);
        }
        return hz + " Hz";
    }

    static String formatTransferRate(long bytesPerSec) {
        if (bytesPerSec < 0L) return "—";
        if (bytesPerSec >= 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0));
        }
        if (bytesPerSec >= 1024L) {
            return String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0);
        }
        return bytesPerSec + " B/s";
    }

    static String formatBytes(long bytes) {
        if (bytes < 0L) return "—";
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    private static String formatSeconds(long ms) {
        double sec = Math.max(0L, ms) / 1000.0;
        if (sec >= 60.0) {
            int mins = (int) (sec / 60.0);
            int rem = (int) Math.round(sec - mins * 60.0);
            return mins + "m " + rem + "s";
        }
        return String.format(Locale.US, "%.1f s", sec);
    }

    private static String joinDot(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(parts.get(i));
        }
        return sb.toString();
    }
}
