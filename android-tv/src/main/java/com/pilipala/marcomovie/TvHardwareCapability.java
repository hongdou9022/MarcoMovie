// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.app.ActivityManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ConfigurationInfo;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioProfile;
import android.media.AudioTrack;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.provider.Settings;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Unified real-device hardware capability probe and automatic feature-gating policy for Android TV.
 *
 * <p>Evaluates genuine SoC & peripheral telemetry (physical RAM, {@code isLowRamDevice}, CPU core
 * count, OpenGL ES version, Android API level, {@code MediaCodecList} tunneled/multi-instance/4K
 * HEVC hardware capabilities, live HDMI/ARC/eARC bitstream audio sinks, display HDR, and
 * cross-window blur) to automatically disable, grey out, and lock hardware-heavy features that
 * cannot run comfortably on constrained TVs/boxes.
 */
final class TvHardwareCapability {
    static final long SEEK_PREVIEW_MIN_RAM_MB = 1800L; // 2 GB nominal TV/box
    static final long ANIME4K_MIN_RAM_MB = 2700L; // 3 GB+ nominal TV/box
    static final long TUNNELED_MIN_RAM_MB = 1800L; // 2 GB nominal TV/box
    static final long HDR_TONEMAP_MIN_RAM_MB = 1800L; // 2 GB nominal TV/box
    static final long CATPAW_NODE_MIN_RAM_MB = 1800L; // 2 GB nominal TV/box
    static final long NATIVE_PYTHON_MIN_RAM_MB = 1350L; // 1.5 GB+ nominal (blocks 1 GB sticks)
    static final long BORDERLINE_MIN_RAM_MB = 1350L; // 2 GB nominal SoC after ~512MB CMA carveout

    /**
     * Standalone TV preference key (intentionally outside {@link Prefs#KEYS} backup list) letting
     * users on basic/entry-level TVs & boxes explicitly enable 「进阶解锁（自担风险）」 to unlock
     * non-hardware-bound features that were protected by default memory/CPU guards.
     */
    static final String PREF_BORDERLINE_OVERRIDE = "tv_hw_borderline_override";

    private static final String PREF_DETAIL_ARTWORK_RESTORED = "tv_detail_artwork_unlock_migrated";

    static final class Snapshot {
        final int sdkInt;
        final long totalMemBytes;
        final int memoryClassMb;
        final long maxHeapBytes;
        final boolean amLowRam;
        final int cpuCores;
        final int glEsMajorVersion;
        final int glEsMinorVersion;
        final boolean hasTunneledVideoCodec;
        final int maxHwVideoInstances;
        final boolean hasHwHevc4k;
        final boolean hasHdmiPassthrough;
        final String hdmiFormatsSummary;
        final boolean hasDisplayHdr;
        final boolean hasCrossWindowBlur;

        Snapshot(
                int sdkInt,
                long totalMemBytes,
                int memoryClassMb,
                long maxHeapBytes,
                boolean amLowRam,
                int cpuCores,
                int glEsMajorVersion,
                int glEsMinorVersion,
                boolean hasTunneledVideoCodec,
                int maxHwVideoInstances,
                boolean hasHwHevc4k,
                boolean hasHdmiPassthrough,
                String hdmiFormatsSummary,
                boolean hasDisplayHdr,
                boolean hasCrossWindowBlur) {
            this.sdkInt = sdkInt;
            this.totalMemBytes = totalMemBytes;
            this.memoryClassMb = memoryClassMb;
            this.maxHeapBytes = maxHeapBytes;
            this.amLowRam = amLowRam;
            this.cpuCores = cpuCores;
            this.glEsMajorVersion = glEsMajorVersion;
            this.glEsMinorVersion = glEsMinorVersion;
            this.hasTunneledVideoCodec = hasTunneledVideoCodec;
            this.maxHwVideoInstances = maxHwVideoInstances;
            this.hasHwHevc4k = hasHwHevc4k;
            this.hasHdmiPassthrough = hasHdmiPassthrough;
            this.hdmiFormatsSummary = hdmiFormatsSummary == null ? "" : hdmiFormatsSummary;
            this.hasDisplayHdr = hasDisplayHdr;
            this.hasCrossWindowBlur = hasCrossWindowBlur;
        }

        long effectiveRamMb() {
            if (totalMemBytes > 0L) return totalMemBytes / (1024L * 1024L);
            if (memoryClassMb > 0) {
                if (memoryClassMb <= 128) return 1024L;
                if (memoryClassMb <= 192) return 1536L;
                if (memoryClassMb <= 256) return 2048L;
                return 3072L;
            }
            return 0L;
        }

        String formattedRam() {
            long mb = effectiveRamMb();
            if (mb <= 0L) return "未知内存";
            if (mb >= 1024L) {
                return String.format(Locale.US, "%.1f GB", mb / 1024.0);
            }
            return mb + " MB";
        }

        String formattedAndroidVersion() {
            if (sdkInt <= 0) return "Android";
            switch (sdkInt) {
                case 23:
                    return "Android 6.0";
                case 24:
                    return "Android 7.0";
                case 25:
                    return "Android 7.1";
                case 26:
                    return "Android 8.0";
                case 27:
                    return "Android 8.1";
                case 28:
                    return "Android 9";
                case 29:
                    return "Android 10";
                case 30:
                    return "Android 11";
                case 31:
                    return "Android 12";
                case 32:
                    return "Android 12L";
                case 33:
                    return "Android 13";
                case 34:
                    return "Android 14";
                case 35:
                    return "Android 15";
                default:
                    return "API " + sdkInt;
            }
        }

        String summaryLabel() {
            StringBuilder sb = new StringBuilder();
            sb.append(formattedRam()).append(" 内存");
            if (cpuCores > 0) sb.append(" · ").append(cpuCores).append(" 核");
            if (glEsMajorVersion > 0) {
                sb.append(" · GLES ").append(glEsMajorVersion).append('.').append(glEsMinorVersion);
            }
            sb.append(" · ").append(formattedAndroidVersion());
            if (maxHwVideoInstances >= 2) {
                sb.append(" · 支持多路硬解");
            } else if (maxHwVideoInstances == 1) {
                sb.append(" · 单路硬解");
            }
            if (hasTunneledVideoCodec) sb.append(" · 隧道播放");
            if (hasHdmiPassthrough && !hdmiFormatsSummary.isEmpty()) {
                sb.append(" · 音频直通(").append(hdmiFormatsSummary).append(')');
            }
            return sb.toString();
        }
    }

    static final class Gate {
        final String prefKey;
        final boolean supported;
        final boolean dynamicPeripheral;
        final boolean marginal;
        final String shortTag;
        final String disabledReason;
        final String riskNotice;

        Gate(
                String prefKey,
                boolean supported,
                boolean dynamicPeripheral,
                String shortTag,
                String disabledReason) {
            this(prefKey, supported, dynamicPeripheral, false, shortTag, disabledReason, "");
        }

        Gate(
                String prefKey,
                boolean supported,
                boolean dynamicPeripheral,
                boolean marginal,
                String shortTag,
                String disabledReason,
                String riskNotice) {
            this.prefKey = prefKey;
            this.supported = supported;
            this.dynamicPeripheral = dynamicPeripheral;
            this.marginal = marginal && !supported;
            this.shortTag = shortTag == null ? "" : shortTag;
            this.disabledReason = disabledReason == null ? "" : disabledReason;
            this.riskNotice = riskNotice == null ? "" : riskNotice;
        }
    }

    static final class Report {
        final Snapshot snapshot;
        final TvMemoryBudget.Profile memoryProfile;
        final Gate seekPreview;
        final Gate anime4k;
        final Gate tunneledPlayback;
        final Gate hdrToneMapping;
        final Gate hdmiPassthrough;
        final Gate catpawNode;
        final Gate nativePython;
        final Gate episodeCards;
        final Gate detailArtwork;
        final Gate cinemaGlass;
        private final Map<String, Gate> byPrefKey;

        Report(
                Snapshot snapshot,
                TvMemoryBudget.Profile memoryProfile,
                Gate seekPreview,
                Gate anime4k,
                Gate tunneledPlayback,
                Gate hdrToneMapping,
                Gate hdmiPassthrough,
                Gate catpawNode,
                Gate nativePython,
                Gate episodeCards,
                Gate detailArtwork,
                Gate cinemaGlass) {
            this.snapshot = snapshot;
            this.memoryProfile = memoryProfile;
            this.seekPreview = seekPreview;
            this.anime4k = anime4k;
            this.tunneledPlayback = tunneledPlayback;
            this.hdrToneMapping = hdrToneMapping;
            this.hdmiPassthrough = hdmiPassthrough;
            this.catpawNode = catpawNode;
            this.nativePython = nativePython;
            this.episodeCards = episodeCards;
            this.detailArtwork = detailArtwork;
            this.cinemaGlass = cinemaGlass;
            Map<String, Gate> m = new LinkedHashMap<>();
            m.put(seekPreview.prefKey, seekPreview);
            m.put(anime4k.prefKey, anime4k);
            m.put(tunneledPlayback.prefKey, tunneledPlayback);
            m.put(hdrToneMapping.prefKey, hdrToneMapping);
            m.put(hdmiPassthrough.prefKey, hdmiPassthrough);
            m.put(catpawNode.prefKey, catpawNode);
            m.put(nativePython.prefKey, nativePython);
            m.put(episodeCards.prefKey, episodeCards);
            m.put(detailArtwork.prefKey, detailArtwork);
            this.byPrefKey = Collections.unmodifiableMap(m);
        }

        Gate gateForPref(String prefKey) {
            if (prefKey == null) return null;
            return byPrefKey.get(prefKey);
        }

        int disabledFeatureCount() {
            int count = 0;
            for (Gate g : byPrefKey.values()) {
                if (!g.supported) count++;
            }
            return count;
        }

        boolean hasMarginalFeatures() {
            return seekPreview.marginal
                    || episodeCards.marginal
                    || nativePython.marginal
                    || catpawNode.marginal
                    || hdrToneMapping.marginal
                    || anime4k.marginal
                    || tunneledPlayback.marginal;
        }

        int marginalFeatureCount() {
            int c = 0;
            if (seekPreview.marginal) c++;
            if (episodeCards.marginal) c++;
            if (nativePython.marginal) c++;
            if (catpawNode.marginal) c++;
            if (hdrToneMapping.marginal) c++;
            if (anime4k.marginal) c++;
            if (tunneledPlayback.marginal) c++;
            return c;
        }

        List<Gate> marginalGates() {
            List<Gate> list = new ArrayList<>(7);
            if (seekPreview.marginal) list.add(seekPreview);
            if (episodeCards.marginal) list.add(episodeCards);
            if (nativePython.marginal) list.add(nativePython);
            if (catpawNode.marginal) list.add(catpawNode);
            if (hdrToneMapping.marginal) list.add(hdrToneMapping);
            if (anime4k.marginal) list.add(anime4k);
            if (tunneledPlayback.marginal) list.add(tunneledPlayback);
            return list;
        }

        String formatMarginalNames() {
            List<Gate> gates = marginalGates();
            if (gates.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < gates.size(); i++) {
                if (i > 0) sb.append(" / ");
                sb.append(shortFeatureName(gates.get(i).prefKey));
            }
            return sb.toString();
        }

        private static String shortFeatureName(String prefKey) {
            if (Prefs.TV_SEEK_PREVIEW.equals(prefKey)) return "快进预览";
            if (Prefs.TV_EPISODE_CARDS.equals(prefKey)) return "选集详情卡";
            if (Prefs.NATIVE_PYTHON_ENABLED.equals(prefKey)) return "Python 爬虫";
            if (Prefs.CATPAW_NODE_ENABLED.equals(prefKey)) return "CatPaw Node";
            if (Prefs.HDR_TONE_MAPPING.equals(prefKey)) return "HDR 色调映射";
            if (Prefs.ANIME4K_ENABLED.equals(prefKey)) return "Anime4K 超分";
            if (Prefs.TUNNELED_PLAYBACK.equals(prefKey)) return "4K 隧道模式";
            return prefKey;
        }

        String buildBorderlineRiskMessage() {
            StringBuilder sb = new StringBuilder();
            sb.append("当前本机配置：")
                    .append(snapshot.summaryLabel())
                    .append("。\n为保证基础电视和盒子开箱流畅，以下非强绑定物理硬件的功能默认处于保护锁定状态。\n\n");
            sb.append("开启「进阶解锁」后，可按需放开以下 ").append(marginalFeatureCount()).append(" 项开关：\n");
            int idx = 1;
            for (Gate g : marginalGates()) {
                sb.append(idx++)
                        .append("）")
                        .append(shortFeatureName(g.prefKey))
                        .append("：")
                        .append(g.riskNotice)
                        .append('\n');
            }
            sb.append("\n提示：解锁后上述开关仍默认为「关闭」，需你按需逐项开启；随时可关闭本开关一键恢复默认保护。");
            sb.append(
                    "\n\n注：真正依赖硬件或系统底层能力的功能（如未接功放时的 HDMI 直通、无硬件隧道解码器时的隧道模式、低版本 GPU/系统不支持的着色器与实时毛玻璃）仍保持硬件保护以防直接黑屏或崩溃。");
            return sb.toString();
        }
    }

    private static final class StaticProbe {
        final int sdkInt;
        final long totalMemBytes;
        final int memoryClassMb;
        final long maxHeapBytes;
        final boolean amLowRam;
        final int cpuCores;
        final int glEsMajorVersion;
        final int glEsMinorVersion;
        final boolean hasTunneledVideoCodec;
        final int maxHwVideoInstances;
        final boolean hasHwHevc4k;
        final boolean hasDisplayHdr;
        final boolean hasCrossWindowBlur;

        StaticProbe(
                int sdkInt,
                long totalMemBytes,
                int memoryClassMb,
                long maxHeapBytes,
                boolean amLowRam,
                int cpuCores,
                int glEsMajorVersion,
                int glEsMinorVersion,
                boolean hasTunneledVideoCodec,
                int maxHwVideoInstances,
                boolean hasHwHevc4k,
                boolean hasDisplayHdr,
                boolean hasCrossWindowBlur) {
            this.sdkInt = sdkInt;
            this.totalMemBytes = totalMemBytes;
            this.memoryClassMb = memoryClassMb;
            this.maxHeapBytes = maxHeapBytes;
            this.amLowRam = amLowRam;
            this.cpuCores = cpuCores;
            this.glEsMajorVersion = glEsMajorVersion;
            this.glEsMinorVersion = glEsMinorVersion;
            this.hasTunneledVideoCodec = hasTunneledVideoCodec;
            this.maxHwVideoInstances = maxHwVideoInstances;
            this.hasHwHevc4k = hasHwHevc4k;
            this.hasDisplayHdr = hasDisplayHdr;
            this.hasCrossWindowBlur = hasCrossWindowBlur;
        }
    }

    private static volatile StaticProbe cachedStaticProbe;
    private static volatile Report testReportOverride;

    private TvHardwareCapability() {}

    static void setTestReportOverride(Report override) {
        testReportOverride = override;
    }

    static void resetForTest() {
        testReportOverride = null;
        cachedStaticProbe = null;
    }

    /** Pure-JVM deterministic hardware evaluator for all hardware-sensitive TV features. */
    static Report evaluate(Snapshot s) {
        TvMemoryBudget.Profile mem =
                TvMemoryBudget.resolve(
                        s.amLowRam, s.memoryClassMb, s.maxHeapBytes, s.totalMemBytes, 0);
        long ramMb = s.effectiveRamMb();
        boolean ramKnown = ramMb > 0L;
        boolean ramGe2g = !s.amLowRam && (!ramKnown || ramMb >= SEEK_PREVIEW_MIN_RAM_MB);
        boolean ramGe3g = !s.amLowRam && (!ramKnown || ramMb >= ANIME4K_MIN_RAM_MB);
        boolean ramGe15g = !s.amLowRam && (!ramKnown || ramMb >= NATIVE_PYTHON_MIN_RAM_MB);
        boolean ramGeBorderline = !s.amLowRam && (!ramKnown || ramMb >= BORDERLINE_MIN_RAM_MB);
        boolean notSevereLowRam = !mem.isSevereLowRam();
        boolean coresGe4 = s.cpuCores <= 0 || s.cpuCores >= 4;
        boolean gles3 = s.glEsMajorVersion >= 3;

        // 1. 快进预览小窗：不强绑特定硬件（有软解帧抽取兜底），默认需 ≥2GB + ≥4核 + API26+（或双路硬解），
        //    其余基础电视/盒子均可通过「进阶解锁」按需下放启用
        boolean seekCpuApiOk =
                coresGe4 && (s.sdkInt >= 26 || (s.sdkInt >= 23 && s.maxHwVideoInstances >= 2));
        boolean seekOk = ramGe2g && seekCpuApiOk;
        boolean seekMarginal = !seekOk;
        String seekReason =
                seekOk
                        ? ""
                        : "本机（"
                                + describeShortSpec(s, true, true, false, true)
                                + "）默认保护关闭，开启「进阶解锁」后可自担风险启用";
        Gate seekPreview =
                new Gate(
                        Prefs.TV_SEEK_PREVIEW,
                        seekOk,
                        false,
                        seekMarginal,
                        "进阶可解",
                        seekReason,
                        "快进拖动时同时拉起解码与帧抓取，在基础设备上可能导致拖动卡顿、缩略图延迟，或在 4K 播放时内存吃紧。");

        // 2. MPV Anime4K 实时超分：物理底层强依赖 OpenGL ES 3.0+ 与 Android 8.0+；
        //    仅内存/核心数未达推荐档（3GB/4核）时允许通过「进阶解锁」下放
        boolean anime4kOk = ramGe3g && coresGe4 && gles3 && s.sdkInt >= 26;
        boolean anime4kMarginal = !anime4kOk && gles3 && s.sdkInt >= 26;
        String anime4kReason =
                anime4kOk
                        ? ""
                        : anime4kMarginal
                                ? "本机（"
                                        + describeShortSpec(s, true, true, false, false)
                                        + "，推荐 ≥3 GB 内存与四核）默认保护关闭，开启「进阶解锁」后可自担风险启用"
                                : buildHardwareReason(
                                        "需 OpenGL ES 3.0+ 且 Android 8.0+（物理 GPU/系统要求）",
                                        describeShortSpec(s, false, false, true, true));
        Gate anime4k =
                new Gate(
                        Prefs.ANIME4K_ENABLED,
                        anime4kOk,
                        false,
                        anime4kMarginal,
                        anime4kMarginal ? "进阶可解" : "硬件受限",
                        anime4kReason,
                        "多通道 GPU 实时超分着色器在 2GB 及以下设备或高分辨率片源下可能引发明显掉帧、发热或音画不同步。");

        // 3. 4K HDR 隧道模式：强依赖硬件解码器原生 FEATURE_TunneledPlayback 且 API 24+；
        //    若解码器确实声明支持隧道，仅内存低于 2GB 时允许通过「进阶解锁」下放
        boolean tunneledOk = s.sdkInt >= 24 && ramGe2g && s.hasTunneledVideoCodec;
        boolean tunneledMarginal = !tunneledOk && s.hasTunneledVideoCodec && s.sdkInt >= 24;
        String tunneledReason;
        if (tunneledOk) {
            tunneledReason = "";
        } else if (!s.hasTunneledVideoCodec) {
            tunneledReason = "当前电视硬件解码器未声明支持视频隧道直通 · 已自动关闭";
        } else if (tunneledMarginal) {
            tunneledReason =
                    "本机支持硬件隧道但内存偏低（" + s.formattedRam() + "，推荐 ≥2 GB），默认保护关闭；开启「进阶解锁」后可自担风险启用";
        } else {
            tunneledReason =
                    buildHardwareReason(
                            "需 Android 7.0+ 且硬件解码器支持隧道直通",
                            describeShortSpec(s, false, false, false, true));
        }
        Gate tunneled =
                new Gate(
                        Prefs.TUNNELED_PLAYBACK,
                        tunneledOk,
                        false,
                        tunneledMarginal,
                        tunneledMarginal ? "进阶可解" : "硬件不支持",
                        tunneledReason,
                        "低内存设备启用硬件隧道播放时，部分盒子固件可能出现切集黑屏或快进缓冲异常。");

        // 4. MPV HDR 自动峰值色调映射 (libplacebo)：物理强依赖 GLES 3.0+ 与 Android 8.0+；
        //    内存未达 2GB 时允许通过「进阶解锁」下放
        boolean hdrTmOk = ramGe2g && gles3 && s.sdkInt >= 26;
        boolean hdrMarginal = !hdrTmOk && gles3 && s.sdkInt >= 26;
        String hdrTmReason =
                hdrTmOk
                        ? ""
                        : hdrMarginal
                                ? "本机内存偏低（"
                                        + s.formattedRam()
                                        + "，推荐 ≥2 GB），已默认保护关闭；开启「进阶解锁」后可自担风险启用"
                                : buildHardwareReason(
                                        "需 OpenGL ES 3.0+ 且 Android 8.0+（物理 GPU/系统要求）",
                                        describeShortSpec(s, false, false, true, true));
        Gate hdrToneMapping =
                new Gate(
                        Prefs.HDR_TONE_MAPPING,
                        hdrTmOk,
                        false,
                        hdrMarginal,
                        hdrMarginal ? "进阶可解" : "硬件受限",
                        hdrTmReason,
                        "启用 libplacebo 实时色域峰值计算，在 4K 高码率 HDR 片源下可能引发 GPU 过载掉帧、发烫或音画不同步。");

        // 5. HDMI / ARC / eARC / 光纤音频源码直通：动态外设与系统音频策略探测，兼容独立 HDMI/ARC/eARC、
        //    光纤/同轴 S/PDIF 及海信 VIDAA 等通过电视扬声器通道透传的回音壁/功放
        boolean hdmiOk = s.hasHdmiPassthrough;
        String hdmiReason = hdmiOk ? "" : "未检测到支持源码直通的 HDMI / ARC / eARC / 光纤功放或回音壁 · 已自动关闭";
        Gate hdmiPassthrough = new Gate(Prefs.TV_MPV_PASSTHROUGH, hdmiOk, true, "未接功放", hdmiReason);

        // 6. CatPaw Node 运行环境：原生库最低要求 Android 7.0+ (API 24+)；
        //    基础内存设备（1GB/1.5GB 等）可通过「进阶解锁」下放按需开启
        boolean nodeOk = ramGe2g && s.sdkInt >= 24;
        boolean nodeMarginal = !nodeOk && s.sdkInt >= 24;
        String nodeReason =
                nodeOk
                        ? ""
                        : nodeMarginal
                                ? "本机内存偏低（"
                                        + s.formattedRam()
                                        + "，推荐 ≥2 GB），已默认保护关闭；开启「进阶解锁」后可自担风险启用"
                                : buildHardwareReason(
                                        "Node 运行时底层库最低需要 Android 7.0+",
                                        describeShortSpec(s, false, false, false, true));
        Gate catpawNode =
                new Gate(
                        Prefs.CATPAW_NODE_ENABLED,
                        nodeOk,
                        false,
                        nodeMarginal,
                        nodeMarginal ? "进阶可解" : "系统受限",
                        nodeReason,
                        "常驻独立 Node.js V8 进程（额外占用约 80～150 MB 内存），低内存设备播放 4K 影片时可能加剧内存抖动或偶发闪退。");

        // 7. 内置 CPython 3.11 爬虫引擎：非物理硬件绑定，1GB 设备默认保护但可通过「进阶解锁」放开
        boolean pyOk = ramGe15g;
        boolean pyMarginal = !pyOk;
        String pyReason =
                pyOk ? "" : "本机内存较低（" + s.formattedRam() + "，推荐 ≥1.5 GB），默认保护关闭；开启「进阶解锁」后可自担风险启用";
        Gate nativePython =
                new Gate(
                        Prefs.NATIVE_PYTHON_ENABLED,
                        pyOk,
                        false,
                        pyMarginal,
                        "进阶可解",
                        pyReason,
                        "内置 CPython 引擎会在内存偏紧的老盒子上增加常驻内存占用，极端情况下可能触发系统后台查杀。");

        // 8. 选集详情卡：1GB 严重低内存默认保护，但可通过「进阶解锁」放开；
        //    详情页沉浸式高清海报背景：已由 TvMemoryBudget 按设备内存自动限制解码尺寸（1GB 封顶 1152px），
        //    不再被硬件门控自动关闭，所有设备均直接可用并可随时在设置中手动开关。
        boolean episodeCardsMarginal = !notSevereLowRam;
        String episodeCardsReason =
                notSevereLowRam ? "" : "1 GB 级低内存设备默认保护为精简集数按钮；开启「进阶解锁」后可恢复图文选集详情卡";
        Gate episodeCards =
                new Gate(
                        Prefs.TV_EPISODE_CARDS,
                        notSevereLowRam,
                        false,
                        episodeCardsMarginal,
                        "进阶可解",
                        episodeCardsReason,
                        "图文选集详情卡会加载更多分集剧照纹理，1 GB 低内存电视在长剧集滚动时可能略微增加内存压力。");
        Gate detailArtwork = new Gate(Prefs.TV_DETAIL_ARTWORK, true, false, "", "");

        // 9. 影院通透玻璃档位（用于毛玻璃分级弹窗说明与降级保护）
        boolean cinemaGlassOk = ramGe2g && (s.sdkInt >= 31 || s.hasCrossWindowBlur);
        String cinemaGlassReason =
                cinemaGlassOk
                        ? ""
                        : buildHardwareReason(
                                "影院通透玻璃需 ≥2 GB 内存且 Android 12+",
                                describeShortSpec(s, true, false, false, true));
        Gate cinemaGlass =
                new Gate(Prefs.TV_GLASS_TIER, cinemaGlassOk, false, "自动降级", cinemaGlassReason);

        return new Report(
                s,
                mem,
                seekPreview,
                anime4k,
                tunneled,
                hdrToneMapping,
                hdmiPassthrough,
                catpawNode,
                nativePython,
                episodeCards,
                detailArtwork,
                cinemaGlass);
    }

    static Report probe(Context context) {
        Report override = testReportOverride;
        if (override != null) return override;
        // Pure-JVM unit tests without an Android framework have SDK_INT == 0.
        if (Build.VERSION.SDK_INT <= 0) {
            return evaluate(
                    new Snapshot(
                            33,
                            4096L * 1024L * 1024L,
                            512,
                            512L * 1024L * 1024L,
                            false,
                            4,
                            3,
                            2,
                            true,
                            2,
                            true,
                            true,
                            "AC3/E-AC3",
                            true,
                            true));
        }
        StaticProbe sp = loadStaticProbe(context);
        String hdmiFormats = probeHdmiPassthroughFormats(context);
        Snapshot snapshot =
                new Snapshot(
                        sp.sdkInt,
                        sp.totalMemBytes,
                        sp.memoryClassMb,
                        sp.maxHeapBytes,
                        sp.amLowRam,
                        sp.cpuCores,
                        sp.glEsMajorVersion,
                        sp.glEsMinorVersion,
                        sp.hasTunneledVideoCodec,
                        sp.maxHwVideoInstances,
                        sp.hasHwHevc4k,
                        !hdmiFormats.isEmpty(),
                        hdmiFormats,
                        sp.hasDisplayHdr,
                        sp.hasCrossWindowBlur);
        return evaluate(snapshot);
    }

    static Gate gateFor(Context context, String prefKey) {
        if (prefKey == null) return null;
        return probe(context).gateForPref(prefKey);
    }

    static boolean isBorderlineOverrideEnabled(SharedPreferences prefs) {
        return prefs != null && prefs.getBoolean(PREF_BORDERLINE_OVERRIDE, false);
    }

    static boolean isGateUnlocked(Gate gate, SharedPreferences prefs) {
        if (gate == null) return true;
        return gate.supported || (gate.marginal && isBorderlineOverrideEnabled(prefs));
    }

    static boolean isSeekPreviewSupported(Context context) {
        return probe(context).seekPreview.supported;
    }

    static boolean isSeekPreviewUnlocked(Context context, SharedPreferences prefs) {
        return isGateUnlocked(probe(context).seekPreview, prefs);
    }

    static void setBorderlineOverride(Context context, SharedPreferences prefs, boolean enabled) {
        if (prefs == null) return;
        SharedPreferences.Editor ed = prefs.edit();
        if (enabled && context != null) {
            // Reset every currently marginal switch to OFF in the same atomic commit so restored
            // backups or stale prefs never flip risky features ON unexpectedly upon unlocking.
            Report report = probe(context);
            for (Gate g : report.marginalGates()) {
                if (g != null && g.prefKey != null && !g.prefKey.isEmpty()) {
                    ed.putBoolean(g.prefKey, false);
                }
            }
        }
        ed.putBoolean(PREF_BORDERLINE_OVERRIDE, enabled).apply();
        if (!enabled) {
            syncDisabledPrefsIfNeeded(context, prefs);
        }
    }

    static void showBorderlineOverrideDialog(final MainActivity a, final Runnable onChanged) {
        showBorderlineOverrideDialog(a, onChanged, null);
    }

    static void showBorderlineOverrideDialog(
            final MainActivity a, final Runnable onChanged, final Runnable onCancel) {
        if (a == null || a.isFinishing()) return;
        Report report = probe(a);
        if (!report.hasMarginalFeatures()) return;
        boolean currentlyOn = isBorderlineOverrideEnabled(a.prefs);
        final boolean[] acted = {false};
        String marginalNames = report.formatMarginalNames();
        if (currentlyOn) {
            AppDialog.Builder b =
                    new AppDialog.Builder(a)
                            .setTitle("关闭进阶解锁？")
                            .setMessage("关闭后将立即恢复默认保护，并自动关闭并锁定「" + marginalNames + "」中处于保护档的开关。")
                            .setNegativeButton("保持解锁", null)
                            .setPositiveButton(
                                    "恢复默认保护",
                                    (d, w) -> {
                                        acted[0] = true;
                                        setBorderlineOverride(a, a.prefs, false);
                                        a.closeEngines();
                                        a.toast("已恢复默认保护并关闭进阶功能");
                                        if (onChanged != null) onChanged.run();
                                    })
                            .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE);
            AppDialog dlg = b.show();
            if (dlg != null && onCancel != null) {
                dlg.setOnDismissListener(
                        d -> {
                            if (!acted[0] && !a.isFinishing()) onCancel.run();
                        });
            }
            return;
        }
        AppDialog.Builder b =
                new AppDialog.Builder(a)
                        .setTitle("开启进阶解锁（自担风险）")
                        .setMessage(report.buildBorderlineRiskMessage())
                        .setNegativeButton("保持默认保护", null)
                        .setPositiveButton(
                                "我已知晓，开启进阶解锁",
                                (d, w) -> {
                                    acted[0] = true;
                                    setBorderlineOverride(a, a.prefs, true);
                                    a.toast(
                                            "已开启进阶解锁，放开 "
                                                    + report.marginalFeatureCount()
                                                    + " 项开关，可按需逐项开启");
                                    if (onChanged != null) onChanged.run();
                                })
                        .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE);
        AppDialog dlg = b.show();
        if (dlg != null && onCancel != null) {
            dlg.setOnDismissListener(
                    d -> {
                        if (!acted[0] && !a.isFinishing()) onCancel.run();
                    });
        }
    }

    /**
     * Returns the effective runtime boolean for {@code prefKey}, enforcing hardware gates even if a
     * saved preference or restored backup previously stored {@code true}. Automatically persists
     * {@code false} for fixed-SoC hardware gates so UI and stored preferences stay aligned.
     */
    static boolean isEffectiveEnabled(
            Context context, SharedPreferences prefs, String prefKey, boolean defaultValue) {
        Gate gate = gateFor(context, prefKey);
        if (gate != null && !isGateUnlocked(gate, prefs)) {
            if (!gate.dynamicPeripheral
                    && prefs != null
                    && prefs.getBoolean(prefKey, defaultValue)) {
                prefs.edit().putBoolean(prefKey, false).apply();
            }
            return false;
        }
        // Borderline features that were unlocked via explicit risk override default to OFF until
        // the user turns each individual switch on.
        boolean effectiveDefault =
                (gate != null && !gate.supported && gate.marginal) ? false : defaultValue;
        return prefs == null ? effectiveDefault : prefs.getBoolean(prefKey, effectiveDefault);
    }

    /** Auto-turns off any fixed-SoC unsupported feature prefs (e.g. on startup or backup restore). */
    static void syncDisabledPrefsIfNeeded(Context context, SharedPreferences prefs) {
        if (prefs == null) return;
        Report report = probe(context);
        SharedPreferences.Editor ed = null;
        // One-time recovery for 1GB basic TVs where older releases auto-disabled detail HD artwork.
        if (report.memoryProfile.isSevereLowRam()
                && !prefs.getBoolean(PREF_DETAIL_ARTWORK_RESTORED, false)) {
            ed = prefs.edit();
            if (prefs.contains(Prefs.TV_DETAIL_ARTWORK)
                    && !prefs.getBoolean(Prefs.TV_DETAIL_ARTWORK, true)) {
                ed.putBoolean(Prefs.TV_DETAIL_ARTWORK, true);
            }
            ed.putBoolean(PREF_DETAIL_ARTWORK_RESTORED, true);
        }
        String[] staticKeys = {
            Prefs.TV_SEEK_PREVIEW,
            Prefs.ANIME4K_ENABLED,
            Prefs.TUNNELED_PLAYBACK,
            Prefs.HDR_TONE_MAPPING,
            Prefs.CATPAW_NODE_ENABLED,
            Prefs.NATIVE_PYTHON_ENABLED,
            Prefs.TV_EPISODE_CARDS,
            Prefs.TV_DETAIL_ARTWORK
        };
        for (String key : staticKeys) {
            Gate gate = report.gateForPref(key);
            if (gate != null && !isGateUnlocked(gate, prefs) && !gate.dynamicPeripheral) {
                boolean defaultVal =
                        Prefs.TV_SEEK_PREVIEW.equals(key)
                                || Prefs.HDR_TONE_MAPPING.equals(key)
                                || Prefs.CATPAW_NODE_ENABLED.equals(key)
                                || Prefs.NATIVE_PYTHON_ENABLED.equals(key)
                                || Prefs.TV_EPISODE_CARDS.equals(key)
                                || Prefs.TV_DETAIL_ARTWORK.equals(key);
                if (prefs.getBoolean(key, defaultVal)) {
                    if (ed == null) ed = prefs.edit();
                    ed.putBoolean(key, false);
                }
            }
        }
        if (ed != null) ed.apply();
    }

    private static StaticProbe loadStaticProbe(Context context) {
        StaticProbe existing = cachedStaticProbe;
        if (existing != null) return existing;
        Context app = context != null ? context.getApplicationContext() : null;
        TvMemoryBudget.Profile mem = TvMemoryBudget.current(app);
        int cpuCores = Math.max(1, Runtime.getRuntime().availableProcessors());
        int glesMajor = 2;
        int glesMinor = 0;
        if (app != null) {
            try {
                ActivityManager am =
                        (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    ConfigurationInfo ci = am.getDeviceConfigurationInfo();
                    if (ci != null && ci.reqGlEsVersion != 0) {
                        glesMajor = (ci.reqGlEsVersion >>> 16) & 0xFFFF;
                        glesMinor = ci.reqGlEsVersion & 0xFFFF;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        boolean hasTunneled = false;
        int maxHwInstances = 0;
        boolean hasHwHevc4k = false;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info == null || info.isEncoder()) continue;
                String name = info.getName();
                if (TvSoftwareFrameExtractor.isSoftwareCodecName(name)) continue;
                if (Build.VERSION.SDK_INT >= 29 && info.isSoftwareOnly()) continue;
                for (String mime : info.getSupportedTypes()) {
                    if (mime == null || !mime.startsWith("video/")) continue;
                    boolean isAvcOrHevc =
                            "video/avc".equalsIgnoreCase(mime)
                                    || "video/hevc".equalsIgnoreCase(mime);
                    if (!isAvcOrHevc) continue;
                    try {
                        MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
                        if (caps == null) continue;
                        if (caps.isFeatureSupported(
                                MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback)) {
                            hasTunneled = true;
                        }
                        if (Build.VERSION.SDK_INT >= 23) {
                            int inst = caps.getMaxSupportedInstances();
                            if (inst > maxHwInstances) maxHwInstances = inst;
                        }
                        if ("video/hevc".equalsIgnoreCase(mime)) {
                            MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
                            if (vc != null && vc.isSizeSupported(3840, 2160)) {
                                hasHwHevc4k = true;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        boolean displayHdr = app != null && DecoderRenderersFactory.hasDisplayHdrSupport(app);
        boolean crossWindowBlur = probeCrossWindowBlur(app);

        StaticProbe probe =
                new StaticProbe(
                        Build.VERSION.SDK_INT,
                        mem.totalMemBytes,
                        mem.memoryClassMb,
                        mem.maxHeapBytes,
                        mem.amLowRam,
                        cpuCores,
                        glesMajor,
                        glesMinor,
                        hasTunneled,
                        maxHwInstances,
                        hasHwHevc4k,
                        displayHdr,
                        crossWindowBlur);
        cachedStaticProbe = probe;
        return probe;
    }

    private static boolean probeCrossWindowBlur(Context app) {
        if (app == null || Build.VERSION.SDK_INT < 31) return false;
        return BlurProbeApi31.supported(app);
    }

    private static final class BlurProbeApi31 {
        static boolean supported(Context app) {
            try {
                WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
                return wm != null && wm.isCrossWindowBlurEnabled();
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    // Android AudioFormat encoding numeric constants kept inline for pure-JVM tests & API 23 safety
    // (avoids linking API 24–34 static fields on Android 6.0 ART).
    static final int ENCODING_AC3_VAL = 5;
    static final int ENCODING_E_AC3_VAL = 6;
    static final int ENCODING_DTS_VAL = 7;
    static final int ENCODING_DTS_HD_VAL = 8;
    static final int ENCODING_IEC61937_VAL = 13;
    static final int ENCODING_DOLBY_TRUEHD_VAL = 14;
    static final int ENCODING_E_AC3_JOC_VAL = 18;
    static final int ENCODING_DTS_HD_MA_VAL = 29;
    static final int ENCODING_DTS_UHD_P2_VAL = 30;

    // Android AudioDeviceInfo.TYPE_* numeric constants (compile-time safe across API 23–36).
    static final int DEVICE_TYPE_BUILTIN_SPEAKER = 2;
    static final int DEVICE_TYPE_WIRED_HEADSET = 3;
    static final int DEVICE_TYPE_WIRED_HEADPHONES = 4;
    static final int DEVICE_TYPE_LINE_DIGITAL = 6;
    static final int DEVICE_TYPE_BLUETOOTH_SCO = 7;
    static final int DEVICE_TYPE_BLUETOOTH_A2DP = 8;
    static final int DEVICE_TYPE_HDMI = 9;
    static final int DEVICE_TYPE_HDMI_ARC = 10;
    static final int DEVICE_TYPE_BUS = 21;
    static final int DEVICE_TYPE_BUILTIN_SPEAKER_SAFE = 24;
    static final int DEVICE_TYPE_BLE_HEADSET = 26;
    static final int DEVICE_TYPE_BLE_SPEAKER = 27;
    static final int DEVICE_TYPE_HDMI_EARC = 29;
    static final int DEVICE_TYPE_BLE_BROADCAST = 30;

    /** Pure-JVM snapshot of a single Android output {@link AudioDeviceInfo}. */
    static final class OutputDeviceSnapshot {
        final int type;
        final String productName;
        final int[] encodings;

        OutputDeviceSnapshot(int type, String productName, int[] encodings) {
            this.type = type;
            this.productName = productName == null ? "" : productName;
            this.encodings = encodings == null ? new int[0] : encodings;
        }
    }

    /** Unified result of probing digital audio passthrough capabilities across Android TVs/boxes. */
    static final class PassthroughProbe {
        static final PassthroughProbe NONE =
                new PassthroughProbe(new int[0], new int[0], "", "", false, false, "");

        /** All effective encodings (OS-verified + OEM ARC/eARC fallback if applicable). */
        final int[] rawEncodings;

        /** Strictly OS-reported Audio API encodings (safe to supply to ExoPlayer AudioCapabilities). */
        final int[] verifiedAudioApiEncodings;

        /** Human-readable format summary for Settings UI & hardware banner. */
        final String summary;

        /** Comma-separated libmpv {@code --audio-spdif} codec list (e.g. {@code "ac3,eac3"}). */
        final String mpvSpdifFormats;

        final boolean viaTvSpeakerHal;
        final boolean viaOemArcProp;
        final String routeHint;

        PassthroughProbe(
                int[] rawEncodings,
                int[] verifiedAudioApiEncodings,
                String summary,
                String mpvSpdifFormats,
                boolean viaTvSpeakerHal,
                boolean viaOemArcProp,
                String routeHint) {
            this.rawEncodings = rawEncodings == null ? new int[0] : rawEncodings;
            this.verifiedAudioApiEncodings =
                    verifiedAudioApiEncodings == null ? new int[0] : verifiedAudioApiEncodings;
            this.summary = summary == null ? "" : summary;
            this.mpvSpdifFormats = mpvSpdifFormats == null ? "" : mpvSpdifFormats;
            this.viaTvSpeakerHal = viaTvSpeakerHal;
            this.viaOemArcProp = viaOemArcProp;
            this.routeHint = routeHint == null ? "" : routeHint;
        }

        boolean supported() {
            return !summary.isEmpty();
        }
    }

    static boolean isExplicitDigitalPassthroughDeviceType(int type) {
        return type == DEVICE_TYPE_HDMI
                || type == DEVICE_TYPE_HDMI_ARC
                || type == DEVICE_TYPE_HDMI_EARC
                || type == DEVICE_TYPE_LINE_DIGITAL
                || type == DEVICE_TYPE_BUS;
    }

    static boolean isTvForwardedSpeakerDeviceType(int type) {
        return type == DEVICE_TYPE_BUILTIN_SPEAKER || type == DEVICE_TYPE_BUILTIN_SPEAKER_SAFE;
    }

    static boolean isBluetoothOrAnalogHeadphoneType(int type) {
        return type == DEVICE_TYPE_BLUETOOTH_A2DP
                || type == DEVICE_TYPE_BLUETOOTH_SCO
                || type == DEVICE_TYPE_BLE_HEADSET
                || type == DEVICE_TYPE_BLE_SPEAKER
                || type == DEVICE_TYPE_BLE_BROADCAST
                || type == DEVICE_TYPE_WIRED_HEADSET
                || type == DEVICE_TYPE_WIRED_HEADPHONES;
    }

    static boolean isKnownPassthroughBitstreamEncoding(int encoding) {
        return encoding == ENCODING_AC3_VAL
                || encoding == ENCODING_E_AC3_VAL
                || encoding == ENCODING_E_AC3_JOC_VAL
                || encoding == ENCODING_DTS_VAL
                || encoding == ENCODING_DTS_HD_VAL
                || encoding == ENCODING_DTS_HD_MA_VAL
                || encoding == ENCODING_DTS_UHD_P2_VAL
                || encoding == ENCODING_DOLBY_TRUEHD_VAL;
    }

    /**
     * Parses vendor TV audio output / ARC state properties (such as Hisense VIDAA {@code
     * persist.tv.sound_output = "HDMI eARC"} and {@code persist.sys.arc_connect = "earc_on"}) into
     * a normalized external digital route label, or {@code ""} when routing to internal speakers or
     * unavailable.
     */
    static String parseOemExternalAudioRoute(String soundOutputProp, String arcConnectProp) {
        String out = soundOutputProp == null ? "" : soundOutputProp.trim().toLowerCase(Locale.ROOT);
        if (!out.isEmpty()
                && !out.contains("speaker")
                && !out.contains("internal")
                && !out.contains("bluetooth")
                && !out.contains("headphone")
                && !out.equals("off")
                && !out.equals("none")
                && !out.equals("0")) {
            if (out.contains("earc")) return "HDMI eARC";
            if (out.contains("arc") || out.contains("hdmi")) return "HDMI ARC";
            if (out.contains("spdif") || out.contains("optical") || out.contains("coax")) {
                return "光纤/同轴";
            }
        }
        String arc = arcConnectProp == null ? "" : arcConnectProp.trim().toLowerCase(Locale.ROOT);
        if (!arc.isEmpty()
                && !arc.equals("0")
                && !arc.equals("false")
                && !arc.equals("off")
                && !arc.equals("none")
                && !arc.contains("disconnect")
                && !arc.contains("unplug")
                && !arc.contains("earc_off")
                && !arc.contains("arc_off")) {
            if (arc.contains("earc")) return "HDMI eARC";
            if (arc.contains("arc")
                    || arc.equals("1")
                    || arc.equals("true")
                    || arc.equals("on")
                    || arc.equals("connected")) {
                return "HDMI ARC";
            }
        }
        return "";
    }

    /**
     * Parses Android TV {@code Settings.Global.encoded_surround_output_enabled_formats} (comma-
     * separated integer {@link AudioFormat} encoding constants).
     */
    static int[] parseEncodedSurroundFormats(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new int[0];
        String[] parts = raw.split(",");
        List<Integer> parsed = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part == null) continue;
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            try {
                int enc = Integer.parseInt(trimmed);
                if (isKnownPassthroughBitstreamEncoding(enc)) {
                    parsed.add(enc);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        int[] out = new int[parsed.size()];
        for (int i = 0; i < parsed.size(); i++) out[i] = parsed.get(i);
        return out;
    }

    /**
     * Pure-JVM deterministic evaluator combining all Android TV passthrough capability signals:
     *
     * <ol>
     *   <li>{@link AudioDeviceInfo} outputs (explicit HDMI/ARC/eARC/Optical/Bus AND TV unified
     *       speaker HALs such as Hisense {@code VIDAA_TV} that declare AC3/E-AC3/DTS/TrueHD).
     *   <li>Direct playback platform probes (API 33+ {@code getDirectProfilesForAttributes} and API
     *       29–32 {@code AudioTrack.isDirectPlaybackSupported}).
     *   <li>Legacy {@code ACTION_HDMI_AUDIO_PLUG} sticky broadcast encodings (API 23–28 TV boxes).
     *   <li>Android TV manual/external surround settings.
     *   <li>OEM TV ARC/eARC/SPDIF system property hints ({@code persist.tv.sound_output}, {@code
     *       persist.sys.arc_connect}).
     * </ol>
     */
    static PassthroughProbe evaluatePassthrough(
            List<OutputDeviceSnapshot> outputDevices,
            int[] directPlaybackEncodings,
            int[] hdmiPlugEncodings,
            int[] settingsSurroundEncodings,
            String oemExternalRoute,
            boolean activeRouteIsBluetoothOrHeadphone,
            boolean forActivePlayback) {
        Set<Integer> verifiedEncodings = new LinkedHashSet<>();
        boolean sawExplicitDigital = false;
        boolean sawExplicitOpticalOnly = false;
        boolean sawExplicitHdmiOrArc = false;
        boolean sawExplicitIec61937 = false;
        boolean sawTvSpeakerBitstream = false;
        String deviceRouteHint = "";

        if (outputDevices != null) {
            for (OutputDeviceSnapshot dev : outputDevices) {
                if (dev == null) continue;
                int type = dev.type;
                boolean explicitDigital = isExplicitDigitalPassthroughDeviceType(type);
                boolean tvSpeaker = isTvForwardedSpeakerDeviceType(type);
                if (!explicitDigital && !tvSpeaker) continue;
                if (tvSpeaker && forActivePlayback && activeRouteIsBluetoothOrHeadphone) {
                    continue;
                }
                boolean devAddedBitstream = false;
                for (int enc : dev.encodings) {
                    if (isKnownPassthroughBitstreamEncoding(enc)) {
                        verifiedEncodings.add(enc);
                        devAddedBitstream = true;
                    } else if (explicitDigital && enc == ENCODING_IEC61937_VAL) {
                        sawExplicitIec61937 = true;
                    }
                }
                if (explicitDigital) {
                    if (devAddedBitstream || sawExplicitIec61937) {
                        sawExplicitDigital = true;
                    }
                    if (type == DEVICE_TYPE_HDMI_EARC) {
                        sawExplicitHdmiOrArc = true;
                        deviceRouteHint = "HDMI eARC";
                    } else if (type == DEVICE_TYPE_HDMI_ARC) {
                        sawExplicitHdmiOrArc = true;
                        if (deviceRouteHint.isEmpty()) deviceRouteHint = "HDMI ARC";
                    } else if (type == DEVICE_TYPE_HDMI) {
                        sawExplicitHdmiOrArc = true;
                    } else if (type == DEVICE_TYPE_LINE_DIGITAL) {
                        sawExplicitOpticalOnly = true;
                        if (deviceRouteHint.isEmpty()) deviceRouteHint = "光纤/同轴";
                    }
                } else if (tvSpeaker && devAddedBitstream) {
                    sawTvSpeakerBitstream = true;
                }
            }
        }

        if (!(forActivePlayback && activeRouteIsBluetoothOrHeadphone)) {
            if (directPlaybackEncodings != null) {
                for (int enc : directPlaybackEncodings) {
                    if (isKnownPassthroughBitstreamEncoding(enc)) {
                        verifiedEncodings.add(enc);
                    }
                }
            }
            if (hdmiPlugEncodings != null) {
                for (int enc : hdmiPlugEncodings) {
                    if (isKnownPassthroughBitstreamEncoding(enc)) {
                        verifiedEncodings.add(enc);
                    }
                }
            }
            if (settingsSurroundEncodings != null) {
                for (int enc : settingsSurroundEncodings) {
                    if (isKnownPassthroughBitstreamEncoding(enc)) {
                        verifiedEncodings.add(enc);
                    }
                }
            }
        }

        if (verifiedEncodings.isEmpty() && sawExplicitIec61937) {
            verifiedEncodings.add(ENCODING_AC3_VAL);
            if (sawExplicitHdmiOrArc) {
                verifiedEncodings.add(ENCODING_E_AC3_VAL);
            }
            verifiedEncodings.add(ENCODING_DTS_VAL);
        }

        String normalizedOemRoute = oemExternalRoute == null ? "" : oemExternalRoute.trim();
        boolean viaOemArcProp = !normalizedOemRoute.isEmpty();
        Set<Integer> effectiveEncodings = new LinkedHashSet<>(verifiedEncodings);
        if (effectiveEncodings.isEmpty()
                && viaOemArcProp
                && !(forActivePlayback && activeRouteIsBluetoothOrHeadphone)) {
            // OEM TV firmware confirmed external eARC/ARC/SPDIF audio output even though its HAL
            // did not expose compressed encodings to Java audio APIs. Keep
            // verifiedAudioApiEncodings
            // empty so ExoPlayer stays safe, while unlocking the toggle and supplying conservative
            // codecs for MPV.
            if ("光纤/同轴".equals(normalizedOemRoute)) {
                effectiveEncodings.add(ENCODING_AC3_VAL);
                effectiveEncodings.add(ENCODING_DTS_VAL);
            } else {
                effectiveEncodings.add(ENCODING_AC3_VAL);
                effectiveEncodings.add(ENCODING_E_AC3_VAL);
            }
        }

        if (effectiveEncodings.isEmpty()) {
            return PassthroughProbe.NONE;
        }

        String routeHint = "";
        if (viaOemArcProp) {
            routeHint = normalizedOemRoute;
        } else if (!deviceRouteHint.isEmpty()
                && (sawExplicitOpticalOnly && !sawExplicitHdmiOrArc)) {
            routeHint = "光纤";
        } else if ("HDMI eARC".equals(deviceRouteHint)) {
            routeHint = "HDMI eARC";
        } else if ("HDMI ARC".equals(deviceRouteHint)) {
            routeHint = "HDMI ARC";
        }

        String fmtSummary = formatCanonicalPassthroughSummary(effectiveEncodings);
        String mpvSpdif = formatCanonicalMpvSpdif(effectiveEncodings);
        String displaySummary = routeHint.isEmpty() ? fmtSummary : (routeHint + " · " + fmtSummary);

        return new PassthroughProbe(
                toIntArray(effectiveEncodings),
                toIntArray(verifiedEncodings),
                displaySummary,
                mpvSpdif,
                sawTvSpeakerBitstream && !sawExplicitDigital,
                viaOemArcProp,
                routeHint);
    }

    private static String formatCanonicalPassthroughSummary(Set<Integer> encodings) {
        if (encodings == null || encodings.isEmpty()) return "";
        List<String> labels = new ArrayList<>(5);
        if (encodings.contains(ENCODING_AC3_VAL)) labels.add("AC3");
        if (encodings.contains(ENCODING_E_AC3_VAL) || encodings.contains(ENCODING_E_AC3_JOC_VAL)) {
            labels.add("E-AC3");
        }
        if (encodings.contains(ENCODING_DTS_VAL)) labels.add("DTS");
        if (encodings.contains(ENCODING_DTS_HD_VAL)
                || encodings.contains(ENCODING_DTS_HD_MA_VAL)
                || encodings.contains(ENCODING_DTS_UHD_P2_VAL)) {
            labels.add("DTS-HD");
        }
        if (encodings.contains(ENCODING_DOLBY_TRUEHD_VAL)) labels.add("TrueHD");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < labels.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(labels.get(i));
        }
        return sb.toString();
    }

    private static String formatCanonicalMpvSpdif(Set<Integer> encodings) {
        if (encodings == null || encodings.isEmpty()) return "";
        List<String> codecs = new ArrayList<>(5);
        if (encodings.contains(ENCODING_AC3_VAL)) codecs.add("ac3");
        if (encodings.contains(ENCODING_E_AC3_VAL) || encodings.contains(ENCODING_E_AC3_JOC_VAL)) {
            codecs.add("eac3");
        }
        if (encodings.contains(ENCODING_DTS_VAL)) codecs.add("dts");
        if (encodings.contains(ENCODING_DTS_HD_VAL)
                || encodings.contains(ENCODING_DTS_HD_MA_VAL)
                || encodings.contains(ENCODING_DTS_UHD_P2_VAL)) {
            codecs.add("dts-hd");
        }
        if (encodings.contains(ENCODING_DOLBY_TRUEHD_VAL)) codecs.add("truehd");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < codecs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(codecs.get(i));
        }
        return sb.toString();
    }

    private static int[] toIntArray(Set<Integer> values) {
        if (values == null || values.isEmpty()) return new int[0];
        int[] out = new int[values.size()];
        int idx = 0;
        for (Integer v : values) {
            if (v != null) out[idx++] = v;
        }
        if (idx == out.length) return out;
        int[] trimmed = new int[idx];
        System.arraycopy(out, 0, trimmed, 0, idx);
        return trimmed;
    }

    private static String readSystemPropertySafe(String key) {
        if (key == null || key.isEmpty()) return "";
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object val = sp.getMethod("get", String.class, String.class).invoke(null, key, "");
            return val instanceof String ? ((String) val).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static final class PassthroughProbeApi29 {
        static int[] queryDirectSupportedEncodings() {
            int[] candidates = {
                ENCODING_AC3_VAL,
                ENCODING_E_AC3_VAL,
                ENCODING_E_AC3_JOC_VAL,
                ENCODING_DTS_VAL,
                ENCODING_DTS_HD_VAL,
                ENCODING_DOLBY_TRUEHD_VAL
            };
            int[] channelMasks = {AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.CHANNEL_OUT_5POINT1};
            AudioAttributes attrs =
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build();
            Set<Integer> supported = new LinkedHashSet<>();
            for (int enc : candidates) {
                for (int mask : channelMasks) {
                    try {
                        AudioFormat fmt =
                                new AudioFormat.Builder()
                                        .setEncoding(enc)
                                        .setSampleRate(48000)
                                        .setChannelMask(mask)
                                        .build();
                        if (AudioTrack.isDirectPlaybackSupported(fmt, attrs)) {
                            supported.add(enc);
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return toIntArray(supported);
        }
    }

    private static final class PassthroughProbeApi31 {
        static void appendDeviceProfileEncodings(AudioDeviceInfo device, Set<Integer> out) {
            if (device == null || out == null) return;
            try {
                List<AudioProfile> profiles = device.getAudioProfiles();
                if (profiles == null) return;
                for (AudioProfile p : profiles) {
                    if (p != null) out.add(p.getFormat());
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class PassthroughProbeApi33 {
        static int[] queryDirectProfiles(AudioManager audio) {
            if (audio == null) return new int[0];
            try {
                AudioAttributes attrs =
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build();
                List<AudioProfile> profiles = audio.getDirectProfilesForAttributes(attrs);
                if (profiles == null || profiles.isEmpty()) return new int[0];
                Set<Integer> encs = new LinkedHashSet<>();
                for (AudioProfile p : profiles) {
                    if (p != null) encs.add(p.getFormat());
                }
                return toIntArray(encs);
            } catch (Throwable ignored) {
                return new int[0];
            }
        }

        static boolean isActiveRouteBluetoothOrHeadphoneOnly(AudioManager audio) {
            if (audio == null) return false;
            try {
                AudioAttributes attrs =
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                                .build();
                List<AudioDeviceInfo> routed = audio.getAudioDevicesForAttributes(attrs);
                if (routed == null || routed.isEmpty()) return false;
                for (AudioDeviceInfo dev : routed) {
                    if (dev == null) continue;
                    if (!isBluetoothOrAnalogHeadphoneType(dev.getType())) {
                        return false;
                    }
                }
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    static PassthroughProbe probePassthrough(Context context) {
        return probePassthrough(context, false);
    }

    static PassthroughProbe probePassthrough(Context context, boolean forActivePlayback) {
        if (context == null || Build.VERSION.SDK_INT < 23) return PassthroughProbe.NONE;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            AudioManager audio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            List<OutputDeviceSnapshot> devices = new ArrayList<>();
            if (audio != null) {
                AudioDeviceInfo[] outs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                if (outs != null) {
                    for (AudioDeviceInfo out : outs) {
                        if (out == null) continue;
                        Set<Integer> devEncs = new LinkedHashSet<>();
                        int[] rawEncs = out.getEncodings();
                        if (rawEncs != null) {
                            for (int e : rawEncs) devEncs.add(e);
                        }
                        if (Build.VERSION.SDK_INT >= 31) {
                            PassthroughProbeApi31.appendDeviceProfileEncodings(out, devEncs);
                        }
                        CharSequence pname = out.getProductName();
                        devices.add(
                                new OutputDeviceSnapshot(
                                        out.getType(),
                                        pname == null ? "" : pname.toString(),
                                        toIntArray(devEncs)));
                    }
                }
            }

            int[] directEncodings = new int[0];
            boolean btOrHpOnlyRoute = false;
            if (Build.VERSION.SDK_INT >= 33 && audio != null) {
                btOrHpOnlyRoute =
                        PassthroughProbeApi33.isActiveRouteBluetoothOrHeadphoneOnly(audio);
                directEncodings = PassthroughProbeApi33.queryDirectProfiles(audio);
            }
            if (directEncodings.length == 0 && Build.VERSION.SDK_INT >= 29) {
                directEncodings = PassthroughProbeApi29.queryDirectSupportedEncodings();
            }

            int[] hdmiPlugEncodings = new int[0];
            try {
                Intent plug =
                        app.registerReceiver(
                                null, new IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG));
                if (plug != null && plug.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 0) == 1) {
                    int[] extra = plug.getIntArrayExtra(AudioManager.EXTRA_ENCODINGS);
                    if (extra != null) hdmiPlugEncodings = extra;
                }
            } catch (Throwable ignored) {
            }

            int[] settingsEncodings = new int[0];
            try {
                int surroundMode =
                        Settings.Global.getInt(
                                app.getContentResolver(), "encoded_surround_output", 0);
                if (surroundMode == 3) {
                    settingsEncodings =
                            parseEncodedSurroundFormats(
                                    Settings.Global.getString(
                                            app.getContentResolver(),
                                            "encoded_surround_output_enabled_formats"));
                } else if (Settings.Global.getInt(
                                app.getContentResolver(), "external_surround_sound_enabled", 0)
                        == 1) {
                    settingsEncodings = new int[] {ENCODING_AC3_VAL, ENCODING_E_AC3_VAL};
                }
            } catch (Throwable ignored) {
            }

            String oemRoute =
                    parseOemExternalAudioRoute(
                            readSystemPropertySafe("persist.tv.sound_output"),
                            readSystemPropertySafe("persist.sys.arc_connect"));

            return evaluatePassthrough(
                    devices,
                    directEncodings,
                    hdmiPlugEncodings,
                    settingsEncodings,
                    oemRoute,
                    btOrHpOnlyRoute,
                    forActivePlayback);
        } catch (Throwable ignored) {
            return PassthroughProbe.NONE;
        }
    }

    private static String probeHdmiPassthroughFormats(Context context) {
        return probePassthrough(context, false).summary;
    }

    private static String describeShortSpec(
            Snapshot s,
            boolean includeRam,
            boolean includeCores,
            boolean includeGles,
            boolean includeApi) {
        StringBuilder sb = new StringBuilder();
        if (includeRam) {
            sb.append(s.formattedRam()).append(" 内存");
        }
        if (includeCores && s.cpuCores > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(s.cpuCores).append(" 核");
        }
        if (includeGles && s.glEsMajorVersion > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("GLES ").append(s.glEsMajorVersion).append('.').append(s.glEsMinorVersion);
        }
        if (includeApi && s.sdkInt > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(s.formattedAndroidVersion());
        }
        return sb.toString();
    }

    private static String buildHardwareReason(String requirement, String currentSpec) {
        if (currentSpec == null || currentSpec.isEmpty()) {
            return requirement + " · 已自动关闭";
        }
        return "当前硬件不满足（本机 " + currentSpec + "，" + requirement + "）· 已自动关闭";
    }
}
