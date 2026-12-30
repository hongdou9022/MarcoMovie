package com.cloud.movie.tv;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;

/**
 * Pure-JVM TLS 1.2+ server for Marco Application Remote Protocol v1.0.
 *
 * <p>Implements pairing window (120s TTL, 5-failure circuit breaker, single pending approval,
 * SHA-256 ticket hash only), per-client 256-bit credential store (max 8 clients, SHA-256 hash only,
 * single-device and full revocation), single active control lease ({@code busy}), 64-entry FIFO
 * {@code commandId} dedup + monotonic uint64 {@code seq} high-water mark, 12 cmd/s sliding-window
 * rate limiter, {@code deadlineMs} enforcement, {@code ping}/{@code pong}, and 15s idle timeout.
 */
final class MarcoRemoteServer {
    interface CommandHandler {
        Map<String, Object> getStatePayload();

        Map<String, Object> execute(
                String cmdType, Map<String, Object> payload, long deadlineMonoMs);

        // The client identity is supplied by the authenticated TLS session.
        default Map<String, Object> executeForClient(
                String clientId, String cmdType, Map<String, Object> payload, long deadlineMonoMs) {
            return execute(cmdType, payload, deadlineMonoMs);
        }

        default void clientRevoked(String clientId) {}
    }

    interface ApprovalCallback {
        /**
         * Requests foreground TV user confirmation for pairing. Returns {@code true} if approved,
         * {@code false} if denied or timed out.
         */
        boolean requestApproval(String clientId, String clientName, int timeoutMs);
    }

    interface SessionListener {
        void onSessionStateChanged(boolean connected, String clientId, String clientName);

        void onPairWindowClosed(String reason);

        void onPairedClientsChanged(List<PairedClient> clients);
    }

    interface CredentialStore {
        List<PairedClient> loadPairedClients();

        Set<String> loadRevokedClientIds();

        void saveState(List<PairedClient> clients, Set<String> revokedClientIds);
    }

    static final class PairedClient {
        final String clientId;
        final String clientName;
        final String credentialSha256;
        final long pairedAtEpochSec;
        // Local only. A new grant can reuse both clientId and the same clock second.
        final String localPairId;

        PairedClient(
                String clientId,
                String clientName,
                String credentialSha256,
                long pairedAtEpochSec,
                String localPairId) {
            this.localPairId = localPairId;
            this.clientId = clientId;
            this.clientName = clientName;
            this.credentialSha256 = credentialSha256;
            this.pairedAtEpochSec = pairedAtEpochSec;
        }
    }

    static final class PairWindowInfo {
        final String ticket;
        final long expiresAtMonoMs;
        final String pairUri;

        PairWindowInfo(String ticket, long expiresAtMonoMs, String pairUri) {
            this.ticket = ticket;
            this.expiresAtMonoMs = expiresAtMonoMs;
            this.pairUri = pairUri;
        }
    }

    private static final class DedupEntry {
        final BigInteger seq;
        final String canonicalDigest;
        final Map<String, Object> cachedAck;

        DedupEntry(BigInteger seq, String canonicalDigest, Map<String, Object> cachedAck) {
            this.seq = seq;
            this.canonicalDigest = canonicalDigest;
            this.cachedAck = cachedAck;
        }
    }

    private static final class ActiveSession {
        final String sessionId;
        final long epoch;
        final String clientId;
        final String clientName;
        final PairedClient grant;
        final SSLSocket socket;
        final Object writeLock = new Object();
        final OutputStream out;
        volatile boolean closed;

        ActiveSession(
                String sessionId,
                long epoch,
                PairedClient grant,
                String clientName,
                SSLSocket socket,
                OutputStream out) {
            this.sessionId = sessionId;
            this.epoch = epoch;
            this.grant = grant;
            this.clientId = grant.clientId;
            this.clientName = clientName;
            this.socket = socket;
            this.out = out;
        }
    }

    static final class InMemoryCredentialStore implements CredentialStore {
        private List<PairedClient> clients = new ArrayList<PairedClient>();
        private Set<String> revoked = new HashSet<String>();

        @Override
        public synchronized List<PairedClient> loadPairedClients() {
            return new ArrayList<PairedClient>(clients);
        }

        @Override
        public synchronized Set<String> loadRevokedClientIds() {
            return new HashSet<String>(revoked);
        }

        @Override
        public synchronized void saveState(
                List<PairedClient> newClients, Set<String> revokedClientIds) {
            this.clients = new ArrayList<PairedClient>(newClients);
            this.revoked = new HashSet<String>(revokedClientIds);
        }
    }

    private final String deviceId;
    private final String targetApp;
    private final String appVersion;
    private final String platform;
    private final MarcoRemoteCert.Identity identity;
    private final CommandHandler handler;
    private final CredentialStore store;
    private final ApprovalCallback approvalCallback;
    private final SessionListener listener;
    private final int idleTimeoutMs;
    private final int heartbeatIntervalMs;
    private final int pairWindowMs;
    private final int approvalTimeoutMs;

    private final Object stateLock = new Object();
    private final Map<String, PairedClient> pairedClients =
            new LinkedHashMap<String, PairedClient>();
    private final Set<String> revokedClientIds = new HashSet<String>();

    private String activeTicketHash;
    private long pairWindowExpiresMonoMs;
    private int pairFailures;
    private boolean pairApprovalInFlight;

    private long epochCounter;
    private ActiveSession activeSession;

    private volatile boolean running;
    private SSLServerSocket serverSocket;
    private Thread acceptThread;
    private ExecutorService connPool;
    private volatile int boundPort;
    private volatile int businessFramesReceived;

    MarcoRemoteServer(
            String deviceId,
            String targetApp,
            String appVersion,
            String platform,
            MarcoRemoteCert.Identity identity,
            CommandHandler handler,
            CredentialStore store,
            ApprovalCallback approvalCallback,
            SessionListener listener,
            int idleTimeoutMs,
            int heartbeatIntervalMs,
            int pairWindowMs,
            int approvalTimeoutMs) {
        this.deviceId = deviceId;
        this.targetApp = targetApp;
        this.appVersion = appVersion;
        this.platform = platform;
        this.identity = identity;
        this.handler = handler;
        this.store = store != null ? store : new InMemoryCredentialStore();
        this.approvalCallback = approvalCallback;
        this.listener = listener;
        this.idleTimeoutMs =
                idleTimeoutMs > 0 ? idleTimeoutMs : MarcoRemoteCodec.DEFAULT_IDLE_TIMEOUT_MS;
        this.heartbeatIntervalMs =
                heartbeatIntervalMs > 0
                        ? heartbeatIntervalMs
                        : MarcoRemoteCodec.DEFAULT_HEARTBEAT_MS;
        this.pairWindowMs =
                pairWindowMs > 0 ? pairWindowMs : MarcoRemoteCodec.DEFAULT_PAIR_WINDOW_MS;
        this.approvalTimeoutMs = approvalTimeoutMs > 0 ? approvalTimeoutMs : 28000;

        synchronized (stateLock) {
            for (PairedClient c : this.store.loadPairedClients()) {
                if (pairedClients.size() < MarcoRemoteCodec.MAX_PAIRED_CLIENTS) {
                    pairedClients.put(c.clientId, c);
                }
            }
            revokedClientIds.addAll(this.store.loadRevokedClientIds());
        }
    }

    static long monotonicMs() {
        return System.nanoTime() / 1_000_000L;
    }

    void start(InetAddress bindAddress, int preferredPort) throws Exception {
        synchronized (stateLock) {
            if (running) return;
            SSLContext sslContext = MarcoRemoteCert.createServerSslContext(identity);
            SSLServerSocketFactory factory = sslContext.getServerSocketFactory();
            SSLServerSocket ss = (SSLServerSocket) factory.createServerSocket();
            ss.setReuseAddress(true);
            ss.setEnabledProtocols(MarcoRemoteCert.filterTls12Plus(ss.getSupportedProtocols()));
            try {
                ss.bind(new InetSocketAddress(bindAddress, preferredPort), 16);
            } catch (IOException busyPort) {
                if (preferredPort == 0) {
                    closeQuietly(ss);
                    throw busyPort;
                }
                ss.bind(new InetSocketAddress(bindAddress, 0), 16);
            }
            this.serverSocket = ss;
            this.boundPort = ss.getLocalPort();
            this.running = true;
            this.connPool =
                    Executors.newCachedThreadPool(
                            new ThreadFactory() {
                                private int idx = 1;

                                @Override
                                public Thread newThread(Runnable r) {
                                    Thread t = new Thread(r, "marco-remote-conn-" + (idx++));
                                    t.setDaemon(true);
                                    return t;
                                }
                            });
            this.acceptThread =
                    new Thread(
                            new Runnable() {
                                @Override
                                public void run() {
                                    acceptLoop();
                                }
                            },
                            "marco-remote-accept");
            this.acceptThread.setDaemon(true);
            this.acceptThread.start();
        }
    }

    void stop() {
        SSLServerSocket ss;
        ActiveSession session;
        ExecutorService pool;
        synchronized (stateLock) {
            running = false;
            activeTicketHash = null;
            pairWindowExpiresMonoMs = 0L;
            pairFailures = 0;
            pairApprovalInFlight = false;
            ss = serverSocket;
            serverSocket = null;
            session = activeSession;
            activeSession = null;
            pool = connPool;
            connPool = null;
            boundPort = 0;
        }
        if (session != null) {
            session.closed = true;
            closeQuietlyAsync(session.socket);
        }
        closeQuietly(ss);
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    boolean isRunning() {
        return running;
    }

    int getPort() {
        return boundPort;
    }

    String getDeviceId() {
        return deviceId;
    }

    String getFingerprintSha256() {
        return identity.fingerprintSha256;
    }

    int getBusinessFramesReceived() {
        return businessFramesReceived;
    }

    PairWindowInfo openPairWindow(String hostIp, boolean allowLoopback)
            throws MarcoRemoteCodec.ProtocolException {
        if (!running || boundPort <= 0) {
            throw new MarcoRemoteCodec.ProtocolException("unauthorized", "server not running");
        }
        String ticket = MarcoRemoteCodec.generateToken32b();
        String uri =
                MarcoRemoteCodec.buildPairingUri(
                        deviceId,
                        targetApp,
                        hostIp,
                        boundPort,
                        identity.fingerprintSha256,
                        ticket,
                        allowLoopback);
        long expiresAt = monotonicMs() + pairWindowMs;
        synchronized (stateLock) {
            activeTicketHash = MarcoRemoteCodec.sha256Hex(ticket);
            pairWindowExpiresMonoMs = expiresAt;
            pairFailures = 0;
            pairApprovalInFlight = false;
        }
        return new PairWindowInfo(ticket, expiresAt, uri);
    }

    void closePairWindow(String reason) {
        boolean wasOpen;
        synchronized (stateLock) {
            wasOpen = activeTicketHash != null;
            activeTicketHash = null;
            pairWindowExpiresMonoMs = 0L;
            pairFailures = 0;
            pairApprovalInFlight = false;
        }
        if (wasOpen && listener != null) {
            listener.onPairWindowClosed(reason != null ? reason : "closed");
        }
    }

    boolean isPairWindowOpen() {
        synchronized (stateLock) {
            if (activeTicketHash == null) return false;
            if (monotonicMs() > pairWindowExpiresMonoMs) {
                activeTicketHash = null;
                pairWindowExpiresMonoMs = 0L;
                return false;
            }
            return true;
        }
    }

    long getPairWindowRemainingMs() {
        synchronized (stateLock) {
            if (activeTicketHash == null) return 0L;
            long rem = pairWindowExpiresMonoMs - monotonicMs();
            if (rem <= 0L) {
                activeTicketHash = null;
                pairWindowExpiresMonoMs = 0L;
                return 0L;
            }
            return rem;
        }
    }

    List<PairedClient> listPairedClients() {
        synchronized (stateLock) {
            return new ArrayList<PairedClient>(pairedClients.values());
        }
    }

    String getActiveClientId() {
        synchronized (stateLock) {
            return activeSession != null ? activeSession.clientId : null;
        }
    }

    String getActiveClientName() {
        synchronized (stateLock) {
            return activeSession != null ? activeSession.clientName : null;
        }
    }

    boolean revokeClient(String clientId) {
        if (clientId == null) return false;
        ActiveSession toClose = null;
        List<PairedClient> snapshot;
        boolean removed;
        synchronized (stateLock) {
            removed = pairedClients.remove(clientId) != null;
            if (removed) {
                revokedClientIds.add(clientId);
                persistLocked();
            }
            if (activeSession != null && clientId.equals(activeSession.clientId)) {
                toClose = activeSession;
                activeSession = null;
            }
            snapshot = new ArrayList<PairedClient>(pairedClients.values());
        }
        if (toClose != null) {
            toClose.closed = true;
            closeQuietlyAsync(toClose.socket);
            if (listener != null) {
                listener.onSessionStateChanged(false, toClose.clientId, toClose.clientName);
            }
        }
        if (removed && listener != null) {
            listener.onPairedClientsChanged(snapshot);
        }
        return removed;
    }

    void revokeAllClients() {
        ActiveSession toClose;
        List<PairedClient> snapshot;
        synchronized (stateLock) {
            for (String cid : pairedClients.keySet()) {
                revokedClientIds.add(cid);
            }
            pairedClients.clear();
            persistLocked();
            toClose = activeSession;
            activeSession = null;
            snapshot = Collections.emptyList();
        }
        if (toClose != null) {
            toClose.closed = true;
            closeQuietlyAsync(toClose.socket);
            if (listener != null) {
                listener.onSessionStateChanged(false, toClose.clientId, toClose.clientName);
            }
        }
        if (listener != null) {
            listener.onPairedClientsChanged(snapshot);
        }
    }

    void dropActiveSession() {
        ActiveSession toClose;
        synchronized (stateLock) {
            toClose = activeSession;
            activeSession = null;
        }
        if (toClose != null) {
            toClose.closed = true;
            closeQuietlyAsync(toClose.socket);
            if (listener != null) {
                listener.onSessionStateChanged(false, toClose.clientId, toClose.clientName);
            }
        }
    }

    void pushStateUpdate() {
        final ActiveSession session;
        synchronized (stateLock) {
            session = activeSession;
        }
        if (session == null || session.closed) return;
        final Map<String, Object> statePayload = handler.getStatePayload();
        final Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
        frame.put("sessionId", session.sessionId);
        frame.put("epoch", Long.valueOf(session.epoch));
        frame.put("type", "state.update");
        frame.put("payload", statePayload);
        ExecutorService pool;
        synchronized (stateLock) {
            pool = connPool;
        }
        if (pool == null || pool.isShutdown()) return;
        try {
            pool.execute(
                    new Runnable() {
                        @Override
                        public void run() {
                            sendSessionFrameQuietly(session, frame);
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    private void persistLocked() {
        store.saveState(
                new ArrayList<PairedClient>(pairedClients.values()),
                new HashSet<String>(revokedClientIds));
    }

    private void acceptLoop() {
        while (running) {
            SSLServerSocket ss = serverSocket;
            if (ss == null) break;
            try {
                final SSLSocket client = (SSLSocket) ss.accept();
                ExecutorService pool = connPool;
                if (!running || pool == null) {
                    closeQuietly(client);
                    break;
                }
                pool.execute(
                        new Runnable() {
                            @Override
                            public void run() {
                                handleConnection(client);
                            }
                        });
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private void handleConnection(SSLSocket socket) {
        ActiveSession ownedSession = null;
        try {
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.setEnabledProtocols(
                    MarcoRemoteCert.filterTls12Plus(socket.getSupportedProtocols()));
            socket.setSoTimeout(Math.min(idleTimeoutMs, 10000));
            socket.startHandshake();

            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            Map<String, Object> first = MarcoRemoteCodec.readFrame(in);
            businessFramesReceived++;

            if (!isProtocolV1(first.get("v"))) {
                sendReject(out, "auth.rejected", "invalid_payload");
                return;
            }
            Object rawType = first.get("type");
            if (!(rawType instanceof String)) {
                sendReject(out, "auth.rejected", "invalid_payload");
                return;
            }
            String type = (String) rawType;
            if ("pair.request".equals(type)) {
                handlePairRequest(first, out);
                return;
            }
            if (!"auth.hello".equals(type)) {
                sendReject(out, "auth.rejected", "unauthorized");
                return;
            }

            ownedSession = handleAuthHello(first, socket, out);
            if (ownedSession == null) {
                return;
            }
            socket.setSoTimeout(idleTimeoutMs);
            runSessionLoop(ownedSession, in);
        } catch (EOFException ignored) {
            // Peer closed cleanly.
        } catch (SocketTimeoutException ignored) {
            // Idle timeout reached; release lease and close cleanly.
        } catch (SocketException ignored) {
            // Socket closed locally (revocation / stop / peer disconnect).
        } catch (MarcoRemoteCodec.ProtocolException ignored) {
            // Malformed frame / strict JSON violation; close immediately.
        } catch (IOException ignored) {
            // TLS handshake failure (e.g., client pin_mismatch) or network drop.
        } finally {
            if (ownedSession != null) {
                ownedSession.closed = true;
                boolean wasActive;
                synchronized (stateLock) {
                    wasActive = (activeSession == ownedSession);
                    if (wasActive) {
                        activeSession = null;
                    }
                }
                if (wasActive && listener != null) {
                    listener.onSessionStateChanged(
                            false, ownedSession.clientId, ownedSession.clientName);
                }
            }
            closeQuietly(socket);
        }
    }

    @SuppressWarnings("unchecked")
    private void handlePairRequest(Map<String, Object> frame, OutputStream out)
            throws IOException, MarcoRemoteCodec.ProtocolException {
        try {
            MarcoRemoteCodec.parseSeq(frame.get("seq"));
        } catch (MarcoRemoteCodec.ProtocolException e) {
            sendReject(out, "pair.rejected", "invalid_payload");
            return;
        }
        Object rawPayload = frame.get("payload");
        if (!(rawPayload instanceof Map)) {
            sendReject(out, "pair.rejected", "invalid_payload");
            return;
        }
        Map<String, Object> payload = (Map<String, Object>) rawPayload;
        Object rawTicket = payload.get("ticket");
        Object rawClientId = payload.get("clientId");
        String clientName = MarcoRemoteCodec.sanitizeClientName(payload.get("clientName"));
        if (!MarcoRemoteCodec.isValidToken32b(rawTicket)
                || !MarcoRemoteCodec.isValidUuid(rawClientId)
                || clientName == null) {
            sendReject(out, "pair.rejected", "invalid_payload");
            return;
        }
        String ticket = (String) rawTicket;
        String clientId = (String) rawClientId;
        String ticketHash = MarcoRemoteCodec.sha256Hex(ticket);

        String rejectCode = null;
        boolean closedByCircuit = false;
        synchronized (stateLock) {
            if (activeTicketHash == null) {
                rejectCode = "unauthorized";
            } else if (monotonicMs() > pairWindowExpiresMonoMs) {
                activeTicketHash = null;
                pairWindowExpiresMonoMs = 0L;
                rejectCode = "expired";
            } else if (pairApprovalInFlight) {
                rejectCode = "busy";
            } else if (!pairedClients.containsKey(clientId)
                    && pairedClients.size() >= MarcoRemoteCodec.MAX_PAIRED_CLIENTS) {
                rejectCode = "busy";
            } else if (!MarcoRemoteCodec.constantTimeEquals(activeTicketHash, ticketHash)) {
                pairFailures++;
                if (pairFailures >= MarcoRemoteCodec.MAX_PAIR_FAILURES) {
                    activeTicketHash = null;
                    pairWindowExpiresMonoMs = 0L;
                    closedByCircuit = true;
                    rejectCode = "rate_limited";
                } else {
                    rejectCode = "unauthorized";
                }
            } else {
                pairApprovalInFlight = true;
            }
        }
        if (closedByCircuit && listener != null) {
            listener.onPairWindowClosed("rate_limited");
        }
        if (rejectCode != null) {
            sendReject(out, "pair.rejected", rejectCode);
            return;
        }

        boolean approved = false;
        try {
            approved =
                    approvalCallback != null
                            && approvalCallback.requestApproval(
                                    clientId, clientName, approvalTimeoutMs);
        } catch (Throwable ignored) {
            approved = false;
        }

        String cred = null;
        long pairedAt = System.currentTimeMillis() / 1000L;
        List<PairedClient> updatedClients = null;
        String finalReject = null;
        boolean replaced = false;
        ActiveSession previous = null;
        synchronized (stateLock) {
            pairApprovalInFlight = false;
            if (!approved) {
                finalReject = "unauthorized";
            } else if (activeTicketHash == null
                    || !MarcoRemoteCodec.constantTimeEquals(activeTicketHash, ticketHash)) {
                finalReject = "expired";
            } else if (monotonicMs() > pairWindowExpiresMonoMs) {
                activeTicketHash = null;
                pairWindowExpiresMonoMs = 0L;
                finalReject = "expired";
            } else if (!pairedClients.containsKey(clientId)
                    && pairedClients.size() >= MarcoRemoteCodec.MAX_PAIRED_CLIENTS) {
                finalReject = "busy";
            } else {
                // Atomically consume one-time ticket and issue unique 256-bit clientCredential.
                activeTicketHash = null;
                pairWindowExpiresMonoMs = 0L;
                pairFailures = 0;
                cred = MarcoRemoteCodec.generateToken32b();
                String credHash = MarcoRemoteCodec.sha256Hex(cred);
                revokedClientIds.remove(clientId);
                PairedClient next =
                        new PairedClient(
                                clientId,
                                clientName,
                                credHash,
                                pairedAt,
                                MarcoRemoteCodec.randomHex128());
                replaced = pairedClients.put(clientId, next) != null;
                if (activeSession != null && clientId.equals(activeSession.clientId)) {
                    previous = activeSession;
                    previous.closed = true;
                    activeSession = null;
                }
                persistLocked();
                updatedClients = new ArrayList<PairedClient>(pairedClients.values());
            }
        }

        if (finalReject != null) {
            sendReject(out, "pair.rejected", finalReject);
            return;
        }

        // Retire the previous TV grant before the new phone can request a cloud link.
        if (previous != null) {
            closeQuietlyAsync(previous.socket);
            if (listener != null)
                listener.onSessionStateChanged(false, clientId, previous.clientName);
        }
        if (replaced) handler.clientRevoked(clientId);

        Map<String, Object> respPayload = new LinkedHashMap<String, Object>();
        respPayload.put("deviceId", deviceId);
        respPayload.put("clientId", clientId);
        respPayload.put("clientCredential", cred);
        respPayload.put("pairedAtEpochSec", Long.valueOf(pairedAt));

        Map<String, Object> resp = new LinkedHashMap<String, Object>();
        resp.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
        resp.put("type", "pair.approved");
        resp.put("payload", respPayload);
        MarcoRemoteCodec.writeFrame(out, resp);

        if (listener != null) {
            listener.onPairWindowClosed("approved");
            listener.onPairedClientsChanged(updatedClients);
        }
    }

    @SuppressWarnings("unchecked")
    private ActiveSession handleAuthHello(
            Map<String, Object> frame, SSLSocket socket, OutputStream out)
            throws IOException, MarcoRemoteCodec.ProtocolException {
        BigInteger seq;
        try {
            seq = MarcoRemoteCodec.parseSeq(frame.get("seq"));
        } catch (MarcoRemoteCodec.ProtocolException e) {
            sendReject(out, "auth.rejected", "invalid_payload");
            return null;
        }
        if (!BigInteger.ONE.equals(seq)) {
            sendReject(out, "auth.rejected", "invalid_payload");
            return null;
        }
        Object rawPayload = frame.get("payload");
        if (!(rawPayload instanceof Map)) {
            sendReject(out, "auth.rejected", "invalid_payload");
            return null;
        }
        Map<String, Object> payload = (Map<String, Object>) rawPayload;
        Object rawClientId = payload.get("clientId");
        Object rawCred = payload.get("clientCredential");
        String clientName = MarcoRemoteCodec.sanitizeClientName(payload.get("clientName"));
        Object rawPlatform = payload.get("clientPlatform");
        if (!MarcoRemoteCodec.isValidUuid(rawClientId)
                || !MarcoRemoteCodec.isValidToken32b(rawCred)
                || clientName == null
                || !(rawPlatform instanceof String)
                || !MarcoRemoteCodec.VALID_CLIENT_PLATFORMS.contains(rawPlatform)) {
            sendReject(out, "auth.rejected", "invalid_payload");
            return null;
        }

        String clientId = (String) rawClientId;
        String credHash = MarcoRemoteCodec.sha256Hex((String) rawCred);

        ActiveSession created = null;
        ActiveSession superseded = null;
        String rejectCode = null;
        synchronized (stateLock) {
            PairedClient stored = pairedClients.get(clientId);
            if (stored == null) {
                rejectCode =
                        revokedClientIds.contains(clientId) ? "credential_revoked" : "unauthorized";
            } else if (!MarcoRemoteCodec.constantTimeEquals(stored.credentialSha256, credHash)) {
                rejectCode = "unauthorized";
            } else if (activeSession != null
                    && !activeSession.closed
                    && !clientId.equals(activeSession.clientId)) {
                rejectCode = "busy";
            } else {
                if (activeSession != null && !activeSession.closed) {
                    superseded = activeSession;
                    superseded.closed = true;
                }
                epochCounter++;
                String sid = MarcoRemoteCodec.randomHex128();
                created = new ActiveSession(sid, epochCounter, stored, clientName, socket, out);
                activeSession = created;
            }
        }
        if (superseded != null) {
            closeQuietlyAsync(superseded.socket);
        }
        if (rejectCode != null) {
            sendReject(out, "auth.rejected", rejectCode);
            return null;
        }

        Map<String, Object> limits = new LinkedHashMap<String, Object>();
        limits.put("maxFrameBytes", Integer.valueOf(MarcoRemoteCodec.MAX_FRAME_BYTES));
        limits.put("maxTextUtf8Bytes", Integer.valueOf(MarcoRemoteCodec.MAX_TEXT_UTF8_BYTES));
        limits.put("maxInFlight", Integer.valueOf(MarcoRemoteCodec.MAX_IN_FLIGHT));
        limits.put("maxCommandsPerSec", Integer.valueOf(MarcoRemoteCodec.MAX_COMMANDS_PER_SEC));
        limits.put("dedupCacheSize", Integer.valueOf(MarcoRemoteCodec.DEDUP_CACHE_SIZE));

        Map<String, Object> helloPayload = new LinkedHashMap<String, Object>();
        helloPayload.put("deviceId", deviceId);
        helloPayload.put("targetApp", targetApp);
        helloPayload.put("appVersion", appVersion);
        helloPayload.put("platform", platform);
        helloPayload.put("heartbeatIntervalMs", Integer.valueOf(heartbeatIntervalMs));
        helloPayload.put("idleTimeoutMs", Integer.valueOf(idleTimeoutMs));
        helloPayload.put("limits", limits);

        Map<String, Object> helloAck = new LinkedHashMap<String, Object>();
        helloAck.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
        helloAck.put("sessionId", created.sessionId);
        helloAck.put("epoch", Long.valueOf(created.epoch));
        helloAck.put("type", "hello.ack");
        helloAck.put("payload", helloPayload);
        sendSessionFrame(created, helloAck);

        Map<String, Object> stateFrame = new LinkedHashMap<String, Object>();
        stateFrame.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
        stateFrame.put("sessionId", created.sessionId);
        stateFrame.put("epoch", Long.valueOf(created.epoch));
        stateFrame.put("type", "state.update");
        stateFrame.put("payload", handler.getStatePayload());
        sendSessionFrame(created, stateFrame);

        if (listener != null) {
            listener.onSessionStateChanged(true, created.clientId, created.clientName);
        }
        return created;
    }

    @SuppressWarnings("unchecked")
    private void runSessionLoop(ActiveSession session, InputStream in)
            throws IOException, MarcoRemoteCodec.ProtocolException {
        BigInteger highWaterSeq = BigInteger.ONE;
        Map<String, DedupEntry> dedupCache = new LinkedHashMap<String, DedupEntry>();
        Deque<Long> cmdTimestamps = new ArrayDeque<Long>();

        while (!session.closed && running) {
            Map<String, Object> frame = MarcoRemoteCodec.readFrame(in);
            businessFramesReceived++;
            long receivedMonoMs = monotonicMs();

            Object rawType = frame.get("type");
            String cmdType = rawType instanceof String ? (String) rawType : "";
            String rawSeqStr = frame.get("seq") instanceof String ? (String) frame.get("seq") : "";
            String rawCmdId =
                    frame.get("commandId") instanceof String ? (String) frame.get("commandId") : "";

            if (!isProtocolV1(frame.get("v"))
                    || !session.sessionId.equals(frame.get("sessionId"))
                    || !MarcoRemoteCodec.isExactInt(frame.get("epoch"))
                    || MarcoRemoteCodec.asLong(frame.get("epoch")) != session.epoch
                    || cmdType.isEmpty()
                    || !(frame.get("payload") instanceof Map)) {
                sendAck(session, rawSeqStr, rawCmdId, "rejected", "invalid_payload", null);
                continue;
            }

            BigInteger seq;
            try {
                seq = MarcoRemoteCodec.parseSeq(frame.get("seq"));
            } catch (MarcoRemoteCodec.ProtocolException e) {
                sendAck(session, rawSeqStr, rawCmdId, "rejected", "invalid_payload", null);
                continue;
            }
            Map<String, Object> payload = (Map<String, Object>) frame.get("payload");

            if ("ping".equals(cmdType)) {
                if (seq.compareTo(highWaterSeq) <= 0) {
                    sendAck(session, rawSeqStr, rawCmdId, "rejected", "replay", null);
                    continue;
                }
                Object clientMono = payload.get("clientMonoMs");
                if (!MarcoRemoteCodec.isExactInt(clientMono)
                        || MarcoRemoteCodec.asLong(clientMono) < 0L) {
                    sendAck(session, rawSeqStr, rawCmdId, "rejected", "invalid_payload", null);
                    continue;
                }
                highWaterSeq = seq;
                Map<String, Object> pongPayload = new LinkedHashMap<String, Object>();
                pongPayload.put("clientMonoMs", Long.valueOf(MarcoRemoteCodec.asLong(clientMono)));
                pongPayload.put("serverMonoMs", Long.valueOf(receivedMonoMs));
                Map<String, Object> pong = new LinkedHashMap<String, Object>();
                pong.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
                pong.put("sessionId", session.sessionId);
                pong.put("epoch", Long.valueOf(session.epoch));
                pong.put("type", "pong");
                pong.put("payload", pongPayload);
                sendSessionFrame(session, pong);
                continue;
            }

            if (!MarcoRemoteCodec.isValidUuid(frame.get("commandId"))) {
                sendAck(session, rawSeqStr, rawCmdId, "rejected", "invalid_payload", null);
                continue;
            }
            String commandId = (String) frame.get("commandId");

            int deadlineMs = MarcoRemoteCodec.DEFAULT_DEADLINE_MS;
            if (frame.containsKey("deadlineMs")) {
                Object dl = frame.get("deadlineMs");
                if (!MarcoRemoteCodec.isExactInt(dl)) {
                    sendAck(session, rawSeqStr, commandId, "rejected", "invalid_payload", null);
                    continue;
                }
                long dlVal = MarcoRemoteCodec.asLong(dl);
                if (dlVal < 1L || dlVal > MarcoRemoteCodec.MAX_DEADLINE_MS) {
                    sendAck(session, rawSeqStr, commandId, "rejected", "invalid_payload", null);
                    continue;
                }
                deadlineMs = (int) dlVal;
            }

            String digest = MarcoRemoteCodec.canonicalPayloadDigest(cmdType, payload);

            DedupEntry cached = dedupCache.get(commandId);
            if (cached != null) {
                if (!MarcoRemoteCodec.constantTimeEquals(cached.canonicalDigest, digest)) {
                    sendAck(session, rawSeqStr, commandId, "rejected", "conflict_id", null);
                } else if (!cached.seq.equals(seq)) {
                    sendAck(session, rawSeqStr, commandId, "rejected", "replay", null);
                } else {
                    sendSessionFrame(session, cached.cachedAck);
                }
                continue;
            }

            if (seq.compareTo(highWaterSeq) <= 0) {
                sendAck(session, rawSeqStr, commandId, "rejected", "replay", null);
                continue;
            }
            highWaterSeq = seq;

            // Sliding window rate limiter: max 12 non-ping commands per 1000ms.
            long windowStart = receivedMonoMs - 1000L;
            while (!cmdTimestamps.isEmpty()
                    && cmdTimestamps.peekFirst().longValue() <= windowStart) {
                cmdTimestamps.removeFirst();
            }
            if (cmdTimestamps.size() >= MarcoRemoteCodec.MAX_COMMANDS_PER_SEC) {
                Map<String, Object> ack =
                        buildAckFrame(
                                session, rawSeqStr, commandId, "rejected", "rate_limited", null);
                recordDedup(dedupCache, commandId, seq, digest, ack);
                sendSessionFrame(session, ack);
                continue;
            }
            cmdTimestamps.addLast(Long.valueOf(receivedMonoMs));

            if ("session.close".equals(cmdType)) {
                Object reason = payload.get("reason");
                if (!(reason instanceof String) || ((String) reason).length() > 64) {
                    Map<String, Object> ack =
                            buildAckFrame(
                                    session,
                                    rawSeqStr,
                                    commandId,
                                    "rejected",
                                    "invalid_payload",
                                    null);
                    recordDedup(dedupCache, commandId, seq, digest, ack);
                    sendSessionFrame(session, ack);
                    continue;
                }
                Map<String, Object> ack =
                        buildAckFrame(session, rawSeqStr, commandId, "applied", null, null);
                sendSessionFrame(session, ack);
                return;
            }

            // The same clientId may already have a different pairing or connection.
            synchronized (stateLock) {
                if (session.closed || activeSession != session) return;
            }

            long deadlineMonoMs = receivedMonoMs + deadlineMs;
            if (monotonicMs() > deadlineMonoMs) {
                Map<String, Object> ack =
                        buildAckFrame(session, rawSeqStr, commandId, "rejected", "expired", null);
                recordDedup(dedupCache, commandId, seq, digest, ack);
                sendSessionFrame(session, ack);
                continue;
            }

            Map<String, Object> execResult =
                    handler.executeForClient(session.clientId, cmdType, payload, deadlineMonoMs);
            if (!isClientStillAuthorized(session)) {
                if ("cloud.pair".equals(cmdType)) handler.clientRevoked(session.clientId);
                return;
            }
            Map<String, Object> ack = buildAckFromResult(session, rawSeqStr, commandId, execResult);
            recordDedup(dedupCache, commandId, seq, digest, ack);
            sendSessionFrame(session, ack);
        }
    }

    private boolean isClientStillAuthorized(ActiveSession session) {
        synchronized (stateLock) {
            return pairedClients.get(session.clientId) == session.grant;
        }
    }

    private static void recordDedup(
            Map<String, DedupEntry> cache,
            String commandId,
            BigInteger seq,
            String digest,
            Map<String, Object> ack) {
        cache.put(commandId, new DedupEntry(seq, digest, ack));
        if (cache.size() > MarcoRemoteCodec.DEDUP_CACHE_SIZE) {
            Iterator<String> it = cache.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    private Map<String, Object> buildAckFromResult(
            ActiveSession session,
            String seqStr,
            String commandId,
            Map<String, Object> execResult) {
        Map<String, Object> ackPayload = new LinkedHashMap<String, Object>();
        ackPayload.put("seq", seqStr);
        ackPayload.put("commandId", commandId);
        ackPayload.put("result", execResult.get("result"));
        ackPayload.put("errorCode", execResult.get("errorCode"));
        ackPayload.put("focusRevision", execResult.get("focusRevision"));
        ackPayload.put("layoutRevision", execResult.get("layoutRevision"));
        ackPayload.put("stateRevision", execResult.get("stateRevision"));
        Object data = execResult.get("data");
        ackPayload.put("data", data instanceof Map ? data : Collections.<String, Object>emptyMap());

        Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
        frame.put("sessionId", session.sessionId);
        frame.put("epoch", Long.valueOf(session.epoch));
        frame.put("type", "ack");
        frame.put("payload", ackPayload);
        return frame;
    }

    private Map<String, Object> buildAckFrame(
            ActiveSession session,
            String seqStr,
            String commandId,
            String result,
            String errorCode,
            Map<String, Object> data) {
        Map<String, Object> st = handler.getStatePayload();
        Map<String, Object> ackPayload = new LinkedHashMap<String, Object>();
        ackPayload.put("seq", seqStr);
        ackPayload.put("commandId", commandId);
        ackPayload.put("result", result);
        ackPayload.put("errorCode", errorCode);
        ackPayload.put("focusRevision", st.get("focusRevision"));
        ackPayload.put("layoutRevision", st.get("layoutRevision"));
        ackPayload.put("stateRevision", st.get("stateRevision"));
        ackPayload.put("data", data != null ? data : Collections.<String, Object>emptyMap());

        Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
        frame.put("sessionId", session.sessionId);
        frame.put("epoch", Long.valueOf(session.epoch));
        frame.put("type", "ack");
        frame.put("payload", ackPayload);
        return frame;
    }

    private void sendAck(
            ActiveSession session,
            String seqStr,
            String commandId,
            String result,
            String errorCode,
            Map<String, Object> data)
            throws IOException, MarcoRemoteCodec.ProtocolException {
        sendSessionFrame(
                session, buildAckFrame(session, seqStr, commandId, result, errorCode, data));
    }

    private static void sendSessionFrame(ActiveSession session, Map<String, Object> frame)
            throws IOException, MarcoRemoteCodec.ProtocolException {
        synchronized (session.writeLock) {
            MarcoRemoteCodec.writeFrame(session.out, frame);
        }
    }

    private static void sendSessionFrameQuietly(ActiveSession session, Map<String, Object> frame) {
        try {
            synchronized (session.writeLock) {
                if (!session.closed) {
                    MarcoRemoteCodec.writeFrame(session.out, frame);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void sendReject(OutputStream out, String type, String errorCode)
            throws IOException, MarcoRemoteCodec.ProtocolException {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("errorCode", errorCode);
        Map<String, Object> frame = new LinkedHashMap<String, Object>();
        frame.put("v", Integer.valueOf(MarcoRemoteCodec.PROTOCOL_VERSION));
        frame.put("type", type);
        frame.put("payload", payload);
        MarcoRemoteCodec.writeFrame(out, frame);
    }

    private static boolean isProtocolV1(Object v) {
        return MarcoRemoteCodec.isExactInt(v)
                && MarcoRemoteCodec.asLong(v) == MarcoRemoteCodec.PROTOCOL_VERSION;
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }

    private static void closeQuietlyAsync(final java.io.Closeable c) {
        if (c == null) return;
        Thread t =
                new Thread(
                        new Runnable() {
                            @Override
                            public void run() {
                                closeQuietly(c);
                            }
                        },
                        "marco-remote-close");
        t.setDaemon(true);
        t.start();
    }
}
