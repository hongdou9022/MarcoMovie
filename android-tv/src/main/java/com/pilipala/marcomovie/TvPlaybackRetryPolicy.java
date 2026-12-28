// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.net.URI;
import java.util.Locale;

/**
 * Structured playback error classification and non-looping recovery policy.
 *
 * <p>Prevents common failure-mode traps:
 * <ul>
 *   <li>Expired playlists returning HTML/truncated text ({@code ERROR_CODE_PARSING_MANIFEST_MALFORMED})
 *       trigger a single fresh URL re-resolve instead of immediately declaring the episode dead.
 *   <li>Local loopback proxy HTTP 500/502/503 errors are recognized as local proxy failures rather
 *       than misclassifying upstream sources or looping infinitely.
 *   <li>Software-decode fallback is skipped when the active decoder is already a software decoder
 *       ({@code c2.android.*}, {@code OMX.google.*}, FFmpeg, etc.) or {@code decoderMode == 2}.
 * </ul>
 */
final class TvPlaybackRetryPolicy {
    static final int ERROR_CODE_PARSING_MANIFEST_MALFORMED = 3002;
    static final int MAX_MANIFEST_REFRESH_RETRIES = 1;
    static final int MAX_LOCAL_PROXY_RETRIES = 1;

    private TvPlaybackRetryPolicy() {}

    static boolean isManifestMalformed(int errorCode) {
        return errorCode == ERROR_CODE_PARSING_MANIFEST_MALFORMED;
    }

    static boolean shouldRefreshUrlOnManifestMalformed(
            boolean isLive, int errorCode, int previousRefreshCount) {
        return !isLive
                && isManifestMalformed(errorCode)
                && previousRefreshCount < MAX_MANIFEST_REFRESH_RETRIES;
    }

    static boolean isLocalProxyUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        try {
            URI u = new URI(url.trim());
            String host = u.getHost();
            if (host == null) return false;
            return ProxyAddress.isLoopbackHost(host);
        } catch (Throwable ignored) {
            String lower = url.trim().toLowerCase(Locale.ROOT);
            return lower.startsWith("http://127.0.0.1")
                    || lower.startsWith("http://localhost")
                    || (lower.startsWith("http://") && lower.contains("::1"));
        }
    }

    static boolean isLocalProxyServerError(String playUrl, int httpStatus) {
        return isLocalProxyUrl(playUrl)
                && (httpStatus == 500 || httpStatus == 502 || httpStatus == 503);
    }

    static boolean shouldRetryLocalProxyServerError(
            boolean isLive, String playUrl, int httpStatus, int previousProxyRetries) {
        return !isLive
                && isLocalProxyServerError(playUrl, httpStatus)
                && previousProxyRetries < MAX_LOCAL_PROXY_RETRIES;
    }

    static boolean isSoftwareDecoderName(String decoderName) {
        if (decoderName == null || decoderName.trim().isEmpty()) return false;
        String lower = decoderName.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("c2.android.")
                || lower.startsWith("omx.google.")
                || lower.contains(".sw.")
                || lower.endsWith(".sw")
                || lower.contains(".soft.")
                || lower.endsWith(".soft")
                || lower.contains("ffmpeg")
                || lower.contains("libdav1d")
                || lower.contains("libgav1")
                || lower.contains("libvpx");
    }

    /**
     * Returns {@code true} if triggering a generic software-decode reload would be redundant
     * because playback is already using a software video decoder or software fallback was already
     * tried.
     */
    static boolean shouldSkipRedundantSoftwareFallback(
            String activeVideoDecoderName,
            int decoderModePref,
            boolean alreadySoftwareFallback,
            boolean isAudioOnlyError) {
        if (isAudioOnlyError) return false;
        if (alreadySoftwareFallback) return true;
        if (decoderModePref == 2) return true;
        return isSoftwareDecoderName(activeVideoDecoderName);
    }
}
