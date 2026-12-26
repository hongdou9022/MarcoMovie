package com.cloud.movie;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Pure-Java XMLTV EPG loader (supports plain XML and {@code .xml.gz}) and IPTV catchup / timeshift
 * URL builder. Keeps bounded memory by filtering programs to the active replay + upcoming window.
 */
public final class LiveEpgService {
    private LiveEpgService() {}

    private static final int MAX_COMPRESSED_BYTES = 8 * 1024 * 1024;
    private static final int MAX_XML_BYTES = 20 * 1024 * 1024;
    private static final int MAX_PROGRAMS = 60000;
    private static final long CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final long FAILURE_COOLDOWN_MS = 10L * 60L * 1000L;
    private static final long PAST_WINDOW_MS = 7L * 24L * 3600L * 1000L;
    private static final long FUTURE_WINDOW_MS = 36L * 3600L * 1000L;

    private static final Map<String, CachedGuide> CACHE = new LinkedHashMap<>();
    private static final Map<String, Long> FAILED_AT_MS = new HashMap<>();

    private static final Pattern XMLTV_TIME =
            Pattern.compile(
                    "^(\\d{4})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})?(?:\\s*([+-])(\\d{2})(\\d{2}))?");
    private static final Pattern CATCHUP_TOKEN = Pattern.compile("\\$\\{\\(([be])\\)([^}]+)\\}");

    public static final class Program {
        public final String title;
        public final String desc;
        public final long startMs;
        public final long stopMs;

        public Program(String title, String desc, long startMs, long stopMs) {
            this.title = title == null ? "" : title.trim();
            this.desc = desc == null ? "" : desc.trim();
            this.startMs = startMs;
            this.stopMs = stopMs;
        }

        public boolean isLiveAt(long nowMs) {
            return startMs <= nowMs && (stopMs <= 0 || nowMs < stopMs);
        }

        public String timeRangeLabel() {
            SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.ROOT);
            String startStr = fmt.format(new Date(startMs));
            String stopStr = stopMs > 0 ? fmt.format(new Date(stopMs)) : "";
            return stopStr.isEmpty() ? startStr : startStr + "-" + stopStr;
        }

        public String dayAndTimeLabel() {
            SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT);
            return fmt.format(new Date(startMs));
        }
    }

    private static final Pattern CENTRAL_CHANNEL =
            Pattern.compile("^(?:中央|央视|央視)(?:第)?([一二三四五六七八九十]+|[0-9]{1,2})(?![0-9])(?:套|台)?(.*)$");
    private static final List<String> CENTRAL_NUMBERS = java.util.Arrays.asList(
            "", "一", "二", "三", "四", "五", "六", "七", "八", "九",
            "十", "十一", "十二", "十三", "十四", "十五", "十六", "十七");

    public static final class Guide {
        private final Map<String, List<Program>> byChannelId = new HashMap<>();
        private final Map<String, Set<String>> idByCanonicalName = new HashMap<>();
        private final Map<String, Set<String>> namesById = new HashMap<>();

        private static String matchKey(String value) {
            String name = value.trim().replace('＋', '+');
            Matcher central = CENTRAL_CHANNEL.matcher(name);
            if (central.matches()) {
                String n = central.group(1);
                int number = CENTRAL_NUMBERS.indexOf(n);
                if (number > 0 || Character.isDigit(n.charAt(0)))
                    name = "CCTV-" + (number > 0 ? String.valueOf(number) : n) + central.group(2);
            }
            return LiveQualityPolicy.canonicalChannelName(name).toLowerCase(Locale.ROOT);
        }

        private boolean matches(String id, String tvgName, String channelName) {
            Set<String> names = namesById.get(id);
            if (names == null || names.isEmpty()) return true;
            boolean hasName = false;
            for (String value : new String[] {tvgName, channelName}) {
                if (value == null || value.trim().isEmpty()) continue;
                if (names.contains(matchKey(value))) return true;
                hasName = true;
            }
            return !hasName;
        }

        public boolean isEmpty() {
            return byChannelId.isEmpty();
        }

        public int channelCount() {
            return byChannelId.size();
        }

        public List<Program> programsFor(String tvgId, String tvgName, String channelName) {
            if (tvgId != null && !tvgId.trim().isEmpty()) {
                String key = tvgId.trim().toLowerCase(Locale.ROOT);
                List<Program> direct = byChannelId.get(key);
                if (direct != null && !direct.isEmpty() && matches(key, tvgName, channelName)) return direct;
            }
            for (String candidate : new String[] {tvgName, channelName, tvgId}) {
                if (candidate == null || candidate.trim().isEmpty()) continue;
                Set<String> ids = idByCanonicalName.get(matchKey(candidate));
                if (ids == null) continue;
                for (String id : ids) {
                    List<Program> list = byChannelId.get(id);
                    if (list != null && !list.isEmpty() && matches(id, tvgName, channelName)) return list;
                }
            }
            return Collections.emptyList();
        }

        public Program currentProgram(
                String tvgId, String tvgName, String channelName, long nowMs) {
            List<Program> list = programsFor(tvgId, tvgName, channelName);
            for (Program p : list) {
                if (p.isLiveAt(nowMs)) return p;
            }
            return null;
        }

        public List<Program> pastPrograms(
                String tvgId, String tvgName, String channelName, long nowMs, int maxDays) {
            long cutoff = nowMs - Math.max(1, Math.min(14, maxDays)) * 24L * 3600L * 1000L;
            List<Program> list = programsFor(tvgId, tvgName, channelName);
            List<Program> out = new ArrayList<>();
            for (Program p : list) {
                if (p.stopMs > 0 && p.stopMs <= nowMs && p.startMs >= cutoff) {
                    out.add(p);
                }
            }
            Collections.sort(out, (a, b) -> Long.compare(b.startMs, a.startMs));
            return out;
        }

        public List<Program> upcomingPrograms(
                String tvgId, String tvgName, String channelName, long nowMs, int limit) {
            List<Program> list = programsFor(tvgId, tvgName, channelName);
            List<Program> out = new ArrayList<>();
            for (Program p : list) {
                if (p.startMs > nowMs) {
                    out.add(p);
                    if (out.size() >= limit) break;
                }
            }
            return out;
        }

        private void index(String id, String name) {
            String key = matchKey(name);
            Set<String> ids = idByCanonicalName.get(key);
            if (ids == null) {
                ids = new LinkedHashSet<>();
                idByCanonicalName.put(key, ids);
            }
            ids.add(id);
        }

        void addAlias(String channelId, String displayName) {
            if (channelId == null || channelId.trim().isEmpty() || displayName == null
                    || displayName.trim().isEmpty()) return;
            String id = channelId.trim().toLowerCase(Locale.ROOT);
            Set<String> names = namesById.get(id);
            if (names == null) {
                names = new LinkedHashSet<>();
                namesById.put(id, names);
            }
            names.add(matchKey(displayName));
            index(id, displayName);
        }

        void addProgram(String channelId, Program program) {
            if (channelId == null || channelId.trim().isEmpty() || program.title.isEmpty()) return;
            String idKey = channelId.trim().toLowerCase(Locale.ROOT);
            List<Program> programs = byChannelId.get(idKey);
            if (programs == null) {
                programs = new ArrayList<>();
                byChannelId.put(idKey, programs);
                index(idKey, channelId);
            }
            programs.add(program);
        }

        void finalizeSort() {
            for (List<Program> list : byChannelId.values()) {
                Collections.sort(list, (a, b) -> Long.compare(a.startMs, b.startMs));
            }
        }
    }

    private static final class CachedGuide {
        final Guide guide;
        final long fetchedAt;

        CachedGuide(Guide guide, long fetchedAt) {
            this.guide = guide;
            this.fetchedAt = fetchedAt;
        }
    }

    public static String firstEpgUrl(LiveCatalog.Catalog catalog, String userEpgUrl) {
        List<String> urls = guideUrls(catalog, userEpgUrl);
        return urls.isEmpty() ? "" : urls.get(0);
    }

    static List<String> guideUrls(LiveCatalog.Catalog catalog, String userEpgUrl) {
        String spec = userEpgUrl == null ? "" : userEpgUrl.trim();
        if (spec.isEmpty() && catalog != null) spec = LiveCatalog.guideSpec(catalog.options, catalog.origin);
        List<String> urls = new ArrayList<>();
        // A literal comma may be part of a path or channel query. Only an absolute
        // mirror starts a new URL here. Relative catalogue entries were resolved earlier.
        for (String url : spec.split("(?i),\\s*(?=https?://)|\\s+")) {
            if (!Cms.isHttp(url) || urls.contains(url)) continue;
            // This client reads whole XMLTV files. Never request an unexpanded DIYP template.
            String lower = url.toLowerCase(Locale.ROOT);
            if (url.contains("{") || lower.contains("%7b")) continue;
            urls.add(url);
            if (urls.size() == 3) break;
        }
        return urls;
    }

    static boolean covers(Guide guide, LiveCatalog.Channel channel) {
        return guide != null && !guide.isEmpty() && (channel == null
                || !guide.programsFor(channel.id, channel.options.get("tvg-name"), channel.name).isEmpty());
    }

    // A successful but unrelated guide cannot answer the active channel. Try the remaining
    // declarations in order, keeping each mirror's independent cache and failure cooldown.
    static Guide loadGuide(List<String> urls, LiveCatalog.Channel channel, boolean refresh,
            boolean background, long nowMs) throws Exception {
        Guide first = null;
        Exception failure = null;
        for (String url : urls) {
            RequestScope.checkCurrent();
            try {
                Guide guide = refresh ? refresh(url, nowMs)
                        : background ? loadWithCooldown(url, nowMs) : load(url, nowMs);
                if (covers(guide, channel)) return guide;
                if (first == null || first.isEmpty()) first = guide;
            } catch (Exception ex) {
                RequestScope.checkCurrent();
                failure = ex;
            }
        }
        if (first != null) return first;
        if (failure != null) throw failure;
        throw new IOException("EPG 节目单地址无效");
    }

    public static void clearCache() {
        synchronized (CACHE) {
            CACHE.clear();
            FAILED_AT_MS.clear();
        }
    }

    public static Guide peekCached(String epgUrl, long nowMs) {
        if (epgUrl == null || !Cms.isHttp(epgUrl.trim())) return null;
        String normUrl;
        try {
            normUrl = Cms.normalizeHttp(epgUrl.trim());
        } catch (Exception ignored) {
            return null;
        }
        synchronized (CACHE) {
            CachedGuide hit = CACHE.get(normUrl);
            if (hit != null && nowMs - hit.fetchedAt < CACHE_TTL_MS) {
                return hit.guide;
            }
        }
        return null;
    }

    public static boolean isRecentlyFailed(String epgUrl, long nowMs) {
        if (epgUrl == null || !Cms.isHttp(epgUrl.trim())) return false;
        String normUrl;
        try {
            normUrl = Cms.normalizeHttp(epgUrl.trim());
        } catch (Exception ignored) {
            return false;
        }
        synchronized (CACHE) {
            Long failedAt = FAILED_AT_MS.get(normUrl);
            return failedAt != null && (nowMs - failedAt) < FAILURE_COOLDOWN_MS;
        }
    }

    /**
     * Loads an XMLTV guide for background enrichment, honoring a 10-minute negative cache when an
     * EPG endpoint previously timed out or returned an HTTP error.
     */
    public static Guide loadWithCooldown(String epgUrl, long nowMs) throws Exception {
        if (epgUrl == null || !Cms.isHttp(epgUrl.trim())) {
            throw new IOException("EPG 节目单地址无效");
        }
        String normUrl = Cms.normalizeHttp(epgUrl.trim());
        synchronized (CACHE) {
            CachedGuide hit = CACHE.get(normUrl);
            if (hit != null && nowMs - hit.fetchedAt < CACHE_TTL_MS) {
                return hit.guide;
            }
            Long failedAt = FAILED_AT_MS.get(normUrl);
            if (failedAt != null && (nowMs - failedAt) < FAILURE_COOLDOWN_MS) {
                throw new IOException("EPG 近期请求失败，跳过重复重试");
            }
        }
        return load(normUrl, nowMs);
    }

    public static Guide load(String epgUrl) throws Exception {
        return load(epgUrl, System.currentTimeMillis());
    }

    public static Guide load(String epgUrl, long nowMs) throws Exception {
        Guide cached = peekCached(epgUrl, nowMs);
        return cached != null ? cached : refresh(epgUrl, nowMs);
    }

    // Explicit catalogue refresh bypasses only this guide's positive/negative cache.
    static Guide refresh(String epgUrl, long nowMs) throws Exception {
        if (epgUrl == null || !Cms.isHttp(epgUrl.trim())) {
            throw new IOException("EPG 节目单地址无效");
        }
        String normUrl = Cms.normalizeHttp(epgUrl.trim());
        byte[] rawBytes;
        Guide guide;
        try {
            rawBytes = downloadBytes(normUrl);
            guide = parseXmltv(rawBytes, nowMs);
        } catch (Exception ex) {
            RequestScope cur = RequestScope.current();
            boolean cancelled =
                    Thread.currentThread().isInterrupted() || (cur != null && cur.cancelled);
            if (!cancelled) {
                synchronized (CACHE) {
                    if (FAILED_AT_MS.size() >= 24) FAILED_AT_MS.clear();
                    FAILED_AT_MS.put(normUrl, nowMs);
                }
            }
            throw ex;
        }
        synchronized (CACHE) {
            FAILED_AT_MS.remove(normUrl);
            if (!CACHE.containsKey(normUrl) && CACHE.size() >= 6)
                CACHE.remove(CACHE.keySet().iterator().next());
            CACHE.put(normUrl, new CachedGuide(guide, nowMs));
        }
        return guide;
    }

    private static byte[] downloadBytes(String urlStr) throws IOException {
        URL next = new URL(urlStr);
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection conn = (HttpURLConnection) next.openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(7000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            try {
                RequestScope.attach(conn);
                int status = conn.getResponseCode();
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null) throw new IOException("EPG 重定向缺少目标地址");
                    next = new URL(next, loc);
                    continue;
                }
                if (status < 200 || status >= 300) {
                    throw new IOException("EPG 请求失败（HTTP " + status + "）");
                }
                if (status == 206 || conn.getHeaderField("Content-Range") != null)
                    throw new java.io.EOFException("EPG 响应只包含部分内容");
                // Count the wire body before decoding gzip. A well-formed XML prefix is not a
                // complete response when the server promised more bytes.
                long expected = -1;
                String length = conn.getHeaderField("Content-Length");
                if (length != null && conn.getHeaderField("Transfer-Encoding") == null) {
                    try {
                        expected = Long.parseLong(length.trim());
                        if (expected < 0) throw new IOException("EPG 响应长度无效");
                    } catch (NumberFormatException invalid) {
                        throw new IOException("EPG 响应长度无效", invalid);
                    }
                }
                try (InputStream stream = conn.getInputStream();
                        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = stream.read(buf)) != -1) {
                        if (out.size() + n > MAX_COMPRESSED_BYTES) {
                            throw new IOException("EPG 文件超过大小限制");
                        }
                        out.write(buf, 0, n);
                    }
                    if (expected >= 0 && expected != out.size()) {
                        throw new java.io.EOFException("EPG 响应不完整");
                    }
                    byte[] body = out.toByteArray();
                    if ("gzip".equalsIgnoreCase(conn.getContentEncoding())
                            && (body.length < 2 || (body[0] & 255) != 31 || (body[1] & 255) != 139))
                        throw new IOException("EPG 压缩格式错误");
                    return body;
                }
            } finally {
                RequestScope.detach(conn);
                conn.disconnect();
            }
        }
        throw new IOException("EPG 重定向次数过多");
    }

    /** Parses plain XMLTV or GZIP-compressed {@code .xml.gz} bytes into a {@link Guide}. */
    public static Guide parseXmltv(byte[] rawBytes, long nowMs) throws IOException {
        if (rawBytes == null || rawBytes.length == 0) throw new IOException("EPG 节目单为空");
        byte[] payload = rawBytes;
        for (int layer = 0; layer < 2 && payload.length >= 2
                && (payload[0] & 255) == 31 && (payload[1] & 255) == 139; layer++) {
            try (InputStream stream = new GZIPInputStream(new ByteArrayInputStream(payload));
                    ByteArrayOutputStream xmlOut = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = stream.read(buf)) != -1) {
                    if (xmlOut.size() + n > MAX_XML_BYTES) throw new IOException("EPG XML 超过大小限制");
                    xmlOut.write(buf, 0, n);
                }
                payload = xmlOut.toByteArray();
            }
        }
        if (payload.length > MAX_XML_BYTES) throw new IOException("EPG XML 超过大小限制");
        return parseXmltvInput(new InputSource(new ByteArrayInputStream(payload)), nowMs);
    }

    public static Guide parseXmltvString(String xml, long nowMs) throws IOException {
        if (xml == null || xml.isEmpty()) throw new IOException("EPG 节目单为空");
        if (xml.length() > MAX_XML_BYTES) throw new IOException("EPG XML 超过大小限制");
        return parseXmltvInput(new InputSource(new StringReader(xml.replaceFirst("^\\uFEFF", ""))), nowMs);
    }

    private static Guide parseXmltvInput(InputSource input, long nowMs) throws IOException {
        XmltvHandler handler = new XmltvHandler(nowMs);
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(false);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            // XMLTV files commonly declare xmltv.dtd; resolve it locally to an empty document.
            // Parsing a schedule must never fetch an external DTD or entity.
            reader.setEntityResolver(handler);
            reader.setContentHandler(handler);
            reader.setErrorHandler(handler);
            reader.parse(input);
            if (!handler.rootSeen) throw new SAXException("XMLTV root missing");
        } catch (Exception ex) {
            throw new IOException("EPG 节目单格式错误或不完整", ex);
        }
        handler.guide.finalizeSort();
        return handler.guide;
    }

    private static final class XmltvHandler extends DefaultHandler {
        final Guide guide = new Guide();
        final long minStart, maxStart;
        int depth, kept;
        boolean rootSeen;
        String channelId = "", programmeChannel = "", title = "", desc = "", textTag = "";
        long startMs, stopMs;
        StringBuilder text;

        XmltvHandler(long nowMs) {
            minStart = nowMs - PAST_WINDOW_MS;
            maxStart = nowMs + FUTURE_WINDOW_MS;
        }

        @Override
        public InputSource resolveEntity(String publicId, String systemId) {
            return new InputSource(new StringReader(""));
        }

        @Override
        public void startElement(String uri, String localName, String name, Attributes attrs)
                throws SAXException {
            depth++;
            if (depth > 64) throw new SAXException("XMLTV nesting limit");
            if (depth == 1) {
                if (!"tv".equals(name)) throw new SAXException("XMLTV root missing");
                rootSeen = true;
            } else if (depth == 2 && "channel".equals(name)) {
                channelId = value(attrs, "id");
            } else if (depth == 2 && "programme".equals(name)) {
                programmeChannel = value(attrs, "channel");
                startMs = parseXmltvTime(value(attrs, "start"));
                stopMs = parseXmltvTime(value(attrs, "stop"));
                title = desc = "";
            } else if (depth == 3 && ((!channelId.isEmpty() && "display-name".equals(name))
                    || (!programmeChannel.isEmpty() && ("title".equals(name) || "desc".equals(name))))) {
                text = new StringBuilder();
                textTag = name;
            }
        }

        @Override
        public void characters(char[] chars, int offset, int length) {
            if (text != null) text.append(chars, offset, length);
        }

        @Override
        public void endElement(String uri, String localName, String name) {
            if (depth == 3 && text != null && name.equals(textTag)) {
                String value = text.toString().trim();
                if ("display-name".equals(name)) guide.addAlias(channelId, value);
                else if ("title".equals(name) && title.isEmpty()) title = value;
                else if ("desc".equals(name) && desc.isEmpty()) desc = value;
                text = null;
                textTag = "";
            } else if (depth == 2 && "channel".equals(name)) {
                channelId = "";
            } else if (depth == 2 && "programme".equals(name)) {
                if (kept < MAX_PROGRAMS && !programmeChannel.isEmpty() && !title.isEmpty()
                        && startMs > 0 && startMs >= minStart && startMs <= maxStart) {
                    guide.addProgram(programmeChannel, new Program(title, desc, startMs, stopMs));
                    kept++;
                }
                programmeChannel = "";
            }
            depth--;
        }

        private static String value(Attributes attrs, String key) {
            String value = attrs.getValue(key);
            return value == null ? "" : value.trim();
        }
    }

    /** Enriches a parsed catalog's channels with current EPG program names in place. */
    public static int applyGuideToCatalog(LiveCatalog.Catalog catalog, Guide guide, long nowMs) {
        if (catalog == null || guide == null || guide.isEmpty()) return 0;
        int matched = 0;
        for (LiveCatalog.Group g : catalog.groups) {
            for (LiveCatalog.Channel ch : g.channels) {
                String existingEpg = ch.options.get("epg");
                boolean fromXmltv = "1".equals(ch.options.get("_epg_xmltv"));
                if (existingEpg != null && !existingEpg.trim().isEmpty() && !fromXmltv) {
                    continue;
                }
                String tvgName = ch.options.get("tvg-name");
                Program cur = guide.currentProgram(ch.id, tvgName, ch.name, nowMs);
                if (cur != null && !cur.title.isEmpty()) {
                    ch.options.put("epg", cur.title + " (" + cur.timeRangeLabel() + ")");
                    ch.options.put("_epg_xmltv", "1");
                    matched++;
                } else if (fromXmltv) {
                    ch.options.remove("epg");
                    ch.options.remove("_epg_xmltv");
                }
            }
        }
        return matched;
    }

    public static long parseXmltvTime(String raw) {
        if (raw == null) return 0L;
        Matcher m = XMLTV_TIME.matcher(raw.trim());
        if (!m.find()) return 0L;
        int year = Integer.parseInt(m.group(1));
        int month = Integer.parseInt(m.group(2)) - 1;
        int day = Integer.parseInt(m.group(3));
        int hour = Integer.parseInt(m.group(4));
        int min = Integer.parseInt(m.group(5));
        int sec = m.group(6) != null ? Integer.parseInt(m.group(6)) : 0;
        TimeZone tz;
        if (m.group(7) != null) {
            tz = TimeZone.getTimeZone("GMT" + m.group(7) + m.group(8) + ":" + m.group(9));
        } else {
            tz = TimeZone.getDefault();
        }
        Calendar cal = Calendar.getInstance(tz, Locale.ROOT);
        cal.clear();
        cal.set(year, month, day, hour, min, sec);
        return cal.getTimeInMillis();
    }

    /**
     * Checks whether a live channel declares IPTV catchup/replay support.
     */
    public static boolean supportsCatchup(LiveCatalog.Channel channel) {
        if (channel == null) return false;
        String mode = optionIgnoreCase(channel.options, "catchup");
        String source = optionIgnoreCase(channel.options, "catchup-source");
        return !mode.isEmpty() || !source.isEmpty();
    }

    public static int catchupDays(LiveCatalog.Channel channel) {
        if (channel == null) return 7;
        String raw = optionIgnoreCase(channel.options, "catchup-days");
        try {
            int n = Integer.parseInt(raw.trim());
            return Math.max(1, Math.min(14, n));
        } catch (Exception ignored) {
            return 7;
        }
    }

    /**
     * Builds a catchup / timeshift playback URL for a historical program according to Kodi/TiviMate
     * M3U {@code catchup} / {@code catchup-source} attributes.
     */
    public static String buildCatchupUrl(
            String liveStreamUrl,
            String catchupMode,
            String catchupSource,
            long startMs,
            long stopMs,
            TimeZone tz) {
        if (liveStreamUrl == null || liveStreamUrl.trim().isEmpty() || startMs <= 0) return "";
        String baseUrl = liveStreamUrl.trim();
        String mode = catchupMode == null ? "" : catchupMode.trim().toLowerCase(Locale.ROOT);
        String src = catchupSource == null ? "" : catchupSource.trim();
        long endMs = stopMs > startMs ? stopMs : startMs + 3600L * 1000L;
        TimeZone zone = tz != null ? tz : TimeZone.getDefault();

        if (src.isEmpty()) {
            if ("shift".equals(mode)) {
                src = "?utc=${start}&lutc=${end}";
                mode = "append";
            } else if ("flussonic".equals(mode)) {
                String replaced =
                        baseUrl.replaceFirst(
                                "/(?:index|video|playlist)\\.m3u8",
                                "/timeshift_abs-" + (startMs / 1000L) + ".m3u8");
                if (!replaced.equals(baseUrl)) return replaced;
                src = "?utc=${start}&lutc=${end}";
                mode = "append";
            } else {
                return "";
            }
        }

        String rendered = expandCatchupTemplate(src, startMs, endMs, zone);
        if ("append".equals(mode)
                || (mode.isEmpty() && (rendered.startsWith("?") || rendered.startsWith("&")))) {
            if (rendered.startsWith("?") && baseUrl.contains("?")) {
                return baseUrl + "&" + rendered.substring(1);
            }
            if (!rendered.startsWith("?") && !rendered.startsWith("&") && !baseUrl.endsWith("/")) {
                return baseUrl + (baseUrl.contains("?") ? "&" : "?") + rendered;
            }
            return baseUrl + rendered;
        }
        if (rendered.regionMatches(true, 0, "http://", 0, 7)
                || rendered.regionMatches(true, 0, "https://", 0, 8)) {
            return rendered;
        }
        try {
            return URI.create(baseUrl).resolve(rendered).toString();
        } catch (Exception ignored) {
            return baseUrl + rendered;
        }
    }

    private static String expandCatchupTemplate(
            String template, long startMs, long endMs, TimeZone zone) {
        long startSec = startMs / 1000L;
        long endSec = endMs / 1000L;
        long durSec = Math.max(60L, endSec - startSec);
        StringBuffer sb = new StringBuffer();
        Matcher m = CATCHUP_TOKEN.matcher(template);
        while (m.find()) {
            boolean isEnd = "e".equals(m.group(1));
            String spec = m.group(2);
            long ts = isEnd ? endMs : startMs;
            String val;
            if ("timestamp".equalsIgnoreCase(spec)) {
                val = Long.toString(ts / 1000L);
            } else {
                SimpleDateFormat fmt = new SimpleDateFormat(spec, Locale.ROOT);
                fmt.setTimeZone(zone);
                val = fmt.format(new Date(ts));
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(val));
        }
        m.appendTail(sb);
        String out = sb.toString();
        out = out.replace("${start}", Long.toString(startSec));
        out = out.replace("{start}", Long.toString(startSec));
        out = out.replace("{utc}", Long.toString(startSec));
        out = out.replace("${end}", Long.toString(endSec));
        out = out.replace("{end}", Long.toString(endSec));
        out = out.replace("{utcend}", Long.toString(endSec));
        out = out.replace("${duration}", Long.toString(durSec));
        out = out.replace("{duration}", Long.toString(durSec));
        Calendar cal = Calendar.getInstance(zone, Locale.ROOT);
        cal.setTimeInMillis(startMs);
        out = out.replace("{Y}", String.format(Locale.ROOT, "%04d", cal.get(Calendar.YEAR)));
        out = out.replace("{m}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.MONTH) + 1));
        out =
                out.replace(
                        "{d}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.DAY_OF_MONTH)));
        out = out.replace("{H}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.HOUR_OF_DAY)));
        out = out.replace("{M}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.MINUTE)));
        out = out.replace("{S}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.SECOND)));
        return out;
    }

    static String optionIgnoreCase(Map<String, String> map, String key) {
        if (map == null || key == null) return "";
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key) && e.getValue() != null) {
                return e.getValue().trim();
            }
        }
        return "";
    }

}
