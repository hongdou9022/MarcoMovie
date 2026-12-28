package com.cloud.movie;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Client for the TV's MarcoRemote v1 protocol. Each operation has a fresh pinned TLS session. */
final class MobileMarcoClient {
    private static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();
    private static final Pattern LOGIN_ADDRESS =
            Pattern.compile(
                    "cloudtv://login[?]host=([0-9.]{7,15})&port=([1-9][0-9]{0,4})"
                            + "&fp=([0-9a-f]{64})&nonce=([A-Za-z0-9_-]{43})");

    static final class ConnectFailure extends IOException {
        ConnectFailure(Exception cause) {
            super("无法连接已配对的电视", cause);
        }
    }

    static final class Device {
        final String id, host, fingerprint, clientId, credential, label;
        final int port;

        Device(
                String id,
                String host,
                int port,
                String fingerprint,
                String clientId,
                String credential,
                String label) {
            this.id = id;
            this.host = host;
            this.port = port;
            this.fingerprint = fingerprint;
            this.clientId = clientId;
            this.credential = credential;
            this.label = label;
        }
    }

    private MobileMarcoClient() {}

    static Map<String, Object> map(Object... entries) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) m.put((String) entries[i], entries[i + 1]);
        return m;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) throws IOException {
        if (!(value instanceof Map)) throw new IOException("电视返回的数据格式错误");
        return (Map<String, Object>) value;
    }

    private static SSLSocket connect(String host, int port, String fingerprint) throws Exception {
        return connect(host, port, fingerprint, 35000);
    }

    private static SSLSocket connect(String host, int port, String fingerprint, int timeout)
            throws Exception {
        final byte[] expected = new byte[32];
        if (!MobileMarcoCodec.isValidFp(fingerprint)) throw new IOException("电视证书指纹无效");
        for (int i = 0; i < 32; i++)
            expected[i] = (byte) Integer.parseInt(fingerprint.substring(i * 2, i * 2 + 2), 16);
        X509TrustManager pin =
                new X509TrustManager() {
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }

                    public void checkClientTrusted(X509Certificate[] c, String a)
                            throws CertificateException {
                        throw new CertificateException("Client certificates are not accepted");
                    }

                    public void checkServerTrusted(X509Certificate[] chain, String auth)
                            throws CertificateException {
                        try {
                            if (chain == null
                                    || chain.length == 0
                                    || !MessageDigest.isEqual(
                                            expected,
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(chain[0].getEncoded())))
                                throw new CertificateException("电视证书指纹不匹配");
                            chain[0].checkValidity();
                        } catch (CertificateException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new CertificateException(e);
                        }
                    }
                };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {pin}, new SecureRandom());
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket();
        try {
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(timeout);
            java.util.ArrayList<String> protocols = new java.util.ArrayList<>();
            for (String p : socket.getSupportedProtocols())
                if ("TLSv1.2".equals(p) || "TLSv1.3".equals(p)) protocols.add(p);
            if (protocols.isEmpty()) throw new IOException("设备不支持 TLS 1.2");
            socket.setEnabledProtocols(protocols.toArray(new String[0]));
            socket.startHandshake();
            return socket;
        } catch (Exception e) {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
            throw new ConnectFailure(e);
        }
    }

    private static void write(SSLSocket s, Map<String, Object> frame) throws Exception {
        MobileMarcoCodec.writeFrame(s.getOutputStream(), frame);
    }

    private static Map<String, Object> read(SSLSocket s) throws Exception {
        Map<String, Object> f = MobileMarcoCodec.readFrame(s.getInputStream());
        if (!MobileMarcoCodec.isExactInt(f.get("v")) || MobileMarcoCodec.asLong(f.get("v")) != 1)
            throw new IOException("电视遥控协议版本不支持");
        return f;
    }

    private static void requireType(Map<String, Object> frame, String type) throws IOException {
        if (!type.equals(frame.get("type"))) {
            Object code = object(frame.get("payload")).get("errorCode");
            throw new IOException("电视拒绝请求" + (code == null ? "" : " · " + code));
        }
    }

    static String loginTicket(String raw, String server) throws Exception {
        return loginTicket(raw, server, false);
    }

    // Login is independent of remote pairing. Only the signed-in website's origin
    // and the one-use nonce cross this socket. Approval stays on the mobile device.
    static String loginTicket(String raw, String server, boolean allowLoopback) throws Exception {
        String origin = MobileAccountOrigin.parse(server);
        if (raw == null || !raw.startsWith("cloudtv://login?host="))
            return MobileAccountOrigin.tvTicket(raw, origin);
        Matcher match = LOGIN_ADDRESS.matcher(raw);
        if (!match.matches()) throw new IOException("电视登录码格式无效");
        String host = MobileMarcoCodec.validateHostIp(match.group(1), allowLoopback);
        int port = Integer.parseInt(match.group(2));
        String nonce = match.group(4);
        // The remote codec also permits link-local endpoints. Login accepts only
        // canonical, private IPv4 literals, with loopback reserved for JVM checks.
        if (!host.equals(match.group(1))
                || host.startsWith("169.254.")
                || port > 65535
                || !MobileMarcoCodec.isValidToken32b(nonce)
                || !nonce.equals(
                        MobileMarcoCodec.encodeBase64UrlNoPad(
                                MobileMarcoCodec.decodeBase64UrlNoPad(nonce))))
            throw new IOException("电视登录码无效");
        try (SSLSocket socket = connect(host, port, match.group(3), 25000)) {
            write(
                    socket,
                    map(
                            "v",
                            1,
                            "type",
                            "login.start",
                            "seq",
                            "1",
                            "payload",
                            map("nonce", nonce, "server", origin)));
            Map<String, Object> response = read(socket);
            if (response.size() != 4
                    || !"login.ready".equals(response.get("type"))
                    || !"1".equals(response.get("seq"))) throw new IOException("电视登录码不可用");
            Map<String, Object> data = object(response.get("payload"));
            if (data.size() != 1 || !(data.get("qr") instanceof String))
                throw new IOException("电视响应无效");
            return MobileAccountOrigin.tvTicket((String) data.get("qr"), origin);
        }
    }

    static Device pair(String raw, String label) throws Exception {
        return pair(raw, label, false);
    }

    static Device pair(String raw, String label, boolean allowLoopback) throws Exception {
        MobileMarcoCodec.PairingUri p = MobileMarcoCodec.parsePairingUri(raw, allowLoopback);
        if (!"marcomovie".equals(p.app) && !"marcotv".equals(p.app))
            throw new IOException("不支持的电视");
        String clientId = UUID.randomUUID().toString();
        try (SSLSocket socket = connect(p.host, p.port, p.fp)) {
            write(
                    socket,
                    map(
                            "v",
                            1,
                            "type",
                            "pair.request",
                            "seq",
                            "1",
                            "payload",
                            map(
                                    "ticket",
                                    p.ticket,
                                    "clientId",
                                    clientId,
                                    "clientName",
                                    "CloudTV 手机")));
            Map<String, Object> response = read(socket);
            requireType(response, "pair.approved");
            Map<String, Object> data = object(response.get("payload"));
            if (!p.deviceId.equals(data.get("deviceId"))
                    || !MobileMarcoCodec.isValidToken32b(data.get("clientCredential")))
                throw new IOException("电视配对响应无效");
            return new Device(
                    p.deviceId,
                    p.host,
                    p.port,
                    p.fp,
                    clientId,
                    (String) data.get("clientCredential"),
                    label);
        }
    }

    /** Reads current revisions on each connection, so text and media commands cannot use stale UI state. */
    static Map<String, Object> command(Device d, String type, Map<String, Object> payload)
            throws Exception {
        Object lock = LOCKS.putIfAbsent(d.id, new Object());
        if (lock == null) lock = LOCKS.get(d.id);
        synchronized (lock) {
            return commandLocked(d, type, payload);
        }
    }

    private static Map<String, Object> commandLocked(
            Device d, String type, Map<String, Object> payload) throws Exception {
        try (SSLSocket socket = connect(d.host, d.port, d.fingerprint)) {
            write(
                    socket,
                    map(
                            "v",
                            1,
                            "type",
                            "auth.hello",
                            "seq",
                            "1",
                            "payload",
                            map(
                                    "clientId",
                                    d.clientId,
                                    "clientCredential",
                                    d.credential,
                                    "clientName",
                                    "CloudTV 手机",
                                    "clientPlatform",
                                    "android")));
            Map<String, Object> hello = read(socket);
            requireType(hello, "hello.ack");
            if (!d.id.equals(object(hello.get("payload")).get("deviceId")))
                throw new IOException("电视身份已变化");
            String session = (String) hello.get("sessionId");
            Object epoch = hello.get("epoch");
            Map<String, Object> stateFrame = read(socket);
            requireType(stateFrame, "state.update");
            Map<String, Object> state = object(stateFrame.get("payload"));
            if ("state".equals(type)) return state;
            Map<String, Object> args = new LinkedHashMap<>(payload);
            if ("text.commit".equals(type))
                args.put("expectedFocusRevision", state.get("focusRevision"));
            if ("media.selectEpisode".equals(type) || "media.switchChannel".equals(type))
                args.put("expectedStateRevision", state.get("stateRevision"));
            String id = UUID.randomUUID().toString();
            write(
                    socket,
                    map(
                            "v",
                            1,
                            "sessionId",
                            session,
                            "epoch",
                            epoch,
                            "type",
                            type,
                            "seq",
                            "2",
                            "commandId",
                            id,
                            "deadlineMs",
                            5000,
                            "payload",
                            args));
            for (int i = 0; i < 32; i++) {
                Map<String, Object> f = read(socket);
                if (!session.equals(f.get("sessionId")) || !epoch.equals(f.get("epoch")))
                    throw new IOException("遥控会话已变化");
                if (!"ack".equals(f.get("type"))) continue;
                Map<String, Object> ack = object(f.get("payload"));
                if (!id.equals(ack.get("commandId"))) continue;
                if (!"applied".equals(ack.get("result")))
                    throw new IOException("电视拒绝请求 · " + ack.get("errorCode"));
                return object(ack.get("data"));
            }
            throw new IOException("电视未确认命令");
        }
    }
}
