// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Native logged-in personal cloud drive browser and playback resolver for Android TV.
 *
 * <p>Reads user credentials read-only from {@link NetdiskCookieSync} (never mirroring across
 * sources) and supports browsing folders and streaming original/transcoded media directly from
 * Quark, UC (with automatic UC TV dual-mode acceleration), Aliyun/Alipan, Baidu, and 115 personal
 * drives, reusing {@link TvCloudShareResolver#registerLease} for 6-lane parallel HTTP Range
 * streaming on TV.
 */
final class TvNetdiskDriveClient {
    static final String ENGINE_PREFIX = "tvnetdisk://";
    static final String ALI_VIRTUAL_DRIVES_ROOT = "__ali_drives__";

    private static final int CONNECT_TIMEOUT_MS = 12_000;
    private static final int READ_TIMEOUT_MS = 22_000;
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final int PAGE_SIZE = 100;

    private static final String QUARK_API_BASE = "https://drive-pc.quark.cn";
    private static final String QUARK_REFERER = "https://pan.quark.cn/";
    private static final String QUARK_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 "
                    + "Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch";

    private static final String UC_API_BASE = "https://pc-api.uc.cn";
    private static final String UC_ORIGIN = "https://drive.uc.cn";
    private static final String UC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) uc-cloud-drive/2.5.20 Chrome/100.0.4896.160 Safari/537.36";

    private static final String ALI_AUTH_TOKEN_URL =
            "https://auth.aliyundrive.com/v2/account/token";
    private static final String ALI_API_BASE = "https://api.aliyundrive.com";
    private static final String ALI_REFERER = "https://www.alipan.com/";

    private static final String BAIDU_API_BASE = "https://pan.baidu.com";
    private static final String BAIDU_PCS_BASE = "https://d.pcs.baidu.com";
    private static final String BAIDU_REFERER = "https://pan.baidu.com/disk/main";
    private static final String BAIDU_WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final String BAIDU_STREAM_UA = "netdisk;P2SP;3.0.10.22";

    private static final String PAN115_API_BASE = "https://webapi.115.com";
    private static final String PAN115_REFERER = "https://115.com/";
    private static final String PAN115_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private static final String[] VIDEO_EXTS = {
        ".mp4", ".mkv", ".m4v", ".webm", ".avi", ".mov", ".flv", ".ts", ".m2ts", ".rmvb", ".wmv",
        ".mpg", ".mpeg", ".3gp", ".m3u8", ".iso", ".vob", ".f4v"
    };
    private static final String[] SUBTITLE_EXTS = {".srt", ".ass", ".ssa", ".vtt"};

    private static final Pattern EPISODE_TOKEN_RE =
            Pattern.compile(
                    "(?:s\\d{1,2}e(\\d{1,4})|(?:^|[\\s._\\-\\[\\(])e[p]?(\\d{1,4})(?:[\\s._\\-\\]\\)]|$)|第\\s*(\\d{1,4})\\s*[集话期])",
                    Pattern.CASE_INSENSITIVE);

    private static final ConcurrentHashMap<String, AliSession> ALI_SESSION_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Cms.Video> VIDEO_CACHE =
            new ConcurrentHashMap<>();

    static final class AuthExpiredException extends IOException {
        final String driveKey;

        AuthExpiredException(String driveKey, String message) {
            super(message);
            this.driveKey = driveKey == null ? "" : driveKey;
        }
    }

    static final class DriveItem {
        final String driveKey;
        final String id;
        final String name;
        final boolean isDir;
        final long size;
        final String thumb;
        final String path;
        final String pickCode;
        final String driveId;
        final long updatedAt;

        DriveItem(
                String driveKey,
                String id,
                String name,
                boolean isDir,
                long size,
                String thumb,
                String path,
                String pickCode,
                String driveId,
                long updatedAt) {
            this.driveKey = driveKey == null ? "" : driveKey.trim().toLowerCase(Locale.ROOT);
            this.id = id == null ? "" : id.trim();
            this.name = name == null ? "" : name.trim();
            this.isDir = isDir;
            this.size = Math.max(0L, size);
            this.thumb = thumb == null ? "" : thumb.trim();
            this.path = path == null ? "" : path.trim();
            this.pickCode = pickCode == null ? "" : pickCode.trim();
            this.driveId = driveId == null ? "" : driveId.trim();
            this.updatedAt = Math.max(0L, updatedAt);
        }

        boolean isVideo() {
            return !isDir && isVideoFileName(name);
        }

        boolean isSubtitle() {
            return !isDir && isSubtitleFileName(name);
        }
    }

    static final class FolderPage {
        final List<DriveItem> items;
        final boolean hasMore;
        final String nextCursor;
        final int nextPage;

        FolderPage(List<DriveItem> items, boolean hasMore, String nextCursor, int nextPage) {
            this.items = items == null ? Collections.emptyList() : items;
            this.hasMore = hasMore;
            this.nextCursor = nextCursor == null ? "" : nextCursor.trim();
            this.nextPage = Math.max(1, nextPage);
        }
    }

    static final class FolderPlaybackBundle {
        final Cms.Site site;
        final Cms.Video video;
        final Cms.Line line;
        final int episodeIndex;

        FolderPlaybackBundle(Cms.Site site, Cms.Video video, Cms.Line line, int episodeIndex) {
            this.site = site;
            this.video = video;
            this.line = line;
            this.episodeIndex = Math.max(0, episodeIndex);
        }
    }

    private static final class AliSession {
        final String accessToken;
        final String refreshToken;
        final String defaultDriveId;
        final String resourceDriveId;
        final long expiresAtMs;

        AliSession(
                String accessToken,
                String refreshToken,
                String defaultDriveId,
                String resourceDriveId,
                long expiresAtMs) {
            this.accessToken = accessToken == null ? "" : accessToken.trim();
            this.refreshToken = refreshToken == null ? "" : refreshToken.trim();
            this.defaultDriveId = defaultDriveId == null ? "" : defaultDriveId.trim();
            this.resourceDriveId = resourceDriveId == null ? "" : resourceDriveId.trim();
            this.expiresAtMs = expiresAtMs;
        }

        boolean isValid() {
            return !accessToken.isEmpty() && System.currentTimeMillis() < expiresAtMs - 60_000L;
        }

        String primaryDriveId() {
            return !resourceDriveId.isEmpty() ? resourceDriveId : defaultDriveId;
        }

        boolean hasDualDrives() {
            return !resourceDriveId.isEmpty()
                    && !defaultDriveId.isEmpty()
                    && !resourceDriveId.equals(defaultDriveId);
        }
    }

    private static final class HttpRes {
        final int code;
        final String body;
        final String location;

        HttpRes(int code, String body, String location) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.location = location == null ? "" : location;
        }
    }

    private TvNetdiskDriveClient() {}

    static boolean supportsDirectBrowse(String driveKey) {
        if (driveKey == null) return false;
        String k = driveKey.trim().toLowerCase(Locale.ROOT);
        return "quark".equals(k)
                || "uc".equals(k)
                || "ali".equals(k)
                || "baidu".equals(k)
                || "115".equals(k);
    }

    static String defaultRootFolderId(String driveKey) {
        if (driveKey == null) return "0";
        switch (driveKey.trim().toLowerCase(Locale.ROOT)) {
            case "baidu":
                return "/";
            case "ali":
                return "root";
            default:
                return "0";
        }
    }

    static String driveDisplayName(String driveKey) {
        if (driveKey == null) return "网盘";
        String k = driveKey.trim().toLowerCase(Locale.ROOT);
        for (AccountPanel.DriveSpec d : AccountPanel.DRIVES) {
            if (d.key.equals(k)) return d.providerName;
        }
        return k;
    }

    static Cms.Site createVirtualSite(String driveKey, String displayName) {
        String k = driveKey == null ? "cloud" : driveKey.trim().toLowerCase(Locale.ROOT);
        String label =
                displayName != null && !displayName.trim().isEmpty()
                        ? displayName.trim()
                        : driveDisplayName(k);
        Cms.Site site = new Cms.Site();
        site.key = "tvnetdisk_" + k;
        site.name = label;
        site.type = 4;
        site.api = ENGINE_PREFIX + k;
        site.searchable = false;
        site.quickSearch = false;
        return site;
    }

    static boolean isVideoFileName(String name) {
        if (name == null || name.trim().isEmpty()) return false;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for (String ext : VIDEO_EXTS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    static boolean isSubtitleFileName(String name) {
        if (name == null || name.trim().isEmpty()) return false;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for (String ext : SUBTITLE_EXTS) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }

    static String videoFormatTag(String name) {
        if (name == null) return "VIDEO";
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < name.length()) {
            String ext = name.substring(dot + 1).trim().toUpperCase(Locale.ROOT);
            if (!ext.isEmpty() && ext.length() <= 5) return ext;
        }
        return "VIDEO";
    }

    static String formatFileSize(long bytes) {
        if (bytes <= 0L) return "";
        if (bytes < 1024L) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb);
        double gb = mb / 1024.0;
        if (gb < 1024.0) return String.format(Locale.US, "%.2f GB", gb);
        return String.format(Locale.US, "%.2f TB", gb / 1024.0);
    }

    static String stripExtension(String name) {
        if (name == null) return "";
        String s = name.trim();
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }

    static int naturalCompare(String a, String b) {
        String s1 = a == null ? "" : a;
        String s2 = b == null ? "" : b;
        int i = 0, j = 0, n1 = s1.length(), n2 = s2.length();
        while (i < n1 && j < n2) {
            char c1 = s1.charAt(i);
            char c2 = s2.charAt(j);
            if (Character.isDigit(c1) && Character.isDigit(c2)) {
                int start1 = i;
                while (i < n1 && Character.isDigit(s1.charAt(i))) i++;
                int start2 = j;
                while (j < n2 && Character.isDigit(s2.charAt(j))) j++;
                String num1 = stripLeadingZeros(s1.substring(start1, i));
                String num2 = stripLeadingZeros(s2.substring(start2, j));
                if (num1.length() != num2.length()) {
                    return Integer.compare(num1.length(), num2.length());
                }
                int cmp = num1.compareTo(num2);
                if (cmp != 0) return cmp;
            } else {
                char l1 = Character.toLowerCase(c1);
                char l2 = Character.toLowerCase(c2);
                if (l1 != l2) return Character.compare(l1, l2);
                i++;
                j++;
            }
        }
        return Integer.compare(n1 - i, n2 - j);
    }

    private static String stripLeadingZeros(String digits) {
        int idx = 0;
        while (idx < digits.length() - 1 && digits.charAt(idx) == '0') idx++;
        return digits.substring(idx);
    }

    static List<DriveItem> sortFolderItems(List<DriveItem> raw) {
        List<DriveItem> copy = new ArrayList<>();
        if (raw != null) {
            for (DriveItem item : raw) {
                if (item != null && !item.name.isEmpty()) copy.add(item);
            }
        }
        Collections.sort(
                copy,
                new Comparator<DriveItem>() {
                    @Override
                    public int compare(DriveItem a, DriveItem b) {
                        int rankA = a.isDir ? 0 : (a.isVideo() ? 1 : 2);
                        int rankB = b.isDir ? 0 : (b.isVideo() ? 1 : 2);
                        if (rankA != rankB) return Integer.compare(rankA, rankB);
                        return naturalCompare(a.name, b.name);
                    }
                });
        return copy;
    }

    private static int extractEpisodeNumber(String name) {
        if (name == null || name.isEmpty()) return -1;
        Matcher m = EPISODE_TOKEN_RE.matcher(name);
        if (m.find()) {
            for (int g = 1; g <= 3; g++) {
                String val = m.group(g);
                if (val != null && !val.isEmpty()) {
                    try {
                        return Integer.parseInt(val);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return -1;
    }

    static List<DriveItem> matchSiblingSubtitles(DriveItem video, List<DriveItem> siblings) {
        List<DriveItem> matched = new ArrayList<>();
        if (video == null || siblings == null || siblings.isEmpty()) return matched;
        String videoStem = stripExtension(video.name).toLowerCase(Locale.ROOT);
        int videoEp = extractEpisodeNumber(video.name);
        for (DriveItem item : siblings) {
            if (item == null || !item.isSubtitle()) continue;
            String subStem = stripExtension(item.name).toLowerCase(Locale.ROOT);
            if (!videoStem.isEmpty()
                    && (subStem.equals(videoStem)
                            || subStem.startsWith(videoStem + ".")
                            || subStem.startsWith(videoStem + "_")
                            || subStem.startsWith(videoStem + "-"))) {
                matched.add(item);
                continue;
            }
            if (videoEp > 0) {
                int subEp = extractEpisodeNumber(item.name);
                if (subEp == videoEp) {
                    matched.add(item);
                }
            }
        }
        return matched;
    }

    static String encodeEpisodePayload(DriveItem video, List<DriveItem> siblingSubs) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("drive", video.driveKey);
            obj.put("id", video.id);
            obj.put("name", video.name);
            obj.put("size", video.size);
            if (!video.path.isEmpty()) obj.put("path", video.path);
            if (!video.pickCode.isEmpty()) obj.put("pickCode", video.pickCode);
            if (!video.driveId.isEmpty()) obj.put("driveId", video.driveId);
            if (siblingSubs != null && !siblingSubs.isEmpty()) {
                JSONArray subs = new JSONArray();
                for (DriveItem sub : siblingSubs) {
                    if (sub == null) continue;
                    JSONObject s = new JSONObject();
                    s.put("id", sub.id);
                    s.put("name", sub.name);
                    if (!sub.path.isEmpty()) s.put("path", sub.path);
                    if (!sub.pickCode.isEmpty()) s.put("pickCode", sub.pickCode);
                    if (!sub.driveId.isEmpty()) s.put("driveId", sub.driveId);
                    subs.put(s);
                }
                if (subs.length() > 0) obj.put("subs", subs);
            }
            return ENGINE_PREFIX + "play?" + obj.toString();
        } catch (JSONException e) {
            return ENGINE_PREFIX + "play?" + video.id;
        }
    }

    static DriveItem decodeEpisodePayload(String encoded, List<DriveItem> outSubs) {
        if (encoded == null) return null;
        String prefix = ENGINE_PREFIX + "play?";
        String raw = encoded.startsWith(prefix) ? encoded.substring(prefix.length()) : encoded;
        try {
            JSONObject obj = new JSONObject(raw);
            String drive = obj.optString("drive", "");
            DriveItem item =
                    new DriveItem(
                            drive,
                            obj.optString("id", ""),
                            obj.optString("name", ""),
                            false,
                            obj.optLong("size", 0L),
                            "",
                            obj.optString("path", ""),
                            obj.optString("pickCode", ""),
                            obj.optString("driveId", ""),
                            0L);
            if (outSubs != null) {
                JSONArray subs = obj.optJSONArray("subs");
                if (subs != null) {
                    for (int i = 0; i < subs.length(); i++) {
                        JSONObject s = subs.optJSONObject(i);
                        if (s == null) continue;
                        outSubs.add(
                                new DriveItem(
                                        drive,
                                        s.optString("id", ""),
                                        s.optString("name", ""),
                                        false,
                                        0L,
                                        "",
                                        s.optString("path", ""),
                                        s.optString("pickCode", ""),
                                        s.optString("driveId", ""),
                                        0L));
                    }
                }
            }
            return item;
        } catch (JSONException ignored) {
            return null;
        }
    }

    static FolderPlaybackBundle buildFolderEpisodeVideo(
            String driveKey,
            String driveTitle,
            String folderTitle,
            List<DriveItem> folderItems,
            DriveItem clickedVideo) {
        List<DriveItem> sorted = sortFolderItems(folderItems);
        List<DriveItem> videos = new ArrayList<>();
        for (DriveItem item : sorted) {
            if (item != null && item.isVideo()) videos.add(item);
        }
        if (videos.isEmpty() && clickedVideo != null) {
            videos.add(clickedVideo);
        }
        int clickedIdx = 0;
        String thumb = clickedVideo != null ? clickedVideo.thumb : "";
        String cleanDriveTitle =
                driveTitle != null && !driveTitle.trim().isEmpty()
                        ? driveTitle.trim()
                        : driveDisplayName(driveKey);
        Cms.Line line = new Cms.Line();
        line.name = cleanDriveTitle + " · 原画";
        for (int i = 0; i < videos.size(); i++) {
            DriveItem v = videos.get(i);
            if (clickedVideo != null
                    && ((clickedVideo.id.equals(v.id) && !clickedVideo.id.isEmpty())
                            || clickedVideo.name.equals(v.name))) {
                clickedIdx = i;
            }
            if (thumb.isEmpty() && !v.thumb.isEmpty()) thumb = v.thumb;
            List<DriveItem> subs = matchSiblingSubtitles(v, sorted);
            String payload = encodeEpisodePayload(v, subs);
            String epTitle = stripExtension(v.name);
            if (epTitle.isEmpty()) epTitle = v.name;
            Cms.Episode ep = new Cms.Episode();
            ep.name = epTitle.replace("$", " ").replace("#", " ");
            ep.url = payload;
            line.episodes.add(ep);
        }
        String videoTitle =
                videos.size() > 1 && folderTitle != null && !folderTitle.trim().isEmpty()
                        ? folderTitle.trim()
                        : (clickedVideo != null
                                ? stripExtension(clickedVideo.name)
                                : cleanDriveTitle);
        String videoId =
                ENGINE_PREFIX
                        + driveKey
                        + "/"
                        + (clickedVideo != null && !clickedVideo.id.isEmpty()
                                ? clickedVideo.id
                                : Integer.toHexString(videoTitle.hashCode()));
        Cms.Site site = createVirtualSite(driveKey, cleanDriveTitle);
        Cms.Video video = new Cms.Video();
        video.id = videoId;
        video.title = videoTitle;
        video.poster = thumb;
        video.remarks =
                videos.size() > 1
                        ? ("共 " + videos.size() + " 个视频 · " + cleanDriveTitle)
                        : (cleanDriveTitle
                                + (clickedVideo != null && clickedVideo.size > 0
                                        ? " · " + formatFileSize(clickedVideo.size)
                                        : ""));
        video.lines.add(line);
        VIDEO_CACHE.put(videoId, video);
        return new FolderPlaybackBundle(site, video, line, clickedIdx);
    }

    /**
     * Reads the active credential for {@code driveKey} without mutating or mirroring credentials
     * across sources. Checks the user's vault first, then falls back to read-only local disk
     * harvesting when the user logged in through a single config center.
     */
    static String resolveDriveCredentialReadOnly(Context ctx, String driveKey) {
        if (ctx == null || driveKey == null || driveKey.trim().isEmpty()) return "";
        String key = driveKey.trim().toLowerCase(Locale.ROOT);
        Map<String, String> vault = NetdiskCookieSync.readVaultMap(ctx);
        String fromVault = vault.get(key);
        if (fromVault != null && !fromVault.trim().isEmpty()) {
            return fromVault.trim();
        }
        try {
            List<File> dirs = new ArrayList<>();
            if (ctx instanceof MainActivity) {
                File[] arr = AccountPanel.credentialSearchDirs((MainActivity) ctx);
                if (arr != null) {
                    for (File f : arr) {
                        if (f != null && f.isDirectory()) dirs.add(f);
                    }
                }
            }
            if (dirs.isEmpty() && ctx.getFilesDir() != null) {
                dirs.add(ctx.getFilesDir());
            }
            List<File> prefXmls = new ArrayList<>();
            File dataDir = ctx.getFilesDir() != null ? ctx.getFilesDir().getParentFile() : null;
            File spDir = dataDir != null ? new File(dataDir, "shared_prefs") : null;
            if (spDir != null && spDir.isDirectory()) {
                File[] files = spDir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (f != null
                                && f.isFile()
                                && !AccountPanel.shouldSkipPrefXmlForDiskScan(f.getName())) {
                            prefXmls.add(f);
                        }
                    }
                }
            }
            Map<String, String> harvested = NetdiskCookieSync.harvestDirectorySet(dirs, prefXmls);
            String found = harvested.get(key);
            return found == null ? "" : found.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ---- Pure-JVM JSON parsers (unit-tested directly) ----

    static FolderPage parseQuarkListJson(String jsonText, int page) throws IOException {
        JSONObject root = parseJsonSafe(jsonText);
        if (root == null) throw new IOException("夸克目录响应格式异常");
        int status = root.optInt("status", 200);
        int code = root.optInt("code", 0);
        if (status == 401 || code == 31001 || code == 31002 || code == 401) {
            throw new AuthExpiredException("quark", "夸克网盘登录已失效，请重新扫码登录");
        }
        JSONObject data = root.optJSONObject("data");
        if (data == null) {
            String msg = root.optString("message", "");
            throw new IOException(msg.isEmpty() ? "夸克目录读取失败" : msg);
        }
        JSONArray list = data.optJSONArray("list");
        List<DriveItem> items = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) continue;
                String fid = o.optString("fid", "").trim();
                String name = o.optString("file_name", "").trim();
                if (fid.isEmpty() || name.isEmpty()) continue;
                boolean isDir = o.optBoolean("dir", false) || o.optInt("file_type", 1) == 0;
                long size = o.optLong("size", 0L);
                String thumb = o.optString("big_thumbnail", "");
                if (thumb.isEmpty()) thumb = o.optString("preview_url", "");
                long updatedAt = o.optLong("updated_at", 0L);
                items.add(
                        new DriveItem(
                                "quark", fid, name, isDir, size, thumb, "", "", "", updatedAt));
            }
        }
        JSONObject meta = root.optJSONObject("metadata");
        int total = meta != null ? meta.optInt("_total", items.size()) : items.size();
        boolean hasMore = page * PAGE_SIZE < total && !items.isEmpty();
        return new FolderPage(sortFolderItems(items), hasMore, "", page + 1);
    }

    static FolderPage parseUcListJson(String jsonText, int page) throws IOException {
        JSONObject root = parseJsonSafe(jsonText);
        if (root == null) throw new IOException("UC 网盘目录响应格式异常");
        int status = root.optInt("status", 200);
        int code = root.optInt("code", 0);
        if (status == 401 || code == 31001 || code == 31002 || code == 401) {
            throw new AuthExpiredException("uc", "UC 网盘登录已失效，请重新扫码登录");
        }
        JSONObject data = root.optJSONObject("data");
        if (data == null) {
            String msg = root.optString("message", "");
            throw new IOException(msg.isEmpty() ? "UC 网盘目录读取失败" : msg);
        }
        JSONArray list = data.optJSONArray("list");
        List<DriveItem> items = new ArrayList<>();
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) continue;
                String fid = o.optString("fid", "").trim();
                String name = o.optString("file_name", "").trim();
                if (fid.isEmpty() || name.isEmpty()) continue;
                boolean isDir = o.optBoolean("dir", false) || o.optInt("file_type", 1) == 0;
                long size = o.optLong("size", 0L);
                String thumb = o.optString("big_thumbnail", "");
                if (thumb.isEmpty()) thumb = o.optString("preview_url", "");
                long updatedAt = o.optLong("updated_at", 0L);
                items.add(
                        new DriveItem("uc", fid, name, isDir, size, thumb, "", "", "", updatedAt));
            }
        }
        JSONObject meta = root.optJSONObject("metadata");
        int total = meta != null ? meta.optInt("_total", items.size()) : items.size();
        boolean hasMore = page * PAGE_SIZE < total && !items.isEmpty();
        return new FolderPage(sortFolderItems(items), hasMore, "", page + 1);
    }

    static FolderPage parseAliListJson(String jsonText, String driveId) throws IOException {
        JSONObject root = parseJsonSafe(jsonText);
        if (root == null) throw new IOException("阿里云盘目录响应格式异常");
        String code = root.optString("code", "");
        if ("AccessTokenInvalid".equalsIgnoreCase(code)
                || "AccessTokenExpired".equalsIgnoreCase(code)
                || "InvalidParameter.RefreshToken".equalsIgnoreCase(code)) {
            throw new AuthExpiredException("ali", "阿里云盘授权已过期，请重新扫码登录");
        }
        JSONArray arr = root.optJSONArray("items");
        if (arr == null && !code.isEmpty()) {
            throw new IOException("阿里云盘目录读取失败：" + root.optString("message", code));
        }
        List<DriveItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String fid = o.optString("file_id", "").trim();
                String name = o.optString("name", "").trim();
                if (fid.isEmpty() || name.isEmpty()) continue;
                boolean isDir = "folder".equalsIgnoreCase(o.optString("type", ""));
                long size = o.optLong("size", 0L);
                String thumb = o.optString("thumbnail", "");
                String itemDrive = o.optString("drive_id", driveId == null ? "" : driveId);
                items.add(
                        new DriveItem("ali", fid, name, isDir, size, thumb, "", "", itemDrive, 0L));
            }
        }
        String nextMarker = root.optString("next_marker", "").trim();
        return new FolderPage(sortFolderItems(items), !nextMarker.isEmpty(), nextMarker, 1);
    }

    static FolderPage parseBaiduListJson(String jsonText, int page) throws IOException {
        JSONObject root = parseJsonSafe(jsonText);
        if (root == null) throw new IOException("百度网盘目录响应格式异常");
        int errno = root.optInt("errno", 0);
        if (errno == -6 || errno == 2 || errno == 111) {
            throw new AuthExpiredException("baidu", "百度网盘登录已失效，请重新扫码登录");
        }
        if (errno != 0) {
            throw new IOException("百度网盘目录读取失败（错误码 " + errno + "）");
        }
        JSONArray arr = root.optJSONArray("list");
        List<DriveItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String path = o.optString("path", "").trim();
                String name = o.optString("server_filename", "").trim();
                if (path.isEmpty() || name.isEmpty()) continue;
                boolean isDir = o.optInt("isdir", 0) == 1;
                long size = o.optLong("size", 0L);
                String fsId = String.valueOf(o.optLong("fs_id", 0L));
                String thumb = "";
                JSONObject thumbs = o.optJSONObject("thumbs");
                if (thumbs != null) {
                    thumb = thumbs.optString("url3", thumbs.optString("url2", ""));
                }
                long mtime = o.optLong("server_mtime", 0L) * 1000L;
                items.add(
                        new DriveItem(
                                "baidu",
                                isDir ? path : fsId,
                                name,
                                isDir,
                                size,
                                thumb,
                                path,
                                "",
                                "",
                                mtime));
            }
        }
        boolean hasMore = items.size() >= PAGE_SIZE;
        return new FolderPage(sortFolderItems(items), hasMore, "", page + 1);
    }

    static FolderPage parse115ListJson(String jsonText, int page) throws IOException {
        JSONObject root = parseJsonSafe(jsonText);
        if (root == null) throw new IOException("115 网盘目录响应格式异常");
        if (!root.optBoolean("state", true)) {
            int errNo = root.optInt("errNo", root.optInt("errno", 0));
            String err = root.optString("error", root.optString("err", ""));
            if (errNo == 99 || errNo == 990001 || err.contains("重新登录") || err.contains("验证")) {
                throw new AuthExpiredException("115", "115 网盘登录已失效，请重新扫码登录");
            }
            throw new IOException(err.isEmpty() ? "115 网盘目录读取失败" : err);
        }
        JSONArray arr = root.optJSONArray("data");
        List<DriveItem> items = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("n", "").trim();
                if (name.isEmpty()) continue;
                String fid = o.optString("fid", "").trim();
                String cid = o.optString("cid", "").trim();
                boolean isDir = fid.isEmpty() && !cid.isEmpty();
                String id = isDir ? cid : fid;
                if (id.isEmpty()) continue;
                long size = o.optLong("s", 0L);
                String pc = o.optString("pc", "").trim();
                String thumb = o.optString("u", o.optString("thumb", ""));
                items.add(new DriveItem("115", id, name, isDir, size, thumb, "", pc, "", 0L));
            }
        }
        int total = root.optInt("count", items.size());
        boolean hasMore = page * PAGE_SIZE < total && !items.isEmpty();
        return new FolderPage(sortFolderItems(items), hasMore, "", page + 1);
    }

    // ---- Network Operations ----

    static FolderPage listFolder(
            Context ctx, String driveKey, String folderId, String driveId, int page, String cursor)
            throws IOException {
        String key = driveKey == null ? "" : driveKey.trim().toLowerCase(Locale.ROOT);
        String cred = resolveDriveCredentialReadOnly(ctx, key);
        if (cred.isEmpty()) {
            throw new AuthExpiredException(key, driveDisplayName(key) + "尚未登录或未获取到凭据");
        }
        switch (key) {
            case "quark":
                return listQuarkFolder(cred, folderId, page);
            case "uc":
                return listUcFolder(cred, folderId, page);
            case "ali":
                return listAliFolder(ctx, cred, folderId, driveId, cursor);
            case "baidu":
                return listBaiduFolder(cred, folderId, page);
            case "115":
                return list115Folder(cred, folderId, page);
            default:
                throw new IOException("暂不支持直连浏览该网盘：" + driveDisplayName(key));
        }
    }

    private static FolderPage listQuarkFolder(String cookie, String folderId, int page)
            throws IOException {
        String pdir = folderId == null || folderId.trim().isEmpty() ? "0" : folderId.trim();
        int safePage = Math.max(1, page);
        String url =
                QUARK_API_BASE
                        + "/1/clouddrive/file/sort?pr=ucpro&fr=pc&uc_param_str=&pdir_fid="
                        + enc(pdir)
                        + "&_page="
                        + safePage
                        + "&_size="
                        + PAGE_SIZE
                        + "&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,file_name:asc";
        Map<String, String> headers = quarkHeaders(cookie);
        HttpRes res = httpGet(url, headers);
        if (res.code == 401 || res.code == 403) {
            throw new AuthExpiredException("quark", "夸克网盘登录已过期，请重新扫码登录");
        }
        return parseQuarkListJson(res.body, safePage);
    }

    private static FolderPage listUcFolder(String cookie, String folderId, int page)
            throws IOException {
        String pdir = folderId == null || folderId.trim().isEmpty() ? "0" : folderId.trim();
        int safePage = Math.max(1, page);
        String url =
                UC_API_BASE
                        + "/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid="
                        + enc(pdir)
                        + "&_page="
                        + safePage
                        + "&_size="
                        + PAGE_SIZE
                        + "&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,file_name:asc";
        Map<String, String> headers = ucHeaders(cookie);
        HttpRes res = httpGet(url, headers);
        if (res.code == 401 || res.code == 403) {
            throw new AuthExpiredException("uc", "UC 网盘登录已过期，请重新扫码登录");
        }
        return parseUcListJson(res.body, safePage);
    }

    private static FolderPage listAliFolder(
            Context ctx, String refreshToken, String folderId, String driveId, String cursor)
            throws IOException {
        AliSession session = ensureAliSession(ctx, refreshToken, false);
        String targetFolder =
                folderId == null || folderId.trim().isEmpty() ? "root" : folderId.trim();
        if (ALI_VIRTUAL_DRIVES_ROOT.equals(targetFolder)
                || ("root".equals(targetFolder)
                        && (driveId == null || driveId.trim().isEmpty())
                        && session.hasDualDrives())) {
            List<DriveItem> roots = new ArrayList<>();
            roots.add(
                    new DriveItem(
                            "ali",
                            "root",
                            "资源库",
                            true,
                            0L,
                            "",
                            "",
                            "",
                            session.resourceDriveId,
                            0L));
            roots.add(
                    new DriveItem(
                            "ali",
                            "root",
                            "备份盘",
                            true,
                            0L,
                            "",
                            "",
                            "",
                            session.defaultDriveId,
                            0L));
            return new FolderPage(roots, false, "", 1);
        }
        String resolvedDriveId =
                driveId != null && !driveId.trim().isEmpty()
                        ? driveId.trim()
                        : session.primaryDriveId();
        try {
            return executeAliList(session, resolvedDriveId, targetFolder, cursor);
        } catch (AuthExpiredException retry) {
            AliSession refreshed = ensureAliSession(ctx, refreshToken, true);
            String rd =
                    driveId != null && !driveId.trim().isEmpty()
                            ? driveId.trim()
                            : refreshed.primaryDriveId();
            return executeAliList(refreshed, rd, targetFolder, cursor);
        }
    }

    private static FolderPage executeAliList(
            AliSession session, String driveId, String parentFileId, String cursor)
            throws IOException {
        JSONObject req = new JSONObject();
        try {
            req.put("drive_id", driveId);
            req.put("parent_file_id", parentFileId);
            req.put("limit", PAGE_SIZE);
            req.put("order_by", "name");
            req.put("order_direction", "ASC");
            if (cursor != null && !cursor.trim().isEmpty()) {
                req.put("marker", cursor.trim());
            }
        } catch (JSONException ignored) {
        }
        HttpRes res =
                httpPostJson(
                        ALI_API_BASE + "/adrive/v3/file/list",
                        aliHeaders(session.accessToken),
                        req);
        if (res.code == 401) {
            throw new AuthExpiredException("ali", "阿里云盘登录已失效，请重新扫码");
        }
        return parseAliListJson(res.body, driveId);
    }

    private static FolderPage listBaiduFolder(String cookie, String folderPath, int page)
            throws IOException {
        String dir = folderPath == null || folderPath.trim().isEmpty() ? "/" : folderPath.trim();
        int safePage = Math.max(1, page);
        String url =
                BAIDU_API_BASE
                        + "/api/list?dir="
                        + enc(dir)
                        + "&order=name&desc=0&num="
                        + PAGE_SIZE
                        + "&page="
                        + safePage
                        + "&web=1&showempty=0";
        HttpRes res = httpGet(url, baiduWebHeaders(cookie));
        if (res.code == 401 || res.code == 403) {
            throw new AuthExpiredException("baidu", "百度网盘登录已过期，请重新扫码登录");
        }
        return parseBaiduListJson(res.body, safePage);
    }

    private static FolderPage list115Folder(String cookie, String cid, int page)
            throws IOException {
        String safeCid = cid == null || cid.trim().isEmpty() ? "0" : cid.trim();
        int safePage = Math.max(1, page);
        int offset = (safePage - 1) * PAGE_SIZE;
        String url =
                PAN115_API_BASE
                        + "/files?aid=1&cid="
                        + enc(safeCid)
                        + "&o=file_name&asc=1&offset="
                        + offset
                        + "&show_dir=1&limit="
                        + PAGE_SIZE
                        + "&snap=0&record_open_time=1&format=json";
        HttpRes res = httpGet(url, pan115Headers(cookie));
        if (res.code == 401 || res.code == 403) {
            throw new AuthExpiredException("115", "115 网盘登录已过期，请重新扫码登录");
        }
        return parse115ListJson(res.body, safePage);
    }

    // ---- Playback Resolution ----

    static String resolvePlayableJson(Context ctx, DriveItem item, List<DriveItem> siblingSubs)
            throws Exception {
        if (item == null) throw new IOException("无效的网盘文件");
        String cred = resolveDriveCredentialReadOnly(ctx, item.driveKey);
        if (cred.isEmpty()) {
            throw new AuthExpiredException(
                    item.driveKey, driveDisplayName(item.driveKey) + "尚未登录或凭据已清除");
        }
        JSONObject result;
        switch (item.driveKey) {
            case "quark":
                result = resolveQuarkPlayback(ctx, cred, item);
                break;
            case "uc":
                result = resolveUcPlayback(ctx, cred, item);
                break;
            case "ali":
                result = resolveAliPlayback(ctx, cred, item);
                break;
            case "baidu":
                result = resolveBaiduPlayback(ctx, cred, item);
                break;
            case "115":
                result = resolve115Playback(ctx, cred, item);
                break;
            default:
                throw new IOException("暂不支持直接播放该网盘：" + driveDisplayName(item.driveKey));
        }
        if (siblingSubs != null && !siblingSubs.isEmpty()) {
            JSONArray subsArr = resolveSiblingSubtitleArray(ctx, cred, item.driveKey, siblingSubs);
            if (subsArr.length() > 0) {
                result.put("subs", subsArr);
            }
        }
        return result.toString();
    }

    private static String normalizeCloudStreamUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String trimmed = rawUrl.trim();
        if (trimmed.regionMatches(true, 0, "http://", 0, 7)) {
            return "https://" + trimmed.substring(7);
        }
        return trimmed;
    }

    private static JSONObject resolveQuarkPlayback(Context ctx, String cookie, DriveItem item)
            throws IOException, JSONException {
        final Context appCtx = ctx == null ? null : ctx.getApplicationContext();
        String effectiveCookie = TvCloudShareResolver.refreshedQuarkCookie(appCtx, cookie);
        if (effectiveCookie.isEmpty()) effectiveCookie = cookie;
        Map<String, String> cookieJar =
                new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(effectiveCookie));
        List<String> urlPairs = new ArrayList<>();
        // 1. Original download URL (4K/original quality, proxied via lease with Set-Cookie __puus
        //    capture and automatic 412/403 re-sign refresh)
        String dlUrl = normalizeCloudStreamUrl(fetchQuarkDownloadUrl(cookieJar, item.id));
        Map<String, String> mediaHeaders =
                quarkMediaHeaders(TvCloudShareResolver.formatCookieMap(cookieJar));
        if (!dlUrl.isEmpty()) {
            final String fid = item.id;
            final String fallbackCookie = effectiveCookie;
            TvCloudShareResolver.LeaseRefresher refresher =
                    () -> {
                        String latest =
                                appCtx != null
                                        ? resolveDriveCredentialReadOnly(appCtx, "quark")
                                        : fallbackCookie;
                        if (latest.isEmpty()) latest = fallbackCookie;
                        String rotated = TvCloudShareResolver.refreshedQuarkCookie(appCtx, latest);
                        if (!rotated.isEmpty()) latest = rotated;
                        Map<String, String> freshJar =
                                new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(latest));
                        try {
                            String freshDl =
                                    normalizeCloudStreamUrl(fetchQuarkDownloadUrl(freshJar, fid));
                            if (freshDl.isEmpty()) return null;
                            return new TvCloudShareResolver.RefreshedLease(
                                    freshDl,
                                    quarkMediaHeaders(
                                            TvCloudShareResolver.formatCookieMap(freshJar)));
                        } catch (JSONException e) {
                            throw new IOException(e);
                        }
                    };
            String leased =
                    TvCloudShareResolver.registerLease(
                            dlUrl, mediaHeaders, ".quark.cn", () -> true, refresher);
            urlPairs.add("原画");
            urlPairs.add(leased);
        }
        // 2. Transcoded playback variants
        try {
            JSONObject req =
                    new JSONObject()
                            .put("fid", item.id)
                            .put("resolutions", "normal,low,high,super,2k,4k")
                            .put("supports", "fmp4,m3u8");
            Map<String, String> playJar = new LinkedHashMap<>(cookieJar);
            HttpRes res =
                    httpPostJson(
                            QUARK_API_BASE + "/1/clouddrive/file/v2/play?pr=ucpro&fr=pc",
                            quarkHeaders(TvCloudShareResolver.formatCookieMap(playJar)),
                            req,
                            playJar);
            Map<String, String> playMediaHeaders =
                    quarkMediaHeaders(TvCloudShareResolver.formatCookieMap(playJar));
            JSONObject root = parseJsonSafe(res.body);
            JSONObject data = root != null ? root.optJSONObject("data") : null;
            JSONArray vlist = data != null ? data.optJSONArray("video_list") : null;
            if (vlist != null) {
                List<JSONObject> sorted = new ArrayList<>();
                for (int i = 0; i < vlist.length(); i++) {
                    JSONObject v = vlist.optJSONObject(i);
                    if (v != null && v.optJSONObject("video_info") != null) sorted.add(v);
                }
                Collections.sort(
                        sorted,
                        (a, b) ->
                                Integer.compare(
                                        b.optJSONObject("video_info").optInt("height", 0),
                                        a.optJSONObject("video_info").optInt("height", 0)));
                for (JSONObject v : sorted) {
                    JSONObject vi = v.optJSONObject("video_info");
                    String u = vi != null ? normalizeCloudStreamUrl(vi.optString("url", "")) : "";
                    if (u.isEmpty()) continue;
                    String label =
                            resolutionLabel(v.optString("resolution", ""), vi.optInt("height", 0));
                    final String targetRes = v.optString("resolution", "");
                    final String fidForPlay = item.id;
                    final String fallbackForPlay = effectiveCookie;
                    TvCloudShareResolver.LeaseRefresher playRefresher =
                            () -> {
                                String latest =
                                        appCtx != null
                                                ? resolveDriveCredentialReadOnly(appCtx, "quark")
                                                : fallbackForPlay;
                                if (latest.isEmpty()) latest = fallbackForPlay;
                                String rotated =
                                        TvCloudShareResolver.refreshedQuarkCookie(appCtx, latest);
                                if (!rotated.isEmpty()) latest = rotated;
                                Map<String, String> freshPlayJar =
                                        new LinkedHashMap<>(
                                                TvCloudShareResolver.parseCookieMap(latest));
                                try {
                                    JSONObject rReq =
                                            new JSONObject()
                                                    .put("fid", fidForPlay)
                                                    .put(
                                                            "resolutions",
                                                            "normal,low,high,super,2k,4k")
                                                    .put("supports", "fmp4,m3u8");
                                    HttpRes rRes =
                                            httpPostJson(
                                                    QUARK_API_BASE
                                                            + "/1/clouddrive/file/v2/play?pr=ucpro&fr=pc",
                                                    quarkHeaders(
                                                            TvCloudShareResolver.formatCookieMap(
                                                                    freshPlayJar)),
                                                    rReq,
                                                    freshPlayJar);
                                    JSONObject rRoot = parseJsonSafe(rRes.body);
                                    JSONObject rData =
                                            rRoot != null ? rRoot.optJSONObject("data") : null;
                                    JSONArray rVlist =
                                            rData != null ? rData.optJSONArray("video_list") : null;
                                    if (rVlist == null) return null;
                                    String freshU = "";
                                    for (int idx = 0; idx < rVlist.length(); idx++) {
                                        JSONObject cv = rVlist.optJSONObject(idx);
                                        JSONObject cvi =
                                                cv != null ? cv.optJSONObject("video_info") : null;
                                        String cu =
                                                cvi != null
                                                        ? normalizeCloudStreamUrl(
                                                                cvi.optString("url", ""))
                                                        : "";
                                        if (cu.isEmpty() || cu.contains(".m3u8")) continue;
                                        if (targetRes.equalsIgnoreCase(
                                                cv.optString("resolution", ""))) {
                                            freshU = cu;
                                            break;
                                        }
                                        if (freshU.isEmpty()) freshU = cu;
                                    }
                                    if (freshU.isEmpty()) return null;
                                    return new TvCloudShareResolver.RefreshedLease(
                                            freshU,
                                            quarkMediaHeaders(
                                                    TvCloudShareResolver.formatCookieMap(
                                                            freshPlayJar)));
                                } catch (JSONException je) {
                                    throw new IOException(je);
                                }
                            };
                    String leased =
                            u.contains(".m3u8")
                                    ? u
                                    : TvCloudShareResolver.registerLease(
                                            u,
                                            playMediaHeaders,
                                            ".quark.cn",
                                            () -> true,
                                            playRefresher);
                    urlPairs.add(label);
                    urlPairs.add(leased);
                }
            }
            if (mediaHeaders.isEmpty() || !playJar.isEmpty()) {
                mediaHeaders = playMediaHeaders;
            }
        } catch (Throwable ignored) {
        }
        if (urlPairs.isEmpty()) {
            throw new IOException("无法获取夸克网盘播放地址，请检查账号登录状态");
        }
        return buildPlayerJson(urlPairs, mediaHeaders);
    }

    private static String fetchQuarkDownloadUrl(Map<String, String> cookieJar, String fid)
            throws IOException, JSONException {
        JSONObject req = new JSONObject().put("fids", new JSONArray().put(fid));
        HttpRes res =
                httpPostJson(
                        QUARK_API_BASE + "/1/clouddrive/file/download?pr=ucpro&fr=pc",
                        quarkHeaders(TvCloudShareResolver.formatCookieMap(cookieJar)),
                        req,
                        cookieJar);
        if (res.code == 401 || res.code == 403) {
            throw new AuthExpiredException("quark", "夸克网盘登录已过期，请重新扫码");
        }
        JSONObject root = parseJsonSafe(res.body);
        if (root == null) return "";
        JSONArray data = root.optJSONArray("data");
        if (data != null && data.length() > 0) {
            JSONObject first = data.optJSONObject(0);
            if (first != null) return first.optString("download_url", "").trim();
        }
        return "";
    }

    private static JSONObject resolveUcPlayback(Context ctx, String cookie, DriveItem item)
            throws IOException, JSONException {
        List<String> urlPairs = new ArrayList<>();
        final Context appCtx = ctx == null ? null : ctx.getApplicationContext();

        // 1. Automatic UC TV dual-mode acceleration when uc_tv token is present!
        String ucTvCred = resolveDriveCredentialReadOnly(ctx, "uc_tv");
        if (!ucTvCred.isEmpty()) {
            try {
                Map<String, String> tvHeaders = new LinkedHashMap<>();
                tvHeaders.put("User-Agent", TvUcTvOpenApi.TV_UA);
                JSONObject dlPayload = TvUcTvOpenApi.requestTvFile("download", item.id, ucTvCred);
                String tvDl =
                        normalizeCloudStreamUrl(
                                TvUcTvOpenApi.extractDownloadUrl(dlPayload, item.size));
                JSONObject streamPayload =
                        TvUcTvOpenApi.requestTvFile("streaming", item.id, ucTvCred);
                List<TvUcTvOpenApi.StreamVariant> variants =
                        TvUcTvOpenApi.extractStreamingVariants(streamPayload);
                if (!tvDl.isEmpty()) {
                    final String fid = item.id;
                    final long fSize = item.size;
                    final String fallbackTvCred = ucTvCred;
                    TvCloudShareResolver.LeaseRefresher tvRefresher =
                            () -> {
                                String latestTv =
                                        appCtx != null
                                                ? resolveDriveCredentialReadOnly(appCtx, "uc_tv")
                                                : fallbackTvCred;
                                if (latestTv.isEmpty()) latestTv = fallbackTvCred;
                                try {
                                    JSONObject freshPayload =
                                            TvUcTvOpenApi.requestTvFile("download", fid, latestTv);
                                    String freshUrl =
                                            normalizeCloudStreamUrl(
                                                    TvUcTvOpenApi.extractDownloadUrl(
                                                            freshPayload, fSize));
                                    if (freshUrl.isEmpty()) return null;
                                    Map<String, String> h = new LinkedHashMap<>();
                                    h.put("User-Agent", TvUcTvOpenApi.TV_UA);
                                    return new TvCloudShareResolver.RefreshedLease(freshUrl, h);
                                } catch (Exception e) {
                                    throw new IOException(e);
                                }
                            };
                    String leased =
                            TvCloudShareResolver.registerLease(
                                    tvDl, tvHeaders, ".uc.cn", () -> true, tvRefresher);
                    urlPairs.add("TV原画加速");
                    urlPairs.add(leased);
                }
                for (TvUcTvOpenApi.StreamVariant sv : variants) {
                    if (sv == null || sv.url == null || sv.url.trim().isEmpty()) continue;
                    String label =
                            sv.label != null && !sv.label.isEmpty()
                                    ? ("TV·" + sv.label)
                                    : resolutionLabel("", sv.height);
                    urlPairs.add(label);
                    urlPairs.add(sv.url.trim());
                }
                if (!urlPairs.isEmpty()) {
                    return buildPlayerJson(urlPairs, tvHeaders);
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Standard UC Web original download + transcoded streams (refresh __puus first!)
        String warmedUc = TvCloudShareResolver.refreshedUcCookie(cookie);
        if (warmedUc == null || warmedUc.isEmpty()) warmedUc = cookie;
        Map<String, String> cookieJar =
                new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(warmedUc));
        String dlUrl = normalizeCloudStreamUrl(fetchUcDownloadUrl(cookieJar, item.id));
        Map<String, String> mediaHeaders =
                ucMediaHeaders(TvCloudShareResolver.formatCookieMap(cookieJar));
        if (!dlUrl.isEmpty()) {
            final String fid = item.id;
            final String fallbackCookie = cookie;
            TvCloudShareResolver.LeaseRefresher refresher =
                    () -> {
                        String latest =
                                appCtx != null
                                        ? resolveDriveCredentialReadOnly(appCtx, "uc")
                                        : fallbackCookie;
                        if (latest.isEmpty()) latest = fallbackCookie;
                        String freshWarmed = TvCloudShareResolver.refreshedUcCookie(latest);
                        if (freshWarmed == null || freshWarmed.isEmpty()) freshWarmed = latest;
                        Map<String, String> freshJar =
                                new LinkedHashMap<>(
                                        TvCloudShareResolver.parseCookieMap(freshWarmed));
                        try {
                            String freshDl =
                                    normalizeCloudStreamUrl(fetchUcDownloadUrl(freshJar, fid));
                            if (freshDl.isEmpty()) return null;
                            return new TvCloudShareResolver.RefreshedLease(
                                    freshDl,
                                    ucMediaHeaders(TvCloudShareResolver.formatCookieMap(freshJar)));
                        } catch (JSONException e) {
                            throw new IOException(e);
                        }
                    };
            String leased =
                    TvCloudShareResolver.registerLease(
                            dlUrl, mediaHeaders, ".uc.cn", () -> true, refresher);
            urlPairs.add("原画");
            urlPairs.add(leased);
        }
        try {
            JSONObject req =
                    new JSONObject()
                            .put("fid", item.id)
                            .put("resolutions", "normal,low,high,super,2k,4k")
                            .put("supports", "fmp4,m3u8");
            Map<String, String> playJar = new LinkedHashMap<>(cookieJar);
            HttpRes res =
                    httpPostJson(
                            UC_API_BASE + "/1/clouddrive/file/v2/play?pr=UCBrowser&fr=pc",
                            ucHeaders(TvCloudShareResolver.formatCookieMap(playJar)),
                            req,
                            playJar);
            Map<String, String> playMediaHeaders =
                    ucMediaHeaders(TvCloudShareResolver.formatCookieMap(playJar));
            JSONObject root = parseJsonSafe(res.body);
            JSONObject data = root != null ? root.optJSONObject("data") : null;
            JSONArray vlist = data != null ? data.optJSONArray("video_list") : null;
            if (vlist != null) {
                for (int i = 0; i < vlist.length(); i++) {
                    JSONObject v = vlist.optJSONObject(i);
                    JSONObject vi = v != null ? v.optJSONObject("video_info") : null;
                    String u = vi != null ? normalizeCloudStreamUrl(vi.optString("url", "")) : "";
                    if (u.isEmpty()) continue;
                    urlPairs.add(
                            resolutionLabel(v.optString("resolution", ""), vi.optInt("height", 0)));
                    urlPairs.add(
                            u.contains(".m3u8")
                                    ? u
                                    : TvCloudShareResolver.registerLease(
                                            u, playMediaHeaders, ".uc.cn", () -> true));
                }
            }
            if (!playJar.isEmpty()) mediaHeaders = playMediaHeaders;
        } catch (Throwable ignored) {
        }
        if (urlPairs.isEmpty()) {
            throw new IOException("无法获取 UC 网盘播放地址，请检查账号登录状态");
        }
        return buildPlayerJson(urlPairs, mediaHeaders);
    }

    private static String fetchUcDownloadUrl(Map<String, String> cookieJar, String fid)
            throws IOException, JSONException {
        JSONObject req = new JSONObject().put("fids", new JSONArray().put(fid));
        HttpRes res =
                httpPostJson(
                        UC_API_BASE + "/1/clouddrive/file/download?pr=UCBrowser&fr=pc",
                        ucHeaders(TvCloudShareResolver.formatCookieMap(cookieJar)),
                        req,
                        cookieJar);
        if (res.code == 401 || res.code == 403) {
            throw new AuthExpiredException("uc", "UC 网盘登录已过期，请重新扫码");
        }
        JSONObject root = parseJsonSafe(res.body);
        if (root == null) return "";
        JSONArray data = root.optJSONArray("data");
        if (data != null && data.length() > 0) {
            JSONObject first = data.optJSONObject(0);
            if (first != null) return first.optString("download_url", "").trim();
        }
        return "";
    }

    private static JSONObject resolveAliPlayback(Context ctx, String refreshToken, DriveItem item)
            throws IOException, JSONException {
        AliSession session = ensureAliSession(ctx, refreshToken, false);
        String driveId = !item.driveId.isEmpty() ? item.driveId : session.primaryDriveId();
        Map<String, String> mediaHeaders = new LinkedHashMap<>();
        mediaHeaders.put("Referer", ALI_REFERER);
        mediaHeaders.put("User-Agent", BAIDU_WEB_UA);
        List<String> urlPairs = new ArrayList<>();
        final Context appCtx = ctx == null ? null : ctx.getApplicationContext();

        // 1. Original download URL (wrapped with lease refresh for expired/412/403 OSS links)
        String dlUrl = "";
        try {
            dlUrl = normalizeCloudStreamUrl(fetchAliDownloadUrl(session, driveId, item.id));
        } catch (AuthExpiredException retry) {
            session = ensureAliSession(ctx, refreshToken, true);
            dlUrl = normalizeCloudStreamUrl(fetchAliDownloadUrl(session, driveId, item.id));
        }
        if (!dlUrl.isEmpty()) {
            final String fid = item.id;
            final String did = driveId;
            final String fallbackRt = refreshToken;
            TvCloudShareResolver.LeaseRefresher aliRefresher =
                    () -> {
                        String latestRt =
                                appCtx != null
                                        ? resolveDriveCredentialReadOnly(appCtx, "ali")
                                        : fallbackRt;
                        if (latestRt.isEmpty()) latestRt = fallbackRt;
                        try {
                            AliSession freshSess = ensureAliSession(appCtx, latestRt, true);
                            String effDid = !did.isEmpty() ? did : freshSess.primaryDriveId();
                            String freshDl =
                                    normalizeCloudStreamUrl(
                                            fetchAliDownloadUrl(freshSess, effDid, fid));
                            if (freshDl.isEmpty()) return null;
                            return new TvCloudShareResolver.RefreshedLease(freshDl, mediaHeaders);
                        } catch (JSONException e) {
                            throw new IOException(e);
                        }
                    };
            urlPairs.add("原画");
            urlPairs.add(
                    TvCloudShareResolver.registerLease(
                            dlUrl, mediaHeaders, "", () -> true, aliRefresher));
        }

        // 2. Transcoded preview streams (HLS fallback)
        try {
            JSONObject req =
                    new JSONObject()
                            .put("drive_id", driveId)
                            .put("file_id", item.id)
                            .put("category", "live_transcoding")
                            .put("template_id", "");
            HttpRes res =
                    httpPostJson(
                            ALI_API_BASE + "/v2/file/get_video_preview_play_info",
                            aliHeaders(session.accessToken),
                            req);
            JSONObject root = parseJsonSafe(res.body);
            JSONObject info = root != null ? root.optJSONObject("video_preview_play_info") : null;
            JSONArray tasks = info != null ? info.optJSONArray("live_transcoding_task_list") : null;
            if (tasks != null) {
                for (int i = tasks.length() - 1; i >= 0; i--) {
                    JSONObject t = tasks.optJSONObject(i);
                    if (t == null) continue;
                    String u = t.optString("url", "").trim();
                    if (u.isEmpty()) continue;
                    String tid = t.optString("template_id", "");
                    urlPairs.add(tid.isEmpty() ? "转码" : tid);
                    urlPairs.add(u);
                }
            }
        } catch (Throwable ignored) {
        }
        if (urlPairs.isEmpty()) {
            throw new IOException("无法获取阿里云盘播放地址，请重新扫码授权");
        }
        return buildPlayerJson(urlPairs, mediaHeaders);
    }

    private static String fetchAliDownloadUrl(AliSession session, String driveId, String fileId)
            throws IOException, JSONException {
        JSONObject req =
                new JSONObject()
                        .put("drive_id", driveId)
                        .put("file_id", fileId)
                        .put("expire_sec", 14400);
        HttpRes res =
                httpPostJson(
                        ALI_API_BASE + "/v2/file/get_download_url",
                        aliHeaders(session.accessToken),
                        req);
        if (res.code == 401) {
            throw new AuthExpiredException("ali", "阿里云盘授权已过期");
        }
        JSONObject root = parseJsonSafe(res.body);
        return root == null ? "" : root.optString("url", "").trim();
    }

    private static JSONObject resolveBaiduPlayback(Context ctx, String cookie, DriveItem item)
            throws IOException, JSONException {
        String path = !item.path.isEmpty() ? item.path : item.id;
        if (path.isEmpty()) throw new IOException("百度网盘文件路径为空");
        Map<String, String> cookieJar =
                new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(cookie));
        String dlink = normalizeCloudStreamUrl(fetchBaiduDownloadUrl(cookieJar, path));
        Map<String, String> streamHeaders =
                baiduMediaHeaders(TvCloudShareResolver.formatCookieMap(cookieJar));
        List<String> urlPairs = new ArrayList<>();
        final Context appCtx = ctx == null ? null : ctx.getApplicationContext();

        if (!dlink.isEmpty()) {
            final String fallbackCookie = cookie;
            TvCloudShareResolver.LeaseRefresher baiduRefresher =
                    () -> {
                        String latest =
                                appCtx != null
                                        ? resolveDriveCredentialReadOnly(appCtx, "baidu")
                                        : fallbackCookie;
                        if (latest.isEmpty()) latest = fallbackCookie;
                        Map<String, String> freshJar =
                                new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(latest));
                        String freshDlink =
                                normalizeCloudStreamUrl(fetchBaiduDownloadUrl(freshJar, path));
                        if (freshDlink.isEmpty()) return null;
                        return new TvCloudShareResolver.RefreshedLease(
                                freshDlink,
                                baiduMediaHeaders(TvCloudShareResolver.formatCookieMap(freshJar)));
                    };
            String leased =
                    TvCloudShareResolver.registerLease(
                            dlink, streamHeaders, ".baidu.com", () -> true, baiduRefresher);
            urlPairs.add("原画");
            urlPairs.add(leased);
        }
        // HLS streaming fallback
        String m3u8 = BAIDU_API_BASE + "/api/streaming?path=" + enc(path) + "&type=M3U8_AUTO_1080";
        urlPairs.add("1080P 转码");
        urlPairs.add(m3u8);
        return buildPlayerJson(urlPairs, streamHeaders);
    }

    private static String fetchBaiduDownloadUrl(Map<String, String> cookieJar, String path)
            throws IOException {
        String target = new JSONArray().put(path).toString();
        String metaUrl = BAIDU_API_BASE + "/api/filemetas?target=" + enc(target) + "&dlink=1&web=1";
        HttpRes res =
                httpGet(
                        metaUrl,
                        baiduWebHeaders(TvCloudShareResolver.formatCookieMap(cookieJar)),
                        cookieJar);
        JSONObject root = parseJsonSafe(res.body);
        if (root != null) {
            int errno = root.optInt("errno", 0);
            if (errno == -6 || errno == 111) {
                throw new AuthExpiredException("baidu", "百度网盘登录已失效，请重新扫码");
            }
            JSONArray info = root.optJSONArray("info");
            if (info != null && info.length() > 0) {
                JSONObject first = info.optJSONObject(0);
                String dlink = first != null ? first.optString("dlink", "").trim() : "";
                if (!dlink.isEmpty()) return dlink;
            }
        }
        return BAIDU_PCS_BASE + "/rest/2.0/pcs/file?method=download&path=" + enc(path);
    }

    private static JSONObject resolve115Playback(Context ctx, String cookie, DriveItem item)
            throws IOException, JSONException {
        String pc = item.pickCode;
        if (pc.isEmpty()) throw new IOException("115 网盘文件缺少 pickcode");
        Map<String, String> cookieJar =
                new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(cookie));
        String url = PAN115_API_BASE + "/files/video?pickcode=" + enc(pc) + "&share_id=0&local=1";
        HttpRes res =
                httpGet(
                        url,
                        pan115Headers(TvCloudShareResolver.formatCookieMap(cookieJar)),
                        cookieJar);
        if (res.code == 401 || res.code == 403) {
            throw new AuthExpiredException("115", "115 网盘登录已过期，请重新扫码");
        }
        JSONObject root = parseJsonSafe(res.body);
        if (root == null) throw new IOException("115 网盘视频接口响应异常");
        String videoUrl = normalizeCloudStreamUrl(root.optString("video_url", ""));
        Map<String, String> mediaHeaders =
                pan115MediaHeaders(TvCloudShareResolver.formatCookieMap(cookieJar));
        List<String> urlPairs = new ArrayList<>();
        final Context appCtx = ctx == null ? null : ctx.getApplicationContext();
        if (!videoUrl.isEmpty()) {
            final String fallbackCookie = cookie;
            TvCloudShareResolver.LeaseRefresher pan115Refresher =
                    () -> {
                        String latest =
                                appCtx != null
                                        ? resolveDriveCredentialReadOnly(appCtx, "115")
                                        : fallbackCookie;
                        if (latest.isEmpty()) latest = fallbackCookie;
                        Map<String, String> freshJar =
                                new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(latest));
                        HttpRes freshRes =
                                httpGet(
                                        url,
                                        pan115Headers(
                                                TvCloudShareResolver.formatCookieMap(freshJar)),
                                        freshJar);
                        JSONObject freshRoot = parseJsonSafe(freshRes.body);
                        String freshUrl =
                                freshRoot == null
                                        ? ""
                                        : normalizeCloudStreamUrl(
                                                freshRoot.optString("video_url", ""));
                        if (freshUrl.isEmpty()) return null;
                        return new TvCloudShareResolver.RefreshedLease(
                                freshUrl,
                                pan115MediaHeaders(TvCloudShareResolver.formatCookieMap(freshJar)));
                    };
            urlPairs.add("在线原画");
            urlPairs.add(
                    videoUrl.contains(".m3u8")
                            ? videoUrl
                            : TvCloudShareResolver.registerLease(
                                    videoUrl,
                                    mediaHeaders,
                                    ".115.com",
                                    () -> true,
                                    pan115Refresher));
        }
        if (urlPairs.isEmpty()) {
            String msg = root.optString("msg", root.optString("error", ""));
            throw new IOException(msg.isEmpty() ? "115 网盘暂未返回可播放流地址" : msg);
        }
        return buildPlayerJson(urlPairs, mediaHeaders);
    }

    private static JSONArray resolveSiblingSubtitleArray(
            Context ctx, String cred, String driveKey, List<DriveItem> subs) {
        JSONArray out = new JSONArray();
        int limit = Math.min(4, subs.size());
        for (int i = 0; i < limit; i++) {
            DriveItem sub = subs.get(i);
            if (sub == null) continue;
            try {
                String subUrl = "";
                if ("quark".equals(driveKey)) {
                    Map<String, String> subJar =
                            new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(cred));
                    String raw = normalizeCloudStreamUrl(fetchQuarkDownloadUrl(subJar, sub.id));
                    if (!raw.isEmpty()) {
                        subUrl =
                                TvCloudShareResolver.registerLease(
                                        raw,
                                        quarkMediaHeaders(
                                                TvCloudShareResolver.formatCookieMap(subJar)),
                                        ".quark.cn",
                                        () -> true);
                    }
                } else if ("uc".equals(driveKey)) {
                    String warmed = TvCloudShareResolver.refreshedUcCookie(cred);
                    if (warmed == null || warmed.isEmpty()) warmed = cred;
                    Map<String, String> subJar =
                            new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(warmed));
                    String raw = normalizeCloudStreamUrl(fetchUcDownloadUrl(subJar, sub.id));
                    if (!raw.isEmpty()) {
                        subUrl =
                                TvCloudShareResolver.registerLease(
                                        raw,
                                        ucMediaHeaders(
                                                TvCloudShareResolver.formatCookieMap(subJar)),
                                        ".uc.cn",
                                        () -> true);
                    }
                } else if ("ali".equals(driveKey)) {
                    AliSession session = ensureAliSession(ctx, cred, false);
                    String did = !sub.driveId.isEmpty() ? sub.driveId : session.primaryDriveId();
                    subUrl = normalizeCloudStreamUrl(fetchAliDownloadUrl(session, did, sub.id));
                } else if ("baidu".equals(driveKey) && !sub.path.isEmpty()) {
                    Map<String, String> subJar =
                            new LinkedHashMap<>(TvCloudShareResolver.parseCookieMap(cred));
                    String raw = normalizeCloudStreamUrl(fetchBaiduDownloadUrl(subJar, sub.path));
                    if (!raw.isEmpty()) {
                        subUrl =
                                TvCloudShareResolver.registerLease(
                                        raw,
                                        baiduMediaHeaders(
                                                TvCloudShareResolver.formatCookieMap(subJar)),
                                        ".baidu.com",
                                        () -> true);
                    }
                }
                if (!subUrl.isEmpty()) {
                    JSONObject so = new JSONObject();
                    so.put("name", sub.name);
                    so.put("url", subUrl);
                    so.put("format", subtitleMime(sub.name));
                    out.put(so);
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static String subtitleMime(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ass") || lower.endsWith(".ssa")) return "text/x-ssa";
        if (lower.endsWith(".vtt")) return "text/vtt";
        return "application/x-subrip";
    }

    private static JSONObject buildPlayerJson(List<String> urlPairs, Map<String, String> headers)
            throws JSONException {
        JSONObject out = new JSONObject();
        out.put("parse", 0);
        if (urlPairs.size() == 2) {
            out.put("url", urlPairs.get(1));
        } else {
            JSONArray arr = new JSONArray();
            for (String p : urlPairs) arr.put(p);
            out.put("url", arr);
        }
        if (headers != null && !headers.isEmpty()) {
            JSONObject h = new JSONObject();
            for (Map.Entry<String, String> e : headers.entrySet()) {
                h.put(e.getKey(), e.getValue());
            }
            out.put("header", h);
        }
        return out;
    }

    private static String resolutionLabel(String raw, int height) {
        if (height >= 2000) return "4K";
        if (height >= 1400) return "2K";
        if (height >= 1000) return "1080P";
        if (height >= 700) return "720P";
        String r = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if ("4k".equals(r)) return "4K";
        if ("2k".equals(r)) return "2K";
        if ("super".equals(r)) return "超清";
        if ("high".equals(r)) return "高清";
        return "流畅";
    }

    private static AliSession ensureAliSession(Context ctx, String rawCred, boolean forceRefresh)
            throws IOException {
        String rt = extractAliRefreshToken(rawCred);
        if (rt.isEmpty()) {
            throw new AuthExpiredException("ali", "阿里云盘 Refresh Token 无效，请重新扫码登录");
        }
        if (!forceRefresh) {
            AliSession cached = ALI_SESSION_CACHE.get(rt);
            if (cached != null && cached.isValid()) return cached;
        }
        JSONObject req = new JSONObject();
        try {
            req.put("grant_type", "refresh_token");
            req.put("refresh_token", rt);
        } catch (JSONException ignored) {
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", BAIDU_WEB_UA);
        headers.put("Referer", ALI_REFERER);
        HttpRes res = httpPostJson(ALI_AUTH_TOKEN_URL, headers, req);
        JSONObject root = parseJsonSafe(res.body);
        if (res.code == 400 || res.code == 401 || root == null) {
            throw new AuthExpiredException("ali", "阿里云盘授权已失效，请重新扫码登录");
        }
        String access = root.optString("access_token", "").trim();
        if (access.isEmpty()) {
            throw new AuthExpiredException("ali", "阿里云盘授权已失效，请重新扫码登录");
        }
        String nextRt = root.optString("refresh_token", rt).trim();
        if (nextRt.isEmpty()) nextRt = rt;
        String defaultDrive = root.optString("default_drive_id", "").trim();
        String resourceDrive = root.optString("resource_drive_id", "").trim();
        long expiresIn = Math.max(600L, root.optLong("expires_in", 7200L));
        AliSession session =
                new AliSession(
                        access,
                        nextRt,
                        defaultDrive,
                        resourceDrive,
                        System.currentTimeMillis() + expiresIn * 1000L);
        ALI_SESSION_CACHE.put(rt, session);
        ALI_SESSION_CACHE.put(nextRt, session);
        // Persist rotated refresh_token in-place WITHOUT revoking existing source grants!
        if (!nextRt.equals(rt) && ctx instanceof MainActivity) {
            try {
                if (NetdiskCookieSync.hasVaultCredential(ctx, "ali")) {
                    NetdiskCookieSync.rotateDirectDriveCredential(
                            (MainActivity) ctx, "ali", nextRt);
                }
            } catch (Throwable ignored) {
            }
        }
        return session;
    }

    static String extractAliRefreshToken(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("{")) {
            JSONObject obj = parseJsonSafe(s);
            if (obj != null) {
                String rt = obj.optString("refresh_token", "").trim();
                if (!rt.isEmpty()) return rt;
            }
        }
        return s;
    }

    // ---- HTTP Helpers ----

    private static Map<String, String> quarkHeaders(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", cookie);
        h.put("Referer", QUARK_REFERER);
        h.put("User-Agent", QUARK_UA);
        h.put("Accept", "application/json, text/plain, */*");
        return h;
    }

    private static Map<String, String> ucHeaders(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", cookie);
        h.put("Referer", UC_ORIGIN + "/");
        h.put("Origin", UC_ORIGIN);
        h.put("User-Agent", UC_UA);
        h.put("Accept", "application/json, text/plain, */*");
        return h;
    }

    private static Map<String, String> aliHeaders(String accessToken) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Bearer " + accessToken);
        h.put("Referer", ALI_REFERER);
        h.put("User-Agent", BAIDU_WEB_UA);
        h.put("Accept", "application/json");
        return h;
    }

    private static Map<String, String> baiduWebHeaders(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", cookie);
        h.put("Referer", BAIDU_REFERER);
        h.put("User-Agent", BAIDU_WEB_UA);
        h.put("Accept", "application/json, text/plain, */*");
        return h;
    }

    private static Map<String, String> pan115Headers(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", cookie);
        h.put("Referer", PAN115_REFERER);
        h.put("User-Agent", PAN115_UA);
        h.put("Accept", "application/json, text/plain, */*");
        return h;
    }

    static Map<String, String> quarkMediaHeaders(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);
        h.put("Referer", QUARK_REFERER);
        h.put("User-Agent", QUARK_UA);
        return h;
    }

    static Map<String, String> ucMediaHeaders(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);
        h.put("Referer", UC_ORIGIN + "/");
        h.put("User-Agent", UC_UA);
        return h;
    }

    static Map<String, String> baiduMediaHeaders(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);
        h.put("User-Agent", BAIDU_STREAM_UA);
        h.put("Referer", BAIDU_REFERER);
        return h;
    }

    static Map<String, String> pan115MediaHeaders(String cookie) {
        Map<String, String> h = new LinkedHashMap<>();
        if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);
        h.put("Referer", PAN115_REFERER);
        h.put("User-Agent", PAN115_UA);
        return h;
    }

    private static HttpRes httpGet(String urlStr, Map<String, String> headers) throws IOException {
        return httpGet(urlStr, headers, null);
    }

    private static HttpRes httpGet(
            String urlStr, Map<String, String> headers, Map<String, String> cookieJar)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        try {
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = conn.getResponseCode();
            if (cookieJar != null) {
                TvCloudShareResolver.mergeSetCookieHeaders(conn, cookieJar);
            }
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readBoundedString(in);
            return new HttpRes(code, body, conn.getHeaderField("Location"));
        } finally {
            conn.disconnect();
        }
    }

    private static HttpRes httpPostJson(
            String urlStr, Map<String, String> headers, JSONObject jsonBody) throws IOException {
        return httpPostJson(urlStr, headers, jsonBody, null);
    }

    private static HttpRes httpPostJson(
            String urlStr,
            Map<String, String> headers,
            JSONObject jsonBody,
            Map<String, String> cookieJar)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            byte[] payload =
                    (jsonBody == null ? "{}" : jsonBody.toString())
                            .getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            int code = conn.getResponseCode();
            if (cookieJar != null) {
                TvCloudShareResolver.mergeSetCookieHeaders(conn, cookieJar);
            }
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readBoundedString(in);
            return new HttpRes(code, body, conn.getHeaderField("Location"));
        } finally {
            conn.disconnect();
        }
    }

    private static String readBoundedString(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream is = in;
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = is.read(buf)) >= 0) {
                if (total + read > MAX_RESPONSE_BYTES) {
                    out.write(buf, 0, MAX_RESPONSE_BYTES - total);
                    break;
                }
                out.write(buf, 0, read);
                total += read;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String enc(String val) {
        try {
            return URLEncoder.encode(val == null ? "" : val, "UTF-8");
        } catch (Exception ignored) {
            return val == null ? "" : val;
        }
    }

    private static JSONObject parseJsonSafe(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONObject(raw.trim());
        } catch (JSONException ignored) {
            return null;
        }
    }

    // ---- Virtual SourceEngine so playback/detail/history work seamlessly ----

    static final class Engine implements SourceEngine {
        private final Context ctx;
        private final Cms.Site site;

        Engine(Context ctx, Cms.Site site) {
            this.ctx = ctx;
            this.site = site;
        }

        @Override
        public String home() {
            return "{\"class\":[],\"list\":[]}";
        }

        @Override
        public String category(String categoryId, int page) {
            return "{\"list\":[]}";
        }

        @Override
        public String detail(String videoId) throws Exception {
            Cms.Video cached = videoId == null ? null : VIDEO_CACHE.get(videoId);
            if (cached != null) {
                JSONObject item = new JSONObject();
                item.put("vod_id", cached.id);
                item.put("vod_name", cached.title);
                item.put("vod_pic", cached.poster);
                item.put("vod_remarks", cached.remarks);
                StringBuilder from = new StringBuilder();
                StringBuilder urls = new StringBuilder();
                for (int i = 0; i < cached.lines.size(); i++) {
                    Cms.Line ln = cached.lines.get(i);
                    if (i > 0) {
                        from.append("$$$");
                        urls.append("$$$");
                    }
                    from.append(ln.name);
                    for (int j = 0; j < ln.episodes.size(); j++) {
                        Cms.Episode ep = ln.episodes.get(j);
                        if (j > 0) urls.append('#');
                        urls.append(ep.name).append('$').append(ep.url);
                    }
                }
                item.put("vod_play_from", from.toString());
                item.put("vod_play_url", urls.toString());
                return new JSONObject().put("list", new JSONArray().put(item)).toString();
            }
            return "{\"list\":[]}";
        }

        @Override
        public String search(String keyword, int page) {
            return "{\"list\":[]}";
        }

        @Override
        public boolean requiresExternalRuntime() {
            return false;
        }

        @Override
        public String player(String flag, String id) throws Exception {
            if (ctx instanceof MainActivity) {
                try {
                    MainActivity act = (MainActivity) ctx;
                    act.ensureProxy(act.config);
                } catch (Throwable ignored) {
                }
            }
            List<DriveItem> subs = new ArrayList<>();
            DriveItem item = decodeEpisodePayload(id, subs);
            if (item == null) {
                throw new IOException("无法解析网盘文件播放参数");
            }
            return resolvePlayableJson(ctx, item, subs);
        }
    }
}
