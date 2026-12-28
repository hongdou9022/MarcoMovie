package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only display snapshot for a channel. Building it does not run on the focus path. */
final class ChannelVm {
    private static final int MAX_UPCOMING = 3;

    static final class TitleSpec {
        final String title;
        final List<String> tags;
        final String badge;

        TitleSpec(String title, List<String> tags) {
            this.title = title;
            this.tags = Collections.unmodifiableList(tags);
            if (tags.isEmpty()) {
                this.badge = "";
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < tags.size(); i++) {
                    if (i > 0) sb.append(" · ");
                    sb.append(tags.get(i));
                }
                this.badge = sb.toString();
            }
        }
    }

    private static final Pattern BRACKET_GROUP =
            Pattern.compile("(\\[([^\\]]+)\\]|【([^】]+)】|\\(([^)]+)\\)|（([^）]+)）)");
    private static final Pattern PIXEL_RES_PATTERN =
            Pattern.compile(
                    "(?i)(?<![0-9])(3840|2560|1920|1440|1280|1024|960|720|640)\\s*[xX×*]\\s*(2160|1440|1080|720|576|480|360)([pi])?(?:(24|25|30|50|60)(?:fps|hz)?)?(?![0-9A-Za-z])");
    private static final Pattern STD_RES_SCAN_PATTERN =
            Pattern.compile(
                    "(?i)(?<![0-9A-Za-z])(2160|1440|1080|720|576|480)([pi])(?:\\s*/?\\s*(24|25|30|50|60)(?:\\s*(?:fps|hz|帧))?)?(?![0-9A-Za-z])");
    private static final Pattern INTERLACE_WORD_PATTERN =
            Pattern.compile("(?i)(?:隔行扫描|隔行扫|隔行|交错扫描|交错|(?<![A-Za-z])interlaced(?![A-Za-z]))");
    private static final Pattern PROGRESSIVE_WORD_PATTERN =
            Pattern.compile("(?i)(?:逐行扫描|逐行扫|逐行|(?<![A-Za-z])progressive(?![A-Za-z]))");
    private static final Pattern FPS_RATE_PATTERN =
            Pattern.compile(
                    "(?i)(?<![0-9A-Za-z])(24|25|30|48|50|60|120)\\s*(fps|hz|帧)(?![0-9A-Za-z])");
    private static final Pattern SCAN_RATE_PATTERN =
            Pattern.compile(
                    "(?i)(?<=[\\s\\-_·/|(\\[（【])(25|30|50|60)([ip])(?=$|[\\s\\-_·/|)\\]）】])");
    private static final Pattern BRACKET_4K_PATTERN =
            Pattern.compile("(?i)(?<![0-9A-Za-z])(8K|4K|2K)(?![0-9A-Za-z])");
    private static final Pattern DELIMITED_4K_PATTERN =
            Pattern.compile("(?i)(?<=[\\s_·/|])(8K|4K|2K)(?=$|[\\s\\-_·/|\\u4e00-\\u9fff])");
    private static final Pattern EXTRA_SPEC_PATTERN =
            Pattern.compile(
                    "(?i)(?<![0-9A-Za-z])(HDR10\\+|HDR10|HDR|HLG|HEVC|H\\.?265|H\\.?264|AVC|AVS[23]|10bit|8bit|UHD|FHD)(?![0-9A-Za-z])");
    private static final Pattern CCTV_PREFIX_ONLY = Pattern.compile("(?i)^CCTV[-\\s_]*$");
    private static final Pattern BITRATE_PATTERN =
            Pattern.compile(
                    "(?i)(?<=[\\s\\-_·/|(\\[（【])([1-9]\\d?(?:\\.\\d)?\\s*M(?:bps)?)(?=$|[\\s\\-_·/|)\\]）】])");
    private static final Pattern DANGLING_EDGE =
            Pattern.compile("^[\\s\\-_·•/|,:：]+|[\\s\\-_·•/|,:：]+$");

    static TitleSpec parseTitleSpec(String rawName) {
        String original = clean(rawName);
        if (original.isEmpty()) return new TitleSpec("", Collections.emptyList());

        List<String> resolutionTags = new ArrayList<>();
        List<String> scanTags = new ArrayList<>();
        List<String> rateTags = new ArrayList<>();
        List<String> extraTags = new ArrayList<>();

        // 1. Inspect bracketed groups first so "(欧洲 1080i)" keeps "(欧洲)" while "[1080i 隔行]" drops
        // cleanly.
        StringBuffer afterBrackets = new StringBuffer();
        Matcher bm = BRACKET_GROUP.matcher(original);
        while (bm.find()) {
            String full = bm.group(1);
            String open = full.substring(0, 1);
            String close = full.substring(full.length() - 1);
            String inner = full.substring(1, full.length() - 1);
            String strippedInner =
                    extractSpecsFromSegment(
                            inner, true, resolutionTags, scanTags, rateTags, extraTags);
            strippedInner = DANGLING_EDGE.matcher(strippedInner).replaceAll("").trim();
            if (strippedInner.isEmpty()) {
                bm.appendReplacement(afterBrackets, " ");
            } else {
                bm.appendReplacement(
                        afterBrackets, Matcher.quoteReplacement(open + strippedInner + close));
            }
        }
        bm.appendTail(afterBrackets);

        // 2. Inspect remaining inline / trailing title text.
        String cleaned =
                extractSpecsFromSegment(
                        afterBrackets.toString(),
                        false,
                        resolutionTags,
                        scanTags,
                        rateTags,
                        extraTags);
        cleaned = cleaned.replaceAll("\\s{2,}", " ");
        cleaned = DANGLING_EDGE.matcher(cleaned).replaceAll("").trim();

        // Preserve dedicated channel identities such as "CCTV-4K" / "CCTV-8K" / degenerate all-spec
        // names.
        if (cleaned.isEmpty()
                || cleaned.equalsIgnoreCase("CCTV")
                || cleaned.equalsIgnoreCase("CGTN")) {
            return new TitleSpec(original, Collections.emptyList());
        }

        Set<String> ordered = new LinkedHashSet<>();
        ordered.addAll(resolutionTags);
        ordered.addAll(scanTags);
        ordered.addAll(rateTags);
        ordered.addAll(extraTags);
        if (ordered.isEmpty()) {
            return new TitleSpec(original, Collections.emptyList());
        }
        return new TitleSpec(cleaned, new ArrayList<>(ordered));
    }

    private static String extractSpecsFromSegment(
            String segment,
            boolean insideBrackets,
            List<String> resolutionTags,
            List<String> scanTags,
            List<String> rateTags,
            List<String> extraTags) {
        if (segment == null || segment.isEmpty()) return "";
        String s = segment;

        // Pixel resolution e.g. 1920x1080, 1920×1080i, 3840*2160p50
        StringBuffer sb = new StringBuffer();
        Matcher pm = PIXEL_RES_PATTERN.matcher(s);
        while (pm.find()) {
            String w = pm.group(1);
            String h = pm.group(2);
            String scan = pm.group(3);
            String fps = pm.group(4);
            resolutionTags.add(w + "×" + h);
            if ("i".equalsIgnoreCase(scan)) {
                scanTags.add("隔行");
            } else if ("p".equalsIgnoreCase(scan)) {
                scanTags.add("逐行");
            }
            if (fps != null && !fps.isEmpty()) {
                rateTags.add(fps + "fps");
            }
            pm.appendReplacement(sb, " ");
        }
        pm.appendTail(sb);
        s = sb.toString();

        // Standard resolution + scan e.g. 1080i, 1080p, 1080i50, 720p, 576i
        sb = new StringBuffer();
        Matcher sm = STD_RES_SCAN_PATTERN.matcher(s);
        while (sm.find()) {
            String height = sm.group(1);
            String scan = sm.group(2);
            String fps = sm.group(3);
            boolean interlaced = "i".equalsIgnoreCase(scan);
            resolutionTags.add(height + (interlaced ? "i" : "P"));
            if (interlaced) {
                scanTags.add("隔行");
            }
            if (fps != null && !fps.isEmpty()) {
                rateTags.add(fps + "fps");
            }
            sm.appendReplacement(sb, " ");
        }
        sm.appendTail(sb);
        s = sb.toString();

        // Explicit interlace / progressive text
        sb = new StringBuffer();
        Matcher im = INTERLACE_WORD_PATTERN.matcher(s);
        while (im.find()) {
            scanTags.add("隔行");
            im.appendReplacement(sb, " ");
        }
        im.appendTail(sb);
        s = sb.toString();

        sb = new StringBuffer();
        Matcher prm = PROGRESSIVE_WORD_PATTERN.matcher(s);
        while (prm.find()) {
            scanTags.add("逐行");
            prm.appendReplacement(sb, " ");
        }
        prm.appendTail(sb);
        s = sb.toString();

        // Framerate / refresh rate tokens e.g. 50fps, 60帧, 50Hz
        sb = new StringBuffer();
        Matcher fm = FPS_RATE_PATTERN.matcher(s);
        while (fm.find()) {
            String rate = fm.group(1);
            String unit = fm.group(2);
            rateTags.add("hz".equalsIgnoreCase(unit) ? rate + "Hz" : rate + "fps");
            fm.appendReplacement(sb, " ");
        }
        fm.appendTail(sb);
        s = sb.toString();

        // Scan rate shorthand e.g. " 50i", " 60p"
        sb = new StringBuffer();
        Matcher srm = SCAN_RATE_PATTERN.matcher(s);
        while (srm.find()) {
            String rate = srm.group(1);
            String scan = srm.group(2);
            if ("i".equalsIgnoreCase(scan)) {
                scanTags.add("隔行");
                rateTags.add(rate + "fps");
            } else {
                rateTags.add(rate + "fps");
            }
            srm.appendReplacement(sb, " ");
        }
        srm.appendTail(sb);
        s = sb.toString();

        // 4K / 8K / 2K modifiers (never strip dedicated CCTV-4K / 湖南卫视4K identity)
        Pattern kPattern = insideBrackets ? BRACKET_4K_PATTERN : DELIMITED_4K_PATTERN;
        sb = new StringBuffer();
        Matcher km = kPattern.matcher(s);
        while (km.find()) {
            String before = s.substring(0, km.start()).trim();
            if (!insideBrackets && CCTV_PREFIX_ONLY.matcher(before).matches()) {
                km.appendReplacement(sb, Matcher.quoteReplacement(km.group(0)));
            } else {
                resolutionTags.add(km.group(1).toUpperCase(Locale.ROOT));
                km.appendReplacement(sb, " ");
            }
        }
        km.appendTail(sb);
        s = sb.toString();

        // Extra technical specs (HDR, HEVC, H265, UHD, FHD, 10bit) when inside brackets or
        // alongside res/scan
        boolean hasResOrScan =
                !resolutionTags.isEmpty() || !scanTags.isEmpty() || !rateTags.isEmpty();
        if (insideBrackets || hasResOrScan) {
            sb = new StringBuffer();
            Matcher em = EXTRA_SPEC_PATTERN.matcher(s);
            while (em.find()) {
                String tok =
                        em.group(1)
                                .toUpperCase(Locale.ROOT)
                                .replace("H.265", "H265")
                                .replace("H.264", "H264");
                if ("H265".equals(tok)) tok = "HEVC";
                extraTags.add(tok);
                em.appendReplacement(sb, " ");
            }
            em.appendTail(sb);
            s = sb.toString();

            sb = new StringBuffer();
            Matcher bitm = BITRATE_PATTERN.matcher(s);
            while (bitm.find()) {
                extraTags.add(bitm.group(1).replaceAll("\\s+", "").toUpperCase(Locale.ROOT));
                bitm.appendReplacement(sb, " ");
            }
            bitm.appendTail(sb);
            s = sb.toString();
        }

        return s;
    }

    final LiveCatalog.Channel channel;
    final String channelOrderKey;
    final int number;
    final String numberLabel;
    final String rawName;
    final String name;
    final List<String> specTags;
    final String specBadge;
    final String logo;
    final String nowTitle;
    final String nowRange;
    final String rowProgram;
    final List<String> upcoming;
    final int progress;
    final boolean hasProgress;
    final int remainingMinutes;
    final boolean favorite;
    final boolean catchup;
    final int lineCount;
    final String lineTag;
    private final long snapshotMinute;

    private ChannelVm(
            LiveCatalog.Channel channel,
            String orderKey,
            int number,
            boolean favorite,
            LiveEpgService.Guide guide,
            long nowMs) {
        this.channel = channel;
        channelOrderKey = orderKey;
        this.number = number;
        numberLabel = formatNumber(number);
        rawName = clean(channel.name);
        TitleSpec titleSpec = parseTitleSpec(rawName);
        name = titleSpec.title;
        specTags = titleSpec.tags;
        specBadge = titleSpec.badge;
        logo = clean(channel.logo);
        this.favorite = favorite;
        snapshotMinute = nowMs / 60_000L;
        catchup = LiveEpgService.supportsCatchup(channel);
        lineCount = channel.streams.size();
        lineTag = lineCount > 1 ? lineCount + " 线" : "";

        LiveEpgService.Program current = null;
        List<String> next = new ArrayList<>(MAX_UPCOMING);
        String nextRow = "";
        if (guide != null) {
            for (LiveEpgService.Program program :
                    guide.programsFor(
                            channel.id, channel.options.get("tvg-name"), rawName, nowMs)) {
                if (current == null && program.isLiveAt(nowMs)) current = program;
                if (program.startMs > nowMs && next.size() < MAX_UPCOMING) {
                    String label = withRange(program.timeRangeLabel(), program.title);
                    if (next.isEmpty()) nextRow = "即将 " + label;
                    next.add(label);
                }
                if (current != null && next.size() == MAX_UPCOMING) break;
            }
        }
        String inlineNow = clean(channel.options.get("epg"));
        String inlineNext = clean(channel.options.get("epg-next"));
        if (next.isEmpty() && !inlineNext.isEmpty()) next.add(inlineNext);
        upcoming = Collections.unmodifiableList(next);
        nowTitle = current == null ? inlineNow : current.title;
        nowRange = current == null ? "" : current.timeRangeLabel();
        hasProgress = current != null && current.startMs > 0L && current.stopMs > current.startMs;
        progress = hasProgress ? computeProgress(current.startMs, current.stopMs, nowMs) : 0;
        remainingMinutes =
                hasProgress && current.stopMs > nowMs
                        ? (int) Math.max(1L, (current.stopMs - nowMs + 59_999L) / 60_000L)
                        : 0;
        rowProgram =
                current != null
                        ? withRange(nowRange, nowTitle)
                        : !nextRow.isEmpty()
                                ? nextRow
                                : !inlineNow.isEmpty()
                                        ? inlineNow
                                        : !inlineNext.isEmpty() ? "即将 " + inlineNext : "";
    }

    static ChannelVm of(
            LiveCatalog.Channel channel,
            String orderKey,
            int number,
            Set<String> favorites,
            LiveEpgService.Guide guide,
            long nowMs) {
        boolean favorite = LiveSession.isFavorite(favorites, channel);
        return new ChannelVm(channel, orderKey, number, favorite, guide, nowMs);
    }

    static List<ChannelVm> build(
            List<LiveCatalog.Channel> group,
            List<LiveCatalog.Channel> tuneOrder,
            Set<String> favorites,
            LiveEpgService.Guide guide,
            long nowMs) {
        List<String> keys = LiveSession.assignGroupChannelKeys(group);
        IdentityHashMap<LiveCatalog.Channel, Integer> numbers = new IdentityHashMap<>();
        for (int i = 0; i < tuneOrder.size(); i++) {
            LiveCatalog.Channel channel = tuneOrder.get(i);
            if (!numbers.containsKey(channel)) numbers.put(channel, i + 1);
        }
        List<ChannelVm> rows = new ArrayList<>(group.size());
        for (int i = 0; i < group.size(); i++) {
            LiveCatalog.Channel channel = group.get(i);
            if (channel == null) continue;
            Integer number = numbers.get(channel);
            rows.add(
                    of(channel, keys.get(i), number == null ? 0 : number, favorites, guide, nowMs));
        }
        return Collections.unmodifiableList(rows);
    }

    private ChannelVm(ChannelVm row, int number) {
        channel = row.channel;
        channelOrderKey = row.channelOrderKey;
        this.number = number;
        numberLabel = formatNumber(number);
        rawName = row.rawName;
        name = row.name;
        specTags = row.specTags;
        specBadge = row.specBadge;
        logo = row.logo;
        nowTitle = row.nowTitle;
        nowRange = row.nowRange;
        rowProgram = row.rowProgram;
        upcoming = row.upcoming;
        progress = row.progress;
        hasProgress = row.hasProgress;
        remainingMinutes = row.remainingMinutes;
        favorite = row.favorite;
        catchup = row.catchup;
        lineCount = row.lineCount;
        lineTag = row.lineTag;
        snapshotMinute = row.snapshotMinute;
    }

    static void renumberMovedRows(
            List<ChannelVm> rows, int from, int to, Set<LiveCatalog.Channel> fixed) {
        ChannelVm first = rows.get(from);
        ChannelVm second = rows.get(to);
        // A channel numbered in the favorites group keeps that number in every other group.
        if (first.number > 0
                && second.number > 0
                && !fixed.contains(first.channel)
                && !fixed.contains(second.channel)) {
            rows.set(from, new ChannelVm(first, second.number));
            rows.set(to, new ChannelVm(second, first.number));
        }
    }

    static int computeProgress(long startMs, long stopMs, long nowMs) {
        if (startMs <= 0 || stopMs <= startMs || nowMs <= startMs) return 0;
        if (nowMs >= stopMs) return 1000;
        return (int) Math.round(1000d * (nowMs - startMs) / (stopMs - startMs));
    }

    ChannelVm refreshProgrammes(LiveEpgService.Guide guide, long nowMs) {
        if (guide == null || snapshotMinute == nowMs / 60_000L) return this;
        return new ChannelVm(channel, channelOrderKey, number, favorite, guide, nowMs);
    }

    static long nextMinuteDelay(long nowMs) {
        return 60_000L - nowMs % 60_000L;
    }

    String browseMeta() {
        return lineCount > 1 ? "直播 · " + lineCount + " 条线路" : lineCount == 1 ? "直播" : "";
    }

    static String formatNumber(int number) {
        if (number <= 0) return "";
        if (number < 10) return "00" + number;
        if (number < 100) return "0" + number;
        return Integer.toString(number);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String withRange(String range, String title) {
        return range.isEmpty() ? title : title + "  " + range;
    }
}
