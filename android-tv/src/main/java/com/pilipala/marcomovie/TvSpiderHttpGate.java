// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded concurrency gate, epoch-aware session cancellation, and per-session isolated cookie store
 * for script/spider HTTP requests.
 *
 * <p>Prevents runaway multi-source search or script bursts from exhausting TV sockets/threads,
 * cancels stale session requests promptly when a config epoch advances or engine closes, and keeps
 * cookies strictly isolated per session with bounded memory.
 */
final class TvSpiderHttpGate {
    static final int DEFAULT_MAX_IN_FLIGHT = 16;
    static final int DEFAULT_MAX_PENDING = 64;

    static final TvSpiderHttpGate GLOBAL =
            new TvSpiderHttpGate(DEFAULT_MAX_IN_FLIGHT, DEFAULT_MAX_PENDING);

    private static final ExecutorService ABORT_EXECUTOR =
            Executors.newFixedThreadPool(
                    2,
                    r -> {
                        Thread t = new Thread(r, "marco-tv-http-gate-abort");
                        t.setDaemon(true);
                        return t;
                    });

    private final Object gateLock = new Object();
    private final int maxInFlight;
    private final int maxPending;
    private int inFlight;
    private int pending;
    private final AtomicLong activeEpoch = new AtomicLong(0L);
    private final Set<SessionScope> liveSessions = new LinkedHashSet<>();

    TvSpiderHttpGate(int maxInFlight, int maxPending) {
        this.maxInFlight = Math.max(1, maxInFlight);
        this.maxPending = Math.max(0, maxPending);
    }

    long currentEpoch() {
        return activeEpoch.get();
    }

    /**
     * Advances the process-wide epoch monotonically by 1 and cancels all sessions from older
     * epochs (safe across {@code Activity.recreate()} / Privacy Space transitions).
     */
    long advanceEpoch() {
        long next = activeEpoch.incrementAndGet();
        invalidateEpoch(next);
        return next;
    }

    /**
     * Advances the active epoch monotonically and cancels every live session from older epochs.
     */
    void invalidateEpoch(long newEpoch) {
        long prev = activeEpoch.get();
        while (newEpoch > prev) {
            if (activeEpoch.compareAndSet(prev, newEpoch)) break;
            prev = activeEpoch.get();
        }
        long effective = activeEpoch.get();
        List<SessionScope> stale = new ArrayList<>();
        synchronized (gateLock) {
            Iterator<SessionScope> it = liveSessions.iterator();
            while (it.hasNext()) {
                SessionScope s = it.next();
                if (s.epoch < effective) {
                    stale.add(s);
                    it.remove();
                }
            }
            gateLock.notifyAll();
        }
        for (SessionScope s : stale) {
            s.cancelAll();
        }
    }

    SessionScope newSession() {
        return newSession(activeEpoch.get());
    }

    SessionScope newSession(long epoch) {
        SessionScope scope = new SessionScope(this, epoch);
        synchronized (gateLock) {
            if (epoch < activeEpoch.get()) {
                scope.cancelled.set(true);
            } else {
                liveSessions.add(scope);
            }
        }
        return scope;
    }

    Permit acquire(SessionScope scope, long timeoutMs) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("来源网络请求已中断");
        }
        if (scope != null && scope.isCancelled()) {
            throw new InterruptedIOException("来源网络会话已取消");
        }
        long boundedWaitMs = Math.max(0L, timeoutMs);
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(boundedWaitMs);
        synchronized (gateLock) {
            if (inFlight < maxInFlight) {
                if (scope != null && scope.isCancelled()) {
                    throw new InterruptedIOException("来源网络会话已取消");
                }
                inFlight++;
                return new Permit();
            }
            if (pending >= maxPending) {
                throw new IOException("来源并发网络请求已达上限，请稍后重试");
            }
            pending++;
            try {
                while (inFlight >= maxInFlight) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException("来源网络请求已中断");
                    }
                    if (scope != null && scope.isCancelled()) {
                        throw new InterruptedIOException("来源网络会话已取消");
                    }
                    long remainingNs = deadlineNs - System.nanoTime();
                    if (remainingNs <= 0L) {
                        throw new IOException("等待来源网络并发槽位超时");
                    }
                    long waitMs =
                            Math.max(
                                    1L, Math.min(250L, TimeUnit.NANOSECONDS.toMillis(remainingNs)));
                    gateLock.wait(waitMs);
                }
                if (scope != null && scope.isCancelled()) {
                    throw new InterruptedIOException("来源网络会话已取消");
                }
                inFlight++;
                return new Permit();
            } finally {
                pending--;
            }
        }
    }

    int inFlightCount() {
        synchronized (gateLock) {
            return inFlight;
        }
    }

    int pendingCount() {
        synchronized (gateLock) {
            return pending;
        }
    }

    int liveSessionCount() {
        synchronized (gateLock) {
            return liveSessions.size();
        }
    }

    final class Permit implements AutoCloseable {
        private final AtomicBoolean released = new AtomicBoolean(false);

        @Override
        public void close() {
            if (!released.compareAndSet(false, true)) return;
            synchronized (gateLock) {
                if (inFlight > 0) inFlight--;
                gateLock.notifyAll();
            }
        }
    }

    static final class SessionScope {
        private final TvSpiderHttpGate gate;
        final long epoch;
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final Object hooksLock = new Object();
        private final Set<Runnable> abortHooks = new LinkedHashSet<>();
        private final SessionCookieStore cookieStore = new SessionCookieStore();

        SessionScope(TvSpiderHttpGate gate, long epoch) {
            this.gate = gate;
            this.epoch = epoch;
        }

        boolean isCancelled() {
            return cancelled.get() || gate.currentEpoch() > epoch;
        }

        SessionCookieStore cookies() {
            return cookieStore;
        }

        AutoCloseable registerAbortHook(final Runnable hook) {
            if (hook == null) return () -> {};
            boolean runNow = false;
            synchronized (hooksLock) {
                if (isCancelled()) {
                    runNow = true;
                } else {
                    abortHooks.add(hook);
                }
            }
            if (runNow) {
                safeRun(hook);
                return () -> {};
            }
            return () -> {
                synchronized (hooksLock) {
                    abortHooks.remove(hook);
                }
            };
        }

        void cancelAll() {
            cancelled.set(true);
            List<Runnable> hooks;
            synchronized (hooksLock) {
                hooks = new ArrayList<>(abortHooks);
                abortHooks.clear();
            }
            cookieStore.clear();
            synchronized (gate.gateLock) {
                gate.liveSessions.remove(this);
                gate.gateLock.notifyAll();
            }
            for (Runnable hook : hooks) {
                dispatchAbort(hook);
            }
        }

        private static void dispatchAbort(final Runnable r) {
            if (r == null) return;
            try {
                ABORT_EXECUTOR.execute(() -> safeRun(r));
            } catch (Throwable ignored) {
                safeRun(r);
            }
        }

        private static void safeRun(Runnable r) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Bounded, per-session in-memory HTTP cookie jar so cookies never leak across sites, configs,
     * or Privacy Space boundaries.
     */
    static final class SessionCookieStore {
        static final int MAX_TOTAL_COOKIES = 256;
        static final int MAX_PER_HOST = 64;

        private static final class CookieEntry {
            final String name;
            final String value;
            final String domain;
            final boolean hostOnly;
            final String path;
            final boolean secure;
            final long expiresAtMs; // <= 0 means session cookie

            CookieEntry(
                    String name,
                    String value,
                    String domain,
                    boolean hostOnly,
                    String path,
                    boolean secure,
                    long expiresAtMs) {
                this.name = name;
                this.value = value;
                this.domain = domain;
                this.hostOnly = hostOnly;
                this.path = path;
                this.secure = secure;
                this.expiresAtMs = expiresAtMs;
            }

            String key() {
                return domain + "|" + path + "|" + name;
            }

            boolean isExpired(long nowMs) {
                return expiresAtMs > 0L && nowMs >= expiresAtMs;
            }
        }

        private final Map<String, CookieEntry> entries = new LinkedHashMap<>(32, 0.75f, true);

        synchronized void storeResponseCookies(
                URI uri, Map<String, List<String>> responseHeaders, long nowMs) {
            if (uri == null || uri.getHost() == null || responseHeaders == null) return;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String defaultPath = defaultCookiePath(uri.getPath());
            for (Map.Entry<String, List<String>> h : responseHeaders.entrySet()) {
                if (h.getKey() == null || !"set-cookie".equalsIgnoreCase(h.getKey())) continue;
                List<String> values = h.getValue();
                if (values == null) continue;
                for (String raw : values) {
                    parseAndStore(host, defaultPath, raw, nowMs);
                }
            }
        }

        private void parseAndStore(String requestHost, String defaultPath, String raw, long nowMs) {
            if (raw == null || raw.trim().isEmpty()) return;
            String[] parts = raw.split(";");
            if (parts.length == 0) return;
            String pair = parts[0].trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) return;
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (name.isEmpty()) return;

            String domain = requestHost;
            boolean hostOnly = true;
            String path = defaultPath;
            boolean secure = false;
            long expiresAtMs = 0L;
            boolean deleteNow = false;

            for (int i = 1; i < parts.length; i++) {
                String attr = parts[i].trim();
                if (attr.isEmpty()) continue;
                int aEq = attr.indexOf('=');
                String attrName =
                        (aEq < 0 ? attr : attr.substring(0, aEq)).trim().toLowerCase(Locale.ROOT);
                String attrVal = aEq < 0 ? "" : attr.substring(aEq + 1).trim();
                if ("domain".equals(attrName) && !attrVal.isEmpty()) {
                    String normalized = attrVal.toLowerCase(Locale.ROOT);
                    while (normalized.startsWith(".")) normalized = normalized.substring(1);
                    if (!normalized.isEmpty() && domainMatches(requestHost, normalized)) {
                        domain = normalized;
                        hostOnly = false;
                    } else {
                        // Reject foreign-domain Set-Cookie injection.
                        return;
                    }
                } else if ("path".equals(attrName) && attrVal.startsWith("/")) {
                    path = attrVal;
                } else if ("secure".equals(attrName)) {
                    secure = true;
                } else if ("max-age".equals(attrName)) {
                    try {
                        long sec = Long.parseLong(attrVal);
                        if (sec <= 0L) {
                            deleteNow = true;
                            expiresAtMs = 0L;
                        } else {
                            // RFC 6265 §5.3: Max-Age takes precedence over Expires; clamp to
                            // avoid long overflow on extreme values.
                            deleteNow = false;
                            long clampedSec = Math.min(sec, 10L * 365L * 86400L);
                            expiresAtMs = nowMs + clampedSec * 1000L;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                } else if ("expires".equals(attrName) && expiresAtMs == 0L && !deleteNow) {
                    long parsed = parseHttpDate(attrVal);
                    if (parsed > 0L) {
                        if (parsed <= nowMs) deleteNow = true;
                        else expiresAtMs = parsed;
                    }
                }
            }

            CookieEntry candidate =
                    new CookieEntry(name, value, domain, hostOnly, path, secure, expiresAtMs);
            if (deleteNow) {
                entries.remove(candidate.key());
                return;
            }
            entries.put(candidate.key(), candidate);
            enforceCaps(domain, nowMs);
        }

        private void enforceCaps(String targetDomain, long nowMs) {
            Iterator<Map.Entry<String, CookieEntry>> it = entries.entrySet().iterator();
            int hostCount = 0;
            while (it.hasNext()) {
                CookieEntry e = it.next().getValue();
                if (e.isExpired(nowMs)) {
                    it.remove();
                } else if (e.domain.equals(targetDomain)) {
                    hostCount++;
                }
            }
            if (hostCount > MAX_PER_HOST) {
                Iterator<Map.Entry<String, CookieEntry>> hit = entries.entrySet().iterator();
                while (hostCount > MAX_PER_HOST && hit.hasNext()) {
                    if (hit.next().getValue().domain.equals(targetDomain)) {
                        hit.remove();
                        hostCount--;
                    }
                }
            }
            while (entries.size() > MAX_TOTAL_COOKIES) {
                Iterator<Map.Entry<String, CookieEntry>> oldest = entries.entrySet().iterator();
                if (!oldest.hasNext()) break;
                oldest.next();
                oldest.remove();
            }
        }

        synchronized String cookieHeaderFor(URI uri, long nowMs) {
            if (uri == null || uri.getHost() == null || entries.isEmpty()) return "";
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String reqPath = uri.getPath();
            if (reqPath == null || reqPath.isEmpty()) reqPath = "/";
            boolean isHttps = "https".equalsIgnoreCase(uri.getScheme());

            StringBuilder sb = new StringBuilder();
            Iterator<Map.Entry<String, CookieEntry>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                CookieEntry c = it.next().getValue();
                if (c.isExpired(nowMs)) {
                    it.remove();
                    continue;
                }
                if (c.secure && !isHttps) continue;
                boolean hostOk = c.hostOnly ? host.equals(c.domain) : domainMatches(host, c.domain);
                if (!hostOk) continue;
                if (!pathMatches(reqPath, c.path)) continue;
                if (sb.length() > 0) sb.append("; ");
                sb.append(c.name).append('=').append(c.value);
            }
            return sb.toString();
        }

        synchronized int size() {
            return entries.size();
        }

        synchronized void clear() {
            entries.clear();
        }

        private static String defaultCookiePath(String uriPath) {
            if (uriPath == null || !uriPath.startsWith("/")) return "/";
            int lastSlash = uriPath.lastIndexOf('/');
            return lastSlash <= 0 ? "/" : uriPath.substring(0, lastSlash);
        }

        private static boolean isIpLiteral(String host) {
            if (host == null || host.isEmpty()) return false;
            if (host.indexOf(':') >= 0) return true; // IPv6 literal
            boolean hasDot = false;
            for (int i = 0; i < host.length(); i++) {
                char c = host.charAt(i);
                if (c == '.') hasDot = true;
                else if (c < '0' || c > '9') return false;
            }
            return hasDot;
        }

        private static boolean isCommonPublicSuffix(String domain) {
            switch (domain) {
                case "com.cn":
                case "net.cn":
                case "org.cn":
                case "gov.cn":
                case "edu.cn":
                case "co.uk":
                case "org.uk":
                case "com.hk":
                case "com.tw":
                case "com.au":
                case "co.jp":
                case "co.kr":
                    return true;
                default:
                    return false;
            }
        }

        private static boolean domainMatches(String host, String domain) {
            if (host.equals(domain)) return true;
            if (isIpLiteral(host) || isIpLiteral(domain)) return false;
            if (domain.indexOf('.') < 0 || isCommonPublicSuffix(domain)) return false;
            return host.endsWith("." + domain);
        }

        private static boolean pathMatches(String reqPath, String cookiePath) {
            if (reqPath.equals(cookiePath)) return true;
            if (!reqPath.startsWith(cookiePath)) return false;
            return cookiePath.endsWith("/") || reqPath.charAt(cookiePath.length()) == '/';
        }

        private static long parseHttpDate(String raw) {
            if (raw == null || raw.isEmpty()) return 0L;
            String[] formats = {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE, dd-MMM-yyyy HH:mm:ss zzz",
                "EEE, dd MMM yyyy HH:mm:ss Z",
                "EEE MMM d HH:mm:ss yyyy"
            };
            for (String f : formats) {
                try {
                    SimpleDateFormat sdf = new SimpleDateFormat(f, Locale.US);
                    sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
                    Date parsed = sdf.parse(raw);
                    if (parsed != null) return parsed.getTime();
                } catch (ParseException ignored) {
                }
            }
            return 0L;
        }
    }

    static Map<String, List<String>> singletonHeader(String key, String value) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put(key, Collections.singletonList(value));
        return map;
    }
}
