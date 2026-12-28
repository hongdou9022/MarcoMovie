package com.cloud.movie.tv;

import java.io.Closeable;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/** A temporary, unpaired TLS endpoint for one website sign-in. No remote control privileges. */
final class TvLoginBridge implements Closeable {
    interface Starter {
        String start(String server) throws Exception;
    }

    private static final long LIFETIME_MS = 180_000;
    private final Starter starter;
    private final SSLServerSocket listener;
    private final String nonce = MarcoRemoteCodec.generateToken32b();
    private final String qr;
    private final long deadline;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean claimed = new AtomicBoolean();
    private final Set<SSLSocket> clients =
            Collections.newSetFromMap(new ConcurrentHashMap<SSLSocket, Boolean>());
    private final ScheduledThreadPoolExecutor timer =
            new ScheduledThreadPoolExecutor(1, r -> daemon(r, "tv-login-timeout"));
    private final ThreadPoolExecutor workers =
            new ThreadPoolExecutor(
                    0,
                    4,
                    5,
                    TimeUnit.SECONDS,
                    new SynchronousQueue<>(),
                    r -> daemon(r, "tv-login-client"));

    private static Thread daemon(Runnable work, String name) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        return thread;
    }

    static TvLoginBridge open(String host, Starter starter) throws Exception {
        return open(host, starter, false, LIFETIME_MS);
    }

    // Loopback and shorter lifetimes are for the host-side TLS integration test.
    static TvLoginBridge open(String host, Starter starter, boolean allowLoopback, long lifetimeMs)
            throws Exception {
        if (starter == null || lifetimeMs <= 0 || lifetimeMs > LIFETIME_MS)
            throw new IllegalArgumentException();
        InetAddress local =
                InetAddress.getByName(MarcoRemoteCodec.validateHostIp(host, allowLoopback));
        if (!(local instanceof Inet4Address)
                || !(local.isSiteLocalAddress() || (allowLoopback && local.isLoopbackAddress())))
            throw new IOException("需要局域网 IPv4 地址");
        MarcoRemoteCert.Identity id = MarcoRemoteCert.createEphemeral("CloudTV Login");
        SSLServerSocket socket =
                (SSLServerSocket)
                        MarcoRemoteCert.createServerSslContext(id)
                                .getServerSocketFactory()
                                .createServerSocket();
        try {
            socket.setEnabledProtocols(
                    MarcoRemoteCert.filterTls12Plus(socket.getSupportedProtocols()));
            socket.bind(new InetSocketAddress(local, 0), 8);
            TvLoginBridge bridge =
                    new TvLoginBridge(socket, id.fingerprintSha256, starter, lifetimeMs);
            bridge.timer.setRemoveOnCancelPolicy(true);
            bridge.timer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            bridge.timer.schedule(bridge::close, lifetimeMs, TimeUnit.MILLISECONDS);
            daemon(bridge::accept, "tv-login-listen").start();
            return bridge;
        } catch (Exception e) {
            release(socket);
            throw e;
        }
    }

    private TvLoginBridge(SSLServerSocket socket, String pin, Starter starter, long lifetimeMs) {
        this.starter = starter;
        listener = socket;
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lifetimeMs);
        qr =
                "cloudtv://login?host="
                        + socket.getInetAddress().getHostAddress()
                        + "&port="
                        + socket.getLocalPort()
                        + "&fp="
                        + pin
                        + "&nonce="
                        + nonce;
    }

    String qr() {
        return qr;
    }

    private boolean active() {
        return !closed.get() && System.nanoTime() - deadline < 0;
    }

    private void accept() {
        try {
            while (active() && !claimed.get()) {
                SSLSocket socket = (SSLSocket) listener.accept();
                clients.add(socket);
                InetAddress peer = socket.getInetAddress();
                if (active()
                        && !claimed.get()
                        && (peer.isSiteLocalAddress()
                                || (listener.getInetAddress().isLoopbackAddress()
                                        && peer.isLoopbackAddress()))) {
                    try {
                        workers.execute(() -> receive(socket));
                        continue;
                    } catch (java.util.concurrent.RejectedExecutionException busy) {
                        // No pending sockets queue. A stalled peer cannot grow the worker pool.
                    }
                }
                clients.remove(socket);
                release(socket);
            }
        } catch (IOException stopped) {
            if (!claimed.get()) close();
        }
    }

    private void receive(SSLSocket socket) {
        boolean owner = false;
        ScheduledFuture<?> limit = null;
        try {
            // A fixed overall handshake/frame limit also covers a peer trickling bytes.
            limit = timer.schedule(() -> release(socket), 6, TimeUnit.SECONDS);
            socket.setSoTimeout(5000);
            socket.startHandshake();
            Map<String, Object> frame = MarcoRemoteCodec.readFrame(socket.getInputStream());
            if (frame.size() != 4
                    || !MarcoRemoteCodec.isExactInt(frame.get("v"))
                    || MarcoRemoteCodec.asLong(frame.get("v")) != 1
                    || !"login.start".equals(frame.get("type"))
                    || !"1".equals(frame.get("seq"))
                    || !(frame.get("payload") instanceof Map)) return;
            Map<?, ?> body = (Map<?, ?>) frame.get("payload");
            if (body.size() != 2
                    || !MarcoRemoteCodec.isValidToken32b(body.get("nonce"))
                    || !MarcoRemoteCodec.constantTimeEquals(nonce, (String) body.get("nonce"))
                    || !(body.get("server") instanceof String)) return;
            String server = (String) body.get("server");
            if (server.length() > 1024 || !server.equals(TvAccountOrigin.parse(server))) return;
            if (!limit.cancel(false) || !active() || !claimed.compareAndSet(false, true)) return;
            owner = true;
            release(listener);
            if (!active()) return;
            String ticketQr = starter.start(server);
            // Only the originating site's public login ticket may leave this endpoint.
            String prefix =
                    "cloudtv://login?server=" + URLEncoder.encode(server, "UTF-8") + "&ticket=";
            if (!active()
                    || ticketQr == null
                    || !ticketQr.startsWith(prefix)
                    || !ticketQr.substring(prefix.length()).matches("[0-9a-f]{64}")) return;
            Map<String, Object> response = new HashMap<>();
            response.put("v", 1);
            response.put("type", "login.ready");
            response.put("seq", "1");
            response.put("payload", Collections.singletonMap("qr", ticketQr));
            MarcoRemoteCodec.writeFrame(socket.getOutputStream(), response);
        } catch (Exception unavailable) {
            // Reject silently without echoing supplied values or logging login material.
        } finally {
            if (limit != null) limit.cancel(false);
            clients.remove(socket);
            release(socket);
            if (owner) close();
        }
    }

    private static void release(Closeable item) {
        try {
            item.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        // Socket shutdown may involve TLS close_notify. Keep it off the activity thread.
        timer.execute(
                () -> {
                    release(listener);
                    workers.shutdownNow();
                    for (SSLSocket client : clients) release(client);
                    timer.shutdown();
                });
    }
}
