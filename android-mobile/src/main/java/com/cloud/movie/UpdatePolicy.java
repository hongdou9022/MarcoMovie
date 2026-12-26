// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie;

import java.net.URI;

/** Public update metadata policy, also tested without Android. */
final class UpdatePolicy {
    static final long MAX_APK = 128L * 1024 * 1024;
    static final long SPACE_RESERVE_BYTES = 16L * 1024 * 1024;
    private static final String REPO = "hongdou9022/MarcoMovie";
    private static final String FEED = "https://raw.githubusercontent.com/" + REPO + "/cloudtv/updates/";
    private static final String RELEASE = "https://github.com/" + REPO + "/releases/download/";

    static String platform(boolean mobile) {
        return mobile ? "android-mobile" : "android-tv";
    }

    static String channelLabel(String channel) {
        if ("stable".equals(channel)) return "正式版渠道";
        if ("preview".equals(channel)) return "预览版渠道";
        return "未知更新渠道";
    }

    static boolean mobileEdition(String edition) {
        if ("mobile".equals(edition)) return true;
        if ("tv".equals(edition)) return false;
        throw new IllegalArgumentException("Unknown application edition");
    }

    static String[] feeds(String channel, boolean mobile) {
        if (!"stable".equals(channel) && !"preview".equals(channel))
            throw new IllegalArgumentException("channel");
        return new String[] { FEED + platform(mobile) + "-" + channel + ".json" };
    }

    static String artifact(String version, boolean mobile, String abi) {
        if (!"arm64-v8a".equals(abi) && !"armeabi-v7a".equals(abi))
            throw new IllegalArgumentException("Unknown ABI");
        if (version == null || version.length() > 48
                || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.]+)?") || version.contains(".."))
            throw new IllegalArgumentException("version");
        String platform = platform(mobile);
        return RELEASE + "cloudtv-" + platform + "-v" + version
                + "/MarcoMovie-" + version + "-" + platform + "-" + abi + ".apk";
    }

    static boolean editionUrl(String url, String version, boolean mobile) {
        return artifact(version, mobile, "arm64-v8a").equals(url)
                || artifact(version, mobile, "armeabi-v7a").equals(url);
    }

    static boolean transferUrl(String value) {
        try {
            URI u = new URI(value);
            if (!"https".equals(u.getScheme()) || u.getUserInfo() != null || u.getPort() != -1
                    || u.getFragment() != null || !u.normalize().equals(u)) return false;
            String h = u.getHost();
            if ("release-assets.githubusercontent.com".equals(h)
                    || "objects.githubusercontent.com".equals(h)) return true;
            return u.getQuery() == null && u.getRawPath().equals(u.getPath())
                    && (value.startsWith(FEED) || value.startsWith(RELEASE));
        } catch (Exception invalid) {
            return false;
        }
    }

    static void validate(
            int code,
            String version,
            int minSdk,
            long size,
            String sha,
            String url,
            boolean preview,
            String channel) {
        validate(code, version, minSdk, size, sha, url, preview, channel, false);
    }

    static void validate(
            int code,
            String version,
            int minSdk,
            long size,
            String sha,
            String url,
            boolean preview,
            String channel,
            boolean mobile) {
        if (code <= 0
                || version == null
                || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.]+)?")
                || version.length() > 48
                || minSdk < 23
                || minSdk > 100
                || size < 1
                || size > MAX_APK
                || sha == null
                || !sha.matches("[a-f0-9]{64}")
                || !editionUrl(url, version, mobile)
                || (!"stable".equals(channel) && !"preview".equals(channel))
                || ("stable".equals(channel) && preview))
            throw new IllegalArgumentException("Invalid update metadata");
    }

    static boolean newer(int offered, int installed) {
        return offered > installed;
    }

    static long requiredFreeBytes(long totalSize, long existingValidBytes) {
        long clampedExisting = Math.max(0L, Math.min(Math.max(0L, totalSize), existingValidBytes));
        long remaining = Math.max(0L, totalSize - clampedExisting);
        return remaining + SPACE_RESERVE_BYTES;
    }

    static boolean hasEnoughSpace(long usableBytes, long totalSize, long existingValidBytes) {
        return usableBytes >= requiredFreeBytes(totalSize, existingValidBytes);
    }

    static long resumeOffset(long requested, int status, String range, long size)
            throws java.io.IOException {
        if (requested < 0 || requested >= size) throw new java.io.IOException("invalid offset");
        if (status == 200) return 0;
        if (status == 404) throw new java.io.IOException("http 404");
        if (status == 416) throw new java.io.IOException("http 416");
        if (status != 206 || requested == 0 || range == null)
            throw new java.io.IOException("invalid range response");
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matcher(range);
        try {
            if (!m.matches()
                    || Long.parseLong(m.group(1)) != requested
                    || Long.parseLong(m.group(2)) != size - 1
                    || Long.parseLong(m.group(3)) != size)
                throw new java.io.IOException("range mismatch");
        } catch (NumberFormatException e) {
            throw new java.io.IOException("range number", e);
        }
        return requested;
    }
}
