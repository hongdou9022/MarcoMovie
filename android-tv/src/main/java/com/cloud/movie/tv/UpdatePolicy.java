// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.cloud.movie.tv;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Public update metadata policy, also tested without Android. */
final class UpdatePolicy {
    static final long MAX_APK = 128L * 1024 * 1024;
    static final String REPO = "hongdou9022/MarcoMovie";
    private static final String FEED =
            "https://raw.githubusercontent.com/" + REPO + "/cloudtv/updates/";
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
        return new String[] {FEED + platform(mobile) + "-" + channel + ".json"};
    }

    static String artifact(String version, boolean mobile, String abi) {
        return artifact(REPO, version, mobile, abi);
    }

    static String artifact(String repository, String version, boolean mobile, String abi) {
        if (!"arm64-v8a".equals(abi) && !"armeabi-v7a".equals(abi))
            throw new IllegalArgumentException("Unknown ABI");
        if (version == null
                || version.length() > 48
                || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.]+)?")
                || version.contains("..")) throw new IllegalArgumentException("version");
        String platform = platform(mobile);
        return "https://github.com/"
                + repository
                + "/releases/download/"
                + "cloudtv-"
                + platform
                + "-v"
                + version
                + "/MarcoMovie-"
                + version
                + "-"
                + platform
                + "-"
                + abi
                + ".apk";
    }

    static boolean editionUrl(String url, String version, boolean mobile) {
        return artifact(version, mobile, "arm64-v8a").equals(url)
                || artifact(version, mobile, "armeabi-v7a").equals(url);
    }

    static boolean transferUrl(String value) {
        try {
            URI u = new URI(value);
            if (!"https".equals(u.getScheme())
                    || u.getUserInfo() != null
                    || u.getPort() != -1
                    || u.getFragment() != null
                    || !u.normalize().equals(u)) return false;
            String h = u.getHost();
            if ("release-assets.githubusercontent.com".equals(h)
                    || "objects.githubusercontent.com".equals(h)) return true;
            return u.getQuery() == null
                    && u.getRawPath().equals(u.getPath())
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
        validate(code, version, minSdk, size, sha, url, preview, channel, mobile, REPO);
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
            boolean mobile,
            String repository) {
        // The updater reserves MAX_VALUE for an unreadable installed version.
        if (code <= 0
                || code == Integer.MAX_VALUE
                || version == null
                || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.]+)?")
                || version.length() > 48
                || minSdk < 23
                || minSdk > 100
                || size < 1
                || size > MAX_APK
                || sha == null
                || !sha.matches("[a-f0-9]{64}")
                || !(artifact(repository, version, mobile, "arm64-v8a").equals(url)
                        || artifact(repository, version, mobile, "armeabi-v7a").equals(url))
                || (!"stable".equals(channel) && !"preview".equals(channel))
                || ("stable".equals(channel) && preview))
            throw new IllegalArgumentException("Invalid update metadata");
    }

    // The feed URL alone cannot distinguish a renamed or incorrectly packaged split.
    static void verifyNativeAbi(File apk, String abi) throws IOException {
        boolean arm64 = "arm64-v8a".equals(abi);
        if (!arm64 && !"armeabi-v7a".equals(abi)) throw new IOException("unsupported ABI");
        String prefix = "lib/" + abi + "/";
        boolean found = false;
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            byte[] header = new byte[20];
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("lib/") || !name.endsWith(".so")) continue;
                if (!name.startsWith(prefix) || name.indexOf('/', prefix.length()) >= 0)
                    throw new IOException("wrong APK split");
                try (DataInputStream in = new DataInputStream(zip.getInputStream(entry))) {
                    in.readFully(header);
                }
                // Little-endian ELF class and e_machine (EM_AARCH64 or EM_ARM).
                if (header[0] != 0x7f
                        || header[1] != 'E'
                        || header[2] != 'L'
                        || header[3] != 'F'
                        || header[4] != (arm64 ? 2 : 1)
                        || header[5] != 1
                        || (header[18] & 255) != (arm64 ? 183 : 40)
                        || header[19] != 0)
                    throw new IOException("wrong native library architecture");
                found = true;
            }
        }
        if (!found) throw new IOException("missing native libraries");
    }

    static boolean newer(int offered, int installed) {
        return offered < Integer.MAX_VALUE && offered > installed;
    }

    static long resumeOffset(long requested, int status, String range, long size)
            throws java.io.IOException {
        if (requested < 0 || requested >= size) throw new java.io.IOException("invalid offset");
        if (status == 200) return 0;
        if (status == 404) throw new java.io.IOException("http 404");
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
