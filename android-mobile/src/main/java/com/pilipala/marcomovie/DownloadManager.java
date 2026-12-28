package com.pilipala.marcomovie;

import android.content.Context;
import android.os.Environment;
import android.os.SystemClock;
import com.pilipala.source.MediaRequestHeaders;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Offline downloads for the phone and tablet interface. Direct media files resume with HTTP Range
 * requests; HLS playlists are fetched segment by segment (AES-128 supported) and joined into one
 * local file. Tasks persist in the app files directory and media is stored in app-specific
 * storage, so no runtime permission is required. The TV interface never opens this manager.
 */
final class DownloadManager {
    static final int WAITING = 0;
    static final int RUNNING = 1;
    static final int PAUSED = 2;
    static final int DONE = 3;
    static final int FAILED = 4;
    static final int MAX_AUTO_RETRIES = 3;

    interface EventListener {
        void onDownloadCompleted(Task task);

        void onDownloadFailed(Task task, String error, int retriesAttempted);
    }

    static final int PARALLEL = 2;
    static final int SEGMENT_THREADS = 3;
    static final int MAX_PLAYLIST = 8 * 1024 * 1024;
    static final int MAX_SEGMENT = 64 * 1024 * 1024;
    static final long MB = 1024L * 1024;
    static final long GB = MB * 1024;
    static final String VIDEO_EXT = "mp4|mkv|flv|avi|mov|webm|m4v|ts|wmv|rmvb|mpg|mp3|m4a";
    static final String HLS_MIME = "application/x-mpegURL";
    private static final String STORE = "downloads.json";
    private static final String TAG = "DownloadManager";
    private static final ThreadFactory THREADS = DownloadManager::daemon;
    private static final java.util.concurrent.atomic.AtomicLong REVISION =
            new java.util.concurrent.atomic.AtomicLong(1L);
    private static final java.util.concurrent.CopyOnWriteArrayList<Runnable> UI_LISTENERS =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private static volatile long lastProgressNotifyElapsedMs;
    private static DownloadManager instance;
    private static int counter;

    static long revision() {
        return REVISION.get();
    }

    static void addUiListener(Runnable listener) {
        if (listener != null && !UI_LISTENERS.contains(listener)) {
            UI_LISTENERS.add(listener);
        }
    }

    static void removeUiListener(Runnable listener) {
        if (listener != null) {
            UI_LISTENERS.remove(listener);
        }
    }

    static void notifyStateMutation() {
        REVISION.incrementAndGet();
        dispatchUiListeners();
    }

    private static void notifyProgressThrottled(long nowElapsedMs) {
        if (nowElapsedMs - lastProgressNotifyElapsedMs < 320L) return;
        lastProgressNotifyElapsedMs = nowElapsedMs;
        REVISION.incrementAndGet();
        dispatchUiListeners();
    }

    private static void dispatchUiListeners() {
        for (Runnable listener : UI_LISTENERS) {
            if (listener != null) {
                try {
                    listener.run();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** One alternative quality stream extracted from a multi-quality source response. */
    static final class QualityCandidate {
        final String name;
        final String url;
        final Map<String, String> headers;
        final String mime;

        QualityCandidate(String name, String url, Map<String, String> headers, String mime) {
            this.name = text(name);
            this.url = text(url);
            this.headers =
                    headers == null
                            ? Collections.<String, String>emptyMap()
                            : new LinkedHashMap<>(headers);
            this.mime = text(mime);
        }
    }

    /** One download job; display fields are volatile because workers update them. */
    static final class Task {
        String id = "";
        String key = "";
        String title = "";
        String episode = "";
        String line = "";
        String poster = "";
        String site = "";
        String sourceOrigin = "";
        String videoId = "";
        String sourceScope = "";
        String source = "";
        boolean resolve;
        volatile String url = "";
        volatile String resolveError = "";
        final Map<String, String> headers = new LinkedHashMap<>();
        final List<QualityCandidate> fallbackCandidates = new ArrayList<>();
        volatile String mime = "";
        volatile String base = "";
        volatile String ext = "";
        volatile String path = "";
        volatile int state = WAITING;
        volatile String error = "";
        volatile int retryCount;
        volatile boolean retrying;
        volatile long bytes;
        volatile long total = -1;
        volatile int segments;
        volatile int segmentCount;
        volatile long speed;
        volatile long windowStart;
        long windowBytes;
        long created;
        Run run;
        boolean pendingResume;
        volatile boolean removed;

        int percent() {
            if (state == DONE) return 100;
            if (segmentCount > 0) return (int) (segments * 100L / segmentCount);
            if (total > 0) return (int) Math.min(100, bytes * 100 / total);
            return -1;
        }

        long currentSpeed() {
            long age = SystemClock.elapsedRealtime() - windowStart;
            return age > 3000 ? 0 : speed;
        }

        String status() {
            int percent = percent();
            switch (state) {
                case WAITING:
                    return "等待中";
                case RUNNING:
                    if (retrying) {
                        return "连接中断，正在重连 ("
                                + retryCount
                                + "/"
                                + MAX_AUTO_RETRIES
                                + ")…"
                                + (percent >= 0 ? " · " + percent + "%" : "");
                    }
                    if (retryCount > 0) {
                        return "下载中（重连 "
                                + retryCount
                                + "/"
                                + MAX_AUTO_RETRIES
                                + "） "
                                + progressText(percent)
                                + " · "
                                + size(currentSpeed())
                                + "/s";
                    }
                    return "下载中 " + progressText(percent) + " · " + size(currentSpeed()) + "/s";
                case PAUSED:
                    return percent >= 0 ? "已暂停 · " + percent + "%" : "已暂停";
                case DONE:
                    return "已完成 · " + size(Math.max(total, bytes));
                default:
                    return "失败：" + (error.isEmpty() ? "未知错误" : error);
            }
        }

        private String progressText(int percent) {
            if (segmentCount > 0) return percent + "%（" + segments + "/" + segmentCount + " 片）";
            if (percent >= 0) return percent + "% · " + size(bytes) + " / " + size(total);
            return size(bytes);
        }

        JSONObject json() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("key", key);
            o.put("title", title);
            o.put("episode", episode);
            o.put("line", line);
            o.put("poster", poster);
            o.put("site", site);
            o.put("sourceOrigin", sourceOrigin);
            o.put("videoId", videoId);
            o.put("sourceScope", sourceScope);
            o.put("source", source);
            o.put("resolve", resolve);
            o.put("url", url);
            o.put("headers", new JSONObject(headers));
            o.put("scopedHeaders", true);
            o.put("mime", mime);
            o.put("base", base);
            o.put("ext", ext);
            o.put("path", path);
            o.put("state", state);
            o.put("error", error);
            o.put("bytes", bytes);
            o.put("total", total);
            o.put("segments", segments);
            o.put("segmentCount", segmentCount);
            o.put("created", created);
            return o;
        }

        static Task from(JSONObject o) {
            Task t = new Task();
            t.id = o.optString("id");
            t.key = o.optString("key");
            t.title = o.optString("title");
            t.episode = o.optString("episode");
            t.line = o.optString("line");
            t.poster = o.optString("poster");
            t.site = o.optString("site");
            t.sourceOrigin = o.optString("sourceOrigin");
            t.videoId = o.optString("videoId");
            t.sourceScope = o.optString("sourceScope");
            t.source = o.optString("source");
            t.resolve = o.optBoolean("resolve");
            t.url = o.optString("url");
            JSONObject h = o.optJSONObject("headers");
            if (h != null) {
                Iterator<String> names = h.keys();
                while (names.hasNext()) {
                    String name = names.next();
                    t.headers.put(name, h.optString(name));
                }
            }
            t.mime = o.optString("mime");
            t.base = o.optString("base");
            if (!o.optBoolean("scopedHeaders", false)) {
                Map<String, String> safe = MediaRequestHeaders.forTarget(t.headers, null, t.source);
                t.headers.clear();
                t.headers.putAll(safe);
            }
            t.ext = o.optString("ext");
            t.path = o.optString("path");
            t.state = o.optInt("state", PAUSED);
            t.error = o.optString("error");
            t.bytes = o.optLong("bytes");
            t.total = o.optLong("total", -1);
            t.segments = o.optInt("segments");
            t.segmentCount = o.optInt("segmentCount");
            t.created = o.optLong("created");
            return t;
        }
    }

    /** A single execution of a task; pausing stops only the run it belongs to. */
    private static final class Run {
        final Task task;
        String credentialOrigin;
        final Map<String, String> headers = new LinkedHashMap<>();
        final Map<String, byte[]> keys = new HashMap<>();
        final Set<HttpURLConnection> connections = new HashSet<>();
        final Set<String> zeroRangeProbeRejected = new HashSet<>();
        volatile boolean stop;
        boolean started;
        boolean finished;
        volatile Future<?> future;
        volatile RequestScope scope;

        Run(Task task) {
            this.task = task;
        }
    }

    private static final class Segment {
        String uri;
        String key;
        byte[] iv;
        long offset = -1;
        long length = -1;
        double durationSec = 4.0;
        boolean discontinuity;
        Segment init;

        String range() {
            if (length < 0) return null;
            long start = Math.max(0, offset);
            return "bytes=" + start + "-" + (start + length - 1);
        }
    }

    static final class AudioRendition {
        final String groupId;
        final String name;
        final String language;
        final String uri; // Empty when audio is embedded/muxed inside the video variant
        final boolean isDefault;
        final boolean autoSelect;
        final String channels;

        AudioRendition(
                String groupId,
                String name,
                String language,
                String uri,
                boolean isDefault,
                boolean autoSelect,
                String channels) {
            this.groupId = groupId == null ? "" : groupId;
            this.name = name == null ? "" : name;
            this.language = language == null ? "" : language;
            this.uri = uri == null ? "" : uri;
            this.isDefault = isDefault;
            this.autoSelect = autoSelect;
            this.channels = channels == null ? "" : channels;
        }

        boolean hasSeparateUri() {
            return !uri.isEmpty();
        }
    }

    static final class VariantSelection {
        final String videoUri;
        final String audioGroupId;
        final AudioRendition audio; // Non-null only for separated external audio tracks
        final long bandwidth;
        final String codecs;
        final String resolution;

        VariantSelection(
                String videoUri,
                String audioGroupId,
                AudioRendition audio,
                long bandwidth,
                String codecs,
                String resolution) {
            this.videoUri = videoUri;
            this.audioGroupId = audioGroupId == null ? "" : audioGroupId;
            this.audio = audio;
            this.bandwidth = bandwidth;
            this.codecs = codecs == null ? "" : codecs;
            this.resolution = resolution == null ? "" : resolution;
        }
    }

    private static final class Media {
        final List<Segment> segments = new ArrayList<>();
        final List<Segment> initSegments = new ArrayList<>();
        Segment init;
        double targetDurationSec = 6.0;
        Media audioMedia;
        AudioRendition audioRendition;
        VariantSelection variant;
    }

    private static final class Fetched {
        byte[] data;
        String url;
    }

    /** Download failure with a readable Chinese message shown in the list. */
    static class DownloadException extends IOException {
        DownloadException(String message) {
            super(message);
        }

        boolean retry() {
            return false;
        }
    }

    static final class HttpStatusException extends DownloadException {
        final int status;

        HttpStatusException(int status) {
            super("服务器返回 HTTP " + status + (status == 403 || status == 410 ? "，地址可能已过期" : ""));
            this.status = status;
        }

        @Override
        boolean retry() {
            return status >= 500 || status == 408 || status == 429 || status == 412;
        }
    }

    static final class IncompleteTransferException extends DownloadException {
        IncompleteTransferException(String message) {
            super(message);
        }

        @Override
        boolean retry() {
            return true;
        }
    }

    static final class TransientResolveException extends DownloadException {
        TransientResolveException(String message) {
            super(message);
        }

        @Override
        boolean retry() {
            return true;
        }
    }

    final Context app;
    private final File explicitExternalDir;
    final File store;
    final List<Task> tasks = new ArrayList<>();
    private final Map<String, Cms.Site> liveSites = new java.util.concurrent.ConcurrentHashMap<>();
    final ThreadPoolExecutor pool;
    final ExecutorService saver;
    volatile long retryBaseDelayMs = 2000L;
    private volatile EventListener eventListener;
    private volatile boolean privateSpaceActive;

    void setEventListener(EventListener listener) {
        this.eventListener = listener;
    }

    void setPrivateSpaceActive(boolean active) {
        this.privateSpaceActive = active;
    }

    static synchronized DownloadManager get(Context context) {
        if (instance == null) instance = new DownloadManager(context.getApplicationContext());
        return instance;
    }

    private DownloadManager(Context context) {
        app = context;
        explicitExternalDir = null;
        store = new File(context.getFilesDir(), STORE);
        LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        pool = new ThreadPoolExecutor(PARALLEL, PARALLEL, 30, TimeUnit.SECONDS, queue, THREADS);
        pool.allowCoreThreadTimeOut(true);
        saver = Executors.newSingleThreadExecutor(THREADS);
        load();
    }

    DownloadManager(File filesDir, File externalMoviesDir) {
        app = null;
        explicitExternalDir = externalMoviesDir;
        store = new File(filesDir, STORE);
        LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        pool = new ThreadPoolExecutor(PARALLEL, PARALLEL, 30, TimeUnit.SECONDS, queue, THREADS);
        pool.allowCoreThreadTimeOut(true);
        saver = Executors.newSingleThreadExecutor(THREADS);
        load();
    }

    private static Thread daemon(Runnable work) {
        Thread thread = new Thread(work, "movie-download");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    }

    static String key(String site, String video, String line, String episode) {
        return text(site) + "|" + text(video) + "|" + text(line) + "|" + text(episode);
    }

    static String key(String site, String video, String line, String episode, String source) {
        String base = key(site, video, line, episode);
        String mediaId = mediaIdentity(source);
        return mediaId.isEmpty() ? base : (base + "|" + mediaId);
    }

    /**
     * Computes a stable, non-raw media fingerprint ({@code m:<24hex>}) for download deduplication
     * so two files on the same line sharing a display name (e.g. two {@code 正片} files) receive
     * distinct keys while refreshed temporary signing/token query parameters still deduplicate.
     */
    static String mediaIdentity(String rawSource) {
        String canonical = canonicalizeMediaSource(rawSource);
        if (canonical.isEmpty()) return "";
        return fingerprint(canonical);
    }

    private static String fingerprint(String canonical) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(canonical.getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder(26);
            hex.append("m:");
            for (int i = 0; i < 12 && i < digest.length; i++) {
                int b = digest[i] & 0xFF;
                if (b < 16) hex.append('0');
                hex.append(Integer.toHexString(b));
            }
            return hex.toString();
        } catch (Exception e) {
            return "m:" + Integer.toHexString(canonical.hashCode());
        }
    }

    private static boolean isVolatileQueryParam(String keyLower) {
        if (keyLower == null || keyLower.isEmpty()) return true;
        return "_mm_token".equals(keyLower)
                || "token".equals(keyLower)
                || "sign".equals(keyLower)
                || "sig".equals(keyLower)
                || "signature".equals(keyLower)
                || "auth".equals(keyLower)
                || "auth_key".equals(keyLower)
                || "access_token".equals(keyLower)
                || "expires".equals(keyLower)
                || "expire".equals(keyLower)
                || "exp".equals(keyLower)
                || "timestamp".equals(keyLower)
                || "ts".equals(keyLower)
                || "nonce".equals(keyLower)
                || "wssecret".equals(keyLower)
                || "wstime".equals(keyLower)
                || keyLower.startsWith("x-oss-")
                || keyLower.startsWith("x-amz-")
                || keyLower.startsWith("x-cos-")
                || keyLower.startsWith("x-qiniu-");
    }

    private static boolean looksLikeUnixEpochTimestamp(String rawValue) {
        if (rawValue == null) return false;
        String v = rawValue.trim();
        if (v.length() < 9 || v.length() > 13) return false;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean looksLikeQiniuToken(String rawValue) {
        if (rawValue == null) return false;
        String v = rawValue.trim();
        if (v.isEmpty()) return false;
        int colon = v.indexOf(':');
        if (colon > 0 && colon < v.length() - 1) return true;
        String upper = v.toUpperCase(Locale.ROOT);
        int encColon = upper.indexOf("%3A");
        return encColon > 0 && encColon + 3 < v.length();
    }

    private static String canonicalizeMediaSource(String rawSource) {
        if (rawSource == null) return "";
        String trimmed = rawSource.trim();
        if (trimmed.isEmpty()) return "";
        int hashIdx = trimmed.indexOf('#');
        String noFrag = hashIdx >= 0 ? trimmed.substring(0, hashIdx) : trimmed;
        int qIdx = noFrag.indexOf('?');
        String basePart = qIdx >= 0 ? noFrag.substring(0, qIdx) : noFrag;
        String rawQuery = qIdx >= 0 ? noFrag.substring(qIdx + 1) : "";

        String canonicalBase = basePart;
        String lowerBase = basePart.toLowerCase(Locale.ROOT);
        if (lowerBase.startsWith("http://") || lowerBase.startsWith("https://")) {
            try {
                URL u = new URL(basePart);
                String proto = u.getProtocol().toLowerCase(Locale.ROOT);
                String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
                int port = u.getPort();
                String path = u.getPath() == null ? "" : u.getPath();
                if ("http".equals(proto)
                        && ProxyAddress.isLoopbackHost(host)
                        && "/proxy".equals(path)
                        && (port == ProxyAddress.port
                                || port == 0
                                || (port >= 9978 && port <= 9999))) {
                    host = "127.0.0.1";
                    port = 9978;
                }
                String portPart =
                        (port > 0
                                        && !(("http".equals(proto) && port == 80)
                                                || ("https".equals(proto) && port == 443)))
                                ? (":" + port)
                                : "";
                canonicalBase = proto + "://" + host + portPart + path;
            } catch (Exception ignored) {
            }
        }
        if (canonicalBase.isEmpty()) return "";
        if (rawQuery.isEmpty()) return canonicalBase;

        String[] pairs = rawQuery.split("&");
        boolean hasQiniuToken = false;
        boolean hasEpochE = false;
        for (String pair : pairs) {
            if (pair == null || pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String kLower =
                    (eq >= 0 ? pair.substring(0, eq) : pair).trim().toLowerCase(Locale.ROOT);
            String val = eq >= 0 ? pair.substring(eq + 1).trim() : "";
            if ("token".equals(kLower) && looksLikeQiniuToken(val)) {
                hasQiniuToken = true;
            } else if ("e".equals(kLower) && looksLikeUnixEpochTimestamp(val)) {
                hasEpochE = true;
            }
        }
        boolean stripQiniuExpiryE = hasQiniuToken && hasEpochE;

        // Sort distinct business keys canonically while strictly preserving original value order
        // when the same key repeats (e.g. fid=A&fid=B vs fid=B&fid=A).
        Map<String, List<String>> grouped = new TreeMap<>();
        for (String pair : pairs) {
            if (pair == null || pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String kLower =
                    (eq >= 0 ? pair.substring(0, eq) : pair).trim().toLowerCase(Locale.ROOT);
            String val = eq >= 0 ? pair.substring(eq + 1).trim() : "";
            if (isVolatileQueryParam(kLower)) continue;
            if (stripQiniuExpiryE && "e".equals(kLower) && looksLikeUnixEpochTimestamp(val)) {
                continue;
            }
            List<String> bucket = grouped.get(kLower);
            if (bucket == null) {
                bucket = new ArrayList<>();
                grouped.put(kLower, bucket);
            }
            bucket.add(pair);
        }
        if (grouped.isEmpty()) return canonicalBase;
        StringBuilder sb = new StringBuilder(canonicalBase.length() + rawQuery.length() + 1);
        sb.append(canonicalBase).append('?');
        boolean first = true;
        for (List<String> bucket : grouped.values()) {
            for (String pair : bucket) {
                if (!first) sb.append('&');
                sb.append(pair);
                first = false;
            }
        }
        return sb.toString();
    }

    static String text(String value) {
        return value == null ? "" : value;
    }

    private static synchronized String newId() {
        counter++;
        return Long.toString(System.currentTimeMillis(), 36) + Integer.toString(counter, 36);
    }

    synchronized List<Task> snapshot() {
        return new ArrayList<>(tasks);
    }

    /** Adds the episodes of one line; returns how many new tasks were created. */
    int enqueue(Cms.Site site, Cms.Video video, Cms.Line line, List<Cms.Episode> episodes) {
        int added = 0;
        synchronized (this) {
            String lineId = line.lineId();
            String lineKey = lineId.isEmpty() ? line.rawName() : lineId;
            String rawLineName = line.rawName();
            String sourceScope =
                    fingerprint(
                            new JSONArray()
                                    .put(text(site.sourceOrigin))
                                    .put(text(site.api))
                                    .put(lineKey)
                                    .toString());
            rememberLiveSite(site, sourceScope);
            for (Cms.Episode ep : episodes) {
                if (ep == null) continue;
                String mediaId = mediaIdentity(ep.url);
                String taskKey = key(site.key, video.id, lineKey, ep.name, ep.url);
                String legacyKey = key(site.key, video.id, rawLineName, ep.name);
                if (findMatchingTask(taskKey, legacyKey, mediaId, sourceScope) != null) continue;
                Task t = new Task();
                t.id = newId();
                t.key = taskKey;
                t.title = text(video.title);
                t.episode = text(ep.name);
                t.line = text(rawLineName);
                t.poster = text(video.poster);
                t.site = text(site.key);
                t.sourceOrigin = text(site.sourceOrigin);
                t.videoId = text(video.id);
                t.sourceScope = sourceScope;
                t.source = text(ep.url);
                t.resolve = !site.supported();
                if (!t.resolve) {
                    t.url = text(ep.url);
                    t.headers.putAll(MediaRequestHeaders.forTarget(site.headers, site.api, ep.url));
                    if (ep.media != null) {
                        t.fallbackCandidates.addAll(
                                extractFallbackQualities(site, ep, null, ep.media, t.url));
                    }
                }
                t.headers.putAll(ep.headers);
                String mime = ep.media == null ? null : MediaOptions.mime(ep.media);
                t.mime = text(mime);
                t.created = System.currentTimeMillis();
                tasks.add(t);
                schedule(t);
                added++;
            }
        }
        if (added > 0) save();
        return added;
    }

    void pause(String id) {
        Run run = null;
        synchronized (this) {
            Task t = find(id);
            if (t == null || (t.state != WAITING && t.state != RUNNING)) return;
            t.state = PAUSED;
            t.retrying = false;
            t.speed = 0;
            t.pendingResume = false;
            run = t.run;
            if (run != null) {
                run.stop = true;
                if (!run.started) run.finished = true;
            }
        }
        if (run != null) stop(run);
        save();
    }

    void resume(String id) {
        synchronized (this) {
            Task t = find(id);
            if (t == null || (t.state != PAUSED && t.state != FAILED)) return;
            t.error = "";
            t.retryCount = 0;
            t.retrying = false;
            if (t.run != null && !t.run.finished) {
                t.state = WAITING;
                t.pendingResume = true;
            } else {
                schedule(t);
            }
        }
        save();
    }

    void pauseAll() {
        for (Task t : snapshot()) pause(t.id);
    }

    void resumeAll() {
        for (Task t : snapshot()) {
            if (t.state == PAUSED || t.state == FAILED) resume(t.id);
        }
    }

    void delete(String id) {
        Task t;
        Run run;
        boolean active;
        synchronized (this) {
            t = find(id);
            if (t == null) return;
            tasks.remove(t);
            t.removed = true;
            run = t.run;
            active = run != null && run.started && !run.finished;
            if (run != null) run.stop = true;
        }
        if (run != null) stop(run);
        if (!active) {
            final Task gone = t;
            new Thread(() -> cleanup(gone), "movie-download-clean").start();
        }
        save();
    }

    /** Atomically pauses all matching waiting/running tasks with a single persistence flush. */
    int pauseBatch(java.util.Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        java.util.Set<String> targetIds = new java.util.HashSet<>(ids);
        List<Run> toStop = new ArrayList<>();
        int paused = 0;
        synchronized (this) {
            for (Task t : tasks) {
                if (t == null || !targetIds.contains(t.id)) continue;
                if (t.state != WAITING && t.state != RUNNING) continue;
                t.state = PAUSED;
                t.retrying = false;
                t.speed = 0;
                t.pendingResume = false;
                Run run = t.run;
                if (run != null) {
                    run.stop = true;
                    if (!run.started) run.finished = true;
                    toStop.add(run);
                }
                paused++;
            }
        }
        for (Run run : toStop) {
            stop(run);
        }
        if (paused > 0) save();
        return paused;
    }

    /** Atomically resumes/retries all matching paused/failed tasks with a single persistence flush. */
    int resumeBatch(java.util.Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        java.util.Set<String> targetIds = new java.util.HashSet<>(ids);
        int resumed = 0;
        synchronized (this) {
            for (Task t : tasks) {
                if (t == null || !targetIds.contains(t.id)) continue;
                if (t.state != PAUSED && t.state != FAILED) continue;
                t.error = "";
                t.retryCount = 0;
                t.retrying = false;
                if (t.run != null && !t.run.finished) {
                    t.state = WAITING;
                    t.pendingResume = true;
                } else {
                    schedule(t);
                }
                resumed++;
            }
        }
        if (resumed > 0) save();
        return resumed;
    }

    /**
     * Atomically removes all matching download tasks, stops active transfers, cleans up inactive
     * local media files on one background worker thread, and persists the queue once.
     */
    int deleteBatch(java.util.Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        java.util.Set<String> targetIds = new java.util.HashSet<>(ids);
        List<Task> removedTasks = new ArrayList<>();
        List<Run> toStop = new ArrayList<>();
        List<Task> inactiveToClean = new ArrayList<>();
        synchronized (this) {
            for (int i = tasks.size() - 1; i >= 0; i--) {
                Task t = tasks.get(i);
                if (t == null || !targetIds.contains(t.id)) continue;
                tasks.remove(i);
                t.removed = true;
                removedTasks.add(t);
                Run run = t.run;
                boolean active = run != null && run.started && !run.finished;
                if (run != null) {
                    run.stop = true;
                    toStop.add(run);
                }
                if (!active) {
                    inactiveToClean.add(t);
                }
            }
        }
        for (Run run : toStop) {
            stop(run);
        }
        if (!inactiveToClean.isEmpty()) {
            final List<Task> cleanList = inactiveToClean;
            new Thread(
                            () -> {
                                for (Task gone : cleanList) {
                                    cleanup(gone);
                                }
                            },
                            "movie-download-batch-clean")
                    .start();
        }
        if (!removedTasks.isEmpty()) save();
        return removedTasks.size();
    }

    String folderPath() {
        try {
            return folder().getAbsolutePath();
        } catch (IOException e) {
            return "不可用";
        }
    }

    private Task find(String id) {
        for (Task t : tasks) {
            if (t.id.equals(id)) return t;
        }
        return null;
    }

    private static String taskMediaIdentity(Task t) {
        if (t == null) return "";
        String id = mediaIdentity(t.source);
        return !id.isEmpty() ? id : mediaIdentity(t.url);
    }

    private Task findMatchingTask(String taskKey, String legacyKey, String mediaId, String scope) {
        for (Task t : tasks) {
            if (t == null) continue;
            if (!t.sourceScope.isEmpty() && !t.sourceScope.equals(scope)) continue;
            if (taskKey.equals(t.key)) return t;
            // Backward compatibility with already-saved tasks persisted under the legacy 4-part
            // key format (site|video|line|episode) before media-identity disambiguation.
            if (!legacyKey.isEmpty() && legacyKey.equals(t.key)) {
                String existingMediaId = taskMediaIdentity(t);
                if (existingMediaId.isEmpty()
                        || mediaId.isEmpty()
                        || existingMediaId.equals(mediaId)) {
                    return t;
                }
            }
        }
        return null;
    }

    private synchronized void schedule(Task t) {
        Run run = new Run(t);
        t.run = run;
        t.pendingResume = false;
        t.state = WAITING;
        t.speed = 0;
        run.future = pool.submit(() -> execute(t, run));
        notifyStateMutation();
    }

    private void stop(Run run) {
        Future<?> future = run.future;
        if (future != null) future.cancel(true);
        pool.purge();
        new Thread(() -> abort(run), "movie-download-stop").start();
    }

    /** Network teardown runs off the main thread: closing TLS sockets may write to the network. */
    private static void abort(Run run) {
        RequestScope scope = run.scope;
        if (scope != null) scope.cancel();
        List<HttpURLConnection> open;
        synchronized (run.connections) {
            open = new ArrayList<>(run.connections);
            run.connections.clear();
        }
        for (HttpURLConnection connection : open) {
            try {
                connection.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    private void execute(Task t, Run run) {
        synchronized (this) {
            if (run.stop || run.finished || t.run != run || t.removed) {
                run.finished = true;
                return;
            }
            run.started = true;
            t.state = RUNNING;
            t.retrying = false;
            t.error = "";
        }
        save();
        boolean completed = false;
        String error = "";
        int attemptsUsed = 0;
        while (true) {
            try {
                work(run);
                completed = true;
                error = "";
                break;
            } catch (Throwable rawErr) {
                Throwable e = unwrapFailure(rawErr);
                error = reason(e);
                if (stopped(run)
                        || attemptsUsed >= MAX_AUTO_RETRIES
                        || !shouldAutoRetryTask(e, t)) {
                    if (!stopped(run)) {
                        if (attemptsUsed >= MAX_AUTO_RETRIES && attemptsUsed > 0) {
                            error = "重连 " + MAX_AUTO_RETRIES + " 次仍失败：" + error;
                        }
                        AppLog.w(TAG, "download failed: " + t.key, e);
                    }
                    break;
                }
                attemptsUsed++;
                synchronized (this) {
                    if (stopped(run) || t.run != run || t.removed) break;
                    t.retryCount = attemptsUsed;
                    t.retrying = true;
                    t.speed = 0;
                    if (t.resolve && shouldReResolveBeforeRetry(e, t)) {
                        t.url = "";
                        t.resolveError = "";
                        t.fallbackCandidates.clear();
                    }
                }
                notifyStateMutation();
                long delayMs = Math.max(0L, retryBaseDelayMs) * (1L << (attemptsUsed - 1));
                if (!sleepInterruptibly(run, delayMs)) {
                    break;
                }
                synchronized (this) {
                    if (stopped(run) || t.run != run || t.removed) break;
                    t.retrying = false;
                }
                notifyStateMutation();
            }
        }
        boolean again = false;
        boolean notifyDone = false;
        boolean notifyFailed = false;
        synchronized (this) {
            run.finished = true;
            t.retrying = false;
            if (!t.removed && t.run == run) {
                if (completed) {
                    t.state = DONE;
                    t.error = "";
                    t.retryCount = 0;
                    notifyDone = true;
                } else if (run.stop) {
                    again = t.pendingResume;
                } else {
                    t.state = FAILED;
                    t.error = error;
                    notifyFailed = true;
                }
                t.speed = 0;
            }
        }
        if (t.removed) cleanup(t);
        if (again) schedule(t);
        save();
        EventListener listener = this.eventListener;
        if (listener != null) {
            try {
                if (notifyDone) {
                    listener.onDownloadCompleted(t);
                } else if (notifyFailed) {
                    listener.onDownloadFailed(t, error, attemptsUsed);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static Throwable unwrapFailure(Throwable e) {
        Throwable cur = e;
        int depth = 0;
        while (cur instanceof ExecutionException && cur.getCause() != null && depth < 6) {
            cur = cur.getCause();
            depth++;
        }
        return cur;
    }

    private static boolean isExpiredLinkFailure(Throwable e) {
        if (e instanceof HttpStatusException) {
            int st = ((HttpStatusException) e).status;
            return st == 401 || st == 403 || st == 410 || st == 412;
        }
        return false;
    }

    private static boolean shouldReResolveBeforeRetry(Throwable e, Task t) {
        if (isExpiredLinkFailure(e)) return true;
        if (t == null) return false;
        boolean noCommittedProgress = t.bytes <= 0 && t.segments <= 0;
        if (noCommittedProgress) {
            if (e instanceof HttpStatusException || e instanceof ConnectException) {
                return true;
            }
            try {
                String u = t.url;
                if (u != null && !u.isEmpty()) {
                    URL parsed = new URL(normalizeDownloadHttpUrl(u));
                    if (ProxyAddress.isLoopbackHost(parsed.getHost())) return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    static boolean shouldAutoRetryTask(Throwable error, Task t) {
        Throwable root = unwrapFailure(error);
        if (root == null
                || root instanceof InterruptedException
                || root instanceof InterruptedIOException
                || root instanceof OutOfMemoryError) {
            return false;
        }
        if (root instanceof HttpStatusException) {
            HttpStatusException hse = (HttpStatusException) root;
            if (hse.retry()) return true;
            return (hse.status == 401 || hse.status == 403 || hse.status == 410)
                    && t != null
                    && t.resolve;
        }
        if (root instanceof DownloadException) {
            return ((DownloadException) root).retry();
        }
        return root instanceof IOException;
    }

    private static boolean sleepInterruptibly(Run run, long totalMs) {
        if (totalMs <= 0L) return !stopped(run);
        long remaining = totalMs;
        while (remaining > 0L) {
            if (stopped(run)) return false;
            long slice = Math.min(remaining, 100L);
            try {
                Thread.sleep(slice);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
            remaining -= slice;
        }
        return !stopped(run);
    }

    private static boolean stopped(Run run) {
        return run.stop || run.task.removed || Thread.currentThread().isInterrupted();
    }

    private static void check(Run run) throws InterruptedIOException {
        if (stopped(run)) throw new InterruptedIOException("download stopped");
    }

    private static String reason(Throwable e) {
        if (e instanceof DownloadException) return e.getMessage();
        if (e instanceof SocketTimeoutException) return "网络连接超时，请检查网络后重试";
        if (e instanceof UnknownHostException) return "无法解析服务器地址，请检查网络";
        if (e instanceof ConnectException) return "无法连接到下载服务器";
        if (e instanceof SSLException) return "安全连接失败";
        if (e instanceof FileNotFoundException) return "文件无法写入或服务器文件不存在";
        if (e instanceof JSONException) return "来源返回的播放信息无法读取";
        if (e instanceof OutOfMemoryError) return "内存不足，分片过大";
        if (e instanceof IOException) return "网络或存储读写失败（" + e.getClass().getSimpleName() + "）";
        return "下载失败（" + e.getClass().getSimpleName() + "）";
    }

    private void rememberLiveSite(Cms.Site site, String sourceScope) {
        if (site == null) return;
        if (liveSites.size() > 256) {
            liveSites.clear();
        }
        if (sourceScope != null && !sourceScope.isEmpty()) {
            liveSites.put("scope:" + sourceScope, site);
        }
        String siteKey = text(site.key);
        if (!siteKey.isEmpty()) {
            liveSites.put("key:" + siteKey, site);
        }
    }

    private Cms.Site lookupLiveSite(Task t) {
        if (t == null) return null;
        if (!t.sourceScope.isEmpty()) {
            Cms.Site byScope = liveSites.get("scope:" + t.sourceScope);
            if (byScope != null) return byScope;
        }
        if (!t.site.isEmpty()) {
            return liveSites.get("key:" + t.site);
        }
        return null;
    }

    static List<QualityCandidate> extractFallbackQualities(
            Cms.Site site,
            Cms.Episode original,
            JSONObject result,
            JSONObject media,
            String primaryUrl) {
        if (media == null) return Collections.emptyList();
        JSONArray qualities = media.optJSONArray("qualities");
        if (qualities == null || qualities.length() <= 1) return Collections.emptyList();
        Map<String, String> resultLevelHeaders = new LinkedHashMap<>();
        if (result != null) {
            for (String hKey : new String[] {"header", "headers"}) {
                Object value = result.opt(hKey);
                if (value instanceof String) {
                    try {
                        value = new JSONObject((String) value);
                    } catch (JSONException ignored) {
                    }
                }
                if (value instanceof JSONObject) {
                    JSONObject obj = (JSONObject) value;
                    Iterator<String> keys = obj.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        String v = obj.optString(k, "").trim();
                        if (!k.trim().isEmpty() && !v.isEmpty()) {
                            putHeaderReplacingCase(resultLevelHeaders, k.trim(), v);
                        }
                    }
                }
            }
            for (String key : new String[] {"User-Agent", "UA", "ua"}) {
                String ua = result.optString(key, "").trim();
                if (!ua.isEmpty()) putHeaderReplacingCase(resultLevelHeaders, "User-Agent", ua);
            }
            for (String key : new String[] {"Referer", "referer"}) {
                String ref = result.optString(key, "").trim();
                if (!ref.isEmpty()) putHeaderReplacingCase(resultLevelHeaders, "Referer", ref);
            }
        }
        String normPrimary = text(primaryUrl).trim();
        String rewrittenPrimary = normPrimary.isEmpty() ? "" : LocalProxy.rewrite(normPrimary);
        List<QualityCandidate> list = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        if (!normPrimary.isEmpty()) seenUrls.add(normPrimary);
        if (!rewrittenPrimary.isEmpty()) seenUrls.add(rewrittenPrimary);
        for (int i = 0; i < qualities.length(); i++) {
            JSONObject q = qualities.optJSONObject(i);
            if (q == null) continue;
            String rawUrl = q.optString("url", "").trim();
            if (rawUrl.isEmpty()) continue;
            Map<String, String> inlineHeaders = new LinkedHashMap<>();
            String cleanUrl = MediaOptions.stripInlineHeaders(rawUrl, inlineHeaders).trim();
            if (cleanUrl.isEmpty() || !seenUrls.add(cleanUrl)) continue;
            Map<String, String> candHeaders = new LinkedHashMap<>();
            if (site != null) {
                candHeaders.putAll(Cms.inheritedHeaders(site.api, cleanUrl, site.headers));
            }
            if (original != null) {
                Cms.mergeHeaders(
                        candHeaders,
                        Cms.inheritedHeaders(original.url, cleanUrl, original.headers));
            }
            for (Map.Entry<String, String> e : resultLevelHeaders.entrySet()) {
                putHeaderReplacingCase(candHeaders, e.getKey(), e.getValue());
            }
            JSONObject qh = q.optJSONObject("headers");
            if (qh != null) {
                Iterator<String> keys = qh.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    String v = qh.optString(k, "").trim();
                    if (!k.trim().isEmpty() && !v.isEmpty()) {
                        putHeaderReplacingCase(candHeaders, k.trim(), v);
                    }
                }
            }
            for (Map.Entry<String, String> e : inlineHeaders.entrySet()) {
                putHeaderReplacingCase(candHeaders, e.getKey(), e.getValue());
            }
            String qMime = q.optString("mimeType", "").trim();
            list.add(
                    new QualityCandidate(
                            q.optString("name", "备用线路 " + (list.size() + 1)),
                            cleanUrl,
                            candHeaders,
                            qMime));
        }
        return list;
    }

    private static void putHeaderReplacingCase(Map<String, String> map, String key, String value) {
        if (map == null || key == null || value == null) return;
        Iterator<String> it = map.keySet().iterator();
        while (it.hasNext()) {
            if (key.equalsIgnoreCase(it.next())) {
                it.remove();
            }
        }
        map.put(key, value);
    }

    private void work(Run run) throws Exception {
        Task t = run.task;
        resolve(run);
        String primaryUrl;
        String primaryMime;
        String emptyReason;
        Map<String, String> primaryHeaders = new LinkedHashMap<>();
        List<QualityCandidate> fallbacks = new ArrayList<>();
        synchronized (this) {
            primaryUrl = t.url;
            primaryMime = t.mime;
            emptyReason = t.resolveError;
            primaryHeaders.putAll(t.headers);
            fallbacks.addAll(t.fallbackCandidates);
        }
        if (primaryUrl.isEmpty()) {
            throw new DownloadException(
                    emptyReason != null && !emptyReason.isEmpty() ? emptyReason : "来源没有返回播放地址");
        }
        try {
            transferCandidate(run, primaryUrl, primaryHeaders, primaryMime);
        } catch (Exception primaryErr) {
            if (stopped(run) || fallbacks.isEmpty() || !canFallbackToNextQuality(t, primaryErr)) {
                throw primaryErr;
            }
            for (int i = 0; i < fallbacks.size(); i++) {
                check(run);
                QualityCandidate alt = fallbacks.get(i);
                resetBeforeQualityFallback(run, t);
                try {
                    String altMime = alt.mime.isEmpty() ? primaryMime : alt.mime;
                    transferCandidate(run, alt.url, alt.headers, altMime);
                    synchronized (this) {
                        t.url = alt.url;
                        t.headers.clear();
                        t.headers.putAll(alt.headers);
                        t.mime = altMime;
                        t.fallbackCandidates.clear();
                        for (int rem = i + 1; rem < fallbacks.size(); rem++) {
                            t.fallbackCandidates.add(fallbacks.get(rem));
                        }
                    }
                    return;
                } catch (Exception altErr) {
                    if (stopped(run)) throw altErr;
                    if (hasCommittedPartialProgress(t)) {
                        String altMime = alt.mime.isEmpty() ? primaryMime : alt.mime;
                        synchronized (this) {
                            t.url = alt.url;
                            t.headers.clear();
                            t.headers.putAll(alt.headers);
                            t.mime = altMime;
                            t.fallbackCandidates.clear();
                            for (int rem = i + 1; rem < fallbacks.size(); rem++) {
                                t.fallbackCandidates.add(fallbacks.get(rem));
                            }
                        }
                        throw altErr;
                    }
                }
            }
            throw primaryErr;
        }
    }

    private void transferCandidate(
            Run run, String rawAddress, Map<String, String> candidateHeaders, String candidateMime)
            throws Exception {
        Task t = run.task;
        String address = text(rawAddress).trim();
        run.headers.clear();
        if (candidateHeaders != null) {
            run.headers.putAll(candidateHeaders);
        }
        if (address.isEmpty()) throw new DownloadException("来源没有返回播放地址");
        if (address.startsWith("magnet:")) throw new DownloadException("磁力链接暂不支持下载");
        Cms.ImageRequest suffix = Cms.imageRequest(address);
        if (!suffix.headers.isEmpty()) {
            address = suffix.url;
            run.headers.putAll(suffix.headers);
        }
        address = LocalProxy.rewrite(address);
        run.credentialOrigin = address;
        if (!Cms.isHttp(address)) throw new DownloadException("该剧集不是 HTTP(S) 直链，暂不支持下载");
        String effectiveMime = text(candidateMime);
        if (HLS_MIME.equals(effectiveMime) || address.toLowerCase(Locale.ROOT).contains(".m3u8")) {
            downloadHls(run, address);
        } else {
            downloadDirect(run, address);
        }
    }

    private boolean hasCommittedPartialProgress(Task t) {
        if (t == null) return false;
        if (t.segments > 0) return true;
        try {
            File part = workFile(t, ".part");
            if (part.isFile() && part.length() > 0) return true;
            File partsDir = workFile(t, ".parts");
            File[] children = partsDir.isDirectory() ? partsDir.listFiles() : null;
            if (children != null) {
                for (File child : children) {
                    if (child == null || !child.isFile() || child.length() <= 0L) continue;
                    String name = child.getName().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".tmp")) continue;
                    if (name.equals("init.mp4")
                            || name.endsWith("_init.mp4")
                            || name.matches("[va]_init_[0-9]+\\.mp4")) continue;
                    return true;
                }
            }
            return false;
        } catch (Exception ignored) {
            return t.bytes > 0;
        }
    }

    private boolean canFallbackToNextQuality(Task t, Throwable err) {
        if (hasCommittedPartialProgress(t)) return false;
        if (err instanceof OutOfMemoryError) return false;
        if (err instanceof DownloadException && "存储空间不足，请清理后重试".equals(err.getMessage())) {
            return false;
        }
        return true;
    }

    private void resetBeforeQualityFallback(Run run, Task t) {
        try {
            File part = workFile(t, ".part");
            if (part.isFile() && part.length() == 0L) {
                part.delete();
            }
            File meta = workFile(t, ".part.meta");
            if (meta.exists()) meta.delete();
            File metaTmp = workFile(t, ".part.meta.tmp");
            if (metaTmp.exists()) metaTmp.delete();
            File partsDir = workFile(t, ".parts");
            if (partsDir.exists()) deleteTree(partsDir);
            File hlsTmp = workFile(t, ".hls.tmp");
            if (hlsTmp.exists()) deleteTree(hlsTmp);
        } catch (Exception ignored) {
        }
        if (run != null) {
            synchronized (run.keys) {
                run.keys.clear();
            }
        }
        if (t != null) {
            synchronized (t) {
                t.ext = "";
                t.bytes = 0L;
                t.total = -1L;
                t.segments = 0;
                t.segmentCount = 0;
            }
        }
    }

    /** Sources that need an extension engine are resolved right before downloading. */
    private void resolve(Run run) throws Exception {
        Task t = run.task;
        if (!t.resolve) return;
        String existingUrl;
        synchronized (this) {
            existingUrl = t.url;
        }
        if (!existingUrl.isEmpty()) return;
        MainActivity a = privateSpaceActive ? null : MainActivity.activeActivity;
        Cms.Site site =
                SourceController.findSiteForDownload(a, t.site, t.sourceOrigin, lookupLiveSite(t));
        if (a == null || site == null) {
            if (!t.url.isEmpty()) return;
            throw new DownloadException("无法解析播放地址：请打开应用并确认片源仍在配置中");
        }
        rememberLiveSite(site, t.sourceScope);
        Cms.Episode original = new Cms.Episode();
        original.name = t.episode;
        original.url = t.source;
        synchronized (this) {
            original.headers.putAll(t.headers);
        }
        String json;
        try {
            final Cms.Site resolvedSite = site;
            RequestScope scope = new RequestScope();
            run.scope = scope;
            json =
                    scope.call(
                            () ->
                                    SourceController.resolvePlayerForDownload(
                                            a, resolvedSite, t.line, t.source));
        } catch (Exception e) {
            if (stopped(run)) throw e;
            throw new TransientResolveException("解析播放地址失败：" + SourceController.message(e));
        } finally {
            run.scope = null;
        }
        JSONObject result = new JSONObject(json);
        if (result.optInt("parse", 0) != 0 || result.optInt("jx", 0) != 0) {
            throw new DownloadException("该剧集需要网页解析播放，暂不支持下载");
        }
        Cms.Episode resolved = MediaOptions.episode(site, original, result);
        String mime = MediaOptions.mime(resolved.media);
        List<QualityCandidate> fallbacks =
                extractFallbackQualities(site, original, result, resolved.media, resolved.url);
        String diagError = text(result.optString("_mmDownloadError", "")).trim();
        synchronized (this) {
            t.url = text(resolved.url);
            t.resolveError = t.url.isEmpty() ? diagError : "";
            t.headers.clear();
            t.headers.putAll(resolved.headers);
            t.mime = text(mime);
            t.fallbackCandidates.clear();
            t.fallbackCandidates.addAll(fallbacks);
        }
    }

    // ---------------------------------------------------------------------
    // Direct files (mp4 / mkv / flv ...) with Range resume
    // ---------------------------------------------------------------------

    private static final Pattern CONTENT_RANGE =
            Pattern.compile("(?i)bytes +([0-9]+)-([0-9]+)/([0-9]+)");

    /** Require an exact slice of a known representation, not merely an HTTP 206. */
    private static boolean validSlice(
            HttpURLConnection c, long start, long length, long expectedTotal) throws IOException {
        if (length <= 0) return false;
        return parseValidSliceLength(c, start, expectedTotal) == length;
    }

    /**
     * Validates an {@code HTTP 206 Partial Content} response whose {@code Content-Range} starts at
     * {@code expectedStart} within a known positive total representation length (matching {@code
     * expectedTotal} when {@code expectedTotal >= 0}), and whose {@code Content-Length} (when
     * present) matches {@code end - start + 1}. Returns the validated slice byte length, or {@code
     * -1} if invalid.
     */
    private static long parseValidSliceLength(
            HttpURLConnection c, long expectedStart, long expectedTotal) throws IOException {
        if (c.getResponseCode() != 206 || expectedStart < 0) return -1L;
        Matcher m = CONTENT_RANGE.matcher(text(c.getHeaderField("Content-Range")));
        if (!m.matches()) return -1L;
        long start = number(m.group(1));
        long end = number(m.group(2));
        long total = number(m.group(3));
        if (start != expectedStart || total <= 0 || end < start || end >= total) return -1L;
        if (expectedTotal >= 0 && total != expectedTotal) return -1L;
        long sliceLength = (end - start) + 1L;
        if (sliceLength <= 0) return -1L;
        String declared = c.getHeaderField("Content-Length");
        if (declared != null && number(declared) != sliceLength) return -1L;
        return sliceLength;
    }

    private static boolean matchesValidatorHeaders(
            Resume validator, HttpURLConnection c, String entryAddress) {
        if (validator == null || !validator.matches(c.getURL(), entryAddress)) return false;
        String respTag = text(c.getHeaderField("ETag"));
        if (!validator.tag.isEmpty()) {
            if (!validator.tag.equals(c.getHeaderField("ETag"))) return false;
        } else if (!respTag.isEmpty()) {
            return false;
        }
        String respLm = text(c.getHeaderField("Last-Modified"));
        return validator.lastModified.isEmpty()
                || respLm.isEmpty()
                || validator.lastModified.equals(respLm);
    }

    private static final class SliceOutcome {
        final boolean playlist;
        final long total;
        final Resume chunkValidator;

        SliceOutcome(boolean playlist, long total, Resume chunkValidator) {
            this.playlist = playlist;
            this.total = total;
            this.chunkValidator = chunkValidator;
        }
    }

    private static boolean strongTag(String tag) {
        return tag.length() <= 1024 && tag.matches("\"[!#-~]*\"");
    }

    private static String vendorOrOriginKey(URL url) {
        if (url == null) return "";
        String vendor = cloudVendorForHttpsUrl(url);
        if (!vendor.isEmpty()) return "cloud:" + vendor;
        String proto = text(url.getProtocol()).toLowerCase(Locale.ROOT);
        String host = text(url.getHost()).toLowerCase(Locale.ROOT);
        int port = url.getPort() >= 0 ? url.getPort() : url.getDefaultPort();
        return proto + "://" + host + ":" + port;
    }

    /** Bind persisted bytes to the exact final URL without writing signed URLs to the part directory. */
    private static final class Resume {
        final String urlId, entryUrlId, familyId, tag, lastModified;
        final long total;

        Resume(
                String urlId,
                String entryUrlId,
                String familyId,
                String tag,
                String lastModified,
                long total) {
            this.urlId = text(urlId);
            this.entryUrlId = text(entryUrlId);
            this.familyId = text(familyId);
            this.tag = text(tag);
            this.lastModified = lastModified == null ? "" : lastModified;
            this.total = total;
        }

        static Resume read(File meta, long offset) {
            if (offset <= 0 || !meta.isFile() || meta.length() > 8192) return null;
            try {
                JSONObject j = new JSONObject(readText(meta));
                String tag = j.optString("etag");
                String lastMod = j.optString("lastModified");
                String entryTarget = j.optString("entryTarget");
                String family = j.optString("family");
                long total = j.optLong("length", -1);
                if (strongTag(tag) && total > offset) {
                    return new Resume(
                            j.optString("target"), entryTarget, family, tag, lastMod, total);
                }
                if (tag.isEmpty() && j.optBoolean("noEtag", false) && total > offset) {
                    return new Resume(
                            j.optString("target"), entryTarget, family, "", lastMod, total);
                }
            } catch (Exception ignored) {
                // Legacy or interrupted sidecar: a full response is safer than guessing.
            }
            return null;
        }

        boolean matchesExactUrl(URL url) {
            return url != null && urlId.equals(fingerprint(url.toString()));
        }

        boolean matches(URL finalUrl, String entryAddress) {
            if (matchesExactUrl(finalUrl)) return true;
            if (finalUrl == null
                    || entryUrlId.isEmpty()
                    || familyId.isEmpty()
                    || entryAddress == null
                    || entryAddress.isEmpty()) {
                return false;
            }
            String entryCanon = canonicalizeMediaSource(entryAddress);
            if (entryCanon.isEmpty() || !entryUrlId.equals(fingerprint(entryCanon))) {
                return false;
            }
            String famKey = vendorOrOriginKey(finalUrl);
            return !famKey.isEmpty() && familyId.equals(fingerprint(famKey));
        }
    }

    private static boolean shouldRetryWithZeroRange(Run run, String address, int status) {
        if (status == 412 || status == 416) return true;
        if (status == 500 || status == 400) {
            return run == null || !run.zeroRangeProbeRejected.contains(address);
        }
        return false;
    }

    private static boolean isPermanentZeroRangeRejection(Throwable probeErr) {
        if (!(probeErr instanceof HttpStatusException)) return false;
        HttpStatusException hse = (HttpStatusException) probeErr;
        return hse.status == 400 || hse.status == 500 || !hse.retry();
    }

    private void downloadDirect(Run run, String address) throws Exception {
        Task t = run.task;
        File part = workFile(t, ".part");
        File meta = workFile(t, ".part.meta");
        long offset = part.isFile() ? part.length() : 0;
        Resume resume = Resume.read(meta, offset);
        HttpURLConnection c = null;
        SliceOutcome outcome;
        try {
            if (resume != null) {
                try {
                    c = open(run, address, "bytes=" + offset + "-", resume);
                    if (c.getResponseCode() == 206
                            && (!matchesValidatorHeaders(resume, c, address)
                                    || parseValidSliceLength(c, offset, resume.total) <= 0)) {
                        release(run, c);
                        c = null;
                    }
                } catch (HttpStatusException e) {
                    if (e.status != 416 && e.status != 412) throw e;
                }
            }
            if (c == null) {
                resume = null;
                offset = 0;
                try {
                    c = open(run, address, null);
                } catch (HttpStatusException e) {
                    if (!shouldRetryWithZeroRange(run, address, e.status)) throw e;
                    try {
                        c = open(run, address, "bytes=0-");
                    } catch (Exception probeErr) {
                        if ((e.status == 500 || e.status == 400)
                                && isPermanentZeroRangeRejection(probeErr)) {
                            run.zeroRangeProbeRejected.add(address);
                        }
                        throw probeErr;
                    }
                }
            }
            outcome = receiveSlice(run, c, part, meta, resume, offset, address);
        } finally {
            if (c != null) release(run, c);
        }
        check(run);
        if (outcome.playlist) {
            part.delete();
            meta.delete();
            downloadHls(run, address);
            return;
        }
        // Multi-chunk HTTP 206 continuation for netdisk / spider proxies that cap individual
        // responses to fixed byte windows (e.g. bytes 0-10485759/2018508800).
        while (outcome.total > 0 && part.length() < outcome.total) {
            check(run);
            long nextOffset = part.length();
            Resume stepValidator = Resume.read(meta, nextOffset);
            if (stepValidator == null) {
                stepValidator = outcome.chunkValidator;
            }
            if (stepValidator == null) {
                throw new IncompleteTransferException("下载分片缺少续传校验信息");
            }
            HttpURLConnection chunkConn = null;
            try {
                chunkConn = open(run, address, "bytes=" + nextOffset + "-", stepValidator);
                if (chunkConn.getResponseCode() != 206
                        || !matchesValidatorHeaders(stepValidator, chunkConn, address)
                        || parseValidSliceLength(chunkConn, nextOffset, outcome.total) <= 0) {
                    throw new IncompleteTransferException("服务器未返回后续视频分片");
                }
                outcome =
                        receiveSlice(
                                run, chunkConn, part, meta, stepValidator, nextOffset, address);
            } finally {
                if (chunkConn != null) release(run, chunkConn);
            }
            if (part.length() <= nextOffset) {
                throw new IncompleteTransferException("下载分片未推进，请稍后重试");
            }
        }
        if (part.length() == 0 || (outcome.total > 0 && part.length() != outcome.total)) {
            throw new IncompleteTransferException("下载不完整，请稍后重试");
        }
        File target = outputFile(t, t.ext.isEmpty() ? ".mp4" : t.ext);
        if (target.exists() && !target.delete()) throw new DownloadException("无法覆盖同名文件");
        if (!part.renameTo(target)) throw new DownloadException("无法保存下载文件");
        meta.delete();
        synchronized (t) {
            t.path = target.getAbsolutePath();
            t.bytes = target.length();
            t.total = t.bytes;
        }
    }

    private static String mediaType(HttpURLConnection c) throws DownloadException {
        String type = text(c.getContentType()).toLowerCase(Locale.ROOT);
        String encoding = text(c.getContentEncoding());
        if (!encoding.isEmpty() && !"identity".equalsIgnoreCase(encoding))
            throw new DownloadException("下载响应编码不受支持");
        if (type.contains("text/html")
                || type.contains("application/json")
                || type.contains("application/xhtml")
                || type.contains("multipart/byteranges"))
            throw new DownloadException("下载地址返回的是网页或数据接口，暂不支持下载");
        return type;
    }

    private static void requireSpace(File directory, long needed) throws DownloadException {
        long free = directory.getUsableSpace();
        if (free > 0 && free - 16 * MB < needed) throw new DownloadException("存储空间不足，请清理后重试");
    }

    /**
     * Streams a validated full ({@code 200}) or byte-range ({@code 206}) response slice into the
     * part file; flags {@code playlist = true} when the body is an HLS playlist.
     */
    private SliceOutcome receiveSlice(
            Run run,
            HttpURLConnection c,
            File part,
            File meta,
            Resume resume,
            long offset,
            String entryAddress)
            throws Exception {
        Task t = run.task;
        int status = c.getResponseCode();
        String type = mediaType(c);
        boolean append = resume != null && status == 206;
        long start;
        long total;
        long expectedSliceBytes;
        if (append) {
            start = offset;
            total = resume.total;
            expectedSliceBytes = parseValidSliceLength(c, offset, total);
            if (expectedSliceBytes <= 0) {
                throw new DownloadException("服务器未返回完整视频");
            }
        } else {
            start = 0;
            if (status == 200 && c.getHeaderField("Content-Range") == null) {
                total = number(c.getHeaderField("Content-Length"));
                if (total == 0 || (total < 0 && c.getHeaderField("Content-Length") != null)) {
                    throw new DownloadException("视频长度无效");
                }
                expectedSliceBytes = total;
            } else if (status == 206) {
                long sliceLen = parseValidSliceLength(c, 0L, -1L);
                if (sliceLen <= 0) {
                    throw new DownloadException("服务器未返回完整视频");
                }
                Matcher m = CONTENT_RANGE.matcher(text(c.getHeaderField("Content-Range")));
                if (!m.matches()) {
                    throw new DownloadException("服务器未返回完整视频");
                }
                total = number(m.group(3));
                if (total <= 0) {
                    throw new DownloadException("视频长度无效");
                }
                expectedSliceBytes = sliceLen;
            } else {
                throw new DownloadException("服务器未返回完整视频");
            }
        }
        if (type.contains("mpegurl")) return new SliceOutcome(true, -1L, null);
        if (t.ext.isEmpty()) {
            t.ext =
                    extensionWithFallbackHint(
                            c.getURL().getPath(),
                            type,
                            c.getHeaderField("Content-Disposition"),
                            t.episode);
        }
        synchronized (t) {
            t.bytes = start;
            t.total = total;
            t.segments = 0;
            t.segmentCount = 0;
        }
        String urlFingerprint = fingerprint(c.getURL().toString());
        String entryCanon = canonicalizeMediaSource(entryAddress);
        String entryFingerprint = entryCanon.isEmpty() ? "" : fingerprint(entryCanon);
        String familyKey = vendorOrOriginKey(c.getURL());
        String familyFingerprint = familyKey.isEmpty() ? "" : fingerprint(familyKey);
        String tag = text(c.getHeaderField("ETag"));
        String lastMod = text(c.getHeaderField("Last-Modified"));
        try (BufferedInputStream in = new BufferedInputStream(c.getInputStream(), 65536)) {
            if (start == 0 && isPlaylist(in)) return new SliceOutcome(true, -1L, null);
            File dir = part.getParentFile();
            long alreadyOnDisk = append ? part.length() : 0L;
            requireSpace(dir, Math.max(0L, total - alreadyOnDisk));
            // Invalidate the old validator before truncating. A crash must never tag old bytes as
            // new.
            if (!append && meta.exists() && !meta.delete()) throw new DownloadException("无法更新续传信息");
            try (OutputStream out =
                    new BufferedOutputStream(new FileOutputStream(part, append), 65536)) {
                if (!append && strongTag(tag) && total > 0) {
                    writeUtf8Atomic(
                            meta,
                            new JSONObject()
                                    .put("etag", tag)
                                    .put("target", urlFingerprint)
                                    .put("entryTarget", entryFingerprint)
                                    .put("family", familyFingerprint)
                                    .put("length", total)
                                    .toString());
                } else if (!append && tag.isEmpty() && total > 0) {
                    // Server sent no ETag at all (distinct from weak W/"..." ETags, which
                    // intentionally bypass Range resume); allow byte-offset continuation on
                    // transient socket drops when Content-Range total matches identically.
                    writeUtf8Atomic(
                            meta,
                            new JSONObject()
                                    .put("noEtag", true)
                                    .put("lastModified", lastMod)
                                    .put("target", urlFingerprint)
                                    .put("entryTarget", entryFingerprint)
                                    .put("family", familyFingerprint)
                                    .put("length", total)
                                    .toString());
                }
                copy(run, in, out, dir, expectedSliceBytes);
            }
        }
        long expectedLenAfterSlice = expectedSliceBytes > 0 ? (start + expectedSliceBytes) : -1L;
        if (part.length() == 0
                || (expectedLenAfterSlice > 0 && part.length() != expectedLenAfterSlice)) {
            throw new IncompleteTransferException("下载不完整，请稍后重试");
        }
        Resume chunkValidator =
                append
                        ? resume
                        : (total > 0
                                ? new Resume(
                                        urlFingerprint,
                                        entryFingerprint,
                                        familyFingerprint,
                                        tag,
                                        lastMod,
                                        total)
                                : null);
        return new SliceOutcome(false, total, chunkValidator);
    }

    private static boolean isPlaylist(BufferedInputStream in) throws IOException {
        in.mark(64);
        byte[] head = new byte[10];
        int count = 0;
        while (count < head.length) {
            int n = in.read(head, count, head.length - count);
            if (n < 0) break;
            count += n;
        }
        in.reset();
        String text = new String(head, 0, count, "ISO-8859-1").replace("\u00ef\u00bb\u00bf", "");
        return text.startsWith("#EXTM3U");
    }

    private void copy(Run run, InputStream in, OutputStream out, File dir, long remaining)
            throws IOException {
        long received = 0, nextCheck = 8 * MB;
        byte[] buffer = new byte[65536];
        int n;
        while ((n = in.read(buffer)) != -1) {
            check(run);
            received += n;
            if (remaining >= 0 && received > remaining) throw new DownloadException("下载超过预期长度");
            if (received >= nextCheck) {
                requireSpace(dir, n);
                nextCheck = received + 8 * MB;
            }
            out.write(buffer, 0, n);
            count(run.task, n);
        }
    }

    static String extension(String path, String type) {
        String lower = text(path).toLowerCase(Locale.ROOT);
        boolean known = lower.matches(".*\\.(" + VIDEO_EXT + ")$");
        if (known) return lower.substring(lower.lastIndexOf('.'));
        String cleanType = text(type).toLowerCase(Locale.ROOT);
        if (cleanType.contains("matroska")) return ".mkv";
        if (cleanType.contains("flv")) return ".flv";
        if (cleanType.contains("webm")) return ".webm";
        if (cleanType.contains("mp2t")) return ".ts";
        if (cleanType.contains("quicktime")) return ".mov";
        return ".mp4";
    }

    private static final Pattern VIDEO_EXT_TAIL =
            Pattern.compile("(?i).*\\.(" + VIDEO_EXT + ")(?:[\"'\\s)\\]….]*)$");

    static String extensionWithFallbackHint(
            String path, String type, String contentDisposition, String episodeHint) {
        String lowerPath = text(path).toLowerCase(Locale.ROOT);
        if (lowerPath.matches(".*\\.(" + VIDEO_EXT + ")$")) {
            return lowerPath.substring(lowerPath.lastIndexOf('.'));
        }
        String cleanType = text(type).toLowerCase(Locale.ROOT);
        if (cleanType.contains("matroska")
                || cleanType.contains("flv")
                || cleanType.contains("webm")
                || cleanType.contains("mp2t")
                || cleanType.contains("quicktime")
                || cleanType.contains("mp4")) {
            return extension(path, cleanType);
        }
        for (String hint : new String[] {contentDisposition, episodeHint}) {
            Matcher m = VIDEO_EXT_TAIL.matcher(text(hint).trim());
            if (m.matches()) {
                return "." + m.group(1).toLowerCase(Locale.ROOT);
            }
        }
        return ".mp4";
    }

    // ---------------------------------------------------------------------
    // HLS playlists
    // ---------------------------------------------------------------------

    private void downloadHls(Run run, String address) throws Exception {
        Task t = run.task;
        Media media = loadMedia(run, address);
        File parts = workFile(t, ".parts");
        if (!parts.isDirectory() && !parts.mkdirs()) {
            throw new DownloadException("无法创建下载缓存目录");
        }
        if (media.audioMedia != null) {
            downloadSeparatedHlsBundle(run, t, media, parts);
            return;
        }
        if (distinctInits(media).size() > 1 || hasDiscontinuity(media)) {
            downloadSingleTrackHlsBundle(run, t, media, parts);
            return;
        }
        int count = media.segments.size();
        int ready = 0;
        for (int i = 0; i < count; i++) {
            if (segmentFile(parts, i).isFile()) ready++;
        }
        synchronized (t) {
            t.segmentCount = count;
            t.segments = ready;
            t.bytes = 0;
            t.total = -1;
        }
        ExecutorService workers = Executors.newFixedThreadPool(SEGMENT_THREADS, THREADS);
        SegmentWindow jobs = new SegmentWindow();
        try {
            for (int i = 0; i < count; i++) {
                File target = segmentFile(parts, i);
                if (target.isFile()) continue;
                Segment segment = media.segments.get(i);
                Callable<Void> job =
                        () -> {
                            download(run, segment, target, true);
                            return null;
                        };
                jobs.add(workers.submit(job));
            }
            jobs.finish();
        } finally {
            stopWorkers(run, workers);
        }
        File init = null;
        if (media.init != null) {
            init = new File(parts, "init.mp4");
            if (!init.isFile()) download(run, media.init, init, false);
        }
        File output = outputFile(t, media.init != null ? ".mp4" : ".ts");
        File merging = new File(output.getPath() + ".tmp");
        requireSpace(parts, partsBytes(parts));
        try (OutputStream out = new FileOutputStream(merging)) {
            if (init != null) append(init, out);
            for (int i = 0; i < count; i++) {
                check(run);
                append(segmentFile(parts, i), out);
            }
        } catch (IOException e) {
            merging.delete();
            throw e;
        }
        if (output.exists() && !output.delete()) throw new DownloadException("无法覆盖同名文件");
        if (!merging.renameTo(output)) throw new DownloadException("无法保存合并后的视频文件");
        deleteTree(parts);
        synchronized (t) {
            t.path = output.getAbsolutePath();
            t.bytes = output.length();
            t.total = t.bytes;
        }
    }

    private static List<Segment> distinctInits(Media media) {
        if (media == null) return java.util.Collections.emptyList();
        if (!media.initSegments.isEmpty()) return media.initSegments;
        if (media.init != null) return java.util.Collections.singletonList(media.init);
        return java.util.Collections.emptyList();
    }

    private static String localInitFileName(String prefix, int index, int totalCount) {
        if (totalCount <= 1) return prefix + "_init.mp4";
        return prefix + "_init_" + index + ".mp4";
    }

    private static String initDedupKey(Segment init) {
        if (init == null) return "";
        return text(init.uri)
                + "|"
                + init.offset
                + "|"
                + init.length
                + "|"
                + text(init.key)
                + "|"
                + (init.iv == null ? "" : java.util.Arrays.toString(init.iv));
    }

    static boolean hasDiscontinuity(Media media) {
        if (media == null || media.segments == null) return false;
        for (Segment seg : media.segments) {
            if (seg != null && seg.discontinuity) return true;
        }
        return false;
    }

    /**
     * Locates the first MPEG-TS sync byte ({@code 0x47} repeated at +188 and +376) when a segment
     * carries a disguised PNG/JPEG/GIF/garbage prefix. Returns {@code 0} when the payload is
     * already aligned or is not an MPEG-TS stream (e.g. fMP4).
     */
    static int findTsSyncOffset(byte[] data) {
        if (data == null || data.length < 377) return 0;
        if (data[0] == 0x47 && data[188] == 0x47 && data[376] == 0x47) return 0;
        int probeLimit = Math.min(data.length - 376, 4096);
        for (int i = 1; i < probeLimit; i++) {
            if (data[i] == 0x47 && data[i + 188] == 0x47 && data[i + 376] == 0x47) {
                return i;
            }
        }
        return 0;
    }

    /**
     * Strips any disguised image/junk header prepended to an MPEG-TS segment so concatenated or
     * offline-bundled TS segments never poison hardware MediaCodec decoders mid-playback.
     */
    static byte[] stripDisguisedTsPrefix(byte[] data) {
        int off = findTsSyncOffset(data);
        if (off <= 0 || off >= data.length) return data;
        byte[] clean = new byte[data.length - off];
        System.arraycopy(data, off, clean, 0, clean.length);
        return clean;
    }

    /**
     * Downloads single-track HLS streams that have multiple {@code #EXT-X-MAP} initialization
     * segments OR {@code #EXT-X-DISCONTINUITY} boundaries (both TS and fMP4) into an offline {@code
     * .hls/master.m3u8} bundle preserving every discontinuity and MAP boundary so hardware
     * MediaCodec resets cleanly instead of blue-screening or crashing mid-playback.
     */
    private void downloadSingleTrackHlsBundle(Run run, Task t, Media videoMedia, File parts)
            throws Exception {
        List<Segment> vInits = distinctInits(videoMedia);
        boolean vFmp4 = !vInits.isEmpty();
        int vCount = videoMedia.segments.size();
        int ready = 0;
        for (int i = 0; i < vCount; i++) {
            if (trackSegmentFile(parts, "v", i, vFmp4).isFile()) ready++;
        }
        synchronized (t) {
            t.segmentCount = vCount;
            t.segments = ready;
            t.bytes = 0;
            t.total = -1;
        }
        ExecutorService workers = Executors.newFixedThreadPool(SEGMENT_THREADS, THREADS);
        SegmentWindow jobs = new SegmentWindow();
        try {
            for (int idx = 0; idx < vInits.size(); idx++) {
                final Segment initSeg = vInits.get(idx);
                final File target = new File(parts, localInitFileName("v", idx, vInits.size()));
                if (!target.isFile()) {
                    jobs.add(
                            workers.submit(
                                    () -> {
                                        download(run, initSeg, target, false);
                                        return null;
                                    }));
                }
            }
            for (int i = 0; i < vCount; i++) {
                File target = trackSegmentFile(parts, "v", i, vFmp4);
                if (target.isFile()) continue;
                Segment seg = videoMedia.segments.get(i);
                jobs.add(
                        workers.submit(
                                () -> {
                                    download(run, seg, target, true);
                                    return null;
                                }));
            }
            jobs.finish();
        } finally {
            stopWorkers(run, workers);
        }
        check(run);
        long bundleBytes = 0;
        for (int idx = 0; idx < vInits.size(); idx++) {
            File vInit = new File(parts, localInitFileName("v", idx, vInits.size()));
            if (!vInit.isFile() || vInit.length() <= 0) {
                throw new DownloadException("视频初始化分片 #" + idx + " 缺失，无法完成离线合成");
            }
            bundleBytes += vInit.length();
        }
        for (int i = 0; i < vCount; i++) {
            File f = trackSegmentFile(parts, "v", i, vFmp4);
            if (!f.isFile() || f.length() <= 0) {
                throw new DownloadException("视频分片 #" + i + " 缺失或损坏");
            }
            bundleBytes += f.length();
        }
        File videoPlaylist = new File(parts, "video.m3u8");
        File masterPlaylist = new File(parts, "master.m3u8");
        String initFileName = vFmp4 ? localInitFileName("v", 0, vInits.size()) : null;
        writeUtf8Atomic(videoPlaylist, buildLocalMediaPlaylist(videoMedia, "v", initFileName));
        writeUtf8Atomic(masterPlaylist, buildLocalSingleTrackMasterPlaylist(videoMedia));
        bundleBytes += videoPlaylist.length() + masterPlaylist.length();

        File bundleDir = workFile(t, ".hls");
        if (bundleDir.exists()) deleteTree(bundleDir);
        if (!parts.renameTo(bundleDir)) {
            throw new DownloadException("无法保存离线 HLS 目录");
        }
        File finalMaster = new File(bundleDir, "master.m3u8");
        if (!finalMaster.isFile()) {
            throw new DownloadException("离线播放列表校验失败");
        }
        synchronized (t) {
            t.path = finalMaster.getAbsolutePath();
            t.bytes = bundleBytes;
            t.total = bundleBytes;
        }
    }

    /**
     * Downloads both video and separated audio HLS renditions with full segment-level resume,
     * decrypts any AES-128 segments, preserves every distinct {@code #EXT-X-MAP} per segment,
     * verifies every required track file, and atomically publishes a self-contained offline
     * {@code .hls/master.m3u8} bundle playable with zero network.
     */
    private void downloadSeparatedHlsBundle(Run run, Task t, Media videoMedia, File parts)
            throws Exception {
        Media audioMedia = videoMedia.audioMedia;
        if (audioMedia == null || audioMedia.segments.isEmpty()) {
            throw new DownloadException("独立音轨缺少有效分片，拒绝生成无声离线文件");
        }
        List<Segment> vInits = distinctInits(videoMedia);
        List<Segment> aInits = distinctInits(audioMedia);
        boolean vFmp4 = !vInits.isEmpty();
        boolean aFmp4 = !aInits.isEmpty();
        int vCount = videoMedia.segments.size();
        int aCount = audioMedia.segments.size();
        int totalCount = vCount + aCount;
        int ready = 0;
        for (int i = 0; i < vCount; i++) {
            if (trackSegmentFile(parts, "v", i, vFmp4).isFile()) ready++;
        }
        for (int i = 0; i < aCount; i++) {
            if (trackSegmentFile(parts, "a", i, aFmp4).isFile()) ready++;
        }
        synchronized (t) {
            t.segmentCount = totalCount;
            t.segments = ready;
            t.bytes = 0;
            t.total = -1;
        }

        ExecutorService workers = Executors.newFixedThreadPool(SEGMENT_THREADS, THREADS);
        SegmentWindow jobs = new SegmentWindow();
        try {
            for (int idx = 0; idx < vInits.size(); idx++) {
                final Segment initSeg = vInits.get(idx);
                final File vInit = new File(parts, localInitFileName("v", idx, vInits.size()));
                if (!vInit.isFile()) {
                    jobs.add(
                            workers.submit(
                                    () -> {
                                        download(run, initSeg, vInit, false);
                                        return null;
                                    }));
                }
            }
            for (int idx = 0; idx < aInits.size(); idx++) {
                final Segment initSeg = aInits.get(idx);
                final File aInit = new File(parts, localInitFileName("a", idx, aInits.size()));
                if (!aInit.isFile()) {
                    jobs.add(
                            workers.submit(
                                    () -> {
                                        download(run, initSeg, aInit, false);
                                        return null;
                                    }));
                }
            }
            for (int i = 0; i < vCount; i++) {
                File target = trackSegmentFile(parts, "v", i, vFmp4);
                if (target.isFile()) continue;
                Segment seg = videoMedia.segments.get(i);
                jobs.add(
                        workers.submit(
                                () -> {
                                    download(run, seg, target, true);
                                    return null;
                                }));
            }
            for (int i = 0; i < aCount; i++) {
                File target = trackSegmentFile(parts, "a", i, aFmp4);
                if (target.isFile()) continue;
                Segment seg = audioMedia.segments.get(i);
                jobs.add(
                        workers.submit(
                                () -> {
                                    download(run, seg, target, true);
                                    return null;
                                }));
            }
            jobs.finish();
        } finally {
            stopWorkers(run, workers);
        }

        check(run);
        // Verify every required video & audio segment and every init file exists and is non-empty.
        long bundleBytes = 0;
        for (int idx = 0; idx < vInits.size(); idx++) {
            File vInit = new File(parts, localInitFileName("v", idx, vInits.size()));
            if (!vInit.isFile() || vInit.length() <= 0) {
                throw new DownloadException("视频初始化分片 #" + idx + " 缺失，无法完成离线合成");
            }
            bundleBytes += vInit.length();
        }
        for (int idx = 0; idx < aInits.size(); idx++) {
            File aInit = new File(parts, localInitFileName("a", idx, aInits.size()));
            if (!aInit.isFile() || aInit.length() <= 0) {
                throw new DownloadException("音频初始化分片 #" + idx + " 缺失，拒绝生成无声离线文件");
            }
            bundleBytes += aInit.length();
        }
        for (int i = 0; i < vCount; i++) {
            File f = trackSegmentFile(parts, "v", i, vFmp4);
            if (!f.isFile() || f.length() <= 0) {
                throw new DownloadException("视频分片 #" + i + " 缺失或损坏");
            }
            bundleBytes += f.length();
        }
        for (int i = 0; i < aCount; i++) {
            File f = trackSegmentFile(parts, "a", i, aFmp4);
            if (!f.isFile() || f.length() <= 0) {
                throw new DownloadException("音轨分片 #" + i + " 缺失或损坏，拒绝生成无声离线文件");
            }
            bundleBytes += f.length();
        }

        File videoPlaylist = new File(parts, "video.m3u8");
        File audioPlaylist = new File(parts, "audio.m3u8");
        File masterPlaylist = new File(parts, "master.m3u8");
        writeUtf8Atomic(
                videoPlaylist,
                buildLocalMediaPlaylist(
                        videoMedia, "v", vFmp4 ? localInitFileName("v", 0, vInits.size()) : null));
        writeUtf8Atomic(
                audioPlaylist,
                buildLocalMediaPlaylist(
                        audioMedia, "a", aFmp4 ? localInitFileName("a", 0, aInits.size()) : null));
        writeUtf8Atomic(masterPlaylist, buildLocalMasterPlaylist(videoMedia));
        bundleBytes += videoPlaylist.length() + audioPlaylist.length() + masterPlaylist.length();

        File bundleDir = workFile(t, ".hls");
        if (bundleDir.exists()) deleteTree(bundleDir);
        if (!parts.renameTo(bundleDir)) {
            throw new DownloadException("无法保存离线多轨 HLS 目录");
        }
        File finalMaster = new File(bundleDir, "master.m3u8");
        if (!finalMaster.isFile()) {
            throw new DownloadException("离线播放列表校验失败");
        }
        synchronized (t) {
            t.path = finalMaster.getAbsolutePath();
            t.bytes = bundleBytes;
            t.total = bundleBytes;
        }
    }

    private static File trackSegmentFile(File parts, String prefix, int index, boolean fmp4) {
        String ext = fmp4 ? ".m4s" : ".ts";
        return new File(parts, String.format(Locale.ROOT, "%s_%06d%s", prefix, index, ext));
    }

    private static String buildLocalMediaPlaylist(Media media, String prefix, String initFile) {
        List<Segment> inits = distinctInits(media);
        boolean fmp4 = !inits.isEmpty() || initFile != null;
        java.util.IdentityHashMap<Segment, String> initNames = new java.util.IdentityHashMap<>();
        if (inits.size() == 1 && initFile != null) {
            initNames.put(inits.get(0), initFile);
        } else {
            for (int idx = 0; idx < inits.size(); idx++) {
                initNames.put(inits.get(idx), localInitFileName(prefix, idx, inits.size()));
            }
        }
        int targetDur = Math.max(1, (int) Math.ceil(media.targetDurationSec));
        for (Segment seg : media.segments) {
            int d = Math.max(1, (int) Math.ceil(seg.durationSec));
            if (d > targetDur) targetDur = d;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("#EXTM3U\n");
        sb.append("#EXT-X-VERSION:").append(fmp4 ? 7 : 3).append('\n');
        sb.append("#EXT-X-TARGETDURATION:").append(targetDur).append('\n');
        sb.append("#EXT-X-MEDIA-SEQUENCE:0\n");
        sb.append("#EXT-X-PLAYLIST-TYPE:VOD\n");
        String lastEmittedInit = null;
        for (int i = 0; i < media.segments.size(); i++) {
            Segment seg = media.segments.get(i);
            if (seg.discontinuity) {
                sb.append("#EXT-X-DISCONTINUITY\n");
            }
            String segInit =
                    seg.init != null
                            ? initNames.get(seg.init)
                            : (inits.isEmpty() ? initFile : null);
            if (segInit != null && (seg.discontinuity || !segInit.equals(lastEmittedInit))) {
                sb.append("#EXT-X-MAP:URI=\"").append(segInit).append("\"\n");
                lastEmittedInit = segInit;
            }
            double dur = seg.durationSec > 0 ? seg.durationSec : 4.0;
            sb.append(String.format(Locale.ROOT, "#EXTINF:%.3f,\n", dur));
            sb.append(String.format(Locale.ROOT, "%s_%06d%s\n", prefix, i, fmp4 ? ".m4s" : ".ts"));
        }
        sb.append("#EXT-X-ENDLIST\n");
        return sb.toString();
    }

    private static String buildLocalSingleTrackMasterPlaylist(Media videoMedia) {
        long bw =
                (videoMedia.variant != null && videoMedia.variant.bandwidth > 0)
                        ? videoMedia.variant.bandwidth
                        : 2_000_000L;
        StringBuilder sb = new StringBuilder();
        sb.append("#EXTM3U\n");
        sb.append("#EXT-X-VERSION:7\n");
        sb.append("#EXT-X-INDEPENDENT-SEGMENTS\n");
        sb.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(bw);
        if (videoMedia.variant != null && !videoMedia.variant.resolution.isEmpty()) {
            sb.append(",RESOLUTION=").append(videoMedia.variant.resolution);
        }
        if (videoMedia.variant != null && !videoMedia.variant.codecs.isEmpty()) {
            sb.append(",CODECS=\"").append(videoMedia.variant.codecs.replace("\"", "")).append('"');
        }
        sb.append('\n');
        sb.append("video.m3u8\n");
        return sb.toString();
    }

    private static String buildLocalMasterPlaylist(Media videoMedia) {
        AudioRendition aud = videoMedia.audioRendition;
        String audName =
                (aud != null && !aud.name.isEmpty()) ? aud.name.replace("\"", "") : "Audio";
        String audLang =
                (aud != null && !aud.language.isEmpty()) ? aud.language.replace("\"", "") : "";
        long bw =
                (videoMedia.variant != null && videoMedia.variant.bandwidth > 0)
                        ? videoMedia.variant.bandwidth
                        : 2_000_000L;
        StringBuilder sb = new StringBuilder();
        sb.append("#EXTM3U\n");
        sb.append("#EXT-X-VERSION:")
                .append(
                        (videoMedia.init != null
                                        || (videoMedia.audioMedia != null
                                                && videoMedia.audioMedia.init != null))
                                ? 7
                                : 3)
                .append('\n');
        sb.append("#EXT-X-INDEPENDENT-SEGMENTS\n");
        sb.append("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"").append(audName).append('"');
        if (!audLang.isEmpty()) {
            sb.append(",LANGUAGE=\"").append(audLang).append('"');
        }
        if (aud != null && !aud.channels.isEmpty()) {
            sb.append(",CHANNELS=\"").append(aud.channels.replace("\"", "")).append('"');
        }
        sb.append(",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio.m3u8\"\n");
        sb.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(bw);
        if (videoMedia.variant != null && !videoMedia.variant.resolution.isEmpty()) {
            sb.append(",RESOLUTION=").append(videoMedia.variant.resolution);
        }
        if (videoMedia.variant != null && !videoMedia.variant.codecs.isEmpty()) {
            sb.append(",CODECS=\"").append(videoMedia.variant.codecs.replace("\"", "")).append('"');
        }
        sb.append(",AUDIO=\"aud\"\n");
        sb.append("video.m3u8\n");
        return sb.toString();
    }

    private static void writeUtf8Atomic(File target, String content) throws IOException {
        File tmp = new File(target.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes("UTF-8"));
        }
        if (target.exists() && !target.delete()) {
            throw new DownloadException("无法更新离线播放列表");
        }
        if (!tmp.renameTo(target)) {
            throw new DownloadException("无法写入离线播放列表");
        }
    }

    private static void stopWorkers(Run run, ExecutorService workers) {
        workers.shutdownNow();
        if (workers.isTerminated()) return;
        abort(run);
        boolean interrupted = false;
        while (!workers.isTerminated()) {
            try {
                workers.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static final class SegmentWindow {
        private final java.util.ArrayDeque<Future<Void>> pending = new java.util.ArrayDeque<>();

        void add(Future<Void> next) throws Exception {
            pending.addLast(next);
            if (pending.size() >= SEGMENT_THREADS * 3) await(pending.removeFirst());
        }

        void finish() throws Exception {
            while (!pending.isEmpty()) await(pending.removeFirst());
        }
    }

    private static void await(Future<Void> job) throws Exception {
        try {
            job.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof OutOfMemoryError) throw new DownloadException("内存不足，分片过大");
            throw new DownloadException("分片下载失败");
        }
    }

    private static File segmentFile(File parts, int index) {
        return new File(parts, String.format(Locale.ROOT, "%06d.seg", index));
    }

    private static long partsBytes(File parts) {
        long bytes = 0;
        File[] files = parts.listFiles();
        if (files != null) for (File f : files) bytes += f.length();
        return bytes;
    }

    private static void append(File file, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        }
    }

    /**
     * Follows master playlists to the highest-bandwidth variant and its matching separated audio
     * rendition (if declared with a non-empty URI), then parses video and audio media playlists.
     */
    private Media loadMedia(Run run, String address) throws Exception {
        String url = address;
        VariantSelection selected = null;
        for (int depth = 0; depth < 5; depth++) {
            Fetched body = fetch(run, url, null, MAX_PLAYLIST);
            String text = new String(body.data, "UTF-8");
            if (!text.contains("#EXTM3U")) throw new DownloadException("播放列表格式无法识别");
            VariantSelection variant = selectBestVariant(text, body.url);
            if (variant == null) {
                Media videoMedia = parseMedia(text, body.url);
                videoMedia.variant = selected;
                if (selected != null && selected.audio != null && selected.audio.hasSeparateUri()) {
                    Fetched audioBody;
                    try {
                        audioBody = fetch(run, selected.audio.uri, null, MAX_PLAYLIST);
                    } catch (Exception e) {
                        throw new DownloadException("独立音轨列表下载失败：" + reason(e));
                    }
                    String audioText = new String(audioBody.data, "UTF-8");
                    if (!audioText.contains("#EXTM3U")) {
                        throw new DownloadException("独立音轨播放列表格式无法识别");
                    }
                    Media audioMedia;
                    try {
                        audioMedia = parseMedia(audioText, audioBody.url);
                    } catch (DownloadException de) {
                        throw new DownloadException("独立音轨不受支持：" + de.getMessage());
                    }
                    videoMedia.audioMedia = audioMedia;
                    videoMedia.audioRendition = selected.audio;
                }
                return videoMedia;
            }
            selected = variant;
            url = variant.videoUri;
        }
        throw new DownloadException("播放列表嵌套层级过多");
    }

    static String bestVariant(String text, String base) throws IOException {
        VariantSelection sel = selectBestVariant(text, base);
        return sel == null ? null : sel.videoUri;
    }

    /**
     * Parses an HLS master playlist, selects the highest-bandwidth video variant, and resolves its
     * {@code AUDIO} group against {@code #EXT-X-MEDIA:TYPE=AUDIO} tags:
     * <ul>
     *   <li>If the selected audio rendition has NO {@code URI}, audio is muxed inside the video
     *       variant ({@code audio == null}).
     *   <li>If the selected audio rendition has a {@code URI}, returns it for separated download.
     *   <li>If the variant references an {@code AUDIO} group with no matching audio rendition,
     *       throws {@link DownloadException} rather than silently producing a muted file.
     * </ul>
     */
    static VariantSelection selectBestVariant(String text, String base) throws IOException {
        String[] lines = text.split("\n");
        Map<String, List<AudioRendition>> audioGroups = new LinkedHashMap<>();
        for (String raw : lines) {
            String line = raw.trim();
            if (!line.startsWith("#EXT-X-MEDIA:")) continue;
            String type = text(attribute(line, "TYPE")).toUpperCase(Locale.ROOT);
            if (!"AUDIO".equals(type)) continue;
            String groupId = text(attribute(line, "GROUP-ID"));
            if (groupId.isEmpty()) continue;
            String rawUri = text(attribute(line, "URI"));
            String resolvedUri = rawUri.isEmpty() ? "" : absolute(base, rawUri);
            AudioRendition rendition =
                    new AudioRendition(
                            groupId,
                            text(attribute(line, "NAME")),
                            text(attribute(line, "LANGUAGE")),
                            resolvedUri,
                            "YES".equalsIgnoreCase(text(attribute(line, "DEFAULT"))),
                            "YES".equalsIgnoreCase(text(attribute(line, "AUTOSELECT"))),
                            text(attribute(line, "CHANNELS")));
            List<AudioRendition> group = audioGroups.get(groupId);
            if (group == null) {
                group = new ArrayList<>();
                audioGroups.put(groupId, group);
            }
            group.add(rendition);
        }

        long best = -1;
        String chosenUri = null;
        String chosenAudioGroup = "";
        String chosenCodecs = "";
        String chosenResolution = "";
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#EXT-X-STREAM-INF")) continue;
            long bandwidth = number(attribute(line, "BANDWIDTH"));
            String uri = null;
            for (int j = i + 1; j < lines.length; j++) {
                String next = lines[j].trim();
                if (next.isEmpty() || next.startsWith("#")) continue;
                uri = next;
                break;
            }
            if (uri != null && (chosenUri == null || bandwidth > best)) {
                best = bandwidth;
                chosenUri = absolute(base, uri);
                chosenAudioGroup = text(attribute(line, "AUDIO"));
                chosenCodecs = text(attribute(line, "CODECS"));
                chosenResolution = text(attribute(line, "RESOLUTION"));
            }
        }
        if (chosenUri == null) return null;

        AudioRendition chosenAudio = null;
        if (!chosenAudioGroup.isEmpty()) {
            List<AudioRendition> group = audioGroups.get(chosenAudioGroup);
            if (group == null || group.isEmpty()) {
                throw new DownloadException("播放列表声明了音轨组 " + chosenAudioGroup + "，但缺少对应音轨定义，无法离线下载");
            }
            AudioRendition picked = pickBestAudioRendition(group);
            // RFC 8216: missing URI means audio is embedded/muxed inside the video variant.
            if (picked != null && picked.hasSeparateUri()) {
                chosenAudio = picked;
            }
        }
        return new VariantSelection(
                chosenUri, chosenAudioGroup, chosenAudio, best, chosenCodecs, chosenResolution);
    }

    static AudioRendition pickBestAudioRendition(List<AudioRendition> renditions) {
        if (renditions == null || renditions.isEmpty()) return null;
        AudioRendition best = null;
        int bestScore = Integer.MIN_VALUE;
        for (AudioRendition r : renditions) {
            int score = 0;
            if (r.isDefault) score += 100;
            if (r.autoSelect) score += 40;
            String lang = r.language.toLowerCase(Locale.ROOT);
            if (lang.startsWith("zh") || lang.startsWith("cmn")) score += 10;
            else if (lang.startsWith("en")) score += 5;
            if (best == null || score > bestScore) {
                best = r;
                bestScore = score;
            }
        }
        return best;
    }

    private static Media parseMedia(String text, String base) throws IOException {
        Media out = new Media();
        long sequence = 0;
        String keyUri = null;
        byte[] keyIv = null;
        long pendingLength = -1;
        long pendingOffset = -1;
        long nextOffset = 0;
        double pendingDuration = 4.0;
        boolean pendingDiscontinuity = false;
        String lastUri = null;
        Segment activeInit = null;
        Map<String, Segment> initByKey = new LinkedHashMap<>();
        int index = 0;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-TARGETDURATION:")) {
                double td = parseDoubleSafe(line.substring(line.indexOf(':') + 1), 6.0);
                if (td > 0) out.targetDurationSec = td;
            } else if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                sequence = Math.max(0, number(line.substring(line.indexOf(':') + 1)));
            } else if (line.startsWith("#EXTINF:")) {
                String val = line.substring(line.indexOf(':') + 1);
                int comma = val.indexOf(',');
                if (comma >= 0) val = val.substring(0, comma);
                pendingDuration = parseDoubleSafe(val, 4.0);
            } else if (line.equals("#EXT-X-DISCONTINUITY")) {
                pendingDiscontinuity = true;
            } else if (line.startsWith("#EXT-X-KEY:")) {
                String method = text(attribute(line, "METHOD")).toUpperCase(Locale.ROOT);
                if (method.isEmpty() || method.equals("NONE")) {
                    keyUri = null;
                    keyIv = null;
                } else if (method.equals("AES-128")) {
                    String uri = attribute(line, "URI");
                    if (uri == null || uri.isEmpty()) {
                        throw new DownloadException("播放列表缺少解密密钥地址");
                    }
                    keyUri = absolute(base, uri);
                    String iv = attribute(line, "IV");
                    keyIv = iv == null ? null : hexIv(iv);
                } else {
                    throw new DownloadException("该视频使用 " + method + " 加密，暂不支持下载");
                }
            } else if (line.startsWith("#EXT-X-MAP:")) {
                String uri = attribute(line, "URI");
                if (uri == null || uri.isEmpty()) continue;
                Segment init = new Segment();
                init.uri = absolute(base, uri);
                long[] range = byteRange(attribute(line, "BYTERANGE"));
                if (range != null) {
                    init.length = range[0];
                    init.offset = Math.max(0, range[1]);
                }
                if (keyUri != null && keyIv != null) {
                    init.key = keyUri;
                    init.iv = keyIv;
                }
                String dedupKey = initDedupKey(init);
                Segment existing = initByKey.get(dedupKey);
                if (existing == null) {
                    initByKey.put(dedupKey, init);
                    existing = init;
                }
                activeInit = existing;
                if (out.init == null) {
                    out.init = existing;
                }
            } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                long[] range = byteRange(line.substring(line.indexOf(':') + 1));
                if (range != null) {
                    pendingLength = range[0];
                    pendingOffset = range[1];
                }
            } else if (!line.startsWith("#")) {
                Segment segment = new Segment();
                segment.uri = absolute(base, line);
                segment.durationSec = pendingDuration > 0 ? pendingDuration : 4.0;
                segment.discontinuity = pendingDiscontinuity;
                segment.init = activeInit;
                if (activeInit != null && !out.initSegments.contains(activeInit)) {
                    out.initSegments.add(activeInit);
                }
                pendingDuration = 4.0;
                pendingDiscontinuity = false;
                if (pendingLength >= 0) {
                    boolean same = segment.uri.equals(lastUri);
                    long start = pendingOffset >= 0 ? pendingOffset : (same ? nextOffset : 0);
                    segment.offset = start;
                    segment.length = pendingLength;
                    nextOffset = start + pendingLength;
                }
                lastUri = segment.uri;
                pendingLength = -1;
                pendingOffset = -1;
                if (keyUri != null) {
                    segment.key = keyUri;
                    segment.iv = keyIv != null ? keyIv : sequenceIv(sequence + index);
                }
                out.segments.add(segment);
                index++;
            }
        }
        if (out.segments.isEmpty()) throw new DownloadException("播放列表中没有可下载的分片");
        return out;
    }

    private static double parseDoubleSafe(String raw, double fallback) {
        if (raw == null) return fallback;
        try {
            double v = Double.parseDouble(raw.trim());
            return (!Double.isNaN(v) && !Double.isInfinite(v) && v > 0) ? v : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /** Reads one attribute from an HLS tag such as {@code #EXT-X-KEY:METHOD=AES-128,URI="k"}. */
    static String attribute(String line, String name) {
        int colon = line.indexOf(':');
        if (colon < 0) return null;
        String list = line.substring(colon + 1);
        int i = 0;
        while (i < list.length()) {
            int eq = list.indexOf('=', i);
            if (eq < 0) return null;
            String key = list.substring(i, eq).trim();
            String value;
            int end;
            if (eq + 1 < list.length() && list.charAt(eq + 1) == '"') {
                int close = list.indexOf('"', eq + 2);
                if (close < 0) close = list.length();
                value = list.substring(eq + 2, close);
                end = list.indexOf(',', close);
            } else {
                end = list.indexOf(',', eq + 1);
                value = list.substring(eq + 1, end < 0 ? list.length() : end).trim();
            }
            if (key.equalsIgnoreCase(name)) return value;
            if (end < 0) return null;
            i = end + 1;
        }
        return null;
    }

    static long[] byteRange(String value) {
        if (value == null) return null;
        String[] parts = value.trim().split("@", 2);
        long length = number(parts[0]);
        long offset = parts.length > 1 ? number(parts[1]) : -1;
        return length < 0 ? null : new long[] {length, offset};
    }

    static byte[] sequenceIv(long sequence) {
        byte[] iv = new byte[16];
        for (int i = 0; i < 8; i++) iv[15 - i] = (byte) (sequence >>> (8 * i));
        return iv;
    }

    static byte[] hexIv(String value) throws DownloadException {
        String hex = value.trim();
        if (hex.startsWith("0x") || hex.startsWith("0X")) hex = hex.substring(2);
        if (hex.isEmpty() || hex.length() > 32) throw new DownloadException("加密参数 IV 格式无效");
        StringBuilder padded = new StringBuilder();
        for (int i = hex.length(); i < 32; i++) padded.append('0');
        padded.append(hex);
        byte[] iv = new byte[16];
        for (int i = 0; i < 16; i++) {
            int high = Character.digit(padded.charAt(i * 2), 16);
            int low = Character.digit(padded.charAt(i * 2 + 1), 16);
            if (high < 0 || low < 0) throw new DownloadException("加密参数 IV 格式无效");
            iv[i] = (byte) ((high << 4) | low);
        }
        return iv;
    }

    static String absolute(String base, String uri) throws IOException {
        return new URL(new URL(base), uri).toString();
    }

    /** Downloads, decrypts and stores one segment; a finished file means a finished segment. */
    private void download(Run run, Segment s, File target, boolean counted) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            check(run);
            try {
                String name = target.getName().toLowerCase(Locale.ROOT);
                boolean probe = counted && !name.endsWith(".m4s") && !name.endsWith(".mp4");
                File temp = new File(target.getPath() + ".tmp");
                try {
                    streamSegment(run, s, temp, probe);
                    check(run);
                    if (temp.length() <= 0) throw new DownloadException("分片内容为空");
                    if (!temp.renameTo(target)) throw new DownloadException("无法写入分片文件");
                } finally {
                    if (temp.exists()) temp.delete();
                }
                if (counted) {
                    synchronized (run.task) {
                        run.task.segments++;
                    }
                }
                return;
            } catch (Exception e) {
                if (stopped(run) || !retryable(e)) throw e;
                last = e;
            }
            if (attempt < 2) Thread.sleep(800L * (attempt + 1));
        }
        throw last;
    }

    private static boolean retryable(Exception e) {
        if (e instanceof DownloadException) return ((DownloadException) e).retry();
        return true;
    }

    private byte[] key(Run run, String uri) throws Exception {
        synchronized (run.keys) {
            byte[] cached = run.keys.get(uri);
            if (cached != null) return cached;
        }
        byte[] key = fetch(run, uri, null, 4096).data;
        if (key.length != 16) {
            throw new DownloadException("解密密钥无效（" + key.length + " 字节），暂不支持下载");
        }
        synchronized (run.keys) {
            run.keys.put(uri, key);
        }
        return key;
    }

    /** Only the possible TS prefix needs to be held in memory, even for AES-128 segments. */
    private static final class SegmentSink {
        private final OutputStream out;
        private byte[] prefix;
        private int used;

        SegmentSink(OutputStream out, boolean probe) {
            this.out = out;
            if (probe) prefix = new byte[4096 + 376];
        }

        void write(byte[] data, int length) throws IOException {
            int copied = 0;
            if (prefix != null) {
                copied = Math.min(length, prefix.length - used);
                System.arraycopy(data, 0, prefix, used, copied);
                used += copied;
                if (used == prefix.length) flushPrefix();
            }
            if (length > copied) out.write(data, copied, length - copied);
        }

        void flushPrefix() throws IOException {
            if (prefix == null) return;
            int offset = findTsSyncOffset(prefix);
            out.write(prefix, offset, used - offset);
            prefix = null;
        }
    }

    private void streamSegment(Run run, Segment s, File temp, boolean probe) throws Exception {
        if (s.length > MAX_SEGMENT
                || s.length == 0
                || s.offset > Long.MAX_VALUE - Math.max(0, s.length))
            throw new DownloadException("分片长度无效");
        Cipher cipher = null;
        if (s.key != null) {
            cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key(run, s.key), "AES"),
                    new IvParameterSpec(s.iv));
        }
        HttpURLConnection c = open(run, s.uri, s.range());
        try {
            String type = mediaType(c);
            if (type.contains("mpegurl")) throw new DownloadException("分片地址返回了播放列表");
            if (s.length > 0
                    ? !validSlice(c, Math.max(0, s.offset), s.length, -1)
                    : c.getResponseCode() != 200 || c.getHeaderField("Content-Range") != null)
                throw new DownloadException("分片范围不匹配");
            long expected = s.length > 0 ? s.length : number(c.getHeaderField("Content-Length"));
            if (expected > MAX_SEGMENT || expected == 0) throw new DownloadException("分片大小无效");
            requireSpace(temp.getParentFile(), Math.max(0, expected));
            try (InputStream in = c.getInputStream();
                    OutputStream out =
                            new BufferedOutputStream(new FileOutputStream(temp), 65536)) {
                SegmentSink sink = new SegmentSink(out, probe);
                byte[] raw = new byte[65536];
                byte[] decoded = cipher == null ? null : new byte[raw.length + 32];
                int read = 0, n;
                while ((n = in.read(raw)) != -1) {
                    check(run);
                    read += n;
                    if (read > MAX_SEGMENT || (expected > 0 && read > expected))
                        throw new DownloadException("分片超过大小限制");
                    if (cipher == null) sink.write(raw, n);
                    else sink.write(decoded, cipher.update(raw, 0, n, decoded));
                    count(run.task, n);
                }
                if (read == 0 || (expected > 0 && read != expected)) throw new IOException("分片不完整");
                if (cipher != null) sink.write(decoded, cipher.doFinal(decoded, 0));
                sink.flushPrefix();
            }
        } catch (GeneralSecurityException e) {
            throw new DownloadException("分片解密失败，密钥可能已失效");
        } finally {
            release(run, c);
        }
    }

    // ---------------------------------------------------------------------
    // HTTP helpers
    // ---------------------------------------------------------------------

    private Fetched fetch(Run run, String url, String range, int limit) throws Exception {
        HttpURLConnection c = open(run, url, range);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
            byte[] buffer = new byte[32768];
            int n;
            while ((n = in.read(buffer)) != -1) {
                check(run);
                if (out.size() + n > limit) throw new DownloadException("文件超过大小限制");
                out.write(buffer, 0, n);
                count(run.task, n);
            }
            Fetched result = new Fetched();
            result.data = out.toByteArray();
            result.url = c.getURL().toString();
            return result;
        } finally {
            release(run, c);
        }
    }

    static String normalizeDownloadHttpUrl(String rawAddress) throws Exception {
        return Cms.normalizeHttp(ProxyAddress.normalizeMediaHttpUrl(rawAddress));
    }

    private static boolean isHttpsStandardPortSubdomain(URL url, String dottedSuffix) {
        if (url == null || dottedSuffix == null) return false;
        if (!"https".equalsIgnoreCase(url.getProtocol())) return false;
        String userInfo = url.getUserInfo();
        if (userInfo != null && !userInfo.isEmpty()) return false;
        int port = url.getPort();
        if (port != -1 && port != 443) return false;
        String host = url.getHost();
        if (host == null) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.length() > dottedSuffix.length() && lower.endsWith(dottedSuffix);
    }

    private static String cloudVendorForHttpsUrl(URL url) {
        if (isHttpsStandardPortSubdomain(url, ".quark.cn")) return "quark";
        if (isHttpsStandardPortSubdomain(url, ".uc.cn")) return "uc";
        if (isHttpsStandardPortSubdomain(url, ".baidu.com")
                || isHttpsStandardPortSubdomain(url, ".baidupcs.com")) {
            return "baidu";
        }
        if (isHttpsStandardPortSubdomain(url, ".aliyundrive.com")
                || isHttpsStandardPortSubdomain(url, ".alipan.com")) {
            return "ali";
        }
        return "";
    }

    static boolean allowScopedCloudRedirectCookie(URL from, URL to) {
        String toVendor = cloudVendorForHttpsUrl(to);
        if (toVendor.isEmpty() || "ali".equals(toVendor)) return false;
        if (from != null && ProxyAddress.isLoopbackHost(from.getHost())) {
            return true;
        }
        return toVendor.equals(cloudVendorForHttpsUrl(from));
    }

    static String filterScopedCloudRedirectCookie(URL to, String rawCookie) {
        if (to == null || rawCookie == null || rawCookie.trim().isEmpty()) return "";
        String vendor = cloudVendorForHttpsUrl(to);
        if (vendor.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (String pair : rawCookie.split(";")) {
            String trimmed = pair.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String name = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            if (value.isEmpty()) continue;
            boolean allowed;
            if ("quark".equals(vendor)) {
                allowed = "__pus".equalsIgnoreCase(name) || "__puus".equalsIgnoreCase(name);
            } else if ("uc".equals(vendor)) {
                allowed =
                        "__pus".equalsIgnoreCase(name)
                                || "__puus".equalsIgnoreCase(name)
                                || "__pugs".equalsIgnoreCase(name);
            } else if ("baidu".equals(vendor)) {
                allowed =
                        "BDUSS".equalsIgnoreCase(name)
                                || "BDUSS_BFESS".equalsIgnoreCase(name)
                                || "STOKEN".equalsIgnoreCase(name);
            } else {
                allowed = false;
            }
            if (!allowed) continue;
            if (out.length() > 0) out.append("; ");
            out.append(name).append('=').append(value);
        }
        return out.toString();
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String targetKey) {
        if (headers == null || targetKey == null) return null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (targetKey.equalsIgnoreCase(e.getKey())) return e.getValue();
        }
        return null;
    }

    private static boolean containsHeaderIgnoreCase(Map<String, String> headers, String targetKey) {
        String val = findHeaderIgnoreCase(headers, targetKey);
        return val != null && !val.trim().isEmpty();
    }

    private HttpURLConnection open(Run run, String address, String range) throws Exception {
        return open(run, address, range, null);
    }

    private HttpURLConnection open(Run run, String address, String range, Resume resume)
            throws Exception {
        String normalizedOrigin =
                run.credentialOrigin == null || run.credentialOrigin.isEmpty()
                        ? null
                        : normalizeDownloadHttpUrl(run.credentialOrigin);
        URL next = new URL(normalizeDownloadHttpUrl(address));
        if (normalizedOrigin != null
                && normalizedOrigin.startsWith("https://")
                && !"https".equalsIgnoreCase(next.getProtocol())) {
            throw new DownloadException("拒绝将安全下载降级为 HTTP");
        }
        Map<String, String> activeHeaders =
                MediaRequestHeaders.forTarget(run.headers, normalizedOrigin, next.toString());
        for (int hop = 0; hop < 6; hop++) {
            check(run);
            HttpURLConnection c = ProxyAddress.openHttpConnection(next);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            Map<String, String> hopHeaders =
                    ProxyAddress.sanitizeLoopbackHeaders(next.getHost(), activeHeaders);
            if (!containsHeaderIgnoreCase(hopHeaders, "User-Agent")) {
                c.setRequestProperty("User-Agent", Cms.USER_AGENT);
            }
            c.setRequestProperty("Accept-Encoding", "identity");
            for (Map.Entry<String, String> e : hopHeaders.entrySet()) {
                if ("Range".equalsIgnoreCase(e.getKey())
                        || "If-Range".equalsIgnoreCase(e.getKey())
                        || "Accept-Encoding".equalsIgnoreCase(e.getKey())) continue;
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            if (range != null) {
                c.setRequestProperty("Range", range);
                if (resume != null
                        && (resume.matchesExactUrl(next)
                                || (!ProxyAddress.isLoopbackHost(next.getHost())
                                        && resume.matches(next, address)))) {
                    if (strongTag(resume.tag)) {
                        c.setRequestProperty("If-Range", resume.tag);
                    } else if (!resume.lastModified.isEmpty()) {
                        c.setRequestProperty("If-Range", resume.lastModified);
                    }
                }
            }
            synchronized (run.connections) {
                run.connections.add(c);
            }
            int status;
            try {
                status = c.getResponseCode();
            } catch (Exception e) {
                release(run, c);
                throw e;
            }
            if (status >= 300 && status < 400 && status != 304) {
                String location = c.getHeaderField("Location");
                release(run, c);
                if (location == null) throw new DownloadException("服务器重定向缺少目标地址");
                URL rawTarget = new URL(next, location.trim());
                if (!Cms.isHttp(rawTarget.toString())) throw new DownloadException("不支持的重定向地址");
                URL target = new URL(normalizeDownloadHttpUrl(rawTarget.toString()));
                if ("https".equalsIgnoreCase(next.getProtocol())
                        && !"https".equalsIgnoreCase(target.getProtocol())) {
                    throw new DownloadException("拒绝将安全下载降级为 HTTP");
                }
                String priorCookie = findHeaderIgnoreCase(activeHeaders, "Cookie");
                activeHeaders =
                        MediaRequestHeaders.forTarget(
                                activeHeaders, next.toString(), target.toString());
                if (priorCookie != null
                        && !priorCookie.isEmpty()
                        && !containsHeaderIgnoreCase(activeHeaders, "Cookie")
                        && allowScopedCloudRedirectCookie(next, target)) {
                    String scopedCookie = filterScopedCloudRedirectCookie(target, priorCookie);
                    if (!scopedCookie.isEmpty()) {
                        activeHeaders.put("Cookie", scopedCookie);
                    }
                }
                next = target;
                continue;
            }
            if (status < 200 || status >= 300) {
                release(run, c);
                throw new HttpStatusException(status);
            }
            return c;
        }
        throw new DownloadException("服务器重定向次数过多");
    }

    private static void release(Run run, HttpURLConnection c) {
        synchronized (run.connections) {
            run.connections.remove(c);
        }
        try {
            c.disconnect();
        } catch (Exception ignored) {
        }
    }

    private static void count(Task t, int n) {
        long now = SystemClock.elapsedRealtime();
        synchronized (t) {
            t.bytes += n;
            t.windowBytes += n;
            if (t.windowStart <= 0L) {
                t.windowStart = now;
            } else {
                long elapsed = now - t.windowStart;
                if (elapsed >= 500L) {
                    t.speed = elapsed > 5000L ? 0L : (t.windowBytes * 1000L / elapsed);
                    t.windowBytes = 0L;
                    t.windowStart = now;
                }
            }
        }
        notifyProgressThrottled(now);
    }

    static long number(String value) {
        if (value == null) return -1;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String size(long bytes) {
        if (bytes < 1024) return Math.max(0, bytes) + " B";
        if (bytes < MB) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        if (bytes < GB) return String.format(Locale.ROOT, "%.1f MB", bytes / (double) MB);
        return String.format(Locale.ROOT, "%.2f GB", bytes / (double) GB);
    }

    // ---------------------------------------------------------------------
    // Storage
    // ---------------------------------------------------------------------

    File folder() throws IOException {
        if (explicitExternalDir != null) {
            if (!explicitExternalDir.isDirectory() && !explicitExternalDir.mkdirs()) {
                throw new DownloadException("无法创建下载目录");
            }
            return explicitExternalDir;
        }
        File dir = null;
        try {
            dir = app.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
        } catch (Exception e) {
            AppLog.w(TAG, "external files dir unavailable", e);
        }
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
            dir = new File(app.getFilesDir(), "downloads");
        }
        if (!dir.isDirectory() && !dir.mkdirs()) throw new DownloadException("无法创建下载目录");
        return dir;
    }

    private File workFile(Task t, String suffix) throws IOException {
        if (t.base.isEmpty()) t.base = new File(folder(), fileName(t)).getAbsolutePath();
        return new File(t.base + suffix);
    }

    private File outputFile(Task t, String ext) throws IOException {
        return workFile(t, ext);
    }

    static String fileName(Task t) {
        String name = (t.title + " " + t.episode).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        name = name.trim();
        if (name.length() > 60) name = name.substring(0, 60).trim();
        if (name.isEmpty() || name.startsWith(".")) name = "video" + name;
        return name + "_" + t.id;
    }

    private static void cleanup(Task t) {
        String base = t.base;
        if (!base.isEmpty()) {
            new File(base + ".part").delete();
            new File(base + ".part.meta").delete();
            new File(base + ".part.meta.tmp").delete();
            new File(base + ".ts.tmp").delete();
            new File(base + ".mp4.tmp").delete();
            deleteTree(new File(base + ".parts"));
            deleteTree(new File(base + ".hls"));
            deleteTree(new File(base + ".hls.tmp"));
        }
        if (!t.path.isEmpty()) {
            File target = new File(t.path);
            File parent = target.getParentFile();
            if ("master.m3u8".equals(target.getName())
                    && parent != null
                    && parent.getName().endsWith(".hls")) {
                deleteTree(parent);
            } else {
                target.delete();
            }
        }
    }

    static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        file.delete();
    }

    private void load() {
        List<Task> restart = new ArrayList<>();
        try {
            if (store.isFile()) {
                JSONArray items = new JSONArray(readText(store));
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null) continue;
                    Task t = Task.from(item);
                    if (t.id.isEmpty()) continue;
                    if (t.state == WAITING || t.state == RUNNING) restart.add(t);
                    tasks.add(t);
                }
            }
        } catch (Exception e) {
            AppLog.w(TAG, "load downloads failed", e);
        }
        for (Task t : restart) schedule(t);
    }

    private static String readText(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        }
    }

    private void save() {
        notifyStateMutation();
        saver.execute(this::write);
    }

    void flushSaved() {
        try {
            saver.submit(() -> {}).get();
        } catch (Exception ignored) {
        }
    }

    private void write() {
        String text;
        synchronized (this) {
            JSONArray items = new JSONArray();
            for (Task t : tasks) {
                try {
                    items.put(t.json());
                } catch (JSONException e) {
                    AppLog.w(TAG, "encode download failed", e);
                }
            }
            text = items.toString();
        }
        File temp = new File(store.getPath() + ".tmp");
        try {
            try (OutputStream out = new FileOutputStream(temp)) {
                out.write(text.getBytes("UTF-8"));
            }
            if (!temp.renameTo(store)) {
                if (!(store.exists() && store.delete() && temp.renameTo(store))) {
                    AppLog.i(TAG, "replace download list failed");
                }
            }
        } catch (IOException e) {
            AppLog.w(TAG, "save downloads failed", e);
        }
    }
}
