// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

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
     * users on borderline ~1.4–1.8 GB TVs explicitly accept stability risks to unlock the 3
     * memory-borderline switches ({@code TV_SEEK_PREVIEW}, {@code HDR_TONE_MAPPING}, {@code
     * CATPAW_NODE_ENABLED}).
     */
    static final String PREF_BORDERLINE_OVERRIDE = "tv_hw_borderline_override";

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
            return seekPreview.marginal || hdrToneMapping.marginal || catpawNode.marginal;
        }

        int marginalFeatureCount() {
            int c = 0;
            if (seekPreview.marginal) c++;
            if (hdrToneMapping.marginal) c++;
            if (catpawNode.marginal) c++;
            return c;
        }

        List<Gate> marginalGates() {
            List<Gate> list = new ArrayList<>(3);
            if (seekPreview.marginal) list.add(seekPreview);
            if (hdrToneMapping.marginal) list.add(hdrToneMapping);
            if (catpawNode.marginal) list.add(catpawNode);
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
            if (Prefs.HDR_TONE_MAPPING.equals(prefKey)) return "HDR 色调映射";
            if (Prefs.CATPAW_NODE_ENABLED.equals(prefKey)) return "CatPaw Node";
            return prefKey;
        }

        String buildBorderlineRiskMessage() {
            StringBuilder sb = new StringBuilder();
            sb.append("检测到本机为边缘临界配置（")
                    .append(snapshot.summaryLabel())
                    .append("），系统扣减显存/CMA 后可用内存处于 1.35～1.8 GB 临界区间。\n\n");
            sb.append("允许自担风险解锁以下 ").append(marginalFeatureCount()).append(" 项开关，但开启后可能出现以下异常：\n");
            int idx = 1;
            if (seekPreview.marginal) {
                sb.append(idx++).append("）快进画面预览：").append(seekPreview.riskNotice).append('\n');
            }
            if (hdrToneMapping.marginal) {
                sb.append(idx++)
                        .append("）MPV · HDR 自动峰值色调映射：")
                        .append(hdrToneMapping.riskNotice)
                        .append('\n');
            }
            if (catpawNode.marginal) {
                sb.append(idx++)
                        .append("）CatPaw Node 运行环境：")
                        .append(catpawNode.riskNotice)
                        .append('\n');
            }
            sb.append("\n提示：解锁后上述开关仍默认为「关闭」，需你按需逐项开启；随时可关闭本开关一键恢复默认保护。");
            sb.append(
                    "\n\n注：Anime4K 超分、4K 隧道模式、未接功放时的 HDMI 直通与 Android 12 级影院毛玻璃属于硬件物理限制，仍保持锁定以防直接崩溃。");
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

        // 1. 快进预览小窗：边播边二次解码需要 ≥2GB 内存 + ≥4 核 + Android 8.0+（或实测支持多路硬件 VPU）
        boolean seekCpuApiOk =
                coresGe4 && (s.sdkInt >= 26 || (s.sdkInt >= 23 && s.maxHwVideoInstances >= 2));
        boolean seekOk = ramGe2g && seekCpuApiOk;
        boolean seekMarginal = !seekOk && ramGeBorderline && seekCpuApiOk;
        String seekReason =
                seekOk
                        ? ""
                        : seekMarginal
                                ? "本机内存处于临界区间（"
                                        + s.formattedRam()
                                        + "，推荐 ≥2 GB），已默认保护关闭；开启「边缘临界配置解锁」后可自担风险启用"
                                : buildHardwareReason(
                                        "需 ≥2 GB 内存、四核及以上且 Android 8.0+（或双路硬解）",
                                        describeShortSpec(s, true, true, false, true));
        Gate seekPreview =
                new Gate(
                        Prefs.TV_SEEK_PREVIEW,
                        seekOk,
                        false,
                        seekMarginal,
                        seekMarginal ? "临界锁定" : "硬件受限",
                        seekReason,
                        "快进拖动时同时拉起解码与帧抓取，可能导致快进卡顿、缩略图延迟，或在 4K 播放时因内存吃紧被系统回收。");

        // 2. MPV Anime4K 实时超分：多通道 GPU 卷积着色器，需 ≥3GB 内存 + ≥4 核 + GLES 3.0+ + Android 8.0+
        boolean anime4kOk = ramGe3g && coresGe4 && gles3 && s.sdkInt >= 26;
        String anime4kReason =
                anime4kOk
                        ? ""
                        : buildHardwareReason(
                                "需 ≥3 GB 内存、四核、OpenGL ES 3.0+ 且 Android 8.0+",
                                describeShortSpec(s, true, true, true, true));
        Gate anime4k = new Gate(Prefs.ANIME4K_ENABLED, anime4kOk, false, "硬件受限", anime4kReason);

        // 3. 4K HDR 隧道模式：强依赖硬件解码器原生 FEATURE_TunneledPlayback，强开会导致黑屏或卡死
        boolean tunneledOk = s.sdkInt >= 24 && ramGe2g && s.hasTunneledVideoCodec;
        String tunneledReason;
        if (tunneledOk) {
            tunneledReason = "";
        } else if (!s.hasTunneledVideoCodec) {
            tunneledReason = "当前电视硬件解码器未声明支持视频隧道直通 · 已自动关闭";
        } else {
            tunneledReason =
                    buildHardwareReason(
                            "需 ≥2 GB 内存且 Android 7.0+",
                            describeShortSpec(s, true, false, false, true));
        }
        Gate tunneled =
                new Gate(Prefs.TUNNELED_PLAYBACK, tunneledOk, false, "硬件不支持", tunneledReason);

        // 4. MPV HDR 自动峰值色调映射 (libplacebo)：依赖 GLES 3.0+ GPU 与 ≥2GB 内存
        boolean hdrTmOk = ramGe2g && gles3 && s.sdkInt >= 26;
        boolean hdrMarginal = !hdrTmOk && ramGeBorderline && gles3 && s.sdkInt >= 26;
        String hdrTmReason =
                hdrTmOk
                        ? ""
                        : hdrMarginal
                                ? "本机内存处于临界区间（"
                                        + s.formattedRam()
                                        + "，推荐 ≥2 GB），已默认保护关闭；开启「边缘临界配置解锁」后可自担风险启用"
                                : buildHardwareReason(
                                        "需 ≥2 GB 内存、OpenGL ES 3.0+ 且 Android 8.0+",
                                        describeShortSpec(s, true, false, true, true));
        Gate hdrToneMapping =
                new Gate(
                        Prefs.HDR_TONE_MAPPING,
                        hdrTmOk,
                        false,
                        hdrMarginal,
                        hdrMarginal ? "临界锁定" : "硬件受限",
                        hdrTmReason,
                        "启用 libplacebo 实时色域峰值计算，在 4K 高码率 HDR 片源下可能引发 GPU 过载掉帧、发烫或音画不同步。");

        // 5. Exo / MPV 共用数字音频输出，拔出外设后只锁定开关，保留用户偏好。
        boolean hdmiOk = s.hasHdmiPassthrough;
        String hdmiReason = hdmiOk ? "" : "未检测到支持直通的 HDMI、ARC、eARC 或光纤输出，暂不可用";
        Gate hdmiPassthrough = new Gate(Prefs.TV_MPV_PASSTHROUGH, hdmiOk, true, "未接功放", hdmiReason);

        // 6. CatPaw Node 运行环境：内嵌 V8 引擎占 80-150MB 独立内存，1-1.5GB 盒子极易 OOM 闪退
        boolean nodeOk = ramGe2g && s.sdkInt >= 24;
        boolean nodeMarginal = !nodeOk && ramGeBorderline && s.sdkInt >= 24;
        String nodeReason =
                nodeOk
                        ? ""
                        : nodeMarginal
                                ? "本机内存处于临界区间（"
                                        + s.formattedRam()
                                        + "，推荐 ≥2 GB），已默认保护关闭；开启「边缘临界配置解锁」后可自担风险启用"
                                : buildHardwareReason(
                                        "Node 运行时需 ≥2 GB 内存且 Android 7.0+ 以避免闪退",
                                        describeShortSpec(s, true, false, false, true));
        Gate catpawNode =
                new Gate(
                        Prefs.CATPAW_NODE_ENABLED,
                        nodeOk,
                        false,
                        nodeMarginal,
                        nodeMarginal ? "临界锁定" : "内存不足",
                        nodeReason,
                        "常驻独立 Node.js V8 进程（额外占用约 80～150 MB 内存），播放 4K 影片时可能加剧内存抖动、切换卡顿或偶发 OOM 闪退。");

        // 7. 内置 CPython 3.11 爬虫引擎：1GB 严重低内存盒子易触发系统查杀
        boolean pyOk = ramGe15g;
        String pyReason =
                pyOk
                        ? ""
                        : buildHardwareReason(
                                "Python 运行时需 ≥1.5 GB 内存以避免低内存闪退",
                                describeShortSpec(s, true, false, false, false));
        Gate nativePython = new Gate(Prefs.NATIVE_PYTHON_ENABLED, pyOk, false, "内存不足", pyReason);

        // 8. 选集详情卡 & 详情页海报背景：仅在 1GB 严重低内存设备上自动关灰以防剧照纹理 OOM / 卡顿
        String severeReason =
                notSevereLowRam
                        ? ""
                        : buildHardwareReason(
                                "1 GB 级低内存设备已自动降级为精简布局防卡顿",
                                describeShortSpec(s, true, false, false, false));
        Gate episodeCards =
                new Gate(Prefs.TV_EPISODE_CARDS, notSevereLowRam, false, "低内存保护", severeReason);
        Gate detailArtwork =
                new Gate(Prefs.TV_DETAIL_ARTWORK, notSevereLowRam, false, "低内存保护", severeReason);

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

    // Most gates (including startup and playback controls) need only the cached SoC probe.
    static Report probe(Context context) {
        return probe(context, false);
    }

    static Report probe(Context context, boolean includeAudio) {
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
        String hdmiFormats = includeAudio ? probePassthrough(context).summary : "";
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
        return probe(context, Prefs.TV_MPV_PASSTHROUGH.equals(prefKey)).gateForPref(prefKey);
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
                            .setTitle("关闭边缘临界配置解锁？")
                            .setMessage("关闭后将立即恢复默认硬件保护，并自动关闭并锁定「" + marginalNames + "」中处于临界档的开关。")
                            .setNegativeButton("保持解锁", null)
                            .setPositiveButton(
                                    "恢复默认保护",
                                    (d, w) -> {
                                        acted[0] = true;
                                        setBorderlineOverride(a, a.prefs, false);
                                        a.closeEngines();
                                        a.toast("已恢复默认硬件保护并关闭临界功能");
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
                        .setTitle("开启边缘临界配置解锁（自担风险）")
                        .setMessage(report.buildBorderlineRiskMessage())
                        .setNegativeButton("保持默认保护", null)
                        .setPositiveButton(
                                "我已知晓风险，解锁开关",
                                (d, w) -> {
                                    acted[0] = true;
                                    setBorderlineOverride(a, a.prefs, true);
                                    a.toast(
                                            "已解锁 "
                                                    + report.marginalFeatureCount()
                                                    + " 项临界开关，可按需逐项开启");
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

    /** Enforce an already probed gate without querying the attached devices again. */
    static boolean enforceGate(Gate gate, SharedPreferences prefs, boolean defaultValue) {
        if (isGateUnlocked(gate, prefs)) return true;
        if (!gate.dynamicPeripheral
                && prefs != null
                && prefs.getBoolean(gate.prefKey, defaultValue)) {
            prefs.edit().putBoolean(gate.prefKey, false).apply();
        }
        return false;
    }

    /**
     * Returns the effective runtime boolean for {@code prefKey}, enforcing hardware gates even if a
     * saved preference or restored backup previously stored {@code true}. Automatically persists
     * {@code false} for fixed-SoC hardware gates so UI and stored preferences stay aligned.
     */
    static boolean isEffectiveEnabled(
            Context context, SharedPreferences prefs, String prefKey, boolean defaultValue) {
        Gate gate = gateFor(context, prefKey);
        if (!enforceGate(gate, prefs, defaultValue)) return false;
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

    static final class OutputDeviceSnapshot {
        final int type;
        final int[] encodings;

        OutputDeviceSnapshot(int type, int[] encodings) {
            this.type = type;
            this.encodings = encodings == null ? new int[0] : encodings;
        }
    }

    static final class PassthroughProbe {
        static final PassthroughProbe NONE = new PassthroughProbe("", Collections.emptySet());
        final int[] verifiedAudioApiEncodings;
        final String summary;
        final String mpvSpdifFormats;

        PassthroughProbe(String route, Set<Integer> formats) {
            verifiedAudioApiEncodings = toIntArray(formats);
            StringBuilder labels = new StringBuilder();
            StringBuilder codecs = new StringBuilder();
            if (formats.contains(AudioFormat.ENCODING_AC3)) {
                appendFormat(labels, codecs, "AC3", "ac3");
            }
            if (formats.contains(AudioFormat.ENCODING_E_AC3)
                    || formats.contains(AudioFormat.ENCODING_E_AC3_JOC)) {
                appendFormat(labels, codecs, "E-AC3", "eac3");
            }
            if (formats.contains(AudioFormat.ENCODING_DTS)) {
                appendFormat(labels, codecs, "DTS", "dts");
            }
            if (formats.contains(AudioFormat.ENCODING_DTS_HD)
                    || formats.contains(AudioFormat.ENCODING_DTS_HD_MA)
                    || formats.contains(AudioFormat.ENCODING_DTS_UHD_P2)) {
                appendFormat(labels, codecs, "DTS-HD", "dts-hd");
            }
            if (formats.contains(AudioFormat.ENCODING_DOLBY_TRUEHD)) {
                appendFormat(labels, codecs, "TrueHD", "truehd");
            }
            summary = (route.isEmpty() ? "" : route + " · ") + labels;
            mpvSpdifFormats = codecs.toString();
        }

        private static void appendFormat(
                StringBuilder labels, StringBuilder codecs, String label, String codec) {
            if (labels.length() > 0) {
                labels.append('/');
                codecs.append(',');
            }
            labels.append(label);
            codecs.append(codec);
        }
    }

    static boolean allowPassthrough(boolean enabled, int preset, int boostDb) {
        return enabled && preset == TvAudioEffectProcessor.PRESET_ORIGINAL && boostDb <= 0;
    }

    private static String digitalRoute(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_HDMI_EARC:
                return "HDMI eARC";
            case AudioDeviceInfo.TYPE_HDMI_ARC:
                return "HDMI ARC";
            case AudioDeviceInfo.TYPE_HDMI:
                return "HDMI";
            case AudioDeviceInfo.TYPE_LINE_DIGITAL:
                return "光纤/同轴";
            default:
                return "";
        }
    }

    private static boolean isTvSpeaker(int type) {
        return type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                || type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE;
    }

    private static boolean isHeadphoneOutput(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
            case AudioDeviceInfo.TYPE_BLE_SPEAKER:
            case AudioDeviceInfo.TYPE_BLE_BROADCAST:
            case AudioDeviceInfo.TYPE_HEARING_AID:
                return true;
            default:
                return false;
        }
    }

    static boolean isKnownPassthroughBitstreamEncoding(int encoding) {
        return encoding == AudioFormat.ENCODING_AC3
                || encoding == AudioFormat.ENCODING_E_AC3
                || encoding == AudioFormat.ENCODING_E_AC3_JOC
                || encoding == AudioFormat.ENCODING_DTS
                || encoding == AudioFormat.ENCODING_DTS_HD
                || encoding == AudioFormat.ENCODING_DTS_HD_MA
                || encoding == AudioFormat.ENCODING_DTS_UHD_P2
                || encoding == AudioFormat.ENCODING_DOLBY_TRUEHD;
    }

    // Some VIDAA TVs expose ARC through TYPE_BUILTIN_SPEAKER. A stale connection flag
    // must never override an explicit local output or an unplugged receiver.
    static String parseOemExternalAudioRoute(String output, String connection) {
        String out = output == null ? "" : output.trim().toLowerCase(Locale.ROOT);
        String arc = connection == null ? "" : connection.trim().toLowerCase(Locale.ROOT);
        if (out.equals("optical") || out.equals("spdif") || out.equals("coax")) return "光纤/同轴";
        if (arc.equals("0")
                || arc.equals("false")
                || arc.equals("off")
                || arc.equals("none")
                || arc.contains("disconnect")
                || arc.contains("unplug")
                || arc.contains("_off")) {
            return "";
        }
        if (out.equals("hdmi earc") || out.equals("earc")) return "HDMI eARC";
        if (out.equals("hdmi arc") || out.equals("arc")) return "HDMI ARC";
        if (!out.isEmpty()) return "";
        if (arc.equals("earc_on")) return "HDMI eARC";
        return arc.equals("arc_on") ? "HDMI ARC" : "";
    }

    /**
     * Parses Android TV {@code Settings.Global.encoded_surround_output_enabled_formats} (comma-
     * separated integer {@link AudioFormat} encoding constants).
     */
    static int[] parseEncodedSurroundFormats(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new int[0];
        Set<Integer> parsed = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            try {
                int enc = Integer.parseInt(part.trim());
                if (isKnownPassthroughBitstreamEncoding(enc)) parsed.add(enc);
            } catch (NumberFormatException ignored) {
            }
        }
        return toIntArray(parsed);
    }

    private static void addBitstreams(Set<Integer> formats, int[] encodings) {
        if (encodings == null) return;
        for (int enc : encodings) {
            if (isKnownPassthroughBitstreamEncoding(enc)) formats.add(enc);
        }
    }

    /**
     * Only enable a codec when a digital route AND a corresponding Audio API encoding exist.
     * Settings can narrow that list, never create it. An IEC61937 container alone proves neither
     * Dolby nor DTS support. Ignore internal speakers unless the TV reports ARC/SPDIF output.
     */
    static PassthroughProbe evaluatePassthrough(
            List<OutputDeviceSnapshot> devices,
            int[] directEncodings,
            int[] pluggedHdmiEncodings,
            int[] manualFormats,
            String oemRoute) {
        Set<Integer> formats = new LinkedHashSet<>();
        String route = "";
        boolean hasSpeaker = false;
        boolean hasOptical = false;
        for (OutputDeviceSnapshot dev : devices) {
            if (isHeadphoneOutput(dev.type)) return PassthroughProbe.NONE;
            hasSpeaker |= isTvSpeaker(dev.type);
            hasOptical |= dev.type == AudioDeviceInfo.TYPE_LINE_DIGITAL;
            String label = digitalRoute(dev.type);
            if (label.isEmpty()) continue;
            // Before API 33 a connected output need not be the active one. Do not combine
            // incompatible sinks (for example eARC TrueHD and an optical stereo receiver).
            if (route.isEmpty()) {
                route = label;
                addBitstreams(formats, dev.encodings);
            } else {
                Set<Integer> common = new LinkedHashSet<>();
                addBitstreams(common, dev.encodings);
                formats.retainAll(common);
                if (formats.isEmpty()) return PassthroughProbe.NONE;
                if (!route.equals(label)) route = "数字音频";
            }
        }
        if (pluggedHdmiEncodings != null && formats.isEmpty() && !"光纤/同轴".equals(route)) {
            if (route.isEmpty()) route = "HDMI";
            addBitstreams(formats, pluggedHdmiEncodings);
        }
        if (route.isEmpty() && hasSpeaker && !oemRoute.isEmpty()) {
            route = oemRoute;
            for (OutputDeviceSnapshot dev : devices) {
                if (isTvSpeaker(dev.type)) addBitstreams(formats, dev.encodings);
            }
        }
        if (route.isEmpty()) return PassthroughProbe.NONE;
        if (formats.isEmpty()) addBitstreams(formats, directEncodings);
        if (hasOptical || "光纤/同轴".equals(route)) {
            formats.retainAll(
                    java.util.Arrays.asList(AudioFormat.ENCODING_AC3, AudioFormat.ENCODING_DTS));
        }
        if (manualFormats != null) {
            Set<Integer> allowed = new LinkedHashSet<>();
            addBitstreams(allowed, manualFormats);
            formats.retainAll(allowed);
        }
        return formats.isEmpty() ? PassthroughProbe.NONE : new PassthroughProbe(route, formats);
    }

    private static int[] toIntArray(Set<Integer> values) {
        int[] out = new int[values.size()];
        int idx = 0;
        for (int value : values) out[idx++] = value;
        return out;
    }

    private static String readSystemPropertySafe(String key) {
        if (key == null || key.isEmpty()) return "";
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object val = sp.getMethod("get", String.class, String.class).invoke(null, key, "");
            return val instanceof String ? ((String) val).trim() : "";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return "";
        }
    }

    private static AudioAttributes movieAudioAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build();
    }

    private static final class PassthroughProbeApi29 {
        static int[] queryDirectSupportedEncodings() {
            int[] candidates = {
                AudioFormat.ENCODING_AC3,
                AudioFormat.ENCODING_E_AC3,
                AudioFormat.ENCODING_E_AC3_JOC,
                AudioFormat.ENCODING_DTS,
                AudioFormat.ENCODING_DTS_HD,
                AudioFormat.ENCODING_DOLBY_TRUEHD
            };
            int[] channelMasks = {AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.CHANNEL_OUT_5POINT1};
            AudioAttributes attrs = movieAudioAttributes();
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
                    } catch (RuntimeException | LinkageError ignored) {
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
                    if (p != null && isKnownPassthroughBitstreamEncoding(p.getFormat())) {
                        out.add(p.getFormat());
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
    }

    private static final class PassthroughProbeApi33 {
        static int[] queryDirectProfiles(AudioManager audio) {
            if (audio == null) return new int[0];
            try {
                AudioAttributes attrs = movieAudioAttributes();
                List<AudioProfile> profiles = audio.getDirectProfilesForAttributes(attrs);
                if (profiles == null || profiles.isEmpty()) return new int[0];
                Set<Integer> encs = new LinkedHashSet<>();
                for (AudioProfile p : profiles) {
                    if (p != null) encs.add(p.getFormat());
                }
                return toIntArray(encs);
            } catch (RuntimeException | LinkageError ignored) {
                return new int[0];
            }
        }

        static AudioDeviceInfo[] activeOutputs(AudioManager audio) {
            try {
                AudioAttributes attrs = movieAudioAttributes();
                List<AudioDeviceInfo> routed = audio.getAudioDevicesForAttributes(attrs);
                if (routed != null && !routed.isEmpty())
                    return routed.toArray(new AudioDeviceInfo[0]);
            } catch (RuntimeException ignored) {
            }
            return null;
        }
    }

    static PassthroughProbe probePassthrough(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 23) return PassthroughProbe.NONE;
        try {
            AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) return PassthroughProbe.NONE;
            AudioDeviceInfo[] active =
                    Build.VERSION.SDK_INT >= 33 ? PassthroughProbeApi33.activeOutputs(audio) : null;
            AudioDeviceInfo[] outputs =
                    active != null ? active : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            List<OutputDeviceSnapshot> devices = new ArrayList<>();
            boolean digital = false;
            boolean speakerBitstream = false;
            for (AudioDeviceInfo device : outputs) {
                if (device == null) continue;
                int type = device.getType();
                if (isHeadphoneOutput(type)) return PassthroughProbe.NONE;
                boolean external = !digitalRoute(type).isEmpty();
                if (!external && !isTvSpeaker(type)) continue;
                digital |= external;
                Set<Integer> encodings = new LinkedHashSet<>();
                addBitstreams(encodings, device.getEncodings());
                if (Build.VERSION.SDK_INT >= 31 && encodings.isEmpty()) {
                    PassthroughProbeApi31.appendDeviceProfileEncodings(device, encodings);
                }
                speakerBitstream |= !external && !encodings.isEmpty();
                devices.add(new OutputDeviceSnapshot(type, toIntArray(encodings)));
            }

            int[] pluggedHdmi = null;
            if (active == null) {
                try {
                    Intent plug =
                            context.registerReceiver(
                                    null, new IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG));
                    if (plug != null
                            && plug.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 0) == 1) {
                        pluggedHdmi = plug.getIntArrayExtra(AudioManager.EXTRA_ENCODINGS);
                    }
                } catch (RuntimeException ignored) {
                }
            }

            String oem = "";
            if (!digital && pluggedHdmi == null) {
                if (!speakerBitstream) return PassthroughProbe.NONE;
                oem =
                        parseOemExternalAudioRoute(
                                readSystemPropertySafe("persist.tv.sound_output"),
                                readSystemPropertySafe("persist.sys.arc_connect"));
                if (oem.isEmpty()) return PassthroughProbe.NONE;
            }
            int[] manual = null;
            try {
                int surroundMode =
                        Settings.Global.getInt(
                                context.getContentResolver(), "encoded_surround_output", 0);
                if (surroundMode == 1) return PassthroughProbe.NONE;
                if (surroundMode == 3) {
                    manual =
                            parseEncodedSurroundFormats(
                                    Settings.Global.getString(
                                            context.getContentResolver(),
                                            "encoded_surround_output_enabled_formats"));
                }
            } catch (RuntimeException ignored) {
            }

            PassthroughProbe probe = evaluatePassthrough(devices, null, pluggedHdmi, manual, oem);
            // A direct playback probe can require up to twelve binder calls. Only consult it
            // when an external digital path exists but its codec list is incomplete.
            if (probe != PassthroughProbe.NONE || Build.VERSION.SDK_INT < 29) return probe;
            int[] direct =
                    Build.VERSION.SDK_INT >= 33
                            ? PassthroughProbeApi33.queryDirectProfiles(audio)
                            : PassthroughProbeApi29.queryDirectSupportedEncodings();
            return evaluatePassthrough(devices, direct, pluggedHdmi, manual, oem);
        } catch (RuntimeException | LinkageError ignored) {
            return PassthroughProbe.NONE;
        }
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
