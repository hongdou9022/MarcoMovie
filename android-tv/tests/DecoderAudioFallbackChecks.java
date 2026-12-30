package com.cloud.movie.tv;

import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Pure-JVM verification of Android TV audio decoder fallback rules:
 * clear vendor Dolby/DTS fallback to FFmpeg AND DRM-encrypted track preservation.
 */
public final class DecoderAudioFallbackChecks {
    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError("FAILED: " + message);
    }

    private static MediaCodecInfo fakeCodec(String name, String mime, boolean secure) {
        return MediaCodecInfo.newInstance(name, mime, mime, null, true, false, true, false, secure);
    }

    private static MediaCodecInfo fakeCodec(String name, String mime) {
        return fakeCodec(name, mime, false);
    }

    private static Format formatOf(String mime, int cryptoType, boolean withDrmInitData) {
        Format.Builder b =
                new Format.Builder()
                        .setSampleMimeType(mime)
                        .setChannelCount(6)
                        .setSampleRate(48000)
                        .setCryptoType(cryptoType);
        if (withDrmInitData) {
            b.setDrmInitData(new DrmInitData("cenc"));
        }
        return b.build();
    }

    public static void main(String[] args) {
        check(
                DecoderRenderersFactory.retryUhdAllocation(
                                1100, true, MimeTypes.VIDEO_H265, 3840, 2160)
                        && DecoderRenderersFactory.retryUhdAllocation(
                                -12, true, MimeTypes.VIDEO_H265, 3840, 1608)
                        && !DecoderRenderersFactory.retryUhdAllocation(
                                1101, true, MimeTypes.VIDEO_H265, 3840, 2160)
                        && !DecoderRenderersFactory.retryUhdAllocation(
                                1100, false, MimeTypes.VIDEO_H265, 3840, 2160)
                        && !DecoderRenderersFactory.retryUhdAllocation(
                                1100, true, MimeTypes.VIDEO_H265, 1920, 1080)
                        && !DecoderRenderersFactory.retryUhdAllocation(
                                1100, true, MimeTypes.VIDEO_H264, 3840, 2160),
                "only UHD HEVC hardware buffer allocation errors get a handoff retry");
        // 1. Cinema surround MIMEs recognized
        for (String mime :
                new String[] {
                    MimeTypes.AUDIO_AC3,
                    MimeTypes.AUDIO_E_AC3,
                    MimeTypes.AUDIO_E_AC3_JOC,
                    MimeTypes.AUDIO_DTS,
                    MimeTypes.AUDIO_DTS_HD,
                    MimeTypes.AUDIO_DTS_EXPRESS,
                    MimeTypes.AUDIO_DTS_X,
                    MimeTypes.AUDIO_TRUEHD
                }) {
            check(DecoderRenderersFactory.isCinemaAudioMime(mime), "cinema mime " + mime);
        }
        check(!DecoderRenderersFactory.isCinemaAudioMime(MimeTypes.AUDIO_AAC), "aac not cinema");
        check(!DecoderRenderersFactory.isCinemaAudioMime(MimeTypes.AUDIO_MPEG), "mp3 not cinema");
        check(!DecoderRenderersFactory.isCinemaAudioMime(MimeTypes.AUDIO_OPUS), "opus not cinema");

        // 2. Broken Amlogic vendor audio decoders ALWAYS flagged
        check(
                DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.amlogic.audio.decoder.ac3", MimeTypes.AUDIO_AC3),
                "amlogic ac3 flagged");
        check(
                DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.amlogic.audio.decoder.eac3", MimeTypes.AUDIO_E_AC3),
                "amlogic eac3 flagged");
        check(
                DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.amlogic.audio.decoder.eac3", MimeTypes.AUDIO_E_AC3_JOC),
                "amlogic eac3 for atmos flagged");
        check(
                DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.amlogic.audio.decoder.dtshd", MimeTypes.AUDIO_DTS_HD),
                "amlogic dtshd flagged");
        check(
                DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.amlogic.audio.decoder.ffmpeg", MimeTypes.AUDIO_AAC),
                "amlogic ffmpeg audio stub flagged");
        check(
                DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.MTK.AUDIO.DECODER.AC3", MimeTypes.AUDIO_AC3),
                "vendor mtk ac3 flagged");

        // 3. Standard AOSP audio decoders preserved
        check(
                !DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.google.aac.decoder", MimeTypes.AUDIO_AAC),
                "google aac preserved");
        check(
                !DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "c2.android.aac.decoder", MimeTypes.AUDIO_AAC),
                "c2 android aac preserved");
        check(
                !DecoderRenderersFactory.isSilentOrUnreliableVendorAudioCodec(
                        "OMX.google.opus.decoder", MimeTypes.AUDIO_OPUS),
                "google opus preserved");

        // 4. Clear tracks: filter strips silent Amlogic AC-3/E-AC-3/Atmos when FFmpeg + PCM sink
        // can handle
        MediaCodecInfo amlAc3 = fakeCodec("OMX.amlogic.audio.decoder.ac3", MimeTypes.AUDIO_AC3);
        MediaCodecInfo amlEac3 = fakeCodec("OMX.amlogic.audio.decoder.eac3", MimeTypes.AUDIO_E_AC3);
        MediaCodecInfo vendorSecureEac3 =
                fakeCodec("OMX.vendor.audio.decoder.eac3.secure", MimeTypes.AUDIO_E_AC3, true);
        MediaCodecInfo gooAac = fakeCodec("OMX.google.aac.decoder", MimeTypes.AUDIO_AAC);
        MediaCodecInfo amlFfmpegAac =
                fakeCodec("OMX.amlogic.audio.decoder.ffmpeg", MimeTypes.AUDIO_AAC);

        Format clearAc3 = formatOf(MimeTypes.AUDIO_AC3, C.CRYPTO_TYPE_NONE, false);
        Format clearEac3 = formatOf(MimeTypes.AUDIO_E_AC3, C.CRYPTO_TYPE_NONE, false);
        Format clearAtmos = formatOf(MimeTypes.AUDIO_E_AC3_JOC, C.CRYPTO_TYPE_NONE, false);
        Format clearAac = formatOf(MimeTypes.AUDIO_AAC, C.CRYPTO_TYPE_NONE, false);

        List<MediaCodecInfo> ac3Out =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        clearAc3,
                        MimeTypes.AUDIO_AC3,
                        Collections.singletonList(amlAc3),
                        false,
                        false,
                        true,
                        true,
                        true);
        check(ac3Out.isEmpty(), "clear ac3 drops amlogic stub so Media3 uses FfmpegAudioRenderer");

        List<MediaCodecInfo> eac3Out =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        clearEac3,
                        MimeTypes.AUDIO_E_AC3,
                        Collections.singletonList(amlEac3),
                        false,
                        false,
                        true,
                        true,
                        true);
        check(
                eac3Out.isEmpty(),
                "clear eac3 drops amlogic stub so Media3 uses FfmpegAudioRenderer");

        List<MediaCodecInfo> eac3JocOut =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        clearAtmos,
                        MimeTypes.AUDIO_E_AC3_JOC,
                        Collections.singletonList(amlEac3),
                        false,
                        false,
                        true,
                        true,
                        true);
        check(
                eac3JocOut.isEmpty(),
                "clear eac3-joc drops amlogic stub so Media3 uses FfmpegAudioRenderer");

        List<MediaCodecInfo> aacOut =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        clearAac,
                        MimeTypes.AUDIO_AAC,
                        Arrays.asList(amlFfmpegAac, gooAac),
                        false,
                        false,
                        true,
                        true,
                        true);
        check(
                aacOut.size() == 1 && "OMX.google.aac.decoder".equals(aacOut.get(0).name),
                "clear aac keeps google decoder and drops amlogic stub");

        // 5. R14 P1 DRM-protected tracks: BOTH secure-decoder-required AND
        // encrypted-without-secure-decoder
        //    MUST preserve platform vendor decoders because FfmpegAudioRenderer returns
        // FORMAT_UNSUPPORTED_DRM!
        Format protectedEac3 = formatOf(MimeTypes.AUDIO_E_AC3, C.CRYPTO_TYPE_FRAMEWORK, false);
        Format protectedDrmInitOnly = formatOf(MimeTypes.AUDIO_E_AC3, C.CRYPTO_TYPE_NONE, true);
        Format protectedAac = formatOf(MimeTypes.AUDIO_AAC, C.CRYPTO_TYPE_FRAMEWORK, false);

        List<MediaCodecInfo> protectedSecureOut =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        protectedEac3,
                        MimeTypes.AUDIO_E_AC3,
                        Collections.singletonList(vendorSecureEac3),
                        true,
                        false,
                        true,
                        true,
                        true);
        check(
                protectedSecureOut.size() == 1
                        && "OMX.vendor.audio.decoder.eac3.secure"
                                .equals(protectedSecureOut.get(0).name),
                "R14 P1: protected E-AC-3 requiring secure decoder preserves platform codec");

        List<MediaCodecInfo> protectedNoSecureOut =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        protectedEac3,
                        MimeTypes.AUDIO_E_AC3,
                        Collections.singletonList(amlEac3),
                        false,
                        false,
                        true,
                        true,
                        true);
        check(
                protectedNoSecureOut.size() == 1
                        && "OMX.amlogic.audio.decoder.eac3"
                                .equals(protectedNoSecureOut.get(0).name),
                "R14 P1: encrypted E-AC-3 with requiresSecureDecoder=false STILL preserves platform codec");

        List<MediaCodecInfo> protectedDrmInitOut =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        protectedDrmInitOnly,
                        MimeTypes.AUDIO_E_AC3,
                        Collections.singletonList(amlEac3),
                        false,
                        false,
                        true,
                        true,
                        true);
        check(
                protectedDrmInitOut.size() == 1,
                "R14 P1: track carrying drmInitData preserves platform codec");

        List<MediaCodecInfo> protectedAacOut =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        protectedAac,
                        MimeTypes.AUDIO_AAC,
                        Collections.singletonList(gooAac),
                        false,
                        false,
                        true,
                        true,
                        true);
        check(
                protectedAacOut.size() == 1
                        && "OMX.google.aac.decoder".equals(protectedAacOut.get(0).name),
                "R14 P1: protected AAC control preserves AOSP codec");

        // 6. Controls: tunneling, FFmpeg unavailable, MIME unsupported by FFmpeg, or sink doesn't
        // support PCM
        List<MediaCodecInfo> tunneledClear =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        clearEac3,
                        MimeTypes.AUDIO_E_AC3,
                        Collections.singletonList(amlEac3),
                        false,
                        true,
                        true,
                        true,
                        true);
        check(tunneledClear.size() == 1, "keep vendor codec when tunneling (clear)");

        List<MediaCodecInfo> tunneledProtected =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        protectedEac3,
                        MimeTypes.AUDIO_E_AC3,
                        Collections.singletonList(vendorSecureEac3),
                        true,
                        true,
                        true,
                        true,
                        true);
        check(tunneledProtected.size() == 1, "keep vendor codec when tunneling (protected)");

        List<MediaCodecInfo> noFfmpegClear =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        clearAc3,
                        MimeTypes.AUDIO_AC3,
                        Collections.singletonList(amlAc3),
                        false,
                        false,
                        false,
                        false,
                        true);
        check(noFfmpegClear.size() == 1, "keep vendor codec when ffmpeg unavailable (clear)");

        List<MediaCodecInfo> noFfmpegProtected =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        protectedEac3,
                        MimeTypes.AUDIO_E_AC3,
                        Collections.singletonList(vendorSecureEac3),
                        true,
                        false,
                        false,
                        false,
                        true);
        check(
                noFfmpegProtected.size() == 1,
                "keep vendor codec when ffmpeg unavailable (protected)");

        List<MediaCodecInfo> noSinkPcm =
                DecoderRenderersFactory.filterAudioDecodersForFormat(
                        clearAc3,
                        MimeTypes.AUDIO_AC3,
                        Collections.singletonList(amlAc3),
                        false,
                        false,
                        true,
                        true,
                        false);
        check(noSinkPcm.size() == 1, "keep vendor codec when AudioSink cannot accept PCM output");

        // 7. Legacy helper direct control checks preserved
        check(
                DecoderRenderersFactory.filterAudioDecodersForFfmpegFallback(
                                MimeTypes.AUDIO_AC3, Collections.singletonList(amlAc3), false, true)
                        .isEmpty(),
                "legacy MIME filter empties clear ac3");
        check(
                DecoderRenderersFactory.filterAudioDecodersForFfmpegFallback(
                                        MimeTypes.AUDIO_AC3,
                                        Collections.singletonList(amlAc3),
                                        false,
                                        false)
                                .size()
                        == 1,
                "legacy MIME filter preserves ac3 when ffmpeg unavailable");
        check(
                DecoderRenderersFactory.filterAudioDecodersForFfmpegFallback(
                                        MimeTypes.AUDIO_AC3,
                                        Collections.singletonList(amlAc3),
                                        true,
                                        true)
                                .size()
                        == 1,
                "legacy MIME filter preserves ac3 when tunneling");

        // 8. In-app Media3 PCM DSP (TvAudioEffectProcessor) replaces vendor android.media.audiofx
        check(
                !PlaybackEffects.shouldUsePlatformAudioFx(true, false)
                        && !PlaybackEffects.shouldUsePlatformAudioFx(false, true)
                        && PlaybackEffects.shouldUsePlatformAudioFx(false, false),
                "Media3 & MPV avoid platform android.media.audiofx; SystemPlayer keeps fallback");

        verifyInAppAudioEffectProcessor();
        verifyLegacyDecoderPolicy();
        verifyExternalAudioRoutes();
        verifyHardwareReportReuse();
        verifyExoPassthroughCapabilityMerge();

        System.out.println("DecoderAudioFallbackChecks OK (" + checks + " checks)");
    }

    private static double measurePcm16Rms(
            int preset, int boostDb, int channels, double freqHz, double amplitude) {
        TvAudioEffectProcessor dsp = new TvAudioEffectProcessor(preset, boostDb);
        AudioProcessor.AudioFormat fmt =
                new AudioProcessor.AudioFormat(48000, channels, C.ENCODING_PCM_16BIT);
        try {
            AudioProcessor.AudioFormat outFmt = dsp.configure(fmt);
            check(
                    outFmt.sampleRate == 48000
                            && outFmt.channelCount == channels
                            && outFmt.encoding == C.ENCODING_PCM_16BIT,
                    "TvAudioEffectProcessor accepts " + channels + "ch PCM_16BIT");
            dsp.flush();
            int frames = 2048;
            ByteBuffer in =
                    ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.nativeOrder());
            for (int f = 0; f < frames; f++) {
                short s =
                        (short)
                                Math.round(
                                        Math.sin(2.0 * Math.PI * freqHz * f / 48000.0)
                                                * amplitude
                                                * 32767.0);
                for (int c = 0; c < channels; c++) in.putShort(s);
            }
            in.flip();
            dsp.queueInput(in);
            check(!in.hasRemaining(), "TvAudioEffectProcessor consumes full PCM_16BIT input");
            ByteBuffer out = dsp.getOutput().order(ByteOrder.nativeOrder());
            check(
                    out.remaining() == frames * channels * 2,
                    "TvAudioEffectProcessor outputs exact frame count for preset=" + preset);
            double sumSq = 0.0;
            int samples = 0;
            // Skip initial 256-frame transient so steady-state biquad response is measured.
            for (int f = 0; f < frames; f++) {
                for (int c = 0; c < channels; c++) {
                    short v = out.getShort();
                    if (f >= 256) {
                        double norm = v / 32768.0;
                        sumSq += norm * norm;
                        samples++;
                    }
                }
            }
            return Math.sqrt(sumSq / Math.max(1, samples));
        } catch (AudioProcessor.UnhandledAudioFormatException e) {
            throw new AssertionError("Unexpected format rejection", e);
        }
    }

    private static void verifyInAppAudioEffectProcessor() {
        double base100 = measurePcm16Rms(TvAudioEffectProcessor.PRESET_ORIGINAL, 0, 2, 100.0, 0.25);
        double cinema100 = measurePcm16Rms(TvAudioEffectProcessor.PRESET_CINEMA, 0, 2, 100.0, 0.25);
        double softBass100 =
                measurePcm16Rms(TvAudioEffectProcessor.PRESET_SOFT_BASS, 0, 2, 100.0, 0.25);
        double base1600 =
                measurePcm16Rms(TvAudioEffectProcessor.PRESET_ORIGINAL, 0, 2, 1600.0, 0.25);
        double vocal1600 = measurePcm16Rms(TvAudioEffectProcessor.PRESET_VOCAL, 0, 2, 1600.0, 0.25);
        double boosted1600 =
                measurePcm16Rms(TvAudioEffectProcessor.PRESET_ORIGINAL, 6, 2, 1600.0, 0.25);
        double ch6Cinema = measurePcm16Rms(TvAudioEffectProcessor.PRESET_CINEMA, 6, 6, 440.0, 0.25);

        check(base100 > 0.15 && cinema100 > base100 * 1.25, "Cinema preset boosts 100Hz low-end");
        check(
                softBass100 > 0.05 && softBass100 < base100 * 0.85,
                "Soft Bass preset attenuates 100Hz low-end");
        check(vocal1600 > base1600 * 1.20, "Vocal preset lifts 1600Hz dialogue band");
        check(
                boosted1600 > base1600 * 1.75 && boosted1600 <= 0.99,
                "6dB loudness boost amplifies cleanly without clipping");
        check(ch6Cinema > 0.25, "6-channel (5.1) Cinema + Loudness produces strong non-zero PCM");

        // Float PCM NaN/Inf sanitization & soft-knee limiting
        try {
            TvAudioEffectProcessor floatDsp =
                    new TvAudioEffectProcessor(TvAudioEffectProcessor.PRESET_CINEMA, 15);
            floatDsp.configure(new AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_FLOAT));
            floatDsp.flush();
            ByteBuffer in = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder());
            in.putFloat(Float.NaN);
            in.putFloat(Float.POSITIVE_INFINITY);
            in.putFloat(2.5f);
            in.putFloat(-2.5f);
            in.putFloat(0.4f);
            in.putFloat(-0.4f);
            in.putFloat(0.2f);
            in.putFloat(-0.2f);
            in.flip();
            floatDsp.queueInput(in);
            ByteBuffer out = floatDsp.getOutput().order(ByteOrder.nativeOrder());
            while (out.remaining() >= 4) {
                float v = out.getFloat();
                check(
                        Float.isFinite(v) && Math.abs(v) <= 1.0f,
                        "Float DSP output stays finite and strictly within [-1, 1]");
            }
        } catch (AudioProcessor.UnhandledAudioFormatException e) {
            throw new AssertionError("Float PCM rejected unexpectedly", e);
        }
    }

    private static void verifyLegacyDecoderPolicy() {
        for (int mode : new int[] {0, 1, 2, 3}) {
            check(
                    !DecoderRenderersFactory.shouldProbeRelaxedVideoCodecs(23, mode),
                    "no relaxed Main10/AVC probes on API 23 in mode " + mode);
            check(
                    DecoderRenderersFactory.shouldProbeRelaxedVideoCodecs(24, mode) == (mode != 2),
                    "API 24+ relaxed probes preserve manual software-only selection " + mode);
        }
        int on = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON;
        check(
                DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(25, 512, false, on)
                        && DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                33, 192, false, on)
                        && DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                33, 256, true, on),
                "legacy or memory constrained TVs may defer common PCM-compatible audio");
        check(
                !DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(26, 193, false, on)
                        && !DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                26, 0, false, on)
                        && !DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                23,
                                128,
                                true,
                                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                        && !DecoderRenderersFactory.shouldDeferFfmpegForCommonAudio(
                                23, 128, true, DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF),
                "do not override explicit software preference or extension OFF");
        MediaCodecInfo vendor = fakeCodec("OMX.amlogic.audio.decoder.aac", MimeTypes.AUDIO_AAC);
        MediaCodecInfo platform = fakeCodec("OMX.google.aac.decoder", MimeTypes.AUDIO_AAC);
        check(
                !DecoderRenderersFactory.hasReliablePlatformAudioCodec(
                                MimeTypes.AUDIO_AAC, Collections.singletonList(vendor))
                        && DecoderRenderersFactory.hasReliablePlatformAudioCodec(
                                MimeTypes.AUDIO_AAC, Arrays.asList(vendor, platform)),
                "vendor AAC stub alone never counts as a usable platform decoder");
        Format aac = formatOf(MimeTypes.AUDIO_AAC, C.CRYPTO_TYPE_NONE, false);
        Format stereo = aac.buildUpon().setChannelCount(2).build();
        Format mono = aac.buildUpon().setChannelCount(1).build();
        check(
                FfmpegAudioRenderer.canDeferForPlatform(stereo, stereo)
                        && FfmpegAudioRenderer.canDeferForPlatform(mono, mono),
                "accepted mono and stereo AAC defer the first native load");
        check(
                !FfmpegAudioRenderer.canDeferForPlatform(stereo, null)
                        && !FfmpegAudioRenderer.canDeferForPlatform(stereo, mono),
                "missing or different platform support keeps FFmpeg available");
        for (Format f :
                new Format[] {
                    aac,
                    aac.buildUpon().setChannelCount(Format.NO_VALUE).build(),
                    stereo.buildUpon().setDrmInitData(new DrmInitData("cenc")).build(),
                    stereo.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AC3).build(),
                    stereo.buildUpon().setSampleMimeType(MimeTypes.AUDIO_E_AC3).build(),
                    stereo.buildUpon().setSampleMimeType(MimeTypes.AUDIO_DTS).build(),
                    stereo.buildUpon().setSampleMimeType(MimeTypes.AUDIO_TRUEHD).build()
                }) {
            check(
                    !FfmpegAudioRenderer.canDeferForPlatform(f, f),
                    "no lazy path for DRM, unknown channel count or surround " + f.sampleMimeType);
        }
        check(!FfmpegLibrary.isLoaded(), "querying library load state must not trigger JNI");
    }

    private static TvHardwareCapability.OutputDeviceSnapshot output(int type, int... encodings) {
        return new TvHardwareCapability.OutputDeviceSnapshot(type, encodings);
    }

    private static void verifyHardwareReportReuse() {
        TvHardwareCapability.Report base =
                TvHardwareCapability.evaluate(
                        new TvHardwareCapability.Snapshot(
                                24,
                                1536L << 20,
                                256,
                                256L << 20,
                                true,
                                1,
                                2,
                                0,
                                false,
                                1,
                                false,
                                false,
                                "",
                                false,
                                false));
        TvHardwareCapability.resetForTest();
        TvHardwareCapability.Report first = TvHardwareCapability.probe(null);
        for (int i = 0; i < 300; i++) {
            check(TvHardwareCapability.probe(null) == first, "stable hardware keeps its report");
        }
        TvHardwareCapability.setTestReportOverride(base);
        check(TvHardwareCapability.probe(null) == base, "override takes precedence");
        TvHardwareCapability.resetForTest();
        check(TvHardwareCapability.probe(null) != first, "reset invalidates the static report");
        check(base.withHdmiFormats("") == base, "no receiver keeps the static report");
        TvHardwareCapability.Report plugged = base.withHdmiFormats("AC3");
        check(plugged != base && plugged.hdmiPassthrough.supported, "HDMI connected");
        check(plugged.withHdmiFormats("AC3") == plugged, "same receiver");
        TvHardwareCapability.Report changed = plugged.withHdmiFormats("E-AC3");
        check("E-AC3".equals(changed.snapshot.hdmiFormatsSummary), "changed HDMI formats");
        TvHardwareCapability.Report unplugged = changed.withHdmiFormats("");
        check(
                !unplugged.hdmiPassthrough.supported && !base.hdmiPassthrough.supported,
                "disconnect and static report stay independent");
        check(
                !base.snapshot.hasHdmiPassthrough && plugged.snapshot.hasHdmiPassthrough,
                "older observations remain immutable");
        check(
                base.seekPreview.supported == plugged.seekPreview.supported
                        && base.episodeCards.supported == unplugged.episodeCards.supported
                        && changed.snapshot.cpuCores == 1
                        && changed.snapshot.amLowRam,
                "audio changes preserve hardware constraints");
    }

    private static void verifyExternalAudioRoutes() {
        check(
                TvHardwareCapability.allowPassthrough(true, 0, 0)
                        && !TvHardwareCapability.allowPassthrough(false, 0, 0)
                        && !TvHardwareCapability.allowPassthrough(true, 1, 0)
                        && !TvHardwareCapability.allowPassthrough(true, 0, 4),
                "passthrough enhancement is opt-in and respects audio processing");
        TvHardwareCapability.OutputDeviceSnapshot speaker =
                output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, 32, 2, 18, 5, 6);
        TvHardwareCapability.OutputDeviceSnapshot hdmi =
                output(AudioDeviceInfo.TYPE_HDMI_EARC, 2, 5, 6, 7, 29, 14, 32);
        String arc = TvHardwareCapability.parseOemExternalAudioRoute("HDMI eARC", "earc_on");
        check(
                "HDMI eARC".equals(arc)
                        && TvHardwareCapability.parseOemExternalAudioRoute("TV Speaker", "earc_on")
                                .isEmpty()
                        && TvHardwareCapability.parseOemExternalAudioRoute("HDMI eARC", "earc_off")
                                .isEmpty(),
                "stale OEM eARC flags cannot override an internal output or disconnection");
        TvHardwareCapability.PassthroughProbe vidaa =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(speaker), null, null, null, arc);
        check(
                "HDMI eARC · AC3/E-AC3".equals(vidaa.summary)
                        && "ac3,eac3".equals(vidaa.mpvSpdifFormats)
                        && vidaa.verifiedAudioApiEncodings.length == 3,
                "verified VIDAA eARC speaker HAL excludes PCM and vendor-only encodings");
        check(
                TvHardwareCapability.evaluatePassthrough(
                                Collections.singletonList(speaker),
                                new int[] {5, 6},
                                null,
                                new int[] {5},
                                "")
                        == TvHardwareCapability.PassthroughProbe.NONE,
                "built-in speakers, direct profiles and settings alone do not prove an external output");
        check(
                TvHardwareCapability.evaluatePassthrough(
                                Collections.singletonList(
                                        output(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, 2)),
                                null,
                                null,
                                null,
                                arc)
                        == TvHardwareCapability.PassthroughProbe.NONE,
                "OEM hints alone must never invent AC3 support on PCM-only speakers");
        TvHardwareCapability.PassthroughProbe full =
                TvHardwareCapability.evaluatePassthrough(
                        Arrays.asList(hdmi, speaker), null, null, null, "");
        check(
                "ac3,eac3,dts,dts-hd,truehd".equals(full.mpvSpdifFormats)
                        && full.verifiedAudioApiEncodings.length == 5,
                "only eARC device encodings count when speaker and eARC are both present");
        TvHardwareCapability.PassthroughProbe optical =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(
                                output(AudioDeviceInfo.TYPE_LINE_DIGITAL, 2, 5, 7)),
                        new int[] {6, 14},
                        null,
                        null,
                        "");
        check(
                "光纤/同轴 · AC3/DTS".equals(optical.summary)
                        && "ac3,dts".equals(optical.mpvSpdifFormats),
                "optical output excludes HDMI-only formats");
        TvHardwareCapability.PassthroughProbe dual =
                TvHardwareCapability.evaluatePassthrough(
                        Arrays.asList(hdmi, output(AudioDeviceInfo.TYPE_LINE_DIGITAL, 2, 5, 6, 7)),
                        new int[] {6, 14},
                        new int[] {6, 14},
                        null,
                        "");
        check(
                "ac3,dts".equals(dual.mpvSpdifFormats),
                "when the active device is ambiguous only common digital encodings survive");
        TvHardwareCapability.PassthroughProbe direct =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(output(AudioDeviceInfo.TYPE_HDMI_ARC, 2, 13)),
                        new int[] {5, 6},
                        null,
                        null,
                        "");
        check(
                "ac3,eac3".equals(direct.mpvSpdifFormats),
                "a direct playback profile can fill a missing external HDMI codec list");
        check(
                TvHardwareCapability.evaluatePassthrough(
                                Collections.singletonList(
                                        output(AudioDeviceInfo.TYPE_LINE_DIGITAL, 13)),
                                null,
                                null,
                                null,
                                "")
                        == TvHardwareCapability.PassthroughProbe.NONE,
                "IEC61937 without a codec list never assumes AC3/DTS support");
        for (int type :
                new int[] {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET
                }) {
            check(
                    TvHardwareCapability.evaluatePassthrough(
                                    Arrays.asList(hdmi, output(type, 2)),
                                    new int[] {6},
                                    new int[] {7},
                                    null,
                                    arc)
                            == TvHardwareCapability.PassthroughProbe.NONE,
                    "headphone route takes priority over stale HDMI capabilities " + type);
        }
        TvHardwareCapability.PassthroughProbe legacy =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.emptyList(), null, new int[] {2, 5, 6, 7}, null, "");
        check("ac3,eac3,dts".equals(legacy.mpvSpdifFormats), "API 23 HDMI plug encodings");
        TvHardwareCapability.PassthroughProbe manual =
                TvHardwareCapability.evaluatePassthrough(
                        Collections.singletonList(hdmi),
                        null,
                        null,
                        TvHardwareCapability.parseEncodedSurroundFormats("6, 2, 18, invalid, 7"),
                        "");
        check(
                "eac3,dts".equals(manual.mpvSpdifFormats)
                        && manual.verifiedAudioApiEncodings.length == 2,
                "manual surround allowlist only narrows verified formats");
    }

    private static void verifyExoPassthroughCapabilityMerge() {
        // 1. When Media3 already reports every OS-verified encoding, return null to keep dynamic
        // AudioCapabilitiesReceiver
        check(
                DecoderRenderersFactory.selectMergedPassthroughEncodings(
                                new int[] {C.ENCODING_AC3, C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC},
                                new int[] {C.ENCODING_AC3, C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC})
                        == null,
                "selectMergedPassthroughEncodings returns null when Media3 already covers all verified encodings");

        // 2. When Media3 misses Hisense VIDAA speaker-routed AC3/E-AC3/E-AC3_JOC (e.g. API <29 or
        // non-TV UiMode),
        //    return PCM_16BIT + verified encodings so ExoPlayer opens direct passthrough tracks
        // cleanly
        int[] mergedVidaa =
                DecoderRenderersFactory.selectMergedPassthroughEncodings(
                        new int[] {32, C.ENCODING_AC3, C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC},
                        new int[0]);
        check(
                mergedVidaa != null
                        && mergedVidaa.length == 4
                        && mergedVidaa[0] == C.ENCODING_PCM_16BIT
                        && mergedVidaa[1] == C.ENCODING_AC3
                        && mergedVidaa[2] == C.ENCODING_E_AC3
                        && mergedVidaa[3] == C.ENCODING_E_AC3_JOC,
                "selectMergedPassthroughEncodings merges PCM_16BIT + AC3/E-AC3/E-AC3_JOC and filters vendor-only encoding 32");

        // 3. Normalizes Android API 34 ENCODING_DTS_HD_MA (29) to Media3 C.ENCODING_DTS_HD (8)
        int[] mergedDtsMa =
                DecoderRenderersFactory.selectMergedPassthroughEncodings(
                        new int[] {AudioFormat.ENCODING_DTS_HD_MA}, new int[] {C.ENCODING_AC3});
        check(
                mergedDtsMa != null
                        && mergedDtsMa.length == 3
                        && mergedDtsMa[0] == C.ENCODING_PCM_16BIT
                        && mergedDtsMa[1] == C.ENCODING_AC3
                        && mergedDtsMa[2] == C.ENCODING_DTS_HD,
                "selectMergedPassthroughEncodings normalizes DTS-HD MA (29) to C.ENCODING_DTS_HD while keeping existing AC3");

        // 4. Empty OS-verified list never overrides Media3 AudioCapabilities
        check(
                DecoderRenderersFactory.selectMergedPassthroughEncodings(new int[0], new int[0])
                        == null,
                "selectMergedPassthroughEncodings never overrides when no OS-verified encodings exist");
    }
}
