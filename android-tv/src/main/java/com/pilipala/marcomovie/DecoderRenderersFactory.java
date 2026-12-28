package com.pilipala.marcomovie;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.av1.Libgav1VideoRenderer;
import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.audio.AudioCapabilities;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Keep audio extensions available even when hardware-only video is requested. */
final class DecoderRenderersFactory extends DefaultRenderersFactory {
    private static final Pattern DV_CODEC_PROFILE_PATTERN =
            Pattern.compile("(?:dvhe|dvh1|dvav|dva1|dav1)\\.0?(\\d+)", Pattern.CASE_INSENSITIVE);

    private final Context appContext;
    private final int mode;
    private final boolean displaySupportsDolbyVision;
    private final TvAudioEffectProcessor audioEffectProcessor;
    private final boolean dv5GlToneMap;

    DecoderRenderersFactory(Context context, int decoderMode) {
        this(context, decoderMode, null, false);
    }

    DecoderRenderersFactory(
            Context context, int decoderMode, TvAudioEffectProcessor audioEffectProcessor) {
        this(context, decoderMode, audioEffectProcessor, false);
    }

    DecoderRenderersFactory(
            Context context,
            int decoderMode,
            TvAudioEffectProcessor audioEffectProcessor,
            boolean dv5GlToneMap) {
        super(context);
        DecoderSupport.configure();
        appContext = context.getApplicationContext();
        mode = decoderMode;
        this.audioEffectProcessor = audioEffectProcessor;
        this.dv5GlToneMap = dv5GlToneMap;
        displaySupportsDolbyVision = hasDisplayDolbyVisionSupport(appContext);
        setEnableDecoderFallback(true);
        if (shouldForceAsyncMediaCodecQueueing(Build.VERSION.SDK_INT)) {
            // Media3 1.10 restricts default asynchronous MediaCodec queueing to API 31+ because
            // Android 8-10 vendor OMX HALs (notably MediaTek/Realtek TVs) can abort natively under
            // async callback + queueing-thread concurrency during codec startup.
            forceEnableMediaCodecAsynchronousQueueing();
        }
        setExtensionRendererMode(
                (mode == 2
                                || mode == 3
                                || context.getSharedPreferences(Prefs.FILE, 0)
                                        .getBoolean(Prefs.SOFTWARE_AUDIO, false))
                        ? EXTENSION_RENDERER_MODE_PREFER
                        : EXTENSION_RENDERER_MODE_ON);
    }

    static boolean shouldForceAsyncMediaCodecQueueing(int sdkInt) {
        return sdkInt >= 31;
    }

    /**
     * Skips relaxed {@code setCodecs(null)} hardware OMX probes on Android 6.0 (API 23), where
     * legacy Amlogic/Rockchip vendor OMX HALs can natively abort when fed unsupported Main10/high-
     * tier profiles omitted from {@code media_codecs.xml}.
     */
    static boolean shouldProbeRelaxedVideoCodecs(int sdkInt, int decoderMode) {
        return decoderMode != 2 && sdkInt >= 24;
    }

    /**
     * Defers eager {@code libffmpegJNI.so} {@code dlopen} for stereo AOSP-native audio (AAC/MP3/
     * Opus/Vorbis/FLAC) on pre-API-26 or <=192MB devices under {@code EXTENSION_RENDERER_MODE_ON},
     * while preserving automatic FFmpeg decoding for Dolby/DTS/TrueHD/multichannel tracks.
     */
    static boolean shouldDeferFfmpegForCommonAudio(
            int sdkInt, int memoryClassMb, boolean lowRam, int extensionRendererMode) {
        if (extensionRendererMode != EXTENSION_RENDERER_MODE_ON) return false;
        return sdkInt <= 25 || lowRam || (memoryClassMb > 0 && memoryClassMb <= 192);
    }

    static boolean hasReliablePlatformAudioCodec(String mime, List<MediaCodecInfo> raw) {
        if (mime == null || !mime.startsWith("audio/") || raw == null || raw.isEmpty()) {
            return false;
        }
        for (MediaCodecInfo codec : raw) {
            if (codec != null && !isSilentOrUnreliableVendorAudioCodec(codec.name, mime)) {
                return true;
            }
        }
        return false;
    }

    static boolean isSoftwareCodec(MediaCodecInfo info) {
        if (info == null) return false;
        if (info.softwareOnly) return true;
        String lower = info.name == null ? "" : info.name.toLowerCase(Locale.ROOT);
        return lower.startsWith("omx.google.")
                || lower.startsWith("c2.android.")
                || lower.contains("ffmpeg")
                || lower.contains("libvpx")
                || lower.contains("dav1d");
    }

    /**
     * Cinema/surround audio codecs (Dolby AC-3/E-AC-3/Atmos, DTS/DTS-HD/DTS:X, TrueHD) that AOSP
     * does not decode natively and that many TV vendor OMX codecs (e.g. {@code
     * OMX.amlogic.audio.decoder.ac3/eac3} on Xiaomi/Amlogic TVs) silently output as all-zero PCM
     * when driven through standard Media3 AudioTrack PCM playback.
     */
    static boolean isCinemaAudioMime(String mime) {
        if (mime == null || mime.isEmpty()) return false;
        return MimeTypes.AUDIO_AC3.equals(mime)
                || MimeTypes.AUDIO_E_AC3.equals(mime)
                || MimeTypes.AUDIO_E_AC3_JOC.equals(mime)
                || MimeTypes.AUDIO_DTS.equals(mime)
                || MimeTypes.AUDIO_DTS_HD.equals(mime)
                || MimeTypes.AUDIO_DTS_EXPRESS.equals(mime)
                || MimeTypes.AUDIO_DTS_X.equals(mime)
                || MimeTypes.AUDIO_TRUEHD.equals(mime);
    }

    static boolean isSilentOrUnreliableVendorAudioCodec(String codecName, String mime) {
        if (codecName == null || codecName.isEmpty()) return false;
        String lower = codecName.toLowerCase(Locale.ROOT);
        if (lower.startsWith("omx.amlogic.audio.")
                || lower.startsWith("c2.amlogic.audio.")
                || lower.startsWith("omx.rk.audio.")
                || lower.startsWith("c2.rk.audio.")
                || lower.startsWith("omx.realtek.audio.")
                || lower.startsWith("c2.realtek.audio.")
                || lower.startsWith("omx.hisi.audio.")
                || lower.startsWith("c2.hisi.audio.")
                || lower.startsWith("omx.allwinner.audio.")
                || lower.startsWith("c2.allwinner.audio.")
                || lower.startsWith("omx.mtk.audio.")
                || lower.startsWith("c2.mtk.audio.")
                || lower.startsWith("omx.ms.audio.")
                || lower.startsWith("omx.mstar.audio.")
                || lower.startsWith("c2.mstar.audio.")
                || lower.startsWith("omx.sprd.audio.")
                || lower.startsWith("c2.unisoc.audio.")
                || lower.startsWith("omx.novatek.audio.")
                || lower.startsWith("c2.novatek.audio.")
                || lower.startsWith("omx.qcom.audio.")
                || lower.startsWith("omx.sec.audio.")
                || lower.startsWith("omx.exynos.audio.")
                || lower.startsWith("omx.broadcom.audio.")
                || lower.startsWith("omx.brcm.audio.")
                || lower.startsWith("omx.marvell.audio.")
                || lower.startsWith("omx.intel.audio.")) {
            return true;
        }
        if (isCinemaAudioMime(mime)
                && !lower.startsWith("omx.google.")
                && !lower.startsWith("c2.android.")) {
            return true;
        }
        return false;
    }

    /**
     * Routes clear MKV/VOD cinema surround tracks (AC-3, E-AC-3, Atmos, DTS, DTS-HD, DTS:X,
     * TrueHD) away from {@code MediaCodecAudioRenderer}'s unsolicited HDMI bitstream passthrough
     * onto bundled {@code FfmpegAudioRenderer} PCM decoding whenever HDMI passthrough was not
     * explicitly enabled (or in-app EQ/loudness DSP is active), matching IJK compat reliability
     * while preserving 100% hardware video decoding and DRM-protected tracks.
     */
    static boolean shouldRouteClearCinemaAudioToFfmpeg(
            Format format,
            boolean ffmpegExtensionEnabled,
            boolean passthroughRequested,
            boolean inAppAudioEffectActive,
            boolean ffmpegAvailable,
            boolean ffmpegSupportsMime,
            boolean sinkSupportsPcm) {
        if (!ffmpegExtensionEnabled
                || format == null
                || format.cryptoType != C.CRYPTO_TYPE_NONE
                || format.drmInitData != null) {
            return false;
        }
        if (!isCinemaAudioMime(format.sampleMimeType)) {
            return false;
        }
        if (passthroughRequested && !inAppAudioEffectActive) {
            return false;
        }
        return ffmpegAvailable && ffmpegSupportsMime && sinkSupportsPcm;
    }

    /**
     * Routes clear non-passthrough audio on Android 8–9 TVs (API 26–28) with {@code >192 MB}
     * memory class to in-process {@code FfmpegAudioRenderer} even in standard Media3 mode, matching
     * IJK compat stability and avoiding Android 9 platform OMX {@code MediaCodecAudioRenderer.flush}
     * native crashes during fast-forward/rewind. Low-RAM and {@code <=192 MB} TVs continue to defer
     * eager FFmpeg loading for stereo AOSP audio to protect startup memory headroom.
     */
    static boolean shouldPreferFfmpegAudioForLegacySeekSafety(
            int sdkInt,
            int memoryClassMb,
            boolean lowRam,
            int extensionRendererMode,
            Format format,
            boolean passthroughRequested,
            boolean inAppAudioEffectActive) {
        if (sdkInt < 26 || sdkInt > 28) return false;
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) return false;
        if (shouldDeferFfmpegForCommonAudio(sdkInt, memoryClassMb, lowRam, extensionRendererMode)) {
            return false;
        }
        if (format == null
                || format.cryptoType != C.CRYPTO_TYPE_NONE
                || format.drmInitData != null) {
            return false;
        }
        if (passthroughRequested && !inAppAudioEffectActive) {
            return false;
        }
        return format.sampleMimeType != null && format.sampleMimeType.startsWith("audio/");
    }

    /**
     * Returns whether missing {@code MediaFormat} color keys may safely be defaulted to SDR
     * BT.709/BT.601 on HEVC video. Must return {@code false} when container {@code ColorInfo} is
     * absent/unspecified or 10-bit, because MKV/TS/HLS HDR10/HLG streams commonly carry color
     * signaling solely in HEVC SPS VUI — injecting SDR BT.709 overrides VUI and washes out HDR.
     */
    static boolean shouldInjectDefaultHevcSdrColorMetadata(boolean dv5GlRawHevc, Format resolved) {
        if (dv5GlRawHevc || resolved == null) return false;
        if (!MimeTypes.VIDEO_H265.equals(resolved.sampleMimeType)) return false;
        ColorInfo ci = resolved.colorInfo;
        if (ci == null || ColorInfo.isTransferHdr(ci)) return false;
        if (ci.lumaBitdepth >= 10) return false;
        return ci.colorTransfer == C.COLOR_TRANSFER_SDR;
    }

    /**
     * Optional package-private AudioProcessor hook for real-sink PCM verification on test devices.
     * Always {@code null} during normal production playback.
     */
    static volatile AudioProcessor diagnosticAudioProcessor;

    /**
     * Returns whether bundled {@code FfmpegAudioRenderer} can actually handle {@code format}
     * instead of returning {@code FORMAT_UNSUPPORTED_DRM} or {@code FORMAT_UNSUPPORTED_SUBTYPE}.
     *
     * <p>Encrypted tracks ({@code format.cryptoType != C.CRYPTO_TYPE_NONE} or non-null {@code
     * drmInitData}) ALWAYS return {@code false}, even when {@code requiresSecureDecoder} is {@code
     * false} (e.g. Widevine L3 / ClearKey), so platform decoders remain intact for DRM playback.
     */
    static boolean canFfmpegHandleAudioFormat(
            Format format,
            String queriedMime,
            boolean requiresSecureDecoder,
            boolean tunneling,
            boolean ffmpegAvailable,
            boolean ffmpegSupportsMime,
            boolean sinkSupportsPcm) {
        if (format == null
                || requiresSecureDecoder
                || tunneling
                || !ffmpegAvailable
                || !ffmpegSupportsMime
                || !sinkSupportsPcm) {
            return false;
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null) {
            return false;
        }
        String effectiveMime =
                (queriedMime != null && !queriedMime.isEmpty())
                        ? queriedMime
                        : format.sampleMimeType;
        return effectiveMime != null && effectiveMime.startsWith("audio/");
    }

    /**
     * Format-aware audio decoder filter: drops silent/unreliable vendor OMX audio decoders ONLY
     * when {@link #canFfmpegHandleAudioFormat} confirms the bundled FFmpeg renderer can decode
     * this exact clear track to a supported PCM sink format.
     */
    static List<MediaCodecInfo> filterAudioDecodersForFormat(
            Format format,
            String queriedMime,
            List<MediaCodecInfo> raw,
            boolean requiresSecureDecoder,
            boolean tunneling,
            boolean ffmpegAvailable,
            boolean ffmpegSupportsMime,
            boolean sinkSupportsPcm) {
        if (!canFfmpegHandleAudioFormat(
                format,
                queriedMime,
                requiresSecureDecoder,
                tunneling,
                ffmpegAvailable,
                ffmpegSupportsMime,
                sinkSupportsPcm)) {
            return raw;
        }
        String effectiveMime =
                (queriedMime != null && !queriedMime.isEmpty())
                        ? queriedMime
                        : format.sampleMimeType;
        return filterAudioDecodersForFfmpegFallback(effectiveMime, raw, tunneling, true);
    }

    /**
     * Filters out vendor OMX/Codec2 audio decoders known to emit silent all-zero PCM on Android TV
     * devices whenever the bundled FFmpeg audio extension can decode {@code mime} cleanly to PCM.
     */
    static List<MediaCodecInfo> filterAudioDecodersForFfmpegFallback(
            String mime, List<MediaCodecInfo> raw, boolean tunneling, boolean ffmpegSupportsMime) {
        if (tunneling
                || !ffmpegSupportsMime
                || mime == null
                || !mime.startsWith("audio/")
                || raw == null
                || raw.isEmpty()) {
            return raw;
        }
        List<MediaCodecInfo> filtered = new ArrayList<>(raw.size());
        for (MediaCodecInfo codec : raw) {
            if (codec != null && !isSilentOrUnreliableVendorAudioCodec(codec.name, mime)) {
                filtered.add(codec);
            }
        }
        return filtered;
    }

    private static final int[] MEDIA3_SURROUND_ENCODINGS = {
        C.ENCODING_AC3,
        C.ENCODING_E_AC3,
        C.ENCODING_E_AC3_JOC,
        C.ENCODING_DTS,
        C.ENCODING_DTS_HD,
        C.ENCODING_DTS_UHD_P2,
        C.ENCODING_DOLBY_TRUEHD
    };

    private static int normalizeMedia3SurroundEncoding(int rawEncoding) {
        if (rawEncoding == TvHardwareCapability.ENCODING_DTS_HD_MA_VAL) {
            return C.ENCODING_DTS_HD;
        }
        for (int supported : MEDIA3_SURROUND_ENCODINGS) {
            if (rawEncoding == supported) return supported;
        }
        return 0;
    }

    /**
     * Pure-JVM helper returning a merged {@link AudioCapabilities} encoding array (always including
     * {@link C#ENCODING_PCM_16BIT}) ONLY when {@code verifiedOsEncodings} contains at least one
     * surround bitstream encoding that Media3's own {@link AudioCapabilities} missed (for example
     * on Hisense VIDAA / Android 6–9 / non-TV UiMode ROMs where {@code ACTION_HDMI_AUDIO_PLUG} is
     * absent and bitstream encodings are exposed on {@code TYPE_BUILTIN_SPEAKER} or {@code
     * TYPE_LINE_DIGITAL}). Returns {@code null} when Media3 already covers all verified encodings so
     * {@link DefaultAudioSink} preserves its native dynamic {@code AudioCapabilitiesReceiver}.
     */
    static int[] selectMergedPassthroughEncodings(
            int[] verifiedOsEncodings, int[] media3SupportedEncodings) {
        if (verifiedOsEncodings == null || verifiedOsEncodings.length == 0) return null;
        Set<Integer> media3Set = new LinkedHashSet<>();
        if (media3SupportedEncodings != null) {
            for (int enc : media3SupportedEncodings) {
                int norm = normalizeMedia3SurroundEncoding(enc);
                if (norm != 0) media3Set.add(norm);
            }
        }
        Set<Integer> merged = new LinkedHashSet<>();
        merged.add(C.ENCODING_PCM_16BIT);
        merged.addAll(media3Set);
        boolean missingAny = false;
        for (int raw : verifiedOsEncodings) {
            int norm = normalizeMedia3SurroundEncoding(raw);
            if (norm != 0 && !media3Set.contains(norm)) {
                missingAny = true;
                merged.add(norm);
            }
        }
        if (!missingAny) return null;
        int[] out = new int[merged.size()];
        int idx = 0;
        for (Integer v : merged) out[idx++] = v;
        return out;
    }

    private DefaultAudioSink.Builder buildPassthroughAwareAudioSinkBuilder(
            Context context, boolean allowPassthrough) {
        if (!allowPassthrough || context == null || Build.VERSION.SDK_INT < 23) {
            return new DefaultAudioSink.Builder(context);
        }
        try {
            TvHardwareCapability.PassthroughProbe probe =
                    TvHardwareCapability.probePassthrough(appContext, true);
            if (probe.verifiedAudioApiEncodings.length == 0) {
                return new DefaultAudioSink.Builder(context);
            }
            AudioCapabilities nativeCaps = AudioCapabilities.getCapabilities(context);
            List<Integer> nativeSurround = new ArrayList<>(MEDIA3_SURROUND_ENCODINGS.length);
            for (int enc : MEDIA3_SURROUND_ENCODINGS) {
                if (nativeCaps.supportsEncoding(enc)) {
                    nativeSurround.add(enc);
                }
            }
            int[] nativeArr = new int[nativeSurround.size()];
            for (int i = 0; i < nativeSurround.size(); i++) nativeArr[i] = nativeSurround.get(i);
            int[] merged =
                    selectMergedPassthroughEncodings(probe.verifiedAudioApiEncodings, nativeArr);
            if (merged == null) {
                return new DefaultAudioSink.Builder(context);
            }
            int maxChannels = Math.max(nativeCaps.getMaxChannelCount(), 8);
            return new DefaultAudioSink.Builder()
                    .setAudioCapabilities(new AudioCapabilities(merged, maxChannels));
        } catch (Throwable ignored) {
            return new DefaultAudioSink.Builder(context);
        }
    }

    @Override
    protected AudioSink buildAudioSink(
            Context context, boolean enableFloatOutput, boolean enableAudioTrackPlaybackParams) {
        boolean passthroughPref = false;
        try {
            android.content.SharedPreferences sp = context.getSharedPreferences(Prefs.FILE, 0);
            passthroughPref =
                    TvHardwareCapability.isEffectiveEnabled(
                            appContext, sp, Prefs.TV_MPV_PASSTHROUGH, false);
        } catch (Throwable ignored) {
        }
        boolean effectActive =
                audioEffectProcessor != null
                        && (audioEffectProcessor.getAudioEffect()
                                        != TvAudioEffectProcessor.PRESET_ORIGINAL
                                || audioEffectProcessor.getLoudnessBoostDb() > 0);
        TvMultichannelDownmixProcessor downmix =
                new TvMultichannelDownmixProcessor(!passthroughPref || effectActive);
        List<AudioProcessor> chain = new ArrayList<>(3);
        chain.add(downmix);
        if (audioEffectProcessor != null) {
            chain.add(audioEffectProcessor);
        }
        AudioProcessor diag = diagnosticAudioProcessor;
        if (diag != null) {
            chain.add(diag);
        }
        return buildPassthroughAwareAudioSinkBuilder(context, passthroughPref && !effectActive)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(chain.toArray(new AudioProcessor[0]))
                .build();
    }

    @Override
    protected void buildAudioRenderers(
            Context context,
            int extensionRendererMode,
            MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback,
            AudioSink audioSink,
            Handler eventHandler,
            AudioRendererEventListener eventListener,
            ArrayList<Renderer> out) {
        super.buildAudioRenderers(
                context,
                extensionRendererMode,
                mediaCodecSelector,
                enableDecoderFallback,
                audioSink,
                eventHandler,
                eventListener,
                out);
        final boolean ffmpegExtensionEnabled = extensionRendererMode != EXTENSION_RENDERER_MODE_OFF;
        boolean passthroughPref = false;
        try {
            android.content.SharedPreferences sp = context.getSharedPreferences(Prefs.FILE, 0);
            passthroughPref =
                    TvHardwareCapability.isEffectiveEnabled(
                            appContext, sp, Prefs.TV_MPV_PASSTHROUGH, false);
        } catch (Throwable ignored) {
        }
        final boolean passthroughRequested = passthroughPref;
        final int memClassMb = MoviePlayer.effectiveMemoryClassMb(context);
        boolean lowRamInit = false;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                lowRamInit = Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice();
            }
        } catch (Throwable ignored) {
        }
        final boolean lowRamDevice = lowRamInit;
        MediaCodecAudioRenderer drmAwareAudioRenderer =
                new MediaCodecAudioRenderer(
                        context,
                        getCodecAdapterFactory(),
                        mediaCodecSelector,
                        enableDecoderFallback,
                        eventHandler,
                        eventListener,
                        audioSink) {
                    private boolean audioSinkSupportsPcmFor(Format format) {
                        if (format == null) return false;
                        int ch = format.channelCount > 0 ? format.channelCount : 2;
                        int sr = format.sampleRate > 0 ? format.sampleRate : 48000;
                        return audioSink.supportsFormat(
                                        Util.getPcmFormat(C.ENCODING_PCM_16BIT, ch, sr))
                                || audioSink.supportsFormat(
                                        Util.getPcmFormat(C.ENCODING_PCM_FLOAT, ch, sr));
                    }

                    private MediaCodecSelector wrapForFormat(
                            final MediaCodecSelector delegate, final Format format) {
                        return (mime, secure, tunneling) -> {
                            List<MediaCodecInfo> raw =
                                    delegate.getDecoderInfos(mime, secure, tunneling);
                            if (!ffmpegExtensionEnabled
                                    || secure
                                    || tunneling
                                    || format == null
                                    || format.drmInitData != null
                                    || format.cryptoType != C.CRYPTO_TYPE_NONE
                                    || raw.isEmpty()) return raw;
                            boolean hasVendorFallback = false;
                            for (MediaCodecInfo codec : raw) {
                                if (isSilentOrUnreliableVendorAudioCodec(codec.name, mime)) {
                                    hasVendorFallback = true;
                                    break;
                                }
                            }
                            if (!hasVendorFallback) return raw;
                            if (hasReliablePlatformAudioCodec(mime, raw)) {
                                // A clean AOSP audio codec (e.g. OMX.google.aac.decoder) already
                                // exists alongside the unreliable vendor entry: strip the vendor
                                // codec directly without triggering dlopen("libffmpegJNI.so").
                                return filterAudioDecodersForFfmpegFallback(
                                        mime, raw, tunneling, true);
                            }
                            boolean sinkSupportsPcm = audioSinkSupportsPcmFor(format);
                            boolean ffmpegAvail = sinkSupportsPcm && FfmpegLibrary.isAvailable();
                            String checkMime =
                                    (format.sampleMimeType != null
                                                    && !format.sampleMimeType.isEmpty())
                                            ? format.sampleMimeType
                                            : mime;
                            boolean ffmpegSupports =
                                    ffmpegAvail
                                            && FfmpegLibrary.supportsFormat(checkMime)
                                            && (checkMime.equals(mime)
                                                    || FfmpegLibrary.supportsFormat(mime));
                            return filterAudioDecodersForFormat(
                                    format,
                                    mime,
                                    raw,
                                    secure,
                                    tunneling,
                                    ffmpegAvail,
                                    ffmpegSupports,
                                    sinkSupportsPcm);
                        };
                    }

                    @Override
                    protected int supportsFormat(MediaCodecSelector selector, Format format)
                            throws MediaCodecUtil.DecoderQueryException {
                        if (ffmpegExtensionEnabled
                                && format != null
                                && format.cryptoType == C.CRYPTO_TYPE_NONE
                                && format.drmInitData == null
                                && (isCinemaAudioMime(format.sampleMimeType)
                                        || format.channelCount > 2)) {
                            boolean effectActive =
                                    audioEffectProcessor != null
                                            && (audioEffectProcessor.getAudioEffect()
                                                            != TvAudioEffectProcessor
                                                                    .PRESET_ORIGINAL
                                                    || audioEffectProcessor.getLoudnessBoostDb()
                                                            > 0);
                            if (!passthroughRequested || effectActive) {
                                boolean sinkSupportsPcm = audioSinkSupportsPcmFor(format);
                                boolean ffmpegAvail =
                                        sinkSupportsPcm && FfmpegLibrary.isAvailable();
                                boolean ffmpegSupports =
                                        ffmpegAvail
                                                && FfmpegLibrary.supportsFormat(
                                                        format.sampleMimeType);
                                if (isCinemaAudioMime(format.sampleMimeType)) {
                                    if (shouldRouteClearCinemaAudioToFfmpeg(
                                            format,
                                            ffmpegExtensionEnabled,
                                            passthroughRequested,
                                            effectActive,
                                            ffmpegAvail,
                                            ffmpegSupports,
                                            sinkSupportsPcm)) {
                                        return RendererCapabilities.create(
                                                C.FORMAT_UNSUPPORTED_SUBTYPE);
                                    }
                                } else if (ffmpegAvail && ffmpegSupports && sinkSupportsPcm) {
                                    // Route clear multichannel (>2ch) AAC/FLAC/Opus/Vorbis to
                                    // FFmpeg + TvMultichannelDownmixProcessor so vendor stereo-only
                                    // OMX decoders never drop Center dialogue channels.
                                    return RendererCapabilities.create(
                                            C.FORMAT_UNSUPPORTED_SUBTYPE);
                                }
                            }
                        } else if (shouldPreferFfmpegAudioForLegacySeekSafety(
                                Build.VERSION.SDK_INT,
                                memClassMb,
                                lowRamDevice,
                                extensionRendererMode,
                                format,
                                passthroughRequested,
                                audioEffectProcessor != null
                                        && (audioEffectProcessor.getAudioEffect()
                                                        != TvAudioEffectProcessor.PRESET_ORIGINAL
                                                || audioEffectProcessor.getLoudnessBoostDb()
                                                        > 0))) {
                            boolean sinkSupportsPcm = audioSinkSupportsPcmFor(format);
                            if (sinkSupportsPcm
                                    && FfmpegLibrary.isAvailable()
                                    && FfmpegLibrary.supportsFormat(format.sampleMimeType)) {
                                return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
                            }
                        }
                        return super.supportsFormat(wrapForFormat(selector, format), format);
                    }

                    @Override
                    protected List<MediaCodecInfo> getDecoderInfos(
                            MediaCodecSelector selector,
                            Format format,
                            boolean requiresSecureDecoder)
                            throws MediaCodecUtil.DecoderQueryException {
                        return super.getDecoderInfos(
                                wrapForFormat(selector, format), format, requiresSecureDecoder);
                    }
                };
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) instanceof MediaCodecAudioRenderer) {
                out.set(i, drmAwareAudioRenderer);
                break;
            }
        }
        if (shouldDeferFfmpegForCommonAudio(
                Build.VERSION.SDK_INT, memClassMb, lowRamDevice, extensionRendererMode)) {
            for (int i = 0; i < out.size(); i++) {
                Renderer r = out.get(i);
                if (r instanceof androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer) {
                    ((androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer) r)
                            .setDeferStandardAospAudio(true);
                }
            }
        }
    }

    private static boolean isDolbyVisionConfigRecord(byte[] buf) {
        // ISO/MKV dvcC / dvvC record starts with dv_version_major=1, dv_version_minor=0.
        // In contrast, hvcC byte[1] carries general_profile_idc (>=1 for Main/Main10).
        return buf != null && buf.length >= 4 && buf.length <= 64 && buf[0] == 1 && buf[1] == 0;
    }

    static int extractDolbyVisionProfile(Format format) {
        if (format == null) return -1;
        if (format.codecs != null && !format.codecs.isEmpty()) {
            Matcher m = DV_CODEC_PROFILE_PATTERN.matcher(format.codecs);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (format.initializationData != null) {
            for (byte[] buf : format.initializationData) {
                if (isDolbyVisionConfigRecord(buf)) {
                    return (buf[2] & 0xFE) >> 1;
                }
            }
        }
        return MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType) ? 0 : -1;
    }

    static int extractDolbyVisionCompatibilityId(Format format) {
        if (format == null || format.initializationData == null) return -1;
        for (byte[] buf : format.initializationData) {
            if (isDolbyVisionConfigRecord(buf) && buf.length >= 5) {
                return (buf[4] & 0xF0) >> 4;
            }
        }
        return -1;
    }

    static boolean isDolbyVisionProfile5(Format format) {
        return extractDolbyVisionProfile(format) == 5;
    }

    private static Format ensureDolbyVisionMime(Format format) {
        if (format == null || MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) {
            return format;
        }
        return format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).build();
    }

    private static volatile Boolean nativeDvProfile5Supported;

    /**
     * Returns whether this Android device exposes a hardware {@code video/dolby-vision} codec
     * supporting Dolby Vision Profile 5 ({@code dvhe.05}, IPT-PQ-C2). Result is cached per process.
     */
    static boolean hasNativeDolbyVisionProfile5Decoder(Context context) {
        Boolean cached = nativeDvProfile5Supported;
        if (cached != null) return cached.booleanValue();
        boolean supported = false;
        try {
            Context appCtx = context != null ? context.getApplicationContext() : null;
            if (appCtx != null && !hasDisplayDolbyVisionSupport(appCtx)) {
                nativeDvProfile5Supported = Boolean.FALSE;
                return false;
            }
            Format probe =
                    new Format.Builder()
                            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                            .setCodecs("dvhe.05.08")
                            .build();
            for (MediaCodecInfo info :
                    MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)) {
                if (!info.hardwareAccelerated || isSoftwareCodec(info)) continue;
                try {
                    if (appCtx != null && info.isFormatSupported(appCtx, probe)) {
                        supported = true;
                        break;
                    }
                } catch (Throwable ignored) {
                }
                android.media.MediaCodecInfo.CodecProfileLevel[] levels = info.getProfileLevels();
                if (levels == null || levels.length == 0) {
                    continue;
                }
                for (android.media.MediaCodecInfo.CodecProfileLevel pl : levels) {
                    if (pl != null && pl.profile == 0x20) {
                        supported = true;
                        break;
                    }
                }
                if (supported) break;
            }
        } catch (Throwable ignored) {
        }
        nativeDvProfile5Supported = Boolean.valueOf(supported);
        return supported;
    }

    static boolean hasNativeDolbyVisionDecoder() {
        try {
            for (MediaCodecInfo info :
                    MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)) {
                if (info != null && info.hardwareAccelerated && !isSoftwareCodec(info)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean hasNativeDolbyVisionDecoder(Format format) {
        try {
            Format dvFormat = format != null ? ensureDolbyVisionMime(format) : null;
            boolean requireProfile5 = dvFormat != null && isDolbyVisionProfile5(dvFormat);
            for (MediaCodecInfo info :
                    MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)) {
                if (!info.hardwareAccelerated || isSoftwareCodec(info)) continue;
                if (!requireProfile5) return true;
                try {
                    if (info.isFormatSupported(appContext, dvFormat)) return true;
                } catch (Throwable ignored) {
                }
                // Check CodecProfileLevel for DolbyVisionProfileDvheStn (0x20 = Profile 5)
                android.media.MediaCodecInfo.CodecProfileLevel[] levels = info.getProfileLevels();
                if (levels == null || levels.length == 0) {
                    continue;
                }
                for (android.media.MediaCodecInfo.CodecProfileLevel pl : levels) {
                    if (pl != null && pl.profile == 0x20) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean hasDisplayDolbyVisionSupport(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 24) return false;
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            context.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return false;
            android.view.Display display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (display == null) return false;
            android.view.Display.HdrCapabilities caps = display.getHdrCapabilities();
            if (caps == null) return false;
            int[] types = caps.getSupportedHdrTypes();
            if (types == null) return false;
            for (int type : types) {
                if (type == android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean hasDisplayHdrSupport(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 24) return false;
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            context.getSystemService(Context.DISPLAY_SERVICE);
            if (dm == null) return false;
            android.view.Display display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (display == null) return false;
            android.view.Display.HdrCapabilities caps = display.getHdrCapabilities();
            if (caps == null) return false;
            int[] types = caps.getSupportedHdrTypes();
            return types != null && types.length > 0;
        } catch (Throwable ignored) {
        }
        return false;
    }

    static ColorInfo normalizeBaseLayerColorInfo(
            ColorInfo existing, int dvProfile, int compatibilityId) {
        int defaultSpace = C.COLOR_SPACE_BT2020;
        int defaultTransfer = C.COLOR_TRANSFER_ST2084;
        if (dvProfile == 4 || compatibilityId == 2) {
            defaultSpace = C.COLOR_SPACE_BT709;
            defaultTransfer = C.COLOR_TRANSFER_SDR;
        } else if (compatibilityId == 4) {
            defaultSpace = C.COLOR_SPACE_BT2020;
            defaultTransfer = C.COLOR_TRANSFER_HLG;
        }
        if (existing == null) {
            return new ColorInfo.Builder()
                    .setColorSpace(defaultSpace)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setColorTransfer(defaultTransfer)
                    .build();
        }
        boolean missingSpace = existing.colorSpace == Format.NO_VALUE;
        boolean missingTransfer = existing.colorTransfer == Format.NO_VALUE;
        boolean missingRange = existing.colorRange == Format.NO_VALUE;
        if (!missingSpace && !missingTransfer && !missingRange) {
            return existing;
        }
        return existing.buildUpon()
                .setColorSpace(missingSpace ? defaultSpace : existing.colorSpace)
                .setColorRange(missingRange ? C.COLOR_RANGE_LIMITED : existing.colorRange)
                .setColorTransfer(missingTransfer ? defaultTransfer : existing.colorTransfer)
                .build();
    }

    /**
     * Converts a Dolby Vision Profile 5 ({@code dvhe.05}) track into a raw full-range BT.709 HEVC
     * format for zero-copy hardware {@code video/hevc} decoding ONLY when {@link
     * Dv5GlSurfaceBridge} is attached to reshape the raw IPT-PQ-C2 output planes to SDR on GPU.
     */
    static Format toDv5GlHevcFormat(Format format) {
        if (format == null) return null;
        List<byte[]> initData = format.initializationData;
        if (initData != null && !initData.isEmpty()) {
            List<byte[]> filtered = new ArrayList<>(initData.size());
            for (byte[] buf : initData) {
                if (!isDolbyVisionConfigRecord(buf)) {
                    filtered.add(buf);
                }
            }
            if (!filtered.isEmpty()) {
                initData = filtered;
            } else if (initData.size() > 1) {
                initData = Collections.singletonList(initData.get(0));
            }
        }
        ColorInfo fullBt709 =
                new ColorInfo.Builder()
                        .setColorSpace(C.COLOR_SPACE_BT709)
                        .setColorRange(C.COLOR_RANGE_FULL)
                        .setColorTransfer(C.COLOR_TRANSFER_SDR)
                        .build();
        return format.buildUpon()
                .setSampleMimeType(MimeTypes.VIDEO_H265)
                .setCodecs(null)
                .setColorInfo(fullBt709)
                .setInitializationData(initData != null ? initData : Collections.emptyList())
                .build();
    }

    static Format toBaseLayerFormat(Format format) {
        if (format == null) return null;
        // Dolby Vision Profile 5 uses proprietary IPT-PQ-C2 without an HEVC YCbCr base layer.
        // Converting it to video/hevc causes severe green/magenta color corruption on all TVs.
        if (isDolbyVisionProfile5(format)) {
            return ensureDolbyVisionMime(format);
        }
        if (!MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) {
            return format;
        }
        String codecsLower = format.codecs == null ? "" : format.codecs.toLowerCase(Locale.ROOT);
        String altMime =
                codecsLower.startsWith("dav1")
                        ? MimeTypes.VIDEO_AV1
                        : (codecsLower.startsWith("dvav")
                                        || codecsLower.startsWith("dva1")
                                        || codecsLower.startsWith("avc"))
                                ? MimeTypes.VIDEO_H264
                                : MimeTypes.VIDEO_H265;
        List<byte[]> initData = format.initializationData;
        if (initData != null && !initData.isEmpty()) {
            List<byte[]> filtered = new ArrayList<>(initData.size());
            for (byte[] buf : initData) {
                if (!isDolbyVisionConfigRecord(buf)) {
                    filtered.add(buf);
                }
            }
            if (!filtered.isEmpty()) {
                initData = filtered;
            } else if (initData.size() > 1 && MimeTypes.VIDEO_H265.equals(altMime)) {
                initData = Collections.singletonList(initData.get(0));
            }
        }
        int dvProfile = extractDolbyVisionProfile(format);
        int compatId = extractDolbyVisionCompatibilityId(format);
        ColorInfo normalizedColor =
                normalizeBaseLayerColorInfo(format.colorInfo, dvProfile, compatId);
        return format.buildUpon()
                .setSampleMimeType(altMime)
                .setCodecs(null)
                .setColorInfo(normalizedColor)
                .setInitializationData(initData != null ? initData : Collections.emptyList())
                .build();
    }

    private Format fallbackVideoFormat(Format format) {
        if (format == null) return null;
        if (isDolbyVisionProfile5(format)) {
            return ensureDolbyVisionMime(format);
        }
        if (!MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) {
            return format;
        }
        if (hasNativeDolbyVisionDecoder(format)) {
            return format;
        }
        return toBaseLayerFormat(format);
    }

    static List<MediaCodecInfo> prioritizeHardwareDecoders(List<MediaCodecInfo> decoders) {
        if (decoders == null || decoders.size() <= 1) return decoders;
        List<MediaCodecInfo> hw = new ArrayList<>(decoders.size());
        List<MediaCodecInfo> sw = new ArrayList<>();
        for (MediaCodecInfo info : decoders) {
            if (isSoftwareCodec(info)) sw.add(info);
            else hw.add(info);
        }
        if (hw.isEmpty() || sw.isEmpty()) return decoders;
        hw.addAll(sw);
        return hw;
    }

    /**
     * Avoids sending dynamic {@code KEY_OPERATING_RATE} reconfigurations when playback speed
     * changes on Android TV SoCs whose OMX/Codec2 hardware decoders stall or stutter at >60fps
     * operating-rate hints.
     */
    static float resolveTvCodecOperatingRate(
            float targetPlaybackSpeed, float defaultOperatingRate) {
        if (Math.abs(targetPlaybackSpeed - 1.0f) > 0.01f) {
            return -1.0f;
        }
        return defaultOperatingRate;
    }

    private static void appendUnique(List<MediaCodecInfo> target, List<MediaCodecInfo> additions) {
        if (additions == null) return;
        for (MediaCodecInfo info : additions) {
            if (info == null) continue;
            boolean exists = false;
            for (MediaCodecInfo c : target) {
                if (c.name.equals(info.name)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) target.add(info);
        }
    }

    /** A background TV surface can still own the hardware buffers during the foreground handoff. */
    private MediaCodecAdapter.Factory videoAdapterFactory() {
        MediaCodecAdapter.Factory delegate = getCodecAdapterFactory();
        return new MediaCodecAdapter.Factory() {
            private boolean retriedAllocation;

            @Override
            public MediaCodecAdapter createAdapter(MediaCodecAdapter.Configuration config)
                    throws java.io.IOException {
                try {
                    return delegate.createAdapter(config);
                } catch (MediaCodec.CodecException error) {
                    if (retriedAllocation
                            || config.surface == null
                            || !config.surface.isValid()
                            || !retryUhdAllocation(
                                    error.getErrorCode(),
                                    config.codecInfo.hardwareAccelerated,
                                    config.codecInfo.mimeType,
                                    config.format.width,
                                    config.format.height)) {
                        throw error;
                    }
                    retriedAllocation = true;
                    // Media3 creates the adapter on its playback thread. The failed adapter has
                    // already released its codec. Leave time for the previous surface to retire.
                    try {
                        Thread.sleep(650);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw error;
                    }
                    if (!config.surface.isValid()) throw error;
                    return delegate.createAdapter(config);
                }
            }
        };
    }

    static boolean retryUhdAllocation(
            int errorCode, boolean hardware, String mime, int width, int height) {
        return (errorCode == MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE
                        || errorCode == -12)
                && hardware
                && MimeTypes.VIDEO_H265.equals(mime)
                && (width >= 3840 || height >= 2160);
    }

    @Override
    protected void buildVideoRenderers(
            Context context,
            int extensionMode,
            MediaCodecSelector selector,
            boolean fallback,
            Handler handler,
            VideoRendererEventListener listener,
            long joiningMs,
            ArrayList<Renderer> out) {
        int effectiveMode =
                mode == 1
                        ? EXTENSION_RENDERER_MODE_OFF
                        : mode == 2 ? EXTENSION_RENDERER_MODE_PREFER : EXTENSION_RENDERER_MODE_ON;
        super.buildVideoRenderers(
                context, effectiveMode, selector, fallback, handler, listener, joiningMs, out);
        MediaCodecVideoRenderer doviFallbackRenderer =
                new MediaCodecVideoRenderer(
                        context,
                        videoAdapterFactory(),
                        selector,
                        joiningMs,
                        fallback,
                        handler,
                        listener,
                        MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {
                    @Override
                    protected int supportsFormat(
                            MediaCodecSelector mediaCodecSelector, Format format)
                            throws MediaCodecUtil.DecoderQueryException {
                        if (format != null && isDolbyVisionProfile5(format)) {
                            Format dvFormat = ensureDolbyVisionMime(format);
                            boolean canNativeDv5 =
                                    displaySupportsDolbyVision
                                            && hasNativeDolbyVisionDecoder(dvFormat);
                            if (dv5GlToneMap && mode != 2 && !canNativeDv5) {
                                return super.supportsFormat(
                                        mediaCodecSelector, toDv5GlHevcFormat(format));
                            }
                            if (mode == 2 || !canNativeDv5) {
                                return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
                            }
                            return super.supportsFormat(mediaCodecSelector, dvFormat);
                        }
                        if (format != null
                                && MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) {
                            if (mode == 2
                                    || !displaySupportsDolbyVision
                                    || !hasNativeDolbyVisionDecoder(format)) {
                                return super.supportsFormat(
                                        mediaCodecSelector, toBaseLayerFormat(format));
                            }
                            int dvSupport = super.supportsFormat(mediaCodecSelector, format);
                            if ((dvSupport & 7) >= C.FORMAT_HANDLED) {
                                return dvSupport;
                            }
                            int baseSupport =
                                    super.supportsFormat(
                                            mediaCodecSelector, toBaseLayerFormat(format));
                            return (baseSupport & 7) > (dvSupport & 7) ? baseSupport : dvSupport;
                        }
                        return super.supportsFormat(mediaCodecSelector, format);
                    }

                    @Override
                    protected List<MediaCodecInfo> getDecoderInfos(
                            MediaCodecSelector mediaCodecSelector,
                            Format format,
                            boolean requiresSecureDecoder)
                            throws MediaCodecUtil.DecoderQueryException {
                        if (format != null && isDolbyVisionProfile5(format)) {
                            Format dvFormat = ensureDolbyVisionMime(format);
                            boolean canNativeDv5 =
                                    displaySupportsDolbyVision
                                            && hasNativeDolbyVisionDecoder(dvFormat);
                            if (dv5GlToneMap && mode != 2 && !canNativeDv5) {
                                List<MediaCodecInfo> hevcDecoders =
                                        new ArrayList<>(
                                                super.getDecoderInfos(
                                                        mediaCodecSelector,
                                                        toDv5GlHevcFormat(format),
                                                        requiresSecureDecoder));
                                return prioritizeHardwareDecoders(hevcDecoders);
                            }
                            if (mode == 2 || !canNativeDv5) {
                                return Collections.emptyList();
                            }
                            List<MediaCodecInfo> dvOnly = new ArrayList<>();
                            for (MediaCodecInfo info :
                                    super.getDecoderInfos(
                                            mediaCodecSelector, dvFormat, requiresSecureDecoder)) {
                                if (MimeTypes.VIDEO_DOLBY_VISION.equals(info.mimeType)
                                        && !isSoftwareCodec(info)) {
                                    dvOnly.add(info);
                                }
                            }
                            return dvOnly;
                        }
                        if (format != null
                                && MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) {
                            List<MediaCodecInfo> combined = new ArrayList<>();
                            if (mode != 2
                                    && displaySupportsDolbyVision
                                    && hasNativeDolbyVisionDecoder(format)) {
                                try {
                                    for (MediaCodecInfo info :
                                            super.getDecoderInfos(
                                                    mediaCodecSelector,
                                                    format,
                                                    requiresSecureDecoder)) {
                                        if (MimeTypes.VIDEO_DOLBY_VISION.equals(info.mimeType)) {
                                            combined.add(info);
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            try {
                                appendUnique(
                                        combined,
                                        super.getDecoderInfos(
                                                mediaCodecSelector,
                                                toBaseLayerFormat(format),
                                                requiresSecureDecoder));
                            } catch (Throwable ignored) {
                            }
                            if (!combined.isEmpty()) {
                                return mode == 2 ? combined : prioritizeHardwareDecoders(combined);
                            }
                        }
                        Format resolvedFormat = fallbackVideoFormat(format);
                        List<MediaCodecInfo> decoders =
                                new ArrayList<>(
                                        super.getDecoderInfos(
                                                mediaCodecSelector,
                                                resolvedFormat,
                                                requiresSecureDecoder));
                        if (shouldProbeRelaxedVideoCodecs(Build.VERSION.SDK_INT, mode)
                                && resolvedFormat != null
                                && resolvedFormat.codecs != null
                                && (MimeTypes.VIDEO_H265.equals(resolvedFormat.sampleMimeType)
                                        || MimeTypes.VIDEO_H264.equals(
                                                resolvedFormat.sampleMimeType))) {
                            // Ensure hardware decoders omitted due to conservative vendor XML
                            // Main10/level declarations are still attempted ahead of c2.android.*
                            try {
                                Format relaxed = resolvedFormat.buildUpon().setCodecs(null).build();
                                appendUnique(
                                        decoders,
                                        super.getDecoderInfos(
                                                mediaCodecSelector,
                                                relaxed,
                                                requiresSecureDecoder));
                            } catch (Throwable ignored) {
                            }
                        }
                        return mode == 2 ? decoders : prioritizeHardwareDecoders(decoders);
                    }

                    @Override
                    protected DecoderReuseEvaluation canReuseCodec(
                            MediaCodecInfo codecInfo, Format oldFormat, Format newFormat) {
                        DecoderReuseEvaluation eval =
                                super.canReuseCodec(codecInfo, oldFormat, newFormat);
                        if (eval.result == DecoderReuseEvaluation.REUSE_RESULT_NO
                                && (eval.discardReasons
                                                & ~DecoderReuseEvaluation
                                                        .DISCARD_REASON_VIDEO_COLOR_INFO_CHANGED)
                                        == 0
                                && oldFormat.colorInfo != null
                                && newFormat.colorInfo != null
                                && ColorInfo.isTransferHdr(newFormat.colorInfo)
                                && oldFormat.colorInfo.colorSpace == newFormat.colorInfo.colorSpace
                                && oldFormat.colorInfo.colorTransfer
                                        == newFormat.colorInfo.colorTransfer) {
                            return new DecoderReuseEvaluation(
                                    codecInfo.name,
                                    oldFormat,
                                    newFormat,
                                    DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                                    0);
                        }
                        return eval;
                    }

                    @Override
                    protected MediaCodecAdapter.Configuration getMediaCodecConfiguration(
                            MediaCodecInfo codecInfo,
                            Format format,
                            MediaCrypto crypto,
                            float codecOperatingRate) {
                        boolean dv5GlRawHevc =
                                dv5GlToneMap
                                        && format != null
                                        && isDolbyVisionProfile5(format)
                                        && codecInfo != null
                                        && !MimeTypes.VIDEO_DOLBY_VISION.equals(codecInfo.mimeType);
                        Format resolved =
                                dv5GlRawHevc
                                        ? toDv5GlHevcFormat(format)
                                        : (codecInfo != null
                                                        && !MimeTypes.VIDEO_DOLBY_VISION.equals(
                                                                codecInfo.mimeType)
                                                ? toBaseLayerFormat(format)
                                                : format);
                        MediaCodecAdapter.Configuration config =
                                super.getMediaCodecConfiguration(
                                        codecInfo, resolved, crypto, codecOperatingRate);
                        MediaFormat mf = config.mediaFormat;
                        if (mf != null && Build.VERSION.SDK_INT >= 24) {
                            if (dv5GlRawHevc) {
                                mf.setInteger(
                                        MediaFormat.KEY_COLOR_STANDARD,
                                        MediaFormat.COLOR_STANDARD_BT709);
                                mf.setInteger(
                                        MediaFormat.KEY_COLOR_TRANSFER,
                                        MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                                mf.setInteger(
                                        MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL);
                            }
                            boolean isHdr =
                                    !dv5GlRawHevc
                                            && resolved != null
                                            && ColorInfo.isTransferHdr(resolved.colorInfo);
                            if (shouldInjectDefaultHevcSdrColorMetadata(dv5GlRawHevc, resolved)) {
                                if (!mf.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                                    boolean hd = resolved.width >= 1280 || resolved.height >= 720;
                                    mf.setInteger(
                                            MediaFormat.KEY_COLOR_STANDARD,
                                            hd
                                                    ? MediaFormat.COLOR_STANDARD_BT709
                                                    : MediaFormat.COLOR_STANDARD_BT601_PAL);
                                }
                                if (!mf.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                                    mf.setInteger(
                                            MediaFormat.KEY_COLOR_TRANSFER,
                                            MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                                }
                                if (!mf.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
                                    mf.setInteger(
                                            MediaFormat.KEY_COLOR_RANGE,
                                            MediaFormat.COLOR_RANGE_LIMITED);
                                }
                            }
                            if (codecInfo != null && isSoftwareCodec(codecInfo)) {
                                mf.setInteger(
                                        MediaFormat.KEY_COLOR_FORMAT,
                                        CodecCapabilities.COLOR_FormatYUV420Flexible);
                                if (isHdr && Build.VERSION.SDK_INT >= 31) {
                                    mf.setInteger(
                                            "color-transfer-request",
                                            MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                                }
                            } else if (isHdr
                                    && Build.VERSION.SDK_INT >= 31
                                    && !VideoOutput.displaySupportsHdr(appContext)) {
                                mf.setInteger(
                                        "color-transfer-request",
                                        MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                            }
                        }
                        return config;
                    }

                    @Override
                    protected float getCodecOperatingRateV23(
                            float targetPlaybackSpeed, Format format, Format[] streamFormats) {
                        float base =
                                super.getCodecOperatingRateV23(
                                        targetPlaybackSpeed, format, streamFormats);
                        return resolveTvCodecOperatingRate(targetPlaybackSpeed, base);
                    }

                    @Override
                    protected DecoderReuseEvaluation onInputFormatChanged(FormatHolder formatHolder)
                            throws ExoPlaybackException {
                        if (formatHolder != null && formatHolder.format != null) {
                            if (isDolbyVisionProfile5(formatHolder.format)) {
                                if (dv5GlToneMap
                                        && mode != 2
                                        && !hasNativeDolbyVisionDecoder(
                                                ensureDolbyVisionMime(formatHolder.format))) {
                                    formatHolder.format = toDv5GlHevcFormat(formatHolder.format);
                                } else {
                                    formatHolder.format =
                                            ensureDolbyVisionMime(formatHolder.format);
                                }
                            } else if (MimeTypes.VIDEO_DOLBY_VISION.equals(
                                            formatHolder.format.sampleMimeType)
                                    && (mode == 2
                                            || !displaySupportsDolbyVision
                                            || !hasNativeDolbyVisionDecoder(formatHolder.format))) {
                                formatHolder.format = toBaseLayerFormat(formatHolder.format);
                            }
                        }
                        return super.onInputFormatChanged(formatHolder);
                    }
                };
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) instanceof MediaCodecVideoRenderer) {
                out.set(i, doviFallbackRenderer);
                // Media3 1.10 discovers libdav1d by name. The TV APK ships libgav1 instead.
                if (effectiveMode != EXTENSION_RENDERER_MODE_OFF) {
                    int av1Index = effectiveMode == EXTENSION_RENDERER_MODE_PREFER ? i : out.size();
                    out.add(
                            av1Index,
                            new Libgav1VideoRenderer(
                                    joiningMs,
                                    handler,
                                    listener,
                                    MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY));
                }
                break;
            }
        }
    }
}
