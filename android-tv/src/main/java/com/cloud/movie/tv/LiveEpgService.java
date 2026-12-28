package com.cloud.movie.tv;

import com.cloud.movie.tv.LiveCatalog.Diagnostics;
import com.cloud.movie.tv.LiveCatalog.Diagnostics.GuideState;
import com.cloud.movie.tv.LiveCatalog.Exchange;
import com.cloud.movie.tv.LiveCatalog.Phase;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Pure-Java XMLTV ({@code .xml}, {@code .xml.gz}, {@code .zip}) and DIYP/JSON per-channel EPG
 * loader plus IPTV catchup / timeshift URL builder. Keeps bounded memory by filtering programs to
 * the active replay + upcoming window.
 */
public final class LiveEpgService {
    private LiveEpgService() {}

    private static final int MAX_COMPRESSED_BYTES = 12 * 1024 * 1024;
    private static final int MAX_XML_BYTES = 20 * 1024 * 1024;
    private static final int MAX_PROGRAMS = 200000;
    static final long CACHE_TTL_MS = 30L * 60L * 1000L;
    static final long STALE_DISK_TTL_MS = 6L * 60L * 60L * 1000L;
    private static final int MAX_CACHE_FILES = 4;
    private static final Pattern CACHE_NAME = Pattern.compile("[a-f0-9]{40}\\.gz");
    private static final long PAST_WINDOW_MS = 14L * 24L * 3600L * 1000L;
    private static final long FUTURE_WINDOW_MS = 36L * 3600L * 1000L;
    private static final long CHANNEL_CACHE_TTL_MS = 20L * 60L * 1000L;
    private static final long CHANNEL_NEGATIVE_TTL_MS = 5L * 60L * 1000L;
    private static final int XMLTV_CONNECT_TIMEOUT_MS = 5000;
    private static final int XMLTV_READ_TIMEOUT_MS = 10000;
    private static final int DIYP_CONNECT_TIMEOUT_MS = 3500;
    private static final int DIYP_READ_TIMEOUT_MS = 6000;

    private static final Map<String, CachedGuide> CACHE = new LinkedHashMap<>();
    private static final Map<String, CachedChannelPrograms> CHANNEL_CACHE =
            new LinkedHashMap<String, CachedChannelPrograms>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<String, CachedChannelPrograms> eldest) {
                    return size() > 256;
                }
            };
    private static final Logger LOGGER = Logger.getLogger(LiveEpgService.class.getName());

    private static final Pattern XML_ENCODING_PATTERN =
            Pattern.compile("(?i)<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']");
    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(x?[0-9A-Fa-f]+);");
    private static final Pattern ATTR_PATTERN =
            Pattern.compile("([A-Za-z0-9_:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    private static final Pattern CATCHUP_TOKEN = Pattern.compile("\\$\\{\\(([be])\\)([^}]+)\\}");
    private static final Pattern PER_CHANNEL_TEMPLATE =
            Pattern.compile(
                    "(?i)(?:\\{(?:name|channel|tvg[-_]?name|date|day)\\}|%7b(?:name|channel|tvg[-_]?name|date|day)%7d|/diyp(?:[/?]|$)|[?&]ch=)");
    private static final Pattern HHMM_PATTERN =
            Pattern.compile("^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?$");

    private static volatile Object feedRevision = new Object();

    static void invalidateRequests() {
        // Invalidating a subscription on the UI thread never waits for disk I/O.
        feedRevision = new Object();
    }

    static final class Request {
        private final Object feeds = feedRevision;
        final String url;
        final Map<String, String> headers;
        private final Map<String, String> effectiveHeaders;
        final File cacheDir;
        final String revision;
        final LiveCatalog.Channel requested;

        Request(String url, Map<String, String> headers, File cacheDir) {
            this(url, headers, cacheDir, "", null);
        }

        Request(
                String url,
                Map<String, String> headers,
                File cacheDir,
                String revision,
                LiveCatalog.Channel requested) {
            this.revision = revision;
            this.requested = requested;
            this.url = url;
            this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.effectiveHeaders = epgRequestHeaders(headers);
            this.cacheDir = cacheDir;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Request)) return false;
            Request request = (Request) other;
            return requested == request.requested && sameSource(request);
        }

        boolean current() {
            return feeds == feedRevision;
        }

        boolean sameSource(Request request) {
            return request != null
                    && feeds == request.feeds
                    && revision.equals(request.revision)
                    && url.equals(request.url)
                    && effectiveHeaders.equals(request.effectiveHeaders)
                    && java.util.Objects.equals(cacheDir, request.cacheDir);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(
                    url, effectiveHeaders, cacheDir, revision, requested, feeds);
        }
    }

    enum Issue {
        REFUSED("节目单源拒绝访问，请在设置中更换已获授权的节目单源"),
        PARTIAL("部分节目单源拒绝访问，其余来源加载失败，可重试"),
        FORMAT("节目单格式错误或不完整，可重试"),
        NETWORK("节目单加载失败，可重试");

        final String label;

        Issue(String label) {
            this.label = label;
        }
    }

    static final class GuideFailure extends IOException {
        final Issue issue;

        GuideFailure(Issue issue, Throwable cause) {
            super(issue.label, cause);
            this.issue = issue;
        }
    }

    private static final class Failures {
        int refused, invalid;
        IOException last;

        void record(IOException failure) {
            last = failure;
            if (failure instanceof GuideFailure) {
                Issue kind = ((GuideFailure) failure).issue;
                if (kind == Issue.REFUSED) refused++;
                if (kind == Issue.FORMAT) invalid++;
            }
        }

        GuideFailure result(int candidates) {
            Issue issue =
                    refused > 0
                            ? (refused == candidates ? Issue.REFUSED : Issue.PARTIAL)
                            : invalid > 0 ? Issue.FORMAT : Issue.NETWORK;
            Diagnostics.guide(
                    issue == Issue.REFUSED
                            ? GuideState.REFUSED
                            : issue == Issue.PARTIAL
                                    ? GuideState.PARTIAL
                                    : issue == Issue.FORMAT ? GuideState.FORMAT : GuideState.FAILED,
                    candidates,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0);
            return new GuideFailure(issue, last);
        }
    }

    interface GuideLoad {
        Guide read() throws Exception;
    }

    static void loadGuide(GuideLoad readDisk, GuideLoad refresh, Flights.Subscriber publish) {
        loadWithOutcome(
                readDisk, refresh, (guide, complete, issue) -> publish.receive(guide, complete));
    }

    static void loadWithOutcome(GuideLoad readDisk, GuideLoad refresh, Flights.Receiver publish) {
        Guide fresh = null;
        Issue issue = null;
        try {
            if (readDisk != null) {
                Guide disk = null;
                try {
                    disk = readDisk.read();
                } catch (Exception ignored) {
                    // An unreadable cache still permits a network refresh.
                }
                if (disk != null) publish.receive(disk, false, null);
            }
            fresh = refresh.read();
        } catch (Exception failure) {
            issue =
                    failure instanceof GuideFailure
                            ? ((GuideFailure) failure).issue
                            : Issue.NETWORK;
        } finally {
            publish.receive(fresh, true, issue);
        }
    }

    /** Main-thread registry. Subscribers keep their own session and source guards. */
    static final class Flights {
        interface Subscriber {
            void receive(Guide guide, boolean complete);
        }

        interface Receiver {
            void receive(Guide guide, boolean complete, Issue issue);
        }

        private static final class Flight {
            final List<Receiver> subscribers = new ArrayList<>();
            Guide diskSnapshot;
        }

        private final Map<Request, Flight> pending = new HashMap<>();

        boolean join(Request request, Subscriber subscriber) {
            return join(request, (guide, complete, issue) -> subscriber.receive(guide, complete));
        }

        boolean join(Request request, Receiver subscriber) {
            Flight existing = pending.get(request);
            if (existing != null) {
                existing.subscribers.add(subscriber);
                if (existing.diskSnapshot != null)
                    subscriber.receive(existing.diskSnapshot, false, null);
                return false;
            }
            Flight flight = new Flight();
            flight.subscribers.add(subscriber);
            pending.put(request, flight);
            return true;
        }

        void publish(Request request, Guide guide, boolean complete) {
            publish(request, guide, complete, null);
        }

        void publish(Request request, Guide guide, boolean complete, Issue issue) {
            Flight flight = complete ? pending.remove(request) : pending.get(request);
            if (flight == null) return;
            if (!complete) flight.diskSnapshot = guide;
            for (Receiver subscriber : new ArrayList<>(flight.subscribers)) {
                subscriber.receive(guide, complete, issue);
            }
        }
    }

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
            return startMs <= nowMs
                    && (stopMs > 0 ? nowMs < stopMs : nowMs - startMs < 86_400_000L);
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

    static final class ChannelProgramsResult {
        final List<Program> programs;
        final boolean success;
        final String error;

        private ChannelProgramsResult(List<Program> programs, boolean success, String error) {
            this.programs = Collections.unmodifiableList(new ArrayList<>(programs));
            this.success = success;
            this.error = error;
        }

        static ChannelProgramsResult success(List<Program> programs) {
            return new ChannelProgramsResult(programs, true, "");
        }

        static ChannelProgramsResult failure(String error) {
            return new ChannelProgramsResult(Collections.emptyList(), false, error);
        }
    }

    public static final class Guide {
        private volatile boolean truncated;
        // An unmatched answer can explain a manual lookup but cannot replace a full session
        // snapshot.
        boolean unmatched;
        private volatile boolean perChannelOnDemand;
        private int rows, kept, outside;

        String emptyNotice() {
            if (rows == 0) return "节目单没有记录";
            if (outside == rows) return "节目单在当前时段内没有记录";
            return "节目单条目无效，请检查来源";
        }

        void reportParse() {
            GuideState state =
                    truncated
                            ? GuideState.PREVIEW
                            : !isEmpty()
                                    ? GuideState.PARSED
                                    : rows == 0
                                            ? GuideState.EMPTY
                                            : outside == rows
                                                    ? GuideState.OUTSIDE_WINDOW
                                                    : GuideState.INVALID_ROWS;
            Diagnostics.guide(state, 0, rows, kept, channelCount(), 0, 0, 0);
        }

        void reportCoverage(LiveCatalog.Catalog catalog, long now) {
            if (!Diagnostics.active() || catalog == null || isEmpty()) return;
            int checked = 0, matched = 0, live = 0;
            // Diagnostics run off the UI thread and sample at most 256 catalogue rows.
            outer:
            for (LiveCatalog.Group group : catalog.groups) {
                for (LiveCatalog.Channel ch : group.channels) {
                    if (checked >= 256) break outer;
                    checked++;
                    List<Program> list =
                            programsFor(ch.id, ch.options.get("tvg-name"), ch.name, now);
                    if (list.isEmpty()) continue;
                    matched++;
                    for (Program p : list) {
                        if (p.isLiveAt(now)) {
                            live++;
                            break;
                        }
                    }
                }
            }
            Diagnostics.guide(
                    matched == 0
                            ? GuideState.UNMATCHED
                            : live == 0 ? GuideState.NO_CURRENT : GuideState.CURRENT,
                    0,
                    rows,
                    kept,
                    channelCount(),
                    checked,
                    matched,
                    live);
        }

        public boolean truncated() {
            return truncated;
        }

        public boolean isPerChannelOnDemand() {
            return perChannelOnDemand;
        }

        void markPerChannelOnDemand() {
            this.perChannelOnDemand = true;
        }

        private final Map<String, List<Program>> byChannelId = new HashMap<>();
        private final Map<String, Set<String>> idsByLowerId = new HashMap<>();
        private final Map<String, Set<String>> displayNamesById = new HashMap<>();
        private final Map<String, Set<String>> idByCanonicalName = new HashMap<>();
        private final Map<String, Set<String>> idByCompactName = new HashMap<>();
        private final Map<String, Set<String>> idByRelaxedName = new HashMap<>();

        public synchronized boolean isEmpty() {
            return byChannelId.isEmpty();
        }

        public synchronized int channelCount() {
            return byChannelId.size();
        }

        public List<Program> programsFor(String tvgId, String tvgName, String channelName) {
            return programsFor(tvgId, tvgName, channelName, 0L);
        }

        public synchronized List<Program> programsFor(
                String tvgId, String tvgName, String channelName, long nowMs) {
            // 1. Direct tvg-id match only when consistent with channel display name (prevents
            //    numeric or copy-pasted tvg-id collisions like tvg-id="5" on CCTV-5+).
            if (tvgId != null && !tvgId.trim().isEmpty()) {
                String trimmedId = tvgId.trim();
                Set<String> idMatches = idsByLowerId.get(trimmedId.toLowerCase(Locale.ROOT));
                List<Program> directBest = pickBestList(idMatches, nowMs, tvgName, channelName);
                if (directBest != null) return new ArrayList<>(directBest);
            }
            // 2. Canonical normalized channel name match (CCTV-5+, 东方卫视, etc.)
            for (String candidate : new String[] {tvgName, channelName, tvgId}) {
                if (candidate == null || candidate.trim().isEmpty()) continue;
                String canon =
                        LiveQualityPolicy.canonicalChannelName(candidate).toLowerCase(Locale.ROOT);
                List<Program> best =
                        pickBestList(idByCanonicalName.get(canon), nowMs, tvgName, channelName);
                if (best != null) return new ArrayList<>(best);
            }
            // 3. Compact alphanumeric/CJK match (traditional->simplified, punctuation stripped)
            for (String candidate : new String[] {tvgName, channelName, tvgId}) {
                if (candidate == null || candidate.trim().isEmpty()) continue;
                String compact = compactMatchKey(candidate);
                if (compact.isEmpty()) continue;
                List<Program> best =
                        pickBestList(idByCompactName.get(compact), nowMs, tvgName, channelName);
                if (best != null) return new ArrayList<>(best);
            }
            // 4. Relaxed alias fallback (4K simulcast 东方卫视4K->东方卫视, 重庆都市频道<->重庆都市, CQTV/BTV/SDETV)
            for (String candidate : new String[] {tvgName, channelName, tvgId}) {
                if (candidate == null || candidate.trim().isEmpty()) continue;
                String relaxed = relaxedMatchKey(candidate);
                if (relaxed.isEmpty()) continue;
                List<Program> best =
                        pickBestList(idByRelaxedName.get(relaxed), nowMs, tvgName, channelName);
                if (best != null) return new ArrayList<>(best);
            }
            return Collections.emptyList();
        }

        private boolean idConsistentWithName(String idKey, String tvgName, String channelName) {
            boolean hasReqName =
                    (tvgName != null && !tvgName.trim().isEmpty())
                            || (channelName != null && !channelName.trim().isEmpty());
            if (!hasReqName) return true;
            Set<String> names = displayNamesById.get(idKey);
            if (names == null || names.isEmpty()) return true;
            for (String req : new String[] {tvgName, channelName}) {
                if (req == null || req.trim().isEmpty()) continue;
                String reqCanon =
                        LiveQualityPolicy.canonicalChannelName(req).toLowerCase(Locale.ROOT);
                String reqCompact = compactMatchKey(req);
                String reqRelaxed = relaxedMatchKey(req);
                for (String dn : names) {
                    if (dn == null || dn.isEmpty()) continue;
                    String dnCanon =
                            LiveQualityPolicy.canonicalChannelName(dn).toLowerCase(Locale.ROOT);
                    if (!reqCanon.isEmpty() && reqCanon.equals(dnCanon)) return true;
                    String dnCompact = compactMatchKey(dn);
                    if (!reqCompact.isEmpty() && reqCompact.equals(dnCompact)) return true;
                    String dnRelaxed = relaxedMatchKey(dn);
                    if (!reqRelaxed.isEmpty() && reqRelaxed.equals(dnRelaxed)) return true;
                }
            }
            return false;
        }

        private List<Program> pickBestList(
                Set<String> ids, long nowMs, String tvgName, String channelName) {
            if (ids == null || ids.isEmpty()) return null;
            List<Program> best = null;
            int bestScore = Integer.MIN_VALUE;
            for (String id : ids) {
                // A rejected numeric ID is indexed as an alias too. Never let the later
                // compact or relaxed lookup undo the display-name check.
                if (!idConsistentWithName(id, tvgName, channelName)) continue;
                List<Program> list = byChannelId.get(id);
                if (list == null || list.isEmpty()) continue;
                if (ids.size() == 1 || nowMs <= 0L) {
                    if (best == null || list.size() > best.size()) best = list;
                    continue;
                }
                int score = scoreScheduleTrack(list, nowMs);
                if (score > bestScore) {
                    bestScore = score;
                    best = list;
                }
            }
            return best;
        }

        public Program currentProgram(
                String tvgId, String tvgName, String channelName, long nowMs) {
            List<Program> list = programsFor(tvgId, tvgName, channelName, nowMs);
            for (Program p : list) {
                if (p.isLiveAt(nowMs)) return p;
            }
            return null;
        }

        public List<Program> pastPrograms(
                String tvgId, String tvgName, String channelName, long nowMs, int maxDays) {
            long cutoff = nowMs - Math.max(1, Math.min(14, maxDays)) * 24L * 3600L * 1000L;
            List<Program> list = programsFor(tvgId, tvgName, channelName, nowMs);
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
            List<Program> list = programsFor(tvgId, tvgName, channelName, nowMs);
            List<Program> out = new ArrayList<>();
            for (Program p : list) {
                if (p.startMs > nowMs) {
                    out.add(p);
                    if (out.size() >= limit) break;
                }
            }
            return out;
        }

        synchronized void addAlias(String channelId, String displayName) {
            addAlias(channelId, displayName, false);
        }

        synchronized void addDisplayName(String channelId, String displayName) {
            addAlias(channelId, displayName, true);
        }

        private void addAlias(String channelId, String displayName, boolean explicitDisplayName) {
            if (channelId == null || channelId.trim().isEmpty()) return;
            String idKey = channelId.trim();
            registerIdKey(idKey);
            if (displayName != null && !displayName.trim().isEmpty()) {
                String trimmedDisplay = displayName.trim();
                if (explicitDisplayName) {
                    Set<String> names = displayNamesById.get(idKey);
                    if (names == null) {
                        names = new LinkedHashSet<>();
                        displayNamesById.put(idKey, names);
                    }
                    names.add(trimmedDisplay);
                }
                indexAliasKey(idKey, trimmedDisplay);
            }
            indexAliasKey(idKey, idKey);
        }

        private void registerIdKey(String idKey) {
            String lower = idKey.toLowerCase(Locale.ROOT);
            Set<String> bucket = idsByLowerId.get(lower);
            if (bucket == null) {
                bucket = new LinkedHashSet<>();
                idsByLowerId.put(lower, bucket);
            }
            bucket.add(idKey);
        }

        private void indexAliasKey(String idKey, String rawName) {
            String canon = LiveQualityPolicy.canonicalChannelName(rawName).toLowerCase(Locale.ROOT);
            if (!canon.isEmpty()) {
                Set<String> nameIds = idByCanonicalName.get(canon);
                if (nameIds == null) {
                    nameIds = new LinkedHashSet<>();
                    idByCanonicalName.put(canon, nameIds);
                }
                nameIds.add(idKey);
            }
            String compact = compactMatchKey(rawName);
            if (!compact.isEmpty()) {
                Set<String> compactIds = idByCompactName.get(compact);
                if (compactIds == null) {
                    compactIds = new LinkedHashSet<>();
                    idByCompactName.put(compact, compactIds);
                }
                compactIds.add(idKey);
            }
            String relaxed = relaxedMatchKey(rawName);
            if (!relaxed.isEmpty()) {
                Set<String> relaxedIds = idByRelaxedName.get(relaxed);
                if (relaxedIds == null) {
                    relaxedIds = new LinkedHashSet<>();
                    idByRelaxedName.put(relaxed, relaxedIds);
                }
                relaxedIds.add(idKey);
            }
        }

        synchronized void addProgram(String channelId, Program program) {
            if (channelId == null || channelId.trim().isEmpty() || program.title.isEmpty()) return;
            String idKey = channelId.trim();
            registerIdKey(idKey);
            List<Program> programs = byChannelId.get(idKey);
            if (programs == null) {
                programs = new ArrayList<>();
                byChannelId.put(idKey, programs);
            }
            programs.add(program);
            indexAliasKey(idKey, idKey);
        }

        synchronized void mergeChannelPrograms(
                String channelId, List<String> aliases, List<Program> incoming) {
            if (channelId == null
                    || channelId.trim().isEmpty()
                    || incoming == null
                    || incoming.isEmpty()) {
                return;
            }
            String idKey = channelId.trim();
            registerIdKey(idKey);
            List<Program> list = byChannelId.get(idKey);
            if (list == null) {
                list = new ArrayList<>(incoming.size());
                byChannelId.put(idKey, list);
            }
            Set<String> existingKeys = new HashSet<>(list.size() * 2 + 1);
            for (Program p : list) {
                existingKeys.add(p.startMs + "|" + normalizeProgramTitleKey(p.title));
            }
            for (Program p : incoming) {
                if (p == null || p.title.isEmpty() || p.startMs <= 0L) continue;
                if (existingKeys.add(p.startMs + "|" + normalizeProgramTitleKey(p.title))) {
                    list.add(p);
                }
            }
            indexAliasKey(idKey, idKey);
            if (aliases != null) {
                for (String alias : aliases) {
                    if (alias != null && !alias.trim().isEmpty()) {
                        addDisplayName(idKey, alias);
                    }
                }
            }
            sortAndFillStops(list, System.currentTimeMillis());
        }

        synchronized void finalizeSort() {
            finalizeSort(0L);
        }

        synchronized void finalizeSort(long nowMs) {
            for (List<Program> list : byChannelId.values()) {
                sortAndFillStops(list, nowMs);
            }
        }

        private static void sortAndFillStops(List<Program> list, long nowMs) {
            if (list == null || list.isEmpty()) return;
            Collections.sort(
                    list,
                    (a, b) -> {
                        int cmp = Long.compare(a.startMs, b.startMs);
                        if (cmp != 0) return cmp;
                        cmp =
                                Long.compare(
                                        b.stopMs > b.startMs ? 1 : 0, a.stopMs > a.startMs ? 1 : 0);
                        if (cmp != 0) return cmp;
                        return Integer.compare(b.title.length(), a.title.length());
                    });

            // 1. Remove exact or near-identical same-start duplicates (e.g. "中华古树(4K)" vs "中华古树
            // (4K)")
            List<Program> deduped = new ArrayList<>(list.size());
            for (int i = 0, n = list.size(); i < n; i++) {
                Program cur = list.get(i);
                if (deduped.isEmpty()) {
                    deduped.add(cur);
                    continue;
                }
                Program prev = deduped.get(deduped.size() - 1);
                if (Math.abs(cur.startMs - prev.startMs) <= 2L * 60_000L
                        && normalizeProgramTitleKey(cur.title)
                                .equals(normalizeProgramTitleKey(prev.title))) {
                    if (prev.stopMs <= prev.startMs && cur.stopMs > cur.startMs) {
                        deduped.set(deduped.size() - 1, cur);
                    }
                    continue;
                }
                deduped.add(cur);
            }

            // 2. De-interleave merged dual-provider schedules when significant overlaps exist
            int overlapCount = 0;
            for (int i = 1, n = deduped.size(); i < n; i++) {
                Program prev = deduped.get(i - 1);
                Program cur = deduped.get(i);
                if (prev.stopMs > prev.startMs && prev.stopMs - cur.startMs >= 5L * 60_000L) {
                    overlapCount++;
                }
            }
            List<Program> cleaned = deduped;
            if (overlapCount >= 2 || (deduped.size() >= 3 && overlapCount * 4 >= deduped.size())) {
                List<List<Program>> tracks = new ArrayList<>(4);
                for (int i = 0, n = deduped.size(); i < n; i++) {
                    Program p = deduped.get(i);
                    int bestTrack = -1;
                    long bestGap = Long.MAX_VALUE;
                    for (int t = 0; t < tracks.size(); t++) {
                        List<Program> tr = tracks.get(t);
                        Program last = tr.get(tr.size() - 1);
                        long lastEnd = last.stopMs > last.startMs ? last.stopMs : last.startMs;
                        if (lastEnd <= p.startMs + 2L * 60_000L) {
                            long gap = Math.abs(p.startMs - lastEnd);
                            if (gap < bestGap) {
                                bestGap = gap;
                                bestTrack = t;
                            }
                        }
                    }
                    if (bestTrack >= 0) {
                        tracks.get(bestTrack).add(p);
                    } else if (tracks.size() < 4) {
                        List<Program> fresh = new ArrayList<>();
                        fresh.add(p);
                        tracks.add(fresh);
                    }
                }
                if (tracks.size() > 1) {
                    List<Program> winner = tracks.get(0);
                    int bestScore = scoreScheduleTrack(winner, nowMs);
                    for (int t = 1; t < tracks.size(); t++) {
                        List<Program> cand = tracks.get(t);
                        int sc = scoreScheduleTrack(cand, nowMs);
                        if (sc > bestScore) {
                            bestScore = sc;
                            winner = cand;
                        }
                    }
                    cleaned = winner;
                }
            }

            list.clear();
            list.addAll(cleaned);
            for (int i = 0; i < list.size() - 1; i++) {
                Program cur = list.get(i);
                Program next = list.get(i + 1);
                if (cur.stopMs <= 0L
                        && next.startMs > cur.startMs
                        && next.startMs - cur.startMs <= 24L * 3600L * 1000L) {
                    list.set(i, new Program(cur.title, cur.desc, cur.startMs, next.startMs));
                }
            }
        }

        private static String normalizeProgramTitleKey(String title) {
            if (title == null || title.isEmpty()) return "";
            StringBuilder sb = new StringBuilder(title.length());
            for (int i = 0, n = title.length(); i < n; i++) {
                char c = title.charAt(i);
                if (Character.isWhitespace(c)
                        || c == '('
                        || c == ')'
                        || c == '（'
                        || c == '）'
                        || c == '-'
                        || c == '_'
                        || c == ':'
                        || c == '：') {
                    continue;
                }
                sb.append(Character.toLowerCase(c));
            }
            return sb.toString();
        }

        private static boolean isGenericProgramTitle(String title) {
            if (title == null) return true;
            String t = title.trim();
            return t.isEmpty()
                    || "电视剧".equals(t)
                    || "电影".equals(t)
                    || "精彩节目".equals(t)
                    || "节目".equals(t)
                    || "暂无节目".equals(t)
                    || "广告".equals(t)
                    || "宣传片".equals(t);
        }

        private static int scoreScheduleTrack(List<Program> track, long nowMs) {
            if (track == null || track.isEmpty()) return Integer.MIN_VALUE;
            int score = Math.min(track.size(), 80) * 4;
            boolean coversNow = false;
            int specificCount = 0;
            int genericCount = 0;
            int contiguousCount = 0;
            long prevEnd = -1L;
            for (int i = 0, n = track.size(); i < n; i++) {
                Program p = track.get(i);
                if (nowMs > 0L) {
                    if (!coversNow && p.isLiveAt(nowMs)) {
                        coversNow = true;
                        score += 4000;
                    } else if (p.startMs > nowMs && p.startMs - nowMs <= 24L * 3600L * 1000L) {
                        score += 20;
                    }
                }
                if (isGenericProgramTitle(p.title)) genericCount++;
                else specificCount++;
                if (prevEnd > 0L && Math.abs(p.startMs - prevEnd) <= 2L * 60_000L) {
                    contiguousCount++;
                }
                prevEnd = p.stopMs > p.startMs ? p.stopMs : -1L;
            }
            score += Math.min(specificCount, 60) * 18 - Math.min(genericCount, 40) * 16;
            score += Math.min(contiguousCount, 60) * 8;
            return score;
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

    private static final class CachedChannelPrograms {
        final List<Program> programs;
        final long fetchedAt;

        CachedChannelPrograms(List<Program> programs, long fetchedAt) {
            this.programs = programs;
            this.fetchedAt = fetchedAt;
        }
    }

    static String compactMatchKey(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String canon = LiveQualityPolicy.canonicalChannelName(raw);
        if (canon == null || canon.isEmpty()) canon = raw.trim();
        String simplified = normalizeTraditionalChannelChars(canon).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(simplified.length());
        for (int i = 0; i < simplified.length(); i++) {
            char c = simplified.charAt(i);
            if (c == '+' || (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || c >= 0x4e00) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static String relaxedMatchKey(String raw) {
        String key = compactMatchKey(raw);
        if (key.isEmpty()) return "";
        if (key.startsWith("cqtv") && key.length() > 4) {
            key = "重庆" + key.substring(4);
        } else if (key.startsWith("btv") && key.length() > 3) {
            key = "北京" + key.substring(3);
        } else if ("sdetv".equals(key) || "山东教育卫视".equals(key) || "山东教育台".equals(key)) {
            return "山东教育";
        } else if ("新疆兵团卫视".equals(key)) {
            return "兵团卫视";
        }
        if ((key.endsWith("卫视4k") || key.endsWith("卫视8k")) && !key.startsWith("cctv")) {
            key = key.substring(0, key.length() - 2);
        }
        if (key.endsWith("电视台") && key.length() > 4) {
            key = key.substring(0, key.length() - 3);
        } else if (key.endsWith("频道") && key.length() > 3) {
            key = key.substring(0, key.length() - 2);
        } else if (key.endsWith("台") && key.length() > 3 && !key.endsWith("卫视台")) {
            key = key.substring(0, key.length() - 1);
        } else if (key.endsWith("卫视台") && key.length() > 3) {
            key = key.substring(0, key.length() - 1);
        }
        return key;
    }

    private static String normalizeTraditionalChannelChars(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '衛':
                    c = '卫';
                    break;
                case '視':
                    c = '视';
                    break;
                case '臺':
                    c = '台';
                    break;
                case '鳳':
                    c = '凤';
                    break;
                case '凰':
                    c = '凰';
                    break;
                case '綜':
                    c = '综';
                    break;
                case '體':
                    c = '体';
                    break;
                case '聞':
                    c = '闻';
                    break;
                case '電':
                    c = '电';
                    break;
                case '紀':
                    c = '纪';
                    break;
                case '錄':
                    c = '录';
                    break;
                case '頻':
                    c = '频';
                    break;
                case '劇':
                    c = '剧';
                    break;
                case '國':
                    c = '国';
                    break;
                case '華':
                    c = '华';
                    break;
                case '東':
                    c = '东';
                    break;
                case '廣':
                    c = '广';
                    break;
                case '遼':
                    c = '辽';
                    break;
                case '寧':
                    c = '宁';
                    break;
                case '陝':
                    c = '陕';
                    break;
                case '蘇':
                    c = '苏';
                    break;
                case '雲':
                    c = '云';
                    break;
                case '貴':
                    c = '贵';
                    break;
                case '齊':
                    c = '齐';
                    break;
                case '魯':
                    c = '鲁';
                    break;
                case '樂':
                    c = '乐';
                    break;
                case '藝':
                    c = '艺';
                    break;
                case '戲':
                    c = '戏';
                    break;
                case '經':
                    c = '经';
                    break;
                case '財':
                    c = '财';
                    break;
                case '訊':
                    c = '讯';
                    break;
                case '資':
                    c = '资';
                    break;
                case '灣':
                    c = '湾';
                    break;
                case '線':
                    c = '线';
                    break;
                default:
                    break;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    public static String firstEpgUrl(LiveCatalog.Catalog catalog, String userEpgUrl) {
        List<String> urls = candidateEpgUrls(catalog, userEpgUrl);
        return urls.isEmpty() ? "" : urls.get(0);
    }

    // Keep literal commas inside paths and query values in storage, HTTP requests and
    // cache keys. At this stage the catalogue has already resolved relative declarations.
    static String[] splitEpgUrls(String spec) {
        return spec.trim().split("(?i),\\s*(?=https?://)|\\s+");
    }

    static List<String> candidateEpgUrls(LiveCatalog.Catalog catalog, String userEpgUrl) {
        if (userEpgUrl != null && !userEpgUrl.trim().isEmpty()) {
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (String part : splitEpgUrls(userEpgUrl)) {
                String candidate = part.trim();
                if (Cms.isHttp(candidate)) out.add(candidate);
            }
            if (!out.isEmpty()) return new ArrayList<>(out);
            return Collections.singletonList(userEpgUrl.trim());
        }
        return LiveCatalog.declaredEpgUrls(catalog);
    }

    static String joinEpgUrls(List<String> urls) {
        if (urls == null || urls.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String u : urls) {
            if (u == null || u.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(u.trim());
        }
        return sb.toString();
    }

    static boolean isPerChannelEpgUrl(String url) {
        return url != null && PER_CHANNEL_TEMPLATE.matcher(url.trim()).find();
    }

    static String normalizeEpgUrlForStorage(String raw) throws Exception {
        if (raw == null || raw.trim().isEmpty()) return "";
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String part : splitEpgUrls(raw)) {
            String candidate = part.trim();
            if (candidate.isEmpty()) continue;
            if (!Cms.isHttp(candidate)) {
                throw new IOException("EPG 地址须以 http:// 或 https:// 开头");
            }
            String safe = candidate.replace("{", "__LBRACE__").replace("}", "__RBRACE__");
            String norm =
                    Cms.normalizeHttp(safe).replace("__LBRACE__", "{").replace("__RBRACE__", "}");
            normalized.add(norm);
        }
        if (normalized.isEmpty()) throw new IOException("EPG 地址无效");
        return joinEpgUrls(new ArrayList<>(normalized));
    }

    public static Guide load(String epgUrl) throws Exception {
        return load(epgUrl, System.currentTimeMillis());
    }

    public static Guide load(String epgUrl, long nowMs) throws Exception {
        if (epgUrl == null || !Cms.isHttp(epgUrl.trim())) {
            throw new IOException("EPG 节目单地址无效");
        }
        String normUrl = Cms.normalizeHttp(epgUrl.trim());
        Guide hit = peekMemoryCached(normUrl, nowMs);
        if (hit != null) return hit;
        Guide guide = readGuide(normUrl, Collections.emptyMap(), nowMs, guideDeadline()).guide;
        putMemoryCached(normUrl, guide, nowMs);
        return guide;
    }

    static Guide peekMemoryCached(String urlSpec, long nowMs) {
        return peekMemoryCached(urlSpec, Collections.emptyMap(), nowMs);
    }

    static Guide peekMemoryCached(String urlSpec, Map<String, String> headers, long nowMs) {
        if (urlSpec == null || urlSpec.trim().isEmpty()) return null;
        String key = requestCacheKey(urlSpec, headers);
        synchronized (CACHE) {
            CachedGuide hit = CACHE.get(key);
            if (hit != null && nowMs - hit.fetchedAt < CACHE_TTL_MS) {
                return hit.guide;
            }
        }
        return null;
    }

    static void putMemoryCached(String urlSpec, Guide guide, long nowMs) {
        putMemoryCached(urlSpec, Collections.emptyMap(), guide, nowMs);
    }

    static void putMemoryCached(
            String urlSpec, Map<String, String> headers, Guide guide, long nowMs) {
        if (urlSpec == null
                || urlSpec.trim().isEmpty()
                || guide == null
                || guide.isEmpty()
                || guide.truncated()) return;
        synchronized (CACHE) {
            String key = requestCacheKey(urlSpec, headers);
            if (!CACHE.containsKey(key) && CACHE.size() >= 6)
                CACHE.remove(CACHE.keySet().iterator().next());
            CACHE.put(key, new CachedGuide(guide, nowMs));
        }
    }

    /** Reads a fresh disk snapshot. The caller can display it while a network refresh runs. */
    static synchronized Guide readCached(String url, File cacheDir, long nowMs) {
        return readCached(url, Collections.emptyMap(), cacheDir, nowMs);
    }

    static synchronized Guide readCached(
            String url, Map<String, String> headers, File cacheDir, long nowMs) {
        return readCachedWithin(url, headers, cacheDir, nowMs, CACHE_TTL_MS);
    }

    static synchronized Guide readStaleCached(String url, File cacheDir, long nowMs) {
        return readStaleCached(url, Collections.emptyMap(), cacheDir, nowMs);
    }

    static synchronized Guide readStaleCached(
            String url, Map<String, String> headers, File cacheDir, long nowMs) {
        return readCachedWithin(url, headers, cacheDir, nowMs, STALE_DISK_TTL_MS);
    }

    static synchronized boolean isDiskCacheFresh(String url, File cacheDir, long nowMs) {
        return isDiskCacheFresh(url, Collections.emptyMap(), cacheDir, nowMs);
    }

    static synchronized boolean isDiskCacheFresh(
            String url, Map<String, String> headers, File cacheDir, long nowMs) {
        File file = cacheFile(url, headers, cacheDir);
        return file != null && file.isFile() && (nowMs - file.lastModified()) < CACHE_TTL_MS;
    }

    private static Guide readCachedWithin(
            String url, Map<String, String> headers, File cacheDir, long nowMs, long maxAgeMs) {
        File file = cacheFile(url, headers, cacheDir);
        if (file == null || !file.isFile() || nowMs - file.lastModified() >= maxAgeMs) return null;
        try (InputStream in = new FileInputStream(file)) {
            byte[] raw = readBounded(in, MAX_COMPRESSED_BYTES);
            if (!isGzip(raw)) throw new IOException("Invalid cached XMLTV compression");
            Guide guide = parseXmltv(raw, nowMs);
            if (guide.isEmpty() && !guide.truncated()) return null;
            return guide;
        } catch (IOException invalid) {
            file.delete();
            return null;
        }
    }

    static Guide refresh(String urlSpec, Map<String, String> headers, File cacheDir, long nowMs)
            throws IOException {
        return refresh(urlSpec, headers, cacheDir, nowMs, null);
    }

    private static boolean includesChannel(Guide guide, LiveCatalog.Channel channel, long nowMs) {
        return channel == null
                || !guide.programsFor(
                                channel.id, channel.options.get("tvg-name"), channel.name, nowMs)
                        .isEmpty();
    }

    // Request ordering is independent of the programme clock and disk timestamp precision.
    private static final Map<String, Request> refreshOwners = new HashMap<>();

    static Guide refresh(
            String urlSpec,
            Map<String, String> headers,
            File cacheDir,
            long nowMs,
            LiveCatalog.Channel requested)
            throws IOException {
        return refresh(
                new Request(
                        urlSpec,
                        headers == null ? Collections.emptyMap() : headers,
                        cacheDir,
                        "",
                        requested),
                nowMs);
    }

    static Guide refresh(Request owner, long nowMs) throws IOException {
        if (owner.url == null || owner.url.trim().isEmpty()) throw new IOException("EPG 节目单地址无效");
        String key = requestCacheKey(owner.url, owner.headers);
        synchronized (refreshOwners) {
            if (!owner.current()) throw new IOException("节目单来源已更新");
            refreshOwners.put(key, owner);
        }
        try {
            return fetchGuide(
                    owner.url, owner.headers, owner.cacheDir, nowMs, owner.requested, owner);
        } finally {
            synchronized (refreshOwners) {
                if (refreshOwners.get(key) == owner) refreshOwners.remove(key);
            }
        }
    }

    private static void commitGuide(
            String spec,
            Map<String, String> headers,
            File dir,
            long now,
            LoadedGuideBytes result,
            Request owner) {
        synchronized (refreshOwners) {
            if (!owner.current() || refreshOwners.get(requestCacheKey(spec, headers)) != owner)
                return;
            writeCache(cacheFile(spec, headers, dir), result.raw, now, owner);
            if (owner.current()) putMemoryCached(spec, headers, result.guide, now);
        }
    }

    private static Guide fetchGuide(
            String urlSpec,
            Map<String, String> headers,
            File cacheDir,
            long nowMs,
            LiveCatalog.Channel requested,
            Request owner)
            throws IOException {
        Set<String> unique = new LinkedHashSet<>();
        for (String part : splitEpgUrls(urlSpec)) {
            String candidate = part.trim();
            if (!candidate.isEmpty() && Cms.isHttp(candidate)) unique.add(candidate);
        }
        List<String> urls = new ArrayList<>(unique);
        if (urls.isEmpty()) throw new IOException("EPG 节目单地址无效");
        final long deadline = guideDeadline();
        if (urls.size() == 1 || isPerChannelEpgUrl(urls.get(0))) {
            Failures failures = new Failures();
            Guide guide =
                    refreshSequential(
                            urlSpec, urls, headers, cacheDir, nowMs, requested, deadline, failures,
                            owner);
            if (guide == null) throw failures.result(urls.size());
            return guide;
        }
        // Race up to 3 candidate XMLTV URLs concurrently so one blackholed/slow mirror never
        // blocks EPG for 10-30s when another mirror responds in <500ms.
        List<String> xmlCandidates = new ArrayList<>();
        boolean sawPerChannel = false;
        for (String u : urls) {
            if (isPerChannelEpgUrl(u)) {
                sawPerChannel = true;
                continue;
            }
            xmlCandidates.add(u);
        }
        if (xmlCandidates.isEmpty()) {
            if (sawPerChannel) {
                Guide onDemand = new Guide();
                onDemand.markPerChannelOnDemand();
                return onDemand;
            }
            throw new IOException("EPG 节目单地址无效");
        }
        int raceCount = Math.min(3, xmlCandidates.size());
        ExecutorService pool =
                Executors.newFixedThreadPool(
                        raceCount,
                        r -> {
                            Thread t = new Thread(r, "live-epg-race");
                            t.setDaemon(true);
                            return t;
                        });
        CompletionService<LoadedGuideBytes> ecs = new ExecutorCompletionService<>(pool);
        List<Future<LoadedGuideBytes>> futures = new ArrayList<>(raceCount);
        Failures failures = new Failures();
        Guide preview = null;
        Guide unmatched = null;
        Guide empty = null;
        try {
            for (int i = 0; i < raceCount; i++) {
                final String targetUrl = xmlCandidates.get(i);
                futures.add(ecs.submit(() -> readGuide(targetUrl, headers, nowMs, deadline)));
            }
            for (int completed = 0; completed < raceCount; completed++) {
                try {
                    Future<LoadedGuideBytes> done =
                            ecs.poll(
                                    Math.max(0L, deadline - System.nanoTime()),
                                    java.util.concurrent.TimeUnit.NANOSECONDS);
                    if (done == null) {
                        failures.record(new java.net.SocketTimeoutException("节目单请求超时"));
                        break;
                    }
                    futures.remove(
                            done); // Do not retain rejected mirrors' byte arrays until the last
                    // response.
                    LoadedGuideBytes loaded = done.get();
                    if (loaded != null && loaded.guide != null) {
                        if (loaded.guide.truncated()) {
                            preview = loaded.guide;
                            continue;
                        }
                        if (loaded.guide.isEmpty()) {
                            empty = loaded.guide;
                            continue;
                        }
                        // For a manual retry from a channel, the first fast mirror may have
                        // programmes for other feeds only. Wait for a matching complete guide.
                        if (!includesChannel(loaded.guide, requested, nowMs)) {
                            loaded.guide.unmatched = true;
                            if (unmatched == null) unmatched = loaded.guide;
                            continue;
                        }
                        commitGuide(urlSpec, headers, cacheDir, nowMs, loaded, owner);
                        return loaded.guide;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("EPG 加载已取消", interrupted);
                } catch (Exception err) {
                    Throwable cause = err.getCause() != null ? err.getCause() : err;
                    failures.record(
                            cause instanceof IOException
                                    ? (IOException) cause
                                    : new IOException("EPG 节目单加载失败", cause));
                }
            }
        } finally {
            for (Future<LoadedGuideBytes> f : futures) f.cancel(true);
            pool.shutdownNow();
        }
        if (xmlCandidates.size() > raceCount && System.nanoTime() < deadline) {
            Guide remaining =
                    refreshSequential(
                            urlSpec,
                            xmlCandidates.subList(raceCount, xmlCandidates.size()),
                            headers,
                            cacheDir,
                            nowMs,
                            requested,
                            deadline,
                            failures,
                            owner);
            if (remaining != null
                    && (unmatched == null || (!remaining.isEmpty() && !remaining.truncated())))
                return remaining;
        }
        if (sawPerChannel) {
            Guide onDemand = new Guide();
            onDemand.markPerChannelOnDemand();
            return onDemand;
        }
        if (unmatched != null) return unmatched;
        if (preview != null) return preview;
        if (empty != null) return empty;
        throw failures.result(xmlCandidates.size());
    }

    private static final class LoadedGuideBytes {
        final Guide guide;
        final byte[] raw;

        LoadedGuideBytes(Guide guide, byte[] raw) {
            this.guide = guide;
            this.raw = raw;
        }
    }

    private static Guide refreshSequential(
            String urlSpec,
            List<String> urls,
            Map<String, String> headers,
            File cacheDir,
            long nowMs,
            LiveCatalog.Channel requested,
            long deadline,
            Failures failures,
            Request owner)
            throws IOException {
        Guide unmatched = null;
        Guide preview = null;
        Guide empty = null;
        for (String candidate : urls) {
            if (isPerChannelEpgUrl(candidate)) {
                Guide onDemand = new Guide();
                onDemand.markPerChannelOnDemand();
                return onDemand;
            }
            if (System.nanoTime() >= deadline) break;
            try {
                LoadedGuideBytes loaded = readGuide(candidate, headers, nowMs, deadline);
                Guide guide = loaded.guide;
                if (guide.truncated()) {
                    preview = guide;
                    continue;
                }
                if (!guide.isEmpty()) {
                    if (!includesChannel(guide, requested, nowMs)) {
                        guide.unmatched = true;
                        if (unmatched == null) unmatched = guide;
                        continue;
                    }
                    commitGuide(urlSpec, headers, cacheDir, nowMs, loaded, owner);
                    return guide;
                }
                empty = guide;
            } catch (IOException err) {
                RequestScope.checkCurrent();
                failures.record(err);
            }
        }
        if (unmatched != null) return unmatched;
        if (preview != null) return preview;
        if (empty != null) return empty;
        return null;
    }

    // Include every mirror and request header: the same endpoint can serve different guides.
    // Length prefixes avoid ambiguous separators; header names are case-insensitive on the wire.
    private static String requestCacheKey(String urlSpec, Map<String, String> headers) {
        StringBuilder key = new StringBuilder("epg-request-v2|");
        for (String url : splitEpgUrls(urlSpec)) {
            if (url.isEmpty()) continue;
            String normalized;
            try {
                normalized = Cms.normalizeHttp(url);
            } catch (Exception invalid) {
                normalized = url;
            }
            key.append(normalized.length()).append(':').append(normalized);
        }
        Map<String, String> normalizedHeaders = new java.util.TreeMap<>(epgRequestHeaders(headers));
        key.append('|');
        for (Map.Entry<String, String> header : normalizedHeaders.entrySet()) {
            String name = header.getKey();
            String value = header.getValue();
            key.append(name.length()).append(':').append(name);
            key.append(value.length()).append(':').append(value);
        }
        return key.toString();
    }

    private static Map<String, String> epgRequestHeaders(Map<String, String> sourceHeaders) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", Cms.USER_AGENT);
        if (sourceHeaders != null) {
            for (Map.Entry<String, String> entry : sourceHeaders.entrySet()) {
                String name = entry.getKey();
                String key;
                if ("User-Agent".equalsIgnoreCase(name) || "UA".equalsIgnoreCase(name))
                    key = "User-Agent";
                else if ("Referer".equalsIgnoreCase(name) || "Referrer".equalsIgnoreCase(name))
                    key = "Referer";
                else continue;
                if (entry.getValue() == null || entry.getValue().isEmpty()) headers.remove(key);
                else headers.put(key, entry.getValue());
            }
        }
        return headers;
    }

    private static File cacheFile(String url, Map<String, String> headers, File cacheDir) {
        if (cacheDir == null || url == null || url.trim().isEmpty()) return null;
        String first = splitEpgUrls(url)[0].trim();
        if (!Cms.isHttp(first) || isPerChannelEpgUrl(first)) return null;
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-1")
                            .digest(requestCacheKey(url, headers).getBytes(StandardCharsets.UTF_8));
            StringBuilder name = new StringBuilder(43);
            for (byte value : digest) {
                name.append(Character.forDigit((value >>> 4) & 15, 16));
                name.append(Character.forDigit(value & 15, 16));
            }
            return new File(new File(cacheDir, "live-epg"), name + ".gz");
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        } catch (Exception invalid) {
            return null;
        }
    }

    private static synchronized void writeCache(File file, byte[] raw, long nowMs, Request owner) {
        if (file == null) return;
        File folder = file.getParentFile();
        if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) return;
        File temp = null;
        try {
            temp = File.createTempFile("epg-", ".tmp", folder);
            try (FileOutputStream stream = new FileOutputStream(temp)) {
                if (isGzip(raw)) stream.write(raw);
                else {
                    try (GZIPOutputStream gzip = new GZIPOutputStream(stream)) {
                        gzip.write(raw);
                        gzip.finish();
                    }
                }
            }
            if (temp.length() > MAX_COMPRESSED_BYTES) return;
            temp.setLastModified(nowMs);
            // Leave the last complete guide untouched if replacement fails.
            if (!owner.current() || !temp.renameTo(file)) return;
            trimCache(folder, file);
        } catch (IOException ignored) {
            // A cache write failure still leaves the freshly parsed guide available.
        } finally {
            if (temp != null && temp.exists()) temp.delete();
        }
    }

    private static void trimCache(File folder, File committed) {
        // Equal timestamps and wall-clock corrections must not evict the guide we just wrote.
        File[] others =
                folder.listFiles(
                        (dir, name) ->
                                !committed.getName().equals(name)
                                        && CACHE_NAME.matcher(name).matches());
        if (others == null || others.length < MAX_CACHE_FILES) return;
        java.util.Arrays.sort(
                others, (left, right) -> Long.compare(left.lastModified(), right.lastModified()));
        for (int i = 0; i <= others.length - MAX_CACHE_FILES; i++) others[i].delete();
    }

    // Mirror downloads may overlap. Serialize expansion and indexing of large documents
    // so concurrent .gz mirrors cannot each allocate a full XMLTV decode buffer at once.
    private static final java.util.concurrent.Semaphore GUIDE_DECODER =
            new java.util.concurrent.Semaphore(1);

    private static long guideDeadline() {
        return System.nanoTime() + (XMLTV_CONNECT_TIMEOUT_MS + XMLTV_READ_TIMEOUT_MS) * 1000000L;
    }

    private static LoadedGuideBytes readGuide(
            String url, Map<String, String> headers, long nowMs, long deadline) throws IOException {
        String normalized;
        try {
            normalized = Cms.normalizeHttp(url);
        } catch (Exception invalid) {
            throw new IOException("EPG 节目单地址无效", invalid);
        }
        Exchange tx = new Exchange(Exchange.Kind.XMLTV, deadline, 0, 0);
        byte[] raw = downloadBytes(normalized, headers, tx);
        tx.phase = Phase.DECODE_WAIT;
        boolean acquired = false;
        try {
            acquired =
                    GUIDE_DECODER.tryAcquire(
                            tx.budget(), java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!acquired) throw new java.net.SocketTimeoutException("节目单解析等待超时");
            Guide guide = parseXmltv(raw, nowMs, tx);
            tx.budget();
            tx.channels = guide.channelCount();
            tx.phase = Phase.COMPLETE;
            tx.finish(null);
            return new LoadedGuideBytes(guide, raw);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            java.io.InterruptedIOException failure = new java.io.InterruptedIOException("节目单加载已取消");
            failure.initCause(cancelled);
            tx.finish(failure);
            throw failure;
        } catch (IOException error) {
            tx.finish(error);
            if (error instanceof java.io.InterruptedIOException) throw error;
            throw new GuideFailure(Issue.FORMAT, error);
        } finally {
            if (acquired) GUIDE_DECODER.release();
        }
    }

    private static byte[] downloadBytes(
            String urlStr, Map<String, String> sourceHeaders, Exchange tx) throws IOException {
        Cms.ensureApi23RootTrust();
        URL next = new URL(urlStr);
        boolean forceDirect = false;
        boolean day = tx.kind == Exchange.Kind.DAY;
        Map<String, String> headers = epgRequestHeaders(sourceHeaders);
        for (int hop = 0; hop < 6; hop++) {
            int remaining = tx.budget();
            tx.phase = Phase.STATUS;
            tx.hop = hop;
            tx.status = 0;
            tx.bytes = 0;
            tx.expected = -1;
            tx.chunked = false;
            boolean fallback = !forceDirect && ProxyAddress.hasActiveHttpProxy(next);
            HttpURLConnection conn = Cms.openDualStackConnection(next, null, false, forceDirect);
            conn.setConnectTimeout(
                    Math.min(remaining, day ? DIYP_CONNECT_TIMEOUT_MS : XMLTV_CONNECT_TIMEOUT_MS));
            conn.setReadTimeout(
                    Math.min(remaining, day ? DIYP_READ_TIMEOUT_MS : XMLTV_READ_TIMEOUT_MS));
            conn.setInstanceFollowRedirects(false);
            for (Map.Entry<String, String> header : headers.entrySet()) {
                if (header.getValue() != null && !header.getValue().isEmpty())
                    conn.setRequestProperty(header.getKey(), header.getValue());
            }
            conn.setRequestProperty("Accept-Encoding", tx.retry == 0 ? "gzip" : "identity");
            if (tx.retry > 0) {
                conn.setUseCaches(false);
                conn.setRequestProperty("Connection", "close");
            }
            Future<?> timer = tx.watch(conn);
            try {
                RequestScope.attach(conn);
                int status = tx.status = conn.getResponseCode();
                if (status < 0) throw new java.io.EOFException("未收到节目单响应");
                tx.phase = Phase.HTTP;
                if (fallback
                        && ProxyAddress.shouldRetryDirectAfterStatus(status)
                        && tx.retry == 0) {
                    tx.finish(null);
                    forceDirect = true;
                    tx.retry++;
                    hop--;
                    continue;
                }
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null) throw new IOException("EPG 重定向缺少目标地址");
                    next = new URL(next, loc);
                    if (!Cms.isHttp(next.toString())) throw new IOException("EPG 重定向地址无效");
                    tx.phase = Phase.REDIRECT;
                    tx.finish(null);
                    continue;
                }
                if (status == 401 || status == 403) throw new GuideFailure(Issue.REFUSED, null);
                if (status < 200 || status >= 300)
                    throw new IOException("EPG 请求失败（HTTP " + status + "）");
                try (BufferedInputStream input =
                        new BufferedInputStream(LiveCatalog.responseInput(conn, tx))) {
                    input.mark(4);
                    int b0 = input.read();
                    int b1 = input.read();
                    input.reset();
                    boolean gzip = b0 == 31 && b1 == 139;
                    boolean compressed = gzip || (b0 == 'P' && b1 == 'K');
                    String coding = conn.getContentEncoding();
                    tx.httpGzip =
                            "gzip".equalsIgnoreCase(coding) || "x-gzip".equalsIgnoreCase(coding);
                    if ((tx.httpGzip && !gzip)
                            || (!tx.httpGzip
                                    && coding != null
                                    && !coding.trim().isEmpty()
                                    && !"identity".equalsIgnoreCase(coding))) {
                        tx.phase = Phase.HTTP_GZIP;
                        throw new GuideFailure(Issue.FORMAT, null);
                    }
                    return readBounded(
                            input,
                            day
                                    ? DAY_BYTES
                                    : compressed ? MAX_COMPRESSED_BYTES : MAX_XML_BYTES + 1);
                }
            } catch (IOException error) {
                tx.finish(error);
                RequestScope.checkCurrent();
                LiveCatalog.Failure failure = LiveCatalog.classify(error);
                if (tx.retry > 0
                        || error instanceof GuideFailure
                        || !(tx.retryable(failure)
                                || (fallback && failure == LiveCatalog.Failure.CONNECT)))
                    throw error;
                if (fallback) forceDirect = true;
                tx.retry++;
                hop--;
            } finally {
                timer.cancel(false);
                RequestScope.detach(conn);
                conn.disconnect();
            }
        }
        throw new IOException("EPG 重定向次数过多");
    }

    private static final int DAY_BYTES = 2 * 1024 * 1024;

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (out.size() < limit) {
            int count = input.read(buffer, 0, Math.min(buffer.length, limit - out.size()));
            if (count < 0) return out.toByteArray();
            out.write(buffer, 0, count);
        }
        if (limit != MAX_XML_BYTES + 1 && input.read() != -1) {
            throw new IOException("EPG 压缩文件超过大小限制");
        }
        return out.toByteArray();
    }

    private static boolean isGzip(byte[] bytes) {
        return bytes != null
                && bytes.length >= 2
                && (bytes[0] & 255) == 31
                && (bytes[1] & 255) == 139;
    }

    private static boolean isZip(byte[] bytes) {
        return bytes != null
                && bytes.length >= 4
                && (bytes[0] & 255) == 'P'
                && (bytes[1] & 255) == 'K'
                && (bytes[2] & 255) == 3
                && (bytes[3] & 255) == 4;
    }

    /** Parses plain XMLTV, GZIP-compressed {@code .xml.gz} (including double-gzipped), {@code .zip}, or JSON bytes into a {@link Guide}. */
    public static Guide parseXmltv(byte[] rawBytes, long nowMs) throws IOException {
        return parseXmltv(rawBytes, nowMs, null);
    }

    private static Guide parseXmltv(byte[] rawBytes, long nowMs, Exchange tx) throws IOException {
        if (tx != null) tx.phase = Phase.FORMAT;
        if (rawBytes == null || rawBytes.length == 0) throw new IOException("EPG 响应为空");
        byte[] payload = rawBytes;
        for (int layer = 0; layer < 2 && isGzip(payload); layer++) {
            if (tx != null) {
                tx.phase = layer == 0 && tx.httpGzip ? Phase.HTTP_GZIP : Phase.FILE_GZIP;
                tx.layers++;
            }
            try (InputStream input = new GZIPInputStream(new ByteArrayInputStream(payload))) {
                payload = readBounded(input, MAX_XML_BYTES + 1);
            }
        }
        if (isZip(payload)) {
            if (tx != null) tx.phase = Phase.ARCHIVE;
            byte[] extracted = null;
            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(payload))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (tx != null) tx.budget();
                    if (entry.isDirectory()) continue;
                    String entryName =
                            entry.getName() == null ? "" : entry.getName().toLowerCase(Locale.ROOT);
                    byte[] data = readBounded(zis, MAX_XML_BYTES + 1);
                    if (data.length > MAX_XML_BYTES) {
                        extracted = data;
                        break;
                    }
                    if (entryName.endsWith(".xml")
                            || entryName.endsWith(".json")
                            || extracted == null) {
                        extracted = data;
                        if (entryName.endsWith(".xml")) break;
                    }
                }
            }
            if (extracted != null) payload = extracted;
        }
        boolean truncated = payload.length > MAX_XML_BYTES;
        int usableLen = Math.min(payload.length, MAX_XML_BYTES);
        if (tx != null) {
            tx.phase = Phase.CHARSET;
            tx.decoded = payload.length;
        }
        String text = decodeXmlBytes(payload, usableLen);
        if (tx != null) tx.phase = Phase.FORMAT;
        String trimmed = text.trim();
        Guide guide;
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            guide = parseMultiChannelJson(trimmed, nowMs);
            if (!truncated && guide.isEmpty()) throw new IOException("EPG JSON 缺少有效节目");
            for (List<Program> entries : guide.byChannelId.values()) guide.kept += entries.size();
            guide.rows = guide.kept;
        } else {
            // The size-limited preview has its own visible warning and is never persisted.
            if (!truncated) validateXmltvDocument(text);
            guide = parseXmltvString(text, nowMs);
        }
        guide.truncated = truncated || guide.truncated;
        guide.reportParse();
        if (truncated) {
            LOGGER.warning("XMLTV programme guide exceeded 20 MiB and was truncated");
        }
        return guide;
    }

    // Validate the complete document before the fast programme scanner can accept a prefix.
    private static void validateXmltvDocument(String text) throws IOException {
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.newSAXParser()
                    .parse(
                            new InputSource(new StringReader(text)),
                            new DefaultHandler() {
                                private int depth;

                                @Override
                                public InputSource resolveEntity(String publicId, String systemId) {
                                    return new InputSource(new StringReader(""));
                                }

                                @Override
                                public void startElement(
                                        String uri, String local, String tag, Attributes attrs)
                                        throws SAXException {
                                    if (++depth > 64 || (depth == 1 && !"tv".equals(tag)))
                                        throw new SAXException("Invalid XMLTV document");
                                }

                                @Override
                                public void endElement(String uri, String local, String tag) {
                                    depth--;
                                }
                            });
        } catch (Exception invalid) {
            throw new IOException("EPG 节目单格式错误或不完整", invalid);
        }
    }

    private static String decodeXmlBytes(byte[] bytes, int length) {
        if (bytes == null || length <= 0) return "";
        if (length >= 2) {
            int b0 = bytes[0] & 0xff;
            int b1 = bytes[1] & 0xff;
            if (b0 == 0xff && b1 == 0xfe) {
                return new String(bytes, 2, length - 2, StandardCharsets.UTF_16LE);
            }
            if (b0 == 0xfe && b1 == 0xff) {
                return new String(bytes, 2, length - 2, StandardCharsets.UTF_16BE);
            }
        }
        int offset = 0;
        if (length >= 3
                && (bytes[0] & 0xff) == 0xef
                && (bytes[1] & 0xff) == 0xbb
                && (bytes[2] & 0xff) == 0xbf) {
            offset = 3;
        }
        int headLen = Math.min(length - offset, 256);
        String prolog = new String(bytes, offset, headLen, StandardCharsets.ISO_8859_1);
        Matcher em = XML_ENCODING_PATTERN.matcher(prolog);
        if (em.find()) {
            String declared = em.group(1).trim();
            if (!"utf-8".equalsIgnoreCase(declared) && !"utf8".equalsIgnoreCase(declared)) {
                try {
                    if (Charset.isSupported(declared)) {
                        return new String(
                                bytes, offset, length - offset, Charset.forName(declared));
                    }
                } catch (Exception ignored) {
                }
            }
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes, offset, length - offset))
                    .toString();
        } catch (Exception notUtf8) {
            for (String fallback : new String[] {"GB18030", "GBK"}) {
                try {
                    if (Charset.isSupported(fallback)) {
                        return new String(
                                bytes, offset, length - offset, Charset.forName(fallback));
                    }
                } catch (Exception ignored) {
                }
            }
            return new String(bytes, offset, length - offset, StandardCharsets.UTF_8);
        }
    }

    public static Guide parseXmltvString(String xml, long nowMs) {
        Guide guide = new Guide();
        if (xml == null || xml.isEmpty()) return guide;
        long minStart = nowMs - PAST_WINDOW_MS;
        long maxStart = nowMs + FUTURE_WINDOW_MS;

        // 1. Parse <channel id="..."> ... <display-name>...</display-name> </channel>
        int pos = 0;
        int len = xml.length();
        while (pos < len) {
            int chStart = indexOfTag(xml, "<channel", pos);
            if (chStart < 0) break;
            int chTagEnd = xml.indexOf('>', chStart);
            if (chTagEnd < 0) break;
            boolean selfClosing = chTagEnd > chStart && xml.charAt(chTagEnd - 1) == '/';
            int chHeaderEnd = selfClosing ? chTagEnd - 1 : chTagEnd;
            String id = extractAttrFast(xml, chStart, chHeaderEnd, "id");
            if (selfClosing) {
                if (!id.isEmpty()) guide.addAlias(id, id);
                pos = chTagEnd + 1;
                continue;
            }
            int chClose = indexOfCloseTag(xml, "</channel>", chTagEnd);
            if (chClose < 0) break;
            if (!id.isEmpty()) {
                guide.addAlias(id, id);
                String inner = xml.substring(chTagEnd + 1, chClose);
                int dnPos = 0;
                while (dnPos < inner.length()) {
                    int dnStart = indexOfTag(inner, "<display-name", dnPos);
                    if (dnStart < 0) break;
                    int dnOpenEnd = inner.indexOf('>', dnStart);
                    if (dnOpenEnd < 0) break;
                    if (dnOpenEnd > dnStart && inner.charAt(dnOpenEnd - 1) == '/') {
                        dnPos = dnOpenEnd + 1;
                        continue;
                    }
                    int dnClose = indexOfCloseTag(inner, "</display-name>", dnOpenEnd);
                    if (dnClose < 0) break;
                    String display = unescapeXml(inner.substring(dnOpenEnd + 1, dnClose)).trim();
                    if (!display.isEmpty()) guide.addDisplayName(id, display);
                    dnPos = dnClose + 15;
                }
            }
            pos = chClose + 10;
        }

        // 2. Parse <programme start="..." stop="..." channel="..."> <title>...</title> ...
        pos = 0;
        int kept = 0;
        while (pos < len) {
            int pStart = indexOfTag(xml, "<programme", pos);
            if (pStart < 0) break;
            guide.rows++;
            int pTagEnd = xml.indexOf('>', pStart);
            if (pTagEnd < 0) break;
            if (pTagEnd > pStart && xml.charAt(pTagEnd - 1) == '/') {
                pos = pTagEnd + 1;
                continue;
            }
            int pClose = indexOfCloseTag(xml, "</programme>", pTagEnd);
            if (pClose < 0) break;
            long startMs = parseXmltvTime(extractAttrFast(xml, pStart, pTagEnd, "start"));
            if (startMs > 0 && (startMs < minStart || startMs > maxStart)) guide.outside++;
            if (startMs > 0 && startMs >= minStart && startMs <= maxStart) {
                String channelId = extractAttrFast(xml, pStart, pTagEnd, "channel");
                if (!channelId.isEmpty()) {
                    String stop = extractAttrFast(xml, pStart, pTagEnd, "stop");
                    long stopMs = parseXmltvTime(stop);
                    if (!stop.isEmpty() && stopMs <= startMs) {
                        pos = pClose + 12;
                        continue;
                    }
                    String inner = xml.substring(pTagEnd + 1, pClose);
                    String title = extractFirstElementText(inner, "title");
                    if (!title.isEmpty()) {
                        if (kept >= MAX_PROGRAMS) {
                            guide.truncated = true;
                            break;
                        }
                        String desc = extractFirstElementText(inner, "desc");
                        guide.addProgram(channelId, new Program(title, desc, startMs, stopMs));
                        kept++;
                    }
                }
            }
            pos = pClose + 12;
        }
        guide.kept = kept;
        guide.finalizeSort(nowMs);
        return guide;
    }

    /** Parses a DIYP / TVBox JSON EPG payload for a single channel and date. */
    public static List<Program> parseDiypJson(
            String jsonText, String fallbackDateYmd, TimeZone tz) {
        return parseDiypJsonResult(jsonText, fallbackDateYmd, tz).programs;
    }

    static ChannelProgramsResult parseDiypJsonResult(
            String jsonText, String fallbackDateYmd, TimeZone tz) {
        if (jsonText == null || jsonText.trim().isEmpty())
            return ChannelProgramsResult.failure("节目单响应为空");
        TimeZone zone = tz != null ? tz : TimeZone.getDefault();
        try {
            String trimmed = jsonText.trim();
            if (!(trimmed.startsWith("[") && trimmed.endsWith("]"))
                    && !(trimmed.startsWith("{") && trimmed.endsWith("}")))
                return ChannelProgramsResult.failure("节目单响应不完整");
            JSONTokener tokener = new JSONTokener(trimmed);
            Object value = tokener.nextValue();
            if (tokener.nextClean() != 0) return ChannelProgramsResult.failure("节目单格式错误");
            JSONArray arr = null;
            String dateYmd = fallbackDateYmd == null ? "" : fallbackDateYmd.trim();
            if (value instanceof JSONArray) {
                arr = (JSONArray) value;
            } else if (value instanceof JSONObject) {
                JSONObject root = (JSONObject) value;
                if ((root.has("success") && !root.optBoolean("success", true))
                        || root.optInt("code", 0) >= 400
                        || root.optInt("code", 0) < 0
                        || (root.has("error")
                                && !root.isNull("error")
                                && !root.optString("error", "").isEmpty()
                                && !"false".equalsIgnoreCase(root.optString("error"))
                                && !"0".equals(root.optString("error"))))
                    return ChannelProgramsResult.failure("节目单服务返回错误");
                String jsonDate = root.optString("date", root.optString("day", "")).trim();
                if (!jsonDate.isEmpty()) dateYmd = jsonDate;
                for (String key : new String[] {"epg_data", "data", "list", "programs", "epg"}) {
                    JSONArray cand = root.optJSONArray(key);
                    if (cand != null) {
                        arr = cand;
                        break;
                    }
                }
                if (arr == null) {
                    JSONObject nested = root.optJSONObject("data");
                    if (nested != null) {
                        String nestedDate = nested.optString("date", "").trim();
                        if (!nestedDate.isEmpty()) dateYmd = nestedDate;
                        for (String key : new String[] {"epg_data", "list", "programs", "epg"}) {
                            JSONArray cand = nested.optJSONArray(key);
                            if (cand != null) {
                                arr = cand;
                                break;
                            }
                        }
                    }
                }
            }
            if (arr == null) return ChannelProgramsResult.failure("无法识别节目单格式");
            List<Program> programs = parseJsonProgramArray(arr, dateYmd, zone);
            if (arr.length() > 0 && programs.isEmpty())
                return ChannelProgramsResult.failure("节目单条目无效");
            return ChannelProgramsResult.success(programs);
        } catch (Exception ignored) {
            return ChannelProgramsResult.failure("节目单格式错误");
        }
    }

    private static Guide parseMultiChannelJson(String jsonText, long nowMs) {
        Guide guide = new Guide();
        TimeZone zone = TimeZone.getDefault();
        SimpleDateFormat ymdFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        ymdFmt.setTimeZone(zone);
        String todayYmd = ymdFmt.format(new Date(nowMs > 0 ? nowMs : System.currentTimeMillis()));
        try {
            JSONTokener tokener = new JSONTokener(jsonText);
            Object value = tokener.nextValue();
            if (!(value instanceof JSONObject) || tokener.nextClean() != 0) return guide;
            JSONObject root = (JSONObject) value;
            String singleCh = root.optString("channel_name", root.optString("channel", "")).trim();
            List<Program> singleProgs = parseDiypJson(jsonText, todayYmd, zone);
            if (!singleProgs.isEmpty() && !singleCh.isEmpty()) {
                guide.mergeChannelPrograms(
                        singleCh, Collections.singletonList(singleCh), singleProgs);
                return guide;
            }
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String chKey = keys.next();
                Object val = root.opt(chKey);
                if (val instanceof JSONArray) {
                    List<Program> progs = parseJsonProgramArray((JSONArray) val, todayYmd, zone);
                    if (!progs.isEmpty()) {
                        guide.mergeChannelPrograms(chKey, Collections.singletonList(chKey), progs);
                    }
                } else if (val instanceof JSONObject) {
                    List<Program> progs = parseDiypJson(val.toString(), todayYmd, zone);
                    if (!progs.isEmpty()) {
                        guide.mergeChannelPrograms(chKey, Collections.singletonList(chKey), progs);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return guide;
    }

    private static List<Program> parseJsonProgramArray(
            JSONArray arr, String dateYmd, TimeZone zone) {
        List<Program> out = new ArrayList<>(arr.length());
        long baseDayMs = parseYmdMidnight(dateYmd, zone);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String title =
                    item.optString(
                                    "title",
                                    item.optString(
                                            "name",
                                            item.optString("program", item.optString("t", ""))))
                            .trim();
            if (title.isEmpty()) continue;
            String desc = item.optString("desc", item.optString("description", "")).trim();
            long startMs =
                    parseJsonTime(
                            item,
                            new String[] {"start", "start_time", "starttime", "startTime", "s"},
                            baseDayMs,
                            zone);
            long stopMs =
                    parseJsonTime(
                            item,
                            new String[] {"end", "stop", "end_time", "endtime", "endTime", "e"},
                            baseDayMs,
                            zone);
            if (startMs <= 0L) continue;
            if (stopMs > 0L && stopMs < startMs && (startMs - stopMs) <= 24L * 3600L * 1000L) {
                stopMs += 24L * 3600L * 1000L;
            }
            out.add(new Program(title, desc, startMs, stopMs));
        }
        Collections.sort(out, (a, b) -> Long.compare(a.startMs, b.startMs));
        for (int i = 0; i < out.size() - 1; i++) {
            Program cur = out.get(i);
            Program next = out.get(i + 1);
            if (cur.stopMs <= 0L
                    && next.startMs > cur.startMs
                    && next.startMs - cur.startMs <= 24L * 3600L * 1000L) {
                out.set(i, new Program(cur.title, cur.desc, cur.startMs, next.startMs));
            }
        }
        return out;
    }

    private static long parseYmdMidnight(String dateYmd, TimeZone zone) {
        Calendar cal = Calendar.getInstance(zone, Locale.ROOT);
        if (dateYmd != null) {
            Matcher m =
                    Pattern.compile("(\\d{4})[-/.]?(\\d{2})[-/.]?(\\d{2})").matcher(dateYmd.trim());
            if (m.find()) {
                cal.clear();
                cal.set(
                        Integer.parseInt(m.group(1)),
                        Integer.parseInt(m.group(2)) - 1,
                        Integer.parseInt(m.group(3)),
                        0,
                        0,
                        0);
                return cal.getTimeInMillis();
            }
        }
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static long parseJsonTime(
            JSONObject item, String[] keys, long baseDayMs, TimeZone zone) {
        for (String key : keys) {
            if (!item.has(key) || item.isNull(key)) continue;
            Object raw = item.opt(key);
            if (raw instanceof Number) {
                long n = ((Number) raw).longValue();
                if (n > 1_000_000_000_000L) return n;
                if (n > 1_000_000_000L) return n * 1000L;
            }
            String s = String.valueOf(raw).trim();
            if (s.isEmpty()) continue;
            if (s.length() == 10 && isAllAsciiDigits(s)) return Long.parseLong(s) * 1000L;
            if (s.length() == 13 && isAllAsciiDigits(s)) return Long.parseLong(s);
            Matcher hm = HHMM_PATTERN.matcher(s);
            if (hm.matches()) {
                int h = Integer.parseInt(hm.group(1));
                int m = Integer.parseInt(hm.group(2));
                int sec = hm.group(3) != null ? Integer.parseInt(hm.group(3)) : 0;
                Calendar cal = Calendar.getInstance(zone, Locale.ROOT);
                cal.setTimeInMillis(baseDayMs);
                cal.add(Calendar.HOUR_OF_DAY, h);
                cal.add(Calendar.MINUTE, m);
                cal.add(Calendar.SECOND, sec);
                return cal.getTimeInMillis();
            }
            long parsed = parseXmltvTime(s);
            if (parsed > 0L) return parsed;
        }
        return 0L;
    }

    private static boolean isAllAsciiDigits(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    static String expandPerChannelUrl(String templateUrl, String channelQuery, String dateYmd) {
        if (templateUrl == null || templateUrl.trim().isEmpty()) return "";
        String encodedName;
        try {
            encodedName =
                    URLEncoder.encode(channelQuery == null ? "" : channelQuery.trim(), "UTF-8");
        } catch (Exception ignored) {
            encodedName = channelQuery == null ? "" : channelQuery.trim();
        }
        String ymd = dateYmd == null ? "" : dateYmd.trim();
        String compactYmd = ymd.replace("-", "");
        String out =
                templateUrl
                        .trim()
                        .replace("{name}", encodedName)
                        .replace("{NAME}", encodedName)
                        .replace("%7Bname%7D", encodedName)
                        .replace("%7bname%7d", encodedName)
                        .replace("{channel}", encodedName)
                        .replace("{tvg-name}", encodedName)
                        .replace("{tvg_name}", encodedName)
                        .replace("{date:yyyyMMdd}", compactYmd)
                        .replace("{date}", ymd)
                        .replace("{DATE}", ymd)
                        .replace("%7Bdate%7D", ymd)
                        .replace("%7bdate%7d", ymd)
                        .replace("{day}", ymd);
        if (!out.contains("ch=")
                && !templateUrl.contains("{")
                && !templateUrl.toLowerCase(Locale.ROOT).contains("%7b")) {
            out =
                    out
                            + (out.contains("?") ? "&" : "?")
                            + "ch="
                            + encodedName
                            + (ymd.isEmpty() ? "" : "&date=" + ymd);
        }
        return out;
    }

    static List<Program> fetchChannelPrograms(
            String templateUrl,
            String tvgId,
            String tvgName,
            String channelName,
            long dayMidnightMs,
            Map<String, String> headers) {
        return fetchChannelProgramsResult(
                        templateUrl, tvgId, tvgName, channelName, dayMidnightMs, headers)
                .programs;
    }

    static ChannelProgramsResult fetchChannelProgramsResult(
            String templateUrl,
            String tvgId,
            String tvgName,
            String channelName,
            long dayMidnightMs,
            Map<String, String> headers) {
        return fetchChannelProgramsResult(
                templateUrl, tvgId, tvgName, channelName, dayMidnightMs, headers, false);
    }

    static ChannelProgramsResult fetchChannelProgramsResult(
            String templateUrl,
            String tvgId,
            String tvgName,
            String channelName,
            long dayMidnightMs,
            Map<String, String> headers,
            boolean refresh) {
        if (templateUrl == null || templateUrl.trim().isEmpty())
            return ChannelProgramsResult.failure("节目单地址无效");
        TimeZone zone = TimeZone.getDefault();
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        fmt.setTimeZone(zone);
        String dateYmd =
                fmt.format(
                        new Date(dayMidnightMs > 0 ? dayMidnightMs : System.currentTimeMillis()));
        String canonical =
                LiveQualityPolicy.canonicalChannelName(
                        tvgName != null && !tvgName.trim().isEmpty() ? tvgName : channelName);
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (tvgName != null && !tvgName.trim().isEmpty()) {
            candidates.add(LiveQualityPolicy.canonicalChannelName(tvgName));
            candidates.add(tvgName.trim());
        }
        if (canonical != null && !canonical.isEmpty()) {
            candidates.add(canonical);
            if (canonical.startsWith("CCTV-")) {
                candidates.add(canonical.replace("CCTV-", "CCTV"));
            }
            if ((canonical.endsWith("卫视4K") || canonical.endsWith("卫视8K"))
                    && !canonical.startsWith("CCTV")) {
                candidates.add(canonical.substring(0, canonical.length() - 2));
            }
        }
        if (channelName != null && !channelName.trim().isEmpty()) {
            candidates.add(channelName.trim());
        }
        if (tvgId != null && !tvgId.trim().isEmpty() && !isAllAsciiDigits(tvgId.trim())) {
            candidates.add(tvgId.trim());
        }

        StringBuilder identity = new StringBuilder(requestCacheKey(templateUrl, headers));
        // XMLTV matching also uses tvgId even when a numeric ID is not sent as a query.
        for (String part : new String[] {dateYmd, tvgId == null ? "" : tvgId.trim()})
            identity.append('|').append(part.length()).append(':').append(part);
        for (String candidate : candidates)
            identity.append('|').append(candidate.length()).append(':').append(candidate);
        String cacheKey = identity.toString();
        long now = System.currentTimeMillis();
        synchronized (CHANNEL_CACHE) {
            CachedChannelPrograms hit = refresh ? null : CHANNEL_CACHE.get(cacheKey);
            if (hit != null) {
                long ttl = hit.programs.isEmpty() ? CHANNEL_NEGATIVE_TTL_MS : CHANNEL_CACHE_TTL_MS;
                if (now - hit.fetchedAt < ttl) return ChannelProgramsResult.success(hit.programs);
            }
        }

        List<Program> found = Collections.emptyList();
        boolean requestFailed = false;
        boolean recognized = false;
        Set<String> attempted = new HashSet<>();
        long deadline =
                System.nanoTime() + (DIYP_CONNECT_TIMEOUT_MS + DIYP_READ_TIMEOUT_MS) * 1000000L;
        for (String queryName : candidates) {
            if (queryName == null || queryName.trim().isEmpty()) continue;
            if (attempted.size() >= 3 || System.nanoTime() >= deadline) break;
            Exchange tx = new Exchange(Exchange.Kind.DAY, deadline, 0, 0);
            try {
                // A date-only template can expand several aliases into the same request.
                String reqUrl =
                        Cms.normalizeHttp(expandPerChannelUrl(templateUrl, queryName, dateYmd));
                if (!attempted.add(reqUrl)) continue;
                byte[] payload = downloadBytes(reqUrl, headers, tx);
                for (int layer = 0; layer < 2 && isGzip(payload); layer++) {
                    tx.phase = layer == 0 && tx.httpGzip ? Phase.HTTP_GZIP : Phase.FILE_GZIP;
                    tx.layers++;
                    try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(payload))) {
                        payload = readBounded(in, DAY_BYTES);
                    }
                }
                tx.phase = Phase.FORMAT;
                tx.decoded = payload.length;
                String body = decodeXmlBytes(payload, payload.length).trim();
                List<Program> parsed;
                if (body.startsWith("{") || body.startsWith("[")) {
                    ChannelProgramsResult result = parseDiypJsonResult(body, dateYmd, zone);
                    if (!result.success) throw new IOException(result.error);
                    parsed = result.programs;
                } else if (body.matches("(?is).*<tv(?:\\s[^>]*)?>.*</tv>\\s*")) {
                    validateXmltvDocument(body);
                    Guide xmlGuide = parseXmltvString(body, now);
                    parsed = xmlGuide.programsFor(tvgId, tvgName, queryName, now);
                } else {
                    throw new IOException("无法识别节目单格式");
                }
                tx.budget();
                tx.phase = Phase.COMPLETE;
                tx.channels = parsed.isEmpty() ? 0 : 1;
                tx.finish(null);
                Diagnostics.guide(
                        parsed.isEmpty() ? GuideState.DAY_EMPTY : GuideState.DAY_MATCH,
                        1,
                        parsed.size(),
                        parsed.size(),
                        tx.channels,
                        1,
                        tx.channels,
                        0);
                recognized = true;
                if (!parsed.isEmpty()) {
                    found = parsed;
                    break;
                }
            } catch (GuideFailure error) {
                return ChannelProgramsResult.failure(error.issue.label);
            } catch (Exception error) {
                requestFailed = true;
                if (tx.phase == Phase.FORMAT
                        || tx.phase == Phase.HTTP_GZIP
                        || tx.phase == Phase.FILE_GZIP) tx.finish(error);
                if (error instanceof java.io.InterruptedIOException
                        || error instanceof java.net.ConnectException
                        || System.nanoTime() >= deadline) break;
            }
        }
        // Transport/parser failures say nothing about whether this channel has a schedule.
        // Keep the short negative cache only for successful empty responses so reconnecting
        // can retry immediately after the network or provider recovers.
        boolean success = !found.isEmpty() || (recognized && !requestFailed);
        if (success) {
            synchronized (CHANNEL_CACHE) {
                CachedChannelPrograms previous = CHANNEL_CACHE.get(cacheKey);
                if (previous == null
                        || (previous.fetchedAt <= now
                                && (!found.isEmpty() || previous.programs.isEmpty())))
                    CHANNEL_CACHE.put(cacheKey, new CachedChannelPrograms(found, now));
            }
        }
        return success
                ? ChannelProgramsResult.success(found)
                : ChannelProgramsResult.failure("节目单加载失败，可重试");
    }

    /** Enriches a parsed catalog's channels with current EPG program names in place. */
    public static int applyGuideToCatalog(LiveCatalog.Catalog catalog, Guide guide, long nowMs) {
        if (catalog == null || guide == null || guide.isEmpty()) return 0;
        int matched = 0;
        for (LiveCatalog.Group g : catalog.groups) {
            for (LiveCatalog.Channel ch : g.channels) {
                String existingEpg = ch.options.get("epg");
                if (existingEpg != null && !existingEpg.trim().isEmpty()) continue;
                String tvgName = ch.options.get("tvg-name");
                Program cur = guide.currentProgram(ch.id, tvgName, ch.name, nowMs);
                if (cur != null && !cur.title.isEmpty()) {
                    ch.options.put("epg", cur.title + " (" + cur.timeRangeLabel() + ")");
                    matched++;
                }
            }
        }
        return matched;
    }

    public static long parseXmltvTime(String raw) {
        if (raw == null) return 0L;
        int len = raw.length();
        int i = 0;
        while (i < len && raw.charAt(i) <= ' ') i++;
        if (len - i < 12) return 0L;
        while (len > i && raw.charAt(len - 1) <= ' ') len--;
        // Parse the entire timestamp. A malformed explicit offset is never local time.
        int year = readAsciiDigits(raw, i, 4);
        if (year < 1900) return 0L;
        i += 4;
        if (i < len && (raw.charAt(i) == '-' || raw.charAt(i) == '/')) i++;
        int month = readAsciiDigits(raw, i, 2);
        if (month < 1 || month > 12) return 0L;
        i += 2;
        if (i < len && (raw.charAt(i) == '-' || raw.charAt(i) == '/')) i++;
        int day = readAsciiDigits(raw, i, 2);
        boolean leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
        int lastDay =
                month == 2
                        ? (leap ? 29 : 28)
                        : month == 4 || month == 6 || month == 9 || month == 11 ? 30 : 31;
        if (day < 1 || day > lastDay) return 0L;
        i += 2;
        if (i < len && (raw.charAt(i) == 'T' || raw.charAt(i) == 't' || raw.charAt(i) == ' ')) i++;
        int hour = readAsciiDigits(raw, i, 2);
        if (hour < 0 || hour > 24) return 0L;
        i += 2;
        if (i < len && raw.charAt(i) == ':') i++;
        int min = readAsciiDigits(raw, i, 2);
        if (min < 0 || min > 59) return 0L;
        i += 2;
        int sec = 0;
        boolean colon = i < len && raw.charAt(i) == ':';
        if (colon) i++;
        if (i + 2 <= len && isAsciiDigit(raw.charAt(i)) && isAsciiDigit(raw.charAt(i + 1))) {
            sec = (raw.charAt(i) - '0') * 10 + (raw.charAt(i + 1) - '0');
            if (sec > 59) return 0L;
            i += 2;
        } else if (colon) return 0L;
        if (hour == 24 && (min != 0 || sec != 0)) return 0L;
        while (i < len && raw.charAt(i) <= ' ') i++;
        long utcLikeMs =
                daysFromCivil(year, month, day) * 86_400_000L
                        + ((hour * 3600L) + (min * 60L) + sec) * 1000L;
        if (i >= len) {
            TimeZone tz = TimeZone.getDefault();
            return utcLikeMs - tz.getOffset(utcLikeMs - tz.getRawOffset());
        }
        char tc = raw.charAt(i);
        if (tc == '+' || tc == '-') {
            int sign = tc == '+' ? 1 : -1;
            i++;
            int tzH = readAsciiDigits(raw, i, 2);
            if (tzH < 0 || tzH > 23) return 0L;
            i += 2;
            if (i < len && raw.charAt(i) == ':') i++;
            int tzM = readAsciiDigits(raw, i, 2);
            if (tzM < 0 || tzM > 59 || i + 2 != len) return 0L;
            long offsetMs = sign * (tzH * 60L + tzM) * 60_000L;
            return utcLikeMs - offsetMs;
        }
        if ((i + 1 == len && (tc == 'Z' || tc == 'z'))
                || (i + 3 == len
                        && (raw.regionMatches(true, i, "UTC", 0, 3)
                                || raw.regionMatches(true, i, "GMT", 0, 3)))) return utcLikeMs;
        return 0L;
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static int readAsciiDigits(String s, int offset, int count) {
        if (offset < 0 || offset + count > s.length()) return -1;
        int value = 0;
        for (int k = 0; k < count; k++) {
            char c = s.charAt(offset + k);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + (c - '0');
        }
        return value;
    }

    private static long daysFromCivil(int y, int m, int d) {
        int yr = m <= 2 ? y - 1 : y;
        int era = (yr >= 0 ? yr : yr - 399) / 400;
        int yoe = yr - era * 400;
        int doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097L + doe - 719468L;
    }

    /**
     * Checks whether a live channel (or any of its merged per-line streams) declares IPTV
     * catchup/replay support.
     */
    public static boolean supportsCatchup(LiveCatalog.Channel channel) {
        if (channel == null) return false;
        if (hasCatchupOptions(channel.options)) return true;
        if (channel.streams != null) {
            for (LiveCatalog.Stream s : channel.streams) {
                if (s != null
                        && (hasCatchupOptions(s.channelOptions) || hasCatchupOptions(s.options))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasCatchupOptions(Map<String, String> opts) {
        if (opts == null || opts.isEmpty()) return false;
        String mode = optionIgnoreCase(opts, "catchup");
        String source = optionIgnoreCase(opts, "catchup-source");
        return !mode.isEmpty() || !source.isEmpty();
    }

    public static int catchupDays(LiveCatalog.Channel channel) {
        if (channel == null) return 7;
        boolean anyOwn = hasAnyStreamProvenance(channel);
        int best = 0;
        if (channel.streams != null && !channel.streams.isEmpty()) {
            for (LiveCatalog.Stream s : channel.streams) {
                if (s == null) continue;
                int sd = streamCatchupDaysIfCapable(channel, s, anyOwn);
                if (sd > best) best = sd;
            }
        }
        if (best > 0) return best;
        int fallback = parseCatchupDays(optionIgnoreCase(channel.options, "catchup-days"));
        return fallback > 0 ? fallback : 7;
    }

    private static boolean hasAnyStreamProvenance(LiveCatalog.Channel channel) {
        if (channel == null || channel.streams == null) return false;
        for (LiveCatalog.Stream s : channel.streams) {
            if (s != null
                    && (s.hasOwnChannelMeta
                            || !s.channelOptions.isEmpty()
                            || (s.rawChannelName != null && !s.rawChannelName.isEmpty()))) {
                return true;
            }
        }
        return false;
    }

    private static int streamCatchupDaysIfCapable(
            LiveCatalog.Channel channel,
            LiveCatalog.Stream stream,
            boolean anyStreamHasOwnProvenance) {
        if (stream == null) return 0;
        String mode = optionIgnoreCase(stream.channelOptions, "catchup");
        String src = optionIgnoreCase(stream.channelOptions, "catchup-source");
        int days = parseCatchupDays(optionIgnoreCase(stream.channelOptions, "catchup-days"));
        if (mode.isEmpty() && src.isEmpty()) {
            mode = optionIgnoreCase(stream.options, "catchup");
            src = optionIgnoreCase(stream.options, "catchup-source");
            if (days <= 0)
                days = parseCatchupDays(optionIgnoreCase(stream.options, "catchup-days"));
        } else if (days <= 0) {
            days = parseCatchupDays(optionIgnoreCase(stream.options, "catchup-days"));
        }
        if (mode.isEmpty() && src.isEmpty() && !anyStreamHasOwnProvenance && channel != null) {
            mode = optionIgnoreCase(channel.options, "catchup");
            src = optionIgnoreCase(channel.options, "catchup-source");
            if (days <= 0)
                days = parseCatchupDays(optionIgnoreCase(channel.options, "catchup-days"));
        }
        if (mode.isEmpty() && src.isEmpty()) return 0;
        return days > 0 ? days : 7;
    }

    private static int parseCatchupDays(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0;
        try {
            int n = Integer.parseInt(raw.trim());
            return Math.max(1, Math.min(14, n));
        } catch (Exception ignored) {
            return 0;
        }
    }

    public static final class CatchupCandidate {
        public final LiveCatalog.Stream stream;
        public final String url;
        public final Map<String, String> headers;

        public CatchupCandidate(
                LiveCatalog.Stream stream, String url, Map<String, String> headers) {
            this.stream = stream;
            this.url = url;
            this.headers = headers;
        }
    }

    /**
     * Selects the matching stream in {@code channel} that actually supports catchup for {@code
     * [startMs, stopMs]} along with that exact stream's own template, catchup-days window, and
     * headers. Prefers {@code preferredStreamIndex} only if that stream covers the program's time
     * window and builds a valid catchup URL; never cross-applies one merged row's catchup
     * template/days/headers onto another row's stream.
     */
    public static CatchupCandidate resolveCatchupStream(
            LiveCatalog.Channel channel,
            String udpxyBase,
            int preferredStreamIndex,
            long startMs,
            long stopMs,
            TimeZone tz) {
        return resolveCatchupStream(
                channel,
                udpxyBase,
                preferredStreamIndex,
                startMs,
                stopMs,
                tz,
                System.currentTimeMillis());
    }

    public static CatchupCandidate resolveCatchupStream(
            LiveCatalog.Channel channel,
            String udpxyBase,
            int preferredStreamIndex,
            long startMs,
            long stopMs,
            TimeZone tz,
            long nowMs) {
        if (channel == null || channel.streams == null || channel.streams.isEmpty()) return null;
        if (startMs <= 0L || stopMs <= startMs || (nowMs > 0L && stopMs > nowMs)) return null;
        int n = channel.streams.size();
        boolean anyStreamHasOwnProvenance = hasAnyStreamProvenance(channel);
        List<Integer> order = new ArrayList<>(n);
        if (preferredStreamIndex >= 0 && preferredStreamIndex < n) {
            order.add(preferredStreamIndex);
        }
        for (int i = 0; i < n; i++) {
            if (i != preferredStreamIndex) order.add(i);
        }
        for (int idx : order) {
            LiveCatalog.Stream stream = channel.streams.get(idx);
            if (stream == null || stream.url == null || stream.url.trim().isEmpty()) continue;
            String baseUrl = LiveQualityPolicy.rewriteMulticastUrl(stream.url, udpxyBase);
            if (baseUrl.isEmpty()
                    || LiveQualityPolicy.isMulticastUrl(baseUrl)
                    || LiveQualityPolicy.isWebLiveUrl(baseUrl)
                    || LiveQualityPolicy.isEmbyLiveUrl(baseUrl)) {
                continue;
            }
            String mode = optionIgnoreCase(stream.channelOptions, "catchup");
            String src = optionIgnoreCase(stream.channelOptions, "catchup-source");
            int days = parseCatchupDays(optionIgnoreCase(stream.channelOptions, "catchup-days"));
            if (mode.isEmpty() && src.isEmpty()) {
                mode = optionIgnoreCase(stream.options, "catchup");
                src = optionIgnoreCase(stream.options, "catchup-source");
                if (days <= 0) {
                    days = parseCatchupDays(optionIgnoreCase(stream.options, "catchup-days"));
                }
            } else if (days <= 0) {
                days = parseCatchupDays(optionIgnoreCase(stream.options, "catchup-days"));
            }
            if (mode.isEmpty() && src.isEmpty() && !anyStreamHasOwnProvenance) {
                mode = optionIgnoreCase(channel.options, "catchup");
                src = optionIgnoreCase(channel.options, "catchup-source");
                if (days <= 0) {
                    days = parseCatchupDays(optionIgnoreCase(channel.options, "catchup-days"));
                }
            }
            if (mode.isEmpty() && src.isEmpty()) continue;
            int effectiveDays = days > 0 ? days : 7;
            if (nowMs > 0L) {
                long windowMs = effectiveDays * 24L * 3600L * 1000L;
                if (nowMs - startMs > windowMs) continue;
            }
            String catchupUrl = buildCatchupUrl(baseUrl, mode, src, startMs, stopMs, tz);
            if (!catchupUrl.isEmpty()) {
                Map<String, String> hdrs = new LinkedHashMap<>(stream.headers);
                return new CatchupCandidate(stream, catchupUrl, hdrs);
            }
        }
        return null;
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

        String rendered;
        try {
            rendered = expandCatchupTemplate(src, startMs, endMs, zone);
        } catch (IllegalArgumentException invalidDateFormat) {
            return "";
        }
        if (rendered.indexOf('{') >= 0 || rendered.indexOf('}') >= 0) return "";
        if (rendered.startsWith("&") && !baseUrl.contains("?"))
            rendered = "?" + rendered.substring(1);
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
        long durSec = Math.max(1L, endSec - startSec);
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

    private static int indexOfTag(String xml, String tagPrefix, int from) {
        int len = xml.length();
        int prefixLen = tagPrefix.length();
        int idx = xml.indexOf('<', from);
        while (idx >= 0 && idx + prefixLen < len) {
            if (xml.regionMatches(true, idx, tagPrefix, 0, prefixLen)) {
                char c = xml.charAt(idx + prefixLen);
                if (c == ' ' || c == '>' || c == '/' || c == '\t' || c == '\r' || c == '\n') {
                    return idx;
                }
            }
            idx = xml.indexOf('<', idx + 1);
        }
        return -1;
    }

    private static int indexOfCloseTag(String xml, String closeTag, int from) {
        int len = xml.length();
        int closeLen = closeTag.length();
        int idx = xml.indexOf('<', from);
        while (idx >= 0 && idx + closeLen <= len) {
            if (xml.regionMatches(true, idx, closeTag, 0, closeLen)) {
                return idx;
            }
            idx = xml.indexOf('<', idx + 1);
        }
        return -1;
    }

    private static String extractAttrFast(String xml, int tagStart, int tagEnd, String name) {
        int nameLen = name.length();
        int i = tagStart;
        while (i < tagEnd
                && xml.charAt(i) != ' '
                && xml.charAt(i) != '\t'
                && xml.charAt(i) != '\r'
                && xml.charAt(i) != '\n') {
            i++;
        }
        while (i < tagEnd) {
            while (i < tagEnd && xml.charAt(i) <= ' ') i++;
            if (i >= tagEnd) break;
            int keyStart = i;
            while (i < tagEnd) {
                char c = xml.charAt(i);
                if (c == '=' || c <= ' ') break;
                i++;
            }
            int keyLen = i - keyStart;
            while (i < tagEnd && xml.charAt(i) <= ' ') i++;
            if (i >= tagEnd || xml.charAt(i) != '=') continue;
            i++;
            while (i < tagEnd && xml.charAt(i) <= ' ') i++;
            if (i >= tagEnd) break;
            char quote = xml.charAt(i);
            if (quote != '"' && quote != '\'') {
                while (i < tagEnd && xml.charAt(i) > ' ') i++;
                continue;
            }
            int valStart = ++i;
            int valEnd = xml.indexOf(quote, valStart);
            if (valEnd < 0 || valEnd > tagEnd) break;
            if (keyLen == nameLen && xml.regionMatches(true, keyStart, name, 0, nameLen)) {
                String raw = xml.substring(valStart, valEnd);
                return raw.indexOf('&') >= 0 ? unescapeXml(raw).trim() : raw.trim();
            }
            i = valEnd + 1;
        }
        return "";
    }

    private static String extractAttr(String tagHeader, String name) {
        Matcher m = ATTR_PATTERN.matcher(tagHeader);
        while (m.find()) {
            if (name.equalsIgnoreCase(m.group(1))) {
                String v = m.group(2) != null ? m.group(2) : m.group(3);
                return v == null ? "" : unescapeXml(v).trim();
            }
        }
        return "";
    }

    private static String extractFirstElementText(String xmlFragment, String tagName) {
        int start = indexOfTag(xmlFragment, "<" + tagName, 0);
        if (start < 0) return "";
        int openEnd = xmlFragment.indexOf('>', start);
        if (openEnd < 0 || (openEnd > start && xmlFragment.charAt(openEnd - 1) == '/')) return "";
        int close = indexOfCloseTag(xmlFragment, "</" + tagName + ">", openEnd);
        if (close < 0) return "";
        return unescapeXml(xmlFragment.substring(openEnd + 1, close)).trim();
    }

    private static String unescapeXml(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            return s.substring(9, s.length() - 3);
        }
        String decoded =
                s.replace("&amp;", "&")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&apos;", "'")
                        .replace("&#39;", "'");
        if (decoded.contains("&#")) {
            Matcher nm = NUMERIC_ENTITY.matcher(decoded);
            StringBuffer sb = new StringBuffer(decoded.length());
            while (nm.find()) {
                String spec = nm.group(1);
                try {
                    int cp =
                            spec.startsWith("x") || spec.startsWith("X")
                                    ? Integer.parseInt(spec.substring(1), 16)
                                    : Integer.parseInt(spec, 10);
                    if (Character.isValidCodePoint(cp)) {
                        nm.appendReplacement(
                                sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
                        continue;
                    }
                } catch (Exception ignored) {
                }
                nm.appendReplacement(sb, Matcher.quoteReplacement(nm.group(0)));
            }
            nm.appendTail(sb);
            decoded = sb.toString();
        }
        return decoded;
    }
}
