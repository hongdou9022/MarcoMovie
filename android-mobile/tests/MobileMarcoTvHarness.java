package com.cloud.movie.tv;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;

/** Host-only harness using the actual TV TLS server and TV protocol model. */
public final class MobileMarcoTvHarness implements AutoCloseable {
    private final MarcoRemoteMovieModel model = new MarcoRemoteMovieModel();
    private final MarcoRemoteServer server;

    public MobileMarcoTvHarness() throws Exception {
        MarcoRemoteCert.Identity identity = MarcoRemoteCert.createEphemeral("CloudTV host test");
        server =
                new MarcoRemoteServer(
                        "12345678-1234-1234-1234-123456789abc",
                        "marcomovie",
                        "test",
                        "android",
                        identity,
                        model,
                        new MarcoRemoteServer.InMemoryCredentialStore(),
                        (id, name, timeout) -> true,
                        null,
                        15000,
                        5000,
                        120000,
                        28000);
        server.start(InetAddress.getByName("127.0.0.1"), 0);
    }

    public String pairUri() throws Exception {
        return server.openPairWindow("127.0.0.1", true).pairUri;
    }

    public int frames() {
        return server.getBusinessFramesReceived();
    }

    public void input() {
        Map<String, Object> p = new HashMap<>();
        p.put("kind", "text");
        p.put("title", "Test");
        p.put("maxChars", 80);
        p.put("allowSubmit", true);
        Map<String, Object> e = new HashMap<>();
        e.put("kind", "set_input_prompt");
        e.put("surface", "input");
        e.put("prompt", p);
        model.injectEvent(e);
    }

    public void player() {
        Map<String, Object> e = new HashMap<>();
        e.put("kind", "set_surface");
        e.put("surface", "player");
        model.injectEvent(e);
    }

    public String lastText() {
        return model.getLastCommittedText();
    }

    public Map<String, Object> state() {
        return model.getStatePayload();
    }

    public void close() {
        server.stop();
    }
}
