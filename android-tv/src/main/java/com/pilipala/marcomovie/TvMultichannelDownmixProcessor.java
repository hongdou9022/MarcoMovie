// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;
import java.nio.ByteBuffer;

/**
 * Pure-Java ITU-R BS.775 multichannel-to-stereo and float-to-S16 PCM downmix processor for Android
 * TV playback.
 *
 * <p>Many Android TV AudioFlinger HALs accept 6-channel (5.1) or 8-channel (7.1) PCM {@code
 * AudioTrack} configurations or {@code ENCODING_PCM_FLOAT} tracks yet output complete silence or
 * drop the Center dialogue channel on built-in stereo TV speakers and 2.0 HDMI sinks, while
 * rejecting 6.1 (7ch) or >8ch layouts outright. Downmixing >2ch PCM to clean 2.0 stereo 16-bit PCM
 * (matching IJK {@code swresample} {@code AV_CH_LAYOUT_STEREO} + {@code AV_SAMPLE_FMT_S16}) ensures
 * reliable audio output and crisp Center dialogue across all codecs when HDMI bitstream passthrough
 * is off.
 */
final class TvMultichannelDownmixProcessor extends BaseAudioProcessor {
    static final int MAX_SUPPORTED_CHANNELS = 16;

    // Dialogue-clear ITU-R BS.775 coefficients: slightly lifted center (-2.1 dB) so speech stays
    // clear over surround beds on TV speakers, -3 dB surround, gentle LFE warmth.
    private static final float CENTER_GAIN = 0.78f;
    private static final float SURROUND_GAIN = 0.7071f;
    private static final float REAR_61_CENTER_GAIN = 0.50f;
    private static final float SURROUND_71_GAIN = 0.62f;
    private static final float LFE_GAIN = 0.22f;

    private volatile boolean enabled;

    TvMultichannelDownmixProcessor(boolean enabled) {
        this.enabled = enabled;
    }

    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    boolean isEnabled() {
        return enabled;
    }

    @Override
    protected AudioFormat onConfigure(AudioFormat inputAudioFormat)
            throws UnhandledAudioFormatException {
        if (!enabled || inputAudioFormat == null) {
            return AudioFormat.NOT_SET;
        }
        int sr = inputAudioFormat.sampleRate;
        int ch = inputAudioFormat.channelCount;
        int enc = inputAudioFormat.encoding;
        if (sr <= 0 || ch <= 0 || ch > MAX_SUPPORTED_CHANNELS) {
            return AudioFormat.NOT_SET;
        }
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            return AudioFormat.NOT_SET;
        }
        // Fast zero-copy bypass when already 1ch/2ch 16-bit integer PCM.
        if (ch <= 2 && enc == C.ENCODING_PCM_16BIT) {
            return AudioFormat.NOT_SET;
        }
        int outChannels = Math.min(2, ch);
        return new AudioFormat(sr, outChannels, C.ENCODING_PCM_16BIT);
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        int remaining = inputBuffer.remaining();
        if (remaining == 0) return;

        int inCh = inputAudioFormat.channelCount;
        int inEnc = inputAudioFormat.encoding;
        int outCh = outputAudioFormat.channelCount;
        int bytesPerInSample = inEnc == C.ENCODING_PCM_FLOAT ? 4 : 2;
        int frameBytes = inCh * bytesPerInSample;
        int frames = remaining / frameBytes;
        if (frames <= 0) {
            inputBuffer.position(inputBuffer.limit());
            return;
        }

        ByteBuffer out = replaceOutputBuffer(frames * outCh * 2);
        if (inCh <= 2) {
            // 1ch or 2ch PCM_FLOAT -> PCM_16BIT conversion with NaN/Inf guard & soft-knee limit.
            int totalSamples = frames * inCh;
            for (int i = 0; i < totalSamples; i++) {
                float s = TvAudioEffectProcessor.softLimit(inputBuffer.getFloat());
                out.putShort(floatToPcm16(s));
            }
            inputBuffer.position(inputBuffer.position() + (remaining - frames * frameBytes));
            out.flip();
            return;
        }

        final float norm = normalizationGain(inCh);
        final float[] chBuf = new float[inCh];
        for (int f = 0; f < frames; f++) {
            if (inEnc == C.ENCODING_PCM_FLOAT) {
                for (int c = 0; c < inCh; c++) {
                    float v = inputBuffer.getFloat();
                    chBuf[c] = (Float.isNaN(v) || Float.isInfinite(v)) ? 0.0f : v;
                }
            } else {
                for (int c = 0; c < inCh; c++) {
                    chBuf[c] = inputBuffer.getShort() * (1.0f / 32768.0f);
                }
            }

            float left;
            float right;
            switch (inCh) {
                case 3:
                    // 3.0: FL, FR, FC
                    left = chBuf[0] + CENTER_GAIN * chBuf[2];
                    right = chBuf[1] + CENTER_GAIN * chBuf[2];
                    break;
                case 4:
                    // 4.0 Quad: FL, FR, BL, BR
                    left = chBuf[0] + SURROUND_GAIN * chBuf[2];
                    right = chBuf[1] + SURROUND_GAIN * chBuf[3];
                    break;
                case 5:
                    // 5.0: FL, FR, FC, SL, SR
                    left = chBuf[0] + CENTER_GAIN * chBuf[2] + SURROUND_GAIN * chBuf[3];
                    right = chBuf[1] + CENTER_GAIN * chBuf[2] + SURROUND_GAIN * chBuf[4];
                    break;
                case 6:
                    // 5.1: FL, FR, FC, LFE, BL, BR
                    left =
                            chBuf[0]
                                    + CENTER_GAIN * chBuf[2]
                                    + LFE_GAIN * chBuf[3]
                                    + SURROUND_GAIN * chBuf[4];
                    right =
                            chBuf[1]
                                    + CENTER_GAIN * chBuf[2]
                                    + LFE_GAIN * chBuf[3]
                                    + SURROUND_GAIN * chBuf[5];
                    break;
                case 7:
                    // 6.1: FL, FR, FC, LFE, BC, SL, SR
                    left =
                            chBuf[0]
                                    + CENTER_GAIN * chBuf[2]
                                    + LFE_GAIN * chBuf[3]
                                    + REAR_61_CENTER_GAIN * chBuf[4]
                                    + SURROUND_GAIN * chBuf[5];
                    right =
                            chBuf[1]
                                    + CENTER_GAIN * chBuf[2]
                                    + LFE_GAIN * chBuf[3]
                                    + REAR_61_CENTER_GAIN * chBuf[4]
                                    + SURROUND_GAIN * chBuf[6];
                    break;
                default:
                    // 7.1+ (8..16ch): FL, FR, FC, LFE, BL, BR, SL, SR (+ extra object/height beds)
                    left =
                            chBuf[0]
                                    + CENTER_GAIN * chBuf[2]
                                    + LFE_GAIN * chBuf[3]
                                    + SURROUND_71_GAIN * chBuf[4]
                                    + SURROUND_71_GAIN * chBuf[6];
                    right =
                            chBuf[1]
                                    + CENTER_GAIN * chBuf[2]
                                    + LFE_GAIN * chBuf[3]
                                    + SURROUND_71_GAIN * chBuf[5]
                                    + SURROUND_71_GAIN * chBuf[7];
                    for (int extra = 8; extra < inCh; extra++) {
                        if ((extra & 1) == 0) {
                            left += 0.35f * chBuf[extra];
                        } else {
                            right += 0.35f * chBuf[extra];
                        }
                    }
                    break;
            }
            out.putShort(floatToPcm16(TvAudioEffectProcessor.softLimit(left * norm)));
            out.putShort(floatToPcm16(TvAudioEffectProcessor.softLimit(right * norm)));
        }
        if (inputBuffer.hasRemaining()) {
            inputBuffer.position(inputBuffer.limit());
        }
        out.flip();
    }

    private static float normalizationGain(int channels) {
        // Paired with TvAudioEffectProcessor.softLimit above, 0.907f on 5.1 yields
        // 0.78 * 0.907 = 0.7075 (-3.0 dB exact constant-power stereo center pan) so movie
        // dialogue stays full-bodied on TV speakers while multi-channel action peaks soft-limit
        // cleanly without hard clipping.
        switch (channels) {
            case 3:
            case 4:
                return 0.92f;
            case 5:
            case 6:
                return 0.907f;
            case 7:
                return 0.86f;
            default:
                return 0.84f;
        }
    }

    private static short floatToPcm16(float sample) {
        int scaled = Math.round(sample * 32767.0f);
        if (scaled > 32767) return 32767;
        if (scaled < -32768) return -32768;
        return (short) scaled;
    }
}
