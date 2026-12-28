package com.pilipala.marcomovie;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java live TV quality optimization policy: channel name normalization, cross-source channel
 * aggregation, {@code udpxy} multicast-to-unicast rewriting, IPv6 reachability awareness, and
 * measured-resolution stream ranking.
 */
public final class LiveQualityPolicy {
    private LiveQualityPolicy() {}

    public static final String MERGED_SOURCE_URL = "marcomovie://live-merged";
    public static final String MERGED_SOURCE_NAME = "✨ 智能聚合 · 高清优选";
    private static final int MAX_METRICS_ENTRIES = 400;
    private static final long FAILURE_COOLDOWN_MS = 30L * 60L * 1000L;

    private static volatile long ipv6CheckedAtMs = 0L;
    private static volatile boolean cachedHasIpv6 = false;

    private static final Pattern CCTV_NUMERIC =
            Pattern.compile("(?i)^CCTV[-\\s_]*0*([1-9]|1[0-7])(?![0-9+＋加]).*$");
    private static final Pattern CCTV_8K = Pattern.compile("^CCTV[-\\s_]*8K.*");
    private static final Pattern CCTV_4K = Pattern.compile("^CCTV[-\\s_]*4K.*");
    private static final Pattern CCTV_5_PLUS =
            Pattern.compile("^CCTV[-\\s_]*0*5(?:[+＋加]|[-\\s_]*(?:体育)?赛事).*");
    private static final Pattern CCTV_CN_PREFIX =
            Pattern.compile(
                    "^(?:中央|央视|CCTV)[-\\s_]*(?:第)?([一二三四五六七八九十]+|[0-9]{1,2})[套台]?([+＋加])?.*");
    private static final Pattern CCTV_4 = Pattern.compile("^CCTV[-\\s_]*0*4(?![0-9]).*");
    private static final Pattern SATELLITE_4K = Pattern.compile("(?i)卫视[-\\s]*4K");
    private static final Pattern BRACKET_4K_TAG = Pattern.compile("(?i)\\[\\s*4K\\s*\\]");
    private static final Pattern SATELLITE_PREFIX_SEP = Pattern.compile("[\\s\\-_·]+");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");
    private static final Pattern V6_TOKEN = Pattern.compile("(?<![A-Z0-9])V6(?![A-Z0-9])");
    private static final Pattern HD_TOKEN = Pattern.compile("(?<![A-Z])HD(?![A-Z])");
    private static final Pattern SD_TOKEN = Pattern.compile("(?<![A-Z])SD(?![A-Z])");
    private static final Pattern NOISE_BRACKETS =
            Pattern.compile(
                    "(?i)[\\[\\(（【]\\s*(?:8K|4K|2K|UHD|FHD|HD|SD|"
                            + "(?:3840|2560|1920|1440|1280|1024|960|720|640)\\s*[xX×*]\\s*(?:2160|1440|1080|720|576|480)[PI]?|"
                            + "2160[PI]?|1440[PI]?|1080[PI]?(?:25|30|50|60)?|720[PI]?(?:50|60)?|576[PI]?(?:50)?|480[PI]?|"
                            + "120FPS|60FPS|50FPS|30FPS|25FPS|60HZ|50HZ|60帧|50帧|25帧|30帧|50I|60I|25I|50P|60P|"
                            + "隔行扫描|隔行扫|隔行|逐行扫描|逐行|交错|INTERLACED|PROGRESSIVE|"
                            + "HEVC|H\\.?265|H\\.?264|AVC|AVS[23]?|HDR10\\+?|HDR|HLG|SDR|10BIT|8BIT|"
                            + "超高清|超清|高清|标清|流畅|蓝光|原画|高码率?|低码|"
                            + "IPV6|IPV4|V6|V4|组播|单播|备用|主线|专线|电信|联通|移动|广电|[0-9]+M(?:BPS)?)"
                            + "[\\s/·×x*\\-A-Z0-9\\u4e00-\\u9fff]*[\\]\\)）】]");
    private static final Pattern TRAILING_QUALITY_TOKENS =
            Pattern.compile(
                    "(?i)(?:[\\s\\-_·/|]+(?:"
                            + "(?:3840|2560|1920|1440|1280|1024|960|720|640)\\s*[xX×*]\\s*(?:2160|1440|1080|720|576|480)[PI]?|"
                            + "FHD|UHD|HD|SD|2160[PI]?|1440[PI]?|1080[PI]?(?:25|30|50|60)?|720[PI]?(?:50|60)?|576[PI]?(?:50)?|480[PI]?|"
                            + "HEVC|H\\.?265|H\\.?264|AVC|AVS[23]?|HDR10\\+?|HDR|HLG|10BIT|8BIT|"
                            + "120FPS|60FPS|50FPS|30FPS|25FPS|60HZ|50HZ|60帧|50帧|50I|60I|25I|50P|60P|"
                            + "隔行扫描|隔行扫|隔行|逐行扫描|逐行|交错|INTERLACED|PROGRESSIVE|"
                            + "IPV6|IPV4|超高清|高清|超清|标清|蓝光|原画|高码率?|备用|[0-9]+M(?:BPS)?))+$");
    private static final Pattern ATTACHED_TRAILING_QUALITY =
            Pattern.compile(
                    "(?i)(?<=[\\u4e00-\\u9fff])(?:(?:1920|1280|3840)[xX×*](?:1080|720|2160)[PI]?|(?:2160|1080|720|576)[PI](?:50|60|25)?|FHD|UHD|HD|SD|隔行扫描|隔行|逐行|高清|超清|标清)+$");
    private static final Pattern SINGLE_SOURCE_NOISE_BRACKETS =
            Pattern.compile(
                    "(?i)[\\[\\(（【]\\s*(?:FHD|HD|SD|"
                            + "(?:1920|1440|1280|1024|960|720|704|640)\\s*[xX×*]\\s*(?:1080|720|576|480)[PI]?|"
                            + "1080[PI]?(?:25|30|50|60)?|720[PI]?(?:25|30|50|60)?|576[PI]?(?:25|50)?|480[PI]?|"
                            + "120FPS|60FPS|50FPS|30FPS|25FPS|60HZ|50HZ|60帧|50帧|30帧|25帧|50I|60I|25I|50P|60P|"
                            + "隔行扫描|隔行扫|隔行|逐行扫描|逐行|交错|INTERLACED|PROGRESSIVE|"
                            + "HEVC|H\\.?265|H\\.?264|AVC|AVS[23]?|HDR10\\+?|HDR|HLG|SDR|10BIT|8BIT|"
                            + "超清|高清|标清|流畅|蓝光|原画|高码率?|低码|"
                            + "IPV6|IPV4|V6|V4|组播|单播|专线|电信|联通|移动|广电|[0-9]+M(?:BPS)?)"
                            + "(?:[\\s/·×x*\\-]+(?:FHD|HD|SD|1080[PI]?(?:25|30|50|60)?|720[PI]?(?:25|30|50|60)?|576[PI]?(?:25|50)?|480[PI]?|"
                            + "120FPS|60FPS|50FPS|30FPS|25FPS|60HZ|50HZ|60帧|50帧|30帧|25帧|50I|60I|25I|50P|60P|"
                            + "隔行扫描|隔行扫|隔行|逐行扫描|逐行|交错|INTERLACED|PROGRESSIVE|HEVC|H\\.?265|H\\.?264|AVC|AVS[23]?|HDR10\\+?|HDR|HLG|SDR|10BIT|8BIT|"
                            + "超清|高清|标清|流畅|蓝光|原画|高码率?|低码|IPV6|IPV4|V6|V4|组播|单播|专线|电信|联通|移动|广电|[0-9]+M(?:BPS)?))*\\s*[\\]\\)）】]");
    private static final Pattern SINGLE_SOURCE_BRACKET_GROUP =
            Pattern.compile("([\\[\\(（【])([^\\[\\]\\(\\)（）【】]+)([\\]\\)）】])");
    private static final Pattern RES_DIM_SPACING = Pattern.compile("(\\d)\\s*([xX×*])\\s*(\\d)");
    private static final Pattern EXPLICIT_RASTER_DIM =
            Pattern.compile(
                    "(?<![0-9])(?:3840|2560|1920|1440|1280|1024|960|720|704|640)\\s*[xX×*]\\s*(?:2160|1440|1080|720|576|480)[PIpi]?(?![0-9])");
    private static final Pattern SINGLE_SOURCE_QUALITY_SEGMENT =
            Pattern.compile(
                    "(?i)^(?:"
                            + "(?:1920|1440|1280|1024|960|720|704|640)[xX×*](?:1080|720|576|480)[PI]?|"
                            + "1080[PI]?(?:25|30|50|60)?|720[PI]?(?:25|30|50|60)?|576[PI]?(?:25|50)?|480[PI]?|"
                            + "FHD|HD|SD|"
                            + "120FPS|60FPS|50FPS|30FPS|25FPS|60HZ|50HZ|60帧|50帧|30帧|25帧|50I|60I|25I|50P|60P|"
                            + "隔行扫描|隔行扫|隔行|逐行扫描|逐行|交错|INTERLACED|PROGRESSIVE|"
                            + "HEVC|H\\.?265|H\\.?264|AVC|AVS[23]?|HDR10\\+?|HDR|HLG|SDR|10BIT|8BIT|"
                            + "超清|高清|标清|流畅|蓝光|原画|高码率?|低码|"
                            + "IPV6|IPV4|V6|V4|组播|单播|专线|电信|联通|移动|广电|[0-9]+M(?:BPS)?)$");
    private static final Pattern SINGLE_SOURCE_TRAILING_QUALITY =
            Pattern.compile(
                    "(?i)(?:[\\s\\-_·/|]+(?:"
                            + "(?:1920|1440|1280|1024|960|720|704|640)\\s*[xX×*]\\s*(?:1080|720|576|480)[PI]?|"
                            + "FHD|HD|SD|1080[PI]?(?:25|30|50|60)?|720[PI]?(?:25|30|50|60)?|576[PI]?(?:25|50)?|480[PI]?|"
                            + "HEVC|H\\.?265|H\\.?264|AVC|AVS[23]?|HDR10\\+?|HDR|HLG|SDR|10BIT|8BIT|"
                            + "120FPS|60FPS|50FPS|30FPS|25FPS|60HZ|50HZ|60帧|50帧|30帧|25帧|50I|60I|25I|50P|60P|"
                            + "隔行扫描|隔行扫|隔行|逐行扫描|逐行|交错|INTERLACED|PROGRESSIVE|"
                            + "IPV6|IPV4|V6|V4|高清|超清|标清|流畅|蓝光|原画|高码率?|低码|[0-9]+M(?:BPS)?))+$");
    private static final Pattern SINGLE_SOURCE_ATTACHED_QUALITY =
            Pattern.compile(
                    "(?i)(?<=[\\u4e00-\\u9fff])(?:(?:1920|1280)[xX×*](?:1080|720)[PI]?|(?:1080|720|576)[PI](?:50|60|25)?|FHD|HD|SD|隔行扫描|隔行|逐行|高清|超清|标清|流畅|蓝光|原画)+$");
    private static final Pattern ANONYMOUS_PLACEHOLDER_NAME =
            Pattern.compile(
                    "(?i)^(?:(?:未命名|未知|测试|临时|默认)(?:频道|台)?|频道|直播|channel|ch|unknown|untitled|unnamed|test|live|tv|null|none)?[\\s\\-_#·:：]*\\d*$");
    private static final Pattern CCTV_SINGLE_4K =
            Pattern.compile("(?i)^CCTV[-\\s_]*4K(?:[\\s\\-_]*(?:超高清|UHD))?(.*)$");
    private static final Pattern CCTV_SINGLE_8K =
            Pattern.compile("(?i)^CCTV[-\\s_]*8K(?:[\\s\\-_]*(?:超高清|UHD))?(.*)$");
    private static final Pattern SATELLITE_DEDICATED_K =
            Pattern.compile("(?i)卫视[\\s\\-_]+(4K|8K)$");
    private static final Pattern CCTV_SINGLE_STRICT =
            Pattern.compile(
                    "(?i)^(?:中央|央视|CCTV)[-\\s_]*(?:第)?([一二三四五六七八九十]+|0*1[0-7]|0*[1-9])(?:[套台])?([+＋加])?(.*)$");
    private static final Set<String> CCTV_OFFICIAL_SUBTITLES;

    static {
        Set<String> subs = new HashSet<>();
        for (String sub :
                new String[] {
                    "综合", "财经", "综艺", "中文国际", "体育", "体育赛事", "电影", "国防军事",
                    "军事农业", "电视剧", "纪录", "科教", "戏曲", "社会与法", "新闻", "少儿",
                    "音乐", "奥林匹克", "农业农村"
                }) {
            subs.add(sub);
        }
        CCTV_OFFICIAL_SUBTITLES = Collections.unmodifiableSet(subs);
    }

    private static final Pattern VOLATILE_QUERY_KEY =
            Pattern.compile(
                    "(?i)^(token|sign|signature|auth|auth_key|wssecret|wstime|txsecret|txtime|"
                            + "timestamp|ts|t|expires|expire|nonce|salt)$");

    public static final class Metrics {
        public int width;
        public int height;
        public int firstFrameMs;
        public long okAt;
        public int failCount;
        public long failAt;

        public int maxEdge() {
            return Math.max(width, height);
        }

        public int minEdge() {
            return width > 0 && height > 0 ? Math.min(width, height) : 0;
        }

        public String resolutionBadge() {
            // Raster dimensions alone cannot distinguish progressive video from interlaced.
            return width > 0 && height > 0 ? "实测 " + width + "×" + height : "";
        }
    }

    interface UrlRewriter {
        String rewrite(String url);
    }

    static final class QualityLine {
        final LiveCatalog.Stream stream;
        final String url;
        final boolean webCompatible;

        QualityLine(LiveCatalog.Stream stream, String url) {
            this(stream, url, false);
        }

        QualityLine(LiveCatalog.Stream stream, String url, boolean webCompatible) {
            this.stream = stream;
            this.url = url;
            this.webCompatible = webCompatible;
        }
    }

    static List<QualityLine> qualityLines(
            List<LiveCatalog.Stream> streams, String udpxy, UrlRewriter rewriter) {
        List<QualityLine> lines = new ArrayList<>();
        List<QualityLine> webLines = new ArrayList<>();
        for (LiveCatalog.Stream stream : streams) {
            if (stream == null || stream.url == null) continue;
            String effective = rewriteMulticastUrl(stream.url, udpxy);
            if (effective.isEmpty() || isMulticastUrl(effective)) continue;
            String url = isEmbyLiveUrl(effective) ? effective : rewriter.rewrite(effective);
            if (isDirectQualityUrl(url)) lines.add(new QualityLine(stream, url, false));
            else if (isWebLiveUrl(url)) webLines.add(new QualityLine(stream, url, true));
        }
        return lines.isEmpty() ? webLines : lines;
    }

    /**
     * Returns direct lines first ({@code 0..directCount-1}) followed by compatible WebView lines
     * ({@code webCompatible = true}) so direct-first playback never hides or drops manually
     * selectable web lines on merged or mixed channels.
     */
    static List<QualityLine> selectableLines(
            List<LiveCatalog.Stream> streams, String udpxy, UrlRewriter rewriter) {
        List<QualityLine> direct = new ArrayList<>();
        List<QualityLine> web = new ArrayList<>();
        if (streams == null) return direct;
        for (LiveCatalog.Stream stream : streams) {
            if (stream == null || stream.url == null) continue;
            String effective = rewriteMulticastUrl(stream.url, udpxy);
            if (effective.isEmpty() || isMulticastUrl(effective)) continue;
            String url = isEmbyLiveUrl(effective) ? effective : rewriter.rewrite(effective);
            if (isDirectQualityUrl(url)) direct.add(new QualityLine(stream, url, false));
            else if (isWebLiveUrl(url)) web.add(new QualityLine(stream, url, true));
        }
        if (web.isEmpty()) return direct;
        List<QualityLine> combined = new ArrayList<>(direct.size() + web.size());
        combined.addAll(direct);
        combined.addAll(web);
        return combined;
    }

    static int unconfiguredMulticastCount(List<LiveCatalog.Stream> streams, String udpxy) {
        if (streams == null || streams.isEmpty()) return 0;
        int count = 0;
        for (LiveCatalog.Stream stream : streams) {
            if (stream == null || stream.url == null) continue;
            String effective = rewriteMulticastUrl(stream.url, udpxy);
            if (!effective.isEmpty() && isMulticastUrl(effective)) count++;
        }
        return count;
    }

    static boolean isDirectQualityUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        if (isEmbyLiveUrl(url)) return true;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("rtsp://")
                || lower.startsWith("rtsps://")
                || lower.startsWith("udp://")
                || lower.startsWith("rtp://");
    }

    static boolean isWebLiveUrl(String url) {
        return url != null && url.regionMatches(true, 0, "webview://", 0, 10);
    }

    static int qualityIndex(List<QualityLine> lines, int requested, LiveCatalog.Stream preferred) {
        if (lines.isEmpty()) return -1;
        if (requested >= 0) return Math.min(requested, lines.size() - 1);
        for (int index = 0; index < lines.size(); index++) {
            if (lines.get(index).stream == preferred) return index;
        }
        return -1;
    }

    static int checkedQualityIndex(org.json.JSONObject media, int count) {
        int selected = media == null ? -1 : media.optInt("_qualityIdx", -1);
        return selected >= 0 && selected < count ? selected : -1;
    }

    static int nextUntriedQuality(org.json.JSONArray lines, int current, org.json.JSONArray tried) {
        return nextUntriedQuality(lines, current, tried, null);
    }

    private static int nextUntriedQuality(
            org.json.JSONArray lines,
            int current,
            org.json.JSONArray tried,
            Boolean requiredWebMode) {
        if (lines == null || lines.length() == 0) return -1;
        int count = lines.length();
        boolean known = current >= 0 && current < count;
        int first = known ? current + 1 : 0;
        int remaining = known ? count - 1 : count;
        for (int offset = 0; offset < remaining; offset++) {
            int candidate = (first + offset) % count;
            org.json.JSONObject line = lines.optJSONObject(candidate);
            if (line == null || line.optString("url", "").isEmpty()) continue;
            if (requiredWebMode != null
                    && line.optBoolean("webCompatible", false) != requiredWebMode.booleanValue()) {
                continue;
            }
            boolean used = false;
            if (tried != null) {
                for (int i = 0; i < tried.length(); i++) {
                    if (tried.optInt(i, -1) == candidate) {
                        used = true;
                        break;
                    }
                }
            }
            if (!used) return candidate;
        }
        return -1;
    }

    static int nextLiveQuality(org.json.JSONObject media) {
        if (media == null) return -1;
        org.json.JSONArray lines = media.optJSONArray("qualities");
        int count = lines == null ? 0 : lines.length();
        int current = checkedQualityIndex(media, count);
        org.json.JSONArray tried = media.optJSONArray("_liveTried");
        Boolean requiredWebMode = null;
        if (current >= 0 && lines != null) {
            org.json.JSONObject curObj = lines.optJSONObject(current);
            if (curObj != null) {
                requiredWebMode = curObj.optBoolean("webCompatible", false);
            }
        }
        if (media.optBoolean("_livePreferredStart") && current > 0) {
            org.json.JSONArray mergedTried = new org.json.JSONArray();
            boolean hasCurrent = false;
            if (tried != null) {
                for (int i = 0; i < tried.length(); i++) {
                    int idx = tried.optInt(i, -1);
                    if (idx >= 0) {
                        mergedTried.put(idx);
                        if (idx == current) hasCurrent = true;
                    }
                }
            }
            if (!hasCurrent) mergedTried.put(current);
            return nextUntriedQuality(lines, -1, mergedTried, requiredWebMode);
        }
        return nextUntriedQuality(lines, current, tried, requiredWebMode);
    }

    static long liveStartupTimeout(org.json.JSONObject media) {
        return nextLiveQuality(media) < 0 ? 15_000L : 7_500L;
    }

    static String lineNumberLabel(int index) {
        return index < 0 ? "—" : Integer.toString(index + 1);
    }

    public static final class CustomLiveSource {
        public final String name;
        public final String url;
        public final String userAgent;

        public CustomLiveSource(String name, String url) {
            this(name, url, "");
        }

        public CustomLiveSource(String name, String url, String userAgent) {
            this.name = name == null ? "" : name.trim();
            this.url = url == null ? "" : url.trim();
            this.userAgent = sanitizeCustomUserAgent(userAgent);
        }
    }

    public static String sanitizeCustomUserAgent(String rawUa) {
        if (rawUa == null) return "";
        String cleaned = rawUa.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.length() > 256) cleaned = cleaned.substring(0, 256).trim();
        return cleaned;
    }

    /**
     * Splits an optional inline User-Agent suffix such as {@code
     * https://live.example/tv.m3u|User-Agent=APTV/1.0} or {@code
     * https://live.example/tv.m3u#ua=TiviMate/4.7.0} into {@code [cleanUrl, userAgent]}.
     */
    public static String[] splitLiveUrlAndInlineUa(String rawInput) {
        if (rawInput == null) return new String[] {"", ""};
        String trimmed = rawInput.trim();
        int pipe = trimmed.indexOf('|');
        if (pipe > 0) {
            String urlPart = trimmed.substring(0, pipe).trim();
            String tail = trimmed.substring(pipe + 1).trim();
            return new String[] {urlPart, extractInlineUaValue(tail, true)};
        }
        int hash = trimmed.indexOf('#');
        if (hash > 0) {
            String urlPart = trimmed.substring(0, hash).trim();
            String frag = trimmed.substring(hash + 1).trim();
            String ua = extractInlineUaValue(frag, false);
            if (!ua.isEmpty()) {
                return new String[] {urlPart, ua};
            }
        }
        return new String[] {trimmed, ""};
    }

    private static String extractInlineUaValue(String tail, boolean allowBareValue) {
        if (tail == null || tail.isEmpty()) return "";
        String[] tokens = tail.split("(?:\\|+|&(?!\\s*amp;)(?=\\s*(?i:[a-z0-9_-]+)\\s*[=:]))");
        for (String token : tokens) {
            int eq = token.indexOf('=');
            int colon = token.indexOf(':');
            int sep = (eq > 0 && (colon < 0 || eq < colon)) ? eq : colon;
            if (sep > 0) {
                String k = token.substring(0, sep).trim().toLowerCase(Locale.ROOT);
                String v = token.substring(sep + 1).trim();
                if ("user-agent".equals(k) || "ua".equals(k) || "http-user-agent".equals(k)) {
                    return sanitizeCustomUserAgent(v);
                }
            }
        }
        if (allowBareValue && !tail.contains("=")) {
            return sanitizeCustomUserAgent(tail);
        }
        return "";
    }

    public static final class NamedCatalog {
        public final String sourceName;
        public final LiveCatalog.Catalog catalog;
        final Map<String, String> sourceHeaders;

        public NamedCatalog(String sourceName, LiveCatalog.Catalog catalog) {
            this(sourceName, catalog, Collections.emptyMap());
        }

        NamedCatalog(
                String sourceName, LiveCatalog.Catalog catalog, Map<String, String> sourceHeaders) {
            this.sourceName = sourceName == null ? "" : sourceName.trim();
            this.catalog = catalog;
            this.sourceHeaders = sourceHeaders;
        }
    }

    /**
     * Normalizes a channel title so variants across subscriptions merge into one logical channel.
     */
    public static String canonicalChannelName(String rawName) {
        if (rawName == null) return "未命名频道";
        String s = rawName.trim();
        if (s.isEmpty()) return "未命名频道";
        s = NOISE_BRACKETS.matcher(s).replaceAll(" ").trim();
        if (s.indexOf('＋') >= 0) s = s.replace('＋', '+');
        if (s.startsWith("中央") || s.startsWith("央视")) {
            if (s.contains("体育赛事")) return "CCTV-5+";
            Matcher cm = CCTV_CN_PREFIX.matcher(s);
            if (cm.matches()) {
                int num = parseSmallChineseOrAsciiNumber(cm.group(1));
                boolean plus = cm.group(2) != null;
                if (num == 5 && plus) return "CCTV-5+";
                if (num >= 1 && num <= 17) return "CCTV-" + num;
            }
        }
        String upper = s.toUpperCase(Locale.ROOT);

        if (upper.startsWith("CCTV")) {
            if (CCTV_8K.matcher(upper).matches()) return "CCTV-8K";
            if (CCTV_4K.matcher(upper).matches()) return "CCTV-4K";
            if (CCTV_5_PLUS.matcher(upper).matches()
                    || upper.contains("CCTV5+")
                    || upper.contains("CCTV-5+")
                    || (upper.startsWith("CCTV") && s.contains("体育赛事"))) {
                return "CCTV-5+";
            }
            if (CCTV_4.matcher(upper).matches()) {
                if (s.contains("欧洲") || upper.contains("EURO")) return "CCTV-4欧洲";
                if (s.contains("美洲") || upper.contains("AMER")) return "CCTV-4美洲";
                return "CCTV-4";
            }
            Matcher m = CCTV_NUMERIC.matcher(s);
            if (m.matches()) {
                return "CCTV-" + Integer.parseInt(m.group(1));
            }
        }

        if (upper.startsWith("CGTN")) {
            if (s.contains("纪录") || upper.contains("DOC")) return "CGTN纪录";
            if (s.contains("法语") || upper.contains("FRAN")) return "CGTN法语";
            if (s.contains("西语") || s.contains("西班牙") || upper.contains("ESP")) return "CGTN西语";
            if (s.contains("阿语") || s.contains("阿拉伯") || upper.contains("ARAB")) return "CGTN阿语";
            if (s.contains("俄语") || upper.contains("RUS")) return "CGTN俄语";
            return "CGTN";
        }

        String stripped = TRAILING_QUALITY_TOKENS.matcher(s).replaceAll("").trim();
        if (!stripped.isEmpty()) s = stripped;
        String attachedStripped = ATTACHED_TRAILING_QUALITY.matcher(s).replaceAll("").trim();
        if (!attachedStripped.isEmpty()) s = attachedStripped;

        if (s.contains("卫视")) {
            boolean dedicated4k =
                    SATELLITE_4K.matcher(s).find() && !BRACKET_4K_TAG.matcher(rawName).find();
            int idx = s.indexOf("卫视");
            String prefix = SATELLITE_PREFIX_SEP.matcher(s.substring(0, idx)).replaceAll("").trim();
            if (!prefix.isEmpty() && prefix.length() <= 8) {
                return dedicated4k ? prefix + "卫视4K" : prefix + "卫视";
            }
        }

        return MULTI_SPACE.matcher(s).replaceAll(" ").trim();
    }

    private static int parseSmallChineseOrAsciiNumber(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        String t = raw.trim();
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException ignored) {
        }
        switch (t) {
            case "一":
                return 1;
            case "二":
                return 2;
            case "三":
                return 3;
            case "四":
                return 4;
            case "五":
                return 5;
            case "六":
                return 6;
            case "七":
                return 7;
            case "八":
                return 8;
            case "九":
                return 9;
            case "十":
                return 10;
            case "十一":
                return 11;
            case "十二":
                return 12;
            case "十三":
                return 13;
            case "十四":
                return 14;
            case "十五":
                return 15;
            case "十六":
                return 16;
            case "十七":
                return 17;
            default:
                return -1;
        }
    }

    public static String standardGroupForChannel(String canonicalName, String originalGroup) {
        if (canonicalName != null) {
            if (canonicalName.startsWith("CCTV-") || canonicalName.startsWith("CGTN")) {
                return "央视频道";
            }
            if (canonicalName.endsWith("卫视") || canonicalName.endsWith("卫视4K")) {
                return "卫视频道";
            }
        }
        String g = originalGroup == null ? "" : originalGroup.trim();
        return g.isEmpty() ? "精选频道" : g;
    }

    public static boolean isMulticastUrl(String url) {
        if (url == null) return false;
        String t = url.trim().toLowerCase(Locale.ROOT);
        return t.startsWith("rtp://") || t.startsWith("udp://");
    }

    public static boolean isEmbyLiveUrl(String url) {
        if (url == null) return false;
        return url.trim().toLowerCase(Locale.ROOT).startsWith("mmemby://live?");
    }

    public static boolean isClearKeyScheme(String scheme) {
        if (scheme == null) return false;
        String s = scheme.trim().toLowerCase(Locale.ROOT);
        return s.equals("clearkey")
                || s.equals("org.w3.clearkey")
                || s.equals("e2719d58-a985-b3c9-781a-b030af78d30e");
    }

    /**
     * Converts Kodi ClearKey {@code kidHex:keyHex} (or comma-separated pairs) or raw JWK JSON into
     * canonical ClearKey JSON bytes accepted by Media3 {@code LocalMediaDrmCallback}. Uses a pure
     * Java Base64URL encoder to preserve Android API 23 compatibility.
     */
    public static String normalizeClearKeyJwkJson(String rawLicenseKey) {
        if (rawLicenseKey == null) return null;
        String trimmed = rawLicenseKey.trim();
        if (trimmed.isEmpty()
                || trimmed.regionMatches(true, 0, "http://", 0, 7)
                || trimmed.regionMatches(true, 0, "https://", 0, 8)) {
            return null;
        }
        if (trimmed.startsWith("{")) {
            try {
                JSONObject jwk = new JSONObject(trimmed);
                JSONArray keys = jwk.optJSONArray("keys");
                if (keys != null && keys.length() > 0) {
                    if (!jwk.has("type")) jwk.put("type", "temporary");
                    return jwk.toString();
                }
            } catch (Exception ignored) {
            }
            return null;
        }
        JSONArray keys = new JSONArray();
        for (String entry : trimmed.split("[,;\\s]+")) {
            int colon = entry.indexOf(':');
            if (colon <= 0 || colon >= entry.length() - 1) continue;
            byte[] kidBytes = decodeHex16(entry.substring(0, colon));
            byte[] keyBytes = decodeHex16(entry.substring(colon + 1));
            if (kidBytes == null || keyBytes == null) continue;
            try {
                keys.put(
                        new JSONObject()
                                .put("kty", "oct")
                                .put("kid", base64UrlNoPad(kidBytes))
                                .put("k", base64UrlNoPad(keyBytes)));
            } catch (Exception ignored) {
            }
        }
        if (keys.length() == 0) return null;
        try {
            return new JSONObject().put("keys", keys).put("type", "temporary").toString();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] decodeHex16(String raw) {
        if (raw == null) return null;
        String hex = raw.replace("-", "").trim();
        if (hex.length() != 32) return null;
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static String base64UrlNoPad(byte[] data) {
        final String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        StringBuilder sb = new StringBuilder((data.length * 4 + 2) / 3);
        int i = 0;
        while (i < data.length) {
            int b0 = data[i++] & 0xFF;
            int b1 = i < data.length ? (data[i++] & 0xFF) : -1;
            int b2 = i < data.length ? (data[i++] & 0xFF) : -1;
            sb.append(alphabet.charAt(b0 >>> 2));
            if (b1 < 0) {
                sb.append(alphabet.charAt((b0 & 0x03) << 4));
            } else {
                sb.append(alphabet.charAt(((b0 & 0x03) << 4) | (b1 >>> 4)));
                if (b2 < 0) {
                    sb.append(alphabet.charAt((b1 & 0x0F) << 2));
                } else {
                    sb.append(alphabet.charAt(((b1 & 0x0F) << 2) | (b2 >>> 6)));
                    sb.append(alphabet.charAt(b2 & 0x3F));
                }
            }
        }
        return sb.toString();
    }

    public static String mimeFromKodiProps(Map<String, String> options) {
        if (options == null || options.isEmpty()) return "";
        String manifest = "";
        for (Map.Entry<String, String> e : options.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            if (e.getKey().equalsIgnoreCase("inputstream.adaptive.manifest_type")) {
                manifest = e.getValue().trim().toLowerCase(Locale.ROOT);
                break;
            }
        }
        if (manifest.equals("mpd") || manifest.equals("dash")) return "application/dash+xml";
        if (manifest.equals("hls")) return "application/x-mpegURL";
        if (manifest.equals("ism") || manifest.equals("smooth")) {
            return "application/vnd.ms-sstr+xml";
        }
        return "";
    }

    public static JSONObject buildDrmFromKodiProps(Map<String, String> options) {
        if (options == null || options.isEmpty()) return null;
        String licenseType = "";
        String licenseKey = "";
        for (Map.Entry<String, String> e : options.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) continue;
            String k = e.getKey().trim().toLowerCase(Locale.ROOT);
            if (k.equals("inputstream.adaptive.license_type")) {
                licenseType = e.getValue().trim();
            } else if (k.equals("inputstream.adaptive.license_key")) {
                licenseKey = e.getValue().trim();
            }
        }
        if (licenseType.isEmpty() || licenseKey.isEmpty()) return null;
        try {
            JSONObject drm = new JSONObject();
            String scheme = isClearKeyScheme(licenseType) ? "clearkey" : licenseType;
            drm.put("scheme", scheme);
            if (isClearKeyScheme(licenseType)) {
                String jwk = normalizeClearKeyJwkJson(licenseKey);
                if (jwk != null) {
                    drm.put("clearKeyJson", jwk);
                    return drm;
                }
            }
            // Kodi license_key format: url|Header1=Val1&Header2=Val2|post|resp
            String[] sections = licenseKey.split("\\|");
            String urlPart = sections[0].trim();
            if (urlPart.regionMatches(true, 0, "http://", 0, 7)
                    || urlPart.regionMatches(true, 0, "https://", 0, 8)) {
                drm.put("licenseUrl", urlPart);
                if (sections.length >= 2 && !sections[1].trim().isEmpty()) {
                    JSONObject headers = new JSONObject();
                    for (String kv : sections[1].split("&")) {
                        int eq = kv.indexOf('=');
                        if (eq > 0) {
                            String hk = kv.substring(0, eq).trim();
                            String hv = kv.substring(eq + 1).trim();
                            if (!hk.isEmpty() && !hv.isEmpty()) headers.put(hk, hv);
                        }
                    }
                    if (headers.length() > 0) drm.put("headers", headers);
                }
                return drm;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Normalizes user-entered {@code udpxy} / {@code rtp2httpd} base address, e.g. {@code
     * udpxy.test:4022} -> {@code http://udpxy.test:4022}. Returns empty string when blank, or
     * throws {@link IllegalArgumentException} when malformed.
     */
    public static String normalizeUdpxyBase(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        if (!t.regionMatches(true, 0, "http://", 0, 7)
                && !t.regionMatches(true, 0, "https://", 0, 8)) {
            t = "http://" + t;
        }
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        if (t.toLowerCase(Locale.ROOT).endsWith("/rtp")
                || t.toLowerCase(Locale.ROOT).endsWith("/udp")) {
            t = t.substring(0, t.length() - 4);
        }
        URI uri;
        try {
            uri = URI.create(t);
        } catch (Exception e) {
            throw new IllegalArgumentException("组播代理地址格式无效");
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || host == null
                || host.isEmpty()) {
            throw new IllegalArgumentException("请输入有效的 udpxy 地址（例如 http://…:4022）");
        }
        return t;
    }

    /**
     * Rewrites {@code rtp://[@]239.x.x.x:port} or {@code udp://[@]239.x.x.x:port} to {@code
     * http://<udpxy>/rtp/239.x.x.x:port}. Leaves non-multicast URLs unchanged.
     */
    public static String rewriteMulticastUrl(String rawUrl, String udpxyBase) {
        if (rawUrl == null) return "";
        String trimmed = rawUrl.trim();
        if (!isMulticastUrl(trimmed)) return trimmed;
        String base;
        try {
            base = normalizeUdpxyBase(udpxyBase);
        } catch (Exception e) {
            return trimmed;
        }
        if (base.isEmpty()) return trimmed;
        String proto = trimmed.substring(0, 3).toLowerCase(Locale.ROOT);
        String rest = trimmed.substring(6).trim();
        if (rest.startsWith("@")) rest = rest.substring(1);
        while (rest.startsWith("/")) rest = rest.substring(1);
        if (rest.isEmpty()) return trimmed;
        return base + "/" + proto + "/" + rest;
    }

    public static boolean isIpv6LiteralUrl(String url) {
        if (url == null) return false;
        String t = url.trim();
        int schemeIdx = t.indexOf("://");
        if (schemeIdx < 0) return false;
        String after = t.substring(schemeIdx + 3);
        int at = after.indexOf('@');
        int slash = after.indexOf('/');
        if (at >= 0 && (slash < 0 || at < slash)) {
            after = after.substring(at + 1);
        }
        return after.startsWith("[");
    }

    public static boolean isIpv6Stream(String url, String label) {
        if (isIpv6LiteralUrl(url)) return true;
        String combined =
                ((url == null ? "" : url) + " " + (label == null ? "" : label))
                        .toUpperCase(Locale.ROOT);
        return combined.contains("IPV6") || V6_TOKEN.matcher(combined).find();
    }

    public static boolean hasGlobalIpv6Connectivity() {
        long now = System.currentTimeMillis();
        if (now - ipv6CheckedAtMs < 60000L) return cachedHasIpv6;
        boolean found = false;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements() && !found) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet6Address
                            && !addr.isLoopbackAddress()
                            && !addr.isLinkLocalAddress()
                            && !addr.isSiteLocalAddress()
                            && !addr.isMulticastAddress()) {
                        byte[] raw = addr.getAddress();
                        // Exclude ULA fc00::/7; require Global Unicast 2000::/3
                        if (raw != null && raw.length == 16 && (raw[0] & 0xE0) == 0x20) {
                            found = true;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        cachedHasIpv6 = found;
        ipv6CheckedAtMs = now;
        return found;
    }

    public static int scoreStream(
            LiveCatalog.Stream stream,
            String channelHint,
            String udpxyBase,
            boolean hasIpv6,
            Map<String, Metrics> metricsMap,
            boolean preferHighQuality,
            long nowMs) {
        if (stream == null || stream.url == null || stream.url.isEmpty()) return -10000;
        String rawUrl = stream.url.trim();
        boolean rawMulticast = isMulticastUrl(rawUrl);
        String effectiveUrl = rewriteMulticastUrl(rawUrl, udpxyBase);
        if (rawMulticast && isMulticastUrl(effectiveUrl)) {
            // Un-rewritten multicast cannot play directly in HTTP/ExoPlayer without udpxy
            return -5000;
        }
        if (!hasIpv6 && isIpv6LiteralUrl(effectiveUrl)) {
            return -4000;
        }
        int score = 0;
        if (rawMulticast && !isMulticastUrl(effectiveUrl)) {
            // Local LAN udpxy unicast relay: carrier broadcast 1080i50/4K
            score += 2800;
        } else if (isEmbyLiveUrl(rawUrl)) {
            // Self-hosted Emby / Jellyfin Live TV tuner gateway
            score += 2600;
        }
        Metrics m = metricsMap == null ? null : metricsMap.get(metricKey(effectiveUrl));
        if (m != null) {
            if (m.failCount > 0 && nowMs - m.failAt <= FAILURE_COOLDOWN_MS) {
                score -= 1500 * Math.min(3, m.failCount);
            }
            int longEdge = m.maxEdge();
            int shortEdge = m.minEdge();
            if (longEdge >= 3800 || shortEdge >= 2000) score += preferHighQuality ? 3200 : 1200;
            else if (longEdge >= 2500 || shortEdge >= 1400)
                score += preferHighQuality ? 2700 : 1100;
            else if (longEdge >= 1900 || shortEdge >= 1000)
                score += preferHighQuality ? 2400 : 1000;
            else if (longEdge >= 1200 || shortEdge >= 700) score += 900;
            else if (longEdge > 0) score += 200;
            if (m.firstFrameMs > 0 && m.firstFrameMs <= 1500) score += 180;
            else if (m.firstFrameMs > 1500 && m.firstFrameMs <= 3500) score += 80;
        }

        if (preferHighQuality) {
            String combined =
                    ((stream.label == null ? "" : stream.label)
                                    + " "
                                    + (channelHint == null ? "" : channelHint)
                                    + " "
                                    + rawUrl)
                            .toUpperCase(Locale.ROOT);
            boolean measuredLow = m != null && m.maxEdge() > 0 && m.maxEdge() < 1500;
            if (!measuredLow) {
                if (combined.contains("8K")
                        || combined.contains("4K")
                        || combined.contains("UHD")
                        || combined.contains("2160")) {
                    score += 1800;
                } else if (combined.contains("1080")
                        || combined.contains("FHD")
                        || combined.contains("蓝光")
                        || combined.contains("原画")
                        || combined.contains("超清")
                        || combined.contains("HEVC")
                        || combined.contains("50FPS")
                        || combined.contains("60FPS")) {
                    score += 1300;
                } else if (combined.contains("高清") || HD_TOKEN.matcher(combined).find()) {
                    score += 550;
                }
            }
            if (combined.contains("720")
                    || combined.contains("标清")
                    || combined.contains("流畅")
                    || SD_TOKEN.matcher(combined).find()) {
                score -= 300;
            }
            if (hasIpv6 && isIpv6Stream(effectiveUrl, stream.label)) {
                score += 450;
            }
        }
        return score;
    }

    public static List<LiveCatalog.Stream> rankStreams(
            List<LiveCatalog.Stream> streams,
            String channelHint,
            String udpxyBase,
            boolean hasIpv6,
            Map<String, Metrics> metricsMap,
            boolean preferHighQuality) {
        if (streams == null || streams.size() <= 1) {
            return streams == null ? Collections.emptyList() : new ArrayList<>(streams);
        }
        final long nowMs = System.currentTimeMillis();
        final List<IndexedStream> indexed = new ArrayList<>(streams.size());
        for (int i = 0; i < streams.size(); i++) {
            LiveCatalog.Stream s = streams.get(i);
            int sc =
                    scoreStream(
                            s,
                            channelHint,
                            udpxyBase,
                            hasIpv6,
                            metricsMap,
                            preferHighQuality,
                            nowMs);
            indexed.add(new IndexedStream(s, i, sc));
        }
        Collections.sort(
                indexed,
                (a, b) -> {
                    if (b.score != a.score) return Integer.compare(b.score, a.score);
                    return Integer.compare(a.originalIndex, b.originalIndex);
                });
        List<LiveCatalog.Stream> out = new ArrayList<>(indexed.size());
        for (IndexedStream item : indexed) out.add(item.stream);
        return out;
    }

    private static final class IndexedStream {
        final LiveCatalog.Stream stream;
        final int originalIndex;
        final int score;

        IndexedStream(LiveCatalog.Stream stream, int originalIndex, int score) {
            this.stream = stream;
            this.originalIndex = originalIndex;
            this.score = score;
        }
    }

    public static String extractStaticQualityTag(String label, String url) {
        String s =
                ((label == null ? "" : label) + " " + (url == null ? "" : url))
                        .toUpperCase(Locale.ROOT);
        if (s.contains("8K")) return "8K";
        if (s.contains("4K") || s.contains("UHD") || s.contains("2160")) return "4K";
        if (EXPLICIT_RASTER_DIM.matcher(label == null ? "" : label).find()) {
            // Do not misclassify explicit raster labels such as 720x576 or 1920x1080 interlaced as
            // 720P/1080P.
            return "";
        }
        if (s.contains("1080") || s.contains("FHD") || s.contains("蓝光") || s.contains("原画")) {
            if (s.contains("1080I") || s.contains("隔行")) return "1080I";
            return "1080P";
        }
        if (s.contains("720")
                && !s.contains("720×576")
                && !s.contains("720X576")
                && !s.contains("720*576")
                && !s.contains("720×480")
                && !s.contains("720X480")
                && !s.contains("720*480")) {
            return "720P";
        }
        if (s.contains("超清") || s.contains("高清") || HD_TOKEN.matcher(s).find()) {
            return "HD";
        }
        return "";
    }

    public static String formatStreamDisplayLabel(
            int index,
            LiveCatalog.Stream stream,
            String udpxyBase,
            Map<String, Metrics> metricsMap) {
        StringBuilder sb = new StringBuilder();
        String baseLabel = stream != null && stream.label != null ? stream.label.trim() : "";
        String srcName =
                stream != null && stream.sourceName != null ? stream.sourceName.trim() : "";
        if (baseLabel.isEmpty()) {
            if (!srcName.isEmpty()) sb.append(srcName).append(" · 线路 ").append(index + 1);
            else sb.append("线路 ").append(index + 1);
        } else {
            if (!srcName.isEmpty() && !baseLabel.contains(srcName)) {
                sb.append(srcName).append(" · ");
            }
            sb.append(baseLabel);
        }
        if (stream == null) return sb.toString();
        String rawUrl = stream.url == null ? "" : stream.url.trim();
        String effectiveUrl = rewriteMulticastUrl(rawUrl, udpxyBase);
        List<String> tags = new ArrayList<>();
        String upperBase = baseLabel.toUpperCase(Locale.ROOT);
        if (isWebLiveUrl(rawUrl)) {
            if (!upperBase.contains("网页") && !upperBase.contains("兼容")) tags.add("兼容网页");
        } else if (isMulticastUrl(rawUrl)) {
            tags.add(isMulticastUrl(effectiveUrl) ? "组播(需udpxy)" : "组播单播");
        } else if (isEmbyLiveUrl(rawUrl)) {
            if (!upperBase.contains("EMBY")) tags.add("Emby直连");
        } else if (isIpv6Stream(effectiveUrl, baseLabel) && !upperBase.contains("IPV6")) {
            tags.add("IPv6");
        }
        if (effectiveDrm(stream, null) != null && !upperBase.contains("CLEARKEY")) {
            tags.add("DASH高清");
        }
        Metrics m = metricsMap == null ? null : metricsMap.get(metricKey(effectiveUrl));
        String measured = m == null ? "" : m.resolutionBadge();
        if (!measured.isEmpty()) {
            tags.add(measured);
        } else {
            String qTag = extractStaticQualityTag(baseLabel, rawUrl);
            if (!qTag.isEmpty() && !upperBase.contains(qTag)) {
                tags.add(qTag);
            }
        }
        for (String tag : tags) {
            sb.append(" · ").append(tag);
        }
        return sb.toString();
    }

    /** Merges multiple parsed live catalogs into one deduplicated, quality-ranked catalog. */
    public static LiveCatalog.Catalog mergeCatalogs(
            List<NamedCatalog> inputs,
            String udpxyBase,
            boolean hasIpv6,
            Map<String, Metrics> metricsMap,
            boolean preferHighQuality) {
        LiveCatalog.Catalog merged = new LiveCatalog.Catalog();
        merged.origin = MERGED_SOURCE_URL;
        final String mergedScopeDigest = sha256Hex("src:" + MERGED_SOURCE_URL).substring(0, 16);
        Map<String, LiveCatalog.Group> groupMap = new LinkedHashMap<>();
        for (String preset : new String[] {"央视频道", "卫视频道"}) {
            LiveCatalog.Group g = new LiveCatalog.Group();
            g.name = preset;
            groupMap.put(preset, g);
        }
        Map<String, LiveCatalog.Channel> channelByCanonical = new LinkedHashMap<>();
        Map<String, Set<String>> seenUrlsByCanonical = new LinkedHashMap<>();

        Set<String> mergedEpgUrls = new java.util.LinkedHashSet<>();
        if (inputs != null) {
            for (NamedCatalog named : inputs) {
                if (named == null || named.catalog == null) continue;
                List<String> feedEpgs = LiveCatalog.declaredEpgUrls(named.catalog);
                if (!feedEpgs.isEmpty()) {
                    boolean first = mergedEpgUrls.isEmpty();
                    mergedEpgUrls.addAll(feedEpgs);
                    if (first) {
                        merged.epgHeaders.putAll(named.sourceHeaders);
                    }
                }
                for (LiveCatalog.Group srcGroup : named.catalog.groups) {
                    for (LiveCatalog.Channel srcCh : srcGroup.channels) {
                        if (srcCh.streams.isEmpty()) continue;
                        String canon = canonicalChannelName(srcCh.name);
                        String targetGroupName = standardGroupForChannel(canon, srcGroup.name);
                        LiveCatalog.Channel target = channelByCanonical.get(canon);
                        if (target == null) {
                            target = new LiveCatalog.Channel();
                            target.name = canon;
                            target.id = srcCh.id;
                            target.logo = srcCh.logo;
                            target.sourceGroup = targetGroupName;
                            target.sourceScopeDigest = mergedScopeDigest;
                            copySharedChannelDisplayOptions(target.options, srcCh.options);
                            channelByCanonical.put(canon, target);
                            seenUrlsByCanonical.put(canon, new HashSet<>());
                            LiveCatalog.Group grp = groupMap.get(targetGroupName);
                            if (grp == null) {
                                grp = new LiveCatalog.Group();
                                grp.name = targetGroupName;
                                groupMap.put(targetGroupName, grp);
                            }
                            grp.channels.add(target);
                        } else {
                            if (target.logo.isEmpty() && !srcCh.logo.isEmpty()) {
                                target.logo = srcCh.logo;
                            }
                            if (target.id.isEmpty() && !srcCh.id.isEmpty()) {
                                target.id = srcCh.id;
                            }
                            String incomingEpg = srcCh.options.get("epg");
                            if (incomingEpg != null
                                    && !incomingEpg.trim().isEmpty()
                                    && (!target.options.containsKey("epg")
                                            || target.options.get("epg").trim().isEmpty())) {
                                target.options.put("epg", incomingEpg.trim());
                            }
                            for (String optKey : new String[] {"tvg-name"}) {
                                String incomingVal = srcCh.options.get(optKey);
                                if (incomingVal != null
                                        && !incomingVal.trim().isEmpty()
                                        && (!target.options.containsKey(optKey)
                                                || target.options.get(optKey).trim().isEmpty())) {
                                    target.options.put(optKey, incomingVal.trim());
                                }
                            }
                        }
                        Set<String> seenUrls = seenUrlsByCanonical.get(canon);
                        String rawBadgeHint = extractStaticQualityTag(srcCh.name, "");
                        for (LiveCatalog.Stream s : srcCh.streams) {
                            if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
                            String dedupKey =
                                    streamDedupKey(s, srcCh.options, udpxyBase, named.sourceName);
                            if (!seenUrls.add(dedupKey)) continue;
                            LiveCatalog.Stream copy = new LiveCatalog.Stream();
                            copy.url = s.url;
                            copy.sourceName = named.sourceName;
                            copy.rawChannelName = srcCh.name == null ? "" : srcCh.name;
                            copy.rawChannelId = srcCh.id == null ? "" : srcCh.id;
                            copy.headers.putAll(s.headers);
                            copy.options.putAll(s.options);
                            copyPerStreamChannelMetadata(copy, srcCh);
                            StringBuilder lbl = new StringBuilder();
                            if (!named.sourceName.isEmpty()) lbl.append(named.sourceName);
                            if (s.label != null && !s.label.trim().isEmpty()) {
                                if (lbl.length() > 0) lbl.append(" ");
                                lbl.append(s.label.trim());
                            } else if (!rawBadgeHint.isEmpty()) {
                                if (lbl.length() > 0) lbl.append(" ");
                                lbl.append(rawBadgeHint);
                            }
                            copy.label = lbl.toString();
                            target.streams.add(copy);
                        }
                    }
                }
            }
        }

        if (!mergedEpgUrls.isEmpty()) {
            StringBuilder joined = new StringBuilder();
            int count = 0;
            for (String u : mergedEpgUrls) {
                if (joined.length() > 0) joined.append(',');
                joined.append(u);
                if (++count >= 6) break;
            }
            merged.options.put("x-tvg-url", joined.toString());
        }

        for (LiveCatalog.Group g : groupMap.values()) {
            if (g.channels.isEmpty()) continue;
            if ("央视频道".equals(g.name)) {
                Collections.sort(
                        g.channels,
                        (a, b) -> Integer.compare(cctvSortOrder(a.name), cctvSortOrder(b.name)));
            }
            for (LiveCatalog.Channel ch : g.channels) {
                List<LiveCatalog.Stream> ranked =
                        rankStreams(
                                ch.streams,
                                ch.name,
                                udpxyBase,
                                hasIpv6,
                                metricsMap,
                                preferHighQuality);
                ch.streams.clear();
                ch.streams.addAll(ranked);
            }
            merged.groups.add(g);
        }
        markCatalogLegacyFavoriteAmbiguity(merged);
        return merged;
    }

    private static int cctvSortOrder(String name) {
        if (name == null) return 999;
        if ("CCTV-4K".equals(name)) return 18;
        if ("CCTV-8K".equals(name)) return 19;
        if ("CCTV-5+".equals(name)) return 6;
        if ("CCTV-4欧洲".equals(name)) return 41;
        if ("CCTV-4美洲".equals(name)) return 42;
        if (name.startsWith("CCTV-")) {
            try {
                int n = Integer.parseInt(name.substring(5));
                return n <= 5 ? n : n + 1;
            } catch (Exception ignored) {
            }
        }
        if (name.startsWith("CGTN")) return 100;
        return 500;
    }

    /** Ranks streams inside a single catalog in place. */
    public static void rankCatalogInPlace(
            LiveCatalog.Catalog catalog,
            String udpxyBase,
            boolean hasIpv6,
            Map<String, Metrics> metricsMap,
            boolean preferHighQuality) {
        if (catalog == null) return;
        for (LiveCatalog.Group g : catalog.groups) {
            for (LiveCatalog.Channel ch : g.channels) {
                if (ch.streams.size() <= 1) continue;
                List<LiveCatalog.Stream> ranked =
                        rankStreams(
                                ch.streams,
                                ch.name,
                                udpxyBase,
                                hasIpv6,
                                metricsMap,
                                preferHighQuality);
                ch.streams.clear();
                ch.streams.addAll(ranked);
            }
        }
    }

    private static final String[] STREAM_CHANNEL_META_KEYS = {
        "catchup",
        "catchup-source",
        "catchup-days",
        "tvg-name",
        "epg",
        "playerType",
        "click",
        "inputstream.adaptive.manifest_type",
        "inputstream.adaptive.license_type",
        "inputstream.adaptive.license_key"
    };

    private static boolean isPerStreamPlaybackOptionKey(String key) {
        if (key == null || key.isEmpty()) return false;
        return key.equalsIgnoreCase("playerType")
                || key.equalsIgnoreCase("click")
                || key.equalsIgnoreCase("inputstream.adaptive.manifest_type")
                || key.equalsIgnoreCase("inputstream.adaptive.license_type")
                || key.equalsIgnoreCase("inputstream.adaptive.license_key")
                || key.equalsIgnoreCase("catchup")
                || key.equalsIgnoreCase("catchup-source")
                || key.equalsIgnoreCase("catchup-days");
    }

    private static void copySharedChannelDisplayOptions(
            Map<String, String> targetOptions, Map<String, String> srcOptions) {
        if (targetOptions == null || srcOptions == null || srcOptions.isEmpty()) return;
        for (Map.Entry<String, String> entry : srcOptions.entrySet()) {
            String k = entry.getKey();
            if (k == null || isPerStreamPlaybackOptionKey(k)) continue;
            targetOptions.put(k, entry.getValue());
        }
    }

    private static void copyPerStreamChannelMetadata(
            LiveCatalog.Stream targetStream, LiveCatalog.Channel srcChannel) {
        if (targetStream == null) return;
        targetStream.hasOwnChannelMeta = true;
        if (srcChannel == null || srcChannel.options.isEmpty()) return;
        for (String key : STREAM_CHANNEL_META_KEYS) {
            String val = optionIgnoreCase(srcChannel.options, key);
            if (!val.isEmpty()) {
                targetStream.channelOptions.put(key, val);
            }
        }
    }

    static String effectiveStreamOption(
            LiveCatalog.Stream stream, Map<String, String> fallbackChannelOptions, String key) {
        if (stream != null) {
            String v = optionIgnoreCase(stream.options, key);
            if (!v.isEmpty()) return v;
            v = optionIgnoreCase(stream.channelOptions, key);
            if (!v.isEmpty()) return v;
            if (stream.hasOwnChannelMeta && isPerStreamPlaybackOptionKey(key)) return "";
        }
        return optionIgnoreCase(fallbackChannelOptions, key);
    }

    static String effectiveMime(
            LiveCatalog.Stream stream, Map<String, String> fallbackChannelOptions) {
        if (stream != null) {
            String m = mimeFromKodiProps(stream.options);
            if (!m.isEmpty()) return m;
            m = mimeFromKodiProps(stream.channelOptions);
            if (!m.isEmpty()) return m;
            if (stream.hasOwnChannelMeta) return "";
        }
        return mimeFromKodiProps(fallbackChannelOptions);
    }

    static JSONObject effectiveDrm(
            LiveCatalog.Stream stream, Map<String, String> fallbackChannelOptions) {
        if (stream != null) {
            JSONObject d = buildDrmFromKodiProps(stream.options);
            if (d != null) return d;
            d = buildDrmFromKodiProps(stream.channelOptions);
            if (d != null) return d;
            if (stream.hasOwnChannelMeta) return null;
        }
        return buildDrmFromKodiProps(fallbackChannelOptions);
    }

    /**
     * Source-scoped non-secret line digest combining stable URL metric key, normalized full
     * headers, effective {@code playerType}, DRM/MIME/click config, and web-compatible flag.
     * Survives volatile query token rotation while distinguishing same-URL streams with different
     * headers or playback options.
     */
    static String streamLineDigest(
            String sourceScopeDigest,
            LiveCatalog.Stream stream,
            Map<String, String> fallbackChannelOptions,
            String udpxyBase) {
        if (stream == null || stream.url == null || stream.url.trim().isEmpty()) return "";
        String effective = rewriteMulticastUrl(stream.url.trim(), udpxyBase);
        String metric = metricKey(effective);
        StringBuilder sb = new StringBuilder(160);
        sb.append("ln:")
                .append(sourceScopeDigest == null ? "" : sourceScopeDigest.trim())
                .append('\n');
        sb.append("m=").append(metric).append('\n');
        sb.append("w=").append(isWebLiveUrl(effective) ? "1" : "0").append('\n');
        if (!stream.headers.isEmpty()) {
            Map<String, String> sorted = new java.util.TreeMap<>();
            for (Map.Entry<String, String> e : stream.headers.entrySet()) {
                if (e.getKey() == null) continue;
                String hk = e.getKey().trim().toLowerCase(Locale.ROOT);
                String hv = e.getValue() == null ? "" : e.getValue().trim();
                if (!hk.isEmpty() && !hv.isEmpty()) sorted.put(hk, hv);
            }
            for (Map.Entry<String, String> e : sorted.entrySet()) {
                sb.append("h:").append(e.getKey()).append('=').append(e.getValue()).append('\n');
            }
        }
        String playerType = effectiveStreamOption(stream, fallbackChannelOptions, "playerType");
        if (!playerType.isEmpty()) sb.append("pt=").append(playerType).append('\n');
        String click = effectiveStreamOption(stream, fallbackChannelOptions, "click");
        if (!click.isEmpty()) sb.append("click=").append(click).append('\n');
        String mime = effectiveMime(stream, fallbackChannelOptions);
        if (!mime.isEmpty()) sb.append("mime=").append(mime).append('\n');
        JSONObject drm = effectiveDrm(stream, fallbackChannelOptions);
        if (drm != null) sb.append("drm=").append(drm.toString()).append('\n');
        return sha256Hex(sb.toString());
    }

    /**
     * Production preference resolver shared by ordinary channel playback and auto-play. Matches
     * exact source-scoped {@link #streamLineDigest} first (distinguishing same-URL streams with
     * different headers or playerType), and falls back to legacy URL-only {@code metricKey} ONLY
     * when that metricKey uniquely identifies a single selectable line.
     */
    static LiveCatalog.Stream resolvePreferredStream(
            List<QualityLine> qualityLines,
            String sourceScopeDigest,
            Map<String, String> fallbackChannelOptions,
            String preferredLineDigest,
            String legacyMetricKey,
            String udpxyBase) {
        if (qualityLines == null || qualityLines.isEmpty()) return null;
        String digest = preferredLineDigest == null ? "" : preferredLineDigest.trim();
        if (!digest.isEmpty()) {
            for (QualityLine line : qualityLines) {
                if (line == null || line.stream == null) continue;
                if (digest.equals(
                        streamLineDigest(
                                sourceScopeDigest,
                                line.stream,
                                fallbackChannelOptions,
                                udpxyBase))) {
                    return line.stream;
                }
            }
        }
        String legacy = legacyMetricKey == null ? "" : legacyMetricKey.trim();
        if (!legacy.isEmpty()) {
            LiveCatalog.Stream uniqueHit = null;
            for (QualityLine line : qualityLines) {
                if (line == null || line.stream == null || line.stream.url == null) continue;
                String origin = rewriteMulticastUrl(line.stream.url.trim(), udpxyBase);
                if (legacy.equals(metricKey(origin))) {
                    if (uniqueHit != null)
                        return null; // Ambiguous same-URL lines -> refuse legacy fallback
                    uniqueHit = line.stream;
                }
            }
            return uniqueHit;
        }
        return null;
    }

    private static String optionIgnoreCase(Map<String, String> options, String wantedKey) {
        if (options == null || options.isEmpty() || wantedKey == null) return "";
        String direct = options.get(wantedKey);
        if (direct != null && !direct.trim().isEmpty()) return direct.trim();
        for (Map.Entry<String, String> e : options.entrySet()) {
            if (e.getKey() != null
                    && e.getKey().equalsIgnoreCase(wantedKey)
                    && e.getValue() != null
                    && !e.getValue().trim().isEmpty()) {
                return e.getValue().trim();
            }
        }
        return "";
    }

    /**
     * Exact stream deduplication digest combining effective URL (including full query parameters),
     * normalized header names with full header values, play options, DRM/MIME metadata,
     * proxy/account context, and catchup template configuration. Returns a SHA-256 hex digest so
     * tokens, Cookies, Authorization headers, and full URLs are never exposed in logs, memory, or
     * UI.
     */
    public static String streamDedupKey(
            LiveCatalog.Stream stream,
            Map<String, String> fallbackChannelOptions,
            String udpxyBase,
            String contextKey) {
        if (stream == null || stream.url == null) return "";
        String rawUrl = stream.url.trim();
        String effectiveUrl = rewriteMulticastUrl(rawUrl, udpxyBase);
        StringBuilder payload = new StringBuilder(256);
        payload.append("u=").append(effectiveUrl).append('\n');

        // Normalized header names + full values (order-independent)
        if (!stream.headers.isEmpty()) {
            Map<String, String> normHeaders = new java.util.TreeMap<>();
            for (Map.Entry<String, String> e : stream.headers.entrySet()) {
                if (e.getKey() == null) continue;
                String hk = e.getKey().trim().toLowerCase(Locale.ROOT);
                String hv = e.getValue() == null ? "" : e.getValue().trim();
                if (!hk.isEmpty() && !hv.isEmpty()) {
                    normHeaders.put(hk, hv);
                }
            }
            for (Map.Entry<String, String> e : normHeaders.entrySet()) {
                payload.append("h:")
                        .append(e.getKey())
                        .append('=')
                        .append(e.getValue())
                        .append('\n');
            }
        }

        // Play options (order-independent)
        if (!stream.options.isEmpty()) {
            Map<String, String> normOpts = new java.util.TreeMap<>();
            for (Map.Entry<String, String> e : stream.options.entrySet()) {
                if (e.getKey() == null) continue;
                String ok = e.getKey().trim().toLowerCase(Locale.ROOT);
                String ov = e.getValue() == null ? "" : e.getValue().trim();
                if (!ok.isEmpty() && !ov.isEmpty()) {
                    normOpts.put(ok, ov);
                }
            }
            for (Map.Entry<String, String> e : normOpts.entrySet()) {
                payload.append("o:")
                        .append(e.getKey())
                        .append('=')
                        .append(e.getValue())
                        .append('\n');
            }
        }

        // Effective playerType / click / DRM / MIME (stream.options -> stream.channelOptions ->
        // fallbackChannelOptions)
        String effPlayerType = effectiveStreamOption(stream, fallbackChannelOptions, "playerType");
        if (!effPlayerType.isEmpty()) payload.append("pt=").append(effPlayerType).append('\n');
        String effClick = effectiveStreamOption(stream, fallbackChannelOptions, "click");
        if (!effClick.isEmpty()) payload.append("ck=").append(effClick).append('\n');
        String mime = effectiveMime(stream, fallbackChannelOptions);
        if (!mime.isEmpty()) payload.append("m=").append(mime).append('\n');
        JSONObject drm = effectiveDrm(stream, fallbackChannelOptions);
        if (drm != null) payload.append("d=").append(drm.toString()).append('\n');

        // Proxy / account context
        if (contextKey != null && !contextKey.trim().isEmpty()) {
            payload.append("c=").append(contextKey.trim()).append('\n');
        }
        if (ProxyAddress.isSourceProxy(rawUrl)) {
            payload.append("px=1\n");
        }
        if (isEmbyLiveUrl(rawUrl)) {
            payload.append("emby=1\n");
        }

        // Catchup template config (prefer stream's own provenance -> stream.options -> channel
        // fallback)
        for (String ck : new String[] {"catchup", "catchup-source", "catchup-days"}) {
            String cv = optionIgnoreCase(stream.channelOptions, ck);
            if (cv.isEmpty()) cv = optionIgnoreCase(stream.options, ck);
            if (cv.isEmpty() && !stream.hasOwnChannelMeta && stream.channelOptions.isEmpty()) {
                cv = optionIgnoreCase(fallbackChannelOptions, ck);
            }
            if (!cv.isEmpty()) {
                payload.append("cu:").append(ck).append('=').append(cv).append('\n');
            }
        }
        return sha256Hex(payload.toString());
    }

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final ThreadLocal<MessageDigest> SHA256_LOCAL =
            new ThreadLocal<MessageDigest>() {
                @Override
                protected MessageDigest initialValue() {
                    try {
                        return MessageDigest.getInstance("SHA-256");
                    } catch (Exception e) {
                        return null;
                    }
                }
            };

    private static byte[] sha256Bytes(String text) throws Exception {
        MessageDigest md = SHA256_LOCAL.get();
        if (md != null) {
            md.reset();
            return md.digest(text.getBytes(StandardCharsets.UTF_8));
        }
        return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String bytesToHex(byte[] bytes, int byteLen) {
        int n = Math.min(byteLen, bytes.length);
        char[] out = new char[n * 2];
        for (int i = 0; i < n; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX_DIGITS[v >>> 4];
            out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
        }
        return new String(out);
    }

    static String sha256Hex(String input) {
        String text = input == null ? "" : input;
        try {
            byte[] digest = sha256Bytes(text);
            return bytesToHex(digest, digest.length);
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }

    /**
     * Returns {@code true} for empty, purely numeric, or anonymous placeholder channel titles that
     * must NEVER be auto-merged inside a single source.
     */
    public static boolean isAnonymousOrPlaceholderName(String rawName) {
        if (rawName == null) return true;
        String normalized = normalizeWidthAndSpaces(rawName);
        if (normalized.isEmpty()) return true;
        return ANONYMOUS_PLACEHOLDER_NAME.matcher(normalized).matches();
    }

    private static String normalizeWidthAndSpaces(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\u3000' || Character.isWhitespace(c)) {
                sb.append(' ');
            } else if (c >= '\uFF01' && c <= '\uFF5E') {
                sb.append((char) (c - 0xFEE0));
            } else {
                sb.append(c);
            }
        }
        return MULTI_SPACE.matcher(sb.toString()).replaceAll(" ").trim();
    }

    /**
     * Strips ONLY strictly whitelisted non-4K/8K resolution, scan-mode, frame-rate, codec, and
     * quality tokens inside bracketed groups while preserving semantic qualifiers (such as {@code
     * 备选}, region, language, timeshift, {@code 4K}/{@code 8K}, or unknown suffixes).
     */
    private static String stripQualitySegmentsFromBrackets(
            String input, boolean preserveOriginalBrackets) {
        if (input == null || input.isEmpty()) return "";
        Matcher m = SINGLE_SOURCE_BRACKET_GROUP.matcher(input);
        StringBuffer sb = new StringBuffer(input.length());
        boolean matchedAny = false;
        while (m.find()) {
            matchedAny = true;
            String open = m.group(1);
            String inner = m.group(2);
            String close = m.group(3);
            String normalizedInner = RES_DIM_SPACING.matcher(inner).replaceAll("$1×$3").trim();
            String[] parts = normalizedInner.split("[\\s·/|,、\\-]+");
            List<String> kept = new ArrayList<>(parts.length);
            int strippedCount = 0;
            for (String p : parts) {
                String t = p == null ? "" : p.trim();
                if (t.isEmpty()) continue;
                if (SINGLE_SOURCE_QUALITY_SEGMENT.matcher(t).matches()) {
                    strippedCount++;
                } else {
                    kept.add(t);
                }
            }
            if (strippedCount == 0) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            } else if (kept.isEmpty()) {
                m.appendReplacement(sb, " ");
            } else {
                StringBuilder joined = new StringBuilder();
                for (int i = 0; i < kept.size(); i++) {
                    if (i > 0) joined.append('·');
                    joined.append(kept.get(i));
                }
                String rebuilt =
                        preserveOriginalBrackets ? (open + joined + close) : (" (" + joined + ") ");
                m.appendReplacement(sb, Matcher.quoteReplacement(rebuilt));
            }
        }
        if (!matchedAny) return input;
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Extracts explicit resolution, scan-mode, and technical quality tokens from a raw channel name
     * (e.g. {@code CCTV-1（备选·1920×1080·隔行） -> "1920×1080 · 隔行"}) so merged line menus retain
     * clarity and scan-mode metadata while keeping semantic qualifiers out of the line tag.
     */
    public static String extractTechnicalQualityLabel(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) return "";
        String s = normalizeWidthAndSpaces(rawName);
        if (s.isEmpty()) return "";
        List<String> tokens = new ArrayList<>(4);
        Set<String> seenLower = new HashSet<>(4);
        Matcher bm = SINGLE_SOURCE_BRACKET_GROUP.matcher(s);
        while (bm.find()) {
            String normalizedInner =
                    RES_DIM_SPACING.matcher(bm.group(2)).replaceAll("$1×$3").trim();
            for (String p : normalizedInner.split("[\\s·/|,、\\-]+")) {
                String t = p == null ? "" : p.trim();
                if (t.isEmpty() || !SINGLE_SOURCE_QUALITY_SEGMENT.matcher(t).matches()) continue;
                String formatted = formatTechnicalQualityToken(t);
                if (seenLower.add(formatted.toLowerCase(Locale.ROOT))) {
                    tokens.add(formatted);
                }
            }
        }
        String withoutBrackets = SINGLE_SOURCE_BRACKET_GROUP.matcher(s).replaceAll(" ").trim();
        Matcher tm = SINGLE_SOURCE_TRAILING_QUALITY.matcher(withoutBrackets);
        if (tm.find()) {
            String tail = RES_DIM_SPACING.matcher(tm.group(0)).replaceAll("$1×$3").trim();
            for (String p : tail.split("[\\s\\-_·/|]+")) {
                String t = p == null ? "" : p.trim();
                if (t.isEmpty() || !SINGLE_SOURCE_QUALITY_SEGMENT.matcher(t).matches()) continue;
                String formatted = formatTechnicalQualityToken(t);
                if (seenLower.add(formatted.toLowerCase(Locale.ROOT))) {
                    tokens.add(formatted);
                }
            }
        } else {
            Matcher am = SINGLE_SOURCE_ATTACHED_QUALITY.matcher(withoutBrackets);
            if (am.find()) {
                String t = RES_DIM_SPACING.matcher(am.group(0)).replaceAll("$1×$3").trim();
                if (!t.isEmpty() && SINGLE_SOURCE_QUALITY_SEGMENT.matcher(t).matches()) {
                    String formatted = formatTechnicalQualityToken(t);
                    if (seenLower.add(formatted.toLowerCase(Locale.ROOT))) {
                        tokens.add(formatted);
                    }
                }
            }
        }
        if (tokens.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++) {
            if (i > 0) out.append(" · ");
            out.append(tokens.get(i));
        }
        return out.toString();
    }

    private static String formatTechnicalQualityToken(String token) {
        if (token == null) return "";
        String t = token.trim();
        if (EXPLICIT_RASTER_DIM.matcher(t).matches()) {
            return t.replace('x', '×').replace('X', '×').replace('*', '×');
        }
        return t;
    }

    /**
     * Produces a clean channel display title when multiple rows with differing quality suffixes
     * merge into one channel (e.g. {@code CCTV-1（备选·1920×1080·隔行） -> CCTV-1（备选）}).
     */
    static String stripQualityFromDisplayName(String rawName) {
        if (rawName == null) return "";
        String trimmed = rawName.trim();
        if (trimmed.isEmpty()) return "";
        String s = stripQualitySegmentsFromBrackets(trimmed, true);
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        String stripped = SINGLE_SOURCE_TRAILING_QUALITY.matcher(s).replaceAll("").trim();
        if (!stripped.isEmpty()) s = stripped;
        String attached = SINGLE_SOURCE_ATTACHED_QUALITY.matcher(s).replaceAll("").trim();
        if (!attached.isEmpty()) s = attached;
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        return s.isEmpty() ? trimmed : s;
    }

    /**
     * Conservative single-source merge key. Unifies spacing, fullwidth characters (including {@code
     * ＋ -> +}), Latin case, and strictly whitelisted CCTV / quality/resolution/scan-mode tokens
     * (including mixed brackets like {@code （备选·1920×1080·隔行）}) while preserving semantic
     * qualifiers ({@code 备选}, region, language, timeshift, dedicated 4K/8K, numbers, and {@code
     * +}). Returns {@code ""} when the title is anonymous or placeholder and must stay unmerged.
     */
    public static String singleSourceMergeKey(String rawName) {
        if (isAnonymousOrPlaceholderName(rawName)) return "";
        String s = normalizeWidthAndSpaces(rawName);
        if (s.isEmpty()) return "";

        // Strip strictly whitelisted quality segments inside brackets and tails (NEVER stripping
        // 4K/8K/UHD/2160, 备选, region, language, timeshift, or unknown semantic qualifiers).
        s = stripQualitySegmentsFromBrackets(s, false);
        s = SINGLE_SOURCE_NOISE_BRACKETS.matcher(s).replaceAll(" ");
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        String stripped = SINGLE_SOURCE_TRAILING_QUALITY.matcher(s).replaceAll("").trim();
        if (!stripped.isEmpty()) s = stripped;
        String attached = SINGLE_SOURCE_ATTACHED_QUALITY.matcher(s).replaceAll("").trim();
        if (!attached.isEmpty()) s = attached;
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        if (s.isEmpty() || isAnonymousOrPlaceholderName(s)) return "";

        String upper = s.toUpperCase(Locale.ROOT);

        // Dedicated CCTV-4K / CCTV-8K must stay distinct from CCTV-4 / CCTV-8
        if (upper.startsWith("CCTV")) {
            Matcher m4k = CCTV_SINGLE_4K.matcher(s);
            if (m4k.matches()) {
                String tail = cleanMergeTail(m4k.group(1));
                return tail.isEmpty() ? "cctv-4k" : "cctv-4k " + tail.toLowerCase(Locale.ROOT);
            }
            Matcher m8k = CCTV_SINGLE_8K.matcher(s);
            if (m8k.matches()) {
                String tail = cleanMergeTail(m8k.group(1));
                return tail.isEmpty() ? "cctv-8k" : "cctv-8k " + tail.toLowerCase(Locale.ROOT);
            }
        }

        // Strict CCTV 1..17 / 5+ whitelist normalization preserving region, language, timeshift,
        // and unknown qualifiers
        Matcher cm = CCTV_SINGLE_STRICT.matcher(s);
        if (cm.matches()) {
            int num = parseSmallChineseOrAsciiNumber(cm.group(1));
            boolean hasPlus = cm.group(2) != null;
            String rest = cleanMergeTail(cm.group(3));
            // Guard against catching "CCTV-4K" or multi-digit suffixes like "CCTV-1 0"
            if (num >= 1
                    && num <= 17
                    && !(rest.length() > 0
                            && (rest.charAt(0) == 'k'
                                    || rest.charAt(0) == 'K'
                                    || Character.isDigit(rest.charAt(0))))) {
                if (num == 5) {
                    if (hasPlus) {
                        String restNoSub = stripOfficialPrefix(rest, "体育赛事");
                        return restNoSub.isEmpty()
                                ? "cctv-5+"
                                : "cctv-5+ " + restNoSub.toLowerCase(Locale.ROOT);
                    }
                    if (rest.equals("体育赛事") || rest.equals("赛事")) {
                        return "cctv-5+";
                    }
                    if (rest.isEmpty() || rest.equals("体育")) {
                        return "cctv-5";
                    }
                    return "cctv-5 " + rest.toLowerCase(Locale.ROOT);
                }
                if (hasPlus) {
                    return "cctv-"
                            + num
                            + "+"
                            + (rest.isEmpty() ? "" : " " + rest.toLowerCase(Locale.ROOT));
                }
                if (num == 4) {
                    String restUpper = rest.toUpperCase(Locale.ROOT);
                    if (rest.isEmpty() || rest.equals("中文国际")) return "cctv-4";
                    if (rest.equals("欧洲")
                            || rest.equals("中文国际欧洲")
                            || rest.equals("中文国际 欧洲")
                            || rest.equals("(欧洲)")
                            || restUpper.equals("EURO")
                            || restUpper.equals("EUROPE")) {
                        return "cctv-4欧洲";
                    }
                    if (rest.equals("美洲")
                            || rest.equals("中文国际美洲")
                            || rest.equals("中文国际 美洲")
                            || rest.equals("(美洲)")
                            || restUpper.equals("AMER")
                            || restUpper.equals("AMERICA")) {
                        return "cctv-4美洲";
                    }
                    if (rest.equals("亚洲")
                            || rest.equals("中文国际亚洲")
                            || rest.equals("中文国际 亚洲")
                            || rest.equals("(亚洲)")
                            || restUpper.equals("ASIA")) {
                        return "cctv-4亚洲";
                    }
                    return "cctv-4 " + rest.toLowerCase(Locale.ROOT);
                }
                if (rest.isEmpty() || CCTV_OFFICIAL_SUBTITLES.contains(rest)) {
                    return "cctv-" + num;
                }
                return "cctv-" + num + " " + rest.toLowerCase(Locale.ROOT);
            }
        }

        // Collapse spaces around dedicated 4K/8K suffix on satellite names (e.g. "广东卫视 4K" ==
        // "广东卫视4K")
        if (s.contains("卫视")) {
            s = SATELLITE_DEDICATED_K.matcher(s).replaceAll("卫视$1");
        }
        return MULTI_SPACE.matcher(s).replaceAll(" ").trim().toLowerCase(Locale.ROOT);
    }

    private static String cleanMergeTail(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        while (!t.isEmpty()
                && (t.charAt(0) == '-'
                        || t.charAt(0) == '_'
                        || t.charAt(0) == '·'
                        || t.charAt(0) == '/'
                        || t.charAt(0) == '|')) {
            t = t.substring(1).trim();
        }
        // Strip residual quality suffix if revealed after separating CCTV subtitle
        String stripped = SINGLE_SOURCE_TRAILING_QUALITY.matcher(t).replaceAll("").trim();
        if (!stripped.isEmpty()) t = stripped;
        String attached = SINGLE_SOURCE_ATTACHED_QUALITY.matcher(t).replaceAll("").trim();
        if (!attached.isEmpty()) t = attached;
        return MULTI_SPACE.matcher(t).replaceAll(" ").trim();
    }

    private static String stripOfficialPrefix(String text, String prefix) {
        if (text == null || text.isEmpty()) return "";
        if (text.equals(prefix)) return "";
        if (text.startsWith(prefix)) return cleanMergeTail(text.substring(prefix.length()));
        return text;
    }

    static String extractStableChannelIdForMerge(LiveCatalog.Channel ch) {
        if (ch == null) return "";
        String id = ch.id == null ? "" : ch.id.trim();
        if (!id.isEmpty()) return id.toLowerCase(Locale.ROOT);
        // Emby Live channels carry a distinct item/channel identity inside mmemby://live?
        if (ch.streams != null) {
            for (LiveCatalog.Stream s : ch.streams) {
                if (s == null || !isEmbyLiveUrl(s.url)) continue;
                int q = s.url.indexOf('?');
                if (q >= 0 && q + 1 < s.url.length()) {
                    for (String part : s.url.substring(q + 1).split("&")) {
                        int eq = part.indexOf('=');
                        if (eq <= 0) continue;
                        String k = part.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                        if ("id".equals(k) || "itemid".equals(k) || "channelid".equals(k)) {
                            String v = part.substring(eq + 1).trim();
                            if (!v.isEmpty()) return "emby:" + v.toLowerCase(Locale.ROOT);
                        }
                    }
                }
            }
        }
        return "";
    }

    static String channelFavoriteBaseKey(String channelName) {
        if (channelName == null) return "";
        String stripped = stripQualityFromDisplayName(channelName);
        String source = stripped.isEmpty() ? channelName : stripped;
        String canon = canonicalChannelName(source);
        String clean = canon == null || canon.trim().isEmpty() ? source.trim() : canon.trim();
        return clean.toLowerCase(Locale.ROOT);
    }

    private static String effectiveMergeKeyForFavorite(LiveCatalog.Channel ch) {
        if (ch == null) return "";
        String mk = ch.mergeKey == null ? "" : ch.mergeKey.trim();
        if (!mk.isEmpty()) return mk;
        return singleSourceMergeKey(ch.name);
    }

    /**
     * Order-independent 24-hex fingerprint of all valid streams belonging to one raw channel row.
     *
     * <ul>
     *   <li>Single-stream rows (or rows with identical duplicate lines) emit the stream's own
     *       24-hex {@link #streamLineDigest}, preserving 100% compatibility with existing keys.
     *   <li>Multi-stream rows (e.g. {@code 1#2} vs {@code 2#1}) sort and hash all distinct line
     *       digests together so reordering streams never invalidates a favorite while different
     *       headers/Referer/playerType/DRM or partial-overlap rows ({@code 1#2} vs {@code 2#3})
     *       remain strictly isolated.
     * </ul>
     */
    static String rowStreamsFingerprint24(LiveCatalog.Channel ch) {
        if (ch == null || ch.streams == null || ch.streams.isEmpty()) return "";
        java.util.TreeSet<String> digests = new java.util.TreeSet<>();
        for (LiveCatalog.Stream s : ch.streams) {
            if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
            String lineDig = streamLineDigest("", s, ch.options, "");
            if (!lineDig.isEmpty()) digests.add(lineDig);
        }
        if (digests.isEmpty()) return "";
        if (digests.size() == 1) {
            String only = digests.first();
            return only.length() > 24 ? only.substring(0, 24) : only;
        }
        StringBuilder joined = new StringBuilder(digests.size() * 65 + 4);
        joined.append("ms:");
        for (String d : digests) {
            joined.append('\n').append(d);
        }
        return sha256Hex(joined.toString()).substring(0, 24);
    }

    static String channelOrderBaseKey(LiveCatalog.Channel channel) {
        if (channel == null) return "";
        String raw = channel.name == null ? "" : channel.name.trim().toLowerCase(Locale.ROOT);
        return raw.isEmpty() ? channelFavoriteBaseKey(channel.name) : raw;
    }

    static List<String> assignGroupChannelKeys(List<LiveCatalog.Channel> channels) {
        if (channels == null || channels.isEmpty()) return Collections.emptyList();
        int n = channels.size();
        String[] bases = new String[n];
        Map<String, Integer> counts = new java.util.HashMap<>(Math.max(16, n * 2));
        for (int i = 0; i < n; i++) {
            String base = channelOrderBaseKey(channels.get(i));
            bases[i] = base;
            Integer prev = counts.get(base);
            counts.put(base, prev == null ? 1 : prev + 1);
        }
        List<String> keys = new ArrayList<>(n);
        Set<String> used = new HashSet<>(Math.max(16, n * 2));
        Map<String, Integer> nextSeq = new java.util.HashMap<>(Math.max(16, counts.size() * 2));
        for (int i = 0; i < n; i++) {
            LiveCatalog.Channel ch = channels.get(i);
            String base = bases[i];
            Integer count = counts.get(base);
            String candidate = base;
            if (count != null && count > 1) {
                String disambig = "";
                if (ch != null && ch.id != null && !ch.id.trim().isEmpty()) {
                    disambig = ch.id.trim().toLowerCase(Locale.ROOT);
                } else if (ch != null && ch.streams != null && !ch.streams.isEmpty()) {
                    LiveCatalog.Stream first = ch.streams.get(0);
                    if (first != null && first.url != null) {
                        disambig = metricKey(first.url);
                    }
                }
                if (!disambig.isEmpty()) {
                    candidate = base + "|" + disambig;
                }
            }
            String unique = candidate;
            if (!used.add(unique)) {
                Integer saved = nextSeq.get(candidate);
                int seq = saved == null ? 2 : saved.intValue();
                do {
                    unique = candidate + "#" + seq;
                    seq++;
                } while (!used.add(unique));
                nextSeq.put(candidate, seq);
            }
            keys.add(unique);
        }
        return keys;
    }

    static String exactRowFavoriteKey(
            LiveCatalog.Channel ch, String groupName, boolean hasIdConflict, boolean hasDupRow) {
        return exactRowFavoriteKey(
                ch, groupName, ch == null ? "" : ch.sourceScopeDigest, hasIdConflict, hasDupRow);
    }

    /**
     * Computes the stable, source-scoped favorite key for {@code ch}.
     *
     * <ul>
     *   <li>For unmerged rows ({@code ch.isUnmergedRow} or explicit {@code includeLineDigest}),
     *       ALWAYS binds the order-independent {@link #rowStreamsFingerprint24} regardless of
     *       whether duplicate rows currently exist or whether {@code sid} is present — so deleting
     *       a sibling row or reordering multi-stream entries ({@code 1#2 -> 2#1}) NEVER alters the
     *       key, while two split rows sharing {@code tvg-id} or differing headers stay strictly
     *       isolated.
     *   <li>Always computes {@code |mk:} via {@link #effectiveMergeKeyForFavorite} so raw rows
     *       inspected during merging and unmerged rows produce byte-for-byte identical keys.
     *   <li>For merged channels, omits {@code |s:...} unless the row is an ID-less conflicted row,
     *       while preserving every constituent raw row's fixed key in {@code
     *       mergedRawFavoriteKeys}.
     * </ul>
     */
    static String exactRowFavoriteKey(
            LiveCatalog.Channel ch,
            String groupName,
            String sourceScopeDigest,
            boolean hasIdConflict,
            boolean hasDupRow) {
        if (ch == null) return "";
        String base = channelFavoriteBaseKey(ch.name);
        if (base.isEmpty()) return "";
        String src = sourceScopeDigest == null ? "" : sourceScopeDigest.trim();
        String grp = groupName == null ? "" : groupName.trim().toLowerCase(Locale.ROOT);
        String sid = extractStableChannelIdForMerge(ch);
        boolean includeLineDigest =
                ch.isUnmergedRow || hasDupRow || (hasIdConflict && sid.isEmpty());
        StringBuilder sb = new StringBuilder(base.length() + 72);
        sb.append(base);
        if (!src.isEmpty()) sb.append("|src:").append(src);
        if (!sid.isEmpty()) sb.append("|id:").append(sid);
        if (!grp.isEmpty()) sb.append("|g:").append(grp);
        String mk = effectiveMergeKeyForFavorite(ch);
        if (!mk.isEmpty() && !mk.equals(base)) sb.append("|mk:").append(mk);
        if (includeLineDigest) {
            String rowFp = rowStreamsFingerprint24(ch);
            if (!rowFp.isEmpty()) {
                sb.append("|s:").append(rowFp);
            }
        }
        return sb.toString();
    }

    /**
     * Returns the source-scoped channel-level key (without per-row {@code |s:...}) for carrying
     * favorites from merged mode back to unmerged mode within the exact same source and group.
     */
    static String scopedMergedFavoriteKey(LiveCatalog.Channel ch) {
        if (ch == null) return "";
        String base = channelFavoriteBaseKey(ch.name);
        if (base.isEmpty()) return "";
        String sid = extractStableChannelIdForMerge(ch);
        if (ch.hasIdConflict && sid.isEmpty()) return "";
        String src = ch.sourceScopeDigest == null ? "" : ch.sourceScopeDigest.trim();
        String grp = ch.sourceGroup == null ? "" : ch.sourceGroup.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(base.length() + 48);
        sb.append(base);
        if (!src.isEmpty()) sb.append("|src:").append(src);
        if (!sid.isEmpty()) sb.append("|id:").append(sid);
        if (!grp.isEmpty()) sb.append("|g:").append(grp);
        String mk = effectiveMergeKeyForFavorite(ch);
        if (!mk.isEmpty() && !mk.equals(base)) sb.append("|mk:").append(mk);
        return sb.toString();
    }

    /**
     * Collects historical per-stream {@code |s:<singleLineDigest24>} favorite keys ONLY for raw
     * multi-stream rows (where {@link #rowStreamsFingerprint24} hashes 2+ distinct lines). {@link
     * #markCatalogLegacyFavoriteAmbiguity} subsequently prunes any key owned by more than one
     * channel so partial-overlap rows or sibling single-stream rows can never cross-match.
     */
    private static void collectMultiStreamLegacySingleLineKeys(
            LiveCatalog.Channel ch,
            String groupName,
            String sourceScopeDigest,
            Set<String> seen,
            List<String> out) {
        if (ch == null || ch.streams == null || ch.streams.size() <= 1 || out == null) return;
        String base = channelFavoriteBaseKey(ch.name);
        if (base.isEmpty()) return;
        java.util.LinkedHashSet<String> distinct24 = new java.util.LinkedHashSet<>();
        for (LiveCatalog.Stream s : ch.streams) {
            if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
            String lineDig = streamLineDigest("", s, ch.options, "");
            if (!lineDig.isEmpty()) {
                distinct24.add(lineDig.length() > 24 ? lineDig.substring(0, 24) : lineDig);
            }
        }
        if (distinct24.size() <= 1) return;
        String src = sourceScopeDigest == null ? "" : sourceScopeDigest.trim();
        String grp = groupName == null ? "" : groupName.trim().toLowerCase(Locale.ROOT);
        String sid = extractStableChannelIdForMerge(ch);
        String mk = effectiveMergeKeyForFavorite(ch);
        StringBuilder prefix = new StringBuilder(base.length() + 48);
        prefix.append(base);
        if (!src.isEmpty()) prefix.append("|src:").append(src);
        if (!sid.isEmpty()) prefix.append("|id:").append(sid);
        if (!grp.isEmpty()) prefix.append("|g:").append(grp);
        if (!mk.isEmpty() && !mk.equals(base)) prefix.append("|mk:").append(mk);
        String head = prefix.toString();
        for (String d24 : distinct24) {
            String key = head + "|s:" + d24;
            if (seen == null || seen.add(key)) {
                out.add(key);
            }
        }
    }

    private static void markCatalogLegacyFavoriteAmbiguity(LiveCatalog.Catalog catalog) {
        if (catalog == null || catalog.groups.isEmpty()) return;
        Map<String, Integer> nameCounts = new java.util.HashMap<>();
        Map<String, Integer> idCounts = new java.util.HashMap<>();
        Map<String, Integer> groupCounts = new java.util.HashMap<>();
        Map<String, Integer> singleLineKeyOwners = new java.util.HashMap<>();
        for (LiveCatalog.Group g : catalog.groups) {
            if (g == null || g.channels == null) continue;
            for (LiveCatalog.Channel ch : g.channels) {
                if (ch == null) continue;
                String fb = channelFavoriteBaseKey(ch.name);
                if (fb.isEmpty()) continue;
                Integer prevName = nameCounts.get(fb);
                nameCounts.put(fb, prevName == null ? 1 : prevName + 1);
                String sid = extractStableChannelIdForMerge(ch);
                if (!sid.isEmpty()) {
                    String idKey = fb + "|id:" + sid;
                    Integer prevId = idCounts.get(idKey);
                    idCounts.put(idKey, prevId == null ? 1 : prevId + 1);
                }
                String grp =
                        ch.sourceGroup == null
                                ? ""
                                : ch.sourceGroup.trim().toLowerCase(Locale.ROOT);
                if (!grp.isEmpty()) {
                    String gKey = fb + "|g:" + grp;
                    Integer prevGrp = groupCounts.get(gKey);
                    groupCounts.put(gKey, prevGrp == null ? 1 : prevGrp + 1);
                }
                Set<String> ownedLineKeys = new HashSet<>(4);
                String ownExact =
                        exactRowFavoriteKey(
                                ch, ch.sourceGroup, ch.hasIdConflict, ch.hasDuplicateRawRow);
                if (ownExact.contains("|s:")) ownedLineKeys.add(ownExact);
                for (String rawFav : ch.mergedRawFavoriteKeys) {
                    if (rawFav != null && rawFav.contains("|s:")) ownedLineKeys.add(rawFav);
                }
                for (String legFav : ch.legacySingleLineFavoriteKeys) {
                    if (legFav != null && legFav.contains("|s:")) ownedLineKeys.add(legFav);
                }
                for (String lk : ownedLineKeys) {
                    Integer prevOwner = singleLineKeyOwners.get(lk);
                    singleLineKeyOwners.put(lk, prevOwner == null ? 1 : prevOwner + 1);
                }
            }
        }
        for (LiveCatalog.Group g : catalog.groups) {
            if (g == null || g.channels == null) continue;
            for (LiveCatalog.Channel ch : g.channels) {
                if (ch == null) continue;
                String fb = channelFavoriteBaseKey(ch.name);
                if (fb.isEmpty()) continue;
                Integer cnt = nameCounts.get(fb);
                if (cnt != null && cnt.intValue() > 1) {
                    ch.hasLegacyNameAmbiguity = true;
                }
                String sid = extractStableChannelIdForMerge(ch);
                if (!sid.isEmpty()) {
                    Integer idCnt = idCounts.get(fb + "|id:" + sid);
                    if (idCnt != null && idCnt.intValue() > 1) {
                        ch.hasLegacyIdAmbiguity = true;
                    }
                }
                String grp =
                        ch.sourceGroup == null
                                ? ""
                                : ch.sourceGroup.trim().toLowerCase(Locale.ROOT);
                if (!grp.isEmpty()) {
                    Integer grpCnt = groupCounts.get(fb + "|g:" + grp);
                    if (grpCnt != null && grpCnt.intValue() > 1) {
                        ch.hasLegacyGroupAmbiguity = true;
                    }
                }
                if (!ch.legacySingleLineFavoriteKeys.isEmpty()) {
                    for (int i = ch.legacySingleLineFavoriteKeys.size() - 1; i >= 0; i--) {
                        String lk = ch.legacySingleLineFavoriteKeys.get(i);
                        Integer owners = singleLineKeyOwners.get(lk);
                        if (owners == null || owners.intValue() > 1) {
                            ch.legacySingleLineFavoriteKeys.remove(i);
                        }
                    }
                }
            }
        }
    }

    private static final class SingleMergeBucket {
        final LiveCatalog.Channel channel;
        final String firstRawName;
        boolean hasMultipleDistinctRawNames;
        final Set<String> seenStreams = new HashSet<>(4);
        final Set<String> seenRawOrderKeys = new HashSet<>(4);
        final Set<String> seenRawFavKeys = new HashSet<>(4);
        final Set<String> seenLegacySingleLineFavKeys = new HashSet<>(4);
        final Set<String> seenRawIds = new HashSet<>(2);

        SingleMergeBucket(LiveCatalog.Channel channel, String firstRawName) {
            this.channel = channel;
            this.firstRawName = firstRawName == null ? "" : firstRawName;
        }
    }

    /**
     * Derives the display catalog for a single live source without mutating {@code raw}. When
     * {@code mergeSameName} is enabled, channels within the same original group sharing a
     * conservative merge key and non-conflicting stable IDs are merged into one channel preserving
     * the first row's display name, position, group, and all distinct valid streams (using exact
     * {@link #streamDedupKey}). When {@code mergeSameName} is disabled, original row layout and
     * single-row multi-stream entries are preserved verbatim and streams are ranked once.
     */
    public static LiveCatalog.Catalog deriveSingleSourceCatalog(
            LiveCatalog.Catalog raw,
            String sourceName,
            String sourceScopeKey,
            String udpxyBase,
            boolean hasIpv6,
            Map<String, Metrics> metricsMap,
            boolean preferHighQuality,
            boolean mergeSameName) {
        LiveCatalog.Catalog out = new LiveCatalog.Catalog();
        if (raw == null) return out;
        out.origin = raw.origin;
        out.mergedSingleSource = mergeSameName;
        out.options.putAll(raw.options);
        out.epgHeaders.putAll(raw.epgHeaders);
        out.warnings.addAll(raw.warnings);

        String cleanSourceName = sourceName == null ? "" : sourceName.trim();
        String scopeCtx = sourceScopeKey == null ? "" : sourceScopeKey.trim();
        String scopeIdentity =
                !scopeCtx.isEmpty() ? scopeCtx : (raw.origin == null ? "" : raw.origin.trim());
        String scopeDigest16 =
                scopeIdentity.isEmpty() ? "" : sha256Hex("src:" + scopeIdentity).substring(0, 16);

        for (LiveCatalog.Group srcGroup : raw.groups) {
            if (srcGroup == null || srcGroup.channels.isEmpty()) continue;
            LiveCatalog.Group dstGroup = new LiveCatalog.Group();
            dstGroup.name = srcGroup.name;
            List<String> rawOrderKeys = assignGroupChannelKeys(srcGroup.channels);

            if (!mergeSameName) {
                // Pre-scan same-name conflicting IDs and duplicate raw rows in this group so
                // search and favorites stay accurate and isolated when merge is OFF.
                Map<String, Set<String>> unmergedIdsByName = new java.util.HashMap<>();
                Map<String, Integer> unmergedFavBaseCounts = new java.util.HashMap<>();
                for (LiveCatalog.Channel srcCh : srcGroup.channels) {
                    if (srcCh == null || srcCh.streams.isEmpty()) continue;
                    String mKey = singleSourceMergeKey(srcCh.name);
                    String sid = extractStableChannelIdForMerge(srcCh);
                    if (!mKey.isEmpty() && !sid.isEmpty()) {
                        Set<String> ids = unmergedIdsByName.get(mKey);
                        if (ids == null) {
                            ids = new HashSet<>(2);
                            unmergedIdsByName.put(mKey, ids);
                        }
                        ids.add(sid);
                    }
                    String fb = channelFavoriteBaseKey(srcCh.name);
                    if (!fb.isEmpty()) {
                        Integer prev = unmergedFavBaseCounts.get(fb);
                        unmergedFavBaseCounts.put(fb, prev == null ? 1 : prev + 1);
                    }
                }
                String gName = srcGroup.name == null ? "" : srcGroup.name;
                for (int i = 0; i < srcGroup.channels.size(); i++) {
                    LiveCatalog.Channel srcCh = srcGroup.channels.get(i);
                    if (srcCh == null || srcCh.streams.isEmpty()) continue;
                    String mKey = singleSourceMergeKey(srcCh.name);
                    Set<String> ids = mKey.isEmpty() ? null : unmergedIdsByName.get(mKey);
                    String fb = channelFavoriteBaseKey(srcCh.name);
                    Integer fbCount = fb.isEmpty() ? null : unmergedFavBaseCounts.get(fb);
                    LiveCatalog.Channel copy = new LiveCatalog.Channel();
                    copy.name = srcCh.name;
                    copy.id = srcCh.id;
                    copy.logo = srcCh.logo;
                    copy.mergeKey = mKey;
                    copy.sourceGroup = gName;
                    copy.sourceScopeDigest = scopeDigest16;
                    copy.hasIdConflict = ids != null && ids.size() > 1;
                    copy.hasDuplicateRawRow = fbCount != null && fbCount > 1;
                    copy.isUnmergedRow = true;
                    copy.options.putAll(srcCh.options);
                    if (i < rawOrderKeys.size()) copy.mergedRawOrderKeys.add(rawOrderKeys.get(i));
                    if (srcCh.id != null && !srcCh.id.trim().isEmpty()) {
                        copy.mergedRawIds.add(srcCh.id.trim());
                    }
                    for (LiveCatalog.Stream s : srcCh.streams) {
                        if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
                        LiveCatalog.Stream sCopy = new LiveCatalog.Stream();
                        sCopy.url = s.url;
                        sCopy.label = s.label;
                        sCopy.sourceName = s.sourceName == null ? "" : s.sourceName;
                        sCopy.rawChannelName = srcCh.name == null ? "" : srcCh.name;
                        sCopy.rawChannelId = srcCh.id == null ? "" : srcCh.id;
                        sCopy.headers.putAll(s.headers);
                        sCopy.options.putAll(s.options);
                        copyPerStreamChannelMetadata(sCopy, srcCh);
                        copy.streams.add(sCopy);
                    }
                    if (copy.streams.size() > 1) {
                        List<LiveCatalog.Stream> ranked =
                                rankStreams(
                                        copy.streams,
                                        copy.name,
                                        udpxyBase,
                                        hasIpv6,
                                        metricsMap,
                                        preferHighQuality);
                        copy.streams.clear();
                        copy.streams.addAll(ranked);
                    }
                    String rowFavKey =
                            exactRowFavoriteKey(
                                    copy, gName, scopeDigest16, copy.hasIdConflict, true);
                    if (!rowFavKey.isEmpty()) copy.mergedRawFavoriteKeys.add(rowFavKey);
                    collectMultiStreamLegacySingleLineKeys(
                            copy, gName, scopeDigest16, null, copy.legacySingleLineFavoriteKeys);
                    if (!copy.streams.isEmpty()) dstGroup.channels.add(copy);
                }
                if (!dstGroup.channels.isEmpty()) out.groups.add(dstGroup);
                continue;
            }

            // Pass 1: Pre-scan distinct non-empty stable IDs and raw favorite base counts per group
            // so ID-less middle rows NEVER bridge conflicting stable IDs and unmerged favorites map
            // cleanly.
            Map<String, Set<String>> stableIdsByKey = new java.util.HashMap<>();
            Map<String, Integer> rawFavBaseCounts = new java.util.HashMap<>();
            for (LiveCatalog.Channel srcCh : srcGroup.channels) {
                if (srcCh == null || srcCh.streams.isEmpty()) continue;
                String mKey = singleSourceMergeKey(srcCh.name);
                if (!mKey.isEmpty()) {
                    String sid = extractStableChannelIdForMerge(srcCh);
                    if (!sid.isEmpty()) {
                        Set<String> set = stableIdsByKey.get(mKey);
                        if (set == null) {
                            set = new HashSet<>(2);
                            stableIdsByKey.put(mKey, set);
                        }
                        set.add(sid);
                    }
                }
                String fb = channelFavoriteBaseKey(srcCh.name);
                if (!fb.isEmpty()) {
                    Integer prev = rawFavBaseCounts.get(fb);
                    rawFavBaseCounts.put(fb, prev == null ? 1 : prev + 1);
                }
            }

            // Pass 2: Single ordered map merge preserving first row display name, position & group
            String gName = srcGroup.name == null ? "" : srcGroup.name;
            Map<String, SingleMergeBucket> buckets = new LinkedHashMap<>();
            for (int i = 0; i < srcGroup.channels.size(); i++) {
                LiveCatalog.Channel srcCh = srcGroup.channels.get(i);
                if (srcCh == null || srcCh.streams.isEmpty()) continue;
                String mKey = singleSourceMergeKey(srcCh.name);
                String sid = extractStableChannelIdForMerge(srcCh);
                Set<String> distinctIds = mKey.isEmpty() ? null : stableIdsByKey.get(mKey);
                boolean conflict = distinctIds != null && distinctIds.size() > 1;
                String bucketKey;
                if (mKey.isEmpty()) {
                    bucketKey = "__anon__:" + i;
                } else if (conflict) {
                    if (!sid.isEmpty()) {
                        bucketKey = "__conflict__:" + mKey + "\u0000id:" + sid;
                    } else {
                        // Ambiguous ID-less row in a conflicted name group stays completely
                        // separate
                        bucketKey = "__conflict_noid__:" + i;
                    }
                } else {
                    bucketKey = mKey;
                }

                SingleMergeBucket bucket = buckets.get(bucketKey);
                LiveCatalog.Channel target;
                if (bucket == null) {
                    target = new LiveCatalog.Channel();
                    target.name = srcCh.name;
                    target.id = srcCh.id;
                    target.logo = srcCh.logo;
                    target.mergeKey = mKey;
                    target.sourceGroup = gName;
                    target.sourceScopeDigest = scopeDigest16;
                    target.hasIdConflict = conflict;
                    copySharedChannelDisplayOptions(target.options, srcCh.options);
                    bucket = new SingleMergeBucket(target, srcCh.name);
                    buckets.put(bucketKey, bucket);
                    dstGroup.channels.add(target);
                } else {
                    target = bucket.channel;
                    String incomingName = srcCh.name == null ? "" : srcCh.name;
                    if (!bucket.hasMultipleDistinctRawNames
                            && !bucket.firstRawName.equals(incomingName)) {
                        bucket.hasMultipleDistinctRawNames = true;
                        String cleanedTitle = stripQualityFromDisplayName(bucket.firstRawName);
                        if (!cleanedTitle.isEmpty()) target.name = cleanedTitle;
                    }
                    if (target.logo.isEmpty()
                            && srcCh.logo != null
                            && !srcCh.logo.trim().isEmpty()) {
                        target.logo = srcCh.logo;
                    }
                    if (target.id.isEmpty() && srcCh.id != null && !srcCh.id.trim().isEmpty()) {
                        target.id = srcCh.id;
                    }
                    String inTvgName = optionIgnoreCase(srcCh.options, "tvg-name");
                    if (!inTvgName.isEmpty()
                            && optionIgnoreCase(target.options, "tvg-name").isEmpty()) {
                        target.options.put("tvg-name", inTvgName);
                    }
                    String inEpg = optionIgnoreCase(srcCh.options, "epg");
                    if (!inEpg.isEmpty() && optionIgnoreCase(target.options, "epg").isEmpty()) {
                        target.options.put("epg", inEpg);
                    }
                }

                if (i < rawOrderKeys.size()) {
                    String rawKey = rawOrderKeys.get(i);
                    if (!rawKey.isEmpty() && bucket.seenRawOrderKeys.add(rawKey)) {
                        target.mergedRawOrderKeys.add(rawKey);
                    }
                }
                // Always capture the fixed per-row unmerged favorite key (with |s:<digest>) so
                // favorites saved while merge is OFF always survive enabling merge ON, independent
                // of how many duplicate rows existed at save time.
                String exactRowFav =
                        exactRowFavoriteKey(srcCh, gName, scopeDigest16, conflict, true);
                if (!exactRowFav.isEmpty() && bucket.seenRawFavKeys.add(exactRowFav)) {
                    target.mergedRawFavoriteKeys.add(exactRowFav);
                }
                collectMultiStreamLegacySingleLineKeys(
                        srcCh,
                        gName,
                        scopeDigest16,
                        bucket.seenLegacySingleLineFavKeys,
                        target.legacySingleLineFavoriteKeys);
                if (srcCh.id != null && !srcCh.id.trim().isEmpty()) {
                    String cleanId = srcCh.id.trim();
                    if (bucket.seenRawIds.add(cleanId)) {
                        target.mergedRawIds.add(cleanId);
                    }
                }

                String techQualityLabel = extractTechnicalQualityLabel(srcCh.name);
                String rawQualityHint =
                        !techQualityLabel.isEmpty()
                                ? techQualityLabel
                                : extractStaticQualityTag(srcCh.name, "");
                for (LiveCatalog.Stream s : srcCh.streams) {
                    if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
                    String dedupKey = streamDedupKey(s, srcCh.options, udpxyBase, scopeCtx);
                    if (!bucket.seenStreams.add(dedupKey)) continue;
                    LiveCatalog.Stream copy = new LiveCatalog.Stream();
                    copy.url = s.url;
                    copy.sourceName =
                            s.sourceName != null && !s.sourceName.trim().isEmpty()
                                    ? s.sourceName.trim()
                                    : cleanSourceName;
                    copy.rawChannelName = srcCh.name == null ? "" : srcCh.name;
                    copy.rawChannelId = srcCh.id == null ? "" : srcCh.id;
                    copy.headers.putAll(s.headers);
                    copy.options.putAll(s.options);
                    copyPerStreamChannelMetadata(copy, srcCh);
                    String rawLabel = s.label == null ? "" : s.label.trim();
                    if (!rawLabel.isEmpty()) {
                        copy.label = rawLabel;
                    } else if (!rawQualityHint.isEmpty()) {
                        copy.label = rawQualityHint;
                    } else {
                        copy.label = "";
                    }
                    target.streams.add(copy);
                }
            }

            // Rank each merged channel's streams once
            for (LiveCatalog.Channel ch : dstGroup.channels) {
                if (ch.streams.size() > 1) {
                    List<LiveCatalog.Stream> ranked =
                            rankStreams(
                                    ch.streams,
                                    ch.name,
                                    udpxyBase,
                                    hasIpv6,
                                    metricsMap,
                                    preferHighQuality);
                    ch.streams.clear();
                    ch.streams.addAll(ranked);
                }
            }
            if (!dstGroup.channels.isEmpty()) out.groups.add(dstGroup);
        }
        markCatalogLegacyFavoriteAmbiguity(out);
        return out;
    }

    /**
     * Produces a redacted, secret-free audit mapping raw catalog rows to merged channels and
     * per-line fates (never emitting raw URLs, hosts, tokens, headers, or private IDs). Intended
     * for verifying why duplicate-looking channels merged or stayed separate (e.g. stable ID
     * conflict vs anonymous).
     */
    public static List<String> buildRedactedMergeAuditLines(
            LiveCatalog.Catalog raw,
            LiveCatalog.Catalog merged,
            String udpxyBase,
            String scopeCtx) {
        List<String> lines = new ArrayList<>();
        if (raw == null || merged == null) return lines;
        int rawRowTotal = 0;
        int rawStreamTotal = 0;
        for (LiveCatalog.Group g : raw.groups) {
            if (g == null) continue;
            for (LiveCatalog.Channel ch : g.channels) {
                if (ch == null || ch.streams.isEmpty()) continue;
                rawRowTotal++;
                rawStreamTotal += ch.streams.size();
            }
        }
        int mergedChTotal = merged.channelCount();
        int mergedStreamTotal = merged.streamCount();

        // Build global 1-based channel numbers and per-group order-key lookups for merged catalog
        Map<LiveCatalog.Channel, Integer> mergedGlobalNum = new java.util.IdentityHashMap<>();
        Map<String, Map<String, LiveCatalog.Channel>> mergedByGroupAndRawKey =
                new java.util.HashMap<>();
        int gSeq = 0;
        for (LiveCatalog.Group mg : merged.groups) {
            if (mg == null) continue;
            String gName = mg.name == null ? "" : mg.name;
            Map<String, LiveCatalog.Channel> rawMap = mergedByGroupAndRawKey.get(gName);
            if (rawMap == null) {
                rawMap = new java.util.HashMap<>();
                mergedByGroupAndRawKey.put(gName, rawMap);
            }
            for (LiveCatalog.Channel mch : mg.channels) {
                if (mch == null) continue;
                gSeq++;
                mergedGlobalNum.put(mch, gSeq);
                for (String rk : mch.mergedRawOrderKeys) {
                    if (rk != null && !rk.isEmpty() && !rawMap.containsKey(rk)) {
                        rawMap.put(rk, mch);
                    }
                }
            }
        }

        int mergedBuckets = 0;
        int idConflictBuckets = 0;
        int anonBuckets = 0;
        int splitDisplayBuckets = 0;
        List<String> details = new ArrayList<>();
        int rawGlobalCounter = 0;
        String cleanScope = scopeCtx == null ? "" : scopeCtx.trim();

        for (int gi = 0; gi < raw.groups.size(); gi++) {
            LiveCatalog.Group srcGroup = raw.groups.get(gi);
            if (srcGroup == null || srcGroup.channels.isEmpty()) continue;
            String gName = srcGroup.name == null ? "" : srcGroup.name;
            List<String> rawKeys = assignGroupChannelKeys(srcGroup.channels);
            Map<String, List<Integer>> byMergeKey = new LinkedHashMap<>();
            Map<String, List<Integer>> byDisplayBase = new LinkedHashMap<>();
            Map<String, Set<String>> idsByKey = new java.util.HashMap<>();
            int[] globalRowNumForIdx = new int[srcGroup.channels.size()];
            for (int i = 0; i < srcGroup.channels.size(); i++) {
                LiveCatalog.Channel srcCh = srcGroup.channels.get(i);
                if (srcCh == null || srcCh.streams.isEmpty()) continue;
                rawGlobalCounter++;
                globalRowNumForIdx[i] = rawGlobalCounter;
                String mk = singleSourceMergeKey(srcCh.name);
                String bucketKey = mk.isEmpty() ? "__anon__" : mk;
                List<Integer> idxs = byMergeKey.get(bucketKey);
                if (idxs == null) {
                    idxs = new ArrayList<>(2);
                    byMergeKey.put(bucketKey, idxs);
                }
                idxs.add(i);
                String dispBase = auditDisplayBase(srcCh.name);
                if (!dispBase.isEmpty()) {
                    List<Integer> dispIdxs = byDisplayBase.get(dispBase);
                    if (dispIdxs == null) {
                        dispIdxs = new ArrayList<>(2);
                        byDisplayBase.put(dispBase, dispIdxs);
                    }
                    dispIdxs.add(i);
                }
                if (!mk.isEmpty()) {
                    String sid = extractStableChannelIdForMerge(srcCh);
                    if (!sid.isEmpty()) {
                        Set<String> idSet = idsByKey.get(mk);
                        if (idSet == null) {
                            idSet = new HashSet<>(2);
                            idsByKey.put(mk, idSet);
                        }
                        idSet.add(sid);
                    }
                }
            }
            Map<String, LiveCatalog.Channel> groupRawMap = mergedByGroupAndRawKey.get(gName);
            for (Map.Entry<String, List<Integer>> entry : byMergeKey.entrySet()) {
                List<Integer> rowIndices = entry.getValue();
                if (rowIndices.size() <= 1) continue;
                String mk = entry.getKey();
                boolean anon = "__anon__".equals(mk);
                Set<String> distinctIds = anon ? Collections.emptySet() : idsByKey.get(mk);
                int idCount = distinctIds == null ? 0 : distinctIds.size();
                Set<LiveCatalog.Channel> destChannels =
                        Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                for (int ri : rowIndices) {
                    String rk = ri < rawKeys.size() ? rawKeys.get(ri) : "";
                    LiveCatalog.Channel dest =
                            groupRawMap != null && !rk.isEmpty() ? groupRawMap.get(rk) : null;
                    if (dest != null) destChannels.add(dest);
                }
                String status;
                if (anon) {
                    status = "ANONYMOUS";
                    anonBuckets++;
                } else if (idCount > 1) {
                    status = "ID_CONFLICT";
                    idConflictBuckets++;
                } else if (destChannels.size() == 1) {
                    status = "MERGED";
                    mergedBuckets++;
                } else {
                    status = "SEPARATE";
                }
                details.add(
                        "GROUP["
                                + gi
                                + "]="
                                + gName
                                + " key="
                                + (anon ? "(anon)" : mk)
                                + " status="
                                + status
                                + " rawRows="
                                + rowIndices.size()
                                + " mergedChannels="
                                + destChannels.size()
                                + " distinctIds="
                                + idCount);
                Map<LiveCatalog.Channel, Map<String, Integer>> destLineIndexCache =
                        new java.util.IdentityHashMap<>();
                for (int ri : rowIndices) {
                    LiveCatalog.Channel srcCh = srcGroup.channels.get(ri);
                    String rk = ri < rawKeys.size() ? rawKeys.get(ri) : "";
                    LiveCatalog.Channel dest =
                            groupRawMap != null && !rk.isEmpty() ? groupRawMap.get(rk) : null;
                    Integer destGlobal = dest == null ? null : mergedGlobalNum.get(dest);
                    String sid = extractStableChannelIdForMerge(srcCh);
                    String idTag;
                    if (sid.isEmpty()) {
                        idTag = "none";
                    } else if (sid.startsWith("emby:")) {
                        idTag = "emby#" + sha256Hex("id:" + sid).substring(0, 8);
                    } else {
                        idTag = "tvg#" + sha256Hex("id:" + sid).substring(0, 8);
                    }
                    Map<String, Integer> destLines = null;
                    if (dest != null) {
                        destLines = destLineIndexCache.get(dest);
                        if (destLines == null) {
                            destLines = new java.util.HashMap<>();
                            for (int li = 0; li < dest.streams.size(); li++) {
                                LiveCatalog.Stream ds = dest.streams.get(li);
                                String dk = streamDedupKey(ds, dest.options, udpxyBase, cleanScope);
                                if (!dk.isEmpty() && !destLines.containsKey(dk)) {
                                    destLines.put(dk, li + 1);
                                }
                            }
                            destLineIndexCache.put(dest, destLines);
                        }
                    }
                    StringBuilder lineDesc = new StringBuilder();
                    Set<String> seenInRow = new HashSet<>();
                    for (LiveCatalog.Stream s : srcCh.streams) {
                        if (s == null || s.url == null || s.url.trim().isEmpty()) continue;
                        if (lineDesc.length() > 0) lineDesc.append(',');
                        String dk = streamDedupKey(s, srcCh.options, udpxyBase, cleanScope);
                        String tag = dk.length() >= 8 ? dk.substring(0, 8) : dk;
                        Integer keptPos = destLines == null ? null : destLines.get(dk);
                        if (keptPos != null && seenInRow.add(dk)) {
                            lineDesc.append(tag).append(":L").append(keptPos);
                        } else {
                            lineDesc.append(tag).append(":DEDUPED");
                        }
                    }
                    details.add(
                            "  RAW#"
                                    + globalRowNumForIdx[ri]
                                    + " grpRow="
                                    + (ri + 1)
                                    + " name="
                                    + srcCh.name
                                    + " id="
                                    + idTag
                                    + " rawStreams="
                                    + srcCh.streams.size()
                                    + " -> merged#"
                                    + (destGlobal == null ? 0 : destGlobal.intValue())
                                    + " ("
                                    + (dest == null ? "?" : dest.name)
                                    + ", totalLines="
                                    + (dest == null ? 0 : dest.streams.size())
                                    + ") lines=["
                                    + lineDesc
                                    + "]");
                }
            }
            // Second diagnostic pass: explain same display-base rows that remained split across
            // different merge keys (e.g. main vs backup, 4 vs 4K, 5 vs 5+,
            // region/language/timeshift).
            for (Map.Entry<String, List<Integer>> dispEntry : byDisplayBase.entrySet()) {
                List<Integer> rowIndices = dispEntry.getValue();
                if (rowIndices.size() <= 1) continue;
                Set<String> distinctKeys = new java.util.LinkedHashSet<>();
                Set<String> distinctIds = new HashSet<>();
                for (int ri : rowIndices) {
                    LiveCatalog.Channel srcCh = srcGroup.channels.get(ri);
                    String mk = singleSourceMergeKey(srcCh.name);
                    distinctKeys.add(mk.isEmpty() ? "(anon)" : mk);
                    String sid = extractStableChannelIdForMerge(srcCh);
                    if (!sid.isEmpty()) distinctIds.add(sid);
                }
                if (distinctKeys.size() <= 1) continue;
                splitDisplayBuckets++;
                String reason =
                        classifyUnmergedDisplaySplitReason(distinctKeys, distinctIds.size());
                details.add(
                        "SPLIT_DISPLAY["
                                + gi
                                + "]="
                                + gName
                                + " displayBase="
                                + dispEntry.getKey()
                                + " reason="
                                + reason
                                + " rawRows="
                                + rowIndices.size()
                                + " distinctKeys="
                                + distinctKeys.size()
                                + " distinctIds="
                                + distinctIds.size());
                for (int ri : rowIndices) {
                    LiveCatalog.Channel srcCh = srcGroup.channels.get(ri);
                    String mk = singleSourceMergeKey(srcCh.name);
                    String sid = extractStableChannelIdForMerge(srcCh);
                    String idTag =
                            sid.isEmpty()
                                    ? "none"
                                    : ((sid.startsWith("emby:") ? "emby#" : "tvg#")
                                            + sha256Hex("id:" + sid).substring(0, 8));
                    String rk = ri < rawKeys.size() ? rawKeys.get(ri) : "";
                    LiveCatalog.Channel dest =
                            groupRawMap != null && !rk.isEmpty() ? groupRawMap.get(rk) : null;
                    Integer destGlobal = dest == null ? null : mergedGlobalNum.get(dest);
                    details.add(
                            "  SPLIT_RAW#"
                                    + globalRowNumForIdx[ri]
                                    + " grpRow="
                                    + (ri + 1)
                                    + " name="
                                    + srcCh.name
                                    + " mergeKey="
                                    + (mk.isEmpty() ? "(anon)" : mk)
                                    + " id="
                                    + idTag
                                    + " -> merged#"
                                    + (destGlobal == null ? 0 : destGlobal.intValue()));
                }
            }
        }
        lines.add(
                "SUMMARY rawGroups="
                        + raw.groups.size()
                        + " rawRows="
                        + rawRowTotal
                        + " rawStreams="
                        + rawStreamTotal
                        + " -> mergedGroups="
                        + merged.groups.size()
                        + " mergedChannels="
                        + mergedChTotal
                        + " mergedStreams="
                        + mergedStreamTotal
                        + " mergedBuckets="
                        + mergedBuckets
                        + " idConflictBuckets="
                        + idConflictBuckets
                        + " anonBuckets="
                        + anonBuckets
                        + " splitDisplayBuckets="
                        + splitDisplayBuckets);
        lines.addAll(details);
        return lines;
    }

    private static String auditDisplayBase(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) return "";
        String s = normalizeWidthAndSpaces(rawName);
        s = SINGLE_SOURCE_BRACKET_GROUP.matcher(s).replaceAll(" ");
        s = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        String stripped = SINGLE_SOURCE_TRAILING_QUALITY.matcher(s).replaceAll("").trim();
        if (!stripped.isEmpty()) s = stripped;
        String attached = SINGLE_SOURCE_ATTACHED_QUALITY.matcher(s).replaceAll("").trim();
        if (!attached.isEmpty()) s = attached;
        String canon = canonicalChannelName(s);
        if (canon != null && !canon.trim().isEmpty() && !"未命名频道".equals(canon)) {
            return canon.trim().toLowerCase(Locale.ROOT);
        }
        return MULTI_SPACE.matcher(s).replaceAll(" ").trim().toLowerCase(Locale.ROOT);
    }

    private static String classifyUnmergedDisplaySplitReason(
            Set<String> distinctKeys, int distinctIdCount) {
        boolean hasAnon = false;
        boolean has4k8k = false;
        boolean hasNon4k8k = false;
        boolean hasPlus = false;
        boolean hasNoPlus = false;
        boolean hasBackup = false;
        boolean hasRegionLangShift = false;
        for (String k : distinctKeys) {
            if ("(anon)".equals(k)) {
                hasAnon = true;
                continue;
            }
            if (k.contains("4k") || k.contains("8k") || k.contains("uhd") || k.contains("2160")) {
                has4k8k = true;
            } else {
                hasNon4k8k = true;
            }
            if (k.contains("+")) hasPlus = true;
            else hasNoPlus = true;
            if (k.contains("备选") || k.contains("备用")) hasBackup = true;
            if (k.contains("欧洲")
                    || k.contains("美洲")
                    || k.contains("亚洲")
                    || k.contains("粤语")
                    || k.contains("国语")
                    || k.contains("时移")) {
                hasRegionLangShift = true;
            }
        }
        String baseReason;
        if (hasAnon) baseReason = "ANONYMOUS_TITLE";
        else if (has4k8k && hasNon4k8k) baseReason = "DEDICATED_UHD_4K_8K";
        else if (hasPlus && hasNoPlus) baseReason = "PLUS_VARIANT";
        else if (hasRegionLangShift) baseReason = "REGION_OR_LANGUAGE_OR_TIMESHIFT";
        else if (hasBackup) baseReason = "MAIN_VS_BACKUP_OR_QUALIFIER";
        else baseReason = "SEMANTIC_QUALIFIER";
        return distinctIdCount > 1 ? (baseReason + "+ID_CONFLICT") : baseReason;
    }

    public static String formatRedactedMergeAudit(
            LiveCatalog.Catalog raw,
            LiveCatalog.Catalog merged,
            String udpxyBase,
            String scopeCtx) {
        List<String> lines = buildRedactedMergeAuditLines(raw, merged, udpxyBase, scopeCtx);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    /**
     * Stable metric cache key preserving channel query identifiers while stripping volatile tokens.
     */
    public static String metricKey(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        String trimmed = rawUrl.trim();
        String normalized = trimmed;
        try {
            int qIdx = trimmed.indexOf('?');
            if (qIdx > 0) {
                int hashIdx = trimmed.indexOf('#', qIdx);
                String prefix = trimmed.substring(0, qIdx);
                String query =
                        hashIdx > qIdx
                                ? trimmed.substring(qIdx + 1, hashIdx)
                                : trimmed.substring(qIdx + 1);
                List<String> kept = new ArrayList<>();
                for (String part : query.split("&")) {
                    if (part.isEmpty()) continue;
                    int eq = part.indexOf('=');
                    String k = eq > 0 ? part.substring(0, eq) : part;
                    if (!VOLATILE_QUERY_KEY.matcher(k).matches()) {
                        kept.add(part);
                    }
                }
                Collections.sort(kept);
                normalized = kept.isEmpty() ? prefix : prefix + "?" + joinAmp(kept);
            }
        } catch (Exception ignored) {
        }
        try {
            byte[] digest = sha256Bytes(normalized);
            return bytesToHex(digest, 12);
        } catch (Exception e) {
            return Integer.toHexString(normalized.hashCode());
        }
    }

    private static String joinAmp(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append('&');
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    static final class MetricsSnapshot {
        private String json = "";
        private Map<String, Metrics> parsed = Collections.emptyMap();

        Map<String, Metrics> read(String rawJson) {
            if (!java.util.Objects.equals(json, rawJson)) {
                parsed = parseMetrics(rawJson);
                json = rawJson;
            }
            return parsed;
        }
    }

    public static Map<String, Metrics> parseMetrics(String rawJson) {
        Map<String, Metrics> out = new LinkedHashMap<>();
        if (rawJson == null || rawJson.trim().isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(rawJson);
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                JSONObject item = root.optJSONObject(k);
                if (item == null) continue;
                Metrics m = new Metrics();
                m.width = Math.max(0, item.optInt("w", 0));
                m.height = Math.max(0, item.optInt("h", 0));
                m.firstFrameMs = Math.max(0, item.optInt("ms", 0));
                m.okAt = Math.max(0L, item.optLong("ok", 0L));
                m.failCount = Math.max(0, item.optInt("fc", 0));
                m.failAt = Math.max(0L, item.optLong("fa", 0L));
                out.put(k, m);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static String encodeMetrics(Map<String, Metrics> map) {
        JSONObject root = new JSONObject();
        if (map == null || map.isEmpty()) return "{}";
        List<Map.Entry<String, Metrics>> entries = new ArrayList<>(map.entrySet());
        if (entries.size() > MAX_METRICS_ENTRIES) {
            Collections.sort(
                    entries,
                    (a, b) ->
                            Long.compare(
                                    Math.max(b.getValue().okAt, b.getValue().failAt),
                                    Math.max(a.getValue().okAt, a.getValue().failAt)));
            entries = entries.subList(0, MAX_METRICS_ENTRIES);
        }
        for (Map.Entry<String, Metrics> e : entries) {
            Metrics m = e.getValue();
            if (m == null) continue;
            try {
                JSONObject item = new JSONObject();
                if (m.width > 0) item.put("w", m.width);
                if (m.height > 0) item.put("h", m.height);
                if (m.firstFrameMs > 0) item.put("ms", m.firstFrameMs);
                if (m.okAt > 0) item.put("ok", m.okAt);
                if (m.failCount > 0) item.put("fc", m.failCount);
                if (m.failAt > 0) item.put("fa", m.failAt);
                root.put(e.getKey(), item);
            } catch (Exception ignored) {
            }
        }
        return root.toString();
    }

    public static String recordStreamSuccess(
            String existingJson, String url, int width, int height, int firstFrameMs, long nowMs) {
        String key = metricKey(url);
        if (key.isEmpty()) return existingJson == null ? "{}" : existingJson;
        Map<String, Metrics> map = parseMetrics(existingJson);
        Metrics m = map.get(key);
        if (m == null) m = new Metrics();
        if (width > 0) m.width = width;
        if (height > 0) m.height = height;
        if (firstFrameMs > 0) m.firstFrameMs = firstFrameMs;
        m.okAt = nowMs;
        m.failCount = 0;
        m.failAt = 0L;
        map.put(key, m);
        return encodeMetrics(map);
    }

    public static String recordStreamFailure(String existingJson, String url, long nowMs) {
        String key = metricKey(url);
        if (key.isEmpty()) return existingJson == null ? "{}" : existingJson;
        Map<String, Metrics> map = parseMetrics(existingJson);
        Metrics m = map.get(key);
        if (m == null) m = new Metrics();
        m.failCount = Math.min(10, m.failCount + 1);
        m.failAt = nowMs;
        map.put(key, m);
        return encodeMetrics(map);
    }

    public static List<CustomLiveSource> parseCustomSources(
            String sourcesJson, String legacyUrl, String legacyName) {
        List<CustomLiveSource> out = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        if (sourcesJson != null && !sourcesJson.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(sourcesJson);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String u = item.optString("url", "").trim();
                    String n = item.optString("name", "自定义直播 " + (i + 1)).trim();
                    String ua = item.optString("ua", "").trim();
                    if (!u.isEmpty() && seenUrls.add(u)) {
                        out.add(new CustomLiveSource(n.isEmpty() ? "自定义直播源" : n, u, ua));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        String legU = legacyUrl == null ? "" : legacyUrl.trim();
        if (!legU.isEmpty() && seenUrls.add(legU)) {
            String legN = legacyName == null ? "" : legacyName.trim();
            out.add(0, new CustomLiveSource(legN.isEmpty() ? "自定义直播源" : legN, legU));
        }
        return out;
    }

    public static String encodeCustomSources(List<CustomLiveSource> sources) {
        JSONArray arr = new JSONArray();
        if (sources != null) {
            Set<String> seen = new HashSet<>();
            for (CustomLiveSource s : sources) {
                if (s == null || s.url.isEmpty() || !seen.add(s.url)) continue;
                try {
                    JSONObject obj =
                            new JSONObject()
                                    .put("name", s.name.isEmpty() ? "自定义直播源" : s.name)
                                    .put("url", s.url);
                    if (!s.userAgent.isEmpty()) {
                        obj.put("ua", s.userAgent);
                    }
                    arr.put(obj);
                } catch (Exception ignored) {
                }
            }
        }
        return arr.toString();
    }
}
