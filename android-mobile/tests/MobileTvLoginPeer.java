package com.cloud.movie.tv;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Map;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/** Loopback peer for testing invalid responses without changing the production TV listener. */
public final class MobileTvLoginPeer implements AutoCloseable {
    public final String nonce = MarcoRemoteCodec.generateToken32b();
    public final String fingerprint;
    public final String raw;
    private final SSLServerSocket listener;

    public MobileTvLoginPeer() throws Exception {
        MarcoRemoteCert.Identity identity =
                MarcoRemoteCert.createEphemeral("CloudTV login fixture");
        fingerprint = identity.fingerprintSha256;
        listener =
                (SSLServerSocket)
                        MarcoRemoteCert.createServerSslContext(identity)
                                .getServerSocketFactory()
                                .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        listener.setSoTimeout(4000);
        raw =
                "cloudtv://login?host=127.0.0.1&port="
                        + listener.getLocalPort()
                        + "&fp="
                        + fingerprint
                        + "&nonce="
                        + nonce;
    }

    public Map<String, Object> respond(Map<String, Object> reply) throws Exception {
        try (SSLSocket s = (SSLSocket) listener.accept()) {
            s.setSoTimeout(4000);
            Map<String, Object> request;
            try {
                request = MarcoRemoteCodec.readFrame(s.getInputStream());
            } catch (IOException noRequest) {
                if (reply == null) return null;
                throw noRequest;
            }
            if (reply != null) MarcoRemoteCodec.writeFrame(s.getOutputStream(), reply);
            return request;
        }
    }

    @Override
    public void close() throws IOException {
        listener.close();
    }
}
