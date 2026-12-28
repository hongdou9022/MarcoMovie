// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Pure-JVM regression checks for Android TV MPV playback smoothness optimizations (zero-copy
 * mediacodec default, vo=gpu convergence for non-DV5 streams, lightweight single-pass GLES
 * defaults, instant keyframe seek, dynamic scaletempo, and smart interlaced IPTV fallback).
 */
public final class TvMpvSmoothnessChecks {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        passed++;
        System.out.println("PASS: " + label);
    }

    public static void main(String[] args) throws Exception {
        // 1. Runtime TV hwdec selection prioritizes zero-copy mediacodec for SDR & HDR10/HLG
        check(
                "mediacodec,mediacodec-copy"
                        .equals(MpvPlayer.selectTvRuntimeHwdec(0, false, false, "", "hevc")),
                "TV runtime hwdec defaults to zero-copy mediacodec,mediacodec-copy on SDR/HDR10");
        check(
                "mediacodec,mediacodec-copy"
                        .equals(MpvPlayer.selectTvRuntimeHwdec(1, false, false, "", "h264")),
                "TV runtime hwdec keeps zero-copy in explicit hardware mode");
        check(
                "mediacodec,mediacodec-copy"
                        .equals(MpvPlayer.selectTvRuntimeHwdec(0, false, true, "", "hevc")),
                "TV runtime hwdec keeps zero-copy for DV5 GPU shader path");
        check(
                "mediacodec-copy"
                        .equals(MpvPlayer.selectTvRuntimeHwdec(0, true, false, "", "hevc")),
                "TV runtime hwdec uses mediacodec-copy only when Anime4K planar shader is active");
        check(
                "mediacodec-copy"
                        .equals(MpvPlayer.selectTvRuntimeHwdec(0, false, false, "av1,vp9", "AV1")),
                "TV runtime hwdec respects codec blacklist for mediacodec-copy fallback");
        check(
                "no".equals(MpvPlayer.selectTvRuntimeHwdec(2, false, false, "", "hevc")),
                "TV runtime hwdec honors explicit software mode (decoderMode=2)");

        // 2. Runtime TV vo selection converges all non-DV5 playback onto vo=gpu
        check(
                "gpu".equals(MpvPlayer.selectTvRuntimeVo(false))
                        && "gpu-next".equals(MpvPlayer.selectTvRuntimeVo(true)),
                "TV runtime vo routes non-DV5 streams to lightweight vo=gpu and reserves vo=gpu-next strictly for DV5");

        // 3. Bounded lavc decode threads & hwdec-extra-frames
        check(
                "4".equals(MpvPlayer.resolveTvLavcDecodeThreads(false, 8))
                        && "2".equals(MpvPlayer.resolveTvLavcDecodeThreads(false, 2))
                        && "4".equals(MpvPlayer.resolveTvLavcDecodeThreads(false, 4))
                        && "6".equals(MpvPlayer.resolveTvLavcDecodeThreads(true, 8)),
                "TV lavc decode threads stay bounded (2-4 on 32-bit TV, 2-6 on 64-bit)");
        check(
                "0".equals(MpvPlayer.resolveTvHwdecExtraFrames(true, false))
                        && "2".equals(MpvPlayer.resolveTvHwdecExtraFrames(false, false))
                        && "3".equals(MpvPlayer.resolveTvHwdecExtraFrames(false, true)),
                "TV hwdec-extra-frames preserves 0 for DV5 Amlogic OMX budget and 2/3 for smooth normal playback");

        // 4. Dynamic scaletempo: disabled at 1.0x and passthrough, enabled only on speed != 1.0x
        check(
                !MpvPlayer.shouldEnableScaletempo(1.0f, "")
                        && !MpvPlayer.shouldEnableScaletempo(1.005f, "")
                        && MpvPlayer.shouldEnableScaletempo(1.25f, "")
                        && MpvPlayer.shouldEnableScaletempo(0.75f, "")
                        && !MpvPlayer.shouldEnableScaletempo(1.5f, "ac3,eac3"),
                "scaletempo stays off at 1.0x and HDMI passthrough, enabling dynamically only for non-1.0x speed");

        // 5. Smart live TV hwdec: progressive stays zero-copy, 1080i/576i starts on mediacodec-copy
        check(
                "mediacodec,mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveTvLiveHwdec(
                                                "mediacodec,mediacodec-copy",
                                                "http://live.example/cctv1_4k50.m3u8",
                                                "CCTV-1 4K"))
                        && "mediacodec-copy"
                                .equals(
                                        MpvPlayer.resolveTvLiveHwdec(
                                                "mediacodec,mediacodec-copy",
                                                "http://live.example/cctv5_1080i.ts",
                                                "CCTV-5 1080i"))
                        && "no"
                                .equals(
                                        MpvPlayer.resolveTvLiveHwdec(
                                                "no",
                                                "http://live.example/cctv5_1080i.ts",
                                                "CCTV-5 1080i")),
                "Live TV keeps zero-copy for progressive 1080p/4K streams and switches 1080i/576i to mediacodec-copy");

        // 6. Source invariants in android-tv MpvPlayer.java
        String src =
                new String(
                        Files.readAllBytes(
                                Paths.get(
                                        "android-tv/src/main/java/com/pilipala/marcomovie/MpvPlayer.java")),
                        StandardCharsets.UTF_8);
        check(
                src.contains("MPVLib.setOptionString(\"fbo-format\", \"rgba8\")")
                        && src.contains("MPVLib.setOptionString(\"scale\", \"bilinear\")")
                        && src.contains("MPVLib.setOptionString(\"dither-depth\", \"no\")")
                        && src.contains("MPVLib.setOptionString(\"deband\", \"no\")")
                        && src.contains("MPVLib.setOptionString(\"hr-seek\", \"no\")")
                        && src.contains("MPVLib.setOptionString(\"video-sync\", \"audio\")")
                        && src.contains("MPVLib.setOptionString(\"demuxer-thread\", \"yes\")")
                        && src.contains("MPVLib.setOptionString(\"tone-mapping\", \"bt.2390\")")
                        && src.contains("MPVLib.setOptionString(\"vd-lavc-framedrop\", \"nonref\")")
                        && src.contains("MPVLib.observeProperty(\"video-params/interlaced\"")
                        && src.contains("selectTvRuntimeHwdec(")
                        && src.contains("selectTvRuntimeVo("),
                "MpvPlayer.java applies TV lightweight GLES rendering, instant seek, audio-buffer, and dynamic interlace detection");

        System.out.println("{\"ok\":true,\"checks\":" + passed + "}");
    }
}
