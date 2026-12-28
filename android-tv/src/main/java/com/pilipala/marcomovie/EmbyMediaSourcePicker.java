package com.pilipala.marcomovie;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-JVM Emby multi-MediaSource parser, parameter formatter, and series line grouper for Android
 * TV.
 *
 * <p>Handles real-world Emby/Jellyfin libraries including movies with multiple versions, TV series
 * with homogeneous or heterogeneous/out-of-order episode {@code MediaSources}, and STRM cloud
 * libraries where {@code MediaStreams} may be empty until playback starts.
 */
final class EmbyMediaSourcePicker {
    private static final Pattern EPISODE_NOISE =
            Pattern.compile(
                    "(?i)(?:^|[\\s._\\-\\[\\(])(?:s\\d{1,2}\\s*e\\d{1,4}(?:[-~]e?\\d{1,4})?|ep?\\s*\\d{1,4}|第\\s*\\d{1,4}\\s*[集话話期])(?=$|[\\s._\\-\\]\\)])");
    private static final Pattern RES_4K =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(2160p?|4k|uhd)(?=$|[^a-z0-9])");
    private static final Pattern RES_8K =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(4320p?|8k)(?=$|[^a-z0-9])");
    private static final Pattern RES_2K =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(1440p?|2k|qhd)(?=$|[^a-z0-9])");
    private static final Pattern RES_1080 =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(1080[pi]?|fhd)(?=$|[^a-z0-9])");
    private static final Pattern RES_720 =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(720p?)(?=$|[^a-z0-9])");
    private static final Pattern RES_480 =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(480p?|576[pi]?)(?=$|[^a-z0-9])");
    private static final Pattern FPS_TEXT =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(120|60|50)\\s*fps(?=$|[^a-z0-9])");
    private static final Pattern BITDEPTH_10 =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(10\\s*bit|hi10p?)(?=$|[^a-z0-9])");
    private static final Pattern EDITION_REMUX =
            Pattern.compile("(?i)(?:^|[^a-z0-9])remux(?=$|[^a-z0-9])");
    private static final Pattern EDITION_BLURAY =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(blu-?ray|bdrip|bdmv|原盘|藍光原盤|蓝光)(?=$|[^a-z0-9])");
    private static final Pattern EDITION_WEBDL =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(web-?dl|webrip)(?=$|[^a-z0-9])");
    private static final Pattern EDITION_HDTV =
            Pattern.compile("(?i)(?:^|[^a-z0-9])hdtv(?=$|[^a-z0-9])");
    private static final Pattern INNER_EXT =
            Pattern.compile(
                    "(?i)\\.(mkv|mp4|m4v|ts|m2ts|mov|webm|avi|iso|flv|wmv|rmvb)(?:\\.strm)?$");
    private static final Pattern SEASON_EP_ALLOW_ZERO =
            Pattern.compile(
                    "(?i)(?:^|[^a-z0-9])s0*(\\d{1,2})\\s*[._\\-\\s]*e(?:p)?\\.?\\s*0*(\\d{1,4})(?:$|[^a-z0-9])");

    private EmbyMediaSourcePicker() {}

    static final class SourceVariant {
        final String itemId;
        final String sourceId;
        final String streamUrl;
        final String rawName;
        final String parentHint;
        final String resTag;
        final String hdrTag;
        final String videoCodec;
        final String fpsTag;
        final String bitDepthTag;
        final String audioTag;
        final String audioLangTag;
        final String container;
        final String editionTag;
        final long bitrateBps;
        final long sizeBytes;
        final boolean isDolbyVisionP5;
        String displayLabel;

        SourceVariant(
                String itemId,
                String sourceId,
                String streamUrl,
                String rawName,
                String parentHint,
                String resTag,
                String hdrTag,
                String videoCodec,
                String fpsTag,
                String bitDepthTag,
                String audioTag,
                String audioLangTag,
                String container,
                String editionTag,
                long bitrateBps,
                long sizeBytes,
                boolean isDolbyVisionP5) {
            this.itemId = itemId;
            this.sourceId = sourceId;
            this.streamUrl = streamUrl;
            this.rawName = rawName;
            this.parentHint = parentHint;
            this.resTag = resTag;
            this.hdrTag = hdrTag;
            this.videoCodec = videoCodec;
            this.fpsTag = fpsTag;
            this.bitDepthTag = bitDepthTag;
            this.audioTag = audioTag;
            this.audioLangTag = audioLangTag;
            this.container = container;
            this.editionTag = editionTag;
            this.bitrateBps = bitrateBps;
            this.sizeBytes = sizeBytes;
            this.isDolbyVisionP5 = isDolbyVisionP5;
            this.displayLabel = "";
        }

        String normalizedHdrBucket() {
            if (hdrTag.isEmpty()) return "";
            String u = hdrTag.toUpperCase(Locale.ROOT);
            if (u.contains("DOVI P5")) return "DOVI_P5";
            if (u.contains("DOVI+HDR10")) return "DOVI_HDR10";
            if (u.contains("DOVI+HLG")) return "DOVI_HLG";
            if (u.contains("DOVI")) return "DOVI";
            if (u.contains("HDR10+")) return "HDR10P";
            if (u.contains("HDR10")) return "HDR10";
            if (u.contains("HLG")) return "HLG";
            if (u.contains("HDR")) return "HDR";
            if (u.contains("SDR")) return "";
            return u;
        }

        String baseGroupKey() {
            StringBuilder sb = new StringBuilder();
            sb.append(resTag)
                    .append('|')
                    .append(normalizedHdrBucket())
                    .append('|')
                    .append(videoCodec)
                    .append('|')
                    .append(fpsTag)
                    .append('|')
                    .append(container)
                    .append('|')
                    .append(editionTag.toLowerCase(Locale.ROOT));
            if (!audioLangTag.isEmpty()) {
                sb.append("|lang:").append(audioLangTag);
            }
            String key = sb.toString();
            if (key.replace("|", "").isEmpty() && !parentHint.isEmpty()) {
                return "dir:" + parentHint.toLowerCase(Locale.ROOT);
            }
            return key;
        }
    }

    static final class EpisodeRecord {
        final String itemId;
        final String episodeLabel;
        final List<SourceVariant> variants;

        EpisodeRecord(String itemId, String episodeLabel, List<SourceVariant> variants) {
            this.itemId = itemId;
            this.episodeLabel = episodeLabel;
            this.variants = variants;
        }
    }

    static final class BuiltLine {
        final String name;
        final List<String> encodedEpisodes;

        BuiltLine(String name, List<String> encodedEpisodes) {
            this.name = name;
            this.encodedEpisodes = encodedEpisodes;
        }
    }

    static String sanitizeDelimiterToken(String raw) {
        if (raw == null) return "";
        return raw.replace("$$$", "·")
                .replace('#', '＃')
                .replace('$', '＄')
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
    }

    static String formatEpisodeLabel(JSONObject item) {
        String label = sanitizeDelimiterToken(item != null ? item.optString("Name", "正片") : "正片");
        if (label.isEmpty()) label = "正片";
        if (item != null && item.has("ParentIndexNumber") && item.has("IndexNumber")) {
            int season = item.optInt("ParentIndexNumber", -1);
            int ep = item.optInt("IndexNumber", -1);
            if (season >= 0 && ep >= 0) {
                label = "S" + season + "E" + ep + " " + label;
            }
        }
        return label;
    }

    static String buildStreamUrl(String baseUrl, String itemId, String sourceId) {
        String cleanBase = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
        String cleanItem = itemId == null ? "" : itemId.trim();
        String cleanSource =
                sourceId == null || sourceId.trim().isEmpty() ? cleanItem : sourceId.trim();
        String encodedSource = cleanSource;
        try {
            encodedSource = URLEncoder.encode(cleanSource, "UTF-8");
        } catch (Exception ignored) {
        }
        return cleanBase
                + "/Videos/"
                + cleanItem
                + "/stream?Static=true&MediaSourceId="
                + encodedSource;
    }

    /** Extracts all playable MediaSources of an Emby item/episode with rich parameter metadata. */
    static List<SourceVariant> extractVariants(JSONObject item, String baseUrl) {
        if (item == null) return Collections.emptyList();
        String itemId = item.optString("Id", "").trim();
        if (itemId.isEmpty()) return Collections.emptyList();
        String itemTitle = item.optString("Name", "").trim();
        JSONArray sources = item.optJSONArray("MediaSources");
        if (sources == null || sources.length() == 0) {
            SourceVariant fallback =
                    new SourceVariant(
                            itemId,
                            itemId,
                            buildStreamUrl(baseUrl, itemId, itemId),
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            0L,
                            0L,
                            false);
            fallback.displayLabel = "默认版本";
            return Collections.singletonList(fallback);
        }

        List<JSONObject> playable = new ArrayList<>();
        List<JSONObject> allValid = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject src = sources.optJSONObject(i);
            if (src == null) continue;
            String sid = src.optString("Id", "").trim();
            if (sid.isEmpty()) sid = itemId + "#" + i;
            if (!seenIds.add(sid)) continue;
            allValid.add(src);
            if (!src.optBoolean("RequiresOpening", false)) {
                playable.add(src);
            }
        }
        List<JSONObject> chosen = playable.isEmpty() ? allValid : playable;
        if (chosen.isEmpty()) {
            SourceVariant fallback =
                    new SourceVariant(
                            itemId,
                            itemId,
                            buildStreamUrl(baseUrl, itemId, itemId),
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            "",
                            0L,
                            0L,
                            false);
            fallback.displayLabel = "默认版本";
            return Collections.singletonList(fallback);
        }

        List<SourceVariant> variants = new ArrayList<>(chosen.size());
        JSONArray itemStreams = chosen.size() == 1 ? item.optJSONArray("MediaStreams") : null;
        for (int i = 0; i < chosen.size(); i++) {
            variants.add(
                    parseSourceVariant(itemId, itemTitle, chosen.get(i), itemStreams, baseUrl));
        }
        assignVariantDisplayLabels(variants);
        return variants;
    }

    private static SourceVariant parseSourceVariant(
            String itemId,
            String itemTitle,
            JSONObject src,
            JSONArray fallbackStreams,
            String baseUrl) {
        String sourceId = src.optString("Id", "").trim();
        if (sourceId.isEmpty()) sourceId = itemId;
        String rawName = src.optString("Name", "").trim();
        String rawPath = src.optString("Path", "").trim();
        String parentHint = extractDistinguishingFolder(rawPath, itemTitle);
        String textProbe = (rawName + " " + rawPath).trim();

        JSONArray streams = src.optJSONArray("MediaStreams");
        if ((streams == null || streams.length() == 0)
                && fallbackStreams != null
                && fallbackStreams.length() > 0) {
            streams = fallbackStreams;
        }
        JSONObject videoStream = null;
        JSONObject bestAudio = null;
        int bestAudioScore = -1;
        long sumStreamBitrate = 0L;
        if (streams != null) {
            for (int i = 0; i < streams.length(); i++) {
                JSONObject st = streams.optJSONObject(i);
                if (st == null || st.optBoolean("IsExternal", false)) continue;
                String type = st.optString("Type", "").trim();
                if ("Video".equalsIgnoreCase(type)) {
                    if (videoStream == null && !st.optBoolean("IsAttachedPic", false)) {
                        videoStream = st;
                        long vb = st.optLong("BitRate", 0L);
                        if (vb > 0) sumStreamBitrate += vb;
                    }
                } else if ("Audio".equalsIgnoreCase(type)) {
                    int score = scoreAudioStream(st);
                    if (score > bestAudioScore) {
                        bestAudioScore = score;
                        bestAudio = st;
                    }
                    if (st.optBoolean("IsDefault", false)) {
                        long ab = st.optLong("BitRate", 0L);
                        if (ab > 0) sumStreamBitrate += ab;
                    }
                }
            }
        }

        String resTag = extractResolutionTag(videoStream, textProbe);
        boolean isDv5 = EmbyEngine.isEmbyVideoStreamDolbyVisionProfile5(videoStream);
        String hdrTag = extractHdrTag(videoStream, textProbe, isDv5);
        String videoCodec = extractVideoCodecTag(videoStream, textProbe);
        String fpsTag = extractFpsTag(videoStream, textProbe);
        String bitDepthTag = extractBitDepthTag(videoStream, textProbe);
        String audioTag = extractAudioTag(bestAudio, textProbe);
        String audioLangTag = extractAudioLangTag(bestAudio, rawName, parentHint);
        String container = extractContainerTag(src.optString("Container", ""), rawName, rawPath);
        String editionTag = extractEditionTag(rawName, rawPath, parentHint, itemTitle);
        long bitrate = src.optLong("Bitrate", 0L);
        if (bitrate <= 0L) bitrate = sumStreamBitrate;
        long size = src.optLong("Size", 0L);

        return new SourceVariant(
                itemId,
                sourceId,
                buildStreamUrl(baseUrl, itemId, sourceId),
                rawName,
                parentHint,
                resTag,
                hdrTag,
                videoCodec,
                fpsTag,
                bitDepthTag,
                audioTag,
                audioLangTag,
                container,
                editionTag,
                bitrate,
                size,
                isDv5);
    }

    private static int scoreAudioStream(JSONObject st) {
        int score = st.optBoolean("IsDefault", false) ? 200 : 100;
        String codec = st.optString("Codec", "").trim().toLowerCase(Locale.ROOT);
        String profile = st.optString("Profile", "").trim().toLowerCase(Locale.ROOT);
        String title =
                st.optString("DisplayTitle", st.optString("Title", "")).toLowerCase(Locale.ROOT);
        if (profile.contains("atmos") || title.contains("atmos")) score += 60;
        if (profile.contains("dts:x") || title.contains("dts:x")) score += 55;
        if ("truehd".equals(codec) || "mlp".equals(codec)) score += 50;
        else if ("dts".equals(codec) || "dca".equals(codec)) score += 45;
        else if ("flac".equals(codec) || codec.startsWith("pcm")) score += 40;
        else if ("eac3".equals(codec)) score += 35;
        else if ("ac3".equals(codec)) score += 25;
        else if ("aac".equals(codec)) score += 15;
        score += Math.min(16, st.optInt("Channels", 0));
        return score;
    }

    static String extractResolutionTag(JSONObject videoStream, String textProbe) {
        if (videoStream != null) {
            int w = videoStream.optInt("Width", 0);
            int h = videoStream.optInt("Height", 0);
            if (w >= 7000 || h >= 4000) return "8K";
            if (w >= 3600 || h >= 2000) return "4K";
            if (w >= 2400 || h >= 1350) return "2K";
            if (w >= 1800 || h >= 1000) return "1080P";
            if (w >= 1150 || h >= 680) return "720P";
            if (w >= 640 || h >= 440) return "480P";
            if (w > 0 && h > 0) return w + "×" + h;
        }
        if (textProbe != null && !textProbe.isEmpty()) {
            if (RES_8K.matcher(textProbe).find()) return "8K";
            if (RES_4K.matcher(textProbe).find()) return "4K";
            if (RES_2K.matcher(textProbe).find()) return "2K";
            if (RES_1080.matcher(textProbe).find()) return "1080P";
            if (RES_720.matcher(textProbe).find()) return "720P";
            if (RES_480.matcher(textProbe).find()) return "480P";
        }
        return "";
    }

    static String extractHdrTag(JSONObject videoStream, String textProbe, boolean isDv5) {
        if (videoStream != null) {
            int dvProfile = videoStream.optInt("DvProfile", -1);
            if (dvProfile < 0) dvProfile = videoStream.optInt("DolbyVisionProfile", -1);
            if (dvProfile < 0) dvProfile = videoStream.optInt("VideoDoViProfile", -1);
            int compatId = videoStream.optInt("DvBlSignalCompatibilityId", -1);
            String rangeType =
                    videoStream.optString("VideoRangeType", "").trim().toUpperCase(Locale.ROOT);
            String range = videoStream.optString("VideoRange", "").trim().toUpperCase(Locale.ROOT);
            String extSub =
                    videoStream
                            .optString("ExtendedVideoSubType", "")
                            .trim()
                            .toUpperCase(Locale.ROOT);
            String extType =
                    videoStream.optString("ExtendedVideoType", "").trim().toUpperCase(Locale.ROOT);
            String transfer =
                    videoStream.optString("ColorTransfer", "").trim().toLowerCase(Locale.ROOT);
            String disp =
                    (videoStream.optString("VideoDoViTitle", "")
                                    + " "
                                    + videoStream.optString("DisplayTitle", ""))
                            .toUpperCase(Locale.ROOT);

            boolean hasDv =
                    isDv5
                            || dvProfile > 0
                            || rangeType.contains("DOVI")
                            || rangeType.contains("DOLBY")
                            || range.contains("DOVI")
                            || range.contains("DOLBY")
                            || extType.contains("DOLBY")
                            || extSub.contains("DOVI")
                            || disp.contains("DOLBY VISION")
                            || disp.contains("DOVI");
            if (hasDv) {
                if (isDv5 || dvProfile == 5) return "DoVi P5";
                if (rangeType.contains("HDR10+") || disp.contains("HDR10+")) return "DoVi+HDR10+";
                if (rangeType.contains("HDR10")
                        || compatId == 1
                        || transfer.contains("smpte2084")
                        || disp.contains("HDR10")) {
                    return "DoVi+HDR10";
                }
                if (rangeType.contains("HLG")
                        || compatId == 4
                        || transfer.contains("arib-std-b67")) {
                    return "DoVi+HLG";
                }
                return "DoVi";
            }
            if (rangeType.contains("HDR10+")
                    || rangeType.contains("HDR10PLUS")
                    || extType.contains("HDR10PLUS")
                    || extSub.contains("HDR10PLUS")
                    || disp.contains("HDR10+")) {
                return "HDR10+";
            }
            if (rangeType.contains("HDR10")
                    || extType.contains("HDR10")
                    || transfer.contains("smpte2084")
                    || disp.contains("HDR10")) {
                return "HDR10";
            }
            if (rangeType.contains("HLG")
                    || extType.contains("HLG")
                    || transfer.contains("arib-std-b67")
                    || disp.contains("HLG")) {
                return "HLG";
            }
            if (rangeType.contains("HDR") || range.contains("HDR")) return "HDR";
            if ("SDR".equals(rangeType) || "SDR".equals(range)) return "SDR";
        }
        if (textProbe != null && !textProbe.isEmpty()) {
            String upper = textProbe.toUpperCase(Locale.ROOT);
            boolean hasDv =
                    upper.contains("DOVI")
                            || upper.contains("DOLBY VISION")
                            || upper.contains("杜比视界")
                            || upper.contains("杜比視界")
                            || upper.matches(".*(?:^|[^A-Z0-9])DV(?:$|[^A-Z0-9]).*");
            boolean hasHdr10Plus = upper.contains("HDR10+") || upper.contains("HDR10PLUS");
            boolean hasHdr10 = upper.contains("HDR10");
            boolean hasHlg = upper.matches(".*(?:^|[^A-Z0-9])HLG(?:$|[^A-Z0-9]).*");
            boolean hasHdr = upper.matches(".*(?:^|[^A-Z0-9])HDR(?:$|[^A-Z0-9]).*");
            boolean hasSdr = upper.matches(".*(?:^|[^A-Z0-9])SDR(?:$|[^A-Z0-9]).*");
            if (hasDv) {
                if (hasHdr10Plus) return "DoVi+HDR10+";
                if (hasHdr10 || hasHdr) return "DoVi+HDR10";
                if (hasHlg) return "DoVi+HLG";
                return "DoVi";
            }
            if (hasHdr10Plus) return "HDR10+";
            if (hasHdr10) return "HDR10";
            if (hasHlg) return "HLG";
            if (hasHdr) return "HDR";
            if (hasSdr) return "SDR";
        }
        return "";
    }

    static String extractVideoCodecTag(JSONObject videoStream, String textProbe) {
        String raw = videoStream != null ? videoStream.optString("Codec", "").trim() : "";
        if (!raw.isEmpty()) {
            String l = raw.toLowerCase(Locale.ROOT);
            if ("hevc".equals(l) || "h265".equals(l) || "h.265".equals(l)) return "HEVC";
            if ("h264".equals(l) || "avc".equals(l) || "h.264".equals(l)) return "H264";
            if ("av1".equals(l) || "av01".equals(l)) return "AV1";
            if ("vp9".equals(l)) return "VP9";
            if ("vc1".equals(l)) return "VC1";
            if ("mpeg2video".equals(l)) return "MPEG2";
            if ("mpeg4".equals(l)) return "MPEG4";
            return raw.toUpperCase(Locale.ROOT);
        }
        if (textProbe != null && !textProbe.isEmpty()) {
            String u = textProbe.toUpperCase(Locale.ROOT);
            if (u.contains("HEVC")
                    || u.contains("H265")
                    || u.contains("H.265")
                    || u.contains("X265")) {
                return "HEVC";
            }
            if (u.matches(".*(?:^|[^A-Z0-9])AV1(?:$|[^A-Z0-9]).*")) return "AV1";
            if (u.contains("H264")
                    || u.contains("H.264")
                    || u.contains("X264")
                    || u.matches(".*(?:^|[^A-Z0-9])AVC(?:$|[^A-Z0-9]).*")) {
                return "H264";
            }
            if (u.contains("VP9")) return "VP9";
        }
        return "";
    }

    private static String extractFpsTag(JSONObject videoStream, String textProbe) {
        if (videoStream != null) {
            double fps = videoStream.optDouble("RealFrameRate", 0.0);
            if (fps <= 0.0) fps = videoStream.optDouble("AverageFrameRate", 0.0);
            if (fps >= 115.0) return "120fps";
            if (fps >= 57.0) return "60fps";
            if (fps >= 48.0) return "50fps";
        }
        if (textProbe != null && !textProbe.isEmpty()) {
            Matcher m = FPS_TEXT.matcher(textProbe);
            if (m.find()) return m.group(1) + "fps";
        }
        return "";
    }

    private static String extractBitDepthTag(JSONObject videoStream, String textProbe) {
        if (videoStream != null && videoStream.optInt("BitDepth", 0) >= 10) {
            return "10bit";
        }
        if (textProbe != null && BITDEPTH_10.matcher(textProbe).find()) {
            return "10bit";
        }
        return "";
    }

    static String extractAudioTag(JSONObject audioStream, String textProbe) {
        if (audioStream != null) {
            String codec = audioStream.optString("Codec", "").trim().toLowerCase(Locale.ROOT);
            String profile = audioStream.optString("Profile", "").trim().toLowerCase(Locale.ROOT);
            String disp =
                    audioStream
                            .optString("DisplayTitle", audioStream.optString("Title", ""))
                            .toLowerCase(Locale.ROOT);
            int ch = audioStream.optInt("Channels", 0);
            String chStr = ch >= 8 ? "7.1" : (ch >= 6 ? "5.1" : (ch == 2 ? "2.0" : ""));
            boolean atmos = profile.contains("atmos") || disp.contains("atmos");
            String name = "";
            if ("truehd".equals(codec) || "mlp".equals(codec)) {
                name = atmos ? "TrueHD Atmos" : "TrueHD";
            } else if ("dts".equals(codec) || "dca".equals(codec)) {
                if (profile.contains("dts:x") || disp.contains("dts:x")) name = "DTS:X";
                else if (profile.contains("ma") || disp.contains("dts-hd ma")) name = "DTS-HD MA";
                else if (profile.contains("hd") || disp.contains("dts-hd")) name = "DTS-HD";
                else name = "DTS";
            } else if ("eac3".equals(codec)) {
                name = atmos ? "DDP Atmos" : "DDP";
            } else if ("ac3".equals(codec)) {
                name = "AC3";
            } else if ("flac".equals(codec)) {
                name = "FLAC";
            } else if ("aac".equals(codec)) {
                name = "AAC";
            } else if ("opus".equals(codec)) {
                name = "Opus";
            } else if (codec.startsWith("pcm")) {
                name = "PCM";
            } else if (!codec.isEmpty()) {
                name = codec.toUpperCase(Locale.ROOT);
            }
            if (!name.isEmpty()) {
                return (!chStr.isEmpty() && !name.contains("Atmos") && !name.contains("DTS:X"))
                        ? (name + " " + chStr)
                        : name;
            }
        }
        if (textProbe != null && !textProbe.isEmpty()) {
            String u = textProbe.toUpperCase(Locale.ROOT);
            if (u.contains("TRUEHD") && u.contains("ATMOS")) return "TrueHD Atmos";
            if (u.contains("TRUEHD")) return "TrueHD";
            if (u.contains("DTS-HD MA") || u.contains("DTS-HD.MA")) return "DTS-HD MA";
            if (u.contains("DTS:X") || u.contains("DTS-X")) return "DTS:X";
            if (u.contains("ATMOS")) return "Atmos";
            if (u.contains("DDP") || u.contains("DD+") || u.contains("EAC3")) return "DDP";
            if (u.contains("FLAC")) return "FLAC";
            if (u.matches(".*(?:^|[^A-Z0-9])DTS(?:$|[^A-Z0-9]).*")) return "DTS";
            if (u.matches(".*(?:^|[^A-Z0-9])AC3(?:$|[^A-Z0-9]).*")) return "AC3";
            if (u.matches(".*(?:^|[^A-Z0-9])AAC(?:$|[^A-Z0-9]).*")) return "AAC";
        }
        return "";
    }

    private static String extractAudioLangTag(
            JSONObject audioStream, String rawName, String parentHint) {
        String combined = (rawName + " " + parentHint);
        if (combined.contains("国粤双语") || combined.contains("國粵雙語")) return "国粤双语";
        if (combined.contains("国英双语") || combined.contains("國英雙語")) return "国英双语";
        if (combined.contains("国语") || combined.contains("國語") || combined.contains("国配")) {
            return "国语";
        }
        if (combined.contains("粤语") || combined.contains("粵語") || combined.contains("粤配")) {
            return "粤语";
        }
        if (audioStream != null) {
            String title =
                    (audioStream.optString("Title", "")
                                    + " "
                                    + audioStream.optString("DisplayTitle", ""))
                            .toLowerCase(Locale.ROOT);
            if (title.contains("cantonese") || title.contains("粤语") || title.contains("粵語")) {
                return "粤语";
            }
            if (title.contains("mandarin") || title.contains("国语") || title.contains("國語")) {
                return "国语";
            }
        }
        return "";
    }

    static String extractContainerTag(String rawContainer, String rawName, String rawPath) {
        String c = rawContainer == null ? "" : rawContainer.trim().toLowerCase(Locale.ROOT);
        if (!c.isEmpty() && !"strm".equals(c)) {
            if (c.contains("matroska") || c.equals("mkv")) return "MKV";
            if (c.contains("mp4") || c.equals("m4v")) return "MP4";
            if (c.contains("mpegts") || c.equals("ts")) return "TS";
            if (c.contains("m2ts")) return "M2TS";
            if (c.contains("webm")) return "WEBM";
            if (c.contains("avi")) return "AVI";
            if (c.contains("mov")) return "MOV";
            if (c.contains("flv")) return "FLV";
            if (c.contains("iso")) return "ISO";
            int comma = c.indexOf(',');
            String first = comma > 0 ? c.substring(0, comma).trim() : c;
            if (!first.isEmpty() && first.length() <= 6) return first.toUpperCase(Locale.ROOT);
        }
        for (String cand : new String[] {rawName, rawPath}) {
            if (cand == null || cand.isEmpty()) continue;
            Matcher m = INNER_EXT.matcher(cand.trim());
            if (m.find()) {
                String ext = m.group(1).toUpperCase(Locale.ROOT);
                return "M4V".equals(ext) ? "MP4" : ext;
            }
        }
        if ("strm".equals(c)) return "STRM";
        return "";
    }

    private static String extractDistinguishingFolder(String rawPath, String itemTitle) {
        if (rawPath == null || rawPath.trim().isEmpty()) return "";
        String norm = rawPath.replace('\\', '/').trim();
        int lastSlash = norm.lastIndexOf('/');
        if (lastSlash <= 0) return "";
        String parentPath = norm.substring(0, lastSlash);
        int prevSlash = parentPath.lastIndexOf('/');
        String folder =
                prevSlash >= 0 ? parentPath.substring(prevSlash + 1).trim() : parentPath.trim();
        if (folder.isEmpty() || folder.length() > 36) return "";
        String lower = folder.toLowerCase(Locale.ROOT);
        if (lower.matches("^season\\s*\\d{1,2}$")
                || lower.matches("^s\\d{1,2}$")
                || lower.matches("^第\\s*\\d{1,2}\\s*季$")
                || "specials".equals(lower)) {
            return "";
        }
        if (itemTitle != null
                && !itemTitle.isEmpty()
                && lower.equals(itemTitle.toLowerCase(Locale.ROOT))) {
            return "";
        }
        return sanitizeDelimiterToken(folder);
    }

    private static String extractEditionTag(
            String rawName, String rawPath, String parentHint, String itemTitle) {
        String probe = (rawName + " " + parentHint).trim();
        if (probe.isEmpty()) probe = rawPath == null ? "" : rawPath;
        if (EDITION_REMUX.matcher(probe).find()) return "REMUX";
        if (probe.contains("导演剪辑") || probe.contains("導演剪輯")) return "导演剪辑版";
        if (probe.contains("未删减") || probe.contains("未刪減") || probe.contains("无删减")) {
            return "未删减";
        }
        if (probe.contains("加长版") || probe.contains("加長版")) return "加长版";
        if (probe.contains("高码") || probe.contains("高碼")) return "高码版";
        if (EDITION_BLURAY.matcher(probe).find()) return "BluRay";
        if (EDITION_WEBDL.matcher(probe).find()) return "WEB-DL";
        if (EDITION_HDTV.matcher(probe).find()) return "HDTV";
        return "";
    }

    static String formatBitrate(long bps) {
        if (bps <= 0L) return "";
        double mbps = bps / 1_000_000.0;
        if (mbps >= 100.0) return String.format(Locale.US, "%.0fMbps", mbps);
        if (mbps >= 1.0) return String.format(Locale.US, "%.1fMbps", mbps);
        long kbps = Math.max(1L, Math.round(bps / 1000.0));
        return kbps + "kbps";
    }

    static String formatSize(long bytes) {
        if (bytes <= 0L) return "";
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) return String.format(Locale.US, "%.1fGB", gb);
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1.0) return String.format(Locale.US, "%.0fMB", mb);
        return "";
    }

    private static String compactServerNameHint(String rawName, String itemTitle) {
        if (rawName == null || rawName.trim().isEmpty()) return "";
        String s = rawName.trim();
        int dot = s.lastIndexOf('.');
        if (dot > 0 && s.length() - dot <= 6) {
            String ext = s.substring(dot + 1).toLowerCase(Locale.ROOT);
            if (ext.matches("mkv|mp4|m4v|ts|m2ts|mov|webm|avi|iso|flv|strm")) {
                s = s.substring(0, dot).trim();
            }
        }
        if (itemTitle != null && !itemTitle.isEmpty()) {
            String lowerS = s.toLowerCase(Locale.ROOT);
            String lowerT = itemTitle.toLowerCase(Locale.ROOT);
            if (lowerS.startsWith(lowerT)) {
                s = s.substring(itemTitle.length()).replaceFirst("^[\\s._\\-·:：]+", "").trim();
            }
        }
        s = EPISODE_NOISE.matcher(s).replaceAll(" ").replaceAll("[\\s._]+", " ").trim();
        s = sanitizeDelimiterToken(s);
        if (s.length() > 22) s = s.substring(0, 22).trim();
        return s;
    }

    /** Assigns clean, distinct, parameter-rich labels to all variants of a single item/episode. */
    private static void assignVariantDisplayLabels(List<SourceVariant> variants) {
        if (variants.isEmpty()) return;
        boolean anyHdr = false;
        boolean any8Bit = false;
        boolean any10Bit = false;
        for (SourceVariant v : variants) {
            if (!v.hdrTag.isEmpty() && !"SDR".equalsIgnoreCase(v.hdrTag)) anyHdr = true;
            if ("10bit".equals(v.bitDepthTag)) any10Bit = true;
            else any8Bit = true;
        }
        boolean showBitDepth = any10Bit && any8Bit;

        List<String> baseLabels = new ArrayList<>(variants.size());
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < variants.size(); i++) {
            SourceVariant v = variants.get(i);
            String label = buildSingleVariantLabel(v, anyHdr, showBitDepth, false, i);
            baseLabels.add(label);
            counts.put(label, counts.containsKey(label) ? counts.get(label) + 1 : 1);
        }

        // Disambiguate collisions using server Name / parent folder / index
        Map<String, Integer> seenFinal = new HashMap<>();
        for (int i = 0; i < variants.size(); i++) {
            SourceVariant v = variants.get(i);
            String label = baseLabels.get(i);
            if (counts.get(label) > 1) {
                label = buildSingleVariantLabel(v, anyHdr, showBitDepth, true, i);
            }
            int occ = seenFinal.containsKey(label) ? seenFinal.get(label) + 1 : 1;
            seenFinal.put(label, occ);
            if (occ > 1) {
                label = label + " (" + occ + ")";
            }
            v.displayLabel = sanitizeDelimiterToken(label);
        }
    }

    private static String buildSingleVariantLabel(
            SourceVariant v,
            boolean anyHdrInGroup,
            boolean showBitDepth,
            boolean includeHint,
            int index) {
        List<String> parts = new ArrayList<>();
        if (!v.resTag.isEmpty()) parts.add(v.resTag);
        if (!v.hdrTag.isEmpty()) {
            if (!"SDR".equalsIgnoreCase(v.hdrTag) || anyHdrInGroup) parts.add(v.hdrTag);
        } else if (anyHdrInGroup) {
            parts.add("SDR");
        }
        if (!v.editionTag.isEmpty()) parts.add(v.editionTag);
        if (!v.videoCodec.isEmpty()) parts.add(v.videoCodec);
        if (showBitDepth && !v.bitDepthTag.isEmpty()) parts.add(v.bitDepthTag);
        if (!v.fpsTag.isEmpty()) parts.add(v.fpsTag);
        if (!v.audioLangTag.isEmpty()) parts.add(v.audioLangTag);
        if (!v.audioTag.isEmpty()) parts.add(v.audioTag);
        if (!v.container.isEmpty()) parts.add(v.container);
        String br = formatBitrate(v.bitrateBps);
        if (!br.isEmpty()) parts.add(br);
        String sz = formatSize(v.sizeBytes);
        if (!sz.isEmpty()) parts.add(sz);

        if (parts.isEmpty() || includeHint) {
            String hint = compactServerNameHint(v.rawName, "");
            if (hint.isEmpty()) hint = v.parentHint;
            if (!hint.isEmpty() && !containsIgnoreCase(parts, hint)) {
                parts.add(hint);
            }
        }
        if (parts.isEmpty()) {
            return "版本 " + (index + 1);
        }
        return joinDot(parts);
    }

    private static boolean containsIgnoreCase(List<String> parts, String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        for (String p : parts) {
            if (p != null && p.toLowerCase(Locale.ROOT).contains(lower)) return true;
        }
        return false;
    }

    private static String joinDot(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(p.trim());
        }
        return sb.toString();
    }

    /**
     * Builds {@code vod_play_from} / {@code vod_play_url} lines for an Emby Movie or Series.
     *
     * <p>Single-version items preserve the exact legacy {@code "Emby"} line name. Multi-version
     * movies emit one line per {@code MediaSource}. Multi-version TV series group episode variants
     * by normalized parameter signature (robust to reversed or partial per-episode {@code
     * MediaSources} order) while ensuring zero playable variants are dropped.
     */
    static List<BuiltLine> buildDetailLines(boolean isSeries, List<EpisodeRecord> episodes) {
        if (episodes == null || episodes.isEmpty()) {
            return Collections.singletonList(new BuiltLine("Emby", Collections.emptyList()));
        }

        boolean hasAnyMultiVersion = false;
        for (EpisodeRecord ep : episodes) {
            if (ep != null && ep.variants != null && ep.variants.size() > 1) {
                hasAnyMultiVersion = true;
                break;
            }
        }

        // Backward-compatible single-version Emby line
        if (!hasAnyMultiVersion) {
            List<String> encoded = new ArrayList<>(episodes.size());
            for (EpisodeRecord ep : episodes) {
                if (ep == null || ep.variants == null || ep.variants.isEmpty()) continue;
                encoded.add(ep.episodeLabel + "$" + ep.variants.get(0).streamUrl);
            }
            return Collections.singletonList(new BuiltLine("Emby", encoded));
        }

        // Multi-version Movie / single video
        if (!isSeries && episodes.size() == 1) {
            EpisodeRecord movie = episodes.get(0);
            List<BuiltLine> out = new ArrayList<>(movie.variants.size());
            for (SourceVariant v : movie.variants) {
                String lineName =
                        v.displayLabel == null || v.displayLabel.isEmpty()
                                ? "Emby"
                                : v.displayLabel;
                out.add(
                        new BuiltLine(
                                sanitizeDelimiterToken(lineName),
                                Collections.singletonList(movie.episodeLabel + "$" + v.streamUrl)));
            }
            return out;
        }

        // Multi-version TV Series: unify grouping axes across the entire series first so partial
        // episodes (e.g., E1 has AAC+AC3 and E2 has only AAC) stay continuous in the same logical
        // line, reversed episode arrays align cleanly, and zero playable variants are dropped.
        final class Bucket {
            final String key;
            final String baseKey;
            final List<SourceVariant> samples = new ArrayList<>();
            final List<String> encodedEpisodes = new ArrayList<>();

            Bucket(String key, String baseKey) {
                this.key = key;
                this.baseKey = baseKey;
            }
        }

        boolean seriesHasAnyHdr = false;
        Set<String> collidingBaseKeys = new HashSet<>();
        Set<String> needsAudioAxis = new HashSet<>();
        Set<String> needsBitDepthAxis = new HashSet<>();
        Set<String> needsDirAxis = new HashSet<>();
        for (EpisodeRecord ep : episodes) {
            if (ep == null || ep.variants == null || ep.variants.isEmpty()) continue;
            Map<String, List<SourceVariant>> byBaseInEp = new HashMap<>();
            for (SourceVariant v : ep.variants) {
                if (!v.hdrTag.isEmpty() && !"SDR".equalsIgnoreCase(v.hdrTag)) {
                    seriesHasAnyHdr = true;
                }
                String bk = v.baseGroupKey();
                List<SourceVariant> grp = byBaseInEp.get(bk);
                if (grp == null) {
                    grp = new ArrayList<>();
                    byBaseInEp.put(bk, grp);
                }
                grp.add(v);
            }
            for (Map.Entry<String, List<SourceVariant>> entry : byBaseInEp.entrySet()) {
                List<SourceVariant> grp = entry.getValue();
                if (grp.size() <= 1) continue;
                String bk = entry.getKey();
                collidingBaseKeys.add(bk);
                Set<String> audSet = new HashSet<>();
                Set<String> bdSet = new HashSet<>();
                Set<String> dirSet = new HashSet<>();
                for (SourceVariant v : grp) {
                    audSet.add(v.audioTag.toLowerCase(Locale.ROOT));
                    bdSet.add(v.bitDepthTag);
                    dirSet.add(v.parentHint.toLowerCase(Locale.ROOT));
                }
                if (audSet.size() > 1) needsAudioAxis.add(bk);
                if (bdSet.size() > 1) needsBitDepthAxis.add(bk);
                if (dirSet.size() > 1) needsDirAxis.add(bk);
            }
        }

        LinkedHashMap<String, Bucket> buckets = new LinkedHashMap<>();
        for (EpisodeRecord ep : episodes) {
            if (ep == null || ep.variants == null || ep.variants.isEmpty()) continue;
            Map<String, Integer> usedKeyInEp = new HashMap<>();
            for (SourceVariant v : ep.variants) {
                String bk = v.baseGroupKey();
                String key = bk;
                if (collidingBaseKeys.contains(bk)) {
                    StringBuilder ext = new StringBuilder(bk);
                    if (needsAudioAxis.contains(bk)) {
                        ext.append("|aud:").append(v.audioTag.toLowerCase(Locale.ROOT));
                    }
                    if (needsBitDepthAxis.contains(bk)) {
                        ext.append("|bd:").append(v.bitDepthTag);
                    }
                    if (needsDirAxis.contains(bk)) {
                        ext.append("|dir:").append(v.parentHint.toLowerCase(Locale.ROOT));
                    }
                    key = ext.toString();
                }
                int slot = usedKeyInEp.containsKey(key) ? usedKeyInEp.get(key) + 1 : 0;
                usedKeyInEp.put(key, slot);
                String bucketKey = slot == 0 ? key : (key + "#" + slot);
                Bucket bucket = buckets.get(bucketKey);
                if (bucket == null) {
                    bucket = new Bucket(bucketKey, bk);
                    buckets.put(bucketKey, bucket);
                }
                bucket.samples.add(v);
                bucket.encodedEpisodes.add(ep.episodeLabel + "$" + v.streamUrl);
            }
        }

        List<Bucket> bucketList = new ArrayList<>(buckets.values());
        List<String> rawNames = new ArrayList<>(bucketList.size());
        Map<String, Integer> nameCounts = new HashMap<>();
        for (int i = 0; i < bucketList.size(); i++) {
            Bucket b = bucketList.get(i);
            String nm =
                    buildSeriesBucketName(
                            b.samples,
                            seriesHasAnyHdr,
                            needsAudioAxis.contains(b.baseKey),
                            needsBitDepthAxis.contains(b.baseKey),
                            needsDirAxis.contains(b.baseKey),
                            false,
                            i);
            rawNames.add(nm);
            nameCounts.put(nm, nameCounts.containsKey(nm) ? nameCounts.get(nm) + 1 : 1);
        }

        List<BuiltLine> result = new ArrayList<>(bucketList.size());
        Map<String, Integer> finalSeen = new HashMap<>();
        for (int i = 0; i < bucketList.size(); i++) {
            Bucket b = bucketList.get(i);
            String nm = rawNames.get(i);
            if (nameCounts.get(nm) > 1) {
                nm =
                        buildSeriesBucketName(
                                b.samples,
                                seriesHasAnyHdr,
                                needsAudioAxis.contains(b.baseKey),
                                needsBitDepthAxis.contains(b.baseKey),
                                needsDirAxis.contains(b.baseKey),
                                true,
                                i);
            }
            int occ = finalSeen.containsKey(nm) ? finalSeen.get(nm) + 1 : 1;
            finalSeen.put(nm, occ);
            if (occ > 1) {
                nm = nm + " (" + occ + ")";
            }
            result.add(new BuiltLine(sanitizeDelimiterToken(nm), b.encodedEpisodes));
        }
        return result;
    }

    private static String buildSeriesBucketName(
            List<SourceVariant> samples,
            boolean seriesHasAnyHdr,
            boolean forceAudio,
            boolean forceBitDepth,
            boolean forceDir,
            boolean includeExtras,
            int idx) {
        if (samples == null || samples.isEmpty()) return "版本 " + (idx + 1);
        SourceVariant rep = samples.get(0);
        List<String> parts = new ArrayList<>();
        if (!rep.resTag.isEmpty()) parts.add(rep.resTag);
        if (!rep.hdrTag.isEmpty()) {
            if (!"SDR".equalsIgnoreCase(rep.hdrTag) || seriesHasAnyHdr) parts.add(rep.hdrTag);
        } else if (seriesHasAnyHdr) {
            parts.add("SDR");
        }
        if (!rep.editionTag.isEmpty()) parts.add(rep.editionTag);
        if (!rep.videoCodec.isEmpty()) parts.add(rep.videoCodec);
        if (!rep.fpsTag.isEmpty()) parts.add(rep.fpsTag);
        if (!rep.audioLangTag.isEmpty()) parts.add(rep.audioLangTag);
        if ((includeExtras || forceBitDepth) && !rep.bitDepthTag.isEmpty()) {
            parts.add(rep.bitDepthTag);
        }
        if (!rep.audioTag.isEmpty() && (includeExtras || forceAudio || parts.size() <= 3)) {
            parts.add(rep.audioTag);
        }
        if (!rep.container.isEmpty()) parts.add(rep.container);
        if (forceDir && !rep.parentHint.isEmpty() && !containsIgnoreCase(parts, rep.parentHint)) {
            parts.add(rep.parentHint);
        }

        // Compute median bitrate across samples when disambiguating or when compact
        long medBitrate = medianPositiveBitrate(samples);
        if (medBitrate > 0L && (includeExtras || parts.size() <= 4)) {
            String br = formatBitrate(medBitrate);
            if (!br.isEmpty()) parts.add(br);
        }
        if (includeExtras) {
            long medSize = medianPositiveSize(samples);
            String sz = formatSize(medSize);
            if (!sz.isEmpty()) parts.add(sz);
            if (!rep.parentHint.isEmpty() && !containsIgnoreCase(parts, rep.parentHint)) {
                parts.add(rep.parentHint);
            } else {
                String hint = compactServerNameHint(rep.rawName, "");
                if (!hint.isEmpty() && !containsIgnoreCase(parts, hint)) {
                    parts.add(hint);
                }
            }
        }
        if (parts.isEmpty()) {
            if (!rep.parentHint.isEmpty()) return rep.parentHint;
            String hint = compactServerNameHint(rep.rawName, "");
            if (!hint.isEmpty()) return hint;
            return "版本 " + (idx + 1);
        }
        return joinDot(parts);
    }

    private static long medianPositiveBitrate(List<SourceVariant> samples) {
        List<Long> vals = new ArrayList<>();
        for (SourceVariant v : samples) {
            if (v.bitrateBps > 0L) vals.add(v.bitrateBps);
        }
        if (vals.isEmpty()) return 0L;
        Collections.sort(vals);
        return vals.get(vals.size() / 2);
    }

    private static long medianPositiveSize(List<SourceVariant> samples) {
        List<Long> vals = new ArrayList<>();
        for (SourceVariant v : samples) {
            if (v.sizeBytes > 0L) vals.add(v.sizeBytes);
        }
        if (vals.isEmpty()) return 0L;
        Collections.sort(vals);
        return vals.get(vals.size() / 2);
    }

    /** Encodes a list of {@link BuiltLine}s into {@code [vod_play_from, vod_play_url]}. */
    static String[] encodePlayFromAndUrl(List<BuiltLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return new String[] {"Emby", ""};
        }
        StringBuilder from = new StringBuilder();
        StringBuilder url = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            BuiltLine line = lines.get(i);
            if (i > 0) {
                from.append("$$$");
                url.append("$$$");
            }
            from.append(sanitizeDelimiterToken(line.name));
            for (int j = 0; j < line.encodedEpisodes.size(); j++) {
                if (j > 0) url.append('#');
                url.append(line.encodedEpisodes.get(j));
            }
        }
        return new String[] {from.toString(), url.toString()};
    }

    /** Serializes an episode's versions for in-player Emby version switching ({@code _embyVersions}). */
    static JSONArray toVersionsJson(List<SourceVariant> variants) {
        JSONArray out = new JSONArray();
        if (variants == null) return out;
        for (SourceVariant v : variants) {
            if (v == null || v.streamUrl == null || v.streamUrl.isEmpty()) continue;
            try {
                out.put(
                        new JSONObject()
                                .put("itemId", v.itemId)
                                .put("id", v.sourceId)
                                .put("name", v.displayLabel)
                                .put("url", v.streamUrl));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    static int findVersionIndex(List<SourceVariant> variants, String wantedSourceId) {
        if (variants == null || variants.isEmpty()) return 0;
        if (wantedSourceId != null && !wantedSourceId.trim().isEmpty()) {
            for (int i = 0; i < variants.size(); i++) {
                if (wantedSourceId.equals(variants.get(i).sourceId)) return i;
            }
        }
        return 0;
    }

    /**
     * Checks whether every Emby {@code MediaSourceId} in {@code embyVersions} for {@code itemId} is
     * already exposed by {@code video.lines}. When true, the player switcher avoids rendering a
     * duplicate version list below {@code 本片线路}.
     */
    static boolean allVersionsCoveredByLines(
            Cms.Video video, String itemId, JSONArray embyVersions) {
        if (video == null
                || video.lines == null
                || video.lines.size() <= 1
                || itemId == null
                || itemId.isEmpty()
                || embyVersions == null
                || embyVersions.length() <= 1) {
            return false;
        }
        Set<String> lineSourceIds = new HashSet<>();
        for (Cms.Line line : video.lines) {
            if (line == null || line.episodes == null) continue;
            for (Cms.Episode ep : line.episodes) {
                if (ep == null || ep.url == null) continue;
                String[] parsed = EmbyEngine.extractEmbyItemAndSourceId(ep.url);
                if (parsed != null && itemId.equals(parsed[0])) {
                    lineSourceIds.add(parsed[1]);
                }
            }
        }
        if (lineSourceIds.size() < embyVersions.length()) return false;
        for (int i = 0; i < embyVersions.length(); i++) {
            JSONObject obj = embyVersions.optJSONObject(i);
            String sid = obj == null ? "" : obj.optString("id", "").trim();
            if (sid.isEmpty() || !lineSourceIds.contains(sid)) return false;
        }
        return true;
    }

    /** Returns whether {@code line} contains at least one Emby {@code /Videos/{id}/stream} URL. */
    static boolean isEmbyLine(Cms.Line line) {
        if (line == null || line.episodes == null) return false;
        for (Cms.Episode ep : line.episodes) {
            if (ep != null && EmbyEngine.extractEmbyItemAndSourceId(ep.url) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Extracts normalized Emby server prefix (scheme + authority + base path before {@code
     * /Videos/}) from an Emby stream URL, or {@code ""} if {@code rawUrl} is not an Emby stream.
     */
    static String extractEmbyServerPrefix(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        if (EmbyEngine.extractEmbyItemAndSourceId(rawUrl) == null) return "";
        String trimmed = rawUrl.trim();
        int idx = trimmed.indexOf("/Videos/");
        if (idx <= 0) return "";
        return trimmed.substring(0, idx).toLowerCase(Locale.ROOT);
    }

    /**
     * Returns whether {@code targetLine} belongs to the same Emby server as {@code episodeUrl},
     * meaning version switches MUST match strictly by Emby {@code itemId} rather than falling back
     * to fuzzy title/episode-number matching.
     */
    static boolean isSameEmbyServerLine(String episodeUrl, Cms.Line targetLine) {
        String prefix = extractEmbyServerPrefix(episodeUrl);
        if (prefix.isEmpty() || targetLine == null || targetLine.episodes == null) return false;
        for (Cms.Episode ep : targetLine.episodes) {
            if (ep == null || ep.url == null) continue;
            String targetPrefix = extractEmbyServerPrefix(ep.url);
            if (!targetPrefix.isEmpty()) {
                return prefix.equals(targetPrefix);
            }
        }
        return false;
    }

    /** Returns whether switching inside {@code video.lines} is an intra-Emby version switch. */
    static boolean isSameEmbyLineSwitch(String curEmbyItemId, Cms.Line targetLine) {
        return curEmbyItemId != null && !curEmbyItemId.isEmpty() && isEmbyLine(targetLine);
    }

    /**
     * Extracts season number allowing {@code S0Exx} specials ({@code 0}), or returns {@code -1}
     * when no season number is present.
     */
    static int extractEmbySeasonNumber(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        Matcher m = SEASON_EP_ALLOW_ZERO.matcher(raw);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return TvSeriesScraper.extractSeasonNumber(raw);
    }

    /**
     * Extracts episode number allowing {@code SxE0} ({@code 0}), or falls back to {@link
     * TvSeriesScraper#extractEpisodeNumber(String)}.
     */
    static int extractEmbyEpisodeNumber(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        Matcher m = SEASON_EP_ALLOW_ZERO.matcher(raw);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(2));
            } catch (NumberFormatException ignored) {
            }
        }
        return TvSeriesScraper.extractEpisodeNumber(raw);
    }

    /** Returns true when two explicit season numbers conflict (e.g. S2 vs S1, or S0 vs S1). */
    static boolean seasonsConflict(int expectedSeason, int candidateSeason) {
        return expectedSeason >= 0 && candidateSeason >= 0 && expectedSeason != candidateSeason;
    }

    /** Resolved adjacent episode target for Emby multi-version series playback stepping. */
    static final class AdjacentTarget {
        final Cms.Line line;
        final Cms.Episode episode;
        final boolean switchedLine;

        AdjacentTarget(Cms.Line line, Cms.Episode episode, boolean switchedLine) {
            this.line = line;
            this.episode = episode;
            this.switchedLine = switchedLine;
        }
    }

    /**
     * Reconstructs the complete canonical series episode order across all Emby version lines of
     * {@code video} and resolves {@code currentEpisode + direction} without ever silently skipping
     * an episode that is missing from {@code currentLine} but available in another Emby version
     * line.
     *
     * <p>Returns {@code null} when {@code video} is not a multi-line Emby series, when {@code
     * currentEpisode} is not an Emby stream, or when stepping moves past the first/last episode
     * with {@code repeatList == false}. Use {@link #isMultiLineEmbySeries(Cms.Video, Cms.Episode)}
     * to distinguish "boundary reached" ({@code null}) from "non-Emby video".
     */
    static boolean isMultiLineEmbySeries(Cms.Video video, Cms.Episode currentEpisode) {
        if (video == null || video.lines == null || video.lines.size() <= 1) return false;
        if (currentEpisode == null
                || EmbyEngine.extractEmbyItemAndSourceId(currentEpisode.url) == null) {
            return false;
        }
        int embyLines = 0;
        for (Cms.Line l : video.lines) {
            if (isEmbyLine(l)) {
                embyLines++;
                if (embyLines >= 2) return true;
            }
        }
        return false;
    }

    static AdjacentTarget resolveAdjacentEmbyEpisode(
            Cms.Video video,
            Cms.Line currentLine,
            Cms.Episode currentEpisode,
            int direction,
            boolean repeatList) {
        if (direction == 0 || !isMultiLineEmbySeries(video, currentEpisode)) return null;
        String[] curParsed = EmbyEngine.extractEmbyItemAndSourceId(currentEpisode.url);
        if (curParsed == null) return null;
        String curItemId = curParsed[0];

        List<String> canonicalIds = buildCanonicalEmbyItemOrder(video);
        int curIdx = canonicalIds.indexOf(curItemId);
        if (curIdx < 0 || canonicalIds.isEmpty()) return null;

        int nextIdx = curIdx + direction;
        if (repeatList) {
            int size = canonicalIds.size();
            nextIdx = ((nextIdx % size) + size) % size;
        }
        if (nextIdx < 0 || nextIdx >= canonicalIds.size()) return null;

        String targetItemId = canonicalIds.get(nextIdx);
        // Priority 1: keep current version line whenever it has the target episode
        Cms.Episode sameLineEp = findEpisodeByEmbyItemId(currentLine, targetItemId);
        if (sameLineEp != null) {
            return new AdjacentTarget(currentLine, sameLineEp, false);
        }
        // Priority 2: fall back to the first available Emby version line that has targetItemId
        for (Cms.Line candLine : video.lines) {
            if (candLine == null || candLine == currentLine || !isEmbyLine(candLine)) continue;
            Cms.Episode candEp = findEpisodeByEmbyItemId(candLine, targetItemId);
            if (candEp != null) {
                return new AdjacentTarget(candLine, candEp, true);
            }
        }
        return null;
    }

    private static List<String> buildCanonicalEmbyItemOrder(Cms.Video video) {
        final class Node implements Comparable<Node> {
            final String itemId;
            final int season;
            final int epNum;
            final int firstLineIdx;
            final int firstPosInLine;
            final LinkedHashSet<String> next = new LinkedHashSet<>();
            int indegree;

            Node(String itemId, String name, int firstLineIdx, int firstPosInLine) {
                this.itemId = itemId;
                this.season = extractEmbySeasonNumber(name);
                this.epNum = extractEmbyEpisodeNumber(name);
                this.firstLineIdx = firstLineIdx;
                this.firstPosInLine = firstPosInLine;
            }

            @Override
            public int compareTo(Node o) {
                boolean hasNumA = this.epNum >= 0 && (this.season >= 0 || this.epNum > 0);
                boolean hasNumB = o.epNum >= 0 && (o.season >= 0 || o.epNum > 0);
                if (hasNumA && hasNumB) {
                    int sA = this.season >= 0 ? this.season : 1;
                    int sB = o.season >= 0 ? o.season : 1;
                    if (sA != sB) return Integer.compare(sA, sB);
                    if (this.epNum != o.epNum) return Integer.compare(this.epNum, o.epNum);
                }
                if (this.firstPosInLine != o.firstPosInLine) {
                    return Integer.compare(this.firstPosInLine, o.firstPosInLine);
                }
                return Integer.compare(this.firstLineIdx, o.firstLineIdx);
            }
        }

        LinkedHashMap<String, Node> nodes = new LinkedHashMap<>();
        for (int lIdx = 0; lIdx < video.lines.size(); lIdx++) {
            Cms.Line line = video.lines.get(lIdx);
            if (line == null || line.episodes == null || !isEmbyLine(line)) continue;
            String prevId = null;
            for (int eIdx = 0; eIdx < line.episodes.size(); eIdx++) {
                Cms.Episode ep = line.episodes.get(eIdx);
                if (ep == null || ep.url == null) continue;
                String[] parsed = EmbyEngine.extractEmbyItemAndSourceId(ep.url);
                if (parsed == null) continue;
                String itemId = parsed[0];
                Node node = nodes.get(itemId);
                if (node == null) {
                    node = new Node(itemId, ep.name, lIdx, eIdx);
                    nodes.put(itemId, node);
                }
                if (prevId != null && !prevId.equals(itemId)) {
                    Node prevNode = nodes.get(prevId);
                    if (prevNode != null && prevNode.next.add(itemId)) {
                        node.indegree++;
                    }
                }
                prevId = itemId;
            }
        }
        if (nodes.isEmpty()) return Collections.emptyList();

        // Prefer authoritative cross-page server ItemId order emitted by EmbyEngine.detail() before
        // version splitting, intersecting with playable Emby itemIds present in video.lines.
        if (video.embyItemOrder != null && !video.embyItemOrder.isEmpty()) {
            List<String> authoritative = new ArrayList<>(nodes.size());
            Set<String> emittedServer = new HashSet<>();
            for (String serverId : video.embyItemOrder) {
                if (serverId == null || serverId.isEmpty()) continue;
                if (nodes.containsKey(serverId) && emittedServer.add(serverId)) {
                    authoritative.add(serverId);
                }
            }
            if (!authoritative.isEmpty()) {
                if (authoritative.size() < nodes.size()) {
                    List<Node> extras = new ArrayList<>();
                    for (Node n : nodes.values()) {
                        if (!emittedServer.contains(n.itemId)) extras.add(n);
                    }
                    Collections.sort(extras);
                    for (Node n : extras) authoritative.add(n.itemId);
                }
                return authoritative;
            }
        }

        PriorityQueue<Node> ready = new PriorityQueue<>();
        for (Node n : nodes.values()) {
            if (n.indegree == 0) ready.add(n);
        }
        List<String> order = new ArrayList<>(nodes.size());
        Set<String> emitted = new HashSet<>();
        while (!ready.isEmpty()) {
            Node cur = ready.poll();
            if (!emitted.add(cur.itemId)) continue;
            order.add(cur.itemId);
            for (String nxtId : cur.next) {
                Node nxt = nodes.get(nxtId);
                if (nxt == null) continue;
                nxt.indegree--;
                if (nxt.indegree == 0) ready.add(nxt);
            }
        }
        // Fallback if any malformed server order introduced a cycle
        if (order.size() < nodes.size()) {
            List<Node> remaining = new ArrayList<>();
            for (Node n : nodes.values()) {
                if (!emitted.contains(n.itemId)) remaining.add(n);
            }
            Collections.sort(remaining);
            for (Node n : remaining) order.add(n.itemId);
        }
        return order;
    }

    /** Finds the matching Emby episode inside {@code targetLine} by Emby {@code itemId}. */
    static Cms.Episode findEpisodeByEmbyItemId(Cms.Line targetLine, String itemId) {
        if (targetLine == null
                || targetLine.episodes == null
                || itemId == null
                || itemId.isEmpty()) {
            return null;
        }
        for (Cms.Episode ep : targetLine.episodes) {
            if (ep == null || ep.url == null) continue;
            String[] parsed = EmbyEngine.extractEmbyItemAndSourceId(ep.url);
            if (parsed != null && itemId.equals(parsed[0])) {
                return ep;
            }
        }
        return null;
    }

    /** Finds the {@code [lineIndex, episode]} matching an exact Emby {@code (itemId, sourceId)}. */
    static Object[] findLineAndEpisodeForMediaSource(
            Cms.Video video, String itemId, String sourceId) {
        if (video == null
                || video.lines == null
                || itemId == null
                || itemId.isEmpty()
                || sourceId == null
                || sourceId.isEmpty()) {
            return null;
        }
        for (int i = 0; i < video.lines.size(); i++) {
            Cms.Line line = video.lines.get(i);
            if (line == null || line.episodes == null) continue;
            for (Cms.Episode ep : line.episodes) {
                if (ep == null || ep.url == null) continue;
                String[] parsed = EmbyEngine.extractEmbyItemAndSourceId(ep.url);
                if (parsed != null && itemId.equals(parsed[0]) && sourceId.equals(parsed[1])) {
                    return new Object[] {line, ep};
                }
            }
        }
        return null;
    }

    /**
     * Appends dot-joined media spec badges after {@code baseName} while filtering out badge tokens
     * whose semantic meaning is already present in {@code baseName} (preventing duplicate labels
     * such as {@code "4K · DoVi · HEVC · 4K · 杜比视界 · HEVC"}).
     */
    static String appendNonRedundantSpec(String baseName, String dotJoinedSpec) {
        String base = baseName == null ? "" : baseName.trim();
        if (dotJoinedSpec == null || dotJoinedSpec.trim().isEmpty()) return base;
        String baseUpper = base.toUpperCase(Locale.ROOT);
        String[] rawTokens = dotJoinedSpec.split("·");
        List<String> kept = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : rawTokens) {
            String tok = raw == null ? "" : raw.trim();
            if (tok.isEmpty()) continue;
            if (isSpecTokenAlreadyInLabel(baseUpper, tok)) continue;
            if (seen.add(tok.toUpperCase(Locale.ROOT))) {
                kept.add(tok);
            }
        }
        if (kept.isEmpty()) return base;
        if (base.isEmpty()) return joinDot(kept);
        return base + " · " + joinDot(kept);
    }

    private static boolean isSpecTokenAlreadyInLabel(String labelUpper, String token) {
        if (labelUpper.isEmpty()) return false;
        String u = token.toUpperCase(Locale.ROOT);
        if (labelUpper.contains(u)) return true;
        if ("4K".equals(u) && (labelUpper.contains("2160") || labelUpper.contains("UHD"))) {
            return true;
        }
        if (("杜比视界".equals(token) || "杜比".equals(token) || "DOVI".equals(u) || "DV".equals(u))
                && (labelUpper.contains("DOVI")
                        || labelUpper.contains("杜比")
                        || labelUpper.contains("DOLBY")
                        || labelUpper.contains("ATMOS"))) {
            return true;
        }
        if ("原画".equals(token)
                && (labelUpper.contains("REMUX")
                        || labelUpper.contains("BLURAY")
                        || labelUpper.contains("原盘")
                        || labelUpper.contains("蓝光"))) {
            return true;
        }
        if ("HDR".equals(u) && (labelUpper.contains("HDR") || labelUpper.contains("HLG"))) {
            return true;
        }
        if ("HDR10".equals(u) && labelUpper.contains("HDR10")) return true;
        if (("HEVC".equals(u) || "H.265".equals(u))
                && (labelUpper.contains("HEVC")
                        || labelUpper.contains("H265")
                        || labelUpper.contains("H.265"))) {
            return true;
        }
        if (("AVC".equals(u) || "H.264".equals(u))
                && (labelUpper.contains("H264")
                        || labelUpper.contains("H.264")
                        || labelUpper.contains("AVC"))) {
            return true;
        }
        if (("全景声".equals(token) || "ATMOS".equals(u))
                && (labelUpper.contains("ATMOS") || labelUpper.contains("全景声"))) {
            return true;
        }
        if ("DD+".equals(u) && (labelUpper.contains("DDP") || labelUpper.contains("EAC3"))) {
            return true;
        }
        if ("DD".equals(u) && labelUpper.contains("AC3")) return true;
        return false;
    }
}
